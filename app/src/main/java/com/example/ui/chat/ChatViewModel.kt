package com.example.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.OmnisRecord
import com.example.data.OmnisRepository
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class ChatViewModel(private val repository: OmnisRepository) : ViewModel() {
    val inputQuery = MutableStateFlow("")
    val isLoading = MutableStateFlow(false)
    val ocrValidationState = MutableStateFlow<com.example.ui.OmnisViewModel.OcrValidationState?>(null)
    val isOcrLoading = MutableStateFlow(false)
    val activeThreadId = MutableStateFlow("thread_main")
    
    @kotlinx.coroutines.ExperimentalCoroutinesApi
    val records = activeThreadId.flatMapLatest { threadId: String ->
        repository.getMessagesForThread(threadId)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList<com.example.data.OmnisRecord>())

    val activeThreadTitle = MutableStateFlow("Hlavní Vlákno")
    val lastError = MutableStateFlow<String?>(null)
    private var lastPersistedQueryForRetry: Pair<String, String>? = null

    fun onQueryChange(query: String) {
        inputQuery.value = query
    }

    fun sendQuery(query: String) {
        val textToSend = query.ifBlank { inputQuery.value }.trim()
        if (textToSend.isBlank()) return

        viewModelScope.launch {
            isLoading.value = true
            lastError.value = null
            inputQuery.value = ""

            val threadId = activeThreadId.value
            val retryKey = threadId to textToSend
            val alreadyPersisted = lastPersistedQueryForRetry == retryKey ||
                records.value.lastOrNull()?.let { it.role == "user" && it.content == textToSend && it.threadId == threadId } == true

            // 1. Uložení dotazu uživatele (bez duplicity při opakování neúspěšného pokusu)
            if (!alreadyPersisted) {
                val userRecord = com.example.data.OmnisRecord(
                    role = "user",
                    content = textToSend,
                    threadId = threadId
                )
                repository.insert(userRecord)
                lastPersistedQueryForRetry = retryKey
            }

            // 2. Volání AI služby přes Sovereign Backend kaskádu s přímým přirozeným dotazem
            val result = com.example.api.OmnisGeminiClient.generateCascadeText(
                prompt = textToSend,
                useLite = com.example.api.OmnisGeminiClient.isEcoModeEnabled.value
            )

            result.onSuccess { rawResponseText ->
                val cleanText = rawResponseText.trim()
                if (cleanText.isBlank()) {
                    // PROČ: Prázdná odpověď poskytovatele se nesmí uložit jako prázdná bublina v historii.
                    inputQuery.value = textToSend
                    lastError.value = "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."
                    isLoading.value = false
                    return@launch
                }

                val kernelState = com.example.engine.AkgeTensorKernel.kernelState.value
                val outputVerdict = com.example.gateway.RefusalLadderEngine.evaluateOutput(
                    query = textToSend,
                    outputText = cleanText,
                    outputDomainScores = kernelState.domainWeights,
                    currentSigma = kernelState.systemStressSigma,
                    strictTensorGates = false
                )

                val verifiedContent = if (outputVerdict.isApproved) {
                    cleanText
                } else {
                    val gate = outputVerdict.refusingGate
                    com.example.telemetry.TelemetryEngine.log(
                        type = "SECURITY",
                        component = "OUTPUT_REFUSAL_LADDER",
                        message = "Výstup v ChatViewModel zablokován na bráně ${gate?.gateId?.code}: ${gate?.reason}"
                    )
                    "Tento požadavek nebylo možné z bezpečnostních důvodů dokončit."
                }

                val evalScore = com.example.engine.UnifiedResponseEvaluator.evaluateResponse(
                    query = textToSend,
                    response = verifiedContent
                )

                val assistantRecord = com.example.data.OmnisRecord(
                    role = "assistant",
                    content = verifiedContent,
                    threadId = threadId,
                    defenseTier = if (outputVerdict.isApproved) "APPROVED" else "REFUSED_OUTPUT_${outputVerdict.refusingGate?.gateId?.code ?: "G6"}",
                    cognitiveProcess = "Cascade inference response",
                    valSys = kernelState.domainWeights["SYS"] ?: 0.5f,
                    valSec = kernelState.domainWeights["SEC"] ?: 0.5f,
                    confidenceScore = if (outputVerdict.isApproved) 0.90f else 0.25f,
                    reliabilityStatus = if (outputVerdict.isApproved) evalScore.qualityTier else "REFUSED",
                    qOmnisIndex = evalScore.unifiedQualityIndex,
                    qualityTier = evalScore.qualityTier
                )
                repository.insert(assistantRecord)
                lastPersistedQueryForRetry = null
            }.onFailure { error ->
                // PROČ: Při selhání všech cloudových poskytovatelů nikdy nevkládáme falešnou odpověď AI.
                com.example.telemetry.TelemetryEngine.log(
                    type = "WARNING",
                    component = "CIRCUIT_BREAKER",
                    message = "ChatViewModel cloud cascade selhala: ${error.message ?: "Provider unreachable"}"
                )
                inputQuery.value = textToSend
                lastError.value = "Služba je momentálně dočasně nedostupná. Zkuste to prosím za chvíli znovu."
            }

            isLoading.value = false
        }
    }
}
