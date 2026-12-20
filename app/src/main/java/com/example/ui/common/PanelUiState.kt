package com.example.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.util.Locale

enum class CircuitBreakerState {
    CLOSED,
    HALF_OPEN,
    OPEN
}

enum class VaultProvider {
    GEMINI,
    GROQ,
    OPENROUTER,
    SYNC,
    OLLAMA_SELF_HOSTED;

    val displayLabel: String
        get() = when (this) {
            GEMINI -> "Google Gemini"
            GROQ -> "Groq Cloud"
            OPENROUTER -> "OpenRouter"
            SYNC -> "OMNIS Sync"
            OLLAMA_SELF_HOSTED -> "Ollama (Self-Hosted)"
        }
}

enum class VaultSelectionMode {
    AUTO_ROTATION,
    MANUAL_OVERRIDE;

    val czechLabel: String
        get() = when (this) {
            AUTO_ROTATION -> "Režim: Automatická rotace"
            MANUAL_OVERRIDE -> "Režim: Ruční výběr"
        }
}

enum class BillingTier {
    FREE_TIER,
    PAID_TIER;

    val czechLabel: String
        get() = when (this) {
            FREE_TIER -> "Free Tier (0,00 USD účtováno)"
            PAID_TIER -> "Placený tarif (Paid Tier)"
        }
}

enum class DomainContext {
    TECHNICAL_OPS,
    CONSUMER_LEGAL,
    REGULATORY_COMPLIANCE,
    GENERAL_ANALYSIS;

    companion object {
        fun inferFromTexts(texts: List<String>): DomainContext {
            val joined = texts.joinToString(" ").lowercase(Locale.ROOT)
            val legalSignals = listOf(
                "reklamac", "vada", "vadn", "zboží", "kupní", "spotřebitel",
                "sunk cost", "bagateln", "§ 2161", "občanský zákoník", "vrácení peněz",
                "odstoupení od smlouvy", "záruka", "prodávající", "e-shop", "faktura"
            )
            val technicalSignals = listOf(
                "zátěžový test", "benchmark", "heap", "jvm", "pgvector", "postgresql",
                "docker", "fastapi", "alembic", "circuit breaker", "jistič", "kaskád",
                "csr", "perkolac", "telemetr", "latence", "vault", "api klíč"
            )
            val regulatorySignals = listOf(
                "eu ai act", "nis2", "iso 42001", "iso/iec 42001", "gdpr", "nist sp 800-207"
            )
            return when {
                legalSignals.any { joined.contains(it) } -> CONSUMER_LEGAL
                technicalSignals.any { joined.contains(it) } -> TECHNICAL_OPS
                regulatorySignals.any { joined.contains(it) } -> REGULATORY_COMPLIANCE
                else -> GENERAL_ANALYSIS
            }
        }
    }
}

enum class EntropyStatus {
    NOMINAL,
    WARNING,
    BLOCKED;

    companion object {
        const val WARNING_THRESHOLD = 1.90f
        const val BIFURCATION_LIMIT = 2.08f

        fun fromEntropy(entropy: Float, limit: Float = BIFURCATION_LIMIT): EntropyStatus = when {
            entropy >= limit -> BLOCKED
            entropy >= WARNING_THRESHOLD -> WARNING
            else -> NOMINAL
        }
    }
}

data class TierAttemptTelemetry(
    val tierIndex: Int,
    val provider: String,
    val modelId: String,
    val slotAlias: String = "",
    val httpStatus: Int? = null,
    val latencyMs: Long = 0L,
    val errorCode: String? = null,
    val errorDetail: String? = null
)

data class LocalQuotaStatus(
    val remaining: Int,
    val limit: Int,
    val windowSeconds: Int,
    val resetInSeconds: Int = 0
) {
    val used: Int get() = (limit - remaining).coerceAtLeast(0)
}

sealed interface PanelUiState<out T> {
    data class Loading(val label: String = "Načítání telemetrie…") : PanelUiState<Nothing>
    data class Data<T>(val value: T) : PanelUiState<T>
    data class Empty(
        val title: String,
        val detail: String,
        val resetActionLabel: String? = null,
        val onResetAction: (() -> Unit)? = null
    ) : PanelUiState<Nothing>
    data class Error(
        val diagnosticCode: String,
        val message: String,
        val retryable: Boolean = true,
        val onRetry: (() -> Unit)? = null
    ) : PanelUiState<Nothing>
}

@Composable
fun <T> PanelStateContainer(
    state: PanelUiState<T>,
    modifier: Modifier = Modifier,
    minHeightDp: Int = 180,
    testTagPrefix: String = "panel_state",
    content: @Composable (T) -> Unit
) {
    when (state) {
        is PanelUiState.Loading -> {
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .heightIn(min = minHeightDp.dp)
                    .testTag("${testTagPrefix}_loading"),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = state.label,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
        is PanelUiState.Empty -> {
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .heightIn(min = minHeightDp.dp)
                    .testTag("${testTagPrefix}_empty"),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Inbox,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = state.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = state.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    if (state.resetActionLabel != null && state.onResetAction != null) {
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = state.onResetAction,
                            modifier = Modifier.testTag("${testTagPrefix}_empty_reset_button")
                        ) {
                            Text(state.resetActionLabel)
                        }
                    }
                }
            }
        }
        is PanelUiState.Error -> {
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .heightIn(min = minHeightDp.dp)
                    .testTag("${testTagPrefix}_error"),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Chyba panelu (${state.diagnosticCode})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                    if (state.retryable && state.onRetry != null) {
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = state.onRetry,
                            modifier = Modifier.testTag("${testTagPrefix}_retry_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.size(6.dp))
                            Text("Zkusit znovu")
                        }
                    }
                }
            }
        }
        is PanelUiState.Data -> {
            Box(modifier = modifier.fillMaxWidth()) {
                content(state.value)
            }
        }
    }
}

object OmnisCzechFormatter {
    private val csLocale: Locale = Locale.forLanguageTag("cs-CZ")

    fun decimal(value: Double, decimals: Int = 2): String {
        val formatter = NumberFormat.getNumberInstance(csLocale).apply {
            minimumFractionDigits = decimals
            maximumFractionDigits = decimals
            isGroupingUsed = false
        }
        return formatter.format(value)
    }

    fun decimal(value: Float, decimals: Int = 2): String = decimal(value.toDouble(), decimals)

    fun integer(value: Long): String {
        val formatter = NumberFormat.getIntegerInstance(csLocale)
        return formatter.format(value)
    }

    fun percent(ratio01: Float, decimals: Int = 0): String =
        "${decimal(ratio01 * 100.0, decimals)} %"

    fun maskTailOnly(secret: String): String {
        val trimmed = secret.trim()
        if (trimmed.isEmpty()) return "nenastaveno"
        val tail = if (trimmed.length >= 4) trimmed.takeLast(4) else trimmed
        return "••••$tail"
    }
}
