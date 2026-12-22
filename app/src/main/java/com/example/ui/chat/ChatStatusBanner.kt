package com.example.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.api.OmnisGeminiClient
import com.example.auth.UserRole
import com.example.data.sync.BackendReadiness
import com.example.data.sync.BackendReadinessStatus
import com.example.data.sync.ReadinessProbeRepository
import com.example.gateway.CircuitState
import com.example.gateway.OmnisCircuitBreaker
import com.example.ui.UserExperienceMode
import com.example.ui.common.OmnisCzechFormatter
import com.example.ui.common.TierAttemptTelemetry
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.OmnisStyleSheet
import kotlinx.coroutines.launch

/**
 * Stavová lišta kognitivní brány O.M.N.I.S.
 * Odděluje stav infrastruktury (/readyz), stav LLM kaskády (CLOSED/HALF_OPEN/OPEN),
 * lokální proxy kvótu (RAM sliding-window) a rozbalitelnou telemetrii všech vyzkoušených tierů.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatStatusBanner(
    userRole: UserRole = UserRole.STANDARD_USER,
    userExperienceMode: UserExperienceMode = UserExperienceMode.STANDARD,
    modifier: Modifier = Modifier,
    onRecheckReadiness: (() -> Unit)? = null
) {
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN
    val coroutineScope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current

    val activeModel by OmnisGeminiClient.activeModel.collectAsStateWithLifecycle()
    val activePersona by OmnisGeminiClient.activePersona.collectAsStateWithLifecycle()
    val systemEntropy by OmnisGeminiClient.systemEntropy.collectAsStateWithLifecycle()
    val modelLogs by OmnisGeminiClient.modelSwitchLog.collectAsStateWithLifecycle()
    val lastOnlineError by OmnisGeminiClient.lastOnlineError.collectAsStateWithLifecycle()
    val tierAttempts by OmnisGeminiClient.lastTierAttempts.collectAsStateWithLifecycle()
    val breakerTelemetry by OmnisCircuitBreaker.telemetry.collectAsStateWithLifecycle()
    val readiness by ReadinessProbeRepository.readiness.collectAsStateWithLifecycle()

    var showHelpDetail by remember { mutableStateOf(false) }
    var showCascadeDialog by remember { mutableStateOf(false) }
    var showStandardDiagnostics by remember { mutableStateOf(false) }
    var showOperatorOverrideDialog by remember { mutableStateOf(false) }
    var showManualResetConfirmDialog by remember { mutableStateOf(false) }
    var showTierAttemptsDetail by remember { mutableStateOf(false) }
    var copiedDiagnosticsFeedback by remember { mutableStateOf(false) }

    val triggerReadinessRecheck: () -> Unit = {
        if (onRecheckReadiness != null) {
            onRecheckReadiness()
        } else {
            coroutineScope.launch {
                ReadinessProbeRepository.probeReadiness()
            }
        }
    }

    val isAdminOperator = userRole == UserRole.ADMIN_OPERATOR
    val isExpertMode = userExperienceMode == UserExperienceMode.EXPERT
    val showFullTechnicalCard = isExpertMode
    val isRateLimitCooldown = breakerTelemetry.isRateLimitCooldownActive
    val isDegradedActive = if (isAdminOperator || isExpertMode) {
        lastOnlineError != null || breakerTelemetry.isDegraded
    } else {
        breakerTelemetry.isDegraded
    }

    if (showManualResetConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showManualResetConfirmDialog = false },
            title = {
                Text(
                    text = if (isEnglish) "Confirm Circuit Breaker Reset" else "Potvrzení resetu jističe",
                    style = OmnisStyleSheet.Typography.headerSection,
                    color = MaterialTheme.colorScheme.error
                )
            },
            text = {
                Text(
                    text = if (isEnglish) {
                        "Resetting the circuit breaker clears the standby state and re-enables live LLM cascade requests. Continue only after checking /readyz and key validity."
                    } else {
                        "Reset jističe vymaže pohotovostní stav a znovu povolí online požadavky do LLM kaskády. Pokračujte až po kontrole /readyz a platnosti klíčů."
                    },
                    color = OmnisStyleSheet.Colors.TextSecondary,
                    fontSize = 12.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        OmnisCircuitBreaker.reset()
                        OmnisGeminiClient.clearLastOnlineError()
                        showManualResetConfirmDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("confirm_manual_reset_button")
                ) {
                    Text(
                        text = if (isEnglish) "Reset Breaker" else "Resetovat jistič",
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showManualResetConfirmDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = if (isEnglish) "Cancel" else "Zrušit",
                        color = OmnisStyleSheet.Colors.TextMuted
                    )
                }
            },
            containerColor = OmnisStyleSheet.Colors.DialogBackground
        )
    }

    if (showOperatorOverrideDialog && isAdminOperator) {
        AlertDialog(
            onDismissRequest = { showOperatorOverrideDialog = false },
            title = {
                Text(
                    text = if (isEnglish) "Confirm Operator Override" else "Potvrzení zásahu operátora",
                    style = OmnisStyleSheet.Typography.headerSection,
                    color = OmnisStyleSheet.Colors.WarningAmber
                )
            },
            text = {
                Text(
                    text = if (isEnglish) {
                        "An HTTP 429 cooldown (${breakerTelemetry.cooldownRemainingSeconds}s remaining) is active. Resetting the local circuit breaker does NOT restore your server rate-limit quota. Proceed?"
                    } else {
                        "Aktivní cooldown HTTP 429 (zbývá ${breakerTelemetry.cooldownRemainingSeconds} s). Reset lokálního jističe NEOBNOVÍ serverovou kvótu požadavků. Pokračovat?"
                    },
                    color = OmnisStyleSheet.Colors.TextSecondary,
                    fontSize = 12.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        OmnisCircuitBreaker.operatorOverrideReset(
                            actorRole = userRole,
                            confirmed = true,
                            reason = "ChatStatusBanner operator override"
                        )
                        showOperatorOverrideDialog = false
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("confirm_operator_override_button")
                ) {
                    Text(
                        text = if (isEnglish) "Confirm Override" else "Potvrdit override",
                        color = OmnisStyleSheet.Colors.WarningAmber,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showOperatorOverrideDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = if (isEnglish) "Cancel" else "Zrušit",
                        color = OmnisStyleSheet.Colors.TextMuted
                    )
                }
            },
            containerColor = omnisPanelDarkOrDialog()
        )
    }

    if (showCascadeDialog && (isExpertMode || isAdminOperator)) {
        AlertDialog(
            onDismissRequest = { showCascadeDialog = false },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Layers,
                            contentDescription = null,
                            tint = OmnisStyleSheet.Colors.CyanAccent
                        )
                        Text(
                            text = if (isEnglish) "LLM Cascade & Readiness Status" else "Stav kaskády modelů a /readyz",
                            style = OmnisStyleSheet.Typography.headerSection
                        )
                    }
                    IconButton(
                        onClick = { showCascadeDialog = false },
                        modifier = Modifier.testTag("cascade_dialog_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = if (isEnglish) "Close" else "Zavřít",
                            tint = OmnisStyleSheet.Colors.TextMuted
                        )
                    }
                }
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState())
                ) {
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
                    val quota = breakerTelemetry.quota
                    if (quota != null && quota.hasRpmData) {
                        Text(
                            text = if (isEnglish)
                                "Local proxy quota: ${quota.remaining ?: "?"} / ${quota.limit ?: "?"}"
                            else
                                "Lokální proxy kvóta: ${quota.remaining ?: "?"} / ${quota.limit ?: "?"}",
                            color = OmnisStyleSheet.Colors.CyanAccent,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                    }
                    ReadinessSubsystemDetails(readiness = readiness, isEnglish = isEnglish)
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
            dismissButton = {
                TextButton(
                    onClick = triggerReadinessRecheck,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(if (isEnglish) "Recheck /readyz" else "Ověřit /readyz", color = OmnisStyleSheet.Colors.SuccessEmerald)
                }
            },
            containerColor = OmnisStyleSheet.Colors.DialogBackground
        )
    }

    if (isDegradedActive) {
        val headerTitle = when {
            isRateLimitCooldown -> if (isEnglish) {
                "HTTP 429 — Rate limit cooldown"
            } else {
                "HTTP 429 — Omezení požadavků"
            }
            breakerTelemetry.isDegraded -> if (isEnglish) {
                "LLM Cascade standby (${breakerTelemetry.state.name})"
            } else {
                "LLM kaskáda v pohotovosti (${breakerTelemetry.state.name})"
            }
            else -> if (isEnglish) {
                "Server LLM cascade paused (${breakerTelemetry.state.name})"
            } else {
                "Serverová LLM kaskáda pozastavena (${breakerTelemetry.state.name})"
            }
        }

        val summaryText = if (isAdminOperator) {
            buildString {
                if (breakerTelemetry.isDegraded) {
                    if (breakerTelemetry.lastHttpCode != null) {
                        append("HTTP ${breakerTelemetry.lastHttpCode}\n")
                    }
                    append("Jistič kaskády: ${breakerTelemetry.state.name}")
                    if (breakerTelemetry.cooldownRemainingSeconds > 0L) {
                        append(if (isEnglish) "\nRetry in: ${breakerTelemetry.cooldownRemainingSeconds} s" else "\nOpakování za: ${breakerTelemetry.cooldownRemainingSeconds} s")
                    }
                    if (breakerTelemetry.retryAfterSeconds != null) {
                        append(if (isEnglish) "\nCooldown source: Retry-After" else "\nZdroj cooldownu: Retry-After")
                    }
                    append(if (isEnglish) "\nFailures: ${breakerTelemetry.consecutiveFailures}" else "\nSelhání: ${breakerTelemetry.consecutiveFailures}")
                    if (!lastOnlineError.isNullOrBlank() || !breakerTelemetry.lastErrorReason.isNullOrBlank()) append("\n")
                }
                if (!lastOnlineError.isNullOrBlank()) {
                    append(formatErrorMessage(lastOnlineError ?: "", isEnglish))
                } else if (!breakerTelemetry.lastErrorReason.isNullOrBlank()) {
                    append(breakerTelemetry.lastErrorReason)
                }
            }
        } else {
            if (isRateLimitCooldown) {
                if (isEnglish) "Request limit reached — retry in ${breakerTelemetry.cooldownRemainingSeconds} s."
                else "Limit požadavků aktivní — další pokus za ${breakerTelemetry.cooldownRemainingSeconds} s."
            } else {
                if (isEnglish) "Service is temporarily limited. Please try again shortly."
                else "Služba je momentálně dočasně omezená. Zkuste to prosím za chvíli znovu."
            }
        }

        if (!showFullTechnicalCard && !showStandardDiagnostics) {
            Surface(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp)
                    .then(
                        if (isAdminOperator) {
                            Modifier
                                .minimumInteractiveComponentSize()
                                .clickable { showStandardDiagnostics = true }
                        } else {
                            Modifier
                        }
                    )
                    .testTag("gemini_status_standard"),
                color = OmnisStyleSheet.Colors.PanelBackground.copy(alpha = 0.72f),
                shape = OmnisStyleSheet.Shapes.card,
                border = if (isRateLimitCooldown) OmnisStyleSheet.Borders.warning else null
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(OmnisStyleSheet.Colors.WarningAmber)
                            )
                            Text(
                                text = if (isEnglish) "OMNIS limited" else "Asistent OMNIS",
                                color = OmnisStyleSheet.Colors.WarningAmber,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        if (isAdminOperator && readiness.status != BackendReadinessStatus.UNKNOWN) {
                            ReadinessStatusBadge(
                                readiness = readiness,
                                isEnglish = isEnglish,
                                inFailureBanner = true
                            )
                        }
                        if (isAdminOperator) {
                            Text(
                                text = if (isEnglish) "Details" else "Detail",
                                color = OmnisStyleSheet.Colors.CyanAccent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    if (isRateLimitCooldown) {
                        RateLimitCooldownPill(
                            remainingSeconds = breakerTelemetry.cooldownRemainingSeconds,
                            isEnglish = isEnglish
                        )
                        Text(
                            text = if (isEnglish)
                                "Requests will resume automatically after the cooldown."
                            else
                                "Další pokus bude k dispozici automaticky po skončení odpočtu.",
                            color = OmnisStyleSheet.Colors.TextMuted,
                            fontSize = 10.sp,
                            maxLines = 2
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
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f, fill = true)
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
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (breakerTelemetry.isDegraded) {
                                val canDirectReset = OmnisCircuitBreaker.canManualReset()
                                val resetEnabled = canDirectReset || (isRateLimitCooldown && isAdminOperator)
                                TextButton(
                                    enabled = resetEnabled,
                                    onClick = {
                                        if (isRateLimitCooldown && isAdminOperator) {
                                            showOperatorOverrideDialog = true
                                        } else if (canDirectReset) {
                                            showManualResetConfirmDialog = true
                                        }
                                    },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("circuit_breaker_reset_button"),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = when {
                                            isRateLimitCooldown && isAdminOperator -> "Override"
                                            isRateLimitCooldown -> "Reset (${breakerTelemetry.cooldownRemainingSeconds}s)"
                                            else -> "Reset"
                                        },
                                        color = when {
                                            isRateLimitCooldown && isAdminOperator -> OmnisStyleSheet.Colors.WarningAmber
                                            resetEnabled -> MaterialTheme.colorScheme.error
                                            else -> OmnisStyleSheet.Colors.TextMuted
                                        },
                                        fontSize = 11.sp,
                                        fontFamily = if (isRateLimitCooldown) FontFamily.Monospace else FontFamily.Default,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        softWrap = false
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
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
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
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    if (isRateLimitCooldown) {
                        RateLimitCooldownPill(
                            remainingSeconds = breakerTelemetry.cooldownRemainingSeconds,
                            isEnglish = isEnglish
                        )
                    }

                    val quota = breakerTelemetry.quota
                    if (quota != null && quota.hasRpmData) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = if (isEnglish)
                                    "Requests remaining: ${quota.remaining ?: "?"} / ${quota.limit ?: "?"}"
                                else
                                    "Zbývající požadavky: ${quota.remaining ?: "?"} / ${quota.limit ?: "?"}",
                                color = OmnisStyleSheet.Colors.CyanAccent,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.testTag("rate_limit_quota_detail")
                            )
                            Text(
                                text = if (isEnglish)
                                    "Local proxy quota: ${quota.remaining ?: "?"} / ${quota.limit ?: "?"} (RAM sliding-window, resets on restart)"
                                else
                                    "Lokální proxy kvóta: ${quota.remaining ?: "?"} / ${quota.limit ?: "?"} (RAM sliding-window, reset při restartu)",
                                color = OmnisStyleSheet.Colors.TextMuted,
                                fontSize = 9.5.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }

                    Text(
                        text = summaryText,
                        color = OmnisStyleSheet.Colors.TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 16.sp
                    )

                    // Kompletní seznam vyzkoušených tierů + kopírování diagnostiky
                    if (tierAttempts.isNotEmpty()) {
                        TierAttemptsSection(
                            tierAttempts = tierAttempts,
                            expanded = showTierAttemptsDetail,
                            copied = copiedDiagnosticsFeedback,
                            isEnglish = isEnglish,
                            onToggleExpand = { showTierAttemptsDetail = !showTierAttemptsDetail },
                            onCopyDiagnostics = {
                                val report = buildDiagnosticCopyPayload(
                                    headerTitle = headerTitle,
                                    summaryText = summaryText,
                                    readiness = readiness,
                                    tierAttempts = tierAttempts
                                )
                                clipboardManager.setText(AnnotatedString(report))
                                copiedDiagnosticsFeedback = true
                            }
                        )
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ReadinessStatusBadge(
                            readiness = readiness,
                            isEnglish = isEnglish,
                            inFailureBanner = true
                        )
                        TextButton(
                            onClick = triggerReadinessRecheck,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("readiness_recheck_button"),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = if (isEnglish) "Recheck backend readiness" else "Ověřit připravenost backendu",
                                tint = OmnisStyleSheet.Colors.CyanAccent,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (isEnglish) "Recheck" else "Ověřit",
                                color = OmnisStyleSheet.Colors.CyanAccent,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = showHelpDetail,
                        enter = androidx.compose.animation.fadeIn(animationSpec = tween(220)) + androidx.compose.animation.expandVertically(animationSpec = tween(220)),
                        exit = androidx.compose.animation.fadeOut(animationSpec = tween(180)) + androidx.compose.animation.shrinkVertically(animationSpec = tween(180))
                    ) {
                        Column(modifier = Modifier.padding(top = 4.dp)) {
                            HorizontalDivider(color = OmnisStyleSheet.Colors.BorderMuted)
                            Spacer(modifier = Modifier.height(6.dp))
                            ReadinessSubsystemDetails(readiness = readiness, isEnglish = isEnglish)
                            Spacer(modifier = Modifier.height(6.dp))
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
                                    "1. Verify whether the selected model returns HTTP 404 or is retired in Admin Hub -> Model Registry.\n" +
                                    "2. Verify API key type matches target endpoint and auth header (HTTP 400/401).\n" +
                                    "3. Verify Database, Vault, and Migrations health via /readyz.\n" +
                                    "4. Wait for active Retry-After cooldown (HALF_OPEN probe runs at 0s) or use confirmed manual Reset."
                                else
                                    "1. Ověřte v Admin Hubu -> Katalog modelů, zda vybraný model nevrací HTTP 404 nebo nebyl vyřazen.\n" +
                                    "2. Ověřte v Server Vaultu shodu typu API klíče s cílovým endpointem a hlavičkou (HTTP 400/401).\n" +
                                    "3. Ověřte přes /readyz stav Databáze, Vaultu a Migrací.\n" +
                                    "4. Vyčkejte na konec Retry-After cooldownu (sonda HALF_OPEN při 0 s), případně použijte potvrzený ruční Reset jističe.",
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
                                    append(" | Cooldown ${breakerTelemetry.cooldownRemainingSeconds} s")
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
                .then(
                    if (isExpertMode || isAdminOperator) {
                        Modifier
                            .minimumInteractiveComponentSize()
                            .clickable { showCascadeDialog = true }
                    } else {
                        Modifier
                    }
                ),
            color = Color.Transparent
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(vertical = 12.dp)
                ) {
                    val dotColor = when (readiness.status) {
                        BackendReadinessStatus.DEGRADED_503 -> OmnisStyleSheet.Colors.WarningAmber
                        BackendReadinessStatus.UNREACHABLE -> OmnisStyleSheet.Colors.ErrorRose
                        else -> OmnisStyleSheet.Colors.SuccessEmerald
                    }
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Text(
                        text = if (isExpertMode) {
                            if (isEnglish)
                                "GATEWAY ($activeModel) | ${CircuitState.CLOSED.name}"
                            else
                                "BRÁNA ($activeModel) | ${CircuitState.CLOSED.name}"
                        } else {
                            if (isEnglish) "O.M.N.I.S. Assistant (Online)" else "Asistent OMNIS (Online)"
                        },
                        color = dotColor.copy(alpha = 0.92f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = if (isExpertMode) FontFamily.Monospace else FontFamily.Default,
                        letterSpacing = 0.2.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (readiness.status != BackendReadinessStatus.UNKNOWN || isExpertMode) {
                    Box(modifier = Modifier.padding(vertical = 10.dp)) {
                        ReadinessStatusBadge(readiness = readiness, isEnglish = isEnglish, inFailureBanner = false)
                    }
                }

                if (isExpertMode || isAdminOperator) {
                    val quota = breakerTelemetry.quota
                    if (isExpertMode && quota != null && quota.hasRpmData) {
                        Text(
                            text = "${quota.remaining ?: "?"}/${quota.limit ?: "?"}",
                            color = OmnisStyleSheet.Colors.CyanAccent,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .padding(vertical = 12.dp)
                                .testTag("rate_limit_quota_detail")
                        )
                    }
                    if (isExpertMode) {
                        Surface(
                            color = OmnisStyleSheet.Colors.CyanAccent.copy(alpha = 0.15f),
                            shape = OmnisStyleSheet.Shapes.card,
                            border = BorderStroke(0.5.dp, OmnisStyleSheet.Colors.CyanAccent.copy(alpha = 0.4f)),
                            modifier = Modifier.padding(vertical = 10.dp)
                        ) {
                            Text(
                                text = "${activePersona ?: "O.M.N.I.S."} | S=${OmnisCzechFormatter.decimal(systemEntropy, 2)}",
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
                    }
                    IconButton(
                        onClick = triggerReadinessRecheck,
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("readiness_recheck_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = if (isEnglish) "Recheck readiness" else "Ověřit připravenost",
                            tint = OmnisStyleSheet.Colors.TextMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    IconButton(
                        onClick = { showCascadeDialog = true },
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("cascade_details_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = if (isEnglish) "Cascade details" else "Detaily kaskády",
                            tint = OmnisStyleSheet.Colors.TextMuted,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun omnisPanelDarkOrDialog(): Color = OmnisStyleSheet.Colors.DialogBackground

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TierAttemptsSection(
    tierAttempts: List<TierAttemptTelemetry>,
    expanded: Boolean,
    copied: Boolean,
    isEnglish: Boolean,
    onToggleExpand: () -> Unit,
    onCopyDiagnostics: () -> Unit
) {
    Surface(
        shape = OmnisStyleSheet.Shapes.small,
        color = Color.Black.copy(alpha = 0.25f),
        border = BorderStroke(0.8.dp, OmnisStyleSheet.Colors.BorderMuted),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cascade_tier_attempts_card")
    ) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TextButton(
                    onClick = onToggleExpand,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("cascade_tier_attempts_toggle"),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (isEnglish) {
                            "Attempted tiers (${tierAttempts.size})"
                        } else {
                            "Vyzkoušené tiery (${tierAttempts.size})"
                        },
                        color = OmnisStyleSheet.Colors.CyanAccent,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = OmnisStyleSheet.Colors.CyanAccent,
                        modifier = Modifier.size(16.dp)
                    )
                }

                TextButton(
                    onClick = onCopyDiagnostics,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("copy_cascade_diagnostics_button"),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = null,
                        tint = OmnisStyleSheet.Colors.TextSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = when {
                            copied && isEnglish -> "Copied"
                            copied -> "Zkopírováno"
                            isEnglish -> "Copy diagnostics"
                            else -> "Kopírovat diagnostiku"
                        },
                        color = if (copied) OmnisStyleSheet.Colors.SuccessEmerald else OmnisStyleSheet.Colors.TextSecondary,
                        fontSize = 10.sp,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            if (!expanded) {
                Text(
                    text = tierAttempts.joinToString(" • ") { attempt ->
                        val statusStr = attempt.httpStatus?.let { "HTTP $it" } ?: (attempt.errorCode ?: "ERR")
                        "Tier ${attempt.tierIndex}: ${attempt.modelId} ($statusStr)"
                    },
                    color = OmnisStyleSheet.Colors.TextMuted,
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    fontFamily = FontFamily.Monospace
                )
            } else {
                tierAttempts.forEach { attempt ->
                    Surface(
                        shape = OmnisStyleSheet.Shapes.small,
                        color = OmnisStyleSheet.Colors.PanelBackground,
                        border = BorderStroke(0.5.dp, OmnisStyleSheet.Colors.BorderMuted),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Tier ${attempt.tierIndex} • ${attempt.provider} • ${attempt.modelId}",
                                color = Color.White,
                                fontSize = 10.5.sp,
                                lineHeight = 14.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = "Slot: ${attempt.slotAlias.ifBlank { "—" }} | HTTP: ${attempt.httpStatus ?: "—"} | Latence: ${attempt.latencyMs} ms",
                                color = OmnisStyleSheet.Colors.CyanAccent,
                                fontSize = 9.5.sp,
                                lineHeight = 13.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            if (!attempt.errorDetail.isNullOrBlank()) {
                                Text(
                                    text = com.example.api.OmnisGeminiClient.sanitizeDiagnosticSnippet(attempt.errorDetail),
                                    color = OmnisStyleSheet.Colors.WarningAmber,
                                    fontSize = 9.5.sp,
                                    lineHeight = 13.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun buildDiagnosticCopyPayload(
    headerTitle: String,
    summaryText: String,
    readiness: BackendReadiness,
    tierAttempts: List<TierAttemptTelemetry>
): String = buildString {
    appendLine("=== OMNIS DIAGNOSTIKA KASKÁDY ===")
    appendLine(com.example.api.OmnisGeminiClient.sanitizeDiagnosticSnippet(headerTitle, 180))
    appendLine("Infra (/readyz): ${readiness.status.name} (DB=${readiness.databaseHealthy}, Vault=${readiness.vaultLoaded}, Migrations=${readiness.migrationsApplied})")
    appendLine(com.example.api.OmnisGeminiClient.sanitizeDiagnosticSnippet(summaryText, 400))
    if (tierAttempts.isNotEmpty()) {
        appendLine("--- Vyzkoušené tiery ---")
        tierAttempts.forEach { t ->
            val safeDetail = com.example.api.OmnisGeminiClient.sanitizeDiagnosticSnippet(t.errorDetail ?: "-", 220)
            appendLine("Tier ${t.tierIndex} [${t.provider}] model=${t.modelId} slot=${t.slotAlias} http=${t.httpStatus ?: "-"} code=${t.errorCode ?: "-"} latency=${t.latencyMs}ms detail=$safeDetail")
        }
    }
}

@Composable
private fun RateLimitCooldownPill(
    remainingSeconds: Long,
    isEnglish: Boolean,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.testTag("rate_limit_cooldown_pill"),
        color = OmnisStyleSheet.Colors.WarningAmber.copy(alpha = 0.16f),
        shape = OmnisStyleSheet.Shapes.pill,
        border = BorderStroke(1.dp, OmnisStyleSheet.Colors.WarningAmber.copy(alpha = 0.65f))
    ) {
        Text(
            text = if (isEnglish) {
                "Rate limit active — retry in ${remainingSeconds}s"
            } else {
                "Limit požadavků aktivní — opakování za $remainingSeconds s"
            },
            color = OmnisStyleSheet.Colors.WarningAmber,
            fontSize = 10.5.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
internal fun ReadinessStatusBadge(
    readiness: BackendReadiness,
    isEnglish: Boolean,
    inFailureBanner: Boolean = false,
    modifier: Modifier = Modifier
) {
    val (color, label) = when (readiness.status) {
        BackendReadinessStatus.READY -> {
            val text = when {
                inFailureBanner && readiness.legacyHealthFallbackUsed -> "Infra (/healthz fallback): OK"
                inFailureBanner -> "Infra (/readyz): OK"
                readiness.legacyHealthFallbackUsed -> "Infra (/healthz): OK"
                else -> "Infra (/readyz): OK"
            }
            OmnisStyleSheet.Colors.SuccessEmerald to text
        }
        BackendReadinessStatus.DEGRADED_503 -> OmnisStyleSheet.Colors.WarningAmber to "Infra (/readyz): DEGRADED 503"
        BackendReadinessStatus.UNREACHABLE -> OmnisStyleSheet.Colors.ErrorRose to if (isEnglish) "Infra: UNREACHABLE" else "Infra: NEDOSTUPNÉ"
        BackendReadinessStatus.UNKNOWN -> OmnisStyleSheet.Colors.TextMuted to if (isEnglish) "Infra: UNKNOWN" else "Infra: NEZNÁMÝ"
    }

    Surface(
        modifier = modifier.testTag("readiness_status_badge"),
        color = color.copy(alpha = 0.15f),
        shape = OmnisStyleSheet.Shapes.small,
        border = BorderStroke(0.8.dp, color.copy(alpha = 0.55f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Text(
                text = label,
                color = color,
                fontSize = 9.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun ReadinessSubsystemDetails(
    readiness: BackendReadiness,
    isEnglish: Boolean
) {
    fun stateLabel(value: Boolean?): String = when (value) {
        true -> "OK"
        false -> "FAIL"
        null -> if (isEnglish) "UNVERIFIED" else "NEOVĚŘENO"
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = "/readyz: DB=${stateLabel(readiness.databaseHealthy)} | Vault=${stateLabel(readiness.vaultLoaded)} | Migrations=${stateLabel(readiness.migrationsApplied)}",
            color = OmnisStyleSheet.Colors.TextSecondary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace
        )
        if (readiness.legacyHealthFallbackUsed) {
            Text(
                text = if (isEnglish)
                    "Fallback /healthz used after 404 on /readyz — subsystem checks unverified."
                else
                    "Použit záložní /healthz po 404 na /readyz — podsystémy nejsou ověřeny.",
                color = OmnisStyleSheet.Colors.WarningAmber,
                fontSize = 10.sp
            )
        }
        if (readiness.reasons.isNotEmpty()) {
            Text(
                text = "Reasons: ${readiness.reasons.joinToString(", ")}",
                color = OmnisStyleSheet.Colors.WarningAmber,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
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
                "HTTP 429: Server rate limit or quota reached. Automatic cooldown active."
            } else {
                "HTTP 429: Překročen serverový limit požadavků. Probíhá automatický cooldown."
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
