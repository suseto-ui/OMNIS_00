package com.example.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.monitoring.TensorMonitorService
import com.example.ui.common.OmnisCzechFormatter
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.*

/**
 * Minimalistický prvek právního stavu a GDPR / EU AI Act / NIS2 souladu.
 * Umístěn v okně chatu přímo nad textovým polem vstupu.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatLegalStatusBar(
    onOpenAudit: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var isExpanded by remember { mutableStateOf(false) }
    val tension by TensorMonitorService.stressTensorSigma
    // AKGE-8D invariant G5: nižší systémové pnutí σ = stabilnější stav (0,0 ≤ σ < 0,85 = OK)
    val isTensionNominal = tension < 0.75f
    val isTensionWarning = tension >= 0.75f && tension < 0.85f
    val tensionColor = when {
        isTensionNominal -> OmnisEmerald
        isTensionWarning -> OmnisAmber
        else -> MaterialTheme.colorScheme.error
    }
    val formattedSigma = OmnisCzechFormatter.decimal(tension, 2)
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN

    Surface(
        color = OmnisPanelDark.copy(alpha = 0.55f),
        shape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp),
        border = BorderStroke(
            0.5.dp,
            Brush.horizontalGradient(
                listOf(
                    OmnisEmerald.copy(alpha = 0.3f),
                    OmnisCyan.copy(alpha = 0.4f),
                    OmnisViolet.copy(alpha = 0.3f)
                )
            )
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat_legal_status_bar")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { isExpanded = !isExpanded }
                    .testTag("chat_legal_status_toggle_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(tensionColor)
                        )
                        Text(
                            text = "🇪🇺 GDPR • AI Act • NIS2",
                            color = OmnisEmerald,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Default,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = tensionColor.copy(alpha = 0.12f),
                        border = BorderStroke(0.5.dp, tensionColor.copy(alpha = 0.45f)),
                        modifier = Modifier.testTag("chat_legal_sigma_badge")
                    ) {
                        Text(
                            text = if (isEnglish) {
                                "σ $formattedSigma"
                            } else {
                                "σ $formattedSigma"
                            },
                            color = tensionColor,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    IconButton(
                        onClick = onOpenAudit,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("open_modular_sheet_from_status_bar")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = if (isEnglish) "Open compliance panel" else "Otevřít právní a nástrojový panel",
                            tint = OmnisCyan,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    Icon(
                        imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (isEnglish) "Toggle compliance details" else "Rozbalit detail souladu",
                        tint = OmnisTextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            AnimatedVisibility(visible = isExpanded) {
                Column(
                    modifier = Modifier.padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val sigmaStateLabel = when {
                        isTensionNominal && isEnglish -> "nominal (< 0.85 = OK)"
                        isTensionNominal -> "v normě (< 0,85 = OK)"
                        isTensionWarning && isEnglish -> "near G5 threshold (limit < 0.85)"
                        isTensionWarning -> "blíží se prahu G5 (limit < 0,85)"
                        isEnglish -> "exceeds G5 limit (≥ 0.85)"
                        else -> "překročen limit G5 (≥ 0,85)"
                    }
                    Text(
                        text = if (isEnglish) {
                            "System stress σ = $formattedSigma — $sigmaStateLabel (lower is more stable)."
                        } else {
                            "Systémové pnutí σ = $formattedSigma — $sigmaStateLabel (nižší = stabilnější)."
                        },
                        color = tensionColor,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 14.sp
                    )
                    Text(
                        text = if (isEnglish) {
                            "• GDPR (Art. 5, 25, 32): automatic masking of personal data and secrets.\n" +
                                "• EU AI Act (Art. 5 & 50): prohibited practices gate and transparency.\n" +
                                "• NIS2 (Art. 21): cybersecurity risk management and audit logging."
                        } else {
                            "• GDPR (čl. 5, 25, 32): automatické maskování osobních údajů a tajemství.\n" +
                                "• EU AI Act (čl. 5 a 50): blokace zakázaných praktik a transparence.\n" +
                                "• NIS2 (čl. 21): řízení kybernetických rizik a auditní logování."
                        },
                        color = OmnisTextLight,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        fontFamily = FontFamily.Default
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = onOpenAudit,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(
                                text = if (isEnglish) "Open detailed compliance audit" else "Podrobný audit shody",
                                color = OmnisCyan,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Default,
                                fontWeight = FontWeight.Bold
                            )
                            Icon(
                                imageVector = Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = OmnisCyan,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
