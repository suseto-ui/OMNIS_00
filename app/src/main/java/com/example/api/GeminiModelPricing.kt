package com.example.api

import com.example.ui.common.BillingTier
import com.example.ui.common.OmnisCzechFormatter

/**
 * Ceník a kalkulátor nákladů pro modely Gemini a kompatibilní proxy modely (v USD za 1M tokenů).
 * Rozlišuje odhadovanou hodnotu tokenů od skutečně účtované částky (Free Tier = 0,00 USD)
 * a uvádí zdroj i datum referenčního kurzu USD/CZK.
 */
data class ModelPricingSpec(
    val modelName: String,
    val inputCostPerMillionUsd: Double,
    val outputCostPerMillionUsd: Double,
    val cachedInputCostPerMillionUsd: Double? = null
) {
    fun calculateCostUsd(inputTokens: Long, outputTokens: Long): Double {
        val inputCost = (inputTokens.toDouble() / 1_000_000.0) * inputCostPerMillionUsd
        val outputCost = (outputTokens.toDouble() / 1_000_000.0) * outputCostPerMillionUsd
        return inputCost + outputCost
    }
}

object GeminiModelPricing {

    // Referenční převodní kurz CZK / USD pro lokální zobrazení
    const val CZK_PER_USD = 23.50
    const val FX_SOURCE_LABEL = "ČNB referenční kurz"
    const val FX_UPDATED_AT = "2026-12-22"
    const val GEMINI_38_FLASH_PRICE_DOUBLING_DATE = "2027-01-01"
    const val ECO_BASELINE_MODEL = "gemini-3.8-flash"

    // Ceny v USD za 1M tokenů (vstup / výstup / cached vstup).
    // U `gemini-3.8-flash` platí do 31.12.2026 sazba $0.75/$3.75; od 1.1.2027 se zdvojnásobuje na $1.50/$7.50 (cached $0.15) — používáme konzervativní horní sazbu.
    private val PRICING_MAP = mapOf(
        "gemini-3.5-flash-lite" to ModelPricingSpec("gemini-3.5-flash-lite", 0.10, 0.40, null),
        "gemini-3.8-flash" to ModelPricingSpec("gemini-3.8-flash", 1.50, 7.50, 0.15),
        "llama-3.3-70b-versatile" to ModelPricingSpec("llama-3.3-70b-versatile", 0.59, 0.79, null),
        "openrouter/free" to ModelPricingSpec("openrouter/free", 0.0, 0.0, null)
    )

    private val DEFAULT_PRICING = ModelPricingSpec("gemini-3.5-flash-lite-default", 0.10, 0.40, null)

    fun getPricing(modelName: String): ModelPricingSpec {
        return PRICING_MAP[modelName] ?: PRICING_MAP.entries.firstOrNull { modelName.contains(it.key) }?.value ?: DEFAULT_PRICING
    }

    fun calculatePromptCostUsd(modelName: String, inputTokens: Long, outputTokens: Long): Double {
        val spec = getPricing(modelName)
        return spec.calculateCostUsd(inputTokens, outputTokens)
    }

    fun calculateEcoBaselineUsd(inputTokens: Long, outputTokens: Long): Double {
        val baselineSpec = getPricing(ECO_BASELINE_MODEL)
        return baselineSpec.calculateCostUsd(inputTokens * 6L, outputTokens * 3L)
    }

    fun calculateEcoModeSavingsUsd(modelName: String, inputTokens: Long, outputTokens: Long): Double {
        val nonEcoCost = calculateEcoBaselineUsd(inputTokens, outputTokens)
        val ecoCost = getPricing(modelName).calculateCostUsd(inputTokens, outputTokens)
        return (nonEcoCost - ecoCost).coerceAtLeast(0.0)
    }

    fun resolveBillingTier(modelName: String): BillingTier {
        return if (
            modelName == "openrouter/free" ||
            modelName.contains("flash-lite", ignoreCase = true)
        ) {
            BillingTier.FREE_TIER
        } else {
            BillingTier.PAID_TIER
        }
    }

    fun formatUsd(amountUsd: Double): String {
        val decimals = if (amountUsd > 0.0 && amountUsd < 0.0001) 6 else 4
        return "${OmnisCzechFormatter.decimal(amountUsd, decimals)} USD"
    }

    fun formatCzk(amountUsd: Double): String {
        val czk = amountUsd * CZK_PER_USD
        val decimals = if (czk > 0.0 && czk < 0.01) 4 else 2
        return "${OmnisCzechFormatter.decimal(czk, decimals)} Kč"
    }
}
