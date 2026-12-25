package com.example.data.sync

import android.util.Log
import com.example.auth.OmnisAuthService
import com.example.config.DynamicRuntimeConfigManager
import com.example.data.OmnisDatabase
import com.example.data.OmnisRecord
import com.example.data.OmnisSyncOutboxEntity
import com.example.gateway.HttpResponseTelemetryParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Zabezpečený klient pro komunikaci s OMNIS by Suseto FastAPI Gateway (Sovereign Non-GCP Stack).
 * Zajišťuje idempotentní dávkovou synchronizaci Transactional Outboxu do PostgreSQL 17 / ElectricSQL 1.8.1.
 */
object OmnisApiGatewayClient {

    private const val TAG = "OmnisApiGatewayClient"
    val GATEWAY_BASE_URL: String
        get() = DynamicRuntimeConfigManager.backendBaseUrl()
    private const val BATCH_SIZE = 100

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    sealed interface GatewayStatus {
        object Standby : GatewayStatus
        object Synchronizing : GatewayStatus
        data class Connected(val latencyMs: Long, val message: String) : GatewayStatus
        data class FallbackMode(val reason: String, val circuitOpen: Boolean) : GatewayStatus
    }

    private val _gatewayStatus = MutableStateFlow<GatewayStatus>(GatewayStatus.Standby)
    val gatewayStatus: StateFlow<GatewayStatus> = _gatewayStatus.asStateFlow()

    private val _isCloudOnline = MutableStateFlow(false)
    val isCloudOnline: StateFlow<Boolean> = _isCloudOnline.asStateFlow()

    private var isCircuitBreakerOpen = false

    private fun resolveBearerToken(): String? {
        return OmnisAuthService.currentSession.value?.token?.takeIf { it.isNotBlank() }
    }

    /**
     * Otestuje připravenost a latenci Sovereign PostgreSQL 17 REST API Gateway přes /readyz.
     */
    suspend fun pingGateway(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (com.example.data.DatabaseConfig.isTesting) {
            return@withContext Pair(true, "PostgreSQL 17 API Gateway aktivní (MOCK)")
        }
        _gatewayStatus.value = GatewayStatus.Synchronizing

        val readiness = ReadinessProbeRepository.probeReadiness(GATEWAY_BASE_URL)
        val latency = readiness.latencyMs ?: 0L

        return@withContext when (readiness.status) {
            BackendReadinessStatus.READY -> {
                isCircuitBreakerOpen = false
                _isCloudOnline.value = true
                val suffix = if (readiness.legacyHealthFallbackUsed) {
                    "Legacy /healthz fallback (${latency}ms)"
                } else {
                    "PostgreSQL 17 + Vault + Migrace ověřeny (${latency}ms)"
                }
                val msg = "Sovereign Gateway READY: $suffix"
                _gatewayStatus.value = GatewayStatus.Connected(latency, msg)
                Pair(true, msg)
            }
            BackendReadinessStatus.DEGRADED_503 -> {
                isCircuitBreakerOpen = true
                _isCloudOnline.value = false
                val reasons = if (readiness.reasons.isNotEmpty()) readiness.reasons.joinToString(", ") else "not_ready"
                val errorMsg = "PG17 Gateway DEGRADED (503): $reasons"
                _gatewayStatus.value = GatewayStatus.FallbackMode(errorMsg, circuitOpen = true)
                Pair(false, errorMsg)
            }
            BackendReadinessStatus.UNREACHABLE,
            BackendReadinessStatus.UNKNOWN -> {
                isCircuitBreakerOpen = true
                _isCloudOnline.value = false
                val errorMsg = "Spojení s PostgreSQL 17 Gateway selhalo: ${readiness.detailMessage ?: "Nedostupné"}"
                _gatewayStatus.value = GatewayStatus.FallbackMode(errorMsg, circuitOpen = true)
                Log.w(TAG, errorMsg)
                Pair(false, errorMsg)
            }
        }
    }

    /**
     * Ověří konzistenci replikace ElectricSQL 1.8.1 Shape API (/v1/shape?table=messages&offset=-1),
     * případně při absenci reverse proxy pro /v1/shape potvrdí připravenost backendu (/readyz).
     */
    suspend fun verifyElectricShapeConsistency(): Triple<Boolean, Long, String> = withContext(Dispatchers.IO) {
        if (com.example.data.DatabaseConfig.isTesting) {
            return@withContext Triple(true, 0L, "Konzistence ElectricSQL ověřena (TEST)")
        }
        val startTime = System.currentTimeMillis()
        try {
            val shapeReqBuilder = Request.Builder()
                .url("$GATEWAY_BASE_URL/v1/shape?table=messages&offset=-1")
                .header("User-Agent", "OMNIS-by-Suseto-Android/${com.example.BuildConfig.VERSION_NAME}")
                .get()
            resolveBearerToken()?.let { shapeReqBuilder.header("Authorization", "Bearer $it") }

            httpClient.newCall(shapeReqBuilder.build()).execute().use { shapeResp ->
                val rawBody = shapeResp.body?.bytes()
                val byteCount = rawBody?.size?.toLong() ?: 0L
                val latency = System.currentTimeMillis() - startTime
                if (shapeResp.isSuccessful) {
                    isCircuitBreakerOpen = false
                    _isCloudOnline.value = true
                    val shapeHandle = shapeResp.header("electric-handle") ?: shapeResp.header("electric-schema")
                    val handleLabel = shapeHandle?.let { " (handle=$it)" } ?: ""
                    val msg = "ElectricSQL Shape konzistence ověřena$handleLabel za ${latency}ms."
                    _gatewayStatus.value = GatewayStatus.Connected(latency, msg)
                    return@withContext Triple(true, byteCount, msg)
                }
            }

            val readiness = ReadinessProbeRepository.probeReadiness(GATEWAY_BASE_URL)
            val latency = readiness.latencyMs ?: (System.currentTimeMillis() - startTime)
            if (readiness.status == BackendReadinessStatus.READY) {
                isCircuitBreakerOpen = false
                _isCloudOnline.value = true
                val msg = "Konzistence s PostgreSQL 17 Gateway ověřena (${latency}ms, /readyz OK)."
                _gatewayStatus.value = GatewayStatus.Connected(latency, msg)
                Triple(true, 0L, msg)
            } else {
                // PROČ: Selhání ElectricSQL shape na pozadí nesmí otvírat jistič pro živou chatovou inferenci.
                isCircuitBreakerOpen = false
                _isCloudOnline.value = readiness.status == BackendReadinessStatus.READY
                val err = "Kontrola konzistence ElectricSQL/PG17 selhala (${readiness.detailMessage ?: readiness.status.name})."
                _gatewayStatus.value = GatewayStatus.FallbackMode(err, circuitOpen = false)
                Triple(false, 0L, err)
            }
        } catch (e: Exception) {
            isCircuitBreakerOpen = false
            val err = "ElectricSQL nedostupný: ${e.localizedMessage ?: "Síťová chyba"}"
            _gatewayStatus.value = GatewayStatus.FallbackMode(err, circuitOpen = false)
            Triple(false, 0L, err)
        }
    }

    @Volatile
    internal var lastShapeHandle: String? = null
        private set

    @Volatile
    internal var lastShapeOffset: String = "-1"
        private set

    @Volatile
    internal var shapeResnapshotCount: Int = 0
        private set

    internal const val MAX_SHAPE_RESNAPSHOT_RETRIES = 2
    private const val SHAPE_RESNAPSHOT_BASE_BACKOFF_MS = 250L

    /**
     * Resetuje VÝHRADNĚ read-only kurzor ElectricSQL Shape API (handle + offset=-1).
     * NIKDY nemaže ani nemění neodeslané položky v lokální frontě `omnis_sync_outbox`.
     */
    internal fun resetShapeCursorForResnapshot(reason: String) {
        lastShapeHandle = null
        lastShapeOffset = "-1"
        shapeResnapshotCount++
        Log.w(TAG, "ElectricSQL shape cursor reset -> offset=-1 (reason=$reason, count=$shapeResnapshotCount); omnis_sync_outbox preserved.")
    }

    internal sealed class ShapeResponseAction {
        data class Success(val deltaCount: Int, val nextHandle: String?, val nextOffset: String?) : ShapeResponseAction()
        data class MustRefetch(val reason: String) : ShapeResponseAction()
        data class TransientError(val httpCode: Int) : ShapeResponseAction()
    }

    internal fun evaluateElectricShapeResponse(
        httpCode: Int,
        rawBody: String,
        handleHeader: String?,
        offsetHeader: String?
    ): ShapeResponseAction {
        val bodyLower = rawBody.lowercase()
        val isMustRefetch = httpCode == 409 || bodyLower.contains("must-refetch")
        if (isMustRefetch) {
            return ShapeResponseAction.MustRefetch(
                reason = if (httpCode == 409) "HTTP 409 shape invalidated" else "must-refetch control event"
            )
        }
        if (httpCode in 200..299) {
            var deltaCount = 0
            if (rawBody.trimStart().startsWith("[")) {
                val arr = JSONArray(rawBody)
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val headers = item.optJSONObject("headers")
                    if (headers?.optString("control") == "must-refetch") {
                        return ShapeResponseAction.MustRefetch("control:must-refetch")
                    }
                    val value = item.optJSONObject("value") ?: continue
                    if (value.optString("id").isNotBlank()) {
                        deltaCount++
                    }
                }
            }
            return ShapeResponseAction.Success(deltaCount, handleHeader, offsetHeader)
        }
        return ShapeResponseAction.TransientError(httpCode)
    }

    /**
     * Stažení ElectricSQL `messages` delt přes Shape API (/v1/shape?table=messages&offset=...).
     * Při HTTP 409 / `must-refetch` (např. invalidace slotu po překročení max_slot_wal_keep_size=2GB)
     * resetuje POUZE read-only handle/offset na čerstvý snapshot (`offset=-1`) s omezeným backoffem;
     * neodeslané položky `omnis_sync_outbox` zůstávají beze změny zachovány.
     */
    internal data class ShapeRawResponse(
        val httpCode: Int,
        val rawBody: String,
        val handleHeader: String?,
        val offsetHeader: String?
    )

    internal suspend fun executeShapePullLoop(
        fetcher: suspend (offsetParam: String, handleParam: String) -> ShapeRawResponse,
        delayFn: suspend (Long) -> Unit = { ms -> kotlinx.coroutines.delay(ms) }
    ): Pair<ShapeResponseAction, Long> {
        var attempt = 0
        var lastBytes = 0L
        while (attempt <= MAX_SHAPE_RESNAPSHOT_RETRIES) {
            val offsetParam = lastShapeOffset.ifBlank { "-1" }
            val handleParam = lastShapeHandle?.takeIf { it.isNotBlank() && offsetParam != "-1" }
                ?.let { "&handle=${java.net.URLEncoder.encode(it, "UTF-8")}" }
                .orEmpty()
            val resp = fetcher(offsetParam, handleParam)
            lastBytes = resp.rawBody.toByteArray(Charsets.UTF_8).size.toLong()
            val action = evaluateElectricShapeResponse(
                httpCode = resp.httpCode,
                rawBody = resp.rawBody,
                handleHeader = resp.handleHeader,
                offsetHeader = resp.offsetHeader
            )
            when (action) {
                is ShapeResponseAction.Success -> {
                    if (!action.nextHandle.isNullOrBlank()) lastShapeHandle = action.nextHandle
                    if (!action.nextOffset.isNullOrBlank()) lastShapeOffset = action.nextOffset
                    return Pair(action, lastBytes)
                }
                is ShapeResponseAction.MustRefetch -> {
                    resetShapeCursorForResnapshot(action.reason)
                    if (attempt < MAX_SHAPE_RESNAPSHOT_RETRIES) {
                        delayFn(SHAPE_RESNAPSHOT_BASE_BACKOFF_MS * (attempt + 1))
                        attempt++
                    } else {
                        return Pair(action, lastBytes)
                    }
                }
                is ShapeResponseAction.TransientError -> return Pair(action, lastBytes)
            }
        }
        return Pair(ShapeResponseAction.TransientError(409), lastBytes)
    }

    suspend fun pullElectricSyncDeltas(db: OmnisDatabase? = null): Triple<Int, Long, String> = withContext(Dispatchers.IO) {
        if (com.example.data.DatabaseConfig.isTesting) {
            return@withContext Triple(0, 0L, "ElectricSQL delta pull přeskočen (TEST)")
        }
        val startTime = System.currentTimeMillis()
        try {
            val (action, byteCount) = executeShapePullLoop(
                fetcher = { offsetParam, handleParam ->
                    val reqBuilder = Request.Builder()
                        .url("$GATEWAY_BASE_URL/v1/shape?table=messages&offset=$offsetParam$handleParam")
                        .header("User-Agent", "OMNIS-by-Suseto-Android/${com.example.BuildConfig.VERSION_NAME}")
                        .get()
                    resolveBearerToken()?.let { reqBuilder.header("Authorization", "Bearer $it") }
                    httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                        ShapeRawResponse(
                            httpCode = resp.code,
                            rawBody = resp.body?.string().orEmpty(),
                            handleHeader = resp.header("electric-handle"),
                            offsetHeader = resp.header("electric-offset")
                        )
                    }
                }
            )
            when (action) {
                is ShapeResponseAction.Success -> {
                    val latency = System.currentTimeMillis() - startTime
                    val msg = "ElectricSQL messages pull OK (${action.deltaCount} delt za ${latency}ms)."
                    _gatewayStatus.value = GatewayStatus.Connected(latency, msg)
                    _isCloudOnline.value = true
                    return@withContext Triple(action.deltaCount, byteCount, msg)
                }
                is ShapeResponseAction.MustRefetch -> {
                    val errMsg = "ElectricSQL re-snapshot vyčerpal limit pokusů (${MAX_SHAPE_RESNAPSHOT_RETRIES}); outbox zachován."
                    _gatewayStatus.value = GatewayStatus.FallbackMode(errMsg, circuitOpen = false)
                    return@withContext Triple(-1, byteCount, errMsg)
                }
                is ShapeResponseAction.TransientError -> Unit
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Shape pull messages selhal (${e.message}), zkouším fallback check.")
        }

        val (ok, bytes, fallbackMsg) = verifyElectricShapeConsistency()
        Triple(if (ok) 0 else -1, bytes, fallbackMsg)
    }

    /**
     * Odeslání idempotentních položek z Transactional Outbox fronty na /api/v1/sync/batch.
     * Při HTTP 429 okamžitě zastaví dávkovou smyčku bez spuštění chatového inferenčního jističe.
     */
    suspend fun syncOutboxBatchToGateway(entries: List<OmnisSyncOutboxEntity>): Pair<Int, String> = withContext(Dispatchers.IO) {
        if (com.example.data.DatabaseConfig.isTesting) {
            return@withContext Pair(entries.size, "Outbox synchronizován (MOCK)")
        }
        if (entries.isEmpty()) {
            return@withContext Pair(0, "Žádné položky v Outbox frontě.")
        }

        _gatewayStatus.value = GatewayStatus.Synchronizing
        val opStartMs = System.currentTimeMillis()
        var syncedTotal = 0
        val bearer = resolveBearerToken()
        if (bearer.isNullOrBlank()) {
            val errMsg = "Vyžadováno přihlášení k OMNIS backendu."
            _gatewayStatus.value = GatewayStatus.FallbackMode(errMsg, circuitOpen = false)
            return@withContext Pair(0, errMsg)
        }

        try {
            val chunks = entries.chunked(BATCH_SIZE)
            for (chunk in chunks) {
                val itemsArray = JSONArray()
                for (entry in chunk) {
                    val itemObj = JSONObject().apply {
                        put("idempotency_key", entry.idempotencyKey)
                        put("entity_type", entry.entityType)
                        put("entity_id", entry.entityId)
                        put("session_id", entry.sessionId)
                        put("sequence_number", entry.sequenceNumber)
                        put("payload_json", entry.payloadJson)
                        put("created_at", entry.createdAt)
                    }
                    itemsArray.put(itemObj)
                }

                val rootPayload = JSONObject().apply {
                    put("items", itemsArray)
                    put("client_version", com.example.BuildConfig.VERSION_NAME)
                }

                val body = rootPayload.toString().toRequestBody("application/json".toMediaType())
                val reqBuilder = Request.Builder()
                    .url("$GATEWAY_BASE_URL/api/v1/sync/batch")
                    .header("User-Agent", "OMNIS-by-Suseto-Android/${com.example.BuildConfig.VERSION_NAME}")
                    .header("Authorization", "Bearer $bearer")
                    .post(body)

                httpClient.newCall(reqBuilder.build()).execute().use { response ->
                    val respBody = response.body?.string().orEmpty()
                    val telemetry = HttpResponseTelemetryParser.fromOkHttpResponse(response, respBody)
                    when {
                        response.isSuccessful -> {
                            syncedTotal += chunk.size
                        }
                        response.code == 429 || response.code == 503 -> {
                            val retrySec = telemetry.retryAfterSeconds
                                ?: if (response.code == 429) HttpResponseTelemetryParser.DEFAULT_429_RETRY_AFTER_SEC else null
                            val retryNote = retrySec?.let { ", Retry-After: ${it}s" } ?: ""
                            val errMsg = "Outbox synchronizace dočasně pozastavena (HTTP ${response.code}$retryNote)."
                            _gatewayStatus.value = GatewayStatus.FallbackMode(errMsg, circuitOpen = false)
                            return@withContext Pair(syncedTotal, errMsg)
                        }
                        else -> {
                            val errMsg = "Chyba batch outbox synchronizace (HTTP ${response.code})"
                            _gatewayStatus.value = GatewayStatus.FallbackMode(errMsg, circuitOpen = false)
                            return@withContext Pair(syncedTotal, errMsg)
                        }
                    }
                }
                yield()
            }

            val elapsedMs = (System.currentTimeMillis() - opStartMs).coerceAtLeast(1L)
            val successMsg = "Úspěšně synchronizováno $syncedTotal položek Outboxu do PostgreSQL 17."
            _gatewayStatus.value = GatewayStatus.Connected(elapsedMs, successMsg)
            _isCloudOnline.value = true
            Pair(syncedTotal, successMsg)
        } catch (e: java.io.IOException) {
            _isCloudOnline.value = false
            val errorMsg = "Dočasný výpadek sítě při Outbox synchronizaci: ${e.localizedMessage ?: "Síťová chyba"}"
            _gatewayStatus.value = GatewayStatus.FallbackMode(errorMsg, circuitOpen = false)
            Log.w(TAG, errorMsg, e)
            Pair(syncedTotal, errorMsg)
        } catch (e: Exception) {
            _isCloudOnline.value = false
            val errorMsg = "Chyba Outbox synchronizace přes Gateway: ${e.localizedMessage ?: "Síťová chyba"}"
            _gatewayStatus.value = GatewayStatus.FallbackMode(errorMsg, circuitOpen = false)
            Log.e(TAG, errorMsg, e)
            Pair(syncedTotal, errorMsg)
        }
    }

    /**
     * Dávková synchronizace zpráv na REST API Gateway PostgreSQL 17.
     * Při HTTP 429 okamžitě ukončí zbývající dávky a zachová neodeslané zprávy pro další pokus.
     */
    suspend fun syncBatchToGateway(records: List<OmnisRecord>): Pair<Int, String> = withContext(Dispatchers.IO) {
        if (com.example.data.DatabaseConfig.isTesting) {
            return@withContext Pair(records.size, "Úspěšně synchronizováno (MOCK)")
        }
        if (records.isEmpty()) {
            return@withContext Pair(0, "Žádné čekající záznamy k synchronizaci.")
        }

        _gatewayStatus.value = GatewayStatus.Synchronizing
        val opStartMs = System.currentTimeMillis()
        var syncedTotal = 0
        val token = resolveBearerToken()
        if (token.isNullOrBlank()) {
            val errMsg = "Vyžadováno přihlášení k OMNIS backendu."
            _gatewayStatus.value = GatewayStatus.FallbackMode(errMsg, circuitOpen = false)
            return@withContext Pair(0, errMsg)
        }

        try {
            val chunks = records.chunked(BATCH_SIZE)
            val syncMessagesUrl = DynamicRuntimeConfigManager.endpoint("sync_messages", "/api/v1/sync/messages")
            for (chunk in chunks) {
                val jsonArray = JSONArray()
                for (rec in chunk) {
                    val key = OmnisSyncOutboxEntity.deterministicKey(
                        entityType = "OMNIS_MESSAGE",
                        sessionId = rec.threadId,
                        timestamp = rec.timestamp,
                        content = rec.content
                    )
                    val obj = JSONObject().apply {
                        put("id", rec.id)
                        put("idempotency_key", key)
                        put("role", rec.role)
                        put("content", rec.content)
                        put("cognitive_process", rec.cognitiveProcess)
                        put("follow_up_questions", rec.followUpQuestions)
                        put("domain", rec.domain)
                        put("val_sys", rec.valSys)
                        put("val_econ", rec.valEcon)
                        put("val_psych", rec.valPsych)
                        put("val_eco", rec.valEco)
                        put("val_law", rec.valLaw)
                        put("val_sec", rec.valSec)
                        put("val_phys", rec.valPhys)
                        put("val_soc", rec.valSoc)
                        put("composite_score", rec.compositeScore)
                        put("defense_tier", rec.defenseTier)
                        put("defense_notes", rec.defenseNotes)
                        put("q_omnis_index", rec.qOmnisIndex)
                        put("quality_tier", rec.qualityTier)
                        put("confidence_score", rec.confidenceScore)
                        put("reliability_status", rec.reliabilityStatus)
                        put("is_glitch_triggered", rec.isGlitchTriggered)
                        rec.topologicalDiagnostic?.let { put("topological_diagnostic", it) }
                        rec.effectiveCommitmentHash?.let { put("audit_commitment_hash", it) }
                        rec.proofOfNecessity?.let { put("proof_of_necessity", it) }
                        put("suggested_clarifications", rec.suggestedClarifications)
                        rec.attachedImagePath?.let { put("attached_image_path", it) }
                        put("timestamp", rec.timestamp)
                        put("thread_id", rec.threadId)
                        put("thread_title", rec.threadTitle)
                        put("user_name", rec.userName)
                    }
                    jsonArray.put(obj)
                }

                val payload = JSONObject().apply {
                    put("messages", jsonArray)
                    put("client_version", com.example.BuildConfig.VERSION_NAME)
                }

                val body = payload.toString().toRequestBody("application/json".toMediaType())
                val reqBuilder = Request.Builder()
                    .url(syncMessagesUrl)
                    .header("User-Agent", "OMNIS-by-Suseto-Android/${com.example.BuildConfig.VERSION_NAME}")
                    .header("Authorization", "Bearer $token")
                    .post(body)

                httpClient.newCall(reqBuilder.build()).execute().use { response ->
                    val respBody = response.body?.string().orEmpty()
                    val telemetry = HttpResponseTelemetryParser.fromOkHttpResponse(response, respBody)
                    when {
                        response.isSuccessful -> {
                            syncedTotal += chunk.size
                        }
                        response.code == 429 -> {
                            val retrySec = telemetry.retryAfterSeconds ?: HttpResponseTelemetryParser.DEFAULT_429_RETRY_AFTER_SEC
                            val errMsg = "Synchronizace zpráv pozastavena (HTTP 429, Retry-After: ${retrySec}s)."
                            _gatewayStatus.value = GatewayStatus.FallbackMode(errMsg, circuitOpen = false)
                            return@withContext Pair(syncedTotal, errMsg)
                        }
                        else -> {
                            throw IllegalStateException("Chyba synchronizace dávky (HTTP ${response.code})")
                        }
                    }
                }
                yield()
            }

            val elapsedMs = (System.currentTimeMillis() - opStartMs).coerceAtLeast(1L)
            val successMsg = "Úspěšně synchronizováno $syncedTotal zpráv do PostgreSQL 17."
            _gatewayStatus.value = GatewayStatus.Connected(elapsedMs, successMsg)
            _isCloudOnline.value = true
            Pair(syncedTotal, successMsg)
        } catch (e: Exception) {
            // PROČ: Selhání dávkové synchronizace na pozadí nesmí signalizovat otevřený chatový jistič.
            isCircuitBreakerOpen = false
            val errorMsg = "Synchronizace na pozadí odložena: ${e.localizedMessage ?: "Síťová chyba"}"
            _gatewayStatus.value = GatewayStatus.FallbackMode(errorMsg, circuitOpen = false)
            Log.w(TAG, errorMsg, e)
            Pair(syncedTotal, errorMsg)
        }
    }
}
