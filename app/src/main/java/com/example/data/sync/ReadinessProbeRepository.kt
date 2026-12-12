package com.example.data.sync

import android.util.Log
import com.example.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

enum class BackendReadinessStatus {
    READY,
    DEGRADED_503,
    UNREACHABLE,
    UNKNOWN
}

data class BackendReadiness(
    val status: BackendReadinessStatus = BackendReadinessStatus.UNKNOWN,
    val databaseHealthy: Boolean? = null,
    val vaultLoaded: Boolean? = null,
    val migrationsApplied: Boolean? = null,
    val reasons: List<String> = emptyList(),
    val checkedAtMs: Long? = null,
    val latencyMs: Long? = null,
    val detailMessage: String? = null,
    val legacyHealthFallbackUsed: Boolean = false
)

/**
 * Sdílený repozitář pro sondu připravenosti backendu (`GET /readyz`, fallback `GET /healthz` jen při 404).
 * Nikdy přímo nerestartuje ani neuzavírá inferenční `OmnisCircuitBreaker`.
 */
object ReadinessProbeRepository {

    private const val TAG = "ReadinessProbeRepo"
    private const val NORMAL_POLL_INTERVAL_MS = 30_000L
    private const val DEGRADED_POLL_INTERVAL_MS = 10_000L

    private val defaultClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    @Volatile
    private var overrideClient: OkHttpClient? = null

    @Volatile
    private var nowProvider: () -> Long = { System.currentTimeMillis() }

    @Volatile
    private var pollingJob: Job? = null

    private val _readiness = MutableStateFlow(BackendReadiness())
    val readiness: StateFlow<BackendReadiness> = _readiness.asStateFlow()

    internal fun setHttpClientForTesting(client: OkHttpClient?) {
        overrideClient = client
    }

    internal fun setClockForTesting(clock: (() -> Long)?) {
        nowProvider = clock ?: { System.currentTimeMillis() }
    }

    internal fun setReadinessForTesting(value: BackendReadiness) {
        _readiness.value = value
    }

    internal fun resetForTesting() {
        stopForegroundPolling()
        overrideClient = null
        nowProvider = { System.currentTimeMillis() }
        _readiness.value = BackendReadiness()
    }

    fun startForegroundPolling(
        scope: CoroutineScope,
        baseUrlProvider: () -> String = { com.example.config.DynamicRuntimeConfigManager.backendBaseUrl() }
    ) {
        if (pollingJob?.isActive == true) return
        pollingJob = scope.launch {
            while (isActive) {
                val result = probeReadiness(baseUrlProvider())
                val nextDelay = when (result.status) {
                    BackendReadinessStatus.DEGRADED_503,
                    BackendReadinessStatus.UNREACHABLE -> DEGRADED_POLL_INTERVAL_MS
                    BackendReadinessStatus.READY,
                    BackendReadinessStatus.UNKNOWN -> NORMAL_POLL_INTERVAL_MS
                }
                delay(nextDelay)
            }
        }
    }

    fun stopForegroundPolling() {
        pollingJob?.cancel()
        pollingJob = null
    }

    suspend fun probeReadiness(
        baseUrl: String = com.example.config.DynamicRuntimeConfigManager.backendBaseUrl()
    ): BackendReadiness = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trimEnd('/')
        if (cleanBase.isBlank() || cleanBase.contains("placeholder", ignoreCase = true)) {
            val unconfigured = BackendReadiness(
                status = BackendReadinessStatus.UNKNOWN,
                checkedAtMs = nowProvider(),
                detailMessage = "Backend URL is not configured"
            )
            _readiness.value = unconfigured
            return@withContext unconfigured
        }

        val client = overrideClient ?: defaultClient
        val startedAt = nowProvider()

        try {
            val readyReq = Request.Builder()
                .url("$cleanBase/readyz")
                .header("User-Agent", "OMNIS-by-Suseto-Android/${BuildConfig.VERSION_NAME}")
                .header("Accept", "application/json")
                .get()
                .build()

            client.newCall(readyReq).execute().use { response ->
                val latency = (nowProvider() - startedAt).coerceAtLeast(0L)
                val rawBody = response.body?.string().orEmpty()

                val parsed = when (response.code) {
                    200 -> parseReady200(rawBody, nowProvider(), latency)
                    404 -> probeLegacyHealthzFallback(client, cleanBase, startedAt)
                    503 -> parseDegraded503(rawBody, nowProvider(), latency)
                    in 500..599 -> BackendReadiness(
                        status = BackendReadinessStatus.DEGRADED_503,
                        checkedAtMs = nowProvider(),
                        latencyMs = latency,
                        detailMessage = "Readiness endpoint returned HTTP ${response.code}"
                    )
                    else -> BackendReadiness(
                        status = BackendReadinessStatus.UNREACHABLE,
                        checkedAtMs = nowProvider(),
                        latencyMs = latency,
                        detailMessage = "Unexpected readiness HTTP ${response.code}"
                    )
                }
                _readiness.value = parsed
                parsed
            }
        } catch (e: Exception) {
            val latency = (nowProvider() - startedAt).coerceAtLeast(0L)
            val err = e.localizedMessage?.take(180) ?: e.javaClass.simpleName
            runCatching { Log.w(TAG, "Readiness probe /readyz unreachable: $err") }
            val unreachable = BackendReadiness(
                status = BackendReadinessStatus.UNREACHABLE,
                checkedAtMs = nowProvider(),
                latencyMs = latency,
                detailMessage = err
            )
            _readiness.value = unreachable
            unreachable
        }
    }

    private fun parseReady200(rawBody: String, checkedAt: Long, latencyMs: Long): BackendReadiness {
        return try {
            val json = JSONObject(rawBody)
            val dbStr = json.optString("database", "")
            val vaultStr = json.optString("vault", "")
            val migStr = json.optString("migrations", "")
            val dbOk = if (dbStr.isNotBlank()) dbStr.equals("connected", ignoreCase = true) else null
            val vaultOk = if (vaultStr.isNotBlank()) vaultStr.equals("loaded", ignoreCase = true) else null
            val migOk = if (migStr.isNotBlank()) migStr.equals("applied", ignoreCase = true) else null
            val version = json.optString("version", "").takeIf { it.isNotBlank() }

            BackendReadiness(
                status = BackendReadinessStatus.READY,
                databaseHealthy = dbOk,
                vaultLoaded = vaultOk,
                migrationsApplied = migOk,
                reasons = emptyList(),
                checkedAtMs = checkedAt,
                latencyMs = latencyMs,
                detailMessage = if (version != null) "Backend v$version ready" else "Backend ready",
                legacyHealthFallbackUsed = false
            )
        } catch (_: Exception) {
            BackendReadiness(
                status = BackendReadinessStatus.READY,
                databaseHealthy = null,
                vaultLoaded = null,
                migrationsApplied = null,
                checkedAtMs = checkedAt,
                latencyMs = latencyMs,
                detailMessage = "Backend ready",
                legacyHealthFallbackUsed = false
            )
        }
    }

    private fun parseDegraded503(rawBody: String, checkedAt: Long, latencyMs: Long): BackendReadiness {
        val reasons = mutableListOf<String>()
        try {
            val json = JSONObject(rawBody)
            val arr = json.optJSONArray("reasons")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { reasons.add(it) }
                }
            }
        } catch (_: Exception) {
        }

        val hasReasons = reasons.isNotEmpty()
        val dbOk = if (hasReasons) {
            !reasons.contains("database_query_failed") && !reasons.contains("database_mock_or_unconfigured")
        } else null
        val vaultOk = if (hasReasons) !reasons.contains("vault_not_loaded") else null
        val migOk = if (hasReasons) !reasons.contains("migrations_not_applied") else null

        val detail = if (hasReasons) {
            "Backend not ready: ${reasons.joinToString(", ")}"
        } else {
            "Backend not ready (HTTP 503)"
        }

        return BackendReadiness(
            status = BackendReadinessStatus.DEGRADED_503,
            databaseHealthy = dbOk,
            vaultLoaded = vaultOk,
            migrationsApplied = migOk,
            reasons = reasons,
            checkedAtMs = checkedAt,
            latencyMs = latencyMs,
            detailMessage = detail,
            legacyHealthFallbackUsed = false
        )
    }

    private fun probeLegacyHealthzFallback(
        client: OkHttpClient,
        cleanBase: String,
        startedAt: Long
    ): BackendReadiness {
        return try {
            val healthReq = Request.Builder()
                .url("$cleanBase/healthz")
                .header("User-Agent", "OMNIS-by-Suseto-Android/${BuildConfig.VERSION_NAME}")
                .header("Accept", "application/json")
                .get()
                .build()

            client.newCall(healthReq).execute().use { resp ->
                val latency = (nowProvider() - startedAt).coerceAtLeast(0L)
                when {
                    resp.isSuccessful -> BackendReadiness(
                        status = BackendReadinessStatus.READY,
                        databaseHealthy = null,
                        vaultLoaded = null,
                        migrationsApplied = null,
                        checkedAtMs = nowProvider(),
                        latencyMs = latency,
                        detailMessage = "Legacy /healthz fallback (subsystems unverified)",
                        legacyHealthFallbackUsed = true
                    )
                    resp.code in 500..599 -> BackendReadiness(
                        status = BackendReadinessStatus.DEGRADED_503,
                        databaseHealthy = null,
                        vaultLoaded = null,
                        migrationsApplied = null,
                        checkedAtMs = nowProvider(),
                        latencyMs = latency,
                        detailMessage = "Legacy /healthz returned HTTP ${resp.code}",
                        legacyHealthFallbackUsed = true
                    )
                    else -> BackendReadiness(
                        status = BackendReadinessStatus.UNREACHABLE,
                        databaseHealthy = null,
                        vaultLoaded = null,
                        migrationsApplied = null,
                        checkedAtMs = nowProvider(),
                        latencyMs = latency,
                        detailMessage = "Legacy /healthz returned HTTP ${resp.code}",
                        legacyHealthFallbackUsed = true
                    )
                }
            }
        } catch (e: Exception) {
            val latency = (nowProvider() - startedAt).coerceAtLeast(0L)
            BackendReadiness(
                status = BackendReadinessStatus.UNREACHABLE,
                checkedAtMs = nowProvider(),
                latencyMs = latency,
                detailMessage = e.localizedMessage?.take(180) ?: "Legacy /healthz unreachable",
                legacyHealthFallbackUsed = true
            )
        }
    }
}
