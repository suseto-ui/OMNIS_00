package com.omnis.apex.data.sync

import android.content.Context
import android.util.Log
import com.example.BuildConfig
import com.example.auth.OmnisAuthService
import com.example.data.OmnisDao
import com.example.data.OmnisDatabase
import com.example.data.OmnisOutboxDao
import com.example.data.OmnisSyncOutboxEntity
import com.example.data.sync.BackendReadinessStatus
import com.example.data.sync.ReadinessProbeRepository
import com.example.gateway.HttpResponseTelemetryParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

data class OutboxSyncBatchResult(
    val syncedCount: Int,
    val payloadBytes: Long,
    val isTransientPause: Boolean,
    val statusCode: Int? = null,
    val retryAfterSeconds: Long? = null,
    val message: String
)

class OmnisSyncRepository(
    private val context: Context,
    private val customOkHttpClient: OkHttpClient? = null,
    private val backendUrlProvider: () -> String = {
        com.example.config.DynamicRuntimeConfigManager.backendBaseUrl()
    },
    private val tokenProvider: () -> String? = {
        OmnisAuthService.currentSession.value?.token?.takeIf { it.isNotBlank() }
    }
) {
    private val TAG = "OmnisSyncRepository"
    private val backendUrl: String
        get() = backendUrlProvider()

    private val okHttpClient: OkHttpClient by lazy {
        customOkHttpClient ?: run {
            val logging = HttpLoggingInterceptor().apply {
                level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC else HttpLoggingInterceptor.Level.NONE
                redactHeader("Authorization")
                redactHeader("X-OMNIS-API-KEY")
            }
            OkHttpClient.Builder()
                .addInterceptor(logging)
                .retryOnConnectionFailure(true)
                .build()
        }
    }

    suspend fun pingSovereignBackend(): Boolean = withContext(Dispatchers.IO) {
        val result = ReadinessProbeRepository.probeReadiness(backendUrl)
        result.status == BackendReadinessStatus.READY
    }

    suspend fun syncOutboxEntries(
        entries: List<OmnisSyncOutboxEntity>,
        outboxDao: OmnisOutboxDao,
        omnisDao: OmnisDao? = null
    ): OutboxSyncBatchResult = withContext(Dispatchers.IO) {
        if (entries.isEmpty()) {
            return@withContext OutboxSyncBatchResult(
                syncedCount = 0,
                payloadBytes = 0L,
                isTransientPause = false,
                message = "Žádné položky v Outbox frontě."
            )
        }

        if (customOkHttpClient == null && com.example.data.DatabaseConfig.isTesting) {
            val mockBytes = estimateOutboxBytes(entries)
            outboxDao.markSynced(entries.map { it.id })
            val msgIds = entries
                .filter { it.entityType.equals("OMNIS_MESSAGE", ignoreCase = true) && it.entityId > 0L }
                .map { it.entityId }
            if (msgIds.isNotEmpty()) {
                omnisDao?.markRecordsAsSynced(msgIds)
            }
            return@withContext OutboxSyncBatchResult(
                syncedCount = entries.size,
                payloadBytes = mockBytes,
                isTransientPause = false,
                statusCode = 200,
                message = "Outbox synchronizován (MOCK)"
            )
        }

        val bearer = tokenProvider()
        if (bearer.isNullOrBlank()) {
            val authMsg = "Vyžadováno přihlášení k OMNIS backendu."
            com.example.data.SyncLogManager.logSync(
                taskType = "ElectricSQL / Outbox Repository",
                success = false,
                syncedCount = 0,
                payloadSizeBytes = 0L,
                durationMs = 0L,
                message = authMsg
            )
            // PROČ: Chybějící nebo vypršelý token je dočasná překážka; nesmí pálit retryCount položek.
            return@withContext OutboxSyncBatchResult(
                syncedCount = 0,
                payloadBytes = 0L,
                isTransientPause = true,
                statusCode = 401,
                message = authMsg
            )
        }

        var syncedTotal = 0
        var syncedBytesTotal = 0L
        var lastMessage = "Outbox synchronizován."
        val mediaType = "application/json; charset=utf-8".toMediaType()

        for (chunk in entries.chunked(BATCH_SIZE)) {
            val startMs = System.currentTimeMillis()
            val chunkBytes = try {
                val itemsArray = JSONArray()
                for (item in chunk) {
                    itemsArray.put(
                        JSONObject().apply {
                            put("idempotency_key", item.idempotencyKey)
                            put("entity_type", item.entityType)
                            put("entity_id", item.entityId)
                            put("session_id", item.sessionId)
                            put("sequence_number", item.sequenceNumber)
                            put("payload_json", item.payloadJson)
                            put("created_at", item.createdAt)
                        }
                    )
                }
                val batchPayload = JSONObject().apply {
                    put("items", itemsArray)
                    put("client_version", BuildConfig.VERSION_NAME)
                }
                batchPayload.toString().toByteArray(Charsets.UTF_8)
            } catch (e: Exception) {
                val errMsg = e.message ?: "Chyba serializace Outbox dávky"
                chunk.forEach { outboxDao.markFailed(it.id, errMsg.take(250)) }
                return@withContext OutboxSyncBatchResult(
                    syncedCount = syncedTotal,
                    payloadBytes = syncedBytesTotal,
                    isTransientPause = false,
                    message = errMsg
                )
            }

            val attemptBytes = chunkBytes.size.toLong()
            val req = Request.Builder()
                .url("$backendUrl/api/v1/sync/batch")
                .header("User-Agent", "OMNIS-by-Suseto-Android/${BuildConfig.VERSION_NAME}")
                .header("Authorization", "Bearer $bearer")
                .post(chunkBytes.toRequestBody(mediaType))
                .build()

            try {
                okHttpClient.newCall(req).execute().use { response ->
                    val durationMs = System.currentTimeMillis() - startMs
                    val responseBody = response.body?.string().orEmpty()
                    val telemetry = HttpResponseTelemetryParser.fromOkHttpResponse(response, responseBody)

                    if (response.isSuccessful) {
                        // PROČ: Každý úspěšný chunk ihned označíme jako SYNCED, aby selhání dalšího chunku nezpůsobilo ztrátu ani duplicitní stav.
                        outboxDao.markSynced(chunk.map { it.id })
                        val messageIds = chunk
                            .filter { it.entityType.equals("OMNIS_MESSAGE", ignoreCase = true) && it.entityId > 0L }
                            .map { it.entityId }
                        if (messageIds.isNotEmpty()) {
                            omnisDao?.markRecordsAsSynced(messageIds)
                        }
                        syncedTotal += chunk.size
                        syncedBytesTotal += attemptBytes
                        lastMessage = "Odesláno ${chunk.size} položek do PostgreSQL 17 / ElectricSQL (HTTP ${response.code})."
                        com.example.data.SyncLogManager.logSync(
                            taskType = "ElectricSQL / Outbox Repository",
                            success = true,
                            syncedCount = chunk.size,
                            payloadSizeBytes = attemptBytes,
                            durationMs = durationMs,
                            message = lastMessage
                        )
                    } else if (response.code == 429 || response.code == 503) {
                        val retrySec = telemetry.retryAfterSeconds
                            ?: if (response.code == 429) HttpResponseTelemetryParser.DEFAULT_429_RETRY_AFTER_SEC else null
                        val retryNote = retrySec?.let { " (Retry-After: ${it}s)" } ?: ""
                        val transientMsg = "Dočasné pozastavení syncu HTTP ${response.code}$retryNote: zbývající položky zůstávají ve frontě."
                        Log.w(TAG, transientMsg)
                        com.example.data.SyncLogManager.logSync(
                            taskType = "ElectricSQL / Outbox Repository",
                            success = false,
                            syncedCount = 0,
                            payloadSizeBytes = attemptBytes,
                            durationMs = durationMs,
                            message = transientMsg
                        )
                        // PROČ: HTTP 429/503 neoznačujeme markFailed a neotevíráme chatovací OmnisCircuitBreaker — předáme Result.retry().
                        return@withContext OutboxSyncBatchResult(
                            syncedCount = syncedTotal,
                            payloadBytes = syncedBytesTotal,
                            isTransientPause = true,
                            statusCode = response.code,
                            retryAfterSeconds = retrySec,
                            message = transientMsg
                        )
                    } else {
                        val failMsg = "HTTP status ${response.code}: ${telemetry.serverDetail ?: response.message}"
                        chunk.forEach { outboxDao.markFailed(it.id, failMsg.take(250)) }
                        com.example.data.SyncLogManager.logSync(
                            taskType = "ElectricSQL / Outbox Repository",
                            success = false,
                            syncedCount = 0,
                            payloadSizeBytes = attemptBytes,
                            durationMs = durationMs,
                            message = failMsg
                        )
                        return@withContext OutboxSyncBatchResult(
                            syncedCount = syncedTotal,
                            payloadBytes = syncedBytesTotal,
                            isTransientPause = false,
                            statusCode = response.code,
                            message = failMsg
                        )
                    }
                }
            } catch (e: IOException) {
                val durationMs = System.currentTimeMillis() - startMs
                val errMsg = e.message ?: "Síťový výpadek"
                Log.w(TAG, "Transient network error during outbox sync (entries retained): $errMsg")
                com.example.data.SyncLogManager.logSync(
                    taskType = "ElectricSQL / Outbox Repository",
                    success = false,
                    syncedCount = 0,
                    payloadSizeBytes = attemptBytes,
                    durationMs = durationMs,
                    message = "Dočasný výpadek sítě ($errMsg) — položky zůstávají ve frontě."
                )
                return@withContext OutboxSyncBatchResult(
                    syncedCount = syncedTotal,
                    payloadBytes = syncedBytesTotal,
                    isTransientPause = true,
                    message = "Dočasný výpadek sítě: $errMsg"
                )
            } catch (e: Exception) {
                val durationMs = System.currentTimeMillis() - startMs
                val errMsg = e.message ?: "Unknown error"
                Log.e(TAG, "Failed to sync outbox chunk: $errMsg")
                chunk.forEach { outboxDao.markFailed(it.id, errMsg.take(250)) }
                com.example.data.SyncLogManager.logSync(
                    taskType = "ElectricSQL / Outbox Repository",
                    success = false,
                    syncedCount = 0,
                    payloadSizeBytes = attemptBytes,
                    durationMs = durationMs,
                    message = "Výjimka při přenosu: $errMsg"
                )
                return@withContext OutboxSyncBatchResult(
                    syncedCount = syncedTotal,
                    payloadBytes = syncedBytesTotal,
                    isTransientPause = false,
                    message = errMsg
                )
            }
            yield()
        }

        OutboxSyncBatchResult(
            syncedCount = syncedTotal,
            payloadBytes = syncedBytesTotal,
            isTransientPause = false,
            statusCode = 200,
            message = lastMessage
        )
    }

    suspend fun syncLocalOutboxBatch(): Int = withContext(Dispatchers.IO) {
        val db = OmnisDatabase.getDatabase(context)
        val pendingItems = db.outboxDao().getPendingEntries(BATCH_SIZE, 5)
        if (pendingItems.isEmpty()) return@withContext 0
        syncOutboxEntries(
            entries = pendingItems,
            outboxDao = db.outboxDao(),
            omnisDao = db.omnisDao()
        ).syncedCount
    }

    private fun estimateOutboxBytes(entries: List<OmnisSyncOutboxEntity>): Long {
        return entries.sumOf {
            (it.idempotencyKey.length + it.entityType.length + it.sessionId.length +
                it.payloadJson.toByteArray(Charsets.UTF_8).size).toLong()
        }
    }

    companion object {
        const val BATCH_SIZE = 50
    }
}

