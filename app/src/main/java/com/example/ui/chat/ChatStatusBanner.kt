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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.api.OmnisGeminiClient
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.OmnisStyleSheet
import java.util.Locale

/**
 * Stavová lišta kognitivní brány O.M.N.I.S.
 * Zobrazuje aktuálně běžící model v kaskádě, log přepnutí a lokalizovaný stav (CS/EN).
 */
@Composable
fun ChatStatusBanner(
    userRole: com.example.auth.UserRole = com.example.auth.UserRole.STANDARD_USER,
    userExperienceMode: com.example.ui.UserExperienceMode = com.example.ui.UserExperienceMode.STANDARD,
    modifier: Modifier = Modifier
) {
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN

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
                        text = if (isEnglish) "LLM Cascade Status" else "Stav kaskády modelů",
                        style = OmnisStyleSheet.Typography.headerSection
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (isEnglish)
                            "Active model: $activeModel | Breaker: ${breakerTelemetry.state.name}"
                        else
                            "Aktivní model: $activeModel | Jistič: ${breakerTelemetry.state.name}",
                        color = OmnisStyleSheet.Colors.SuccessEmerald,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp
                    )
                    HorizontalDivider(color = OmnisStyleSheet.Colors.BorderMuted)
                    Text(
                        text = if (isEnglish) "Cascade switch history:" else "Historie přepnutí kaskády:",
                        color = OmnisStyleSheet.Colors.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    if (modelLogs.isEmpty()) {
                        Text(
                            text = if (isEnglish)
                                "No forced model fallback recorded yet."
                            else
                                "Dosud nedošlo k žádnému vynucenému přepnutí modelu.",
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
                    Text(if (isEnglish) "Close" else "Zavřít", color = OmnisStyleSheet.Colors.CyanAccent)
                }
            },
            containerColor = OmnisStyleSheet.Colors.DialogBackground
        )
    }

    if (isDegradedActive) {
        if (!isTechnicalMode) {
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
                        text = if (isEnglish)
                            "O.M.N.I.S. Assistant (Offline fallback active)"
                        else
                            "Asistent O.M.N.I.S. (Aktivní záložní režim)",
                        color = OmnisStyleSheet.Colors.SuccessEmerald.copy(alpha = 0.9f),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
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
                    append(if (isEnglish) " | Failures: ${breakerTelemetry.consecutiveFailures}" else " | Selhání: ${breakerTelemetry.consecutiveFailures}")
                    if (!lastOnlineError.isNullOrBlank()) append("\n")
                }
                if (!lastOnlineError.isNullOrBlank()) {
                    append(formatErrorMessage(lastOnlineError ?: "", isEnglish))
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
                                contentDescription = if (isEnglish) "Fallback mode status" else "Stav záložního režimu",
                                tint = OmnisStyleSheet.Colors.WarningAmber,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (isEnglish)
                                    "Deterministic fallback active (${breakerTelemetry.state.name})"
                                else
                                    "Deterministický záložní režim aktivní (${breakerTelemetry.state.name})",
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
                                    text = if (showHelpDetail) {
                                        if (isEnglish) "Hide SOP" else "Skrýt SOP"
                                    } else {
                                        if (isEnglish) "Diagnostics" else "Diagnostika"
                                    },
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
                                text = if (isEnglish)
                                    "SOP — RESTORING ONLINE CASCADE:"
                                else
                                    "SOP — OBNOVA ONLINE KASKÁDY:",
                                color = Color.White,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = if (isEnglish)
                                    "1. Check internet connectivity and your OMNIS backend URL.\n" +
                                    "2. Verify GEMINI_API_KEY, GROQ_API_KEY, or OPENROUTER_API_KEY on the server (.env) or in Settings.\n" +
                                    "3. Keys must not contain whitespace or placeholder text.\n" +
                                    "4. Use Reset to close the circuit breaker once providers recover."
                                else
                                    "1. Zkontrolujte připojení k internetu a dostupnost OMNIS backendu.\n" +
                                    "2. Ověřte platnost klíčů GEMINI_API_KEY, GROQ_API_KEY nebo OPENROUTER_API_KEY na serveru (.env) či v Nastavení.\n" +
                                    "3. Klíče nesmí obsahovat mezery ani výchozí zástupný text.\n" +
                                    "4. Po obnově klíčů použijte Reset jističe.",
                                color = OmnisStyleSheet.Colors.TextMuted,
                                fontSize = 9.5.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 14.sp
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            HorizontalDivider(color = OmnisStyleSheet.Colors.BorderMuted)
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = if (isEnglish) "ERROR & BREAKER DETAIL:" else "DETAIL CHYBY & JISTIČE:",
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
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 2.dp)
                .clickable { if (isTechnicalMode) showCascadeDialog = true },
            color = Color.Transparent
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(OmnisStyleSheet.Colors.SuccessEmerald)
                    )
                    Text(
                        text = if (isTechnicalMode) {
                            if (isEnglish) "COGNITIVE GATEWAY ONLINE ($activeModel)" else "KOGNITIVNÍ BRÁNA ONLINE ($activeModel)"
                        } else {
                            if (isEnglish) "O.M.N.I.S. Assistant (Online)" else "Asistent O.M.N.I.S. (Online)"
                        },
                        color = OmnisStyleSheet.Colors.SuccessEmerald.copy(alpha = 0.9f),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        letterSpacing = 0.3.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isTechnicalMode) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            color = OmnisStyleSheet.Colors.CyanAccent.copy(alpha = 0.15f),
                            shape = OmnisStyleSheet.Shapes.card,
                            border = androidx.compose.foundation.BorderStroke(0.5.dp, OmnisStyleSheet.Colors.CyanAccent.copy(alpha = 0.4f))
                        ) {
                            Text(
                                text = "${activePersona ?: "O.M.N.I.S."} | S=${String.format(Locale.US, "%.2f", systemEntropy)}",
                                color = OmnisStyleSheet.Colors.CyanAccent,
                                fontSize = 8.5.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }

                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = if (isEnglish) "Cascade details" else "Detaily kaskády",
                            tint = OmnisStyleSheet.Colors.TextMuted,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun formatErrorMessage(rawError: String, isEnglish: Boolean): String {
    return when {
        rawError.contains("402") || rawError.contains("prepayment credits are depleted") || rawError.contains("billing") -> {
            if (isEnglish) {
                "ERROR: API prepayment credits depleted (HTTP 402).\n" +
                "Provider quota or prepaid balance is exhausted.\n" +
                "The app continues safely in deterministic offline mode."
            } else {
                "CHYBA: Vyčerpaný kredit poskytovatele API (HTTP 402).\n" +
                "Na připojeném API účtu byl vyčerpán předplacený kredit nebo limit.\n" +
                "Aplikace běží bezpečně v lokálním offline režimu."
            }
        }
        rawError.contains("429") || rawError.contains("quota") || rawError.contains("rate limit") -> {
            if (isEnglish) {
                "ERROR: Request rate limit exceeded (HTTP 429).\n" +
                "API quota was temporarily reached.\n" +
                "The app continues safely in deterministic offline mode."
            } else {
                "CHYBA: Překročen limit požadavků (HTTP 429).\n" +
                "Dočasně byl překročen limit API požadavků.\n" +
                "Aplikace běží bezpečně v lokálním offline režimu."
            }
        }
        rawError.contains("400") || rawError.contains("invalid key") || rawError.contains("API key not valid") -> {
            if (isEnglish) {
                "ERROR: Invalid API key (HTTP 400/403).\n" +
                "Please verify the LLM provider API key in server configuration or Settings.\n" +
                "The app continues safely in deterministic offline mode."
            } else {
                "CHYBA: Neplatný API klíč (HTTP 400/403).\n" +
                "Zkontrolujte prosím správnost API klíče v konfiguraci serveru nebo v Nastavení.\n" +
                "Aplikace běží bezpečně v lokálním offline režimu."
            }
        }
        else -> rawError
    }
}
