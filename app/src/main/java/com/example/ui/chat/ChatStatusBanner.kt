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

    val isTechnicalRole = userRole == com.example.auth.UserRole.ADMIN_OPERATOR
    val isExpertMode = userExperienceMode == com.example.ui.UserExperienceMode.EXPERT
    val showFullTechnicalCard = isExpertMode
    val isDegradedActive = lastOnlineError != null || breakerTelemetry.isDegraded
    var showStandardDiagnostics by remember { mutableStateOf(false) }

    if (showCascadeDialog && (isExpertMode || isTechnicalRole)) {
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
        val headerTitle = when {
            breakerTelemetry.isDegraded -> if (isEnglish) {
                "Server proxy standby (${breakerTelemetry.state.name})"
            } else {
                "Pohotovostní režim proxy (${breakerTelemetry.state.name})"
            }
            else -> if (isEnglish) {
                "Server cascade paused — standby active"
            } else {
                "Serverová kaskáda pozastavena — pohotovostní režim"
            }
        }

        val summaryText = buildString {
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
                append(breakerTelemetry.lastErrorReason)
            }
        }

        if (!showFullTechnicalCard && !showStandardDiagnostics) {
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp)
                    .then(
                        if (isTechnicalRole) {
                            Modifier.clickable { showStandardDiagnostics = true }
                        } else {
                            Modifier
                        }
                    )
                    .testTag("gemini_status_standard"),
                color = OmnisStyleSheet.Colors.PanelBackground.copy(alpha = 0.6f),
                shape = OmnisStyleSheet.Shapes.card
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(OmnisStyleSheet.Colors.WarningAmber)
                        )
                        Text(
                            text = if (isEnglish)
                                "O.M.N.I.S. Assistant (Standby — reconnecting)"
                            else
                                "Asistent O.M.N.I.S. (Pohotovostní režim)",
                            color = OmnisStyleSheet.Colors.WarningAmber,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (isTechnicalRole) {
                        Text(
                            text = if (isEnglish) "Details" else "Detail",
                            color = OmnisStyleSheet.Colors.CyanAccent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        } else {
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
                                text = headerTitle,
                                color = OmnisStyleSheet.Colors.WarningAmber,
                                style = OmnisStyleSheet.Typography.badgeText,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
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
                                        fontFamily = FontFamily.Default,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                            TextButton(
                                onClick = {
                                    if (!showFullTechnicalCard && showStandardDiagnostics && !showHelpDetail) {
                                        showStandardDiagnostics = false
                                    } else {
                                        showHelpDetail = !showHelpDetail
                                    }
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("fallback_sop_toggle_button"),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = if (showHelpDetail) {
                                        if (isEnglish) "Hide SOP" else "Skrýt SOP"
                                    } else if (!showFullTechnicalCard && showStandardDiagnostics) {
                                        if (isEnglish) "Collapse" else "Skrýt"
                                    } else {
                                        if (isEnglish) "Diagnostics" else "Diagnostika"
                                    },
                                    color = OmnisStyleSheet.Colors.CyanAccent,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Default,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    Text(
                        text = summaryText,
                        color = OmnisStyleSheet.Colors.TextSecondary,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Default,
                        modifier = Modifier.padding(top = 4.dp),
                        lineHeight = 16.sp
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
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Default
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = if (isEnglish)
                                    "1. Check internet connectivity and your active OMNIS backend login session.\n" +
                                    "2. Verify provider keys in Admin Hub -> Server Vault (Zero-Secret mode, no keys stored in APK).\n" +
                                    "3. Keys must not contain whitespace or placeholder text.\n" +
                                    "4. Use Reset to close the circuit breaker once providers recover."
                                else
                                    "1. Zkontrolujte připojení k internetu a aktivní přihlášení k OMNIS backendu.\n" +
                                    "2. Ověřte platnost klíčů poskytovatelů v Admin Hubu -> Server Vault (Zero-Secret režim bez klíčů v APK).\n" +
                                    "3. Klíče nesmí obsahovat mezery ani zástupný text.\n" +
                                    "4. Po obnově serverového trezoru použijte Reset jističe.",
                                color = OmnisStyleSheet.Colors.TextMuted,
                                fontSize = 10.5.sp,
                                fontFamily = FontFamily.Default,
                                lineHeight = 15.sp
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            HorizontalDivider(color = OmnisStyleSheet.Colors.BorderMuted)
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = if (isEnglish) "BREAKER TELEMETRY:" else "TELEMETRIE JISTIČE:",
                                color = OmnisStyleSheet.Colors.WarningAmber,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            val telemetrySummary = buildString {
                                append(
                                    if (isEnglish) {
                                        "State: ${breakerTelemetry.state.name} | Consecutive failures: ${breakerTelemetry.consecutiveFailures}"
                                    } else {
                                        "Stav: ${breakerTelemetry.state.name} | Počet selhání: ${breakerTelemetry.consecutiveFailures}"
                                    }
                                )
                                breakerTelemetry.lastHttpCode?.let { append(" | HTTP $it") }
                                if (breakerTelemetry.cooldownRemainingSeconds > 0L) {
                                    append(" | Cooldown ${breakerTelemetry.cooldownRemainingSeconds}s")
                                }
                            }
                            Text(
                                text = telemetrySummary,
                                color = OmnisStyleSheet.Colors.TextMuted,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 14.sp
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
                .clickable { if (isExpertMode || isTechnicalRole) showCascadeDialog = true },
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
                        text = if (isExpertMode) {
                            if (isEnglish) "COGNITIVE GATEWAY ONLINE ($activeModel)" else "KOGNITIVNÍ BRÁNA ONLINE ($activeModel)"
                        } else {
                            if (isEnglish) "O.M.N.I.S. Assistant (Online)" else "Asistent O.M.N.I.S. (Online)"
                        },
                        color = OmnisStyleSheet.Colors.SuccessEmerald.copy(alpha = 0.9f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = if (isExpertMode) FontFamily.Monospace else FontFamily.Default,
                        letterSpacing = 0.2.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isExpertMode) {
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
                "Provider quota or prepaid balance on the server vault slot is exhausted.\n" +
                "Circuit breaker standby is active until another Server Vault key is activated."
            } else {
                "CHYBA: Vyčerpaný kredit poskytovatele API (HTTP 402).\n" +
                "Na serverovém slotu byl vyčerpán předplacený kredit nebo limit.\n" +
                "Jistič je v pohotovostním režimu, než aktivujete jiný klíč v Server Vaultu."
            }
        }
        rawError.contains("429") || rawError.contains("quota") || rawError.contains("rate limit") -> {
            if (isEnglish) {
                "ERROR: Request rate limit exceeded (HTTP 429).\n" +
                "Server provider quota was temporarily reached.\n" +
                "Circuit breaker standby is active during automatic cooldown."
            } else {
                "CHYBA: Překročen limit požadavků (HTTP 429).\n" +
                "Dočasně byl překročen limit serverové kaskády.\n" +
                "Jistič je v pohotovostním režimu po dobu automatického cooldownu."
            }
        }
        rawError.contains("400") || rawError.contains("invalid key") || rawError.contains("API key not valid") -> {
            if (isEnglish) {
                "ERROR: Invalid provider API key on server (HTTP 400/403).\n" +
                "Please rotate the key in Admin Hub -> Server Vault.\n" +
                "Circuit breaker standby is active until the server slot is updated."
            } else {
                "CHYBA: Neplatný API klíč poskytovatele na serveru (HTTP 400/403).\n" +
                "Rotujte prosím klíč v Admin Hubu -> Server Vault.\n" +
                "Jistič zůstává v pohotovostním režimu do aktualizace klíče na serveru."
            }
        }
        else -> rawError
    }
}
