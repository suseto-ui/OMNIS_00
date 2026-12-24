package com.example.api

import android.util.Log
import com.example.BuildConfig
import com.example.auth.OmnisAuthService
import com.example.auth.UserRole
import com.example.config.DynamicRuntimeConfigManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Diagnostický stav serverového trezoru a LLM proxy brány (Zero-Secret režim).
 */
enum class GeminiKeyStatus {
    VALID_ACTIVE,           // HTTP 200 OK, proxy i serverový trezor aktivní
    CREDITS_DEPLETED_402,   // HTTP 402 Payment Required - vyčerpán kredit
    RATE_LIMITED_429,       // HTTP 429 Too Many Requests - překročen limit
    INVALID_KEY_400_403,    // HTTP 400/403 - neplatný klíč na serveru nebo nepovolený přístup
    SERVER_ERROR_5XX,       // HTTP 500+ - chyba backendu nebo providera
    NETWORK_ERROR,          // IOException / timeout / bez připojení k síti
    NOT_CONFIGURED          // Chybí přihlášení nebo aktivní serverový slot
}

data class KeyFormatValidationResult(
    val slot: Int = 1,
    val slotName: String = "Server Vault Slot 1",
    val isPresent: Boolean,
    val isPlaceholder: Boolean,
    val hasValidPrefix: Boolean,
    val hasStandardLength: Boolean,
    val length: Int,
    val maskedKey: String,
    val isValidFormat: Boolean,
    val warningLevel: WarningLevel,
    val warningTitle: String,
    val warningMessage: String,
    val checklistItems: List<KeyChecklistItem>
)

enum class WarningLevel {
    OK,         // Klíč nebo serverový slot aktivní a v pořádku
    WARNING,    // Odchylka ve formátu vstupu nebo neúplný stav
    CRITICAL    // Chybějící klíč, placeholder nebo nepřihlášená relace
}

data class KeyChecklistItem(
    val title: String,
    val isPassed: Boolean,
    val detail: String
)

data class GeminiPingLogEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: String = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date()),
    val targetEndpoint: String,
    val httpCode: Int?,
    val latencyMs: Long,
    val status: GeminiKeyStatus,
    val statusBadge: String,
    val details: String,
    val payloadSnippet: String? = null
)

data class GeminiDiagnosticReport(
    val isConfigured: Boolean,
    val isPlaceholder: Boolean,
    val maskedKey: String,
    val keyLength: Int,
    val status: GeminiKeyStatus,
    val httpCode: Int?,
    val latencyMs: Long,
    val statusTitle: String,
    val statusDescription: String,
    val quotaState: String,
    val discoveredModels: List<String>,
    val recommendation: String,
    val rawResponseSnippet: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
    val keySlot: Int = 1,
    val totalActiveKeysInPool: Int = 1
)

object GeminiDiagnosticService {
    private const val TAG = "GeminiDiagnosticService"

    private val _pingLogs = MutableStateFlow<List<GeminiPingLogEntry>>(emptyList())
    val pingLogs: StateFlow<List<GeminiPingLogEntry>> = _pingLogs.asStateFlow()

    private val _latestReport = MutableStateFlow<GeminiDiagnosticReport?>(null)
    val latestReport: StateFlow<GeminiDiagnosticReport?> = _latestReport.asStateFlow()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun clearLogs() {
        _pingLogs.value = emptyList()
    }

    private fun addLog(entry: GeminiPingLogEntry) {
        val current = _pingLogs.value.toMutableList()
        current.add(0, entry)
        _pingLogs.value = if (current.size > 50) current.take(50) else current
    }

    /**
     * Ověří dostupnost backendové AI proxy (/api/v1/inference/cascade/status) a stav serverového trezoru.
     * V Zero-Secret architektuře se v APK nikdy nepoužívají přímé klíče.
     */
    suspend fun diagnoseApiKey(customKey: String? = null): GeminiDiagnosticReport = withContext(Dispatchers.IO) {
        val session = OmnisAuthService.currentSession.value
        val token = session?.token?.takeIf { it.isNotBlank() }

        if (token == null) {
            val report = GeminiDiagnosticReport(
                isConfigured = false,
                isPlaceholder = false,
                maskedKey = "[VYŽADOVÁNO PŘIHLÁŠENÍ]",
                keyLength = 0,
                status = GeminiKeyStatus.NOT_CONFIGURED,
                httpCode = 401,
                latencyMs = 0L,
                statusTitle = "VYŽADOVÁNO PŘIHLÁŠENÍ K BACKENDU",
                statusDescription = "V Zero-Secret režimu jsou API klíče i modely dostupné až po ověření JWT relace na OMNIS backendu.",
                quotaState = "Uzamčeno před přihlášením",
                discoveredModels = emptyList(),
                recommendation = "Přihlaste se do OMNIS účtu. Administrátoři následně spravují klíče v Serverovém Trezoru.",
                rawResponseSnippet = null,
                keySlot = 1,
                totalActiveKeysInPool = 0
            )
            _latestReport.value = report
            addLog(
                GeminiPingLogEntry(
                    targetEndpoint = "GET /api/v1/inference/cascade/status",
                    httpCode = 401,
                    latencyMs = 0L,
                    status = GeminiKeyStatus.NOT_CONFIGURED,
                    statusBadge = "AUTH REQUIRED",
                    details = report.statusDescription,
                    payloadSnippet = null
                )
            )
            return@withContext report
        }

        if (session.role == UserRole.ADMIN_OPERATOR) {
            DynamicRuntimeConfigManager.fetchAdminVaultKeys(token)
        }
        val boot = DynamicRuntimeConfigManager.bootstrapConfig.value
            ?: DynamicRuntimeConfigManager.hydrateAfterLogin(token)
        val vaultEntries = boot?.adminVaultSummary.orEmpty()
        val activeVaultCount = vaultEntries.count { it.isActive }
        val models = boot?.models?.map { it.modelId }.orEmpty()
        val maskedSummary = vaultEntries.firstOrNull { it.isActive }?.maskedPreview ?: "[SERVER-VAULT]"

        val statusUrl = "${DynamicRuntimeConfigManager.backendBaseUrl()}/api/v1/inference/cascade/status"
        val startTime = System.currentTimeMillis()
        try {
            val request = Request.Builder()
                .url(statusUrl)
                .header("Authorization", "Bearer $token")
                .get()
                .build()

            httpClient.newCall(request).execute().use { response ->
                val latency = System.currentTimeMillis() - startTime
                val code = response.code
                val bodyStr = sanitizeDiagnosticText(response.body?.string().orEmpty(), customKey.orEmpty())

                val report = if (code == 200) {
                    val primarySnippet = bodyStr.take(180).ifBlank { "Backend Cascade Active" }
                    GeminiDiagnosticReport(
                        isConfigured = true,
                        isPlaceholder = false,
                        maskedKey = maskedSummary,
                        keyLength = 0,
                        status = GeminiKeyStatus.VALID_ACTIVE,
                        httpCode = 200,
                        latencyMs = latency,
                        statusTitle = "BACKEND PROXY & SERVER VAULT AKTIVNÍ (200 OK)",
                        statusDescription = "Zero-Secret spojení ověřeno. Modely na serveru: ${models.size}, aktivní sloty trezoru: $activeVaultCount.",
                        quotaState = "Řízeno rolí (${session.role.name}) | ${boot?.quotas?.dailyRequests ?: 120} req/den",
                        discoveredModels = models.take(6),
                        recommendation = "Veškerá AI volání jsou bezpečně směrována přes šifrovaný PostgreSQL Server Vault.",
                        rawResponseSnippet = primarySnippet,
                        totalActiveKeysInPool = activeVaultCount
                    )
                } else {
                    parseProbeResponse(code, bodyStr, maskedSummary, 0, latency).copy(
                        discoveredModels = models.take(6),
                        totalActiveKeysInPool = activeVaultCount
                    )
                }
                _latestReport.value = report

                addLog(
                    GeminiPingLogEntry(
                        targetEndpoint = "GET /api/v1/inference/cascade/status",
                        httpCode = code,
                        latencyMs = latency,
                        status = report.status,
                        statusBadge = if (code == 200) "200 OK" else "HTTP $code",
                        details = "${report.statusTitle} | Aktivních slotů: $activeVaultCount | Modely: ${models.size}",
                        payloadSnippet = report.rawResponseSnippet
                    )
                )
                report
            }
        } catch (e: IOException) {
            val latency = System.currentTimeMillis() - startTime
            Log.e(TAG, "Backend diagnostic network failure: ${e.javaClass.simpleName}")
            val safeMsg = sanitizeDiagnosticText(e.message, "")
            val report = GeminiDiagnosticReport(
                isConfigured = true,
                isPlaceholder = false,
                maskedKey = maskedSummary,
                keyLength = 0,
                status = GeminiKeyStatus.NETWORK_ERROR,
                httpCode = null,
                latencyMs = latency,
                statusTitle = "BACKEND NEDOSTUPNÝ",
                statusDescription = "Nepodařilo se spojit s OMNIS backendem (${safeMsg.ifBlank { "Timeout" }}).",
                quotaState = "Offline / nedostupný server",
                discoveredModels = models.take(6),
                recommendation = "Ověřte internetové připojení a dostupnost OMNIS backendu (online-only režim).",
                rawResponseSnippet = safeMsg,
                totalActiveKeysInPool = activeVaultCount
            )
            _latestReport.value = report
            addLog(
                GeminiPingLogEntry(
                    targetEndpoint = "GET /api/v1/inference/cascade/status",
                    httpCode = null,
                    latencyMs = latency,
                    status = GeminiKeyStatus.NETWORK_ERROR,
                    statusBadge = "OFFLINE",
                    details = report.statusDescription,
                    payloadSnippet = safeMsg
                )
            )
            report
        } catch (e: Exception) {
            val latency = System.currentTimeMillis() - startTime
            val safeMsg = sanitizeDiagnosticText(e.message, "")
            val report = GeminiDiagnosticReport(
                isConfigured = true,
                isPlaceholder = false,
                maskedKey = maskedSummary,
                keyLength = 0,
                status = GeminiKeyStatus.NETWORK_ERROR,
                httpCode = null,
                latencyMs = latency,
                statusTitle = "CHYBA DIAGNOSTIKY BACKENDU",
                statusDescription = safeMsg.ifBlank { e.javaClass.simpleName },
                quotaState = "Chyba",
                discoveredModels = emptyList(),
                recommendation = "Zkontrolujte logy backendu a stav relace.",
                rawResponseSnippet = e.javaClass.simpleName,
                totalActiveKeysInPool = activeVaultCount
            )
            _latestReport.value = report
            addLog(
                GeminiPingLogEntry(
                    targetEndpoint = "GET /api/v1/inference/cascade/status",
                    httpCode = null,
                    latencyMs = latency,
                    status = GeminiKeyStatus.NETWORK_ERROR,
                    statusBadge = "ERROR",
                    details = report.statusDescription,
                    payloadSnippet = e.javaClass.simpleName
                )
            )
            report
        }
    }

    /**
     * Provede autentizovaný ping přes backendovou kaskádu `/api/v1/inference/cascade`.
     */
    suspend fun pingPrimaryModel(
        model: String = "gemini-3.5-flash-lite",
        keySlot: String? = null
    ): GeminiPingLogEntry = withContext(Dispatchers.IO) {
        val session = OmnisAuthService.currentSession.value
        val token = session?.token?.takeIf { it.isNotBlank() }
        val cascadeUrl = DynamicRuntimeConfigManager.endpoint("cascade", "/api/v1/inference/cascade")
        val safeModel = model.trim()
            .takeIf { it.matches(Regex("^[a-zA-Z0-9._:/-]+$")) }
            ?: DynamicRuntimeConfigManager.getEffectiveExecutionModel()
        val effectiveSlot = if (OmnisAuthService.effectiveRole() == UserRole.ADMIN_OPERATOR) {
            (keySlot?.trim()?.takeIf { it.isNotBlank() } ?: DynamicRuntimeConfigManager.getEffectiveAdminKeySlot())
        } else {
            null
        }

        if (token == null) {
            val entry = GeminiPingLogEntry(
                targetEndpoint = "POST /api/v1/inference/cascade",
                httpCode = 401,
                latencyMs = 0L,
                status = GeminiKeyStatus.NOT_CONFIGURED,
                statusBadge = "AUTH REQUIRED",
                details = "Ping přeskočen – uživatel není přihlášen k OMNIS backendu.",
                payloadSnippet = null
            )
            addLog(entry)
            return@withContext entry
        }

        val startTime = System.currentTimeMillis()
        try {
            val jsonPayload = JSONObject().apply {
                put("prompt", "ping")
                put("model", safeModel)
                effectiveSlot?.let { put("key_slot", it) }
                put("messages", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", "ping")
                    })
                })
            }

            val body = jsonPayload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            val request = Request.Builder()
                .url(cascadeUrl)
                .header("Authorization", "Bearer $token")
                .post(body)
                .build()

            httpClient.newCall(request).execute().use { response ->
                val latency = System.currentTimeMillis() - startTime
                val code = response.code
                val bodyStr = sanitizeDiagnosticText(response.body?.string().orEmpty(), "")

                val status = when (code) {
                    200 -> GeminiKeyStatus.VALID_ACTIVE
                    402 -> GeminiKeyStatus.CREDITS_DEPLETED_402
                    429 -> GeminiKeyStatus.RATE_LIMITED_429
                    400, 401, 403 -> GeminiKeyStatus.INVALID_KEY_400_403
                    else -> if (code >= 500) GeminiKeyStatus.SERVER_ERROR_5XX else GeminiKeyStatus.INVALID_KEY_400_403
                }

                val parsedResp = runCatching { JSONObject(bodyStr) }.getOrNull()
                val actualModel = parsedResp?.optString("model_used", safeModel)?.ifBlank { safeModel } ?: safeModel
                val usedSlot = parsedResp?.optString("key_slot_used", "")?.ifBlank { null } ?: effectiveSlot
                val snippet = extractErrorMessage(bodyStr)
                val entry = GeminiPingLogEntry(
                    targetEndpoint = "POST /api/v1/inference/cascade ($actualModel${usedSlot?.let { " | $it" } ?: ""})",
                    httpCode = code,
                    latencyMs = latency,
                    status = status,
                    statusBadge = if (code == 200) "200 OK (${latency}ms)" else "HTTP $code (${latency}ms)",
                    details = when (code) {
                        200 -> "Úspěšný backend proxy ping přes Server Vault (model=$actualModel${usedSlot?.let { ", klíč=$it" } ?: ""})."
                        402 -> "HTTP 402 - Vyčerpán kredit providera na serveru."
                        429 -> "HTTP 429 - Rate Limit kaskády na serveru."
                        else -> "Backend vrátil HTTP $code: $snippet"
                    },
                    payloadSnippet = snippet
                )
                addLog(entry)
                entry
            }
        } catch (e: Exception) {
            val latency = System.currentTimeMillis() - startTime
            val safeMsg = sanitizeDiagnosticText(e.message, "")
            val entry = GeminiPingLogEntry(
                targetEndpoint = "POST /api/v1/inference/cascade ($safeModel)",
                httpCode = null,
                latencyMs = latency,
                status = GeminiKeyStatus.NETWORK_ERROR,
                statusBadge = "TIMEOUT",
                details = "Chyba spojení s backendem: ${safeMsg.ifBlank { e.javaClass.simpleName }}",
                payloadSnippet = safeMsg
            )
            addLog(entry)
            entry
        }
    }

    fun parseProbeResponse(
        code: Int,
        bodyStr: String,
        maskedKey: String,
        keyLength: Int,
        latencyMs: Long
    ): GeminiDiagnosticReport {
        return when (code) {
            200 -> {
                val modelsList = mutableListOf<String>()
                try {
                    val root = JSONObject(bodyStr)
                    val modelsArr = root.optJSONArray("models")
                    if (modelsArr != null) {
                        for (i in 0 until modelsArr.length()) {
                            val modelObj = modelsArr.optJSONObject(i)
                            val name = modelObj?.optString("name")?.removePrefix("models/")
                            if (!name.isNullOrBlank()) {
                                modelsList.add(name)
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed parsing models JSON", e)
                }

                GeminiDiagnosticReport(
                    isConfigured = true,
                    isPlaceholder = false,
                    maskedKey = maskedKey,
                    keyLength = keyLength,
                    status = GeminiKeyStatus.VALID_ACTIVE,
                    httpCode = 200,
                    latencyMs = latencyMs,
                    statusTitle = "API KLÍČ JE PLATNÝ A AKTIVNÍ (200 OK)",
                    statusDescription = "Klíč byl úspěšně ověřen vůči Google Generative Language API. K dispozici je ${modelsList.size} modelů.",
                    quotaState = "Aktivní (Standardní / Pay-as-you-go kvóta)",
                    discoveredModels = modelsList.take(6),
                    recommendation = "Systém je plně připraven pro online inferenci. Není vyžadována žádná akce.",
                    rawResponseSnippet = if (modelsList.isNotEmpty()) "Nalezené modely: ${modelsList.take(4).joinToString(", ")}..." else "OK"
                )
            }
            402 -> {
                GeminiDiagnosticReport(
                    isConfigured = true,
                    isPlaceholder = false,
                    maskedKey = maskedKey,
                    keyLength = keyLength,
                    status = GeminiKeyStatus.CREDITS_DEPLETED_402,
                    httpCode = 402,
                    latencyMs = latencyMs,
                    statusTitle = "VYČERPÁN PŘEDPLACENÝ KREDIT (HTTP 402)",
                    statusDescription = "Klíč je syntakticky platný a injektován, ale připojený účet vyčerpal předplacené kredity.",
                    quotaState = "0 kreditů (Vyčerpáno / Pozastaveno)",
                    discoveredModels = emptyList(),
                    recommendation = "Doplňte kredit u poskytovatele API nebo přidejte náhradní klíč v Serverovém Trezoru.",
                    rawResponseSnippet = extractErrorMessage(bodyStr)
                )
            }
            429 -> {
                GeminiDiagnosticReport(
                    isConfigured = true,
                    isPlaceholder = false,
                    maskedKey = maskedKey,
                    keyLength = keyLength,
                    status = GeminiKeyStatus.RATE_LIMITED_429,
                    httpCode = 429,
                    latencyMs = latencyMs,
                    statusTitle = "PŘEKROČEN RATE LIMIT (HTTP 429)",
                    statusDescription = "Byl dočasně vyčerpán limit požadavků za minutu/den (RPM/RPD kvóta).",
                    quotaState = "Dočasně pozastaveno (Rate Limit)",
                    discoveredModels = emptyList(),
                    recommendation = "Backend automaticky rotuje na další klíč ze serverového trezoru.",
                    rawResponseSnippet = extractErrorMessage(bodyStr)
                )
            }
            400, 403 -> {
                GeminiDiagnosticReport(
                    isConfigured = true,
                    isPlaceholder = false,
                    maskedKey = maskedKey,
                    keyLength = keyLength,
                    status = GeminiKeyStatus.INVALID_KEY_400_403,
                    httpCode = code,
                    latencyMs = latencyMs,
                    statusTitle = "NEPLATNÝ KLÍČ NEBO CHYBĚJÍCÍ OPRÁVNĚNÍ (HTTP $code)",
                    statusDescription = "Provider odmítl klíč jako neplatný nebo chybí oprávnění.",
                    quotaState = "Neautorizováno",
                    discoveredModels = emptyList(),
                    recommendation = "Zkontrolujte a rotujte příslušný klíč v Admin Server Vaultu.",
                    rawResponseSnippet = extractErrorMessage(bodyStr)
                )
            }
            else -> {
                GeminiDiagnosticReport(
                    isConfigured = true,
                    isPlaceholder = false,
                    maskedKey = maskedKey,
                    keyLength = keyLength,
                    status = if (code >= 500) GeminiKeyStatus.SERVER_ERROR_5XX else GeminiKeyStatus.INVALID_KEY_400_403,
                    httpCode = code,
                    latencyMs = latencyMs,
                    statusTitle = "CHYBA SLUŽBY (HTTP $code)",
                    statusDescription = "Server vrátil neočekávaný kód: HTTP $code.",
                    quotaState = "Neznámý stav",
                    discoveredModels = emptyList(),
                    recommendation = "Zkontrolujte dostupnost backendu a stav serverového trezoru.",
                    rawResponseSnippet = extractErrorMessage(bodyStr)
                )
            }
        }
    }

    fun maskApiKey(key: String): String {
        if (key.isBlank()) return "[NENÍ NASTAVEN]"
        if (key.length <= 8) return "${key.take(2)}****"
        return "${key.take(6)}...${key.takeLast(4)}"
    }

    /**
     * Bezpečné zkrácené maskování pro přehledy v UI (pouze poslední 4 znaky bez prefixu).
     */
    fun maskTailOnly(key: String): String {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return "[NENÍ NASTAVEN]"
        val tail = if (trimmed.length >= 4) trimmed.takeLast(4) else trimmed
        return "••••$tail"
    }

    fun validateSingleKeyFormat(slot: Int, slotName: String, rawKey: String?): KeyFormatValidationResult {
        val key = rawKey?.trim().orEmpty()
        val isPresent = key.isNotEmpty()
        val isPlaceholder = key == "MY_GEMINI_API_KEY" ||
                key.equals("YOUR_API_KEY_HERE", ignoreCase = true) ||
                key.equals("YOUR_GEMINI_API_KEY", ignoreCase = true) ||
                key.equals("YOUR_GEMINI_API_KEY_2", ignoreCase = true) ||
                key.equals("YOUR_GEMINI_API_KEY_3", ignoreCase = true) ||
                key.equals("YOUR_KEY", ignoreCase = true) ||
                key.equals("TODO", ignoreCase = true)
        val isLegacyGeminiPrefix = key.startsWith("AIzaSy")
        val isModernGeminiPrefix = key.startsWith("AQ.")
        val hasValidPrefix = isLegacyGeminiPrefix || isModernGeminiPrefix
        val hasStandardLength = if (isModernGeminiPrefix) key.length >= 20 else key.length == 39
        val hasWhitespace = rawKey?.let { it.startsWith(" ") || it.endsWith(" ") } ?: false

        val checklist = listOf(
            KeyChecklistItem(
                title = "Existence v konfiguraci",
                isPassed = isPresent && !isPlaceholder,
                detail = if (!isPresent) "Klíč nebyl zadán (prázdná hodnota)."
                else if (isPlaceholder) "Obsahuje výchozí placeholder '$key'."
                else "Hodnota pro $slotName připravena k šifrovanému uložení."
            ),
            KeyChecklistItem(
                title = "Prefix Gemini API ('AIzaSy' nebo 'AQ.')",
                isPassed = isPresent && !isPlaceholder && hasValidPrefix,
                detail = when {
                    isLegacyGeminiPrefix -> "Klíč začíná standardním identifikátorem 'AIzaSy'."
                    isModernGeminiPrefix -> "Klíč používá podporovaný novější formát 'AQ.'."
                    else -> "Klíč nemá standardní prefix 'AIzaSy' ani 'AQ.' (pro Groq/OpenRouter/Sync může být v pořádku)."
                }
            ),
            KeyChecklistItem(
                title = if (isModernGeminiPrefix) "Délka klíče (≥ 20 znaků)" else "Délka klíče (39 znaků)",
                isPassed = isPresent && !isPlaceholder && hasStandardLength,
                detail = "Délka: ${key.length} znaků ${if (hasStandardLength) "(V pořádku)" else "(Mimo očekávanou délku)"}"
            ),
            KeyChecklistItem(
                title = "Sanitizace mezer",
                isPassed = !hasWhitespace,
                detail = if (hasWhitespace) "Varování: Obsahuje mezery na začátku nebo na konci." else "Bez okrajových mezer."
            )
        )

        val isValid = isPresent && !isPlaceholder && hasValidPrefix && hasStandardLength && !hasWhitespace
        val level = when {
            !isPresent || isPlaceholder -> WarningLevel.CRITICAL
            !hasValidPrefix || !hasStandardLength || hasWhitespace -> WarningLevel.WARNING
            else -> WarningLevel.OK
        }

        val (title, msg) = when (level) {
            WarningLevel.CRITICAL -> Pair(
                "⚠️ $slotName PRÁZDNÝ / PLACEHOLDER",
                "Zadejte platný API klíč pro šifrované uložení v PostgreSQL Server Vaultu."
            )
            WarningLevel.WARNING -> Pair(
                "⚠️ NESTANDARDNÍ FORMÁT PRO $slotName",
                "Formát se liší od standardu Gemini (39 znaků s 'AIzaSy'). Pro Groq/OpenRouter může být v pořádku."
            )
            WarningLevel.OK -> Pair(
                "✅ $slotName FORMÁT V POŘÁDKU",
                "Klíč splňuje standardní formát a může být bezpečně uložen na backend."
            )
        }

        return KeyFormatValidationResult(
            slot = slot,
            slotName = slotName,
            isPresent = isPresent,
            isPlaceholder = isPlaceholder,
            hasValidPrefix = hasValidPrefix,
            hasStandardLength = hasStandardLength,
            length = key.length,
            maskedKey = maskApiKey(key),
            isValidFormat = isValid,
            warningLevel = level,
            warningTitle = title,
            warningMessage = msg,
            checklistItems = checklist
        )
    }

    /**
     * Vrací přehled serverových slotů ze Server Vaultu (bez čtení klientských BuildConfig tajemství).
     */
    fun validateAllKeysFormat(): List<KeyFormatValidationResult> {
        val summary = DynamicRuntimeConfigManager.bootstrapConfig.value?.adminVaultSummary.orEmpty()
        if (summary.isEmpty()) {
            val isLoggedIn = OmnisAuthService.currentSession.value?.token?.isNotBlank() == true
            val statusLabel = if (isLoggedIn) "[ŘÍZENO NA SERVERU]" else "[VYŽADOVÁNO PŘIHLÁŠENÍ]"
            val lvl = if (isLoggedIn) WarningLevel.OK else WarningLevel.WARNING
            return listOf(
                KeyFormatValidationResult(
                    slot = 1,
                    slotName = "Server Vault (Zero-Secret)",
                    isPresent = isLoggedIn,
                    isPlaceholder = false,
                    hasValidPrefix = true,
                    hasStandardLength = true,
                    length = 0,
                    maskedKey = statusLabel,
                    isValidFormat = isLoggedIn,
                    warningLevel = lvl,
                    warningTitle = if (isLoggedIn) "Zero-Secret Server Proxy Aktivní" else "Nepřihlášená relace",
                    warningMessage = "API klíče jsou šifrovány výhradně na OMNIS backendu v PostgreSQL.",
                    checklistItems = emptyList()
                )
            )
        }

        return summary.mapIndexed { idx, item ->
            val ok = item.isActive && !item.status.equals("DISABLED", ignoreCase = true)
            KeyFormatValidationResult(
                slot = idx + 1,
                slotName = "${item.slotName} (${item.provider.uppercase()})",
                isPresent = true,
                isPlaceholder = false,
                hasValidPrefix = true,
                hasStandardLength = true,
                length = 0,
                maskedKey = item.maskedPreview,
                isValidFormat = ok,
                warningLevel = if (ok) WarningLevel.OK else WarningLevel.WARNING,
                warningTitle = if (ok) "✅ ${item.slotName} AKTIVNÍ" else "⚠️ ${item.slotName} (${item.status})",
                warningMessage = item.lastError ?: "Šifrováno v Serverovém Trezoru (úspěšných: ${item.successCount}, chyb: ${item.failCount})",
                checklistItems = emptyList()
            )
        }
    }

    fun validateBuildConfigKeyFormat(rawKey: String = ""): KeyFormatValidationResult {
        return validateSingleKeyFormat(1, "Server Vault Input (Slot 1)", rawKey)
    }

    private fun sanitizeDiagnosticText(raw: String?, apiKey: String): String {
        if (raw.isNullOrBlank()) return ""
        var cleaned = raw
        if (apiKey.isNotBlank()) {
            cleaned = cleaned.replace(apiKey, "[REDACTED]")
        }
        return cleaned
            .replace(Regex("AIza[0-9A-Za-z_-]{20,}"), "[REDACTED]")
            .replace(Regex("AQ\\.[0-9A-Za-z_.\\-]{12,}"), "[REDACTED]")
            .replace(Regex("sk-[0-9A-Za-z_-]{12,}"), "[REDACTED]")
    }

    private fun extractErrorMessage(jsonBody: String): String {
        return try {
            val root = JSONObject(jsonBody)
            val errObj = root.optJSONObject("error")
            sanitizeDiagnosticText(errObj?.optString("message") ?: jsonBody.take(200), "")
        } catch (_: Exception) {
            sanitizeDiagnosticText(jsonBody.take(200), "")
        }
    }
}
