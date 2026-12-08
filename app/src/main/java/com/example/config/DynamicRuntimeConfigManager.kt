package com.example.config

import com.example.BuildConfig
import com.example.auth.OmnisAuthService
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
import java.util.concurrent.TimeUnit

data class IntroHighlight(
    val id: String,
    val title: String,
    val subtitle: String
)

data class ClientGateState(
    val minSupportedVersionCode: Int = 450,
    val recommendedVersionCode: Int = 450,
    val maintenanceMode: Boolean = false,
    val maintenanceMessage: String = "",
    val onlineOnly: Boolean = true,
    val introHighlights: List<IntroHighlight> = DEFAULT_INTRO_HIGHLIGHTS,
    val isLoaded: Boolean = false,
    val isReachable: Boolean = true
) {
    val isUpdateRequired: Boolean
        get() = BuildConfig.VERSION_CODE < minSupportedVersionCode

    companion object {
        val DEFAULT_INTRO_HIGHLIGHTS = listOf(
            IntroHighlight(
                id = "8d_matrix",
                title = "8D Matice dopadů & AKGE",
                subtitle = "Víceúrovňová analýza napříč systémy, ekonomikou, právem a bezpečností."
            ),
            IntroHighlight(
                id = "server_vault",
                title = "Zero-Secret Cloud Orchestrace",
                subtitle = "Veškeré API klíče, modely a politiky jsou šifrovány na serveru až po přihlášení."
            ),
            IntroHighlight(
                id = "audit_forensics",
                title = "Kryptografická forenzika & RAG",
                subtitle = "PostgreSQL 17 pgvector paměť, ZK auditní řetězec a kauzální simulace."
            )
        )
    }
}

data class RemoteModelSpec(
    val modelId: String,
    val provider: String,
    val displayName: String,
    val tier: String,
    val capabilities: List<String>,
    val priority: Int,
    val maxTokens: Int,
    val isDefaultEco: Boolean,
    val isDefaultPro: Boolean
)

data class RemotePersonaSpec(
    val policyKey: String,
    val domain: String,
    val title: String,
    val displayName: String,
    val defaultWeight: Float
)

data class RoleQuotaSpec(
    val dailyRequests: Int = 120,
    val maxTokensPerRequest: Int = 4096,
    val maxConcurrentAgents: Int = 4,
    val allowedTiers: List<String> = listOf("edge", "eco", "standard")
)

data class UserPreferencesSpec(
    val language: String = "CS",
    val ecoMode: Boolean = false,
    val preferredModel: String = "gemini-3.5-flash",
    val experienceMode: String = "PRO",
    val priorityProfile: String = "Balanced Core",
    val ttsEnabled: Boolean = false
)

data class VaultKeySummary(
    val id: String,
    val slotName: String,
    val provider: String,
    val maskedPreview: String,
    val isActive: Boolean,
    val priority: Int,
    val status: String,
    val failCount: Int,
    val successCount: Int,
    val lastError: String?,
    val lastTestedAt: String?
)

data class RemotePromptPolicySpec(
    val policyKey: String,
    val category: String,
    val title: String,
    val contentText: String,
    val version: Int,
    val isActive: Boolean
)

data class BootstrapConfig(
    val configVersion: Int,
    val serverTime: String,
    val role: String,
    val featureFlags: Map<String, Boolean>,
    val endpointMap: Map<String, String>,
    val models: List<RemoteModelSpec>,
    val personas: List<RemotePersonaSpec>,
    val quotas: RoleQuotaSpec,
    val preferences: UserPreferencesSpec,
    val adminVaultSummary: List<VaultKeySummary>
)

/**
 * Centrální správce dynamické serverové konfigurace (Zero-Secret Thin Client).
 * Před přihlášením čte pouze necitlivý `/api/v1/client-gate`.
 * Po přihlášení hydratuje modely, endpointy, flagy, persony, kvóty a preference z `/api/v1/config/bootstrap`.
 */
object DynamicRuntimeConfigManager {
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private val _clientGate = MutableStateFlow(ClientGateState())
    val clientGate: StateFlow<ClientGateState> = _clientGate.asStateFlow()

    private val _bootstrapConfig = MutableStateFlow<BootstrapConfig?>(null)
    val bootstrapConfig: StateFlow<BootstrapConfig?> = _bootstrapConfig.asStateFlow()

    private val _isHydrating = MutableStateFlow(false)
    val isHydrating: StateFlow<Boolean> = _isHydrating.asStateFlow()

    private val _lastSyncError = MutableStateFlow<String?>(null)
    val lastSyncError: StateFlow<String?> = _lastSyncError.asStateFlow()

    private val defaultEndpointMap = mapOf(
        "bootstrap" to "/api/v1/config/bootstrap",
        "preferences" to "/api/v1/user/preferences",
        "omnis_process" to "/api/v3/omnis/process",
        "cascade" to "/api/v1/inference/cascade",
        "vision_ocr" to "/api/v1/inference/vision-ocr",
        "document_extract" to "/api/v1/inference/document-extract",
        "dialectic" to "/api/v1/inference/dialectic",
        "compare" to "/api/v1/inference/compare",
        "summarize" to "/api/v1/inference/summarize",
        "sync_messages" to "/api/v1/sync/messages",
        "admin_vault_keys" to "/api/v1/admin/vault/keys",
        "admin_config_models" to "/api/v1/admin/config/models",
        "admin_config_prompts" to "/api/v1/admin/config/prompts",
        "admin_config_flags" to "/api/v1/admin/config/flags"
    )

    fun backendBaseUrl(): String = BuildConfig.OMNIS_BACKEND_URL.trimEnd('/')

    fun endpoint(key: String, fallback: String? = null): String {
        val dynamicPath = _bootstrapConfig.value?.endpointMap?.get(key)
        val path = dynamicPath ?: defaultEndpointMap[key] ?: fallback ?: ""
        return if (path.startsWith("http")) path else "${backendBaseUrl()}$path"
    }

    fun isFeatureEnabled(flagKey: String, default: Boolean = true): Boolean {
        return _bootstrapConfig.value?.featureFlags?.get(flagKey) ?: default
    }

    fun getModelsForCapability(capability: String): List<RemoteModelSpec> {
        val current = _bootstrapConfig.value?.models ?: emptyList()
        return current.filter { capability in it.capabilities }.sortedBy { it.priority }
    }

    fun getPreferredTextModel(ecoMode: Boolean): String {
        val models = _bootstrapConfig.value?.models ?: return if (ecoMode) "gemini-3.5-flash" else "gemini-2.5-flash"
        if (ecoMode) {
            models.firstOrNull { it.isDefaultEco }?.let { return it.modelId }
        } else {
            models.firstOrNull { it.isDefaultPro }?.let { return it.modelId }
        }
        return models.firstOrNull()?.modelId ?: "gemini-3.5-flash"
    }

    fun clearOnLogout() {
        _bootstrapConfig.value = null
        _lastSyncError.value = null
        _isHydrating.value = false
    }

    suspend fun fetchClientGate(): ClientGateState = withContext(Dispatchers.IO) {
        if (com.example.data.DatabaseConfig.isTesting) {
            val testState = _clientGate.value.copy(isLoaded = true, isReachable = true)
            _clientGate.value = testState
            return@withContext testState
        }
        try {
            val req = Request.Builder()
                .url("${backendBaseUrl()}/api/v1/client-gate")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val parsed = parseClientGateJson(body)
                    _clientGate.value = parsed
                    return@withContext parsed
                }
            }
        } catch (_: Exception) {
        }
        val fallback = _clientGate.value.copy(isLoaded = true, isReachable = false)
        _clientGate.value = fallback
        fallback
    }

    suspend fun hydrateAfterLogin(token: String? = OmnisAuthService.currentSession.value?.token): BootstrapConfig? =
        withContext(Dispatchers.IO) {
            if (token.isNullOrBlank()) return@withContext null
            if (com.example.data.DatabaseConfig.isTesting) return@withContext _bootstrapConfig.value

            _isHydrating.value = true
            _lastSyncError.value = null
            try {
                val req = Request.Builder()
                    .url("${backendBaseUrl()}/api/v1/config/bootstrap")
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful && raw.isNotBlank()) {
                        val parsed = parseBootstrapJson(raw)
                        _bootstrapConfig.value = parsed
                        _isHydrating.value = false
                        return@withContext parsed
                    } else {
                        _lastSyncError.value = "Konfigurace serveru HTTP ${resp.code}"
                    }
                }
            } catch (e: Exception) {
                _lastSyncError.value = e.localizedMessage ?: "Chyba sítě při načítání konfigurace"
            } finally {
                _isHydrating.value = false
            }
            null
        }

    suspend fun syncUserPreferences(
        token: String? = OmnisAuthService.currentSession.value?.token,
        ecoMode: Boolean? = null,
        language: String? = null,
        preferredModel: String? = null,
        experienceMode: String? = null,
        priorityProfile: String? = null,
        ttsEnabled: Boolean? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (token.isNullOrBlank() || com.example.data.DatabaseConfig.isTesting) return@withContext false
        try {
            val payload = JSONObject().apply {
                ecoMode?.let { put("eco_mode", it) }
                language?.let { put("language", it) }
                preferredModel?.let { put("preferred_model", it) }
                experienceMode?.let { put("experience_mode", it) }
                priorityProfile?.let { put("priority_profile", it) }
                ttsEnabled?.let { put("tts_enabled", it) }
            }
            val body = payload.toString().toRequestBody("application/json".toMediaType())
            val req = Request.Builder()
                .url(endpoint("preferences", "/api/v1/user/preferences"))
                .header("Authorization", "Bearer $token")
                .put(body)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                return@withContext resp.isSuccessful
            }
        } catch (_: Exception) {
            false
        }
    }

    // =========================================================================
    // Admin Vault & Remote Configuration Operations (vyžaduje ADMIN_OPERATOR JWT)
    // =========================================================================

    suspend fun fetchAdminVaultKeys(
        token: String? = OmnisAuthService.currentSession.value?.token
    ): Result<List<VaultKeySummary>> = withContext(Dispatchers.IO) {
        if (token.isNullOrBlank()) return@withContext Result.failure(IllegalStateException("Chybí autorizace."))
        try {
            val req = Request.Builder()
                .url(endpoint("admin_vault_keys", "/api/v1/admin/vault/keys"))
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(RuntimeException("HTTP ${resp.code}: $raw"))
                }
                val json = JSONObject(raw)
                val list = parseVaultKeysArray(json.optJSONArray("keys"))
                Result.success(list)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun upsertAdminVaultKey(
        slotName: String,
        provider: String,
        rawValue: String,
        priority: Int = 100,
        isActive: Boolean = true,
        token: String? = OmnisAuthService.currentSession.value?.token
    ): Result<VaultKeySummary> = withContext(Dispatchers.IO) {
        if (token.isNullOrBlank()) return@withContext Result.failure(IllegalStateException("Chybí autorizace."))
        try {
            val bodyJson = JSONObject().apply {
                put("slot_name", slotName.trim().uppercase())
                put("provider", provider.trim().lowercase())
                put("raw_value", rawValue.trim())
                put("priority", priority)
                put("is_active", isActive)
            }
            val req = Request.Builder()
                .url(endpoint("admin_vault_keys", "/api/v1/admin/vault/keys"))
                .header("Authorization", "Bearer $token")
                .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(RuntimeException(extractErrorDetail(raw, resp.code)))
                }
                val keyObj = JSONObject(raw).getJSONObject("key")
                val parsed = parseVaultKeyObj(keyObj)
                hydrateAfterLogin(token)
                Result.success(parsed)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun toggleAdminVaultKey(
        slotName: String,
        isActive: Boolean,
        token: String? = OmnisAuthService.currentSession.value?.token
    ): Result<VaultKeySummary> = withContext(Dispatchers.IO) {
        if (token.isNullOrBlank()) return@withContext Result.failure(IllegalStateException("Chybí autorizace."))
        try {
            val bodyJson = JSONObject().apply { put("is_active", isActive) }
            val req = Request.Builder()
                .url("${endpoint("admin_vault_keys", "/api/v1/admin/vault/keys")}/$slotName")
                .header("Authorization", "Bearer $token")
                .patch(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(RuntimeException(extractErrorDetail(raw, resp.code)))
                }
                val keyObj = JSONObject(raw).getJSONObject("key")
                Result.success(parseVaultKeyObj(keyObj))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun deleteAdminVaultKey(
        slotName: String,
        token: String? = OmnisAuthService.currentSession.value?.token
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (token.isNullOrBlank()) return@withContext Result.failure(IllegalStateException("Chybí autorizace."))
        try {
            val req = Request.Builder()
                .url("${endpoint("admin_vault_keys", "/api/v1/admin/vault/keys")}/$slotName")
                .header("Authorization", "Bearer $token")
                .delete()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(RuntimeException("HTTP ${resp.code}"))
                }
                Result.success(Unit)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun testAdminVaultKey(
        slotName: String,
        token: String? = OmnisAuthService.currentSession.value?.token
    ): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        if (token.isNullOrBlank()) return@withContext Result.failure(IllegalStateException("Chybí autorizace."))
        try {
            val req = Request.Builder()
                .url("${endpoint("admin_vault_keys", "/api/v1/admin/vault/keys")}/$slotName/test")
                .header("Authorization", "Bearer $token")
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(RuntimeException(extractErrorDetail(raw, resp.code)))
                }
                val json = JSONObject(raw)
                Result.success(json.optString("test_status", "UNKNOWN") to json.optString("detail", ""))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchAdminPrompts(
        token: String? = OmnisAuthService.currentSession.value?.token
    ): Result<List<RemotePromptPolicySpec>> = withContext(Dispatchers.IO) {
        if (token.isNullOrBlank()) return@withContext Result.failure(IllegalStateException("Chybí autorizace."))
        try {
            val req = Request.Builder()
                .url(endpoint("admin_config_prompts", "/api/v1/admin/config/prompts"))
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return@withContext Result.failure(RuntimeException("HTTP ${resp.code}"))
                val arr = JSONObject(raw).optJSONArray("prompts") ?: JSONArray()
                val list = mutableListOf<RemotePromptPolicySpec>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    list.add(
                        RemotePromptPolicySpec(
                            policyKey = o.optString("policy_key"),
                            category = o.optString("category"),
                            title = o.optString("title"),
                            contentText = o.optString("content_text"),
                            version = o.optInt("version", 1),
                            isActive = o.optBoolean("is_active", true)
                        )
                    )
                }
                Result.success(list)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun updateAdminPrompt(
        policyKey: String,
        contentText: String,
        token: String? = OmnisAuthService.currentSession.value?.token
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (token.isNullOrBlank()) return@withContext Result.failure(IllegalStateException("Chybí autorizace."))
        try {
            val bodyJson = JSONObject().apply { put("content_text", contentText) }
            val req = Request.Builder()
                .url("${endpoint("admin_config_prompts", "/api/v1/admin/config/prompts")}/$policyKey")
                .header("Authorization", "Bearer $token")
                .put(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext Result.failure(RuntimeException("HTTP ${resp.code}"))
                hydrateAfterLogin(token)
                Result.success(Unit)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun updateAdminRuntimeFlag(
        section: String,
        key: String,
        value: Any,
        token: String? = OmnisAuthService.currentSession.value?.token
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (token.isNullOrBlank()) return@withContext Result.failure(IllegalStateException("Chybí autorizace."))
        try {
            val values = JSONObject().apply { put(key, value) }
            val bodyJson = JSONObject().apply {
                put("section", section)
                put("values", values)
            }
            val req = Request.Builder()
                .url(endpoint("admin_config_flags", "/api/v1/admin/config/flags"))
                .header("Authorization", "Bearer $token")
                .put(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext Result.failure(RuntimeException("HTTP ${resp.code}"))
                hydrateAfterLogin(token)
                Result.success(Unit)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // =========================================================================
    // JSON Parsers (Unit-testable without network)
    // =========================================================================

    fun parseClientGateJson(rawJson: String): ClientGateState {
        val obj = JSONObject(rawJson)
        val highlightsArr = obj.optJSONArray("intro_highlights")
        val highlights = if (highlightsArr != null && highlightsArr.length() > 0) {
            (0 until highlightsArr.length()).map { idx ->
                val item = highlightsArr.getJSONObject(idx)
                IntroHighlight(
                    id = item.optString("id", "h_$idx"),
                    title = item.optString("title", ""),
                    subtitle = item.optString("subtitle", "")
                )
            }
        } else {
            ClientGateState.DEFAULT_INTRO_HIGHLIGHTS
        }
        return ClientGateState(
            minSupportedVersionCode = obj.optInt("min_supported_version_code", 450),
            recommendedVersionCode = obj.optInt("recommended_version_code", 450),
            maintenanceMode = obj.optBoolean("maintenance_mode", false),
            maintenanceMessage = obj.optString("maintenance_message", ""),
            onlineOnly = obj.optBoolean("online_only", true),
            introHighlights = highlights,
            isLoaded = true,
            isReachable = true
        )
    }

    fun parseBootstrapJson(rawJson: String): BootstrapConfig {
        val root = JSONObject(rawJson)
        val userObj = root.optJSONObject("user") ?: JSONObject()
        val flagsObj = root.optJSONObject("feature_flags") ?: JSONObject()
        val flags = mutableMapOf<String, Boolean>()
        flagsObj.keys().forEach { k -> flags[k] = flagsObj.optBoolean(k, true) }

        val epObj = root.optJSONObject("endpoint_map") ?: JSONObject()
        val endpoints = mutableMapOf<String, String>()
        epObj.keys().forEach { k -> endpoints[k] = epObj.optString(k, "") }

        val modelsArr = root.optJSONArray("models") ?: JSONArray()
        val models = (0 until modelsArr.length()).map { i ->
            val m = modelsArr.getJSONObject(i)
            val capsArr = m.optJSONArray("capabilities") ?: JSONArray()
            val caps = (0 until capsArr.length()).map { c -> capsArr.optString(c) }
            RemoteModelSpec(
                modelId = m.optString("model_id"),
                provider = m.optString("provider", "gemini"),
                displayName = m.optString("display_name", m.optString("model_id")),
                tier = m.optString("tier", "eco"),
                capabilities = caps,
                priority = m.optInt("priority", 100),
                maxTokens = m.optInt("max_tokens", 4096),
                isDefaultEco = m.optBoolean("is_default_eco", false),
                isDefaultPro = m.optBoolean("is_default_pro", false)
            )
        }

        val personasArr = root.optJSONArray("personas") ?: JSONArray()
        val personas = (0 until personasArr.length()).map { i ->
            val p = personasArr.getJSONObject(i)
            RemotePersonaSpec(
                policyKey = p.optString("policy_key"),
                domain = p.optString("domain"),
                title = p.optString("title"),
                displayName = p.optString("display_name"),
                defaultWeight = p.optDouble("default_weight", 1.0).toFloat()
            )
        }

        val quotasObj = root.optJSONObject("quotas") ?: JSONObject()
        val tiersArr = quotasObj.optJSONArray("allowed_tiers") ?: JSONArray()
        val quotas = RoleQuotaSpec(
            dailyRequests = quotasObj.optInt("daily_requests", 120),
            maxTokensPerRequest = quotasObj.optInt("max_tokens_per_request", 4096),
            maxConcurrentAgents = quotasObj.optInt("max_concurrent_agents", 4),
            allowedTiers = (0 until tiersArr.length()).map { t -> tiersArr.optString(t) }
        )

        val prefObj = root.optJSONObject("preferences") ?: JSONObject()
        val prefs = UserPreferencesSpec(
            language = prefObj.optString("language", "CS"),
            ecoMode = prefObj.optBoolean("eco_mode", false),
            preferredModel = prefObj.optString("preferred_model", "gemini-3.5-flash"),
            experienceMode = prefObj.optString("experience_mode", "PRO"),
            priorityProfile = prefObj.optString("priority_profile", "Balanced Core"),
            ttsEnabled = prefObj.optBoolean("tts_enabled", false)
        )

        val vaultSummary = parseVaultKeysArray(root.optJSONArray("admin_vault_summary"))

        return BootstrapConfig(
            configVersion = root.optInt("config_version", 1),
            serverTime = root.optString("server_time", ""),
            role = userObj.optString("role", "STANDARD_USER"),
            featureFlags = flags,
            endpointMap = endpoints,
            models = models,
            personas = personas,
            quotas = quotas,
            preferences = prefs,
            adminVaultSummary = vaultSummary
        )
    }

    private fun parseVaultKeysArray(arr: JSONArray?): List<VaultKeySummary> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).map { i -> parseVaultKeyObj(arr.getJSONObject(i)) }
    }

    private fun parseVaultKeyObj(o: JSONObject): VaultKeySummary {
        return VaultKeySummary(
            id = o.optString("id", ""),
            slotName = o.optString("slot_name", ""),
            provider = o.optString("provider", "gemini"),
            maskedPreview = o.optString("masked_preview", "***"),
            isActive = o.optBoolean("is_active", true),
            priority = o.optInt("priority", 100),
            status = o.optString("status", "ACTIVE"),
            failCount = o.optInt("fail_count", 0),
            successCount = o.optInt("success_count", 0),
            lastError = if (o.isNull("last_error")) null else o.optString("last_error", "").takeIf { it.isNotBlank() },
            lastTestedAt = if (o.isNull("last_tested_at")) null else o.optString("last_tested_at", "").takeIf { it.isNotBlank() }
        )
    }

    private fun extractErrorDetail(raw: String, code: Int): String {
        return try {
            JSONObject(raw).optString("detail", "HTTP $code")
        } catch (_: Exception) {
            "HTTP $code"
        }
    }
}
