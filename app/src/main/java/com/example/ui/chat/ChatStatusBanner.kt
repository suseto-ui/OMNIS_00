package com.example.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
<<<<<<< HEAD
import androidx.compose.ui.text.style.TextOverflow
=======
>>>>>>> origin/main
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.api.OmnisGeminiClient
import com.example.ui.theme.OmnisStyleSheet

/**
 * Stavová lišta kognitivní brány Gemini a modelu.
 * Zobrazuje aktuálně běžící model v kaskádě (např. gemini-2.5-flash)
 * a log přepnutí při vyčerpání limitu či chybě.
 */
@Composable
fun ChatStatusBanner(
    userRole: com.example.auth.UserRole = com.example.auth.UserRole.STANDARD_USER,
    userExperienceMode: com.example.ui.UserExperienceMode = com.example.ui.UserExperienceMode.STANDARD,
    modifier: Modifier = Modifier
) {
    val activeModel by OmnisGeminiClient.activeModel.collectAsStateWithLifecycle()
    val activePersona by OmnisGeminiClient.activePersona.collectAsStateWithLifecycle()
    val systemEntropy by OmnisGeminiClient.systemEntropy.collectAsStateWithLifecycle()
    val modelLogs by OmnisGeminiClient.modelSwitchLog.collectAsStateWithLifecycle()
    val lastOnlineError by OmnisGeminiClient.lastOnlineError.collectAsStateWithLifecycle()
    val breakerTelemetry by com.example.gateway.OmnisCircuitBreaker.telemetry.collectAsStateWithLifecycle()

    var showHelpDetail by remember { mutableStateOf(false) }
    var showCascadeDialog by remember { mutableStateOf(false) }

    val isTechnicalMode = userRole == com.example.auth.UserRole.ADMIN_OPERATOR || userExperienceMode == com.example.ui.UserExperienceMode.EXPERT
    val isDegradedActive = lastOnlineError != null || breakerTelemetry.isDegraded

    if (showCascadeDialog && isTechnicalMode) {
        AlertDialog(
            onDismissRequest = { showCascadeDialog = false },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Layers,
                        contentDescription = null,
                        tint = OmnisStyleSheet.Colors.CyanAccent
                    )
                    Text(
                        text = "Stav kaskády modelů Gemini",
                        style = OmnisStyleSheet.Typography.headerSection
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Aktivní model: $activeModel | Breaker: ${breakerTelemetry.state.name}",
                        color = OmnisStyleSheet.Colors.SuccessEmerald,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp
                    )
                    HorizontalDivider(color = OmnisStyleSheet.Colors.BorderMuted)
                    Text(
                        text = "Historie přepnutí kaskády:",
                        color = OmnisStyleSheet.Colors.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    if (modelLogs.isEmpty()) {
                        Text(
                            text = "Dosud nedošlo k žádnému vynucenému fallbacku.",
                            color = OmnisStyleSheet.Colors.TextMuted,
                            fontSize = 11.sp
                        )
                    } else {
                        modelLogs.takeLast(5).forEach { log ->
                            Text(
                                text = "• $log",
                                color = OmnisStyleSheet.Colors.TextSecondary,
                                fontSize = 10.5.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showCascadeDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Zavřít", color = OmnisStyleSheet.Colors.CyanAccent)
                }
            },
            containerColor = OmnisStyleSheet.Colors.DialogBackground
        )
    }

    if (isDegradedActive) {
        if (!isTechnicalMode) {
            // Čistý, přívětivý indikátor pro běžného uživatele bez technických detailů a kódů
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 2.dp)
                    .testTag("gemini_status_standard"),
                color = Color.Transparent
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(vertical = 2.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(OmnisStyleSheet.Colors.WarningAmber)
                    )
                    Text(
                        text = "Kognitivní systém O.M.N.I.S. (Záložní režim aktivní)",
                        color = OmnisStyleSheet.Colors.SuccessEmerald.copy(alpha = 0.9f),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        } else {
            val effectiveBannerText = buildString {
                if (breakerTelemetry.isDegraded) {
                    append("Circuit Breaker: ${breakerTelemetry.state.name}")
                    breakerTelemetry.lastHttpCode?.let { append(" | HTTP $it") }
                    if (breakerTelemetry.cooldownRemainingSeconds > 0L) {
                        append(" | Cooldown ${breakerTelemetry.cooldownRemainingSeconds}s")
                    }
                    append(" | Selhání: ${breakerTelemetry.consecutiveFailures}")
                    if (!lastOnlineError.isNullOrBlank()) append("\n")
                }
                if (!lastOnlineError.isNullOrBlank()) {
                    append(formatErrorMessage(lastOnlineError ?: ""))
                } else if (!breakerTelemetry.lastErrorReason.isNullOrBlank()) {
                    append("\n${breakerTelemetry.lastErrorReason}")
                }
            }
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .testTag("gemini_fallback_banner"),
                shape = OmnisStyleSheet.Shapes.card,
                color = OmnisStyleSheet.Colors.PanelBackground,
                border = OmnisStyleSheet.Borders.warning
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = "Stav záložního režimu",
                                tint = OmnisStyleSheet.Colors.WarningAmber,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Deterministický záložní režim aktivní (${breakerTelemetry.state.name})",
                                color = OmnisStyleSheet.Colors.WarningAmber,
                                style = OmnisStyleSheet.Typography.badgeText
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (breakerTelemetry.isDegraded) {
                                TextButton(
                                    onClick = { com.example.gateway.OmnisCircuitBreaker.reset() },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("circuit_breaker_reset_button"),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = "Reset",
                                        color = OmnisStyleSheet.Colors.SuccessEmerald,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                            TextButton(
                                onClick = { showHelpDetail = !showHelpDetail },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("fallback_sop_toggle_button"),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = if (showHelpDetail) "Skrýt SOP" else "Diagnostika",
                                    color = OmnisStyleSheet.Colors.CyanAccent,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }

                    Text(
                        text = effectiveBannerText,
                        color = OmnisStyleSheet.Colors.TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(top = 2.dp),
                        lineHeight = 15.sp
                    )

                    AnimatedVisibility(visible = showHelpDetail) {
                        Column(modifier = Modifier.padding(top = 8.dp)) {
                            HorizontalDivider(color = OmnisStyleSheet.Colors.BorderMuted)
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "💡 SOP - POSTUP AKTIVACE ONLINE GEMINI REŽIMU:",
                                color = Color.White,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "1. Získejte svůj bezplatný klíč na https://aistudio.google.com/ \n" +
                                        "2. Otevřete panel 'Secrets' v rozhraní AI Studio.\n" +
                                        "3. Přidejte klíč s přesným názvem: GEMINI_API_KEY\n" +
                                        "4. Vložte hodnotu klíče (začíná na AIzaSy...).\n" +
                                        "5. Aplikace automaticky aktivuje online kaskádu modelů.",
                                color = OmnisStyleSheet.Colors.TextMuted,
                                fontSize = 9.5.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 14.sp
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            HorizontalDivider(color = OmnisStyleSheet.Colors.BorderMuted)
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "DETAIL CHYBY & JISTIČE:",
                                color = OmnisStyleSheet.Colors.WarningAmber,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = lastOnlineError ?: breakerTelemetry.lastErrorReason ?: "Breaker ${breakerTelemetry.state.name}",
                                color = OmnisStyleSheet.Colors.TextMuted,
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 13.sp
                            )
                        }
                    }
                }
            }
        }
    } else {
        // Čistý indikátor online stavu s aktuálním aktivním modelem
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 2.dp)
                .clickable { if (isTechnicalMode) showCascadeDialog = true },
            color = Color.Transparent
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
<<<<<<< HEAD
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
=======
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.padding(vertical = 2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
>>>>>>> origin/main
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(OmnisStyleSheet.Colors.SuccessEmerald)
                    )
                    Text(
                        text = if (isTechnicalMode) "KOGNITIVNÍ BRÁNA ONLINE ($activeModel)" else "Kognitivní systém O.M.N.I.S. (Online)",
                        color = OmnisStyleSheet.Colors.SuccessEmerald.copy(alpha = 0.9f),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
<<<<<<< HEAD
                        letterSpacing = 0.3.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
=======
                        letterSpacing = 0.5.sp
>>>>>>> origin/main
                    )
                }
                if (isTechnicalMode) {
                    Row(
<<<<<<< HEAD
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
=======
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
>>>>>>> origin/main
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            color = OmnisStyleSheet.Colors.CyanAccent.copy(alpha = 0.15f),
                            shape = OmnisStyleSheet.Shapes.card,
                            border = androidx.compose.foundation.BorderStroke(0.5.dp, OmnisStyleSheet.Colors.CyanAccent.copy(alpha = 0.4f))
                        ) {
                            Text(
                                text = "${activePersona ?: "O.M.N.I.S."} | S=${String.format("%.2f", systemEntropy)}",
                                color = OmnisStyleSheet.Colors.CyanAccent,
                                fontSize = 8.5.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
<<<<<<< HEAD
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
=======
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
>>>>>>> origin/main
                            )
                        }

                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = "Detaily kaskády",
                            tint = OmnisStyleSheet.Colors.TextMuted,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }
        }
    }
}


private fun formatErrorMessage(rawError: String): String {
    return when {
        rawError.contains("402") || rawError.contains("prepayment credits are depleted") || rawError.contains("billing") -> {
            "CHYBA: Nedostatek kreditů v AI Studiu (HTTP 402).\n" +
            "U vašeho účtu Google AI Studio došlo k vyčerpání předplaceného kreditu nebo limitu.\n" +
            "Aplikace běží bezpečně v lokálním offline režimu."
        }
        rawError.contains("429") || rawError.contains("quota") || rawError.contains("rate limit") -> {
            "CHYBA: Překročen limit požadavků (HTTP 429).\n" +
            "Dočasně byl překročen limit API požadavků.\n" +
            "Aplikace běží bezpečně v lokálním offline režimu."
        }
        rawError.contains("400") || rawError.contains("invalid key") || rawError.contains("API key not valid") -> {
            "CHYBA: Neplatný API klíč (HTTP 400/403).\n" +
            "Zkontrolujte prosím správnost klíče GEMINI_API_KEY v panelu 'Secrets'.\n" +
            "Aplikace běží bezpečně v lokálním offline režimu."
        }
        else -> {
            rawError
        }
    }
}
