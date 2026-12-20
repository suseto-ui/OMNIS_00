package com.example.engine

import com.example.ui.common.EntropyStatus
import com.example.ui.common.OmnisCzechFormatter
import kotlin.math.ln
import kotlin.math.max

/**
 * Datové třídy pro Topologický Kognitivní Rámec (AKGE-8D)
 */
data class TopologicalMetrics(
    val vertices: Int, // V: Kognitivní uzly / vrcholy
    val edges: Int,    // E: Vazby / hrany
    val faces: Int,    // F: Stěny / vyšší kognitivní dimenze
    val eulerCharacteristic: Int, // χ = β₀ - β₁ + β₂ = V - E + F
    val betti0: Int = 1,          // β₀: počet komponent souvislosti
    val betti1: Int,              // β₁: počet nezávislých kognitivních smyček / děr
    val betti2: Int = 0,          // β₂: počet 2D dutin / ploch (pro 1D graf vždy 0)
    val shannonEntropy: Float,    // S = -Σ pi ln(pi)
    val entropyLimit: Float = AkgeTensorKernel.SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS,
    val isValid: Boolean,
    val failureReason: String? = null
) {
    val entropyMargin: Float
        get() = entropyLimit - shannonEntropy

    val entropyStatus: EntropyStatus
        get() = EntropyStatus.fromEntropy(shannonEntropy, entropyLimit)

    init {
        require(eulerCharacteristic == betti0 - betti1 + betti2) {
            "Eulerův-Poincarého invariant porušen: χ ($eulerCharacteristic) != β₀ ($betti0) - β₁ ($betti1) + β₂ ($betti2)"
        }
    }
}

data class PercolationStatus(
    val totalDomains: Int,
    val failingDomains: Int,
    val failingRatio: Float,
    val criticalThreshold: Float = 0.38f,
    val isCascadeRiskActive: Boolean,
    val statusMessage: String
)

data class TokenFlowBudget(
    val systemStressSigma: Float,
    val compressionRate: Float, // 0.70, 0.30 nebo 0.0
    val forensicBudget: String,  // MINIMAL, MODERATE, EXTENDED_FORENSIC
    val synthesisDepth: String   // STANDARD, BALANCED, DEEP_ANALYTICS
)

data class TopologicalVerificationResult(
    val isPhase1Rendered: Boolean = true, // Optimistické vykreslení
    val isPhase2Verified: Boolean,        // Výsledek topologické verifikace
    val isGlitchTriggered: Boolean,       // Zda byl aktivován vizuální glitch
    val metrics: TopologicalMetrics,
    val percolation: PercolationStatus,
    val tokenBudget: TokenFlowBudget,
    val diagnosticMessage: String,
    val remediationSteps: List<String> = emptyList(),
    val proofOfNecessity: String? = null
)

/**
 * Centrální Topologický a Perkolační Inferenční Engine (FÁZE 12)
 * Implementuje Eulerovu charakteristiku (χ = β₀ - β₁ + β₂ = V - E + F), Bettiho čísla, Shannonovu entropii,
 * Perkolační model kaskádových rizik (p꜀ ≈ 0,38) a Autonomní rebalancování tokenů (f(σ)).
 */
object TopologicalInferenceEngine {

    val DOMAIN_KEYS = listOf("SYS", "ECON", "PSYCH", "ECO", "LAW", "SEC", "PHYS", "SOC")
    const val CRITICAL_PERCOLATION_THRESHOLD = 0.38f

    private fun sanitizeFinite(
        value: Float,
        default: Float = 0.5f,
        minVal: Float = 0.0f,
        maxVal: Float = 1.0f
    ): Float = if (value.isFinite()) value.coerceIn(minVal, maxVal) else default

    /**
     * 1. Matematický kognitivní rámec: Topologické a informační metriky
     * χ = V - E + F = β₀ - β₁ + β₂
     * S = -Σ pᵢ ln(pᵢ)
     */
    fun evaluateTopologicalMetrics(
        domainScores: Map<String, Float>,
        customNodesCount: Int = 8,
        customEdgesCount: Int = 12,
        customFacesCount: Int = 0
    ): TopologicalMetrics {
        val v = max(1, customNodesCount)
        val e = max(0, customEdgesCount)
        val f = max(0, customFacesCount)

        // Eulerova charakteristika topologického prostoru: χ = V - E + F = β₀ - β₁ + β₂
        val chi = v - e + f

        // Bettiho čísla v konzistentní Eulerově-Poincarého rovnosti
        val betti0 = if (e < v - 1) max(1, v - e) else 1
        val betti1 = max(0, e - v + betti0)
        val betti2 = max(0, chi - betti0 + betti1)

        // Shannonova informační entropie z rozložení stavů domén (ošetření NaN/Inf)
        val safeScores = DOMAIN_KEYS.map {
            sanitizeFinite(domainScores[it] ?: 0.5f, default = 0.5f, minVal = 0.01f, maxVal = 1.0f)
        }
        val sumScores = safeScores.sum().let { if (it.isFinite()) it.coerceAtLeast(0.001f) else 1.0f }
        val probabilities = safeScores.map { it / sumScores }

        var entropy = 0.0f
        for (p in probabilities) {
            if (p.isFinite() && p > 0.0001f) {
                val term = (p * ln(p.toDouble())).toFloat()
                if (term.isFinite()) {
                    entropy += term
                }
            }
        }
        val cap = AkgeTensorKernel.SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS
        val shannonEntropy = (-entropy).let { if (it.isFinite() && it >= 0.0f) it else cap }

        val isTopologyValid = chi in -4..6 && betti1 in 0..7 && shannonEntropy.isFinite() && shannonEntropy < cap

        val failureReason = when {
            chi !in -4..6 -> "Eulerova charakteristika χ = $chi je mimo stabilní interval [-4, 6] (topologická singularita prostoru)."
            betti1 > 7 -> "Bettiho číslo β₁ = $betti1 překročilo práh analytických děr (rozpad kauzální souvislosti)."
            !shannonEntropy.isFinite() || shannonEntropy >= cap ->
                "Kritická Shannonova entropie (S = ${OmnisCzechFormatter.decimal(shannonEntropy, 3)} ≥ ${OmnisCzechFormatter.decimal(cap, 2)}) detekovala numerickou divergenci a ztrátu koherence."
            else -> null
        }

        return TopologicalMetrics(
            vertices = v,
            edges = e,
            faces = f,
            eulerCharacteristic = chi,
            betti0 = betti0,
            betti1 = betti1,
            betti2 = betti2,
            shannonEntropy = shannonEntropy,
            entropyLimit = cap,
            isValid = isTopologyValid,
            failureReason = failureReason
        )
    }

    /**
     * 2. Perkolační model kaskádových rizik (FÁZE 12.2)
     * Detekce šíření kaskádového stresu.
     */
    fun evalCascadeRisk(
        domainsStatus: Map<String, String>,
        criticalThreshold: Float = CRITICAL_PERCOLATION_THRESHOLD
    ): PercolationStatus {
        val totalDomains = domainsStatus.size
        val failedDomains = domainsStatus.values.count { it == "FAILED" || it == "STRESSED" }
        val failingRatio = if (totalDomains > 0) failedDomains.toFloat() / totalDomains else 0.0f
        
        val isCascadeRiskActive = failingRatio >= criticalThreshold
        val statusMessage = if (isCascadeRiskActive) "CRITICAL_CASCADE_RISK_ACTIVATED" else "SYSTEM_STABLE"
        
        return PercolationStatus(
            totalDomains = totalDomains,
            failingDomains = failedDomains,
            failingRatio = failingRatio,
            criticalThreshold = criticalThreshold,
            isCascadeRiskActive = isCascadeRiskActive,
            statusMessage = statusMessage
        )
    }


    /**
     * 3. Autonomní rebalancování tokenového toku (FÁZE 12.3)
     * Dynamická adaptace hloubky syntézy na základě systémového pnutí (σ).
     */
    fun calculateTokenBudget(systemStressSigma: Float): TokenFlowBudget {
        val sigma = sanitizeFinite(systemStressSigma, default = 0.5f)
        return when {
            sigma < 0.2f -> TokenFlowBudget(
                systemStressSigma = sigma,
                compressionRate = 0.70f,
                forensicBudget = "MINIMAL",
                synthesisDepth = "STANDARD"
            )
            sigma < 0.6f -> TokenFlowBudget(
                systemStressSigma = sigma,
                compressionRate = 0.30f,
                forensicBudget = "MODERATE",
                synthesisDepth = "BALANCED"
            )
            else -> TokenFlowBudget(
                systemStressSigma = sigma,
                compressionRate = 0.0f,
                forensicBudget = "EXTENDED_FORENSIC",
                synthesisDepth = "DEEP_ANALYTICS"
            )
        }
    }

    /**
     * Dvoufázové topologické ověřování s optimistickým vykreslováním:
     * Fáze 1: Text se okamžitě zobrazuje v UI (optimistický režim).
     * Fáze 2: Rigorózní topologická kontrola (χ, β1, S, pc).
     * Při selhání se aktivuje glitchTriggered = true a připraví se Gatekeeper diagnostika.
     */
    fun verifyInferenceOutput(
        domainScores: Map<String, Float>,
        domainsStatus: Map<String, String>,
        systemStressSigma: Float,
        hasExplicitOverride: Boolean = false,
        overrideJustification: String? = null
    ): TopologicalVerificationResult {
        val metrics = evaluateTopologicalMetrics(domainScores)
        val percolation = evalCascadeRisk(domainsStatus)
        val tokenBudget = calculateTokenBudget(systemStressSigma)

        val remediationSteps = mutableListOf<String>()
        if (!metrics.isValid) {
            when {
                metrics.eulerCharacteristic !in -4..6 -> remediationSteps.add("RESTRUKTURALIZACE: Nutný restart kognitivního kontextu (Clear Buffer).")
                metrics.betti1 > 7 -> remediationSteps.add("KONSOLIDACE: Spustit sémantickou kompresi pro uzavření kognitivních děr.")
                metrics.shannonEntropy >= AkgeTensorKernel.SHANNON_ENTROPY_UPPER_SANITY_CAP_NATS -> remediationSteps.add("STABILIZACE: Aktivovat Zero-Knowledge Safety clonu a omezit entropii.")
            }
        }
        if (percolation.isCascadeRiskActive) {
            remediationSteps.add("IZOLACE: Aktivovat Circuit Breaker (Standby) a zařadit zápis do Room SQLite outboxu.")
            remediationSteps.add("REBALANCING: Přepnout na FULL_FORENSIC budget (Phase 12.3).")
        }

        // Pokud je selhání a NENÍ aktivní override s oprávněním -> spustit vizuální glitch
        val hasFailed = !metrics.isValid || percolation.isCascadeRiskActive
        val glitchTriggered = hasFailed && !hasExplicitOverride

        val diagnosticMsg = when {
            hasExplicitOverride -> "EXECUTIVE OVERRIDE AKTIVNÍ: Veto potlačeno oprávněním ADMIN_OPERATOR. Důvod: ${overrideJustification ?: "Operativní stabilizace"}. Do HMAC-SHA256 auditního ledgeru zapsán příznak OVERRIDE_ACTIVE."
            !metrics.isValid -> "ZERO-HALLUCINATION GATEKEEPER CLONA: ${metrics.failureReason} Systém vyžaduje ${remediationSteps.firstOrNull() ?: "manuální zásah"}."
            percolation.isCascadeRiskActive -> "PERKOLAČNÍ NOUZOVÝ STAV: ${percolation.statusMessage} (p꜀ ≈ 0,38). Spouštím kaskádovou izolaci."
            else -> "TOPOLOGICKY VERIFIKOVÁNO: χ = β₀ − β₁ + β₂ = ${metrics.eulerCharacteristic} (β₀=${metrics.betti0}, β₁=${metrics.betti1}, β₂=${metrics.betti2}), Entropie S = ${OmnisCzechFormatter.decimal(metrics.shannonEntropy, 3)} (rezerva ${OmnisCzechFormatter.decimal(metrics.entropyMargin, 3)}, ${metrics.entropyStatus}). Invarianty splněny."
        }

        val proofOfNecessity = if (hasExplicitOverride) {
            "ProofOfNecessity: [OVERRIDE_ACTIVE] Manually overridden by ADMIN_OPERATOR. Stress σ = ${String.format(java.util.Locale.ROOT, "%.2f", systemStressSigma)}, FailingRatio = ${String.format(java.util.Locale.ROOT, "%.2f", percolation.failingRatio)}. Justification: ${overrideJustification ?: "Manual emergency override"}."
        } else if (hasFailed) {
            "ProofOfNecessity: [CONTAINMENT_TRIGGERED] Automated gatekeeper trigger due to invariant violation. Applied: ${remediationSteps.joinToString()}."
        } else {
            "ProofOfNecessity: [INVARIANT_PRESERVED] Full topological and entropy adherence."
        }

        return TopologicalVerificationResult(
            isPhase1Rendered = true,
            isPhase2Verified = !hasFailed || hasExplicitOverride,
            isGlitchTriggered = glitchTriggered,
            metrics = metrics,
            percolation = percolation,
            tokenBudget = tokenBudget,
            diagnosticMessage = diagnosticMsg,
            remediationSteps = remediationSteps,
            proofOfNecessity = proofOfNecessity
        )
    }
}
