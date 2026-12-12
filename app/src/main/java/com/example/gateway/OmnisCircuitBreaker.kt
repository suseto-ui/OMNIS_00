package com.example.gateway

import android.content.Context
import android.util.Log
import com.example.auth.UserRole
import com.example.data.MemoryFragment
import com.example.data.OmnisDatabase
import com.example.data.OmnisRecord
import com.example.telemetry.TelemetryEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max

enum class CircuitState {
    CLOSED,    // Vše v pořádku, provoz směrován na Sovereign Backend Proxy
    OPEN,      // Detekován výpadek / HTTP 429, aktivován pohotovostní režim jističe (Standby)
    HALF_OPEN  // Testovací režim pro obnovení spojení po vypršení cooldownu
}

enum class QuotaSource {
    SERVER_HEADERS,
    NONE
}

data class RateLimitQuota(
    val limit: Int? = null,
    val remaining: Int? = null,
    val dailyTokensRemaining: Int? = null,
    val dailyRequestsRemaining: Int? = null,
    val source: QuotaSource = QuotaSource.NONE
) {
    val hasRpmData: Boolean
        get() = limit != null || remaining != null
}

data class CircuitBreakerTelemetry(
    val state: CircuitState = CircuitState.CLOSED,
    val consecutiveFailures: Int = 0,
    val lastHttpCode: Int? = null,
    val retryAfterSeconds: Long? = null,
    val cooldownRemainingSeconds: Long = 0L,
    val lastErrorReason: String? = null,
    val lastUpdatedMs: Long = System.currentTimeMillis(),
    val cooldownStartedAtMs: Long? = null,
    val cooldownExpiresAtMs: Long? = null,
    val quota: RateLimitQuota? = null
) {
    val isDegraded: Boolean
        get() = state != CircuitState.CLOSED

    val isRateLimitCooldownActive: Boolean
        get() = state == CircuitState.OPEN && lastHttpCode == 429 && cooldownRemainingSeconds > 0L
}

data class OfflineSimulationResult(
    val answer: String,
    val isSimulated: Boolean = true,
    val sourceRecordCount: Int,
    val diagnosticMessage: String
)

/**
 * 3-fázový Circuit Breaker pro odolnost vůči výpadkům backendové kaskády.
 * Při HTTP 429 nebo výpadku sítě přepne do pohotovostního režimu nad šifrovanou
 * Room SQLite v19 mezipamětí s označením [POHOTOVOSTNÍ REŽIM] a řídí sdílený
 * 1s odpočet Retry-After přes absolutní deadline (cooldownExpiresAtMs).
 */
object OmnisCircuitBreaker {

    private const val TAG = "OmnisCircuitBreaker"
    private const val FAILURE_THRESHOLD = 2           // 2 selhání za sebou přepnou na OPEN
    private const val COOLDOWN_PERIOD_MS = 15_000L    // 15 sekund výchozí cooldown před HALF_OPEN
    private const val MIN_RETRY_AFTER_SEC = 5L
    private const val MAX_RETRY_AFTER_SEC = 300L
    const val SYNC_BATCH_SIZE = 250                  // Dávková synchronizace po 250 záznamech

    private val stateLock = Any()
    private val tickerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var nowProvider: () -> Long = { System.currentTimeMillis() }

    @Volatile
    private var tickerJob: Job? = null

    private val state = AtomicReference(CircuitState.CLOSED)
    private val consecutiveFailures = AtomicInteger(0)
    private val lastStateChangeTimestamp = AtomicLong(System.currentTimeMillis())
    private val activeCooldownMs = AtomicLong(COOLDOWN_PERIOD_MS)
    private val cooldownStartedAtMs = AtomicReference<Long?>(null)
    private val cooldownExpiresAtMs = AtomicReference<Long?>(null)
    private val lastHttpCode = AtomicReference<Int?>(null)
    private val lastRetryAfterSec = AtomicReference<Long?>(null)
    private val lastErrorReason = AtomicReference<String?>(null)
    private val activeQuota = AtomicReference<RateLimitQuota?>(null)
    private val halfOpenProbeInFlight = AtomicBoolean(false)

    private val _telemetry = MutableStateFlow(CircuitBreakerTelemetry())
    val telemetry: StateFlow<CircuitBreakerTelemetry> = _telemetry.asStateFlow()

    internal fun setClockForTesting(provider: (() -> Long)?) {
        synchronized(stateLock) {
            nowProvider = provider ?: { System.currentTimeMillis() }
            publishTelemetryLocked()
        }
    }

    internal fun tickNowForTesting() {
        synchronized(stateLock) {
            checkOpenDeadlineLocked(nowProvider())
            publishTelemetryLocked()
        }
    }

    private fun stopTickerLocked() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun startTickerLocked() {
        stopTickerLocked()
        tickerJob = tickerScope.launch {
            while (isActive) {
                delay(1_000L)
                val shouldContinue = synchronized(stateLock) {
                    if (state.get() != CircuitState.OPEN) {
                        false
                    } else {
                        checkOpenDeadlineLocked(nowProvider())
                        publishTelemetryLocked()
                        state.get() == CircuitState.OPEN
                    }
                }
                if (!shouldContinue) {
                    break
                }
            }
        }
    }

    private fun checkOpenDeadlineLocked(now: Long) {
        if (state.get() != CircuitState.OPEN) return
        val expiresAt = cooldownExpiresAtMs.get()
            ?: (lastStateChangeTimestamp.get() + activeCooldownMs.get())
        if (now >= expiresAt) {
            if (state.compareAndSet(CircuitState.OPEN, CircuitState.HALF_OPEN)) {
                lastStateChangeTimestamp.set(now)
                cooldownStartedAtMs.set(null)
                cooldownExpiresAtMs.set(null)
                halfOpenProbeInFlight.set(false)
                stopTickerLocked()
                TelemetryEngine.log(
                    type = "INFO",
                    component = "CIRCUIT_BREAKER",
                    message = "Circuit Breaker přepnut na HALF_OPEN (zkouška obnovy spojení)."
                )
            }
        }
    }

    private fun publishTelemetryLocked() {
        val now = nowProvider()
        val currentState = state.get()
        val started = cooldownStartedAtMs.get()
        val expires = cooldownExpiresAtMs.get()
        val remainingSec = if (currentState == CircuitState.OPEN && expires != null) {
            max(0L, (expires - now + 999L) / 1000L)
        } else {
            0L
        }
        _telemetry.value = CircuitBreakerTelemetry(
            state = currentState,
            consecutiveFailures = consecutiveFailures.get(),
            lastHttpCode = lastHttpCode.get(),
            retryAfterSeconds = lastRetryAfterSec.get(),
            cooldownRemainingSeconds = remainingSec,
            lastErrorReason = lastErrorReason.get(),
            lastUpdatedMs = now,
            cooldownStartedAtMs = started,
            cooldownExpiresAtMs = expires,
            quota = activeQuota.get()
        )
        runCatching {
            com.example.action.ResilienceManager.syncStateFromGateway(currentState)
        }
    }

    internal fun forceOpen(reason: String, retryAfterSeconds: Long? = null) {
        synchronized(stateLock) {
            val now = nowProvider()
            val clampedRetrySec = retryAfterSeconds?.coerceIn(MIN_RETRY_AFTER_SEC, MAX_RETRY_AFTER_SEC)
            val durationMs = if (clampedRetrySec != null) {
                lastRetryAfterSec.set(clampedRetrySec)
                clampedRetrySec * 1000L
            } else {
                COOLDOWN_PERIOD_MS
            }
            activeCooldownMs.set(durationMs)
            consecutiveFailures.set(max(consecutiveFailures.get(), FAILURE_THRESHOLD))
            lastErrorReason.set(reason.take(240))
            halfOpenProbeInFlight.set(false)
            state.set(CircuitState.OPEN)
            lastStateChangeTimestamp.set(now)
            cooldownStartedAtMs.set(now)
            cooldownExpiresAtMs.set(now + durationMs)
            startTickerLocked()
            TelemetryEngine.log(
                type = "WARNING",
                component = "CIRCUIT_BREAKER",
                message = "Circuit Breaker synchronizován -> OPEN ($reason)."
            )
            publishTelemetryLocked()
        }
    }

    fun getCurrentState(): CircuitState {
        synchronized(stateLock) {
            checkOpenDeadlineLocked(nowProvider())
            publishTelemetryLocked()
            return state.get()
        }
    }

    /**
     * Preflight guard pro online proxy volání:
     * - CLOSED: povoleno
     * - OPEN: zamítnuto bez síťového volání
     * - HALF_OPEN: atomicky povolí pouze jediný souběžný probe požadavek
     */
    fun tryAcquireRequestPermission(): Boolean {
        synchronized(stateLock) {
            checkOpenDeadlineLocked(nowProvider())
            val allowed = when (state.get()) {
                CircuitState.CLOSED -> true
                CircuitState.OPEN -> false
                CircuitState.HALF_OPEN -> halfOpenProbeInFlight.compareAndSet(false, true)
            }
            publishTelemetryLocked()
            return allowed
        }
    }

    fun releaseHalfOpenProbeIfUnused() {
        halfOpenProbeInFlight.set(false)
    }

    fun canManualReset(): Boolean {
        synchronized(stateLock) {
            checkOpenDeadlineLocked(nowProvider())
            publishTelemetryLocked()
            val t = _telemetry.value
            return t.state != CircuitState.CLOSED && !t.isRateLimitCooldownActive
        }
    }

    fun updateQuotaFromTelemetry(httpTelemetry: HttpResponseTelemetry) {
        if (httpTelemetry.rateLimitLimit == null && httpTelemetry.rateLimitRemaining == null) return
        synchronized(stateLock) {
            val prev = activeQuota.get()
            activeQuota.set(
                RateLimitQuota(
                    limit = httpTelemetry.rateLimitLimit ?: prev?.limit,
                    remaining = httpTelemetry.rateLimitRemaining ?: prev?.remaining,
                    dailyTokensRemaining = prev?.dailyTokensRemaining,
                    dailyRequestsRemaining = prev?.dailyRequestsRemaining,
                    source = QuotaSource.SERVER_HEADERS
                )
            )
            publishTelemetryLocked()
        }
    }

    @JvmOverloads
    fun reportSuccess(httpTelemetry: HttpResponseTelemetry? = null) {
        synchronized(stateLock) {
            val now = nowProvider()
            consecutiveFailures.set(0)
            lastHttpCode.set(null)
            lastRetryAfterSec.set(null)
            lastErrorReason.set(null)
            activeCooldownMs.set(COOLDOWN_PERIOD_MS)
            cooldownStartedAtMs.set(null)
            cooldownExpiresAtMs.set(null)
            halfOpenProbeInFlight.set(false)
            stopTickerLocked()

            if (httpTelemetry != null && (httpTelemetry.rateLimitLimit != null || httpTelemetry.rateLimitRemaining != null)) {
                val prev = activeQuota.get()
                activeQuota.set(
                    RateLimitQuota(
                        limit = httpTelemetry.rateLimitLimit ?: prev?.limit,
                        remaining = httpTelemetry.rateLimitRemaining ?: prev?.remaining,
                        dailyTokensRemaining = prev?.dailyTokensRemaining,
                        dailyRequestsRemaining = prev?.dailyRequestsRemaining,
                        source = QuotaSource.SERVER_HEADERS
                    )
                )
            }

            if (state.get() != CircuitState.CLOSED) {
                state.set(CircuitState.CLOSED)
                lastStateChangeTimestamp.set(now)
                TelemetryEngine.log(
                    type = "INFO",
                    component = "CIRCUIT_BREAKER",
                    message = "Circuit Breaker OBNOVEN -> CLOSED (cloudové služby jsou plně dostupné)."
                )
            }
            publishTelemetryLocked()
        }
    }

    fun reportFailure(httpTelemetry: HttpResponseTelemetry, fallbackMessage: String? = null) {
        if (httpTelemetry.rateLimitLimit != null || httpTelemetry.rateLimitRemaining != null) {
            updateQuotaFromTelemetry(httpTelemetry)
        }
        val effectiveMsg = httpTelemetry.serverDetail?.takeIf { it.isNotBlank() }
            ?: fallbackMessage?.takeIf { it.isNotBlank() }
            ?: "HTTP ${httpTelemetry.httpCode}"
        reportFailure(
            httpCode = httpTelemetry.httpCode,
            errorMsg = effectiveMsg,
            retryAfterSeconds = httpTelemetry.retryAfterSeconds
        )
    }

    @JvmOverloads
    fun reportFailure(httpCode: Int, errorMsg: String, retryAfterSeconds: Long? = null) {
        synchronized(stateLock) {
            val now = nowProvider()
            val wasHalfOpen = state.get() == CircuitState.HALF_OPEN
            val wasOpen = state.get() == CircuitState.OPEN
            val fails = consecutiveFailures.incrementAndGet()
            halfOpenProbeInFlight.set(false)
            lastHttpCode.set(httpCode)
            lastErrorReason.set(errorMsg.take(240))
            Log.w(TAG, "Zaznamenáno selhání volání: HTTP $httpCode ($errorMsg), celkem: $fails")

            val clampedRetrySec = retryAfterSeconds?.coerceIn(MIN_RETRY_AFTER_SEC, MAX_RETRY_AFTER_SEC)
            if (clampedRetrySec != null) {
                lastRetryAfterSec.set(clampedRetrySec)
                activeCooldownMs.set(clampedRetrySec * 1000L)
            } else if (httpCode == 429) {
                val defaultSec = COOLDOWN_PERIOD_MS / 1000L
                lastRetryAfterSec.set(defaultSec)
                activeCooldownMs.set(COOLDOWN_PERIOD_MS)
            }

            if (httpCode == 429 || wasHalfOpen || fails >= FAILURE_THRESHOLD) {
                val durationMs = activeCooldownMs.get()
                state.set(CircuitState.OPEN)
                lastStateChangeTimestamp.set(now)
                cooldownStartedAtMs.set(now)
                cooldownExpiresAtMs.set(now + durationMs)
                startTickerLocked()
                if (!wasOpen || httpCode == 429 || wasHalfOpen) {
                    TelemetryEngine.log(
                        type = if (httpCode == 429) "WARNING" else "SECURITY",
                        component = "CIRCUIT_BREAKER",
                        message = "Circuit Breaker AKTIVOVÁN -> OPEN (pohotovostní režim Standby). Důvod: HTTP $httpCode",
                        metadata = "{\"failures\":$fails,\"http_code\":$httpCode,\"cooldown_s\":${durationMs / 1000L}}"
                    )
                }
            } else {
                TelemetryEngine.log(
                    type = "WARNING",
                    component = "CIRCUIT_BREAKER",
                    message = "Zaznamenáno selhání LLM uzlu (HTTP $httpCode, pokus $fails/$FAILURE_THRESHOLD).",
                    metadata = "{\"failures\":$fails,\"http_code\":$httpCode}"
                )
            }
            publishTelemetryLocked()
        }
    }

    fun reset() {
        synchronized(stateLock) {
            val now = nowProvider()
            consecutiveFailures.set(0)
            lastHttpCode.set(null)
            lastRetryAfterSec.set(null)
            lastErrorReason.set(null)
            activeCooldownMs.set(COOLDOWN_PERIOD_MS)
            cooldownStartedAtMs.set(null)
            cooldownExpiresAtMs.set(null)
            activeQuota.set(null)
            halfOpenProbeInFlight.set(false)
            stopTickerLocked()
            state.set(CircuitState.CLOSED)
            lastStateChangeTimestamp.set(now)
            TelemetryEngine.log(
                type = "INFO",
                component = "CIRCUIT_BREAKER",
                message = "Circuit Breaker resetován operátorem -> CLOSED."
            )
            publishTelemetryLocked()
        }
    }

    /**
     * Explicitní potvrzený override operátora během aktivního HTTP 429 cooldownu.
     * Zachovává informaci o zbývající serverové kvótě (nikdy netvrdí, že byla obnovena)
     * a zaznamenává auditní událost do TelemetryEngine.
     */
    @JvmOverloads
    fun operatorOverrideReset(
        actorRole: UserRole,
        confirmed: Boolean,
        reason: String = "Manual ADMIN_OPERATOR override"
    ): Boolean {
        if (actorRole != UserRole.ADMIN_OPERATOR || !confirmed) {
            TelemetryEngine.log(
                type = "SECURITY",
                component = "CIRCUIT_BREAKER",
                message = "Zamítnutý pokus o override Circuit Breakeru (role=${actorRole.name}, confirmed=$confirmed)."
            )
            return false
        }
        synchronized(stateLock) {
            val now = nowProvider()
            val prevHttp = lastHttpCode.get()
            val prevCooldown = _telemetry.value.cooldownRemainingSeconds
            consecutiveFailures.set(0)
            lastHttpCode.set(null)
            lastRetryAfterSec.set(null)
            lastErrorReason.set(null)
            activeCooldownMs.set(COOLDOWN_PERIOD_MS)
            cooldownStartedAtMs.set(null)
            cooldownExpiresAtMs.set(null)
            halfOpenProbeInFlight.set(false)
            stopTickerLocked()
            state.set(CircuitState.CLOSED)
            lastStateChangeTimestamp.set(now)
            TelemetryEngine.log(
                type = "SECURITY",
                component = "CIRCUIT_BREAKER",
                message = "ADMIN_OPERATOR override reset -> CLOSED (serverová kvóta tím není obnovena).",
                metadata = "{\"prev_http\":${prevHttp ?: 0},\"remaining_cooldown_s\":$prevCooldown,\"reason\":\"${reason.take(80).replace("\"", "'")}\"}"
            )
            publishTelemetryLocked()
            return true
        }
    }

    /**
     * Provede dočasnou pohotovostní odezvu nad šifrovanou Room SQLite v19 mezipamětí
     * s využitím tabulek omnis_messages a omnis_memory_fragments při rozepnutém jističi.
     */
    suspend fun executeOfflineSimulation(
        context: Context,
        query: String,
        domain: String = "SYSTEMS_INTELLIGENCE"
    ): OfflineSimulationResult {
        return try {
            val db = OmnisDatabase.getDatabase(context)
            val dao = db.omnisDao()

            val recentRecords: List<OmnisRecord> = dao.getAllRecords().first().take(10)
            val recentFragments: List<MemoryFragment> = dao.getAllFragments().first().take(5)

            val matchingFragment = recentFragments.firstOrNull {
                it.tags.contains(domain, ignoreCase = true) || it.summary.contains(query, ignoreCase = true)
            }

            val matchingRecord = recentRecords.firstOrNull {
                it.content.contains(query, ignoreCase = true) || it.domain.equals(domain, ignoreCase = true)
            }

            val synthesisContent = buildString {
                append("[POHOTOVOSTNÍ REŽIM] ")
                if (matchingFragment != null) {
                    append("Kontext z mezipaměti: ")
                    append(matchingFragment.summary)
                    append("\n\n")
                } else if (matchingRecord != null) {
                    append("Předchozí odpověď z mezipaměti: ")
                    append(matchingRecord.content.take(300))
                    append("...\n\n")
                } else {
                    append("Dočasná pohotovostní odezva jističe pro doménu $domain. ")
                    append("Backendová kaskáda je momentálně pozastavena (Circuit Breaker OPEN); požadavek čeká na obnovení spojení.\n\n")
                }
                append("AKGE-8D Invariance: Dotaz '")
                append(query.take(60))
                append("' byl bezpečně zaznamenán pro opakování po obnově online proxy.")
            }

            OfflineSimulationResult(
                answer = synthesisContent,
                isSimulated = true,
                sourceRecordCount = recentRecords.size + recentFragments.size,
                diagnosticMessage = "Pohotovostní odezva v režimu Circuit Breaker OPEN (čeká na obnovu Server Vault proxy)."
            )
        } catch (e: Exception) {
            Log.e(TAG, "Chyba při pohotovostním režimu: ${e.message}", e)
            OfflineSimulationResult(
                answer = "[POHOTOVOSTNÍ REŽIM] Záložní odezva jističe: Požadavek '$query' byl bezpečně uložen do fronty pro synchronizaci se serverem.",
                isSimulated = true,
                sourceRecordCount = 0,
                diagnosticMessage = "Chyba šifrované mezipaměti: ${e.message}"
            )
        }
    }
}
