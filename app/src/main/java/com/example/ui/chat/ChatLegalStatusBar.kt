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
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.*

/**
 * Minimalistický prvek právního stavu a NIS2/EU AI Act souladu.
 * Umístěn v okně chatu přímo nad textovým polem vstupu.
 */
@Composable
fun ChatLegalStatusBar(
    onOpenAudit: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var isExpanded by remember { mutableStateOf(false) }
    val tension = TensorMonitorService.cognitiveTension
    val isTensionNormal = tension >= 0.3f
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
            .animateContentSize()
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
                    .clickable { isExpanded = !isExpanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (isTensionNormal) OmnisEmerald else OmnisAmber)
                    )
                    Text(
                        text = "🇪🇺 NIS2 • AI Act",
                        color = OmnisEmerald,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Default,
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = "•",
                        color = OmnisTextMuted,
                        fontSize = 10.sp
                    )
                    Text(
                        text = if (isEnglish) "Privacy OK" else "Soukromí OK",
                        color = OmnisTextLight,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Default,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = OmnisCyan.copy(alpha = 0.12f),
                        border = BorderStroke(0.5.dp, OmnisCyan.copy(alpha = 0.4f))
                    ) {
                        Text(
                            text = "σ ${String.format(java.util.Locale.US, "%.2f", tension)}",
                            color = if (isTensionNormal) OmnisCyan else OmnisAmber,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }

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
                    Text(
                        text = if (isEnglish) {
                            "O.M.N.I.S. automatically masks sensitive personal data (AI Act Art. 10) and applies causal safety oversight under NIS2."
                        } else {
                            "Systém O.M.N.I.S. automaticky maskuje citlivé osobní údaje (čl. 10 AI Act) a aplikuje kauzální dohled nad generovaným textem dle směrnice NIS2."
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
