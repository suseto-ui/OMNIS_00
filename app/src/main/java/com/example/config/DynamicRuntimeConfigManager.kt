package com.example.config

import com.example.BuildConfig
import com.example.auth.OmnisAuthService
import com.example.auth.UserRole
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
                title = "8D Oktagon & Kokpit (AKGE-8D)",
                subtitle = "Harmonický průměr H_w, 28-párová provázanost a Kauzální Simulátor napříč 8 doménami."
            ),
            IntroHighlight(
                id = "server_vault",
                title = "Zero-Secret Cloud Orchestrace",
                subtitle = "6 cloudových modelů, klíče a politiky šifrované v PostgreSQL 17 Server Vaultu bez klíčů v APK."
            ),
            IntroHighlight(
                id = "audit_forensics",
                title = "Kryptografická forenzika & Sync",
                subtitle = "Room v19 SQLCipher, ElectricSQL 1.8.1, pgvector 64D, Apache AGE a ZK auditní řetězec."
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
    val isDefaultPro: Boolean,
    val isAvailable: Boolean = true,
    val isReachable: Boolean = true,
    val unavailableReason: String? = null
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
    val experienceMode: String = "STANDARD",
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

data class PoolRuntimeSlotState(
    val slot: Int,
    val slotName: String,
    val masked: String,
    val status: String,
    val isCurrent: Boolean = false,
    val isPinned: Boolean = false,
    val failCount: Int = 0,
    val successCount: Int = 0,
    val cooldownRemainingSeconds: Int = 0,
    val lastError: String? = null
)

data class AdminExecutionConfig(
    val executionModel: String = "gemini-3.5-flash",
    val cascadeMode: String = "all",
    val keyRotationMode: String = "AUTO",
    val pinnedKeySlot: String? = null,
    val activeKeySlot: String? = null,
    val allowFailoverOnManual: Boolean = true,
    val canonicalSlots: List<String> = listOf("GEMINI_PRIMARY", "GEMINI_BACKUP_2", "GEMINI_BACKUP_3"),
    val poolRuntime: List<PoolRuntimeSlotState> = emptyList()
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
    val adminVaultSummary: List<VaultKeySummary>,
    val adminExecutionConfig: AdminExecutionConfig? = null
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

    val CANONICAL_GEMINI_SLOTS = listOf(
        "GEMINI_PRIMARY",
        "GEMINI_BACKUP_2",
        "GEMINI_BACKUP_3"
    )

    val SLOT_ALIAS_MAP = mapOf(
        "GEMINI_API_KEY" to "GEMINI_PRIMARY",
        "GEMINI_API_KEY1" to "GEMINI_PRIMARY",
        "GEMINI_API_KEY2" to "GEMINI_BACKUP_2",
        "GEMINI_API_KEY3" to "GEMINI_BACKUP_3"
    )

    fun normalizeSlotAlias(slotName: String): String {
        val clean = slotName.trim().uppercase()
        return SLOT_ALIAS_MAP[clean] ?: clean
    }

    data class VaultCountSnapshot(
        val totalKeyCount: Int,
        val activeKeyCount: Int,
        val pausedKeyCount: Int
    )

    fun computeVaultCounts(keys: List<VaultKeySummary>): VaultCountSnapshot {
        val active = keys.count { it.isActive }
        val paused = (keys.size - active).coerceAtLeast(0)
        return VaultCountSnapshot(
            totalKeyCount = keys.size,
            activeKeyCount = active,
            pausedKeyCount = paused
        )
    }

    val UNIFIED_FALLBACK_MODELS = listOf(
        RemoteModelSpec(
            modelId = "gemini-3.5-flash",
            provider = "gemini",
            displayName = "Gemini 3.5 Flash (ECO)",
            tier = "eco",
            capabilities = listOf("text", "vision", "ocr", "document", "dialectic"),
            priority = 10,
            maxTokens = 8192,
            isDefaultEco = true,
            isDefaultPro = false
        ),
        RemoteModelSpec(
            modelId = "gemini-2.5-flash",
            provider = "gemini",
            displayName = "Gemini 2.5 Flash",
            tier = "eco",
            capabilities = listOf("text", "vision", "ocr", "document", "dialectic"),
            priority = 20,
            maxTokens = 8192,
            isDefaultEco = false,
            isDefaultPro = false
        ),
        RemoteModelSpec(
            modelId = "gemini-flash-latest",
            provider = "gemini",
            displayName = "Gemini Flash Latest",
            tier = "eco",
            capabilities = listOf("text", "vision", "ocr", "document"),
            priority = 30,
            maxTokens = 4096,
            isDefaultEco = false,
            isDefaultPro = false
        ),
        RemoteModelSpec(
            modelId = "gemini-3.1-pro-preview",
            provider = "gemini",
            displayName = "Gemini 3.1 Pro (Syntéza)",
            tier = "pro",
            capabilities = listOf("text", "vision", "document", "dialectic", "compare"),
            priority = 40,
            maxTokens = 16384,
            isDefaultEco = false,
            isDefaultPro = true
        ),
        RemoteModelSpec(
            modelId = "gemma4:e4b",
            provider = "ollama_self_hosted",
            displayName = "Gemma 4 E4B (Ollama Self-Hosted)",
            tier = "eco",
            capabilities = listOf("text", "dialectic"),
            priority = 55,
            maxTokens = 8192,
            isDefaultEco = false,
            isDefaultPro = false,
            isAvailable = false,
            isReachable = false,
            unavailableReason = "Ollama endpoint není nakonfigurován"
        ),
        RemoteModelSpec(
            modelId = "llama-3.3-70b-versatile",
            provider = "groq",
            displayName = "Llama 3.3 70B Versatile (Groq)",
            tier = "eco",
            capabilities = listOf("text", "dialectic", "summarize"),
            priority = 60,
            maxTokens = 8192,
            isDefaultEco = false,
            isDefaultPro = false
        ),
        RemoteModelSpec(
            modelId = "openrouter/free",
            provider = "openrouter",
            displayName = "OpenRouter Free Router",
            tier = "eco",
            capabilities = listOf("text", "dialectic", "summarize"),
            priority = 70,
            maxTokens = 4096,
            isDefaultEco = false,
            isDefaultPro = false
        )
    )

    private val _bootstrapConfig = MutableStateFlow<BootstrapConfig?>(null)
    val bootstrapConfig: StateFlow<BootstrapConfig?> = _bootstrapConfig.asStateFlow()

    private val _adminExecutionConfig = MutableStateFlow<AdminExecutionConfig?>(null)
    val adminExecutionConfig: StateFlow<AdminExecutionConfig?> = _adminExecutionConfig.asStateFlow()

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
        "admin_vault_sequence" to "/api/v1/admin/vault/sequence",
        "admin_config_models" to "/api/v1/admin/config/models",
        "admin_config_prompts" to "/api/v1/admin/config/prompts",
        "admin_config_flags" to "/api/v1/admin/config/flags"
    )

    fun requireSecureBackendUrl(rawUrl: String): String {
        val cleaned = rawUrl.trim().trimEnd('/')
        if (cleaned.isBlank()) return cleaned
        if (cleaned.startsWith("https://", ignoreCase = true)) return cleaned
        val lower = cleaned.lowercase()
        val isLocalLoopback = lower.startsWith("http://localhost") ||
            lower.startsWith("http://127.0.0.1") ||
            lower.startsWith("http://10.0.2.2")
        if ((BuildConfig.DEBUG || com.example.data.DatabaseConfig.isTesting) && isLocalLoopback) {
            return cleaned
        }
        throw IllegalStateException("Insecure backend URL rejected: HTTPS is mandatory ($cleaned)")
    }

    fun backendBaseUrl(): String = requireSecureBackendUrl(BuildConfig.OMNIS_BACKEND_URL)

    fun endpoint(key: String, fallback: String? = null): String {
        val dynamicPath = _bootstrapConfig.value?.endpointMap?.get(key)
        val path = dynamicPath ?: defaultEndpointMap[key] ?: fallback ?: ""
        return if (path.startsWith("http")) requireSecureBackendUrl(path) else "${backendBaseUrl()}$path"
    }

    fun isFeatureEnabled(flagKey: String, default: Boolean = true): Boolean {
        return _bootstrapConfig.value?.featureFlags?.get(flagKey) ?: default
    }

    fun getUnifiedModels(
        isAdmin: Boolean = OmnisAuthService.effectiveRole() == UserRole.ADMIN_OPERATOR,
        userRole: String? = OmnisAuthService.effectiveRole().name
    ): List<RemoteModelSpec> {
        val remote = _bootstrapConfig.value?.models
        if (!remote.isNullOrEmpty()) {
            return remote.sortedBy { it.priority }
        }
        val effectiveProAllowed = isAdmin ||
            userRole?.equals("ADMIN_OPERATOR", ignoreCase = true) == true ||
            userRole?.equals("AUDITOR", ignoreCase = true) == true
        return if (effectiveProAllowed) {
            UNIFIED_FALLBACK_MODELS
        } else {
            UNIFIED_FALLBACK_MODELS.filter { it.tier != "pro" }
        }
    }

    fun getModelsForCapability(capability: String): List<RemoteModelSpec> {
        val current = getUnifiedModels().filter { it.isAvailable && it.isReachable }
        return current.filter { capability in it.capabilities }.sortedBy { it.priority }
    }

    fun getPreferredTextModel(ecoMode: Boolean): String {
        val models = getUnifiedModels().filter { it.isAvailable && it.isReachable }
        if (ecoMode) {
            models.firstOrNull { it.isDefaultEco }?.let { return it.modelId }
        } else {
            models.firstOrNull { it.isDefaultPro }?.let { return it.modelId }
            models.firstOrNull { it.modelId == "gemini-2.5-flash" }?.let { return it.modelId }
        }
        return models.firstOrNull()?.modelId ?: "gemini-3.5-flash"
    }

    fun getEffectiveExecutionModel(ecoMode: Boolean = false): String {
        val isAdmin = OmnisAuthService.effectiveRole() == UserRole.ADMIN_OPERATOR
        val execCfg = _adminExecutionConfig.value
        val availableIds = getUnifiedModels().filter { it.isAvailable && it.isReachable }.map { it.modelId }.toSet()
        if (isAdmin && execCfg != null && execCfg.executionModel.isNotBlank() &&
            (availableIds.isEmpty() || execCfg.executionModel in availableIds)
        ) {
            return execCfg.executionModel
        }
        val userPref = _bootstrapConfig.value?.preferences?.preferredModel
            ?.takeIf { it.isNotBlank() && (availableIds.isEmpty() || it in availableIds) }
        return userPref ?: getPreferredTextModel(ecoMode)
    }

    fun activeAdminModelId(ecoMode: Boolean = false): String = getEffectiveExecutionModel(ecoMode)

    fun getEffectiveAdminKeySlot(): String? {
        if (OmnisAuthService.effectiveRole() != UserRole.ADMIN_OPERATOR) return null
        val execCfg = _adminExecutionConfig.value ?: return null
        return if (execCfg.keyRotationMode.equals("MANUAL", ignoreCase = true)) {
            execCfg.pinnedKeySlot?.takeIf { it.isNotBlank() }
        } else {
            null
        }
    }

    fun clearOnLogout() {
        _bootstrapConfig.value = null
        _adminExecutionConfig.value = null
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
                        _adminExecutionConfig.value = parsed.adminExecutionConfig
                        _isHydrating.value = false
                        com.example.api.OmnisGeminiClient.KeyPool.refresh()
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
                if (resp.isSuccessful) {
                    val curBoot = _bootstrapConfig.value
                    if (curBoot != null) {
                        val updatedPrefs = curBoot.preferences.copy(
                            ecoMode = ecoMode ?: curBoot.preferences.ecoMode,
                            language = language ?: curBoot.preferences.language,
                            preferredModel = preferredModel ?: curBoot.preferences.preferredModel,
                            experienceMode = experienceMode ?: curBoot.preferences.experienceMode,
                            priorityProfile = priorityProfile ?: curBoot.preferences.priorityProfile,
                            ttsEnabled = ttsEnabled ?: curBoot.preferences.ttsEnabled
                        )
                        _bootstrapConfig.value = curBoot.copy(preferences = updatedPrefs)
                        com.example.api.OmnisGeminiClient.KeyPool.refresh()
                    }
                }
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
                parseAdminExecutionConfig(json.optJSONObject("admin_execution_config"))?.let { execCfg ->
                    _adminExecutionConfig.value = execCfg
                    _bootstrapConfig.value = _bootstrapConfig.value?.copy(
                        adminVaultSummary = list,
                        adminExecutionConfig = execCfg
                    )
                    com.example.api.OmnisGeminiClient.KeyPool.refresh()
                }
                Result.success(list)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun updateAdminVaultSequence(
        action: String = "SET_EXECUTION_CONFIG",
        slotName: String? = null,
        mode: String? = null,
        executionModel: String? = null,
        allowFailover: Boolean? = null,
        token: String? = OmnisAuthService.currentSession.value?.token
    ): Result<AdminExecutionConfig> = withContext(Dispatchers.IO) {
        if (token.isNullOrBlank()) return@withContext Result.failure(IllegalStateException("Chybí autorizace."))
        try {
            val bodyJson = JSONObject().apply {
                put("action", action)
                slotName?.takeIf { it.isNotBlank() }?.let { put("slot_name", it.trim().uppercase()) }
                mode?.takeIf { it.isNotBlank() }?.let { put("mode", it.trim().uppercase()) }
                executionModel?.takeIf { it.isNotBlank() }?.let { put("execution_model", it.trim()) }
                allowFailover?.let { put("allow_failover", it) }
            }
            val req = Request.Builder()
                .url(endpoint("admin_vault_sequence", "/api/v1/admin/vault/sequence"))
                .header("Authorization", "Bearer $token")
                .put(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(RuntimeException(extractErrorDetail(raw, resp.code)))
                }
                val json = JSONObject(raw)
                val execObj = json.optJSONObject("admin_execution_config") ?: json
                val parsedExec = parseAdminExecutionConfig(execObj)
                    ?: return@withContext Result.failure(IllegalStateException("Neplatná odpověď sekvence ze serveru."))
                val keysList = parseVaultKeysArray(json.optJSONArray("keys"))
                _adminExecutionConfig.value = parsedExec
                val curBoot = _bootstrapConfig.value
                if (curBoot != null) {
                    _bootstrapConfig.value = curBoot.copy(
                        adminVaultSummary = if (keysList.isNotEmpty()) keysList else curBoot.adminVaultSummary,
                        adminExecutionConfig = parsedExec
                    )
                }
                com.example.api.OmnisGeminiClient.KeyPool.refresh()
                Result.success(parsedExec)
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
            val prov = m.optString("provider", "gemini")
            val isOllama = prov.equals("ollama_self_hosted", ignoreCase = true) || m.optString("model_id").startsWith("gemma4:")
            val isAvail = m.optBoolean("is_available", !isOllama)
            val isReach = m.optBoolean("is_reachable", isAvail)
            val unavailReason = if (m.isNull("unavailable_reason")) {
                if (!isAvail || !isReach) "Endpoint modelu není nakonfigurován" else null
            } else {
                m.optString("unavailable_reason").takeIf { it.isNotBlank() }
            }
            RemoteModelSpec(
                modelId = m.optString("model_id"),
                provider = prov,
                displayName = m.optString("display_name", m.optString("model_id")),
                tier = m.optString("tier", "eco"),
                capabilities = caps,
                priority = m.optInt("priority", 100),
                maxTokens = m.optInt("max_tokens", 4096),
                isDefaultEco = m.optBoolean("is_default_eco", false),
                isDefaultPro = m.optBoolean("is_default_pro", false),
                isAvailable = isAvail,
                isReachable = isReach,
                unavailableReason = unavailReason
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
            experienceMode = prefObj.optString("experience_mode", "STANDARD"),
            priorityProfile = prefObj.optString("priority_profile", "Balanced Core"),
            ttsEnabled = prefObj.optBoolean("tts_enabled", false)
        )

        val vaultSummary = parseVaultKeysArray(root.optJSONArray("admin_vault_summary"))
        val execCfg = parseAdminExecutionConfig(root.optJSONObject("admin_execution_config"))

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
            adminVaultSummary = vaultSummary,
            adminExecutionConfig = execCfg
        )
    }

    fun parseAdminExecutionConfig(obj: JSONObject?): AdminExecutionConfig? {
        if (obj == null) return null
        val canonicalArr = obj.optJSONArray("canonical_slots")
        val canonicalSlots = if (canonicalArr != null && canonicalArr.length() > 0) {
            (0 until canonicalArr.length()).mapNotNull { idx -> canonicalArr.optString(idx).takeIf { it.isNotBlank() } }
        } else {
            CANONICAL_GEMINI_SLOTS
        }
        val runtimeArr = obj.optJSONArray("pool_runtime") ?: JSONArray()
        val runtimeSlots = (0 until runtimeArr.length()).mapNotNull { idx ->
            val item = runtimeArr.optJSONObject(idx) ?: return@mapNotNull null
            PoolRuntimeSlotState(
                slot = item.optInt("slot", idx + 1),
                slotName = item.optString("slot_name", ""),
                masked = item.optString("masked", "***"),
                status = item.optString("status", "ACTIVE"),
                isCurrent = item.optBoolean("is_current", false),
                isPinned = item.optBoolean("is_pinned", false),
                failCount = item.optInt("fail_count", 0),
                successCount = item.optInt("success_count", 0),
                cooldownRemainingSeconds = item.optInt("cooldown_remaining_seconds", 0),
                lastError = if (item.isNull("last_error")) null else item.optString("last_error", "").takeIf { it.isNotBlank() }
            )
        }
        return AdminExecutionConfig(
            executionModel = obj.optString("execution_model", "gemini-3.5-flash").ifBlank { "gemini-3.5-flash" },
            cascadeMode = obj.optString("cascade_mode", "all"),
            keyRotationMode = obj.optString("key_rotation_mode", "AUTO").uppercase(),
            pinnedKeySlot = if (obj.isNull("pinned_key_slot")) null else obj.optString("pinned_key_slot", "").takeIf { it.isNotBlank() },
            activeKeySlot = if (obj.isNull("active_key_slot")) null else obj.optString("active_key_slot", "").takeIf { it.isNotBlank() },
            allowFailoverOnManual = obj.optBoolean("allow_failover_on_manual", true),
            canonicalSlots = canonicalSlots,
            poolRuntime = runtimeSlots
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
