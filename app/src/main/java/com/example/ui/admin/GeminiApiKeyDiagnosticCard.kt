package com.example.ui.admin

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.api.*
import com.example.auth.OmnisAuthService
import com.example.auth.UserRole
import com.example.config.DynamicRuntimeConfigManager
import com.example.config.RemotePromptPolicySpec
import com.example.config.VaultKeySummary
import com.example.ui.theme.*
import kotlinx.coroutines.launch

/**
 * Server Vault & Remote Config Console (Zero-Secret Thin Client).
 * Nahrazuje původní lokální ukládání klíčů šifrovanou správou v PostgreSQL trezoru na backendu,
 * živou rotací/testováním klíčů a správou dynamických feature flagů a systémových promptů.
 */
@Composable
fun GeminiApiKeyDiagnosticCard(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var isRunningPing by remember { mutableStateOf(false) }
    var isVaultLoading by remember { mutableStateOf(false) }
    var showFullLogs by remember { mutableStateOf(true) }
    var showAddKeyForm by remember { mutableStateOf(false) }
    var showFlagsAndPrompts by remember { mutableStateOf(false) }

    val session by OmnisAuthService.currentSession.collectAsStateWithLifecycle()
    val currentUserRole by OmnisAuthService.currentUserRole.collectAsStateWithLifecycle()
    val isAuthenticated by OmnisAuthService.isAuthenticated.collectAsStateWithLifecycle()
    val effectiveRole = session?.role ?: if (isAuthenticated) currentUserRole else UserRole.STANDARD_USER
    val isSignedIn = session != null || isAuthenticated
    val isAdmin = effectiveRole == UserRole.ADMIN_OPERATOR
    val bootstrapConfig by DynamicRuntimeConfigManager.bootstrapConfig.collectAsStateWithLifecycle()
    val adminExecConfig by DynamicRuntimeConfigManager.adminExecutionConfig.collectAsStateWithLifecycle()
    val activeModel by OmnisGeminiClient.activeModel.collectAsStateWithLifecycle()
    val activeKeyName by OmnisGeminiClient.activeKeyName.collectAsStateWithLifecycle()
    val lastOnlineError by OmnisGeminiClient.lastOnlineError.collectAsStateWithLifecycle()
    val report by GeminiDiagnosticService.latestReport.collectAsStateWithLifecycle()
    val logs by GeminiDiagnosticService.pingLogs.collectAsStateWithLifecycle()

    val availableModels = remember(bootstrapConfig, isAdmin, effectiveRole) {
        DynamicRuntimeConfigManager.getUnifiedModels(isAdmin = isAdmin, userRole = effectiveRole.name)
            .map { it.modelId }
            .ifEmpty { listOf("gemini-3.5-flash", "gemini-2.5-flash", "gemini-flash-latest", "gemma4:e4b") }
    }
    var selectedModel by remember(adminExecConfig?.executionModel, availableModels) {
        mutableStateOf(
            adminExecConfig?.executionModel?.takeIf { it in availableModels }
                ?: availableModels.first()
        )
    }

    var vaultKeys by remember { mutableStateOf<List<VaultKeySummary>>(emptyList()) }
    var promptsList by remember { mutableStateOf<List<RemotePromptPolicySpec>>(emptyList()) }
    var vaultStatusFeedback by remember { mutableStateOf<String?>(null) }
    var isSequenceBusy by remember { mutableStateOf(false) }

    // Add / Rotate form fields
    var slotNameInput by remember { mutableStateOf("GEMINI_PRIMARY") }
    var providerInput by remember { mutableStateOf("gemini") }
    var rawKeyInput by remember { mutableStateOf("") }
    var priorityInput by remember { mutableStateOf("10") }

    // Prompt edit state
    var selectedPromptKey by remember { mutableStateOf<String?>(null) }
    var promptDraftText by remember { mutableStateOf("") }

    fun refreshAdminConsole() {
        coroutineScope.launch {
            OmnisGeminiClient.KeyPool.initFromContext(context)
            val token = OmnisAuthService.currentSession.value?.token
            if (!token.isNullOrBlank()) {
                isVaultLoading = true
                DynamicRuntimeConfigManager.hydrateAfterLogin(token)
                if (OmnisAuthService.effectiveRole() == UserRole.ADMIN_OPERATOR) {
                    DynamicRuntimeConfigManager.fetchAdminVaultKeys(token)
                        .onSuccess { vaultKeys = it }
                        .onFailure { vaultStatusFeedback = "Chyba trezoru: ${it.message}" }
                    DynamicRuntimeConfigManager.fetchAdminPrompts(token)
                        .onSuccess { list ->
                            promptsList = list
                            if (selectedPromptKey == null && list.isNotEmpty()) {
                                selectedPromptKey = list.first().policyKey
                                promptDraftText = list.first().contentText
                            }
                        }
                }
                isVaultLoading = false
            }
        }
    }

    LaunchedEffect(session?.token, isAdmin) {
        refreshAdminConsole()
        if (report == null && session?.token != null) {
            isRunningPing = true
            GeminiDiagnosticService.diagnoseApiKey()
            isRunningPing = false
        }
    }

    val effectiveVaultList = remember(vaultKeys, bootstrapConfig) {
        if (vaultKeys.isNotEmpty()) vaultKeys else bootstrapConfig?.adminVaultSummary.orEmpty()
    }
    val activeSlotsCount = effectiveVaultList.count { it.isActive }
    val statusColor by animateColorAsState(
        targetValue = when {
            !isSignedIn -> OmnisAmber
            report?.status == GeminiKeyStatus.VALID_ACTIVE || activeSlotsCount > 0 -> OmnisEmerald
            report?.status == GeminiKeyStatus.NETWORK_ERROR -> OmnisRed
            else -> OmnisCyan
        },
        label = "vaultStatusColor"
    )

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = OmnisPanelDark,
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.8f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("gemini_api_key_diagnostic_card")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // 1. HLAVIČKA ZERO-SECRET TREZORU
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Icon(
                        imageVector = Icons.Default.Security,
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "SERVER VAULT & REMOTE CONFIG (ZERO-SECRET)",
                            color = Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = "Klíče šifrovány v PostgreSQL 17 • Nulová tajemství v APK",
                            color = OmnisTextMuted,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = statusColor.copy(alpha = 0.15f),
                    border = BorderStroke(1.dp, statusColor.copy(alpha = 0.5f))
                ) {
                    Text(
                        text = if (!isSignedIn) "NEPŘIHLÁŠEN"
                        else if (isAdmin) "VAULT: $activeSlotsCount AKTIVNÍ"
                        else "PROXY: AKTIVNÍ",
                        color = statusColor,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 2. INFO PANEL AKTUÁLNÍ KASKÁDY A KVÓT
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = OmnisViolet.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, OmnisViolet.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Text(
                        text = "⚡ Aktivní model proxy: $activeModel",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "🔑 Klíč / režim: $activeKeyName",
                        color = OmnisCyan,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "📦 Vzdálených modelů: ${availableModels.size} | Kvóta: ${bootstrapConfig?.quotas?.dailyRequests ?: 120} req/den | Role: ${if (isSignedIn) effectiveRole.name else "ANON"}",
                        color = OmnisTextMuted,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    if (lastOnlineError != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Poslední chybový log: $lastOnlineError",
                            color = OmnisAmber,
                            fontSize = 8.5.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }

            if (!isAdmin) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Správa šifrovaného trezoru API klíčů, 3-klíčové sekvence, feature flagů a systémových promptů je dostupná pouze pro roli ADMIN_OPERATOR.",
                    color = OmnisTextMuted,
                    fontSize = 9.5.sp,
                    fontFamily = FontFamily.Monospace
                )
            } else {
                Spacer(modifier = Modifier.height(10.dp))

                // 2.5 OVLÁDÁNÍ 3-KLÍČOVÉ SEKVENCE A EXEKUČNÍHO MODELU (AUTO / MANUAL)
                val execCfg = adminExecConfig
                val currentRotMode = execCfg?.keyRotationMode ?: "AUTO"
                val pinnedSlot = execCfg?.pinnedKeySlot
                val activeSlot = execCfg?.activeKeySlot
                val allowFailover = execCfg?.allowFailoverOnManual ?: true
                val canonicalSlots = remember(execCfg, effectiveVaultList) {
                    val base = execCfg?.canonicalSlots?.ifEmpty { DynamicRuntimeConfigManager.CANONICAL_GEMINI_SLOTS }
                        ?: DynamicRuntimeConfigManager.CANONICAL_GEMINI_SLOTS
                    val extra = effectiveVaultList
                        .filter { it.provider.equals("gemini", ignoreCase = true) }
                        .map { it.slotName }
                    (base + extra).distinct()
                }
                val runtimeBySlot = remember(execCfg) {
                    execCfg?.poolRuntime?.associateBy { it.slotName } ?: emptyMap()
                }
                val vaultBySlot = remember(effectiveVaultList) {
                    effectiveVaultList.associateBy { it.slotName }
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = OmnisBgDark,
                    border = BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vault_sequence_controller")
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "3-KLÍČOVÁ SEKVENCE & EXEKUCE",
                                color = OmnisCyan,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = if (currentRotMode == "MANUAL") OmnisAmber.copy(alpha = 0.18f) else OmnisEmerald.copy(alpha = 0.18f),
                                border = BorderStroke(1.dp, if (currentRotMode == "MANUAL") OmnisAmber else OmnisEmerald)
                            ) {
                                Text(
                                    text = if (currentRotMode == "MANUAL") "MANUAL: ${pinnedSlot ?: activeSlot ?: "SLOT"}" else "AUTO FAILOVER",
                                    color = if (currentRotMode == "MANUAL") OmnisAmber else OmnisEmerald,
                                    fontSize = 8.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }

                        // AUTO / MANUAL Mode Toggle
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Button(
                                onClick = {
                                    coroutineScope.launch {
                                        isSequenceBusy = true
                                        DynamicRuntimeConfigManager.updateAdminVaultSequence(
                                            action = "SET_MODE",
                                            mode = "AUTO"
                                        ).onSuccess { cfg ->
                                            vaultStatusFeedback = "✅ Sekvence přepnuta na AUTO (${cfg.activeKeySlot ?: "PRIMARY"})."
                                        }.onFailure { err ->
                                            vaultStatusFeedback = "⚠ Přepnutí AUTO: ${err.message}"
                                        }
                                        isSequenceBusy = false
                                    }
                                },
                                enabled = !isSequenceBusy,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (currentRotMode == "AUTO") OmnisEmerald else OmnisPanelDark,
                                    contentColor = if (currentRotMode == "AUTO") Color.Black else Color.White
                                ),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("vault_mode_auto_button")
                            ) {
                                Text("AUTO SEKVENCE", fontSize = 9.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                            }

                            Button(
                                onClick = {
                                    val targetSlot = pinnedSlot ?: activeSlot ?: canonicalSlots.firstOrNull() ?: "GEMINI_PRIMARY"
                                    coroutineScope.launch {
                                        isSequenceBusy = true
                                        DynamicRuntimeConfigManager.updateAdminVaultSequence(
                                            action = "SET_MODE",
                                            mode = "MANUAL",
                                            slotName = targetSlot
                                        ).onSuccess { cfg ->
                                            vaultStatusFeedback = "✅ Manuální výběr klíče: ${cfg.pinnedKeySlot ?: targetSlot}."
                                        }.onFailure { err ->
                                            vaultStatusFeedback = "⚠ Přepnutí MANUAL: ${err.message}"
                                        }
                                        isSequenceBusy = false
                                    }
                                },
                                enabled = !isSequenceBusy,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (currentRotMode == "MANUAL") OmnisAmber else OmnisPanelDark,
                                    contentColor = if (currentRotMode == "MANUAL") Color.Black else Color.White
                                ),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("vault_mode_manual_button")
                            ) {
                                Text("MANUÁLNÍ VÝBĚR", fontSize = 9.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                            }
                        }

                        // 3-Slot Selector Cards
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            canonicalSlots.forEachIndexed { idx, slotName ->
                                val rt = runtimeBySlot[slotName]
                                val vSummary = vaultBySlot[slotName]
                                val isPinnedHere = currentRotMode == "MANUAL" && pinnedSlot == slotName
                                val isCurrentHere = rt?.isCurrent == true || activeSlot == slotName
                                val statusLabel = rt?.status ?: vSummary?.status ?: "NENASTAVENO"
                                val maskedLabel = rt?.masked ?: vSummary?.maskedPreview ?: "[Prázdný slot]"
                                val borderColor = when {
                                    isPinnedHere -> OmnisAmber
                                    isCurrentHere -> OmnisEmerald
                                    statusLabel.contains("LIMIT") || statusLabel.contains("EXHAUST") -> OmnisRed
                                    else -> OmnisBorderDark
                                }

                                Surface(
                                    onClick = {
                                        coroutineScope.launch {
                                            isSequenceBusy = true
                                            DynamicRuntimeConfigManager.updateAdminVaultSequence(
                                                action = "SET_SLOT",
                                                slotName = slotName,
                                                mode = "MANUAL"
                                            ).onSuccess { cfg ->
                                                vaultStatusFeedback = "🔑 Aktivní klíč uzamčen na ${cfg.pinnedKeySlot ?: slotName}."
                                            }.onFailure { err ->
                                                vaultStatusFeedback = "⚠ Výběr slotu $slotName: ${err.message}"
                                            }
                                            isSequenceBusy = false
                                        }
                                    },
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (isPinnedHere || isCurrentHere) borderColor.copy(alpha = 0.14f) else OmnisPanelDark,
                                    border = BorderStroke(1.dp, borderColor),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("vault_slot_select_$slotName")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "${idx + 1}. $slotName${if (isPinnedHere) " [UZAMČENO]" else if (isCurrentHere) " [AKTIVNÍ]" else ""}",
                                                color = if (isPinnedHere) OmnisAmber else if (isCurrentHere) OmnisEmerald else Color.White,
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                fontFamily = FontFamily.Monospace
                                            )
                                            Text(
                                                text = "$maskedLabel • Stav: $statusLabel${if ((rt?.cooldownRemainingSeconds ?: 0) > 0) " (${rt?.cooldownRemainingSeconds}s)" else ""}",
                                                color = OmnisTextMuted,
                                                fontSize = 8.5.sp,
                                                fontFamily = FontFamily.Monospace
                                            )
                                        }
                                        Icon(
                                            imageVector = if (isPinnedHere) Icons.Default.Lock else Icons.Default.RadioButtonChecked,
                                            contentDescription = "Vybrat slot $slotName",
                                            tint = borderColor,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Rotate Next / Reset Statuses / Failover Toggle
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    coroutineScope.launch {
                                        isSequenceBusy = true
                                        DynamicRuntimeConfigManager.updateAdminVaultSequence(action = "NEXT")
                                            .onSuccess { cfg ->
                                                vaultStatusFeedback = "↻ Rotováno na další klíč: ${cfg.pinnedKeySlot ?: cfg.activeKeySlot ?: "OK"}."
                                            }
                                            .onFailure { err ->
                                                vaultStatusFeedback = "⚠ Rotace klíče: ${err.message}"
                                            }
                                        isSequenceBusy = false
                                    }
                                },
                                enabled = !isSequenceBusy,
                                border = BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.7f)),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("vault_rotate_next_key_button")
                            ) {
                                Text("DALŠÍ KLÍČ ↻", color = OmnisCyan, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                            }

                            OutlinedButton(
                                onClick = {
                                    coroutineScope.launch {
                                        isSequenceBusy = true
                                        DynamicRuntimeConfigManager.updateAdminVaultSequence(action = "RESET_STATUSES")
                                            .onSuccess {
                                                vaultStatusFeedback = "✅ Stavy všech 3 klíčů i circuit breaker resetovány."
                                            }
                                            .onFailure { err ->
                                                vaultStatusFeedback = "⚠ Reset stavů: ${err.message}"
                                            }
                                        isSequenceBusy = false
                                    }
                                },
                                enabled = !isSequenceBusy,
                                border = BorderStroke(1.dp, OmnisEmerald.copy(alpha = 0.7f)),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("vault_reset_statuses_button")
                            ) {
                                Text("OBNOVIT STAVY", color = OmnisEmerald, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Automatický failover při výpadku ručního klíče",
                                color = OmnisTextMuted,
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = allowFailover,
                                onCheckedChange = { newVal ->
                                    coroutineScope.launch {
                                        isSequenceBusy = true
                                        DynamicRuntimeConfigManager.updateAdminVaultSequence(
                                            action = "SET_EXECUTION_CONFIG",
                                            allowFailover = newVal
                                        ).onSuccess {
                                            vaultStatusFeedback = "Failover při ručním výběru: ${if (newVal) "ZAPNUT" else "VYPNUT"}"
                                        }.onFailure { err ->
                                            vaultStatusFeedback = "⚠ Failover: ${err.message}"
                                        }
                                        isSequenceBusy = false
                                    }
                                },
                                modifier = Modifier.testTag("vault_allow_failover_switch")
                            )
                        }

                        HorizontalDivider(color = OmnisBorderDark)

                        // Exact Execution Model Picker
                        Text(
                            text = "EXEKUČNÍ MODEL PRO ADMINA (Sjednocený katalog ${availableModels.size}):",
                            color = OmnisCyan,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            availableModels.chunked(2).forEach { pair ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    pair.forEach { modelId ->
                                        val isModelSelected = selectedModel == modelId
                                        Surface(
                                            onClick = {
                                                selectedModel = modelId
                                                coroutineScope.launch {
                                                    isSequenceBusy = true
                                                    DynamicRuntimeConfigManager.updateAdminVaultSequence(
                                                        action = "SET_EXECUTION_CONFIG",
                                                        executionModel = modelId
                                                    ).onSuccess { cfg ->
                                                        vaultStatusFeedback = "⚡ Exekuční model uložen: ${cfg.executionModel}"
                                                    }.onFailure { err ->
                                                        vaultStatusFeedback = "⚠ Model $modelId: ${err.message}"
                                                    }
                                                    isSequenceBusy = false
                                                }
                                            },
                                            shape = RoundedCornerShape(6.dp),
                                            color = if (isModelSelected) OmnisViolet.copy(alpha = 0.25f) else OmnisPanelDark,
                                            border = BorderStroke(1.dp, if (isModelSelected) OmnisViolet else OmnisBorderDark),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("vault_exec_model_$modelId")
                                        ) {
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)
                                            ) {
                                                Text(
                                                    text = modelId,
                                                    color = if (isModelSelected) Color.White else OmnisTextMuted,
                                                    fontSize = 8.8.sp,
                                                    fontWeight = if (isModelSelected) FontWeight.Bold else FontWeight.Normal,
                                                    fontFamily = FontFamily.Monospace,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                    if (pair.size == 1) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // 3. SEZNAM SLOTŮ V POSTGRESQL TREZORU
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "ŠIFROVANÉ KLÍČE V SERVEROVÉM TREZORU (${effectiveVaultList.size}):",
                        color = OmnisCyan,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    TextButton(
                        onClick = { refreshAdminConsole() },
                        enabled = !isVaultLoading,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = if (isVaultLoading) "NAČÍTÁM..." else "OBNOVIT",
                            color = OmnisCyan,
                            fontSize = 9.5.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                if (effectiveVaultList.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = OmnisBgDark,
                        border = BorderStroke(1.dp, OmnisBorderDark),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "V serverovém trezoru zatím nejsou žádné sloty. Přidejte klíč níže.",
                            color = OmnisTextMuted,
                            fontSize = 9.5.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        effectiveVaultList.forEach { slot ->
                            VaultSlotRow(
                                slot = slot,
                                onToggleActive = {
                                    coroutineScope.launch {
                                        DynamicRuntimeConfigManager.toggleAdminVaultKey(slot.slotName, !slot.isActive)
                                            .onSuccess {
                                                vaultStatusFeedback = "Slot ${slot.slotName} -> ${if (!slot.isActive) "AKTIVNÍ" else "POZASTAVENO"}"
                                                refreshAdminConsole()
                                            }
                                            .onFailure { vaultStatusFeedback = "Chyba přepnutí: ${it.message}" }
                                    }
                                },
                                onTestKey = {
                                    coroutineScope.launch {
                                        vaultStatusFeedback = "Testuji ${slot.slotName} na backendu..."
                                        DynamicRuntimeConfigManager.testAdminVaultKey(slot.slotName)
                                            .onSuccess { (st, detail) ->
                                                vaultStatusFeedback = "Test ${slot.slotName}: $st ($detail)"
                                                refreshAdminConsole()
                                            }
                                            .onFailure { vaultStatusFeedback = "Test selhal: ${it.message}" }
                                    }
                                },
                                onDeleteKey = {
                                    coroutineScope.launch {
                                        DynamicRuntimeConfigManager.deleteAdminVaultKey(slot.slotName)
                                            .onSuccess {
                                                vaultStatusFeedback = "Slot ${slot.slotName} odstraněn ze serverového trezoru."
                                                refreshAdminConsole()
                                            }
                                            .onFailure { vaultStatusFeedback = "Smazání selhalo: ${it.message}" }
                                    }
                                }
                            )
                        }
                    }
                }

                vaultStatusFeedback?.let { msg ->
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = msg,
                        color = OmnisEmerald,
                        fontSize = 9.5.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                // 4. PŘIDÁNÍ / ROTACE KLÍČE NA SERVERU
                OutlinedButton(
                    onClick = { showAddKeyForm = !showAddKeyForm },
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("toggle_add_vault_key_button")
                ) {
                    Icon(
                        imageVector = if (showAddKeyForm) Icons.Default.ExpandLess else Icons.Default.Key,
                        contentDescription = null,
                        tint = OmnisCyan,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (showAddKeyForm) "SKRÝT FORMULÁŘ TREZORU" else "PŘIDAT / ROTOVAT SERVEROVÝ KLÍČ",
                        color = OmnisCyan,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }

                AnimatedVisibility(visible = showAddKeyForm) {
                    val liveValidation = remember(rawKeyInput, slotNameInput) {
                        GeminiDiagnosticService.validateSingleKeyFormat(1, slotNameInput, rawKeyInput)
                    }
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            DynamicRuntimeConfigManager.CANONICAL_GEMINI_SLOTS.forEach { presetSlot ->
                                FilterChip(
                                    selected = slotNameInput == presetSlot,
                                    onClick = {
                                        slotNameInput = presetSlot
                                        providerInput = "gemini"
                                    },
                                    label = {
                                        Text(
                                            presetSlot.removePrefix("GEMINI_"),
                                            fontSize = 8.5.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }

                        OutlinedTextField(
                            value = slotNameInput,
                            onValueChange = { slotNameInput = it },
                            label = { Text("Název slotu (GEMINI_PRIMARY / GEMINI_BACKUP_2 / GEMINI_BACKUP_3)", fontSize = 9.5.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            listOf("gemini", "groq", "openrouter", "gemma4").forEach { prov ->
                                val selected = providerInput == prov
                                FilterChip(
                                    selected = selected,
                                    onClick = { providerInput = prov },
                                    label = { Text(prov.uppercase(), fontSize = 9.sp, fontFamily = FontFamily.Monospace) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }

                        OutlinedTextField(
                            value = rawKeyInput,
                            onValueChange = { rawKeyInput = it },
                            label = { Text("API klíč / Endpoint URL (odešle se do trezoru)", fontSize = 9.5.sp) },
                            placeholder = { Text("AIzaSy... / gsk_... / sk-or-...", fontSize = 10.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (rawKeyInput.isNotBlank() && providerInput == "gemini") {
                            Text(
                                text = "${liveValidation.warningTitle} (${liveValidation.maskedKey})",
                                color = when (liveValidation.warningLevel) {
                                    WarningLevel.OK -> OmnisEmerald
                                    WarningLevel.WARNING -> OmnisAmber
                                    WarningLevel.CRITICAL -> OmnisRed
                                },
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }

                        OutlinedTextField(
                            value = priorityInput,
                            onValueChange = { priorityInput = it.filter { ch -> ch.isDigit() } },
                            label = { Text("Priorita (menší = vyšší priorita)", fontSize = 9.5.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Button(
                            onClick = {
                                coroutineScope.launch {
                                    val prio = priorityInput.toIntOrNull() ?: 100
                                    DynamicRuntimeConfigManager.upsertAdminVaultKey(
                                        slotName = slotNameInput,
                                        provider = providerInput,
                                        rawValue = rawKeyInput,
                                        priority = prio,
                                        isActive = true
                                    ).onSuccess { saved ->
                                        rawKeyInput = ""
                                        vaultStatusFeedback = "✅ Klíč ${saved.slotName} (${saved.maskedPreview}) zašifrován a rotován na serveru!"
                                        refreshAdminConsole()
                                    }.onFailure { err ->
                                        vaultStatusFeedback = "❌ Uložení do trezoru selhalo: ${err.message}"
                                    }
                                }
                            },
                            enabled = slotNameInput.isNotBlank() && rawKeyInput.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(containerColor = OmnisEmerald),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("save_vault_key_button")
                        ) {
                            Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "ZAŠIFROVAT A ULOŽIT DO SERVER VAULTU",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // 5. SERVER FEATURE FLAGY & SYSTÉMOVÉ PROMPTY
                OutlinedButton(
                    onClick = { showFlagsAndPrompts = !showFlagsAndPrompts },
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, OmnisViolet.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("toggle_remote_flags_prompts_button")
                ) {
                    Icon(
                        imageVector = if (showFlagsAndPrompts) Icons.Default.ExpandLess else Icons.Default.Tune,
                        contentDescription = null,
                        tint = OmnisViolet,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (showFlagsAndPrompts) "SKRÝT FLAGY & SERVER PROMPTY" else "SPRÁVA FEATURE FLAGŮ & PROMPTŮ",
                        color = OmnisViolet,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }

                AnimatedVisibility(visible = showFlagsAndPrompts) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                    ) {
                        val flags = bootstrapConfig?.featureFlags.orEmpty()
                        if (flags.isNotEmpty()) {
                            Text(
                                text = "VZDÁLENÉ FEATURE FLAGY:",
                                color = OmnisCyan,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            flags.entries.forEach { (flagKey, flagVal) ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = flagKey,
                                        color = Color.White,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Switch(
                                        checked = flagVal,
                                        onCheckedChange = { newVal ->
                                            coroutineScope.launch {
                                                DynamicRuntimeConfigManager.updateAdminRuntimeFlag(
                                                    section = "feature_flags",
                                                    key = flagKey,
                                                    value = newVal
                                                ).onSuccess {
                                                    vaultStatusFeedback = "Feature flag $flagKey -> $newVal"
                                                }.onFailure {
                                                    vaultStatusFeedback = "Chyba flagu: ${it.message}"
                                                }
                                            }
                                        }
                                    )
                                }
                            }
                        }

                        if (promptsList.isNotEmpty()) {
                            HorizontalDivider(color = OmnisBorderDark)
                            Text(
                                text = "SERVEROVÉ PROMPTY & PERSONY (${promptsList.size}):",
                                color = OmnisCyan,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                promptsList.take(3).forEach { prompt ->
                                    FilterChip(
                                        selected = selectedPromptKey == prompt.policyKey,
                                        onClick = {
                                            selectedPromptKey = prompt.policyKey
                                            promptDraftText = prompt.contentText
                                        },
                                        label = { Text(prompt.policyKey.take(14), fontSize = 8.5.sp) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }
                            selectedPromptKey?.let { activeKey ->
                                OutlinedTextField(
                                    value = promptDraftText,
                                    onValueChange = { promptDraftText = it },
                                    label = { Text("Obsah politiky: $activeKey", fontSize = 9.sp) },
                                    minLines = 2,
                                    maxLines = 4,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Button(
                                    onClick = {
                                        coroutineScope.launch {
                                            DynamicRuntimeConfigManager.updateAdminPrompt(activeKey, promptDraftText)
                                                .onSuccess {
                                                    vaultStatusFeedback = "✅ Serverová politika '$activeKey' aktualizována."
                                                    refreshAdminConsole()
                                                }
                                                .onFailure {
                                                    vaultStatusFeedback = "❌ Aktualizace promptu selhala: ${it.message}"
                                                }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = OmnisViolet),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                ) {
                                    Text(
                                        text = "AKTUALIZOVAT SERVEROVOU POLITIKU",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 6. PING TEST PŘES BACKEND PROXY
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        coroutineScope.launch {
                            isRunningPing = true
                            val slotForPing = if (isAdmin && adminExecConfig?.keyRotationMode == "MANUAL") {
                                adminExecConfig?.pinnedKeySlot
                            } else {
                                null
                            }
                            GeminiDiagnosticService.pingPrimaryModel(selectedModel, slotForPing)
                            GeminiDiagnosticService.diagnoseApiKey()
                            isRunningPing = false
                        }
                    },
                    enabled = !isRunningPing,
                    colors = ButtonDefaults.buttonColors(containerColor = OmnisViolet),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("btn_ping_gemini_primary")
                ) {
                    if (isRunningPing) {
                        CircularProgressIndicator(
                            color = Color.White,
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "TESTUJI PROXY...",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Bolt,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "OTESTOVAT PING KASKÁDY",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                OutlinedButton(
                    onClick = {
                        val idx = availableModels.indexOf(selectedModel)
                        selectedModel = availableModels[(idx + 1).coerceAtLeast(0) % availableModels.size]
                    },
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, OmnisBorderDark),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = selectedModel.removePrefix("gemini-"),
                        color = OmnisCyan,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 7. DIAGNOSTICKÝ LOG PROXY PŘIPOJENÍ
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Terminal,
                        contentDescription = null,
                        tint = OmnisCyan,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "DIAGNOSTICKÝ LOG PROXY (${logs.size})",
                        color = OmnisCyan,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (logs.isNotEmpty()) {
                        IconButton(
                            onClick = { GeminiDiagnosticService.clearLogs() },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteSweep,
                                contentDescription = "Smazat logy",
                                tint = OmnisTextMuted,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = { showFullLogs = !showFullLogs },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = if (showFullLogs) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = "Zobrazit/skrýt log",
                            tint = OmnisTextMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            AnimatedVisibility(visible = showFullLogs) {
                if (logs.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = OmnisBgDark,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Žádné záznamy. Klikněte na 'OTESTOVAT PING KASKÁDY'.",
                            color = OmnisTextMuted,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                } else {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                    ) {
                        logs.take(5).forEach { logEntry ->
                            DiagnosticLogItem(logEntry)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultSlotRow(
    slot: VaultKeySummary,
    onToggleActive: () -> Unit,
    onTestKey: () -> Unit,
    onDeleteKey: () -> Unit
) {
    val slotColor = if (slot.isActive) OmnisEmerald else OmnisAmber
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = OmnisBgDark,
        border = BorderStroke(1.dp, slotColor.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                            .size(8.dp)
                            .background(slotColor, CircleShape)
                    )
                    Text(
                        text = "${slot.slotName} (${slot.provider.uppercase()})",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Text(
                    text = slot.maskedPreview,
                    color = OmnisCyan,
                    fontSize = 9.5.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "Stav: ${slot.status} | Prio: ${slot.priority} | OK: ${slot.successCount} | Chyby: ${slot.failCount}",
                color = OmnisTextMuted,
                fontSize = 8.5.sp,
                fontFamily = FontFamily.Monospace
            )
            slot.lastError?.let { err ->
                Text(
                    text = "Poslední chyba: $err",
                    color = OmnisAmber,
                    fontSize = 8.5.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                TextButton(
                    onClick = onToggleActive,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = if (slot.isActive) "POZASTAVIT" else "AKTIVOVAT",
                        color = OmnisAmber,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                TextButton(
                    onClick = onTestKey,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = "TEST",
                        color = OmnisCyan,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                TextButton(
                    onClick = onDeleteKey,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = "SMAZAT",
                        color = OmnisRed,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Composable
private fun DiagnosticLogItem(entry: GeminiPingLogEntry) {
    val entryColor = when (entry.status) {
        GeminiKeyStatus.VALID_ACTIVE -> OmnisEmerald
        GeminiKeyStatus.CREDITS_DEPLETED_402 -> OmnisAmber
        GeminiKeyStatus.RATE_LIMITED_429 -> OmnisAmber
        GeminiKeyStatus.INVALID_KEY_400_403 -> OmnisRed
        GeminiKeyStatus.SERVER_ERROR_5XX -> OmnisRed
        GeminiKeyStatus.NETWORK_ERROR -> OmnisCyan
        GeminiKeyStatus.NOT_CONFIGURED -> OmnisTextMuted
    }

    Surface(
        shape = RoundedCornerShape(6.dp),
        color = OmnisBgDark,
        border = BorderStroke(1.dp, entryColor.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = entry.timestamp,
                        color = OmnisTextMuted,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = entry.targetEndpoint,
                        color = Color.White,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }

                Surface(
                    shape = RoundedCornerShape(3.dp),
                    color = entryColor.copy(alpha = 0.15f)
                ) {
                    Text(
                        text = entry.statusBadge,
                        color = entryColor,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(3.dp))

            Text(
                text = entry.details,
                color = OmnisTextMuted,
                fontSize = 9.sp,
                fontFamily = FontFamily.Monospace,
                lineHeight = 12.sp
            )

            if (!entry.payloadSnippet.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = "Payload: ${entry.payloadSnippet}",
                    color = OmnisCyan.copy(alpha = 0.8f),
                    fontSize = 8.5.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 2
                )
            }
        }
    }
}
