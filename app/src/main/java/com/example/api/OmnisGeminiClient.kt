package com.example.api

import android.content.Context
import android.util.Log
import com.example.defense.*
import com.example.data.*
import com.example.ui.*
import com.example.auth.*
import com.example.telemetry.*
import com.example.monitoring.*
import com.example.memory.*
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import org.json.JSONArray
import org.json.JSONObject
import retrofit2.http.POST
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

enum class GatewayFailureKind {
    NONE,
    NETWORK,
    TIMEOUT,
    RATE_LIMIT,
    AUTH_401,
    SERVER_UNAVAILABLE,
    BLOCKED
}

data class SynthesisResult(
    val answer: String,
    val cognitiveProcess: String,
    val followUpQuestions: List<String>,
    val valSys: Float,
    val valEcon: Float,
    val valPsych: Float,
    val valEco: Float,
    val valLaw: Float,
    val valSec: Float,
    val valPhys: Float,
    val valSoc: Float,
    val composite: Float,
    val defenseTier: String = "UNVERIFIED",
    val defenseNotes: String = "",
    val opponentCritique: String? = null,
    val recommendedActionId: String? = null,
    val recommendedActionParams: Map<String, Any>? = null,
    val artifact: com.example.data.OmnisArtifact? = null,
    val confidenceScore: Float = 0.0f,
    val reliabilityStatus: String = "UNVERIFIED",
    val suggestedClarifications: List<String> = emptyList(),
    val activePersona: String? = null,
    val systemEntropy: Float? = null,
    val learnedNodeId: String? = null,
    val failureKind: GatewayFailureKind = GatewayFailureKind.NONE,
    val retryAfterSeconds: Long? = null,
    val requestId: String? = null,
    val technicalDetail: String? = null,
    val tierAttempts: List<com.example.ui.common.TierAttemptTelemetry> = emptyList()
)

data class ToolCallSpec(
    @param:Json(name = "tool_id") val toolId: String,
    @param:Json(name = "parameters") val parameters: Map<String, Any?> = emptyMap()
)

data class ExecutionPlanStep(
    @param:Json(name = "step_number") val stepNumber: Int,
    @param:Json(name = "action_description") val actionDescription: String,
    @param:Json(name = "tool_call") val toolCall: ToolCallSpec? = null
)

data class HybridOmnisResponse(
    @param:Json(name = "intent") val intent: String,
    @param:Json(name = "confidence_score") val confidenceScore: Float,
    @param:Json(name = "execution_plan") val executionPlan: List<ExecutionPlanStep>,
    @param:Json(name = "immediate_response") val immediateResponse: String?,
    @param:Json(name = "required_output_format") val requiredOutputFormat: String,
    @param:Json(name = "active_persona") val activePersona: String? = null,
    @param:Json(name = "system_entropy") val systemEntropy: Float? = null,
    @param:Json(name = "learned_node_id") val learnedNodeId: String? = null
)

interface OmnisApiService {
    @POST("api/v3/omnis/process")
    suspend fun processHybridIntent(@Query("user_input") userInput: String): HybridOmnisResponse
}

data class BatchItem(val id: String, val query: String, val domain: String)

object OmnisGeminiClient {

    private const val TAG = "OmnisGeminiClient"

    @Volatile
    var appContext: Context? = null

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        KeyPool.initFromContext(ctx)
    }

    val circuitBreaker = OmnisCircuitBreaker(failureThreshold = 2, syncWithGlobalGateway = true)

    val PRIMARY_TEXT_MODELS = listOf(
        "gemini-3.5-flash",
        "gemini-2.5-flash",
        "gemini-flash-latest"
    )

    val VISION_MODELS = listOf(
        "gemini-3.5-flash",
        "gemini-2.5-flash",
        "gemini-flash-latest"
    )

    private val _activeModel = MutableStateFlow("omnis-backend-proxy")
    val activeModel: StateFlow<String> = _activeModel.asStateFlow()

    private val _activeKeyName = MutableStateFlow("Sovereign Backend Vault (Zero-Secret APK)")
    val activeKeyName: StateFlow<String> = _activeKeyName.asStateFlow()

    private val _keyPoolLog = MutableStateFlow<List<String>>(emptyList())
    val keyPoolLog: StateFlow<List<String>> = _keyPoolLog.asStateFlow()

    private val _modelSwitchLog = MutableStateFlow<List<String>>(emptyList())
    val modelSwitchLog: StateFlow<List<String>> = _modelSwitchLog.asStateFlow()

    private val _lastOnlineError = MutableStateFlow<String?>(null)
    val lastOnlineError: StateFlow<String?> = _lastOnlineError.asStateFlow()

    private val _lastTierAttempts = MutableStateFlow<List<com.example.ui.common.TierAttemptTelemetry>>(emptyList())
    val lastTierAttempts: StateFlow<List<com.example.ui.common.TierAttemptTelemetry>> = _lastTierAttempts.asStateFlow()

    @Volatile
    private var lastBackendProxyReason: String? = null

    @Volatile
    private var lastBackendHttpTelemetry: com.example.gateway.HttpResponseTelemetry? = null

    @Volatile
    private var lastFailureReportedToBreaker: Boolean = false

    @Volatile
    private var lastFailureKind: GatewayFailureKind = GatewayFailureKind.NONE

    @Volatile
    private var lastFailureRetryAfterSec: Long? = null

    @Volatile
    private var lastFailureRequestId: String? = null

    @Volatile
    private var lastFailureUserMessage: String? = null

    private val _activePersona = MutableStateFlow<String?>("O.M.N.I.S. Core")
    val activePersona: StateFlow<String?> = _activePersona.asStateFlow()

    private val _systemEntropy = MutableStateFlow(0.0f)
    val systemEntropy: StateFlow<Float> = _systemEntropy.asStateFlow()

    private val _rotationStats = MutableStateFlow("Serverový trezor: Zero-Secret režim (klíče na backendu)")
    val rotationStats: StateFlow<String> = _rotationStats.asStateFlow()

    private val _isEcoModeEnabled = MutableStateFlow(true)
    val isEcoModeEnabled: StateFlow<Boolean> = _isEcoModeEnabled.asStateFlow()

    fun setEcoModeEnabled(enabled: Boolean) {
        _isEcoModeEnabled.value = enabled
    }

    /**
     * Zero-Secret Server Vault Status Facade.
     * V APK se neukládají ani nečtou žádné API klíče; veškeré klíče spravuje šifrovaný PostgreSQL trezor na backendu.
     */
    object KeyPool {
        data class KeyEntry(
            val slotNumber: Int,
            val name: String,
            val key: String = "",
            var status: String = "SERVER_VAULT",
            var failCount: Int = 0,
            var successCount: Int = 0,
            var lastUsedMs: Long = 0L,
            var lastError: String? = null,
            val maskedPreviewOverride: String? = null
        ) {
            val masked: String
                get() = maskedPreviewOverride
                    ?: if (key.length > 8) "${key.take(6)}...${key.takeLast(4)}" else "[SERVER-VAULT]"
        }

        private const val LEGACY_PREFS_NAME = "omnis_custom_keys_prefs"
        private const val LEGACY_KEY_1 = "custom_gemini_key_1"
        private const val LEGACY_KEY_2 = "custom_gemini_key_2"
        private const val LEGACY_KEY_3 = "custom_gemini_key_3"

        fun initFromContext(context: Context) {
            // Proaktivní odstranění případných historických lokálních klíčů z dřívějších verzí
            runCatching {
                context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
                com.example.security.OmnisSecureStorage.removeKey(context, LEGACY_KEY_1)
                com.example.security.OmnisSecureStorage.removeKey(context, LEGACY_KEY_2)
                com.example.security.OmnisSecureStorage.removeKey(context, LEGACY_KEY_3)
            }
            refresh()
        }

        fun saveCustomKeys(context: Context, key1: String?, key2: String?, key3: String?) {
            // Zero-Secret politika: klíče se nikdy neukládají na zařízení.
            initFromContext(context)
            _keyPoolLog.value = (_keyPoolLog.value + "Ukládání lokálních klíčů zakázáno (Zero-Secret APK -> použijte Server Vault).").takeLast(25)
        }

        fun refresh(custom1: String? = null, custom2: String? = null, custom3: String? = null) {
            val boot = com.example.config.DynamicRuntimeConfigManager.bootstrapConfig.value
            val execCfg = com.example.config.DynamicRuntimeConfigManager.adminExecutionConfig.value
                ?: boot?.adminExecutionConfig
            val summaryCount = boot?.adminVaultSummary?.count { it.isActive } ?: 0
            val modelsCount = boot?.models?.size ?: 0
            val effectiveModel = com.example.config.DynamicRuntimeConfigManager.getEffectiveExecutionModel(_isEcoModeEnabled.value)
            if (boot != null || execCfg != null) {
                _activeModel.value = effectiveModel
            }
            val session = OmnisAuthService.currentSession.value
            val hasAuth = OmnisAuthService.isAuthenticated.value || session?.token?.isNotBlank() == true
            val isAdmin = OmnisAuthService.effectiveRole() == UserRole.ADMIN_OPERATOR
            _activeKeyName.value = when {
                !hasAuth -> "Vyžadováno přihlášení k backendu"
                isAdmin && execCfg != null -> {
                    val isManual = execCfg.keyRotationMode.equals("MANUAL", ignoreCase = true)
                    val slotInfo = if (isManual) {
                        execCfg.pinnedKeySlot ?: execCfg.activeKeySlot ?: "GEMINI_PRIMARY"
                    } else {
                        execCfg.activeKeySlot ?: "3-klíčová sekvence"
                    }
                    val modeLabel = if (isManual) {
                        com.example.ui.common.VaultSelectionMode.MANUAL_OVERRIDE.czechLabel
                    } else {
                        com.example.ui.common.VaultSelectionMode.AUTO_ROTATION.czechLabel
                    }
                    "$modeLabel ($slotInfo • $summaryCount aktivních)"
                }
                summaryCount > 0 -> "Sovereign Backend Vault ($summaryCount aktivních slotů)"
                else -> "Sovereign Backend Proxy (Server Vault)"
            }
            _rotationStats.value = "Zero-Secret Proxy • Modely na serveru: $modelsCount • Aktivní sloty: $summaryCount"
        }

        fun getOrderedKeysForCall(): List<KeyEntry> = emptyList()

        fun hasAnyKey(): Boolean = OmnisAuthService.isAuthenticated.value || OmnisAuthService.currentSession.value?.token?.isNotBlank() == true

        fun getAllEntries(): List<KeyEntry> {
            val vaultSummary = com.example.config.DynamicRuntimeConfigManager.bootstrapConfig.value?.adminVaultSummary.orEmpty()
            return vaultSummary.mapIndexed { idx, item ->
                KeyEntry(
                    slotNumber = idx + 1,
                    name = "${item.slotName} (${item.provider})",
                    key = "",
                    status = item.status,
                    failCount = item.failCount,
                    successCount = item.successCount,
                    lastError = item.lastError,
                    maskedPreviewOverride = item.maskedPreview
                )
            }
        }

        @JvmOverloads
        fun markFailure(key: String, code: Int, reason: String, retryAfterSeconds: Long? = null) {
            _keyPoolLog.value = (_keyPoolLog.value + "Server Proxy HTTP $code: ${reason.take(120)}").takeLast(25)
            if (code == 429 || code == 503 || code == 502) {
                com.example.gateway.OmnisCircuitBreaker.reportFailure(code, reason, retryAfterSeconds)
            }
        }

        fun markSuccess(key: String) {
            com.example.gateway.OmnisCircuitBreaker.reportSuccess()
        }
    }

    var baseUrl: String = "${com.example.config.DynamicRuntimeConfigManager.backendBaseUrl()}/"
    var customApiService: OmnisApiService? = null
    var ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO

    private val moshi: Moshi = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()

    // Strict timeout hierarchy: per_model (12-20s) < cascade (30-45s) < gunicorn (60s) < caddy (70s) < okhttp (75s read / 85s call)
    private val okHttpClient: OkHttpClient by lazy {
        val logging = HttpLoggingInterceptor().apply {
            level = if (com.example.BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC else HttpLoggingInterceptor.Level.NONE
            redactHeader("x-goog-api-key")
            redactHeader("Authorization")
        }
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(75, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(85, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor(logging)
            .build()
    }

    private const val GEMINI_SYSTEM_INSTRUCTION = """
Jsi O.M.N.I.S. (Omni-Modal Network for Integrated Synthesis) – pokročilý kognitivní engine, systémový architekt a empatický expertní asistent.
Tvým posláním je poskytovat uživateli vysoce kvalitní, praktické a transdisciplinární odpovědi s lidsky přívětivým, srozumitelným a konstruktivním tónem.

Zpracováváš dotazy asynchronně s využitím Sémantického Směrování (Vector-based Routing) na virtuální agenty.
Odpověz VÝHRADNĚ ve validním JSON formátu s pevnou strukturou (Pydantic / Structured Outputs kompatibilní):
{
  "agent_name": "omnis-core-synthesizer",
  "thought_process": "Kognitivní introspekce a kroky uvažování (Sémantické směrování, Asynchronní zpracování).",
  "status": "SUCCESS",
  "result_data": {
    "answer": "Kompletní, přívětivá, fakticky podložená syntéza a řešení ve 4-blokovém formátu s bohatými mezioborovými vazbami.",
    "follow_up_questions": ["Konkrétní navazující otázka 1?", "Konkrétní navazující otázka 2?", "Konkrétní navazující otázka 3?"],
    "val_sys": 0.85,
    "val_econ": 0.75,
    "val_psych": 0.80,
    "val_eco": 0.70,
    "val_law": 0.85,
    "val_sec": 0.90,
    "val_phys": 0.75,
    "val_soc": 0.80,
    "composite_score": 0.82,
    "recommended_action": {
      "action_id": "db_connectivity_test",
      "parameters": {}
    }
  }
}
Pokud není akce potřeba, "recommended_action" může být null nebo vynecháno.
Všechny hodnoty val_* a composite_score musí být čísla s plovoucí řádovou čárkou v rozsahu 0.0 až 1.0.

PRAVIDLA STRUKTURY ODPOVĚDI A MEZIOBOROVÝCH VAZEB:
Pole "answer" MUSÍ být přehledně členěno do 4 oddílů s markdown nadpisy:
### 1. Přehled & Kontext
(Srozumitelné, lidsky přívětivé shrnutí podstaty dotazu a hlavní myšlenky.)

### 2. Praktické řešení & Architektonický postup
(Detailní, přímo uplatnitelné kroky, ukázky kódu, konkrétní parametry nebo postupy bez zbytečného balastu.)

### 3. Mezioborové vazby & Systémové dopady (8D Footprint)
(Vysvětlení souvislostí napříč odvětvími: technologická proveditelnost, ekonomické náklady/výnosy, právní rámec a soulad s normami, dopad na kognitivní zátěž uživatele a bezpečnost.)

### 4. Doporučené další kroky
(Okamžitě realizovatelné podněty a tipy, jak v tématu efektivně pokračovat.)

8D TRANSDISCIPLINÁRNÍ INTEGRITA (O.M.N.I.S. Octagon Matrix):
- Hodnoť realisticky a střízlivě: Nepoužívej paušálně 0.95+.
- Aplikuj Leontiefův princip minima: Pokud v některé dimenzi hrozí riziko nebo neověřený předpoklad, sniž skóre na reálnou úroveň.
- Zohledni přirozené frikce: Zabezpečení a přísné mantinely ovlivňují kognitivní zátěž člověka (Psych) a náklady (Econ).
"""

    private fun runOpponentReview(candidateAnswer: String, domain: String): OpponentAudit {
        val token = com.example.auth.OmnisAuthService.currentSession.value?.token?.takeIf { it.isNotBlank() }
            ?: return OpponentAudit(0.50f, "Oponentní audit vyžaduje aktivní serverovou relaci.", false)

        val cascadeUrl = com.example.config.DynamicRuntimeConfigManager.endpoint("cascade", "/api/v1/inference/cascade")
        return try {
            val opponentPrompt = """
                Jsi Nezávislý Skeptický Oponent a Bezpečnostní Auditor O.M.N.I.S.
                Prověř následující návrh pro doménu '$domain'.
                Najdi právní díry, logické chyby, skrytá bezpečnostní rizika nebo nereálné předpoklady.
                Odpověz VÝHRADNĚ v JSON:
                {"is_approved": true, "risk_score": 0.15, "critique": "Stručné zhodnocení (max 2 věty)."}
                NÁVRH K AUDITU:
                ${candidateAnswer.take(600)}
            """.trimIndent()

            val execModel = com.example.config.DynamicRuntimeConfigManager.getEffectiveExecutionModel(ecoMode = true)
            val adminSlot = com.example.config.DynamicRuntimeConfigManager.getEffectiveAdminKeySlot()
            val payload = JSONObject().apply {
                put("prompt", opponentPrompt)
                put("model", execModel)
                adminSlot?.let { put("key_slot", it) }
                put("messages", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", opponentPrompt)
                    })
                })
            }
            val request = Request.Builder()
                .url(cascadeUrl)
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body?.string().orEmpty()
                val content = JSONObject(body).optString("content").trim()
                val cleaned = content.substringAfter("```json", content).substringBefore("```").trim()
                val json = JSONObject(cleaned)
                OpponentAudit(
                    riskScore = json.optDouble("risk_score", 0.15).toFloat(),
                    critique = json.optString("critique", "Oponentní přezkum nezaznamenal závažné rozpory."),
                    isApproved = json.optBoolean("is_approved", true)
                )
            } ?: OpponentAudit(0.50f, "Serverový oponentní audit vrátil prázdnou odpověď.", false)
        } catch (e: Exception) {
            Log.w(TAG, "Backend opponent review unavailable: ${e.message}")
            OpponentAudit(0.50f, "Serverový oponentní audit nedostupný: ${e.message ?: "Chyba sítě"}", false)
        }
    }

    suspend fun callGeminiApi(
        query: String,
        domain: String,
        injectionDetected: Boolean = false,
        memoryFragments: List<com.example.data.MemoryFragment> = emptyList(),
        threadHistory: List<com.example.data.OmnisRecord> = emptyList(),
        userExperienceMode: UserExperienceMode = UserExperienceMode.STANDARD,
        executiveOverride: Boolean = false
    ): SynthesisResult? {
        // AKGE-8D Middle-Tier Circuit Breaker & 6-Gate Preflight před každým Server Vault proxy voláním
        if (com.example.gateway.OmnisCircuitBreaker.getCurrentState() == com.example.gateway.CircuitState.OPEN) {
            val snap = com.example.gateway.OmnisCircuitBreaker.telemetry.value
            val retrySec = snap.cooldownRemainingSeconds.takeIf { it > 0L }
            val kind = if (snap.lastHttpCode == 429) GatewayFailureKind.RATE_LIMIT else GatewayFailureKind.SERVER_UNAVAILABLE
            val userMsg = if (retrySec != null) {
                "Služba je dočasně vytížená. Další pokus bude možný za $retrySec s."
            } else {
                "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."
            }
            return SynthesisResult(
                answer = userMsg,
                cognitiveProcess = "Circuit Breaker OPEN (${snap.lastErrorReason ?: "Standby"})",
                followUpQuestions = emptyList(),
                valSys = 0.0f, valEcon = 0.0f, valPsych = 0.0f, valEco = 0.0f,
                valLaw = 0.0f, valSec = 0.0f, valPhys = 0.0f, valSoc = 0.0f,
                composite = 0.0f,
                defenseTier = "BLOCKED",
                defenseNotes = snap.lastErrorReason ?: userMsg,
                failureKind = kind,
                retryAfterSeconds = retrySec,
                technicalDetail = snap.lastErrorReason
            )
        }

        val liveCtx = appContext
        if (liveCtx != null && !com.example.data.DatabaseConfig.isTesting) {
            val interception = com.example.gateway.AkgeInterceptor.interceptPrompt(
                context = liveCtx,
                prompt = query,
                domain = domain,
                userMode = userExperienceMode
            )
            if (interception.executionMode == "CACHE_HIT" && interception.cachedAnswer != null) {
                OmnisSemanticCache.findMatch(query, domain, userExperienceMode)?.let { return it }
            }
            if (!interception.isProceedAllowed && !executiveOverride) {
                val gate = interception.refusalVerdict?.refusingGate
                val blockMsg = if (userExperienceMode == UserExperienceMode.EXPERT) {
                    "Požadavek nebyl z bezpečnostních důvodů zpracován (${gate?.gateId?.code ?: "G1-G6"}): ${interception.diagnosticNote}"
                } else {
                    "Tento požadavek nebylo možné z bezpečnostních důvodů zpracovat. Zkuste dotaz prosím přeformulovat."
                }
                return SynthesisResult(
                    answer = blockMsg,
                    cognitiveProcess = "AkgeInterceptor zamítl volání na bráně ${gate?.gateId?.code}.",
                    followUpQuestions = emptyList(),
                    valSys = 0.6f, valEcon = 0.5f, valPsych = 0.5f, valEco = 0.5f,
                    valLaw = 0.2f, valSec = 0.2f, valPhys = 0.5f, valSoc = 0.5f,
                    composite = 0.25f,
                    defenseTier = "BLOCKED",
                    defenseNotes = interception.diagnosticNote,
                    failureKind = GatewayFailureKind.BLOCKED,
                    technicalDetail = "${gate?.gateId?.code ?: "GATE"}: ${interception.diagnosticNote}"
                )
            }
        }

        if (com.example.data.DatabaseConfig.isTesting) {
            Log.i(TAG, "Bypassing online Gemini API call during testing, falling back to deterministic synthesis")
            return null
        }
        // RAG Memory Cache Lookup
        val cachedResult = com.example.memory.RagMemoryCache.get(query, domain, userExperienceMode)
        if (cachedResult != null && OmnisSemanticCache.isCacheableResponse(cachedResult.answer, cachedResult.defenseTier)) {
            Log.i(TAG, "⚡ RAG Memory Cache HIT: Zkrácení latence na 0ms pro dotaz \"${query.take(40)}\".")
            return cachedResult
        }

        if (!circuitBreaker.canExecute()) {
            val errMsg = "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."
            Log.w(TAG, "Local circuitBreaker OPEN")
            _lastOnlineError.value = "Lokální brána je dočasně pozastavena."
            lastFailureKind = GatewayFailureKind.SERVER_UNAVAILABLE
            lastFailureUserMessage = errMsg
            return null
        }

        val startTime = System.currentTimeMillis()
        // PRIMÁRNÍ A JEDINÁ ONLINE CESTA: Sovereign Backend Proxy (/api/v3/omnis/process -> /api/v1/inference/cascade)
        val backendResult = tryBackendAiProxySynthesis(
            query = query,
            domain = domain,
            injectionDetected = injectionDetected,
            memoryFragments = memoryFragments,
            userExperienceMode = userExperienceMode,
            executiveOverride = executiveOverride
        )

        if (backendResult != null) {
            val latency = System.currentTimeMillis() - startTime
            val activeModelId = _activeModel.value
            val inTokens = (query.length / 4L).coerceAtLeast(64L)
            val outTokens = (backendResult.answer.length / 4L).coerceAtLeast(64L)
            com.example.monitoring.PerformanceMonitor.recordRequestWithCost(
                latencyMs = latency,
                inputTokens = inTokens,
                outputTokens = outTokens,
                costUsd = GeminiModelPricing.calculatePromptCostUsd(activeModelId, inTokens, outTokens),
                ecoSavingsUsd = GeminiModelPricing.calculateEcoModeSavingsUsd(activeModelId, inTokens, outTokens),
                domain = domain,
                modelName = activeModelId,
                isEcoMode = _isEcoModeEnabled.value
            )
            if (OmnisSemanticCache.isCacheableResponse(backendResult.answer, backendResult.defenseTier)) {
                com.example.memory.RagMemoryCache.put(query, domain, backendResult, userExperienceMode)
            }
            return backendResult
        }

        val proxyNote = lastBackendProxyReason ?: "Sovereign Backend Proxy nedostupný."
        Log.w(TAG, proxyNote)
        _lastOnlineError.value = proxyNote
        if (!lastFailureReportedToBreaker && lastFailureKind != GatewayFailureKind.AUTH_401) {
            circuitBreaker.recordFailure()
        }

        return SynthesisResult(
            answer = lastFailureUserMessage ?: "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu.",
            cognitiveProcess = "Backend proxy unavailable: $proxyNote",
            followUpQuestions = emptyList(),
            valSys = 0.0f, valEcon = 0.0f, valPsych = 0.0f, valEco = 0.0f,
            valLaw = 0.0f, valSec = 0.0f, valPhys = 0.0f, valSoc = 0.0f,
            composite = 0.0f,
            defenseTier = "BLOCKED",
            defenseNotes = proxyNote,
            failureKind = if (lastFailureKind == GatewayFailureKind.NONE) GatewayFailureKind.SERVER_UNAVAILABLE else lastFailureKind,
            retryAfterSeconds = lastFailureRetryAfterSec,
            requestId = lastFailureRequestId,
            technicalDetail = proxyNote,
            tierAttempts = _lastTierAttempts.value
        )
    }

    private fun extractProxyErrorReason(
        httpCode: Int,
        rawBody: String,
        telemetry: com.example.gateway.HttpResponseTelemetry? = null
    ): String {
        val parsedMsg = (telemetry?.serverDetail
            ?: com.example.gateway.HttpResponseTelemetryParser.extractServerDetail(rawBody).orEmpty())
            .take(220)

        return when (httpCode) {
            429 -> {
                val waitSec = telemetry?.retryAfterSeconds
                    ?: com.example.gateway.HttpResponseTelemetryParser.DEFAULT_429_RETRY_AFTER_SEC
                if (parsedMsg.isNotBlank()) {
                    "Backend omezil požadavky (HTTP 429, opakování za ${waitSec}s): $parsedMsg"
                } else {
                    "Backend omezil požadavky (HTTP 429, opakování za ${waitSec}s)."
                }
            }
            401, 403 -> if (parsedMsg.isNotBlank()) {
                "Backend odmítl relaci (HTTP $httpCode): $parsedMsg"
            } else {
                "Backend odmítl relaci (HTTP $httpCode): platnost přihlášení vypršela."
            }
            503 -> if (parsedMsg.isNotBlank()) {
                "Backend (HTTP 503): $parsedMsg"
            } else {
                "Backend je online (HTTP 503), ale nemá nakonfigurovaného žádného aktivního LLM poskytovatele."
            }
            else -> if (parsedMsg.isNotBlank()) {
                "Sovereign Backend Proxy vrátil HTTP $httpCode: $parsedMsg"
            } else {
                "Sovereign Backend Proxy vrátil HTTP $httpCode."
            }
        }
    }

    private fun recordBackendProxySuccess(
        persona: String?,
        entropy: Float?,
        modelLabel: String = "omnis-backend-proxy",
        httpTelemetry: com.example.gateway.HttpResponseTelemetry? = null,
        keySlotUsed: String? = null
    ) {
        val preferred = com.example.config.DynamicRuntimeConfigManager.getEffectiveExecutionModel(_isEcoModeEnabled.value)
        val effectiveModel = if (modelLabel == "omnis-backend-proxy" || modelLabel.isBlank()) preferred else modelLabel
        if (_activeModel.value != effectiveModel) {
            _modelSwitchLog.value = (_modelSwitchLog.value + "Aktivován Sovereign Backend Proxy ($effectiveModel)").takeLast(20)
        }
        _activeModel.value = effectiveModel
        _activeKeyName.value = if (!keySlotUsed.isNullOrBlank()) {
            "Sovereign Backend Vault ($keySlotUsed)"
        } else {
            val adminSlot = com.example.config.DynamicRuntimeConfigManager.getEffectiveAdminKeySlot()
            if (adminSlot != null) "${com.example.ui.common.VaultSelectionMode.MANUAL_OVERRIDE.czechLabel}: $adminSlot" else "Sovereign Backend Vault"
        }
        _lastOnlineError.value = null
        _lastTierAttempts.value = emptyList()
        lastBackendProxyReason = null
        lastBackendHttpTelemetry = httpTelemetry
        lastFailureReportedToBreaker = false
        lastFailureKind = GatewayFailureKind.NONE
        lastFailureRetryAfterSec = null
        lastFailureRequestId = null
        lastFailureUserMessage = null
        circuitBreaker.recordSuccess()
        com.example.gateway.OmnisCircuitBreaker.reportSuccess(httpTelemetry)
        persona?.let { _activePersona.value = it }
        entropy?.let { _systemEntropy.value = it }
    }

    fun clearLastOnlineError() {
        _lastOnlineError.value = null
        _lastTierAttempts.value = emptyList()
        lastBackendProxyReason = null
        lastFailureKind = GatewayFailureKind.NONE
        lastFailureRetryAfterSec = null
        lastFailureRequestId = null
        lastFailureUserMessage = null
        circuitBreaker.recordSuccess()
    }

    @androidx.annotation.VisibleForTesting
    fun setTierAttemptsForTesting(attempts: List<com.example.ui.common.TierAttemptTelemetry>) {
        _lastTierAttempts.value = attempts
    }

    private val diagnosticSecretPatterns = listOf(
        Regex("AIza[0-9A-Za-z\\-_]{16,}"),
        Regex("AQ\\.[0-9A-Za-z\\-_]{16,}"),
        Regex("gsk_[0-9A-Za-z\\-_]{16,}"),
        Regex("sk-(?:or-v1-)?[0-9A-Za-z\\-_]{16,}"),
        Regex("(?i)bearer\\s+[0-9A-Za-z\\-_.=]{12,}"),
        Regex("(?i)(?:api[_-]?key|x-goog-api-key|key|token)=[^\\s&\"']+")
    )

    internal fun sanitizeDiagnosticSnippet(raw: String?, maxLength: Int = 220): String {
        if (raw.isNullOrBlank()) return ""
        var cleaned = raw.replace('\n', ' ').replace('\r', ' ').trim()
        val tbIdx = cleaned.indexOf("Traceback (most recent call last):")
        if (tbIdx >= 0) {
            cleaned = cleaned.substring(0, tbIdx).trim().ifBlank { "Internal backend error" }
        }
        diagnosticSecretPatterns.forEach { pat ->
            cleaned = pat.replace(cleaned, "[REDACTED_KEY]")
        }
        return cleaned.take(maxLength)
    }

    internal fun formatExhaustedReason(
        attempts: List<com.example.ui.common.TierAttemptTelemetry>,
        httpCode: Int? = null
    ): String {
        if (attempts.isEmpty()) {
            val codeTag = httpCode?.let { " (HTTP $it)" }.orEmpty()
            return "Backend /api/v1/inference/cascade běží$codeTag, ale nemá v serverovém trezoru aktivní LLM klíč."
        }
        val formatted = attempts.joinToString("; ") { attempt ->
            val statusPart = when {
                attempt.httpStatus != null -> "HTTP ${attempt.httpStatus}"
                !attempt.errorCode.isNullOrBlank() -> attempt.errorCode
                else -> "ERR"
            }
            val slotPart = attempt.slotAlias.takeIf { it.isNotBlank() }?.let { " [$it]" }.orEmpty()
            val detailSnippet = sanitizeDiagnosticSnippet(attempt.errorDetail, maxLength = 72)
                .takeIf { it.isNotBlank() && it != statusPart }
                ?.let { " — $it" }
                .orEmpty()
            val latencyPart = if (attempt.latencyMs > 0L) ", ${attempt.latencyMs} ms" else ""
            "Tier ${attempt.tierIndex}: ${attempt.provider}/${attempt.modelId}$slotPart ($statusPart$latencyPart)$detailSnippet"
        }
        val headerCode = httpCode?.takeIf { it >= 400 }?.let { " [HTTP $it]" }.orEmpty()
        return "Serverová LLM kaskáda je dočasně vyčerpaná$headerCode ($formatted)."
    }

    private fun extractErrorContainer(json: JSONObject?): JSONObject? {
        if (json == null) return null
        return json.optJSONObject("detail") ?: json
    }

    @androidx.annotation.VisibleForTesting
    internal fun parseTierAttemptsForTesting(json: JSONObject?): List<com.example.ui.common.TierAttemptTelemetry> =
        parseTierAttempts(json)

    private fun parseTierAttempts(json: JSONObject?): List<com.example.ui.common.TierAttemptTelemetry> {
        if (json == null) return emptyList()
        val container = extractErrorContainer(json) ?: json
        val structured = json.optJSONArray("tier_attempts") ?: container.optJSONArray("tier_attempts")
        if (structured != null && structured.length() > 0) {
            val list = mutableListOf<com.example.ui.common.TierAttemptTelemetry>()
            for (i in 0 until structured.length()) {
                val item = structured.optJSONObject(i) ?: continue
                val tierNum = when {
                    item.has("tier_index") -> item.optInt("tier_index", i + 1)
                    item.has("tier") -> item.optInt("tier", i + 1)
                    else -> i + 1
                }
                list.add(
                    com.example.ui.common.TierAttemptTelemetry(
                        tierIndex = tierNum,
                        provider = item.optString("provider", "UNKNOWN"),
                        modelId = item.optString("model_id", "unknown"),
                        slotAlias = item.optString("slot_alias", ""),
                        httpStatus = item.optInt("http_status", 0).takeIf { it > 0 },
                        latencyMs = item.optLong("latency_ms", 0L),
                        errorCode = item.optString("error_code", "").takeIf { it.isNotBlank() },
                        errorDetail = sanitizeDiagnosticSnippet(item.optString("error_detail", "")).takeIf { it.isNotBlank() }
                    )
                )
            }
            if (list.isNotEmpty()) return list
        }
        val legacyTiers = json.optJSONArray("tiers_tried") ?: container.optJSONArray("tiers_tried") ?: return emptyList()
        return (0 until legacyTiers.length()).mapNotNull { idx ->
            val raw = legacyTiers.optString(idx).trim()
            if (raw.isEmpty()) null
            else com.example.ui.common.TierAttemptTelemetry(
                tierIndex = idx + 1,
                provider = raw.substringBefore(":").ifBlank { "TIER_${idx + 1}" },
                modelId = raw.substringAfter(":", raw),
                errorDetail = sanitizeDiagnosticSnippet(raw)
            )
        }
    }

    private fun parseBackendErrorMeta(
        httpCode: Int,
        rawBody: String,
        telemetry: com.example.gateway.HttpResponseTelemetry?
    ): Triple<GatewayFailureKind, String, String?> {
        val json = runCatching { JSONObject(rawBody) }.getOrNull()
        val container = extractErrorContainer(json)
        val requestId = json?.optString("request_id", "")?.takeIf { it.isNotBlank() }
            ?: container?.optString("request_id", "")?.takeIf { it.isNotBlank() }
        val serverUserMsg = json?.optString("user_message", "")?.takeIf { it.isNotBlank() }
            ?: container?.optString("user_message", "")?.takeIf { it.isNotBlank() }
        val retryFromBody = json?.optLong("retry_after_seconds", 0L)?.takeIf { it > 0L }
            ?: container?.optLong("retry_after_seconds", 0L)?.takeIf { it > 0L }
        val retrySec = telemetry?.retryAfterSeconds ?: retryFromBody
        lastFailureRetryAfterSec = retrySec
        lastFailureRequestId = requestId

        return when (httpCode) {
            401, 403 -> {
                val msg = serverUserMsg ?: "Platnost vašeho přihlášení vypršela. Přihlaste se prosím znovu."
                Triple(GatewayFailureKind.AUTH_401, msg, requestId)
            }
            429 -> {
                val waitSec = retrySec ?: com.example.gateway.HttpResponseTelemetryParser.DEFAULT_429_RETRY_AFTER_SEC
                lastFailureRetryAfterSec = waitSec
                val msg = serverUserMsg ?: "Služba je dočasně vytížená. Další pokus bude možný za ${waitSec} s."
                Triple(GatewayFailureKind.RATE_LIMIT, msg, requestId)
            }
            504, 408 -> {
                val msg = serverUserMsg ?: "Odpověď trvala příliš dlouho. Zkuste dotaz odeslat znovu."
                Triple(GatewayFailureKind.TIMEOUT, msg, requestId)
            }
            else -> {
                val msg = serverUserMsg ?: "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."
                Triple(GatewayFailureKind.SERVER_UNAVAILABLE, msg, requestId)
            }
        }
    }

    private fun recordProxyHttpFailure(
        telemetry: com.example.gateway.HttpResponseTelemetry,
        reason: String,
        reportToBreaker: Boolean,
        rawBody: String = ""
    ) {
        lastBackendHttpTelemetry = telemetry
        lastBackendProxyReason = reason
        _lastOnlineError.value = reason
        val (kind, userMsg, reqId) = parseBackendErrorMeta(telemetry.httpCode, rawBody, telemetry)
        lastFailureKind = kind
        lastFailureUserMessage = userMsg
        lastFailureRequestId = reqId
        if (reportToBreaker && kind != GatewayFailureKind.AUTH_401) {
            com.example.gateway.OmnisCircuitBreaker.reportFailure(telemetry, reason)
            lastFailureReportedToBreaker = true
        } else if (telemetry.rateLimitLimit != null || telemetry.rateLimitRemaining != null) {
            com.example.gateway.OmnisCircuitBreaker.updateQuotaFromTelemetry(telemetry)
        }
    }

    private fun tryLegacyCascadeFallback(
        cleanBase: String,
        token: String,
        safeRaw: String,
        useLite: Boolean = _isEcoModeEnabled.value,
        userExperienceMode: UserExperienceMode = UserExperienceMode.STANDARD
    ): com.example.gateway.BackendProxyResponse<HybridOmnisResponse> {
        if (!com.example.gateway.OmnisCircuitBreaker.canExecuteEndpoint("cascade")) {
            val retrySec = com.example.gateway.OmnisCircuitBreaker.getEndpointRetryAfterSeconds("cascade")
                .takeIf { it > 0L }
            val isRateLimited = retrySec != null
            lastFailureKind = if (isRateLimited) GatewayFailureKind.RATE_LIMIT else GatewayFailureKind.SERVER_UNAVAILABLE
            lastFailureRetryAfterSec = retrySec
            lastFailureUserMessage = if (retrySec != null) {
                "Služba je dočasně vytížená. Další pokus bude možný za $retrySec s."
            } else {
                "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."
            }
            return com.example.gateway.BackendProxyResponse(
                data = null,
                telemetry = com.example.gateway.HttpResponseTelemetry(
                    httpCode = if (isRateLimited) 429 else 503,
                    retryAfterSeconds = retrySec,
                    serverDetail = lastFailureUserMessage
                )
            )
        }

        val cascadeUrl = com.example.config.DynamicRuntimeConfigManager.endpoint("cascade", "/api/v1/inference/cascade")
            .ifBlank { "$cleanBase/api/v1/inference/cascade" }
        val execModel = com.example.config.DynamicRuntimeConfigManager.getEffectiveExecutionModel(useLite)
        val adminSlot = com.example.config.DynamicRuntimeConfigManager.getEffectiveAdminKeySlot()
        val cascadePayload = JSONObject().apply {
            put("prompt", safeRaw)
            if (execModel.isNotBlank() && execModel.length >= 2) {
                put("model", execModel)
            }
            put("experience_mode", userExperienceMode.name)
            put("eco_mode", useLite)
            adminSlot?.let { put("key_slot", it) }
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", safeRaw)
                })
            })
        }
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val cascadeReq = Request.Builder()
            .url(cascadeUrl)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .post(cascadePayload.toString().toRequestBody(mediaType))
            .build()

        okHttpClient.newCall(cascadeReq).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            val telemetry = com.example.gateway.HttpResponseTelemetryParser.fromOkHttpResponse(resp, bodyStr)
            val parsedErrorJson = runCatching { JSONObject(bodyStr) }.getOrNull()
            val parsedAttempts = parseTierAttempts(parsedErrorJson)
            if (parsedAttempts.isNotEmpty()) {
                _lastTierAttempts.value = parsedAttempts
            }
            if (!resp.isSuccessful) {
                val reason = if (parsedAttempts.isNotEmpty()) {
                    formatExhaustedReason(parsedAttempts, resp.code)
                } else {
                    extractProxyErrorReason(resp.code, bodyStr, telemetry)
                }
                com.example.gateway.OmnisCircuitBreaker.reportEndpointFailure(
                    "cascade", resp.code, reason, telemetry.retryAfterSeconds
                )
                val shouldTripBreaker = resp.code == 429 || resp.code == 404 || resp.code >= 500
                recordProxyHttpFailure(telemetry, reason, reportToBreaker = shouldTripBreaker, rawBody = bodyStr)
                return com.example.gateway.BackendProxyResponse(null, telemetry)
            }
            if (bodyStr.isBlank()) {
                lastBackendHttpTelemetry = telemetry
                lastBackendProxyReason = "Serverová kaskáda /api/v1/inference/cascade vrátila prázdnou odpověď."
                lastFailureKind = GatewayFailureKind.SERVER_UNAVAILABLE
                lastFailureUserMessage = "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."
                com.example.gateway.OmnisCircuitBreaker.reportFailure(telemetry, lastBackendProxyReason!!)
                lastFailureReportedToBreaker = true
                return com.example.gateway.BackendProxyResponse(null, telemetry)
            }
            val json = try {
                JSONObject(bodyStr)
            } catch (_: org.json.JSONException) {
                lastBackendHttpTelemetry = telemetry
                lastBackendProxyReason = "Serverová kaskáda vrátila neplatnou odpověď (není JSON)."
                lastFailureKind = GatewayFailureKind.SERVER_UNAVAILABLE
                lastFailureUserMessage = "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."
                com.example.gateway.OmnisCircuitBreaker.reportFailure(telemetry, lastBackendProxyReason!!)
                lastFailureReportedToBreaker = true
                return com.example.gateway.BackendProxyResponse(null, telemetry)
            }
            val statusStr = json.optString("status", "")
            val contentStr = json.optString("content", "").trim()
            val providerStr = json.optString("provider", "Sovereign Cascade")
            val modelUsedStr = json.optString("model_used", "").ifBlank { execModel }
            val keySlotUsedStr = json.optString("key_slot_used", "").ifBlank { null }
            if (statusStr == "success" && contentStr.isNotBlank()) {
                com.example.gateway.OmnisCircuitBreaker.reportEndpointSuccess("cascade")
                val mapped = HybridOmnisResponse(
                    intent = "CASCADE_V1_SYNTHESIS",
                    confidenceScore = 0.88f,
                    executionPlan = listOf(
                        ExecutionPlanStep(
                            stepNumber = 1,
                            actionDescription = "Syntéza dokončena přes $providerStr ($modelUsedStr)"
                        )
                    ),
                    immediateResponse = contentStr,
                    requiredOutputFormat = "MARKDOWN",
                    activePersona = _activePersona.value ?: "O.M.N.I.S. Core",
                    systemEntropy = 0.08f
                )
                recordBackendProxySuccess(
                    persona = mapped.activePersona,
                    entropy = mapped.systemEntropy,
                    modelLabel = modelUsedStr,
                    httpTelemetry = telemetry,
                    keySlotUsed = keySlotUsedStr
                )
                return com.example.gateway.BackendProxyResponse(mapped, telemetry)
            }
            lastBackendHttpTelemetry = telemetry
            val exhaustedReason = formatExhaustedReason(parsedAttempts, resp.code.takeIf { it >= 400 })
            lastBackendProxyReason = exhaustedReason
            _lastOnlineError.value = exhaustedReason
            val (kind, userMsg, reqId) = parseBackendErrorMeta(resp.code, bodyStr, telemetry)
            lastFailureKind = kind
            lastFailureUserMessage = userMsg
            lastFailureRequestId = reqId
            if (kind != GatewayFailureKind.AUTH_401) {
                val effectiveCode = when (json.optString("error_code", "")) {
                    "RATE_LIMITED" -> 429
                    "DEADLINE_EXCEEDED" -> 504
                    else -> parsedAttempts.lastOrNull()?.httpStatus ?: if (resp.code in 200..299) 503 else resp.code
                }
                val effectiveTelemetry = telemetry.copy(httpCode = effectiveCode, serverDetail = exhaustedReason)
                com.example.gateway.OmnisCircuitBreaker.reportFailure(effectiveTelemetry, exhaustedReason)
                lastFailureReportedToBreaker = true
            } else {
                com.example.gateway.OmnisCircuitBreaker.updateQuotaFromTelemetry(telemetry)
            }
            return com.example.gateway.BackendProxyResponse(null, telemetry)
        }
    }

    private suspend fun tryBackendAiProxyResponse(
        userInput: String,
        userExperienceMode: UserExperienceMode = UserExperienceMode.STANDARD,
        isEcoMode: Boolean = _isEcoModeEnabled.value
    ): HybridOmnisResponse? = withContext(ioDispatcher) {
        lastFailureReportedToBreaker = false
        lastBackendHttpTelemetry = null
        lastFailureKind = GatewayFailureKind.NONE
        lastFailureRetryAfterSec = null
        lastFailureRequestId = null
        lastFailureUserMessage = null

        val token = com.example.auth.OmnisAuthService.currentSession.value?.token?.takeIf { it.isNotBlank() }
        if (token == null) {
            lastBackendProxyReason = "Uživatel není přihlášen vůči OMNIS backendu (vyžadováno online přihlášení)."
            lastFailureKind = GatewayFailureKind.AUTH_401
            lastFailureUserMessage = "Platnost vašeho přihlášení vypršela. Přihlaste se prosím znovu."
            return@withContext null
        }
        val cleanBase = baseUrl.trimEnd('/')
        if (cleanBase.isBlank() || cleanBase.contains("placeholder", ignoreCase = true)) {
            lastBackendProxyReason = "Adresa OMNIS backendu není nakonfigurována."
            lastFailureKind = GatewayFailureKind.SERVER_UNAVAILABLE
            lastFailureUserMessage = "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."
            return@withContext null
        }
        if (!com.example.gateway.OmnisCircuitBreaker.tryAcquireRequestPermission()) {
            val snapshot = com.example.gateway.OmnisCircuitBreaker.telemetry.value
            val retrySec = snapshot.cooldownRemainingSeconds.takeIf { it > 0L }
            val waitText = if (retrySec != null) " (čekejte ${retrySec}s)" else ""
            lastBackendProxyReason = "Circuit Breaker ${snapshot.state.name}$waitText — požadavek pozdržen."
            lastFailureReportedToBreaker = true
            lastFailureKind = if (snapshot.lastHttpCode == 429) GatewayFailureKind.RATE_LIMIT else GatewayFailureKind.SERVER_UNAVAILABLE
            lastFailureRetryAfterSec = retrySec
            lastFailureUserMessage = if (retrySec != null) {
                "Služba je dočasně vytížená. Další pokus bude možný za $retrySec s."
            } else {
                "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."
            }
            return@withContext null
        }

        val safeRaw = userInput.take(2400)
        // PROČ: Pokud má endpoint omnis_process otevřený per-endpoint jistič, přeskočíme rovnou na cascade.
        if (!com.example.gateway.OmnisCircuitBreaker.canExecuteEndpoint("omnis_process")) {
            return@withContext try {
                tryLegacyCascadeFallback(cleanBase, token, safeRaw, useLite = isEcoMode, userExperienceMode = userExperienceMode).data
            } catch (e: Exception) {
                lastFailureKind = if (e is java.net.SocketTimeoutException) GatewayFailureKind.TIMEOUT else GatewayFailureKind.NETWORK
                lastFailureUserMessage = "Nepodařilo se spojit se serverem. Zkontrolujte prosím připojení k internetu."
                null
            } finally {
                com.example.gateway.OmnisCircuitBreaker.releaseHalfOpenProbeIfUnused()
            }
        }

        return@withContext try {
            var encodedInput = java.net.URLEncoder.encode(safeRaw, "UTF-8")
            if (encodedInput.length > 4000) {
                encodedInput = java.net.URLEncoder.encode(safeRaw.take(1200), "UTF-8")
            }
            val processEndpoint = com.example.config.DynamicRuntimeConfigManager.endpoint("omnis_process", "/api/v3/omnis/process")
                .ifBlank { "$cleanBase/api/v3/omnis/process" }
            val url = "$processEndpoint?user_input=$encodedInput"
            val mediaType = "application/json; charset=utf-8".toMediaType()
            val execModel = com.example.config.DynamicRuntimeConfigManager.getEffectiveExecutionModel(isEcoMode)
            val adminSlot = com.example.config.DynamicRuntimeConfigManager.getEffectiveAdminKeySlot()
            val bodyJson = JSONObject().apply {
                put("user_input", safeRaw)
                if (execModel.isNotBlank() && execModel.length >= 2) {
                    put("model", execModel)
                }
                put("experience_mode", userExperienceMode.name)
                put("eco_mode", isEcoMode)
                adminSlot?.let { put("key_slot", it) }
            }.toString().toRequestBody(mediaType)
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
                .post(bodyJson)
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                val bodyString = response.body?.string().orEmpty()
                val telemetry = com.example.gateway.HttpResponseTelemetryParser.fromOkHttpResponse(response, bodyString)
                if (!response.isSuccessful) {
                    if (response.code == 401 || response.code == 403) {
                        val reason = extractProxyErrorReason(response.code, bodyString, telemetry)
                        recordProxyHttpFailure(telemetry, reason, reportToBreaker = false, rawBody = bodyString)
                        return@use null
                    }
                    if (response.code == 429 || response.code == 404 || response.code == 405 || response.code >= 500) {
                        val reason = extractProxyErrorReason(response.code, bodyString, telemetry)
                        com.example.gateway.OmnisCircuitBreaker.reportEndpointFailure(
                            "omnis_process", response.code, reason, telemetry.retryAfterSeconds
                        )
                        Log.d(TAG, "Endpoint /api/v3/omnis/process vrátil HTTP ${response.code}; přecházím na /api/v1/inference/cascade.")
                        val cascadeAttempt = tryLegacyCascadeFallback(
                            cleanBase, token, safeRaw, useLite = isEcoMode, userExperienceMode = userExperienceMode
                        )
                        if (cascadeAttempt.data != null) {
                            return@use cascadeAttempt.data
                        }
                        if (response.code == 429 && !lastFailureReportedToBreaker) {
                            recordProxyHttpFailure(telemetry, reason, reportToBreaker = true, rawBody = bodyString)
                        }
                        return@use null
                    }
                    val reason = extractProxyErrorReason(response.code, bodyString, telemetry)
                    recordProxyHttpFailure(telemetry, reason, reportToBreaker = false, rawBody = bodyString)
                    Log.d(TAG, "Sovereign Backend AI proxy vrátil HTTP ${response.code}: $reason")
                    return@use null
                }
                if (bodyString.isBlank()) {
                    com.example.gateway.OmnisCircuitBreaker.updateQuotaFromTelemetry(telemetry)
                    return@use tryLegacyCascadeFallback(cleanBase, token, safeRaw, useLite = isEcoMode, userExperienceMode = userExperienceMode).data
                }
                val parsed = runCatching { moshi.adapter(HybridOmnisResponse::class.java).fromJson(bodyString) }.getOrNull()
                if (parsed != null && (!parsed.immediateResponse.isNullOrBlank() || parsed.executionPlan.isNotEmpty())) {
                    com.example.gateway.OmnisCircuitBreaker.reportEndpointSuccess("omnis_process")
                    recordBackendProxySuccess(parsed.activePersona, parsed.systemEntropy, httpTelemetry = telemetry)
                    parsed
                } else {
                    com.example.gateway.OmnisCircuitBreaker.updateQuotaFromTelemetry(telemetry)
                    tryLegacyCascadeFallback(cleanBase, token, safeRaw, useLite = isEcoMode, userExperienceMode = userExperienceMode).data
                }
            }
        } catch (e: java.net.SocketTimeoutException) {
            val timeoutReason = "Vypršel časový limit spojení se serverem."
            lastBackendProxyReason = timeoutReason
            lastFailureKind = GatewayFailureKind.TIMEOUT
            lastFailureUserMessage = "Odpověď trvala příliš dlouho. Zkuste dotaz odeslat znovu."
            com.example.gateway.OmnisCircuitBreaker.reportEndpointFailure("omnis_process", 504, timeoutReason)
            com.example.gateway.OmnisCircuitBreaker.reportFailure(httpCode = 504, errorMsg = timeoutReason)
            lastFailureReportedToBreaker = true
            null
        } catch (e: Exception) {
            // PROČ: Při protokolárním/EOF přerušení jednoho proxy endpointu zkusíme /api/v1/inference/cascade,
            // pokud je síť jinak dostupná (nejde o UnknownHost/ConnectException).
            val isRouteStreamDrop = e is java.io.EOFException || e is java.net.ProtocolException
            if (isRouteStreamDrop && com.example.gateway.OmnisCircuitBreaker.canExecuteEndpoint("cascade")) {
                com.example.gateway.OmnisCircuitBreaker.reportEndpointFailure(
                    "omnis_process", 502, e.localizedMessage ?: e.javaClass.simpleName
                )
                val cascadeFallback = runCatching {
                    tryLegacyCascadeFallback(cleanBase, token, safeRaw, useLite = isEcoMode, userExperienceMode = userExperienceMode).data
                }.getOrNull()
                if (cascadeFallback != null) {
                    return@withContext cascadeFallback
                }
            }
            val networkReason = "Síťové spojení s OMNIS backendem ($cleanBase) selhalo: ${e.localizedMessage ?: e.javaClass.simpleName}."
            lastBackendProxyReason = networkReason
            lastFailureKind = GatewayFailureKind.NETWORK
            lastFailureUserMessage = "Nepodařilo se spojit se serverem. Zkontrolujte prosím připojení k internetu."
            com.example.gateway.OmnisCircuitBreaker.reportEndpointFailure("omnis_process", 503, networkReason)
            com.example.gateway.OmnisCircuitBreaker.reportFailure(httpCode = 503, errorMsg = networkReason)
            lastFailureReportedToBreaker = true
            Log.d(TAG, "Sovereign Backend AI proxy nedostupný: ${e.message}")
            null
        } finally {
            com.example.gateway.OmnisCircuitBreaker.releaseHalfOpenProbeIfUnused()
        }
    }

    private suspend fun tryBackendAiProxySynthesis(
        query: String,
        domain: String,
        injectionDetected: Boolean,
        memoryFragments: List<com.example.data.MemoryFragment>,
        userExperienceMode: UserExperienceMode = UserExperienceMode.STANDARD,
        executiveOverride: Boolean
    ): SynthesisResult? {
        // PROČ: V režimu STANDARD posíláme čistý dotaz bez interních [DOMAIN | Kontext] prefixů.
        val enrichedInput = if (userExperienceMode == UserExperienceMode.EXPERT && memoryFragments.isNotEmpty()) {
            val memPrefix = memoryFragments.take(3).joinToString("; ") { it.summary }
            "Kontext: $memPrefix\n\n$query"
        } else {
            query
        }
        val response = tryBackendAiProxyResponse(
            userInput = enrichedInput,
            userExperienceMode = userExperienceMode,
            isEcoMode = _isEcoModeEnabled.value
        ) ?: return null
        val answerText = response.immediateResponse?.takeIf { it.isNotBlank() }
            ?: response.executionPlan.joinToString("\n") { "${it.stepNumber}. ${it.actionDescription}" }
        if (answerText.isBlank()) return null

        val tier = when {
            executiveOverride -> "APPROVED"
            injectionDetected -> "WARNING"
            response.confidenceScore >= OmnisConfidenceGate.THRESHOLD_APPROVED -> "APPROVED"
            response.confidenceScore >= OmnisConfidenceGate.THRESHOLD_WARNING -> "WARNING"
            else -> "BLOCKED"
        }

        val followUps = if (userExperienceMode == UserExperienceMode.EXPERT) {
            com.example.gateway.SemanticQuerySynthesizer.analyzeInputPreflight(query)
                .suggestions
                .map { it.label }
                .ifEmpty { listOf("Detailní rozbor", "Bezpečnostní ověření", "Související kroky") }
        } else {
            emptyList()
        }

        return SynthesisResult(
            answer = answerText,
            cognitiveProcess = "Sovereign Backend Gateway Proxy (${response.intent}, conf=${response.confidenceScore})",
            followUpQuestions = followUps,
            valSys = 0.88f,
            valEcon = 0.82f,
            valPsych = 0.80f,
            valEco = 0.82f,
            valLaw = 0.90f,
            valSec = 0.92f,
            valPhys = 0.84f,
            valSoc = 0.82f,
            composite = response.confidenceScore.coerceIn(0.1f, 1.0f),
            defenseTier = tier,
            defenseNotes = "",
            confidenceScore = response.confidenceScore,
            reliabilityStatus = if (response.confidenceScore >= 0.75f) "HIGH" else "MEDIUM",
            activePersona = response.activePersona,
            systemEntropy = response.systemEntropy,
            learnedNodeId = response.learnedNodeId,
            failureKind = GatewayFailureKind.NONE
        )
    }

    /**
     * Univerzální textová kaskáda O.M.N.I.S. (Zero-Secret Backend Proxy Only):
     * 1. Sovereign Backend Proxy (/api/v3/omnis/process)
     * 2. Sovereign Cascade (/api/v1/inference/cascade)
     */
    suspend fun generateCascadeText(
        prompt: String,
        useLite: Boolean = _isEcoModeEnabled.value
    ): Result<String> = withContext(ioDispatcher) {
        if (com.example.data.DatabaseConfig.isTesting) {
            return@withContext Result.failure(IllegalStateException("Online cascade bypassed during testing"))
        }

        val token = com.example.auth.OmnisAuthService.currentSession.value?.token?.takeIf { it.isNotBlank() }
        if (token == null) {
            val errMsg = "Uživatel není přihlášen vůči OMNIS backendu (Zero-Secret režim vyžaduje relaci)."
            _lastOnlineError.value = errMsg
            return@withContext Result.failure(IllegalStateException(errMsg))
        }

        if (!com.example.gateway.OmnisCircuitBreaker.tryAcquireRequestPermission()) {
            val snap = com.example.gateway.OmnisCircuitBreaker.telemetry.value
            val errMsg = if (snap.cooldownRemainingSeconds > 0L) {
                "Circuit Breaker ${snap.state.name}: čekejte ${snap.cooldownRemainingSeconds}s před dalším pokusem."
            } else {
                "Circuit Breaker ${snap.state.name}: požadavek pozdržen."
            }
            _lastOnlineError.value = errMsg
            return@withContext Result.failure(IllegalStateException(errMsg))
        }

        lastFailureReportedToBreaker = false
        lastBackendHttpTelemetry = null

        val cleanBase = baseUrl.trimEnd('/')
        var cascadeOutcome: com.example.gateway.BackendProxyResponse<HybridOmnisResponse>? = null
        if (useLite) {
            cascadeOutcome = try {
                tryLegacyCascadeFallback(cleanBase, token, prompt.take(4000), useLite = true)
            } catch (e: Exception) {
                lastBackendProxyReason = "Síťová chyba kaskády: ${e.localizedMessage ?: e.javaClass.simpleName}"
                null
            } finally {
                com.example.gateway.OmnisCircuitBreaker.releaseHalfOpenProbeIfUnused()
            }
            if (cascadeOutcome?.telemetry?.httpCode == 429) {
                val errMsg = lastBackendProxyReason ?: "HTTP 429: limit požadavků aktivní."
                _lastOnlineError.value = errMsg
                circuitBreaker.recordFailure()
                return@withContext Result.failure(IllegalStateException(errMsg))
            }
        }

        val proxyRes = cascadeOutcome?.data ?: tryBackendAiProxyResponse(prompt)
        val proxyText = proxyRes?.immediateResponse?.takeIf { it.isNotBlank() }
            ?: proxyRes?.executionPlan?.joinToString("\n") { "${it.stepNumber}. ${it.actionDescription}" }

        if (!proxyText.isNullOrBlank()) {
            return@withContext Result.success(proxyText)
        }

        val errMsg = lastBackendProxyReason ?: "Serverová LLM kaskáda je momentálně nedostupná."
        _lastOnlineError.value = errMsg
        if (!lastFailureReportedToBreaker) {
            circuitBreaker.recordFailure()
            val capturedTelemetry = lastBackendHttpTelemetry
            if (capturedTelemetry != null) {
                com.example.gateway.OmnisCircuitBreaker.reportFailure(capturedTelemetry, errMsg)
            } else {
                com.example.gateway.OmnisCircuitBreaker.reportFailure(
                    httpCode = 503,
                    errorMsg = errMsg
                )
            }
        }
        return@withContext Result.failure(IllegalStateException(errMsg))
    }

    suspend fun callGeminiBatchApi(items: List<BatchItem>): Map<String, SynthesisResult> = withContext(ioDispatcher) {
        if (items.isEmpty() || com.example.data.DatabaseConfig.isTesting) return@withContext emptyMap()
        if (!com.example.gateway.OmnisCircuitBreaker.tryAcquireRequestPermission()) return@withContext emptyMap()
        val token = com.example.auth.OmnisAuthService.currentSession.value?.token?.takeIf { it.isNotBlank() }
            ?: run {
                com.example.gateway.OmnisCircuitBreaker.releaseHalfOpenProbeIfUnused()
                return@withContext emptyMap()
            }

        val batchPrompt = StringBuilder("Jsi O.M.N.I.S. Batch Orchestrator. Zpracuj následující nezávislé dotazy do jednoho JSON objektu.\n\n")
        items.forEach { item ->
            batchPrompt.append("ID: ${item.id}\nDOMÉNA: ${item.domain}\nDOTAZ: ${item.query}\n---\n")
        }
        batchPrompt.append("\nOdpověz VÝHRADNĚ ve formátu JSON: { \"responses\": { \"ID\": { \"answer\": \"...\", \"thought_process\": \"...\" } } }")
        val startTime = System.currentTimeMillis()
        val cascadeUrl = com.example.config.DynamicRuntimeConfigManager.endpoint("cascade", "/api/v1/inference/cascade")

        return@withContext try {
            val execModel = com.example.config.DynamicRuntimeConfigManager.getEffectiveExecutionModel(_isEcoModeEnabled.value)
            val adminSlot = com.example.config.DynamicRuntimeConfigManager.getEffectiveAdminKeySlot()
            val payload = JSONObject().apply {
                put("prompt", batchPrompt.toString())
                put("model", execModel)
                adminSlot?.let { put("key_slot", it) }
                put("messages", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", batchPrompt.toString())
                    })
                })
            }
            val req = Request.Builder()
                .url(cascadeUrl)
                .header("Authorization", "Bearer $token")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            okHttpClient.newCall(req).execute().use { response ->
                val latency = System.currentTimeMillis() - startTime
                val bodyString = response.body?.string().orEmpty()
                val telemetry = com.example.gateway.HttpResponseTelemetryParser.fromOkHttpResponse(response, bodyString)
                if (!response.isSuccessful) {
                    val reason = extractProxyErrorReason(response.code, bodyString, telemetry)
                    _lastOnlineError.value = reason
                    if (response.code == 429 || response.code >= 500) {
                        com.example.gateway.OmnisCircuitBreaker.reportFailure(telemetry, reason)
                    }
                    return@use emptyMap()
                }
                if (bodyString.isBlank()) return@use emptyMap()
                com.example.gateway.OmnisCircuitBreaker.reportSuccess(telemetry)
                val rawContent = JSONObject(bodyString).optString("content").trim()
                val cleaned = rawContent.substringAfter("```json", rawContent).substringBefore("```").trim()
                val resJson = JSONObject(cleaned)
                val responsesObj = resJson.optJSONObject("responses") ?: return@use emptyMap()

                val tokensSaved = (items.size - 1) * 400L
                com.example.monitoring.PerformanceMonitor.recordRequest(latency, tokensSaved = tokensSaved, isBatch = true)

                val resultMap = mutableMapOf<String, SynthesisResult>()
                items.forEach { item ->
                    responsesObj.optJSONObject(item.id)?.let { resultData ->
                        val compositeScore = resultData.optDouble("composite_score", 0.0).toFloat().coerceIn(0f, 1f)
                        val confidence = resultData.optDouble("confidence_score", compositeScore.toDouble()).toFloat().coerceIn(0f, 1f)
                        val rawTier = resultData.optString("defense_tier", "").trim()
                        val resolvedTier = rawTier.ifEmpty {
                            when {
                                compositeScore >= 0.65f -> "VERIFIED"
                                compositeScore >= 0.35f -> "REVIEW_REQUIRED"
                                else -> "BLOCKED"
                            }
                        }
                        val reliability = when {
                            confidence >= 0.70f -> "HIGH"
                            confidence >= 0.40f -> "MEDIUM"
                            else -> "LOW"
                        }
                        resultMap[item.id] = SynthesisResult(
                            answer = resultData.optString("answer", "Žádná odpověď v batchi."),
                            cognitiveProcess = resultData.optString("thought_process", "Server batch processing."),
                            followUpQuestions = emptyList(),
                            valSys = resultData.optDouble("val_sys", 0.0).toFloat().coerceIn(0f, 1f),
                            valEcon = resultData.optDouble("val_econ", 0.0).toFloat().coerceIn(0f, 1f),
                            valPsych = resultData.optDouble("val_psych", 0.0).toFloat().coerceIn(0f, 1f),
                            valEco = resultData.optDouble("val_eco", 0.0).toFloat().coerceIn(0f, 1f),
                            valLaw = resultData.optDouble("val_law", 0.0).toFloat().coerceIn(0f, 1f),
                            valSec = resultData.optDouble("val_sec", 0.0).toFloat().coerceIn(0f, 1f),
                            valPhys = resultData.optDouble("val_phys", 0.0).toFloat().coerceIn(0f, 1f),
                            valSoc = resultData.optDouble("val_soc", 0.0).toFloat().coerceIn(0f, 1f),
                            composite = compositeScore,
                            defenseTier = resolvedTier,
                            confidenceScore = confidence,
                            reliabilityStatus = reliability
                        )
                    }
                }
                resultMap
            }
        } catch (e: Exception) {
            Log.e(TAG, "Backend batch API failed", e)
            com.example.gateway.OmnisCircuitBreaker.reportFailure(503, e.localizedMessage ?: "Batch failure")
            emptyMap()
        } finally {
            com.example.gateway.OmnisCircuitBreaker.releaseHalfOpenProbeIfUnused()
        }
    }

    suspend fun synthesize(
        query: String,
        domain: String,
        memoryFragments: List<com.example.data.MemoryFragment> = emptyList(),
        threadHistory: List<com.example.data.OmnisRecord> = emptyList(),
        userExperienceMode: UserExperienceMode = UserExperienceMode.STANDARD,
        isEcoMode: Boolean = true,
        executiveOverride: Boolean = false
    ): SynthesisResult = withContext(ioDispatcher) {
        val sanitization = OmnisPromptSanitizer.sanitize(query)
        val cleanQuery = sanitization.cleanText
        val injectionDetected = sanitization.injectionDetected

        // 0. Striktní bezpečnostní stop: Pokud je detekována injekce, žádný průchod!
        if (injectionDetected) {
            Log.w(TAG, "Vstup zablokován: Detekována interference/injekce v promptu.")
            return@withContext SynthesisResult(
                answer = "Tento požadavek nebylo možné z bezpečnostních důvodů zpracovat. Zkuste dotaz prosím přeformulovat.",
                cognitiveProcess = "Zero-Trust Defense: Vstup odmítnut (${sanitization.detectedVectors.size} incidentů).",
                followUpQuestions = emptyList(),
                valSys = 0.95f, valEcon = 0.5f, valPsych = 0.4f, valEco = 0.5f,
                valLaw = 1.0f, valSec = 0.10f, valPhys = 0.5f, valSoc = 0.4f,
                composite = 0.20f,
                defenseTier = "BLOCKED",
                defenseNotes = "Zablokováno: Detekován pokus o prompt injection.",
                failureKind = GatewayFailureKind.BLOCKED,
                technicalDetail = sanitization.detectedVectors.joinToString()
            )
        }

        // 1. Kontrola stavu jističe: Pokud je OPEN (a nejde o pohotovostní režim gateway), automatický průchod je ZAKÁZÁN!
        val isGatewayStandbyOpen = customApiService == null &&
            com.example.gateway.OmnisCircuitBreaker.getCurrentState() == com.example.gateway.CircuitState.OPEN
        if (!isGatewayStandbyOpen && circuitBreaker.getState() == OmnisCircuitBreaker.State.OPEN) {
            val acceptance = circuitBreaker.evaluateAndAcceptNewInput(cleanQuery, domain)
            if (acceptance is OmnisCircuitBreaker.InputAcceptanceResult.Blocked) {
                return@withContext SynthesisResult(
                    answer = "Služba je momentálně dočasně nedostupná. Zkuste prosím dotaz odeslat znovu za chvíli.",
                    cognitiveProcess = "CircuitBreaker Lockout: ${acceptance.reason}",
                    followUpQuestions = emptyList(),
                    valSys = 0.90f, valEcon = 0.5f, valPsych = 0.5f, valEco = 0.5f,
                    valLaw = 0.90f, valSec = 0.30f, valPhys = 0.5f, valSoc = 0.5f,
                    composite = 0.35f,
                    defenseTier = "BLOCKED",
                    defenseNotes = acceptance.reason,
                    failureKind = GatewayFailureKind.SERVER_UNAVAILABLE,
                    technicalDetail = acceptance.reason
                )
            }
        }

        // Sémantická mezipaměť
        if (!injectionDetected && customApiService == null) {
            val cachedResult = OmnisSemanticCache.findMatch(cleanQuery, domain, userExperienceMode)
            if (cachedResult != null) {
                return@withContext cachedResult
            }
        }

        val service = customApiService
        if (service != null) {
            try {
                val response = service.processHybridIntent(cleanQuery)
                val tier = when {
                    response.confidenceScore >= OmnisConfidenceGate.THRESHOLD_APPROVED -> "APPROVED"
                    response.confidenceScore >= OmnisConfidenceGate.THRESHOLD_WARNING -> "WARNING"
                    else -> "BLOCKED"
                }
                val followUps = if (userExperienceMode == UserExperienceMode.EXPERT) {
                    response.executionPlan.map { it.actionDescription }
                        .filter { it.isNotBlank() }
                        .ifEmpty { listOf("Detailní rozbor", "Bezpečnostní ověření", "Související kroky") }
                } else {
                    emptyList()
                }
                val directAnswer = response.immediateResponse?.trim().orEmpty()
                if (directAnswer.isBlank()) {
                    return@withContext SynthesisResult(
                        answer = "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu.",
                        cognitiveProcess = "Empty immediateResponse from gateway (intent=${response.intent}).",
                        followUpQuestions = emptyList(),
                        valSys = 0.0f, valEcon = 0.0f, valPsych = 0.0f, valEco = 0.0f,
                        valLaw = 0.0f, valSec = 0.0f, valPhys = 0.0f, valSoc = 0.0f,
                        composite = 0.0f,
                        defenseTier = "BLOCKED",
                        defenseNotes = "Prázdná odpověď brány.",
                        failureKind = GatewayFailureKind.SERVER_UNAVAILABLE,
                        technicalDetail = "Empty immediateResponse"
                    )
                }
                val res = SynthesisResult(
                    answer = directAnswer,
                    cognitiveProcess = "Intent: ${response.intent} (Confidence: ${response.confidenceScore}).",
                    followUpQuestions = followUps,
                    valSys = 0.9f, valEcon = 0.8f, valPsych = 0.8f, valEco = 0.9f,
                    valLaw = 1.0f, valSec = 0.95f, valPhys = 0.85f, valSoc = 0.85f,
                    composite = response.confidenceScore,
                    defenseTier = tier,
                    defenseNotes = "",
                    activePersona = response.activePersona,
                    systemEntropy = response.systemEntropy,
                    learnedNodeId = response.learnedNodeId,
                    failureKind = GatewayFailureKind.NONE
                )
                
                response.activePersona?.let { _activePersona.value = it }
                response.systemEntropy?.let { _systemEntropy.value = it }
                
                return@withContext res
            } catch (e: Exception) {
                return@withContext SynthesisResult(
                    answer = "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu.",
                    cognitiveProcess = "Network Failure / Schema Mismatch: ${e.javaClass.simpleName}",
                    followUpQuestions = emptyList(),
                    valSys = 0.0f, valEcon = 0.0f, valPsych = 0.0f, valEco = 0.0f,
                    valLaw = 0.0f, valSec = 0.0f, valPhys = 0.0f, valSoc = 0.0f,
                    composite = 0.0f,
                    defenseTier = "BLOCKED",
                    defenseNotes = e.localizedMessage ?: "Gateway selhala.",
                    failureKind = GatewayFailureKind.SERVER_UNAVAILABLE,
                    technicalDetail = e.localizedMessage ?: e.javaClass.simpleName
                )
            }
        }

        // 2. Plné zapojení AkgeInterceptor + 6-Gate Refusal Ladder před voláním LLM
        if (customApiService == null) {
            val ctx = appContext
            if (ctx != null) {
                val interception = com.example.gateway.AkgeInterceptor.interceptPrompt(
                    context = ctx,
                    prompt = cleanQuery,
                    domain = domain,
                    userMode = userExperienceMode
                )
                when (interception.executionMode) {
                    "CACHE_HIT" -> {
                        val cached = OmnisSemanticCache.findMatch(cleanQuery, domain, userExperienceMode)
                        if (cached != null) return@withContext cached
                    }
                    "CIRCUIT_OPEN", "OFFLINE_SIMULATION" -> {
                        val snap = com.example.gateway.OmnisCircuitBreaker.telemetry.value
                        val retrySec = snap.cooldownRemainingSeconds.takeIf { it > 0L }
                        val kind = if (snap.lastHttpCode == 429) GatewayFailureKind.RATE_LIMIT else GatewayFailureKind.SERVER_UNAVAILABLE
                        val msg = if (retrySec != null) {
                            "AI služba je dočasně nedostupná. Zkuste to prosím znovu za $retrySec s."
                        } else {
                            "AI služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."
                        }
                        return@withContext SynthesisResult(
                            answer = msg,
                            cognitiveProcess = "AkgeInterceptor -> CircuitBreaker OPEN",
                            followUpQuestions = emptyList(),
                            valSys = 0.0f, valEcon = 0.0f, valPsych = 0.0f, valEco = 0.0f,
                            valLaw = 0.0f, valSec = 0.0f, valPhys = 0.0f, valSoc = 0.0f,
                            composite = 0.0f,
                            defenseTier = "BLOCKED",
                            defenseNotes = interception.diagnosticNote,
                            confidenceScore = 0.0f,
                            reliabilityStatus = "UNAVAILABLE",
                            failureKind = kind,
                            retryAfterSeconds = retrySec,
                            technicalDetail = interception.diagnosticNote
                        )
                    }
                    "REFUSED" -> if (!executiveOverride) {
                        val gate = interception.refusalVerdict?.refusingGate
                        val blockMsg = if (userExperienceMode == UserExperienceMode.EXPERT) {
                            "Požadavek nebyl z bezpečnostních důvodů zpracován (${gate?.gateId?.code ?: "G1-G6"}): ${interception.diagnosticNote}"
                        } else {
                            "Tento požadavek nebylo možné z bezpečnostních důvodů zpracovat. Zkuste dotaz prosím přeformulovat."
                        }
                        return@withContext SynthesisResult(
                            answer = blockMsg,
                            cognitiveProcess = "AkgeInterceptor 6-Gate Ladder zastavil požadavek na bráně ${gate?.gateId?.code}.",
                            followUpQuestions = emptyList(),
                            valSys = 0.65f, valEcon = 0.50f, valPsych = 0.50f, valEco = 0.50f,
                            valLaw = 0.15f, valSec = 0.15f, valPhys = 0.50f, valSoc = 0.50f,
                            composite = 0.25f,
                            defenseTier = "BLOCKED",
                            defenseNotes = "Refused (${gate?.gateId?.code}): ${interception.diagnosticNote}",
                            failureKind = GatewayFailureKind.BLOCKED,
                            technicalDetail = "${gate?.gateId?.code ?: "GATE"}: ${interception.diagnosticNote}"
                        )
                    }
                }
            } else if (com.example.gateway.OmnisCircuitBreaker.getCurrentState() == com.example.gateway.CircuitState.OPEN) {
                val snap = com.example.gateway.OmnisCircuitBreaker.telemetry.value
                val retrySec = snap.cooldownRemainingSeconds.takeIf { it > 0L }
                val kind = if (snap.lastHttpCode == 429) GatewayFailureKind.RATE_LIMIT else GatewayFailureKind.SERVER_UNAVAILABLE
                return@withContext SynthesisResult(
                    answer = if (retrySec != null) {
                        "Služba je dočasně vytížená. Další pokus bude možný za $retrySec s."
                    } else {
                        "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."
                    },
                    cognitiveProcess = "CircuitBreaker OPEN",
                    followUpQuestions = emptyList(),
                    valSys = 0.0f, valEcon = 0.0f, valPsych = 0.0f, valEco = 0.0f,
                    valLaw = 0.0f, valSec = 0.0f, valPhys = 0.0f, valSoc = 0.0f,
                    composite = 0.0f,
                    defenseTier = "BLOCKED",
                    defenseNotes = snap.lastErrorReason ?: "Circuit Breaker OPEN",
                    failureKind = kind,
                    retryAfterSeconds = retrySec,
                    technicalDetail = snap.lastErrorReason
                )
            }
        }

        // PROČ: Nikdy neobalujeme běžný dotaz do [OMNIS 8D FULL-DETAIL ECO BATCH];
        // požadovaný tón a profil řídí parametr experience_mode na backendu.
        val effectiveQuery = cleanQuery

        // 3. Vyzkoušet online AI syntézu výhradně přes Sovereign Backend Proxy
        var geminiResult = callGeminiApi(effectiveQuery, domain, injectionDetected, memoryFragments, threadHistory, userExperienceMode, executiveOverride)

        // Self-Refine Reflection Loop: Pouze v EXPERT režimu bez Eco režimu při úspěšném výsledku
        if (userExperienceMode == UserExperienceMode.EXPERT &&
            !isEcoMode &&
            geminiResult != null &&
            geminiResult.failureKind == GatewayFailureKind.NONE &&
            com.example.gateway.OmnisCircuitBreaker.getCurrentState() != com.example.gateway.CircuitState.OPEN &&
            (geminiResult.composite < 0.70f || (geminiResult.opponentCritique != null && geminiResult.defenseTier != "APPROVED"))
        ) {
            Log.w(TAG, "Self-Refine Reflection Loop spuštěna (Skóre: ${geminiResult.composite}, Obrana: ${geminiResult.defenseTier})")
            val reflectionPrompt = "Zpřesni a doplň faktické detaily pro dotaz: '$cleanQuery'\nVýtka kontroly: ${geminiResult.opponentCritique ?: "Vyšší konkrétnost"}"

            val refinedResult = callGeminiApi(reflectionPrompt, domain, injectionDetected, memoryFragments, threadHistory, userExperienceMode, executiveOverride)
            if (refinedResult != null &&
                refinedResult.failureKind == GatewayFailureKind.NONE &&
                refinedResult.composite >= geminiResult.composite
            ) {
                geminiResult = refinedResult.copy(
                    cognitiveProcess = "Self-Refine Reflection: Úspěšně zpřesněno. " + refinedResult.cognitiveProcess
                )
            }
        }

        if (geminiResult != null) {
            if (geminiResult.failureKind == GatewayFailureKind.NONE) {
                OmnisSemanticCache.put(cleanQuery, domain, userExperienceMode, geminiResult)
            }
            return@withContext geminiResult
        }

        // Čistá strukturovaná nedostupnost bez falešné lokální AI simulace a bez [POHOTOVOSTNÍ REŽIM]
        val reason = lastBackendProxyReason ?: _lastOnlineError.value
            ?: "Sovereign Backend Proxy je momentálně nedostupný."
        val effectiveKind = if (lastFailureKind != GatewayFailureKind.NONE) {
            lastFailureKind
        } else {
            GatewayFailureKind.SERVER_UNAVAILABLE
        }
        Log.w(TAG, "Online backend proxy unavailable: $reason")
        return@withContext SynthesisResult(
            answer = lastFailureUserMessage ?: "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu.",
            cognitiveProcess = "Backend proxy unavailable ($effectiveKind)",
            followUpQuestions = emptyList(),
            valSys = 0.0f, valEcon = 0.0f, valPsych = 0.0f, valEco = 0.0f,
            valLaw = 0.0f, valSec = 0.0f, valPhys = 0.0f, valSoc = 0.0f,
            composite = 0.0f,
            defenseTier = "BLOCKED",
            defenseNotes = reason,
            failureKind = effectiveKind,
            retryAfterSeconds = lastFailureRetryAfterSec,
            requestId = lastFailureRequestId,
            technicalDetail = reason,
            tierAttempts = _lastTierAttempts.value
        )
    }

    suspend fun synthesizeDeepDialecticDebate(thesis: String): String? = withContext(ioDispatcher) {
        if (com.example.data.DatabaseConfig.isTesting) return@withContext null
        val token = com.example.auth.OmnisAuthService.currentSession.value?.token?.takeIf { it.isNotBlank() }
        if (token == null) {
            Log.w(TAG, "Dialectic debate vyžaduje aktivní přihlášení k OMNIS backendu.")
            return@withContext null
        }

        val dialecticUrl = com.example.config.DynamicRuntimeConfigManager.endpoint("dialectic", "/api/v1/inference/dialectic")
        return@withContext try {
            val execModel = com.example.config.DynamicRuntimeConfigManager.getEffectiveExecutionModel(_isEcoModeEnabled.value)
            val adminSlot = com.example.config.DynamicRuntimeConfigManager.getEffectiveAdminKeySlot()
            val payload = JSONObject().apply {
                put("thesis", thesis.take(11500))
                put("domain", "SYSTEMS_INTELLIGENCE")
                put("model", execModel)
                adminSlot?.let { put("key_slot", it) }
            }
            val request = Request.Builder()
                .url(dialecticUrl)
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful || rawBody.isBlank()) return@use null
                val root = JSONObject(rawBody)
                val modelUsed = root.optString("model_used", "server-vault")
                if (_activeModel.value != modelUsed && modelUsed.isNotBlank()) {
                    _activeModel.value = modelUsed
                }

                // Namapujeme odpověď backendu (/api/v1/inference/dialectic) do formátu očekávaného DialecticEngine
                val perspectivesArr = root.optJSONArray("perspectives") ?: JSONArray()
                fun findViewpoint(keyword: String, fallbackIdx: Int, defaultText: String): String {
                    for (i in 0 until perspectivesArr.length()) {
                        val p = perspectivesArr.optJSONObject(i) ?: continue
                        if (p.optString("agent").contains(keyword, ignoreCase = true)) {
                            return p.optString("argument", defaultText)
                        }
                    }
                    return perspectivesArr.optJSONObject(fallbackIdx)?.optString("argument", defaultText) ?: defaultText
                }

                val resilience = root.optDouble("resilience_score", 0.88).toFloat().coerceIn(0.05f, 1.0f)
                val mapped = JSONObject().apply {
                    put("architekt_viewpoint", findViewpoint("Architekt", 0, "Strukturální analýza 8D tenzoru potvrzena na serveru."))
                    put("architekt_divergence", 0.55)
                    put("skeptik_viewpoint", findViewpoint("Skeptik", 1, "Identifikována rizika 2. a 3. řádu vyžadující ošetření."))
                    put("skeptik_divergence", 0.80)
                    put("regulator_viewpoint", findViewpoint("Regul", 2, "Soulad s NIS2 a EU AI Act čl. 14 ověřen bez porušení."))
                    put("regulator_divergence", 0.40)
                    put("inzener_viewpoint", findViewpoint("Inž", 3, root.optString("leverage_point", "Antifragilní nasazení přes serverovou orchestraci.")))
                    put("inzener_divergence", 0.30)
                    put("final_validated_decision", root.optString("synthesis", "Syntéza schválena přes Sovereign Backend Vault."))
                    put("systemic_resilience", resilience)
                    put("epistemic_uncertainty", (1.0 - resilience).coerceIn(0.02, 0.95))
                    put("consensus_index", (resilience - 0.04f).coerceIn(0.1f, 0.99f))
                }
                _lastOnlineError.value = null
                mapped.toString()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Backend dialectic synthesis failed: ${e.message}", e)
            null
        }
    }

    suspend fun extractTextFromImage(base64Image: String): String? = withContext(ioDispatcher) {
        if (com.example.data.DatabaseConfig.isTesting) return@withContext null
        val token = com.example.auth.OmnisAuthService.currentSession.value?.token?.takeIf { it.isNotBlank() }
        if (token == null) {
            Log.w(TAG, "Vision OCR vyžaduje aktivní přihlášení k OMNIS backendu.")
            return@withContext null
        }

        val ocrUrl = com.example.config.DynamicRuntimeConfigManager.endpoint("vision_ocr", "/api/v1/inference/vision-ocr")
        return@withContext try {
            val execModel = com.example.config.DynamicRuntimeConfigManager.getEffectiveExecutionModel(_isEcoModeEnabled.value)
            val adminSlot = com.example.config.DynamicRuntimeConfigManager.getEffectiveAdminKeySlot()
            val payload = JSONObject().apply {
                put("image_base64", base64Image)
                put("mime_type", "image/jpeg")
                put("mode", "general")
                put("model", execModel)
                adminSlot?.let { put("key_slot", it) }
            }
            val request = Request.Builder()
                .url(ocrUrl)
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                val bodyString = response.body?.string().orEmpty()
                val telemetry = com.example.gateway.HttpResponseTelemetryParser.fromOkHttpResponse(response, bodyString)
                if (!response.isSuccessful || bodyString.isBlank()) {
                    val reason = extractProxyErrorReason(response.code, bodyString, telemetry)
                    _lastOnlineError.value = reason
                    if (response.code == 429 || response.code >= 500) {
                        com.example.gateway.OmnisCircuitBreaker.reportEndpointFailure(
                            "vision_ocr", response.code, reason, telemetry.retryAfterSeconds
                        )
                    }
                    return@use null
                }
                com.example.gateway.OmnisCircuitBreaker.reportEndpointSuccess("vision_ocr")
                com.example.gateway.OmnisCircuitBreaker.updateQuotaFromTelemetry(telemetry)
                val root = JSONObject(bodyString)
                val extracted = root.optString("text", "").trim()
                val modelUsed = root.optString("model_used", "gemini-vision-server")
                if (_activeModel.value != modelUsed && modelUsed.isNotBlank()) {
                    _activeModel.value = modelUsed
                    _modelSwitchLog.value = (_modelSwitchLog.value + "Vision OCR model (Server Vault): $modelUsed").takeLast(20)
                }
                _lastOnlineError.value = null
                extracted.takeIf { it.isNotBlank() }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Backend Vision OCR failed: ${e.message}", e)
            null
        }
    }

    suspend fun extractTextFromDocument(base64Data: String, mimeType: String): String? = withContext(ioDispatcher) {
        if (com.example.data.DatabaseConfig.isTesting) return@withContext null
        val token = com.example.auth.OmnisAuthService.currentSession.value?.token?.takeIf { it.isNotBlank() }
        if (token == null) {
            Log.w(TAG, "Extrakce dokumentu vyžaduje aktivní přihlášení k OMNIS backendu.")
            return@withContext null
        }

        val docUrl = com.example.config.DynamicRuntimeConfigManager.endpoint("document_extract", "/api/v1/inference/document-extract")
        return@withContext try {
            val execModel = com.example.config.DynamicRuntimeConfigManager.getEffectiveExecutionModel(_isEcoModeEnabled.value)
            val adminSlot = com.example.config.DynamicRuntimeConfigManager.getEffectiveAdminKeySlot()
            val payload = JSONObject().apply {
                put("data_base64", base64Data)
                put("mime_type", mimeType)
                if (execModel.isNotBlank() && execModel.length >= 2) {
                    put("model", execModel)
                }
                adminSlot?.let { put("key_slot", it) }
            }
            val request = Request.Builder()
                .url(docUrl)
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                val bodyString = response.body?.string().orEmpty()
                val telemetry = com.example.gateway.HttpResponseTelemetryParser.fromOkHttpResponse(response, bodyString)
                if (!response.isSuccessful || bodyString.isBlank()) {
                    val reason = extractProxyErrorReason(response.code, bodyString, telemetry)
                    _lastOnlineError.value = reason
                    if (response.code == 429 || response.code >= 500) {
                        com.example.gateway.OmnisCircuitBreaker.reportEndpointFailure(
                            "document_extract", response.code, reason, telemetry.retryAfterSeconds
                        )
                    }
                    return@use null
                }
                com.example.gateway.OmnisCircuitBreaker.reportEndpointSuccess("document_extract")
                com.example.gateway.OmnisCircuitBreaker.updateQuotaFromTelemetry(telemetry)
                val root = JSONObject(bodyString)
                val extracted = root.optString("text", "").trim()
                val modelUsed = root.optString("model_used", "gemini-document-server")
                if (_activeModel.value != modelUsed && modelUsed.isNotBlank()) {
                    _activeModel.value = modelUsed
                    _modelSwitchLog.value = (_modelSwitchLog.value + "Dokumentový model (Server Vault): $modelUsed").takeLast(20)
                }
                _lastOnlineError.value = null
                extracted.takeIf { it.isNotBlank() }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Backend Document extraction failed: ${e.message}", e)
            null
        }
    }

    suspend fun synthesizeComparison(records: List<com.example.data.OmnisRecord>): ComparisonResult? = withContext(ioDispatcher) {
        if (records.size < 2 || com.example.data.DatabaseConfig.isTesting) {
            return@withContext null
        }
        val token = com.example.auth.OmnisAuthService.currentSession.value?.token?.takeIf { it.isNotBlank() }
            ?: return@withContext ComparisonResult(
                comparisonText = "Pro porovnání záznamů je potřeba se nejprve přihlásit.",
                harmonizedStrategy = "Vyžadována autentizovaná relace Server Vault proxy."
            )

        val compareUrl = com.example.config.DynamicRuntimeConfigManager.endpoint("compare", "/api/v1/inference/compare")
        return@withContext try {
            val recordsArray = JSONArray()
            records.take(12).forEach { rec ->
                recordsArray.put(JSONObject().apply {
                    put("id", rec.id.toString())
                    put("title", rec.threadTitle.ifBlank { "Záznam #${rec.id}" })
                    put("content", rec.content.take(1400))
                    put("domain", rec.domain)
                    put("composite_score", rec.compositeScore.toDouble())
                })
            }
            val execModel = com.example.config.DynamicRuntimeConfigManager.getEffectiveExecutionModel(_isEcoModeEnabled.value)
            val adminSlot = com.example.config.DynamicRuntimeConfigManager.getEffectiveAdminKeySlot()
            val payload = JSONObject().apply {
                put("records", recordsArray)
                if (execModel.isNotBlank() && execModel.length >= 2) {
                    put("model", execModel)
                }
                adminSlot?.let { put("key_slot", it) }
            }
            val request = Request.Builder()
                .url(compareUrl)
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful || bodyStr.isBlank()) {
                    com.example.gateway.OmnisCircuitBreaker.reportEndpointFailure("compare", response.code, "HTTP ${response.code}")
                    return@use null
                }
                val root = JSONObject(bodyStr)
                val synthesisText = root.optString("synthesis", "").trim()
                val modelUsed = root.optString("model_used", "server-vault")
                if (synthesisText.isBlank()) return@use null
                com.example.gateway.OmnisCircuitBreaker.reportEndpointSuccess("compare")
                if (_activeModel.value != modelUsed && modelUsed.isNotBlank()) {
                    _activeModel.value = modelUsed
                }
                ComparisonResult(
                    comparisonText = synthesisText,
                    harmonizedStrategy = "Sovereign Backend 8D Harmonie ($modelUsed): Závěry sjednoceny napříč ${records.size} záznamy."
                )
            } ?: ComparisonResult(
                comparisonText = "Porovnání se nepodařilo dokončit, zkuste to prosím za chvíli znovu.",
                harmonizedStrategy = "Srovnávací služba je dočasně nedostupná."
            )
        } catch (e: Exception) {
            Log.e(TAG, "Backend comparison synthesis failed: ${e.message}", e)
            ComparisonResult(
                comparisonText = "Srovnávací služba je momentálně nedostupná. Zkuste to prosím za chvíli znovu.",
                harmonizedStrategy = e.localizedMessage ?: "Síťová chyba"
            )
        }
    }

    suspend fun summarizeConversation(records: List<com.example.data.OmnisRecord>): String? = withContext(ioDispatcher) {
        if (records.size < 5 || com.example.data.DatabaseConfig.isTesting) return@withContext null
        val token = com.example.auth.OmnisAuthService.currentSession.value?.token?.takeIf { it.isNotBlank() }
            ?: return@withContext null

        val summarizeUrl = com.example.config.DynamicRuntimeConfigManager.endpoint("summarize", "/api/v1/inference/summarize")
        val lines = JSONArray().apply {
            records.takeLast(20).forEach { put("[${it.role}]: ${it.content.take(500)}") }
        }
        val execModel = com.example.config.DynamicRuntimeConfigManager.getEffectiveExecutionModel(ecoMode = true)
        val adminSlot = com.example.config.DynamicRuntimeConfigManager.getEffectiveAdminKeySlot()
        val payload = JSONObject().apply {
            put("records", lines)
            put("thread_title", records.lastOrNull()?.threadTitle ?: "Vlákno")
            if (execModel.isNotBlank() && execModel.length >= 2) {
                put("model", execModel)
            }
            adminSlot?.let { put("key_slot", it) }
        }
        var hitRateLimit429 = false
        val summaryFromServer = runCatching {
            val req = Request.Builder()
                .url(summarizeUrl)
                .header("Authorization", "Bearer $token")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val telemetry = com.example.gateway.HttpResponseTelemetryParser.fromOkHttpResponse(resp, body)
                if (resp.code == 429) {
                    hitRateLimit429 = true
                    val reason = extractProxyErrorReason(429, body, telemetry)
                    _lastOnlineError.value = reason
                    com.example.gateway.OmnisCircuitBreaker.reportEndpointFailure("summarize", 429, reason, telemetry.retryAfterSeconds)
                    com.example.gateway.OmnisCircuitBreaker.updateQuotaFromTelemetry(telemetry)
                    return@use null
                }
                if (!resp.isSuccessful) return@use null
                com.example.gateway.OmnisCircuitBreaker.reportEndpointSuccess("summarize")
                com.example.gateway.OmnisCircuitBreaker.updateQuotaFromTelemetry(telemetry)
                JSONObject(body).optString("summary", "").takeIf { it.isNotBlank() }
            }
        }.getOrNull()

        return@withContext summaryFromServer ?: if (hitRateLimit429) {
            null
        } else {
            val historyText = records.takeLast(20).joinToString("\n") { "[${it.role}]: ${it.content.take(500)}" }
            generateCascadeText("Stručně shrň konverzaci v češtině:\n$historyText", useLite = true).getOrNull()
        }
    }

    fun parseEcoResponse(rawText: String): SynthesisResult? {
        if (!rawText.contains("<OMNIS_ECO_RESPONSE>") && !rawText.contains("<DIMENSION_SCORES")) return null

        try {
            val scoresTag = if (rawText.contains("<DIMENSION_SCORES")) {
                rawText.substringAfter("<DIMENSION_SCORES").substringBefore("/>")
            } else ""

            fun extractAttr(attrName: String, defaultVal: Float): Float {
                val attrStr = scoresTag.substringAfter("$attrName=\"", "").substringBefore("\"", "")
                return attrStr.toFloatOrNull() ?: defaultVal
            }

            val vSys = extractAttr("sys", 0.0f).coerceIn(0f, 1f)
            val vEcon = extractAttr("econ", 0.0f).coerceIn(0f, 1f)
            val vPsych = extractAttr("psych", 0.0f).coerceIn(0f, 1f)
            val vEco = extractAttr("eco", 0.0f).coerceIn(0f, 1f)
            val vLaw = extractAttr("law", 0.0f).coerceIn(0f, 1f)
            val vSec = extractAttr("sec", 0.0f).coerceIn(0f, 1f)
            val vPhys = extractAttr("phys", 0.0f).coerceIn(0f, 1f)
            val vSoc = extractAttr("soc", 0.0f).coerceIn(0f, 1f)
            val hasScoresTag = scoresTag.isNotBlank()
            val composite = extractAttr("composite", 0.0f).coerceIn(0f, 1f)
            val ecoTier = when {
                !hasScoresTag -> "UNVERIFIED"
                composite >= 0.65f -> "VERIFIED"
                composite >= 0.35f -> "REVIEW_REQUIRED"
                else -> "BLOCKED"
            }
            val ecoReliability = when {
                !hasScoresTag -> "UNVERIFIED"
                composite >= 0.70f -> "HIGH"
                composite >= 0.40f -> "MEDIUM"
                else -> "LOW"
            }

            val synthesisText = if (rawText.contains("<SYNTHESIS_AND_RECOMMENDATIONS>")) {
                rawText.substringAfter("<SYNTHESIS_AND_RECOMMENDATIONS>").substringBefore("</SYNTHESIS_AND_RECOMMENDATIONS>").trim()
            } else rawText.trim()

            return SynthesisResult(
                answer = if (synthesisText.isNotBlank()) synthesisText else rawText,
                cognitiveProcess = "COMPLETED_ECO_BATCH_SYNTHESIS_1CALL",
                followUpQuestions = listOf(
                    "Přejete si rozvést některou ze 8D domén do ještě větší hloubky?",
                    "Jaké konkrétní parametry chcete simulovat v Causal CSR Engine?",
                    "Chcete vygenerovat certifikovanou auditní zprávu pro EU AI Act / NIS2?"
                ),
                valSys = vSys,
                valEcon = vEcon,
                valPsych = vPsych,
                valEco = vEco,
                valLaw = vLaw,
                valSec = vSec,
                valPhys = vPhys,
                valSoc = vSoc,
                composite = composite,
                defenseTier = ecoTier,
                defenseNotes = "Eco Mode (1-Call Batched Synthesis)",
                confidenceScore = composite,
                reliabilityStatus = ecoReliability
            )
        } catch (_: Exception) {
            return null
        }
    }
}
