package com.example.monitoring

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Služba pro monitorování tenzorové konfidence výstupů AI
 * a správa historie autoregresivních dohledů (Tenzorový dohled).
 */
object TensorMonitorService {
    // Koherence výstupu C (vyšší = lepší, rozsah 0.0 - 1.0)
    val confidenceScore: MutableState<Float> = mutableStateOf(1.0f)

    // Systémové pnutí σ (nižší = stabilnější, G5 invariant: 0.0 <= σ < 0.85)
    val stressTensorSigma: MutableState<Float> = mutableStateOf(0.0f)

    // Alias zachovaný pro zpětnou kompatibilitu
    val cognitiveTension: Float get() = stressTensorSigma.value

    private val _oversightLogs = MutableStateFlow<List<TensorOversightLog>>(createInitialDemoLogs())
    val oversightLogs: StateFlow<List<TensorOversightLog>> = _oversightLogs.asStateFlow()

    /**
     * Vyhodnotí, zda je nutná samo-oprava (autoregresivní kontrolní cyklus).
     * Pravidlo parity: spouští se při koherenci C < 0,30 NEBO systémovém pnutí σ ≥ 0,75.
     */
    @JvmOverloads
    fun shouldTriggerSelfHealing(
        score: Float,
        stressSigma: Float = 1.0f - (if (score.isFinite()) score.coerceIn(0.0f, 1.0f) else 0.5f)
    ): Boolean {
        val safeCoherence = if (score.isFinite()) score.coerceIn(0.0f, 1.0f) else 0.5f
        val safeSigma = if (stressSigma.isFinite()) stressSigma.coerceIn(0.0f, 1.0f) else 0.5f
        confidenceScore.value = safeCoherence
        stressTensorSigma.value = safeSigma
        return safeCoherence < 0.30f || safeSigma >= 0.75f
    }

    /**
     * Zaznamená událost tenzorového dohledu do auditní historie.
     */
    fun recordOversight(
        query: String,
        originalContent: String,
        supplementedContent: String,
        confidenceBefore: Float,
        confidenceAfter: Float,
        correctionType: String = "Doplnění chybějících dat",
        triggerReason: String = "Koherence C < 0,30 nebo pnutí σ ≥ 0,75",
        latencyMs: Long = 420L
    ): TensorOversightLog {
        val safeBefore = if (confidenceBefore.isFinite()) confidenceBefore.coerceIn(0.0f, 1.0f) else 0.5f
        val safeAfter = if (confidenceAfter.isFinite()) confidenceAfter.coerceIn(0.0f, 1.0f) else 0.5f
        val sigmaBefore = 1.0f - safeBefore
        val sigmaAfter = 1.0f - safeAfter
        val entry = TensorOversightLog(
            query = query,
            originalContent = originalContent,
            supplementedContent = supplementedContent,
            confidenceBefore = safeBefore,
            confidenceAfter = safeAfter,
            tensionBefore = sigmaBefore,
            tensionAfter = sigmaAfter,
            correctionType = correctionType,
            triggerReason = triggerReason,
            executionLatencyMs = latencyMs
        )
        _oversightLogs.value = listOf(entry) + _oversightLogs.value
        confidenceScore.value = safeAfter
        stressTensorSigma.value = sigmaAfter
        return entry
    }

    /**
     * Vyčistí historii dohledů.
     */
    fun clearLogs() {
        _oversightLogs.value = emptyList()
    }

    private fun createInitialDemoLogs(): List<TensorOversightLog> {
        val now = System.currentTimeMillis()
        return listOf(
            TensorOversightLog(
                id = "ovs_demo_1",
                timestamp = now - 180000L,
                query = "Recyklace vzácných zemin a proces hydrometalurgie",
                originalContent = "Hydrometalurgie využívá kyselé loužení pro extrakci kovů z e-waste.",
                supplementedContent = "Hydrometalurgický cyklus provádí selektivní loužení pomocí 2M H2SO4 s přídavkem H2O2 při 65 °C. Následuje kapalinová extrakce organickými fosfáty (D2EHPA) pro selektivní separaci Nd, Dy a Pr s výtěžností 94,8 %.",
                confidenceBefore = 0.24f,
                confidenceAfter = 0.94f,
                tensionBefore = 0.76f,
                tensionAfter = 0.06f,
                correctionType = "Technické zpřesnění a chemická kinetika",
                triggerReason = "Koherence C < 0,30 nebo pnutí σ ≥ 0,75 (detekována povrchní generalizace)",
                executionLatencyMs = 620L
            ),
            TensorOversightLog(
                id = "ovs_demo_2",
                timestamp = now - 720000L,
                query = "Ověření statutární odpovědnosti dle NIS2",
                originalContent = "NIS2 vyžaduje zabezpečení sítě a hlášení incidentů.",
                supplementedContent = "Dle čl. 20 a 21 odst. 2 směrnice NIS2 odpovídá statutární orgán osobně za schválení a dohled nad řízením kybernetických rizik. Sankce dosahují až 10 mil. EUR nebo 2 % celosvětového obratu s možností dočasného zákazu výkonu řídící funkce.",
                confidenceBefore = 0.22f,
                confidenceAfter = 0.96f,
                tensionBefore = 0.78f,
                tensionAfter = 0.04f,
                correctionType = "Doplnění právních citací a paragrafů",
                triggerReason = "Koherence C < 0,30 nebo pnutí σ ≥ 0,75 (absence právních kotev)",
                executionLatencyMs = 540L
            )
        )
    }
}
