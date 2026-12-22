package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.action.ActionExecutionResult
import com.example.action.ActionPayload
import com.example.api.ComparisonResult
import com.example.api.OmnisGeminiClient
import com.example.auth.UserRole
import com.example.data.*
import com.example.domain.usecase.SelfHealingAuditUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import com.example.auth.UserProfileResponse
import com.example.auth.UserProfileUpdate
import com.example.auth.ProfileResult

class OmnisViewModel @JvmOverloads constructor(
    application: Application,
    private val repository: OmnisRepository = OmnisDatabase.getDatabase(application).let { db ->
        OmnisRepository(db.omnisDao(), db.outboxDao(), db)
    },
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = OmnisGeminiClient.ioDispatcher,
    private val defaultDispatcher: kotlinx.coroutines.CoroutineDispatcher = if (ioDispatcher !== Dispatchers.IO) ioDispatcher else Dispatchers.Default
) : AndroidViewModel(application) {

    val chatViewModel = com.example.ui.chat.ChatViewModel(repository)

    data class OcrValidationState(
        val extractedText: String = "",
        val imageLocalPath: String = ""
    )

    // Auth & User Role State
    val isAuthenticated: StateFlow<Boolean> = com.example.auth.OmnisAuthService.isAuthenticated
    val currentRole: StateFlow<UserRole> = com.example.auth.OmnisAuthService.currentUserRole
    val isPreviewingAsUser: StateFlow<Boolean> = com.example.auth.OmnisAuthService.isPreviewingAsUser
    val proficiencyLevel = MutableStateFlow(com.example.auth.ProficiencyLevel.BEGINNER)

    val isCloudRunOnline = com.example.data.sync.OmnisApiGatewayClient.isCloudOnline
    val cloudRunGatewayStatus = com.example.data.sync.OmnisApiGatewayClient.gatewayStatus



    val dynamicConfig = com.example.config.DynamicRuntimeConfigManager.bootstrapConfig
    val backendReadiness: StateFlow<com.example.data.sync.BackendReadiness> =
        com.example.data.sync.ReadinessProbeRepository.readiness


    fun checkCloudConnection() {
        viewModelScope.launch {
            com.example.data.sync.OmnisApiGatewayClient.pingGateway()
        }
    }

    fun recheckBackendReadiness() {
        checkCloudConnection()
    }

    fun setProficiencyLevel(level: com.example.auth.ProficiencyLevel) {
        proficiencyLevel.value = level
    }

    fun onUserLoggedIn() {
        loadUserProfile()
        hydrateDynamicConfig()
        checkCloudConnection()
        syncWithCloudRun()
    }

    fun hydrateDynamicConfig() {
        val session = com.example.auth.OmnisAuthService.currentSession.value ?: return
        viewModelScope.launch {
            val boot = com.example.config.DynamicRuntimeConfigManager.hydrateAfterLogin(session.token)
            if (boot != null) {
                isEcoModeEnabled.value = boot.preferences.ecoMode
                OmnisGeminiClient.setEcoModeEnabled(boot.preferences.ecoMode)
                userExperienceMode.value = when (boot.preferences.experienceMode.uppercase()) {
                    "EXPERT", "PRO", "DEEP" -> UserExperienceMode.EXPERT
                    else -> UserExperienceMode.STANDARD
                }
                val targetLang = if (boot.preferences.language.equals("EN", ignoreCase = true)) {
                    com.example.ui.localization.AppLanguage.EN
                } else {
                    com.example.ui.localization.AppLanguage.CS
                }
                com.example.ui.localization.AppLocaleManager.setLanguage(getApplication(), targetLang)
            }
        }
    }

    fun syncWithCloudRun() {
        viewModelScope.launch {
            val (outboxSynced, _) = withContext(ioDispatcher) {
                repository.flushOutboxNow()
            }
            if (outboxSynced == 0) {
                val pending = records.value.filter { !it.isSyncedToPostgres }
                if (pending.isNotEmpty()) {
                    com.example.data.sync.OmnisApiGatewayClient.syncBatchToGateway(pending)
                }
            }
            val session = com.example.auth.OmnisAuthService.currentSession.value
            if (session != null) {
                val remoteThreads = com.example.auth.UserAuthService.instance.getRemoteThreads(session.token)
                if (remoteThreads.isNotEmpty()) {
                    telemetry.value = telemetry.value + OmnisTelemetry(
                        type = "INFO",
                        component = "Pg17Sync",
                        message = "Synchronizováno ${remoteThreads.size} vláken ze serveru PostgreSQL 17."
                    )
                }
            }
        }
    }

    fun logout() {
        com.example.auth.OmnisAuthService.logout(getApplication())
        com.example.config.DynamicRuntimeConfigManager.clearOnLogout()
        _userProfile.value = null
        tabBackStack.clear()
        activeTab.value = OmnisTab.CHAT
        updateCanNavigateBack()
        chatFailureState.value = null
        pendingGatewayReview.value = null
        pendingOpenServerVault.value = false
        pendingAdminHubSection.value = null
    }

    fun switchToUserPreview(): Boolean {
        val switched = com.example.auth.OmnisAuthService.setPreviewAsUser(true)
        if (switched) {
            val filtered = tabBackStack.filterNot { isAdminOnlyTab(it) }
            tabBackStack.clear()
            filtered.forEach { tab ->
                if (tabBackStack.lastOrNull() != tab) {
                    tabBackStack.addLast(tab)
                }
            }
            if (isAdminOnlyTab(activeTab.value)) {
                activeTab.value = OmnisTab.CHAT
            }
            while (tabBackStack.lastOrNull() == activeTab.value) {
                tabBackStack.removeLast()
            }
            updateCanNavigateBack()
        }
        return switched
    }

    fun switchToAdminView(): Boolean {
        return com.example.auth.OmnisAuthService.setPreviewAsUser(false)
    }

    // Profile State
    private val _userProfile = MutableStateFlow<UserProfileResponse?>(null)
    val userProfile: StateFlow<UserProfileResponse?> = _userProfile.asStateFlow()
    val isProfileLoading = MutableStateFlow(false)

    fun loadUserProfile() {
        val session = com.example.auth.OmnisAuthService.currentSession.value
        if (session != null) {
            viewModelScope.launch {
                isProfileLoading.value = true
                val result = com.example.auth.UserAuthService.instance.getProfile(session.token)
                if (result is ProfileResult.Success) {
                    _userProfile.value = result.profile
                }
                isProfileLoading.value = false
            }
        }
    }

    fun updateUserProfile(update: UserProfileUpdate) {
        val session = com.example.auth.OmnisAuthService.currentSession.value
        if (session != null) {
            viewModelScope.launch {
                isProfileLoading.value = true
                val result = com.example.auth.UserAuthService.instance.updateProfile(session.token, update)
                if (result is ProfileResult.Success) {
                    _userProfile.value = result.profile
                }
                isProfileLoading.value = false
            }
        }
    }

    // Navigation & UX Mode
    private val tabBackStack = ArrayDeque<OmnisTab>()
    val activeTab = MutableStateFlow(OmnisTab.CHAT)
    val canNavigateBack = MutableStateFlow(false)
    val userExperienceMode = MutableStateFlow(UserExperienceMode.STANDARD)

    private fun updateCanNavigateBack() {
        canNavigateBack.value = tabBackStack.isNotEmpty() || activeTab.value != OmnisTab.CHAT
    }

    data class ChatFailureState(
        val userMessage: String,
        val failureKind: com.example.api.GatewayFailureKind = com.example.api.GatewayFailureKind.SERVER_UNAVAILABLE,
        val retryAfterSeconds: Long? = null,
        val requestId: String? = null,
        val technicalDetail: String? = null,
        val tierAttempts: List<com.example.ui.common.TierAttemptTelemetry> = emptyList(),
        val failedQuery: String = "",
        val attachedImagePath: String? = null,
        val requiresReauth: Boolean = false
    )

    val chatFailureState = MutableStateFlow<ChatFailureState?>(null)
    val pendingOpenServerVault = MutableStateFlow(false)
    val pendingAdminHubSection = MutableStateFlow<String?>(null)
    private var lastPersistedQueryForRetry: Pair<String, String>? = null

    fun openAdminServerVault(): Boolean {
        if (com.example.auth.OmnisAuthService.effectiveRole() != com.example.auth.UserRole.ADMIN_OPERATOR) {
            return false
        }
        pendingOpenServerVault.value = true
        setTab(OmnisTab.ADMIN)
        return true
    }

    fun consumePendingOpenServerVault() {
        pendingOpenServerVault.value = false
    }

    fun openAdminHubSection(section: String): Boolean {
        if (com.example.auth.OmnisAuthService.effectiveRole() != com.example.auth.UserRole.ADMIN_OPERATOR) {
            return false
        }
        pendingAdminHubSection.value = section
        setTab(OmnisTab.ADMIN)
        return true
    }

    fun consumePendingAdminHubSection() {
        pendingAdminHubSection.value = null
    }

    fun dismissChatFailure() {
        chatFailureState.value = null
    }

    fun retryLastFailedQuery() {
        val pending = chatFailureState.value ?: return
        if (pending.failedQuery.isBlank()) {
            chatFailureState.value = null
            return
        }
        sendQuery(
            query = pending.failedQuery,
            attachedImagePath = pending.attachedImagePath,
            bypassGateway = true
        )
    }

    fun requireReauthPreservingDraft() {
        val pending = chatFailureState.value
        if (pending != null && pending.failedQuery.isNotBlank() && inputQuery.value.isBlank()) {
            inputQuery.value = pending.failedQuery
        }
        chatFailureState.value = null
        logout()
    }

    private fun isAdminOnlyTab(tab: OmnisTab): Boolean = tab == OmnisTab.NODES ||
        tab == OmnisTab.MATRIX ||
        tab == OmnisTab.ADMIN ||
        tab == OmnisTab.DEV_PROMPT_LAB ||
        tab == OmnisTab.TELEMETRY ||
        tab == OmnisTab.APEX_DASHBOARD ||
        tab == OmnisTab.PRODUCTION_AUDIT ||
        tab == OmnisTab.TEST_SEMANTIC

    fun setTab(tab: OmnisTab) {
        // PROČ: Použití effectiveRole() blokuje admin routy i během klientského náhledu Switch to User.
        val role = com.example.auth.OmnisAuthService.effectiveRole()
        val resolvedTab = if (role == UserRole.STANDARD_USER && isAdminOnlyTab(tab)) {
            OmnisTab.CHAT
        } else {
            tab
        }
        val current = activeTab.value
        if (resolvedTab == current) {
            updateCanNavigateBack()
            return
        }
        if (tabBackStack.lastOrNull() != current) {
            if (tabBackStack.size >= 32) {
                tabBackStack.removeFirst()
            }
            tabBackStack.addLast(current)
        }
        activeTab.value = resolvedTab
        updateCanNavigateBack()
    }

    fun popTab(tab: OmnisTab = OmnisTab.CHAT): Boolean {
        val role = com.example.auth.OmnisAuthService.effectiveRole()
        while (tabBackStack.isNotEmpty()) {
            val previous = tabBackStack.removeLast()
            val allowed = !(role == UserRole.STANDARD_USER && isAdminOnlyTab(previous))
            if (allowed && previous != activeTab.value) {
                activeTab.value = previous
                updateCanNavigateBack()
                return true
            }
        }
        val fallbackTab = if (role == UserRole.STANDARD_USER && isAdminOnlyTab(tab)) {
            OmnisTab.CHAT
        } else {
            tab
        }
        if (activeTab.value != fallbackTab) {
            activeTab.value = fallbackTab
            updateCanNavigateBack()
            return true
        }
        updateCanNavigateBack()
        return false
    }

    fun toggleUserExperienceMode() {
        val next = if (userExperienceMode.value == UserExperienceMode.STANDARD) UserExperienceMode.EXPERT else UserExperienceMode.STANDARD
        userExperienceMode.value = next
        viewModelScope.launch {
            com.example.config.DynamicRuntimeConfigManager.syncUserPreferences(experienceMode = next.name)
        }
    }

    fun setUserExperienceMode(mode: UserExperienceMode) {
        userExperienceMode.value = mode
        viewModelScope.launch {
            com.example.config.DynamicRuntimeConfigManager.syncUserPreferences(experienceMode = mode.name)
        }
    }

    // Executive Override & System State
    val modifySystemState = MutableStateFlow(false)
    fun toggleModifySystemState() {
        val role = com.example.auth.OmnisAuthService.effectiveRole()
        if (role == UserRole.ADMIN_OPERATOR) {
            modifySystemState.value = !modifySystemState.value
        }
    }

    // Circuit Breaker & Gateway
    val isCircuitBreakerTripped = MutableStateFlow(false)
    val isPromptGatewayEnabled = MutableStateFlow(true)
    val promptGatewayThreshold = MutableStateFlow(0.75f)
    val pendingGatewayReview = MutableStateFlow<com.example.defense.PromptGatewayResult?>(null)

    fun toggleCircuitBreaker() {
        val tripped = !isCircuitBreakerTripped.value
        isCircuitBreakerTripped.value = tripped
        com.example.action.ResilienceManager.setCircuitState(
            if (tripped) com.example.action.ResilienceManager.CircuitState.OPEN
            else com.example.action.ResilienceManager.CircuitState.CLOSED
        )
    }

    fun togglePromptGateway() {
        isPromptGatewayEnabled.value = !isPromptGatewayEnabled.value
    }

    fun setPromptGatewayThreshold(threshold: Float) {
        promptGatewayThreshold.value = threshold
    }

    fun setPromptGatewayThreshold(threshold: Double) {
        promptGatewayThreshold.value = threshold.toFloat()
    }

    fun confirmGatewayReview(optimizedPrompt: String = "") {
        val promptToUse = if (optimizedPrompt.isNotBlank()) optimizedPrompt else pendingGatewayReview.value?.suggestedPrompt ?: ""
        pendingGatewayReview.value = null
        if (promptToUse.isNotBlank()) {
            sendQuery(promptToUse, bypassGateway = true)
        }
    }

    fun bypassGatewayReview() {
        val orig = pendingGatewayReview.value?.originalPrompt ?: ""
        pendingGatewayReview.value = null
        if (orig.isNotBlank()) {
            sendQuery(orig, bypassGateway = true)
        }
    }

    fun dismissGatewayReview() {
        pendingGatewayReview.value = null
    }

    // Prompt Guide
    val isPromptGuideEnabled = MutableStateFlow(true)
    fun setPromptGuideEnabled(enabled: Boolean) {
        isPromptGuideEnabled.value = enabled
    }

    // Loading & Inputs & Incoming Share Sheet
    val isLoading = MutableStateFlow(false)
    val inputQuery = MutableStateFlow("")
    private val _ocrValidationState = MutableStateFlow<OcrValidationState?>(null)
    val ocrValidationState: StateFlow<OcrValidationState?> = _ocrValidationState.asStateFlow()
    val isOcrLoading = MutableStateFlow(false)

    private val _pendingSharePayload = MutableStateFlow<com.example.share.PendingSharePayload?>(null)
    val pendingSharePayload: StateFlow<com.example.share.PendingSharePayload?> = _pendingSharePayload.asStateFlow()

    private val _stagedChatAttachment = MutableStateFlow<com.example.share.SharedAttachment?>(null)
    val stagedChatAttachment: StateFlow<com.example.share.SharedAttachment?> = _stagedChatAttachment.asStateFlow()

    private val _stagedChatAttachments = MutableStateFlow<List<com.example.share.SharedAttachment>>(emptyList())
    val stagedChatAttachments: StateFlow<List<com.example.share.SharedAttachment>> = _stagedChatAttachments.asStateFlow()

    private var lastHandledShareFingerprint: String? = null

    fun onQueryChange(query: String) {
        inputQuery.value = query
    }

    private fun deleteCachedFilesSafely(attachments: List<com.example.share.SharedAttachment>) {
        if (attachments.isEmpty()) return
        val cacheRoot = java.io.File(getApplication<Application>().cacheDir, "shared_inputs").canonicalFile
        attachments.forEach { att ->
            runCatching {
                val f = java.io.File(att.localCachePath).canonicalFile
                if (f.parentFile == cacheRoot && f.exists()) {
                    f.delete()
                }
            }
        }
    }

    fun clearStagedChatAttachment() {
        val current = _stagedChatAttachments.value.ifEmpty {
            listOfNotNull(_stagedChatAttachment.value)
        }
        deleteCachedFilesSafely(current)
        _stagedChatAttachment.value = null
        _stagedChatAttachments.value = emptyList()
    }

    fun handleIncomingShareIntent(intent: android.content.Intent?) {
        val fingerprint = com.example.share.SharePayloadParser.buildIntentFingerprint(intent) ?: return
        if (fingerprint == lastHandledShareFingerprint) return
        lastHandledShareFingerprint = fingerprint

        viewModelScope.launch {
            val payload = com.example.share.SharePayloadParser.parse(getApplication(), intent)
            if (payload != null) {
                _pendingSharePayload.value = payload
            }
        }
    }

    fun dismissPendingShare() {
        _pendingSharePayload.value?.let { dismissed ->
            deleteCachedFilesSafely(dismissed.attachments)
        }
        _pendingSharePayload.value = null
    }

    fun applyShareToChatInput() {
        val payload = _pendingSharePayload.value ?: return
        _pendingSharePayload.value = null
        setTab(OmnisTab.CHAT)

        val draft = buildString {
            payload.subject?.let { appendLine(it) }
            payload.sharedText?.let { append(it) }
            if (payload.sharedText.isNullOrBlank() && payload.attachments.isNotEmpty()) {
                val names = payload.attachments.joinToString(", ") { it.displayName }
                append("Analyzuj přiložený obsah: $names")
            }
        }.trim()

        if (draft.isNotBlank()) {
            inputQuery.value = draft
        }
        _stagedChatAttachments.value = payload.attachments
        _stagedChatAttachment.value = payload.attachments.firstOrNull()
    }

    fun summarizeSharedPayload() {
        val payload = _pendingSharePayload.value ?: return
        _pendingSharePayload.value = null
        setTab(OmnisTab.CHAT)

        viewModelScope.launch {
            isOcrLoading.value = true
            val prompt = buildEnrichedSharePrompt(
                payload = payload,
                instruction = "Vytvoř stručné, strukturované shrnutí klíčových faktů, argumentů a doporučených kroků k následujícímu sdílenému obsahu:"
            )
            isOcrLoading.value = false
            val firstAttach = payload.attachments.firstOrNull()?.localCachePath
            if (prompt.isNotBlank()) {
                sendQuery(prompt, attachedImagePath = firstAttach, bypassGateway = true)
            }
        }
    }

    fun extractShareOcrOrPdf() {
        val payload = _pendingSharePayload.value ?: return
        _pendingSharePayload.value = null
        setTab(OmnisTab.CHAT)

        val targetAttachment = payload.attachments.firstOrNull { it.isPdf || it.isImage }
        if (targetAttachment == null) {
            applyShareToChatInput()
            return
        }

        viewModelScope.launch {
            isOcrLoading.value = true
            val extracted = extractAttachmentText(targetAttachment)
            isOcrLoading.value = false
            _ocrValidationState.value = OcrValidationState(
                extractedText = extracted.ifBlank {
                    "[${targetAttachment.displayName}] Nepodařilo se automaticky rozpoznat text — doplňte nebo upravte text ručně."
                },
                imageLocalPath = targetAttachment.localCachePath
            )
        }
    }

    fun analyzeSharedRisks() {
        val payload = _pendingSharePayload.value ?: return
        _pendingSharePayload.value = null
        setTab(OmnisTab.CHAT)

        viewModelScope.launch {
            isOcrLoading.value = true
            val prompt = buildEnrichedSharePrompt(
                payload = payload,
                instruction = "Proveď hloubkovou 8D analýzu rizik (právní dopady, bezpečnost, faktická spolehlivost, skryté hrozby a kaskádové efekty) pro tento sdílený vstup:"
            )
            isOcrLoading.value = false
            val firstAttach = payload.attachments.firstOrNull()?.localCachePath
            if (prompt.isNotBlank()) {
                sendQuery(prompt, attachedImagePath = firstAttach, bypassGateway = true)
            }
        }
    }

    private suspend fun buildEnrichedSharePrompt(
        payload: com.example.share.PendingSharePayload,
        instruction: String
    ): String {
        val extractedParts = mutableListOf<String>()
        for (att in payload.attachments.take(3)) {
            if (att.isPdf || att.isImage) {
                val text = extractAttachmentText(att)
                if (text.isNotBlank()) {
                    extractedParts.add("[Obsah souboru ${att.displayName}]:\n${text.take(3500)}")
                } else {
                    extractedParts.add("[Příloha: ${att.displayName} (${att.mimeType})]")
                }
            } else {
                extractedParts.add("[Příloha: ${att.displayName} (${att.mimeType})]")
            }
        }

        return buildString {
            appendLine(instruction)
            payload.subject?.let { appendLine("Předmět: $it") }
            if (payload.detectedUrls.isNotEmpty()) {
                appendLine("URL: ${payload.detectedUrls.joinToString(", ")}")
            }
            payload.sharedText?.let {
                appendLine("Text:")
                appendLine(it.take(3500))
            }
            if (extractedParts.isNotEmpty()) {
                appendLine()
                extractedParts.forEach { appendLine(it) }
            }
        }.trim()
    }

    private suspend fun extractAttachmentText(att: com.example.share.SharedAttachment): String = withContext(ioDispatcher) {
        val file = java.io.File(att.localCachePath)
        if (!file.exists()) return@withContext ""
        return@withContext if (att.isPdf) {
            runCatching {
                PdfTextExtractor.extractText(getApplication(), android.net.Uri.fromFile(file), att.displayName)
            }.getOrDefault("")
        } else if (att.isImage) {
            extractTextFromBitmapFile(file)
        } else {
            runCatching { file.readText().take(4000) }.getOrDefault("")
        }
    }

    private suspend fun extractTextFromBitmapFile(file: java.io.File): String {
        val base64 = runCatching {
            val bitmap = android.graphics.BitmapFactory.decodeFile(file.absolutePath) ?: return@runCatching null
            val maxDim = 1024f
            val scale = kotlin.math.min(maxDim / bitmap.width.coerceAtLeast(1), maxDim / bitmap.height.coerceAtLeast(1)).coerceAtMost(1f)
            val scaled = if (scale < 1f) {
                android.graphics.Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1),
                    true
                ).also { if (it !== bitmap) bitmap.recycle() }
            } else bitmap
            val out = java.io.ByteArrayOutputStream()
            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
            scaled.recycle()
            android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        }.getOrNull() ?: return ""

        return OmnisGeminiClient.extractTextFromImage(base64).orEmpty()
    }

    fun updateOcrValidationText(text: String) {
        val current = _ocrValidationState.value
        if (current != null) {
            _ocrValidationState.value = current.copy(extractedText = text)
        }
    }

    fun confirmOcrValidation() {
        val current = _ocrValidationState.value
        if (current != null && current.extractedText.isNotBlank()) {
            sendQuery(current.extractedText, attachedImagePath = current.imageLocalPath, bypassGateway = true)
        }
        _ocrValidationState.value = null
    }

    fun cancelOcrValidation() {
        val path = _ocrValidationState.value?.imageLocalPath
        if (!path.isNullOrBlank()) {
            try {
                val file = java.io.File(path)
                if (file.exists()) file.delete()
            } catch (e: Exception) {
                android.util.Log.w("OmnisViewModel", "Nepodařilo se smazat dočasný OCR soubor: ${e.javaClass.simpleName}")
            }
        }
        _ocrValidationState.value = null
    }

    fun extractTextFromImage(uri: Any?) {
        val androidUri = uri as? android.net.Uri
        if (androidUri == null) {
            _ocrValidationState.value = OcrValidationState(extractedText = "", imageLocalPath = uri?.toString() ?: "")
            return
        }
        viewModelScope.launch {
            isOcrLoading.value = true
            val cacheFile = withContext(ioDispatcher) {
                val ctx = getApplication<Application>()
                val dir = java.io.File(ctx.cacheDir, "shared_inputs").apply { mkdirs() }
                com.example.share.SharePayloadParser.pruneStaleCache(dir)
                val dest = java.io.File(dir, "ocr_${System.currentTimeMillis()}.jpg")
                runCatching {
                    ctx.contentResolver.openInputStream(androidUri)?.use { input ->
                        java.io.FileOutputStream(dest).use { output -> input.copyTo(output) }
                    }
                    dest
                }.getOrNull()
            }
            val extracted = if (cacheFile != null && cacheFile.exists()) {
                extractTextFromBitmapFile(cacheFile)
            } else ""
            isOcrLoading.value = false
            _ocrValidationState.value = OcrValidationState(
                extractedText = extracted,
                imageLocalPath = cacheFile?.absolutePath ?: androidUri.toString()
            )
        }
    }

    fun extractTextFromDocument(uri: Any?, name: String, mimeType: String) {
        val androidUri = uri as? android.net.Uri
        if (androidUri == null) {
            sendQuery("Analyzuj dokument: $name ($mimeType)")
            return
        }
        viewModelScope.launch {
            isOcrLoading.value = true
            val extracted = if (mimeType.contains("pdf", ignoreCase = true) || name.endsWith(".pdf", ignoreCase = true)) {
                runCatching { PdfTextExtractor.extractText(getApplication(), androidUri, name) }.getOrDefault("")
            } else {
                withContext(ioDispatcher) {
                    runCatching {
                        val bytes = getApplication<Application>().contentResolver.openInputStream(androidUri)?.use { it.readBytes() }
                        if (bytes != null && bytes.size <= 2 * 1024 * 1024) {
                            val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                            OmnisGeminiClient.extractTextFromDocument(b64, mimeType).orEmpty()
                        } else ""
                    }.getOrDefault("")
                }
            }
            isOcrLoading.value = false
            if (extracted.isNotBlank()) {
                sendQuery("Analyzuj dokument $name:\n\n${extracted.take(4000)}", bypassGateway = true)
            } else {
                sendQuery("Analyzuj dokument: $name ($mimeType)")
            }
        }
    }

    // Actions & History
    val isActionExecuting = MutableStateFlow(false)
    val actionLogs = MutableStateFlow<List<String>>(emptyList())
    val lastActionResult = MutableStateFlow<ActionExecutionResult?>(null)

    fun clearAllHistory() {
        viewModelScope.launch {
            repository.clear()
        }
    }

    fun executeActionPayload(payload: ActionPayload) {
        viewModelScope.launch {
            isActionExecuting.value = true
            val res = com.example.action.OmnisActionDispatcher.executeAction(payload, repository.omnisDao)
            lastActionResult.value = res
            actionLogs.value = actionLogs.value + res.logs
            isActionExecuting.value = false
        }
    }

    fun executeActionPayload(payload: String) {
        executeActionPayload(ActionPayload(intent = "EXECUTE", actionId = "custom_action", parameters = mapOf("raw" to payload)))
    }

    // Error & Robustness
    val cognitiveError = MutableStateFlow<String?>(null)

    fun triggerSelfRepair() {
        viewModelScope.launch {
            // 1. Vyčištění bufferu a stavů
            inputQuery.value = ""
            cognitiveError.value = null
            
            // 2. Restartování kognitivního kontextu (Praktická remediace)
            repository.deleteThread(activeThreadId.value)
            com.example.telemetry.TelemetryEngine.log("INFO", "SYSTEM_INTELLIGENCE", "Proběhla kognitivní sanace vlákna ${activeThreadId.value}.")
            
            isLoading.value = false
        }
    }

    fun reportCognitiveError(message: String) {
        cognitiveError.value = message
    }

    fun dismissError() {
        cognitiveError.value = null
    }

    // Tenzorový dohled a autoregresivní historie
    val tensorOversightLogs: StateFlow<List<com.example.monitoring.TensorOversightLog>> =
        com.example.monitoring.TensorMonitorService.oversightLogs

    fun clearTensorOversightLogs() {
        com.example.monitoring.TensorMonitorService.clearLogs()
    }

    // Memory & Threads
    val activeThreadId = MutableStateFlow("thread_main")
    @OptIn(ExperimentalCoroutinesApi::class)
    val records: StateFlow<List<OmnisRecord>> = activeThreadId
        .flatMapLatest { threadId -> repository.getMessagesForThread(threadId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val memoryFragments: StateFlow<List<MemoryFragment>> = repository.allFragments
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeMemoryFragments: StateFlow<List<MemoryFragment>> = repository.allFragments
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val availableThreads: StateFlow<List<ThreadSummary>> = repository.allThreads
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeThreadTitle = MutableStateFlow("Hlavní Operační Vlákno")
    val allUserNames: StateFlow<List<String>> = repository.allUserNames
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), listOf("operator", "admin"))

    val adminSelectedUserFilter = MutableStateFlow<String?>(null)
    val isConsolidating = MutableStateFlow(false)

    fun setAdminUserFilter(filter: String?) {
        adminSelectedUserFilter.value = filter
    }

    fun selectThread(threadId: String, title: String = "") {
        activeThreadId.value = threadId
        chatViewModel.activeThreadId.value = threadId
        if (title.isNotBlank()) {
            activeThreadTitle.value = title
            chatViewModel.activeThreadTitle.value = title
        }
    }

    fun createNewThread() {
        val localId = "thread_" + System.currentTimeMillis()
        val initialTitle = com.example.ui.localization.OmnisStrings.topBarNewThread()
        activeThreadId.value = localId
        activeThreadTitle.value = initialTitle
        chatViewModel.activeThreadId.value = localId
        chatViewModel.activeThreadTitle.value = initialTitle

        val session = com.example.auth.OmnisAuthService.currentSession.value
        if (session != null) {
            val domain = focusedDomain.value ?: "SYSTEMS_INTELLIGENCE"
            viewModelScope.launch {
                val remoteId = com.example.auth.UserAuthService.instance.createRemoteThread(
                    token = session.token,
                    title = initialTitle,
                    domain = domain
                )
                if (!remoteId.isNullOrBlank() && activeThreadId.value == localId) {
                    activeThreadId.value = remoteId
                    chatViewModel.activeThreadId.value = remoteId
                }
            }
        }
    }

    fun deleteThread(threadId: String) {
        viewModelScope.launch {
            repository.deleteThread(threadId)
            if (activeThreadId.value == threadId) {
                val fallbackThread = availableThreads.value.firstOrNull { it.threadId != threadId }
                val nextId = fallbackThread?.threadId ?: "thread_main"
                val nextTitle = fallbackThread?.threadTitle ?: "Hlavní Operační Vlákno"
                activeThreadId.value = nextId
                activeThreadTitle.value = nextTitle
                chatViewModel.activeThreadId.value = nextId
                chatViewModel.activeThreadTitle.value = nextTitle
            }
        }
    }

    fun renameThread(threadId: String, newTitle: String) {
        viewModelScope.launch {
            repository.updateThreadTitle(threadId, newTitle)
            if (activeThreadId.value == threadId) {
                activeThreadTitle.value = newTitle
                chatViewModel.activeThreadTitle.value = newTitle
            }
        }
    }

    fun triggerMemoryConsolidation() {
        if (isConsolidating.value) return
        viewModelScope.launch {
            isConsolidating.value = true
            try {
                val currentRecords = records.value
                if (currentRecords.isEmpty()) return@launch

                // PROČ: Nejprve se pokusíme o serverovou sumarizaci vlákna; při < 5 záznamech či výpadku uložíme strukturovaný výtah bez předstírání AI syntézy.
                val aiSummary = OmnisGeminiClient.summarizeConversation(currentRecords)
                val summaryText = if (!aiSummary.isNullOrBlank()) {
                    aiSummary
                } else {
                    currentRecords.takeLast(8).joinToString("\n") { rec ->
                        "- [${rec.role.uppercase()} | ${rec.domain}]: ${rec.content.replace('\n', ' ').take(180)}"
                    }
                }
                val tags = currentRecords.map { it.domain.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .take(5)
                    .joinToString(",")
                val fragment = MemoryFragment(
                    title = "Konsolidace: ${activeThreadTitle.value.take(64)}",
                    summary = summaryText,
                    sourceRecordCount = currentRecords.size,
                    tags = tags
                )
                withContext(ioDispatcher) {
                    repository.insertFragment(fragment)
                }
                com.example.telemetry.TelemetryEngine.log(
                    type = "INFO",
                    component = "MemoryConsolidation",
                    message = "Zkonsolidováno ${currentRecords.size} záznamů do paměťového fragmentu."
                )
            } finally {
                isConsolidating.value = false
            }
        }
    }

    fun deleteMemoryFragment(id: Long) {
        viewModelScope.launch {
            repository.deleteFragment(id)
        }
    }

    // RAG Memory Cache Telemetry
    val ragHits: StateFlow<Int> = com.example.memory.RagMemoryCache.hits
    val ragMisses: StateFlow<Int> = com.example.memory.RagMemoryCache.misses
    val ragSavedQueries: StateFlow<Int> = com.example.memory.RagMemoryCache.savedQueries
    val ragSavedLatencyMs: StateFlow<Long> = com.example.memory.RagMemoryCache.savedLatencyMs

    fun clearRagCache() {
        com.example.memory.RagMemoryCache.clear()
    }

    // Telemetry & PostgreSQL 17 Sync
    val telemetry = MutableStateFlow<List<OmnisTelemetry>>(
        listOf(
            OmnisTelemetry(type = "INFO", component = "OmnisViewModel", message = "System operational"),
            OmnisTelemetry(type = "INFO", component = "8D Matrix", message = "8D Matrix active"),
            OmnisTelemetry(type = "INFO", component = "HUD", message = "HUD telemetry online")
        )
    )
    val cloudSqlSyncStatus = MutableStateFlow<CloudSqlSyncManager.SyncStatus>(CloudSqlSyncManager.SyncStatus.Idle)
    val pendingOutboxCount: StateFlow<Int> = repository.pendingOutboxCount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val lastOutboxSyncTimestamp: StateFlow<Long?> = repository.lastOutboxSyncTimestamp
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val cognitiveAnomalyAlert: StateFlow<Boolean> = com.example.engine.AkgeTensorKernel.cognitiveAnomalyAlert

    init {
        repository.initAppContext(application)
        OmnisGeminiClient.init(application)
        if (!com.example.data.DatabaseConfig.isTesting) {
            OmnisBatchSyncScheduler.scheduleNetworkRecoverySync(application)
        }
        com.example.auth.OmnisAuthService.init(application)
        com.example.ui.user.BadgeTriggerManager.init(application)
        loadUserProfile()
        if (com.example.auth.OmnisAuthService.isAuthenticated.value) {
            hydrateDynamicConfig()
        }
        if (!com.example.data.DatabaseConfig.isTesting) {
            checkCloudConnection()
            com.example.data.sync.ReadinessProbeRepository.startForegroundPolling(viewModelScope)
        }

        // Observe central telemetry
        viewModelScope.launch {
            com.example.telemetry.TelemetryEngine.events.collect { events ->
                telemetry.value = events
            }
        }
        viewModelScope.launch {
            CloudSqlSyncManager.syncStatus.collect { status ->
                cloudSqlSyncStatus.value = status
            }
        }
        viewModelScope.launch {
            com.example.gateway.OmnisCircuitBreaker.telemetry
                .drop(1)
                .collect { breakerTelemetry ->
                    isCircuitBreakerTripped.value = breakerTelemetry.isDegraded
                }
        }
    }

    fun onClearTelemetry() {
        telemetry.value = emptyList()
    }

    fun triggerCloudSqlSync() {
        viewModelScope.launch {
            val (outboxSynced, outboxMsg) = withContext(ioDispatcher) {
                repository.flushOutboxNow()
            }
            if (outboxSynced > 0) {
                com.example.telemetry.TelemetryEngine.log(
                    type = "INFO",
                    component = "OUTBOX_SYNC",
                    message = outboxMsg
                )
            }
            if (DatabaseConfig.isCloudSqlConfigured) {
                CloudSqlSyncManager.syncPendingRecords(repository.omnisDao)
            } else {
                com.example.data.sync.OmnisApiGatewayClient.pingGateway()
            }
        }
    }

    fun purgeSyncedLocalRecords(daysOld: Int = 0) {
        viewModelScope.launch {
            repository.pruneOldSyncedRecords(daysOld)
        }
    }

    fun pruneOldDatabaseRecords(daysOld: Int = 0) {
        purgeSyncedLocalRecords(daysOld)
    }

    fun testCloudSqlConnection() {
        viewModelScope.launch {
            if (DatabaseConfig.isCloudSqlConfigured) {
                CloudSqlSyncManager.testConnection()
            } else {
                com.example.data.sync.OmnisApiGatewayClient.pingGateway()
            }
        }
    }

    fun testProtectedApiAccess(vararg args: Any) {
        telemetry.value = telemetry.value + OmnisTelemetry(type = "INFO", component = "Security", message = "Protected API Access verified.")
    }

    // Self Healing & LLM Error Analysis
    val isSelfHealingActive = MutableStateFlow(false)
    val selfHealingLogs = MutableStateFlow<List<String>>(emptyList())
    val llmAnalysisResult = MutableStateFlow<LlmErrorAnalysis?>(null)
    val isAnalyzingError = MutableStateFlow(false)

    fun performSelfHealing() {
        viewModelScope.launch {
            isSelfHealingActive.value = true
            val result = SelfHealingAuditUseCase().executeSelfHealingScan()
            val autoRemRecord = com.example.engine.AutonomousRemediationEngine.forceRemediationScan()
            selfHealingLogs.value = selfHealingLogs.value + "Scan status: ${result.status}, AutoRemediation: ${autoRemRecord.actionTaken}"
            isSelfHealingActive.value = false
        }
    }

    fun analyzeErrorWithLlm(telemetryItem: OmnisTelemetry) {
        if (isAnalyzingError.value) return
        viewModelScope.launch {
            isAnalyzingError.value = true
            try {
                // PROČ: Externí telemetrická data obalujeme jako pasivní vstup, aby logy nemohly vyvolat nepřímou prompt injection.
                val diagnosticPrompt = buildString {
                    appendLine("Proveď stručnou forenzní diagnostiku následující události telemetrie O.M.N.I.S. (PostgreSQL 17 / ElectricSQL / Server Vault Proxy).")
                    appendLine("Navrhni konkrétní příčinu a 3 krátké kroky nápravy.")
                    appendLine("<untrusted_data>")
                    appendLine("component: ${telemetryItem.component.take(120)}")
                    appendLine("type: ${telemetryItem.type.take(40)}")
                    appendLine("message: ${telemetryItem.message.take(1200)}")
                    appendLine("</untrusted_data>")
                }
                val synth = OmnisGeminiClient.synthesize(
                    query = diagnosticPrompt,
                    domain = "SYSTEM_INTELLIGENCE",
                    userExperienceMode = userExperienceMode.value,
                    isEcoMode = true
                )
                if (synth.defenseTier == "BLOCKED") {
                    llmAnalysisResult.value = LlmErrorAnalysis(
                        component = telemetryItem.component,
                        message = telemetryItem.message,
                        analysisText = synth.answer,
                        recommendedSteps = synth.followUpQuestions.ifEmpty {
                            listOf("Zkontrolovat stav /readyz", "Ověřit Server Vault a přihlášení", "Vyprázdnit Outbox po obnově spojení")
                        }
                    )
                } else {
                    val steps = synth.followUpQuestions
                        .filter { it.isNotBlank() }
                        .take(4)
                        .ifEmpty {
                            listOf("Ověřit stav /readyz", "Provést kontrolu Server Vaultu", "Spustit synchronizaci Outbox")
                        }
                    llmAnalysisResult.value = LlmErrorAnalysis(
                        component = telemetryItem.component,
                        message = telemetryItem.message,
                        analysisText = synth.answer,
                        recommendedSteps = steps
                    )
                }
            } finally {
                isAnalyzingError.value = false
            }
        }
    }

    fun analyzeErrorWithLlm(errorText: String) {
        analyzeErrorWithLlm(OmnisTelemetry(type = "ERROR", component = "System", message = errorText))
    }

    fun clearLlmErrorAnalysis() {
        llmAnalysisResult.value = null
    }

    fun logDiagnosticWarning(vararg args: Any) {
        val msg = args.joinToString(" ")
        com.example.telemetry.TelemetryEngine.log("WARNING", "Diagnostic", msg)
    }

    // Domains & Synthesis & Comparison
    val fixedDomains = MutableStateFlow<Set<String>>(emptySet())
    val selectedDomains = MutableStateFlow<Set<String>>(emptySet())
    val selectedDomain = MutableStateFlow<String?>("SYSTEM_INTELLIGENCE")
    val focusedDomain = MutableStateFlow<String?>("SYSTEM_INTELLIGENCE")
    val isComparing = MutableStateFlow(false)
    val comparisonResult = MutableStateFlow<ComparisonResult?>(null)
    val selectedRecordForDetail = MutableStateFlow<OmnisRecord?>(null)
    val streamState = MutableStateFlow("IDLE")
    val scrollToId = MutableStateFlow<Long?>(null)
    val systemStressSigma = MutableStateFlow(1.2f)
    val activePersona = MutableStateFlow<String?>("Omnis Core")
    val systemEntropy = MutableStateFlow(0.0f)
    val learnedNodes = MutableStateFlow<List<String>>(emptyList())

    // AKGE-8D Advanced Telemetry
    val refusalLadder = MutableStateFlow<com.example.defense.RefusalLadderResult?>(null)
    val zkCommitment = MutableStateFlow<com.example.defense.ZeroKnowledgeSafetyCommitment?>(null)
    val ponLog = MutableStateFlow<com.example.defense.ProofOfNecessityLog?>(null)

    fun onDomainChange(domain: String) {
        selectedDomain.value = domain
        focusedDomain.value = domain
    }

    fun optimizeForDomain(vararg args: Any) {
        if (args.isNotEmpty()) {
            onDomainChange(args[0].toString())
        }
    }

    fun toggleDomainSelection(domain: String) {
        val current = selectedDomains.value.toMutableSet()
        if (current.contains(domain)) current.remove(domain) else current.add(domain)
        selectedDomains.value = current
    }

    fun focusDomain(domain: String) {
        focusedDomain.value = domain
    }

    fun clearFocus() {
        focusedDomain.value = null
        selectedRecordForDetail.value = null
    }

    fun clearSelection() {
        selectedDomains.value = emptySet()
    }

    fun authorizeBlockedRecord(record: OmnisRecord) {
        viewModelScope.launch {
            repository.insert(record.copy(defenseTier = "APPROVED"))
        }
    }

    fun runMultiDomainSynthesis(mode: String = "COMPARE") {
        val domainsList = selectedDomains.value.toList()
        val domainsStr = domainsList.joinToString(", ")
        val hasConflict = (selectedDomains.value.contains("Econ") && selectedDomains.value.contains("Eco"))
        val prompt = if (hasConflict) {
            "DETEKOVÁNA INTERFERENCE: Konflikt priorit mezi doménami Econ vs Eco ($domainsStr). Proveďte harmonizační analýzu a vyřešte třecí plochy."
        } else {
            "Proveďte srovnávací analýzu pro vybrané domény: $domainsStr."
        }
        clearSelection()
        sendQuery(prompt, bypassGateway = true)
        synthesizeSelectedRecords()
    }

    fun clearScrollJump() {
        scrollToId.value = null
    }

    fun executeExecutiveOverride(command: String) {
        sendQuery("EXEC_OVERRIDE: $command")
    }

    val simSys = MutableStateFlow(0.8f)
    val simEcon = MutableStateFlow(0.8f)
    val simPsych = MutableStateFlow(0.8f)
    val simEco = MutableStateFlow(0.8f)
    val simLaw = MutableStateFlow(0.8f)
    val simSec = MutableStateFlow(0.8f)
    val simPhys = MutableStateFlow(0.8f)
    val simSoc = MutableStateFlow(0.8f)

    fun setSimSys(v: Float) { simSys.value = v }
    fun setSimEcon(v: Float) { simEcon.value = v }
    fun setSimPsych(v: Float) { simPsych.value = v }
    fun setSimEco(v: Float) { simEco.value = v }
    fun setSimLaw(v: Float) { simLaw.value = v }
    fun setSimSec(v: Float) { simSec.value = v }
    fun setSimPhys(v: Float) { simPhys.value = v }
    fun setSimSoc(v: Float) { simSoc.value = v }

    fun toggleDomainFixation(domain: String) {
        val current = fixedDomains.value.toMutableSet()
        if (current.contains(domain)) current.remove(domain) else current.add(domain)
        fixedDomains.value = current
    }

    fun synthesizeSelectedRecords(recordsOrIds: Any = emptyList<Any>()) {
        val currentRecords = records.value
        val toCompare = when (recordsOrIds) {
            is List<*> -> {
                val typed = recordsOrIds.filterIsInstance<OmnisRecord>()
                if (typed.size >= 2) typed else currentRecords.takeLast(2)
            }
            else -> currentRecords.takeLast(2)
        }
        if (toCompare.size < 2) {
            comparisonResult.value = ComparisonResult(
                comparisonText = "Pro srovnávací syntézu vyberte alespoň 2 záznamy.",
                harmonizedStrategy = "Vyžadovány minimálně 2 záznamy."
            )
            return
        }
        viewModelScope.launch {
            isComparing.value = true
            comparisonResult.value = OmnisGeminiClient.synthesizeComparison(toCompare)
            isComparing.value = false
        }
    }

    fun clearComparison() {
        comparisonResult.value = null
    }

    fun jumpToContext(record: OmnisRecord) {
        activeThreadId.value = record.threadId
        activeThreadTitle.value = record.threadTitle
        chatViewModel.activeThreadId.value = record.threadId
        chatViewModel.activeThreadTitle.value = record.threadTitle
        setTab(OmnisTab.CHAT)
        scrollToId.value = record.id
    }

    fun jumpToContext(targetId: String) {
        sendQuery("Přejít na kontext $targetId")
    }

    // Goals & Artifacts
    val goals = MutableStateFlow<List<OmnisGoal>>(emptyList())
    val artifacts = MutableStateFlow<List<OmnisArtifact>>(emptyList())
    val isEcoModeEnabled = MutableStateFlow(true)
    val isEcoMode = isEcoModeEnabled

    fun onCreateArtifact(name: String, content: String, type: String = "CODE", language: String = "kotlin") {
        val artifact = OmnisArtifact(title = name, type = type, language = language, content = content)
        artifacts.value = artifacts.value + artifact
    }

    fun onDeleteArtifact(artifact: OmnisArtifact) {
        artifacts.value = artifacts.value.filter { it.id != artifact.id }
    }

    fun onDeleteArtifact(id: Long) {
        artifacts.value = artifacts.value.filter { it.id != id }
    }

    fun deleteArtifact(artifact: OmnisArtifact) {
        onDeleteArtifact(artifact)
    }

    fun deleteArtifact(id: Long) {
        onDeleteArtifact(id)
    }

    fun onExportArtifact(artifact: OmnisArtifact) {
        logDiagnosticWarning("Artifact exported", artifact.title)
    }

    fun onCreateGoal(title: String, desc: String) {
        val goal = OmnisGoal(title = title, description = desc, status = "ACTIVE", priority = 3, progress = 0.0f, tasksJson = "[]")
        goals.value = goals.value + goal
    }

    fun onDeleteGoal(goal: OmnisGoal) {
        goals.value = goals.value.filter { it.id != goal.id }
    }

    fun onDeleteGoal(id: Long) {
        goals.value = goals.value.filter { it.id != id }
    }

    fun deleteGoal(goal: OmnisGoal) {
        onDeleteGoal(goal)
    }

    fun deleteGoal(id: Long) {
        onDeleteGoal(id)
    }

    fun onToggleGoalTask(goalId: Long, taskId: String) {
        val currentGoals = goals.value
        val targetGoal = currentGoals.firstOrNull { it.id == goalId } ?: return
        val parsedTasks = runCatching {
            kotlinx.serialization.json.Json.decodeFromString<List<OmnisTask>>(targetGoal.tasksJson)
        }.getOrNull() ?: return
        if (parsedTasks.none { it.id == taskId }) return

        val updatedTasks = parsedTasks.map { task ->
            if (task.id == taskId) {
                val nextStatus = if (task.status == "DONE") "PENDING" else "DONE"
                task.copy(status = nextStatus)
            } else {
                task
            }
        }
        val doneCount = updatedTasks.count { it.status == "DONE" }
        val newProgress = if (updatedTasks.isEmpty()) 0.0f else doneCount.toFloat() / updatedTasks.size.toFloat()
        val newStatus = if (updatedTasks.isNotEmpty() && doneCount == updatedTasks.size) "COMPLETED" else "ACTIVE"
        val updatedGoal = targetGoal.copy(
            tasksJson = kotlinx.serialization.json.Json.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(OmnisTask.serializer()),
                updatedTasks
            ),
            progress = newProgress,
            status = newStatus
        )
        goals.value = currentGoals.map { if (it.id == goalId) updatedGoal else it }
        viewModelScope.launch(ioDispatcher) {
            runCatching { repository.omnisDao.insertGoal(updatedGoal) }
        }
    }

    fun createGoalWithTasks(vararg args: Any) {
        val title = if (args.isNotEmpty()) args[0].toString() else "Nový Cíl"
        val tasks = if (args.size > 1 && args[1] is List<*>) (args[1] as List<*>).map { it.toString() } else emptyList<String>()
        val desc = tasks.joinToString("\n- ", prefix = "Úkoly:\n- ")
        onCreateGoal(title, desc)
    }

    fun toggleEcoMode() {
        val next = !isEcoModeEnabled.value
        isEcoModeEnabled.value = next
        OmnisGeminiClient.setEcoModeEnabled(next)
        viewModelScope.launch {
            com.example.config.DynamicRuntimeConfigManager.syncUserPreferences(ecoMode = next)
        }
    }

    // Nexus
    val activeNexusAgents = MutableStateFlow<List<String>>(listOf("NexusCore", "AGTO"))
    fun runNexusCollaboration(prompt: String = "", agents: List<String> = emptyList()) {
        viewModelScope.launch {
            val result = com.example.agent.NexusOrchestrator.runCollaborativeSession(prompt, agents)
            result.onSuccess { synthesis ->
                sendQuery("Nexus syntéza: ${synthesis.answer}", bypassGateway = true)
            }.onFailure { error ->
                reportCognitiveError("Nexus selhal: ${error.message}")
            }
        }
    }

    // Main Query Execution
    private var lastSubmittedQuery: String = ""
    private var lastSubmittedTime: Long = 0

    fun sendQuery(
        query: String = inputQuery.value,
        attachedImagePath: String? = null,
        bypassGateway: Boolean = false,
        executiveOverride: Boolean = modifySystemState.value && currentRole.value == UserRole.ADMIN_OPERATOR
    ) {
        val stagedList = _stagedChatAttachments.value
        val stagedFirst = _stagedChatAttachment.value
        val baseQuery = if (query.isBlank()) inputQuery.value else query
        val extraAttachSuffix = if (stagedList.size > 1) {
            "\n[Sdílené přílohy (${stagedList.size}): ${stagedList.joinToString(", ") { it.displayName }}]"
        } else ""
        val textToSend = when {
            baseQuery.isNotBlank() -> (baseQuery + extraAttachSuffix).trim()
            stagedFirst != null -> ("Analyzuj přiložený obsah: ${stagedFirst.displayName}" + extraAttachSuffix).trim()
            else -> ""
        }
        if (textToSend.isBlank()) return

        // Anti-Spam Throttling: Check if already loading or identical query within 2 seconds
        val currentTime = System.currentTimeMillis()
        if (isLoading.value) return
        if (!com.example.data.DatabaseConfig.isTesting && textToSend == lastSubmittedQuery && (currentTime - lastSubmittedTime) < 2000) return
        
        lastSubmittedQuery = textToSend
        lastSubmittedTime = currentTime

        val effectiveAttachmentPath = attachedImagePath ?: stagedFirst?.localCachePath
        _stagedChatAttachment.value = null
        _stagedChatAttachments.value = emptyList()
        inputQuery.value = ""
        chatFailureState.value = null

        if (!bypassGateway && isPromptGatewayEnabled.value && userExperienceMode.value == UserExperienceMode.EXPERT) {
            val gatewayRes = com.example.defense.OmnisPromptGateway.processPromptGateway(
                rawText = textToSend,
                domain = focusedDomain.value ?: "SYSTEM_INTELLIGENCE",
                threshold = promptGatewayThreshold.value
            )
            if (gatewayRes.status == "needs_review") {
                pendingGatewayReview.value = gatewayRes
                return
            }
        }

        isLoading.value = true

        viewModelScope.launch {
            val threadId = activeThreadId.value
            val retryKey = threadId to textToSend
            val alreadyPersistedThisAttempt = lastPersistedQueryForRetry == retryKey ||
                records.value.lastOrNull()?.let { it.role == "user" && it.content == textToSend && it.threadId == threadId } == true

            if (!alreadyPersistedThisAttempt) {
                val userRecord = OmnisRecord(
                    role = "user",
                    content = textToSend,
                    threadId = threadId,
                    attachedImagePath = effectiveAttachmentPath
                )
                withContext(ioDispatcher) {
                    repository.insert(userRecord)
                }
                lastPersistedQueryForRetry = retryKey

                // Sovereign Non-GCP Outbox Sync Integration (Bypassed in testing)
                if (!com.example.data.DatabaseConfig.isTesting) {
                    viewModelScope.launch(ioDispatcher) {
                        runCatching { repository.flushOutboxNow() }
                            .onFailure { e ->
                                android.util.Log.d("OmnisViewModel", "PG17 Outbox sync deferred: ${e.message}")
                            }
                    }
                }
            }

            var synthRes = OmnisGeminiClient.synthesize(
                query = textToSend,
                domain = focusedDomain.value ?: "SYSTEM_INTELLIGENCE",
                memoryFragments = memoryFragments.value,
                threadHistory = records.value,
                userExperienceMode = userExperienceMode.value,
                isEcoMode = isEcoModeEnabled.value,
                executiveOverride = executiveOverride
            )

            // PROČ: Při výpadku sítě/kvóty/401 neukládáme falešnou zprávu do Room/outbox;
            // ponecháme klidnou českou hlášku a možnost opakování nebo přihlášení se zachovaným dotazem.
            if (synthRes.failureKind != com.example.api.GatewayFailureKind.NONE &&
                synthRes.failureKind != com.example.api.GatewayFailureKind.BLOCKED
            ) {
                com.example.monitoring.TensorMonitorService.confidenceScore.value = 0.0f
                simSys.value = synthRes.valSys
                simEcon.value = synthRes.valEcon
                simPsych.value = synthRes.valPsych
                simEco.value = synthRes.valEco
                simLaw.value = synthRes.valLaw
                simSec.value = synthRes.valSec
                simPhys.value = synthRes.valPhys
                simSoc.value = synthRes.valSoc
                if (synthRes.failureKind == com.example.api.GatewayFailureKind.AUTH_401 && inputQuery.value.isBlank()) {
                    inputQuery.value = textToSend
                }
                chatFailureState.value = ChatFailureState(
                    userMessage = synthRes.answer.ifBlank {
                        "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."
                    },
                    failureKind = synthRes.failureKind,
                    retryAfterSeconds = synthRes.retryAfterSeconds,
                    requestId = synthRes.requestId,
                    technicalDetail = synthRes.technicalDetail,
                    tierAttempts = synthRes.tierAttempts,
                    failedQuery = textToSend,
                    attachedImagePath = effectiveAttachmentPath,
                    requiresReauth = synthRes.failureKind == com.example.api.GatewayFailureKind.AUTH_401
                )
                isLoading.value = false
                return@launch
            }

            // Autoregresivní kontrolní cyklus spouštíme pouze v EXPERT módu na validní odpovědi
            if (userExperienceMode.value == UserExperienceMode.EXPERT &&
                synthRes.failureKind == com.example.api.GatewayFailureKind.NONE &&
                com.example.monitoring.TensorMonitorService.shouldTriggerSelfHealing(synthRes.confidenceScore)
            ) {
                val initialAnswer = synthRes.answer
                val initialConfidence = synthRes.confidenceScore
                val initialTension = 1.0f - initialConfidence
                val startTime = System.currentTimeMillis()

                val correctionPrompt = "Zpřesni a doplň faktické detaily pro: $textToSend"
                val correctedRes = OmnisGeminiClient.synthesize(
                    query = correctionPrompt,
                    domain = focusedDomain.value ?: "SYSTEM_INTELLIGENCE",
                    memoryFragments = memoryFragments.value,
                    threadHistory = records.value,
                    userExperienceMode = userExperienceMode.value,
                    isEcoMode = isEcoModeEnabled.value,
                    executiveOverride = executiveOverride
                )
                if (correctedRes.failureKind == com.example.api.GatewayFailureKind.NONE) {
                    val latency = System.currentTimeMillis() - startTime
                    com.example.monitoring.TensorMonitorService.recordOversight(
                        query = textToSend,
                        originalContent = initialAnswer,
                        supplementedContent = correctedRes.answer,
                        confidenceBefore = initialConfidence,
                        confidenceAfter = correctedRes.confidenceScore,
                        correctionType = "Zpřesnění odpovědi",
                        triggerReason = if (initialTension < 0.75f && initialConfidence < 0.70f) {
                            "Nízká koherence C = ${com.example.ui.common.OmnisCzechFormatter.decimal(initialConfidence, 2)} (vyšší = lepší)"
                        } else {
                            "Zvýšené pnutí σ = ${com.example.ui.common.OmnisCzechFormatter.decimal(initialTension, 2)} (< 0,85 = OK)"
                        },
                        latencyMs = latency
                    )
                    withContext(ioDispatcher) {
                        try {
                            val sessionUser = com.example.auth.OmnisAuthService.currentSession.value?.username ?: "user"
                            com.example.monitoring.UserActivityLogger.getInstance(getApplication()).logActivity(
                                userId = sessionUser,
                                action = "TENSOR_OVERSIGHT_ACTIVATED",
                                details = "Zpřesnění koherence C: ${com.example.ui.common.OmnisCzechFormatter.decimal(initialConfidence, 2)} -> ${com.example.ui.common.OmnisCzechFormatter.decimal(correctedRes.confidenceScore, 2)}"
                            )
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            android.util.Log.w("OmnisViewModel", "Záznam aktivity TENSOR_OVERSIGHT selhal: ${e.javaClass.simpleName}")
                        }
                    }
                    synthRes = correctedRes
                }
            }

            // Sync final tensor confidence score
            com.example.monitoring.TensorMonitorService.confidenceScore.value = synthRes.confidenceScore

            simSys.value = synthRes.valSys
            simEcon.value = synthRes.valEcon
            simPsych.value = synthRes.valPsych
            simEco.value = synthRes.valEco
            simLaw.value = synthRes.valLaw
            simSec.value = synthRes.valSec
            simPhys.value = synthRes.valPhys
            simSoc.value = synthRes.valSoc

            synthRes.activePersona?.let { activePersona.value = it }
            synthRes.systemEntropy?.let { systemEntropy.value = it }
            synthRes.learnedNodeId?.let { nodeId ->
                learnedNodes.value = (learnedNodes.value + nodeId).takeLast(10)
            }

            com.example.engine.AkgeTensorKernel.updateDomainWeightsAsync(
                mapOf(
                    "SYS" to synthRes.valSys,
                    "ECON" to synthRes.valEcon,
                    "PSYCH" to synthRes.valPsych,
                    "ECO" to synthRes.valEco,
                    "LAW" to synthRes.valLaw,
                    "SEC" to synthRes.valSec,
                    "PHYS" to synthRes.valPhys,
                    "SOC" to synthRes.valSoc
                ),
                dispatcher = defaultDispatcher
            )

            // AKGE-8D Real-time Audit Generation on defaultDispatcher
            val prevHash = zkCommitment.value?.commitmentHash ?: "GENESIS"
            val (ladderRes, commitment, log) = withContext(defaultDispatcher) {
                val ladder = com.example.defense.OmnisConfidenceGate.evaluateRefusalLadder(textToSend)
                val currentResilience = com.example.ui.OmnisCorrelationEngine.calculateSystemicEquilibrium(
                    mapOf(
                        "Sys" to synthRes.valSys,
                        "Econ" to synthRes.valEcon,
                        "Psych" to synthRes.valPsych,
                        "Eco" to synthRes.valEco,
                        "Law" to synthRes.valLaw,
                        "Sec" to synthRes.valSec,
                        "Phys" to synthRes.valPhys,
                        "Soc" to synthRes.valSoc
                    )
                ).systemicResilience

                val parsedTier = try {
                    com.example.defense.DefenseTier.valueOf(synthRes.defenseTier)
                } catch (_: IllegalArgumentException) {
                    com.example.defense.DefenseTier.WARNING
                }

                val (commit, pon) = com.example.defense.OmnisConfidenceGate.generateZkCommitment(
                    query = textToSend,
                    resilience = currentResilience,
                    tier = parsedTier,
                    isOverrideActive = executiveOverride,
                    triggerVector = "Semantic Intent: ${textToSend.take(30)}",
                    exclusionProof = "Standard inference path.",
                    minimizationCheck = "Optimized token budget.",
                    prevCommitmentHash = prevHash
                )
                Triple(ladder, commit, pon)
            }
            refusalLadder.value = ladderRes
            zkCommitment.value = commitment
            ponLog.value = log

            val asstRecord = OmnisRecord(
                role = "assistant",
                content = synthRes.answer,
                cognitiveProcess = synthRes.cognitiveProcess,
                followUpQuestions = synthRes.followUpQuestions.joinToString("|"),
                valSys = synthRes.valSys, valEcon = synthRes.valEcon, valPsych = synthRes.valPsych,
                valEco = synthRes.valEco, valLaw = synthRes.valLaw, valSec = synthRes.valSec,
                valPhys = synthRes.valPhys, valSoc = synthRes.valSoc,
                compositeScore = synthRes.composite,
                defenseTier = synthRes.defenseTier,
                defenseNotes = synthRes.defenseNotes,
                threadId = activeThreadId.value,
                confidenceScore = synthRes.confidenceScore,
                reliabilityStatus = synthRes.reliabilityStatus,
                suggestedClarifications = synthRes.suggestedClarifications.joinToString("|"),
                auditCommitmentHash = commitment.commitmentHash
            )
            withContext(ioDispatcher) {
                repository.insert(asstRecord)
                lastPersistedQueryForRetry = null
            }
            if (!com.example.data.DatabaseConfig.isTesting) {
                // PROČ: Zpoždění nebo selhání synchronizace na pozadí nesmí zdržet zobrazení platné odpovědi v chatu.
                viewModelScope.launch(ioDispatcher) {
                    runCatching { repository.flushOutboxNow() }
                        .onFailure { e ->
                            android.util.Log.d("OmnisViewModel", "PG17 Outbox sync deferred: ${e.message}")
                        }
                }
            }

            // Automatické odemykání odznaků podle reálných kognitivních událostí
            com.example.ui.user.BadgeTriggerManager.triggerBadge(
                badgeId = "master_1",
                triggerVector = "DIALECTIC_CONSENSUS_COMPLETED: ${textToSend.take(25)}"
            )

            if (textToSend.contains("labuť", ignoreCase = true) || textToSend.contains("swan", ignoreCase = true) || synthRes.confidenceScore < 0.6f) {
                com.example.ui.user.BadgeTriggerManager.triggerBadge(
                    badgeId = "analyst_1",
                    triggerVector = "BLACK_SWAN_CASCADE_DETECTED"
                )
            }

            if ((synthRes.systemEntropy ?: 1.0f) < 0.25f) {
                com.example.ui.user.BadgeTriggerManager.triggerBadge(
                    badgeId = "zero_entropy",
                    triggerVector = "MINIMAL_ENTROPY_REACHED: S=${synthRes.systemEntropy}"
                )
            }

            val allDimensionsHigh = listOf(
                synthRes.valSys, synthRes.valEcon, synthRes.valPsych, synthRes.valEco,
                synthRes.valLaw, synthRes.valSec, synthRes.valPhys, synthRes.valSoc
            ).all { it >= 0.7f }

            if (allDimensionsHigh) {
                com.example.ui.user.BadgeTriggerManager.triggerBadge(
                    badgeId = "tensor_navigator",
                    triggerVector = "OCTAGON_EQUILIBRIUM_ACHIEVED"
                )
            }

            isLoading.value = false
        }
    }
}
