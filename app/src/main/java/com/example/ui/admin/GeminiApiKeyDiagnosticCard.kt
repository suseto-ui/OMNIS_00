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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.api.*
import com.example.auth.OmnisAuthService
import com.example.auth.UserRole
import com.example.config.DynamicRuntimeConfigManager
import com.example.config.RemotePromptPolicySpec
import com.example.config.VaultKeySummary
import com.example.ui.common.OmnisCzechFormatter
import com.example.ui.common.VaultProvider
import com.example.ui.common.VaultSelectionMode
import com.example.ui.theme.*
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Server Vault & Remote Config Console (Zero-Secret Thin Client).
 * Nahrazuje lokální ukládání klíčů šifrovanou správou v PostgreSQL 17 Server Vaultu (AES-256-GCM / VAULT_MASTER_KEY),
 * živou rotací/testováním klíčů a správou dynamických feature flagů a systémových promptů.
 */
@OptIn(ExperimentalLayoutApi::class)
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
    var showRotationAdvisory by remember { mutableStateOf(true) }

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

    val modelSpecs = remember(bootstrapConfig, isAdmin, effectiveRole) {
        DynamicRuntimeConfigManager.getUnifiedModels(isAdmin = isAdmin, userRole = effectiveRole.name)
            .ifEmpty { DynamicRuntimeConfigManager.UNIFIED_FALLBACK_MODELS }
    }
    val selectableModels = remember(modelSpecs) {
        modelSpecs.filter { it.isAvailable && it.isReachable }.map { it.modelId }
            .ifEmpty { DynamicRuntimeConfigManager.UNIFIED_FALLBACK_MODELS.map { it.modelId } }
    }
    val activeAdminModelId = remember(adminExecConfig, bootstrapConfig, activeModel, isAdmin, effectiveRole) {
        DynamicRuntimeConfigManager.activeAdminModelId()
    }
    var selectedModel by remember(activeAdminModelId, selectableModels) {
        mutableStateOf(
            activeAdminModelId.takeIf { it in selectableModels }
                ?: selectableModels.first()
        )
    }

    var vaultKeys by remember { mutableStateOf<List<VaultKeySummary>>(emptyList()) }
    var promptsList by remember { mutableStateOf<List<RemotePromptPolicySpec>>(emptyList()) }
    var vaultStatusFeedback by remember { mutableStateOf<String?>(null) }
    var isSequenceBusy by remember { mutableStateOf(false) }

    // Add / Rotate form fields
    var slotNameInput by remember { mutableStateOf("GEMINI_PRIMARY") }
    var selectedProvider by remember { mutableStateOf(VaultProvider.GEMINI) }
    var rawKeyInput by remember { mutableStateOf("") }
    var isSecretVisible by remember { mutableStateOf(false) }
    var endpointUrlInput by remember { mutableStateOf("") }
    var priorityInput by remember { mutableStateOf("10") }

    // Delete confirmation state
    var pendingDeleteSlot by remember { mutableStateOf<String?>(null) }

    // Prompt edit state
    var promptSearchQuery by remember { mutableStateOf("") }
    var selectedPromptKey by remember { mutableStateOf<String?>(null) }
    var promptDraftText by remember { mutableStateOf("") }
    var promptValidationError by remember { mutableStateOf<String?>(null) }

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
                                promptValidationError = null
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
    val vaultCounts = remember(effectiveVaultList) {
        DynamicRuntimeConfigManager.computeVaultCounts(effectiveVaultList)
    }
    val statusColor by animateColorAsState(
        targetValue = when {
            !isSignedIn -> OmnisAmber
            report?.status == GeminiKeyStatus.VALID_ACTIVE || vaultCounts.activeKeyCount > 0 -> OmnisEmerald
            report?.status == GeminiKeyStatus.NETWORK_ERROR -> MaterialTheme.colorScheme.error
            else -> OmnisCyan
        },
        label = "vaultStatusColor"
    )

    // Confirmation dialog for destructive key deletion
    pendingDeleteSlot?.let { slotToDelete ->
        AlertDialog(
            onDismissRequest = { pendingDeleteSlot = null },
            containerColor = OmnisPanelDark,
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Odstranit klíč ze Server Vaultu?",
                        color = MaterialTheme.colorScheme.error,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { pendingDeleteSlot = null },
                        modifier = Modifier.testTag("vault_delete_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Zavřít dialog",
                            tint = OmnisTextMuted
                        )
                    }
                }
            },
            text = {
                Text(
                    text = "Slot '$slotToDelete' bude trvale smazán ze serverového trezoru PostgreSQL 17. Tuto akci nelze vrátit zpět.",
                    color = Color.White,
                    fontSize = 12.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteSlot = null
                        coroutineScope.launch {
                            DynamicRuntimeConfigManager.deleteAdminVaultKey(slotToDelete)
                                .onSuccess {
                                    vaultStatusFeedback = "Slot $slotToDelete odstraněn ze serverového trezoru."
                                    refreshAdminConsole()
                                }
                                .onFailure { vaultStatusFeedback = "Smazání selhalo: ${it.message}" }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("TRVALE SMAZAT", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteSlot = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Zrušit", color = Color.White)
                }
            }
        )
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = OmnisPanelDark,
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.8f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("gemini_api_key_diagnostic_card")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // 1. HLAVIČKA ZERO-SECRET TREZORU (FlowRow brání lámání po znaku)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Icon(
                        imageVector = Icons.Default.Security,
                        contentDescription = "Bezpečnost Server Vaultu",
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
                            text = "Server Vault (AES-256-GCM / VAULT_MASTER_KEY) • Nulová tajemství v APK",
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
                        else if (isAdmin) "VAULT: ${vaultCounts.activeKeyCount}/${vaultCounts.totalKeyCount} AKTIVNÍ"
                        else "PROXY: AKTIVNÍ",
                        color = statusColor,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        softWrap = false,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 2. INFO PANEL AKTUÁLNÍ KASKÁDY A KVÓT (jediný zdroj activeAdminModelId)
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = OmnisViolet.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, OmnisViolet.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "⚡ Aktivní model proxy: $activeAdminModelId",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    if (activeModel.isNotBlank() && activeModel != activeAdminModelId) {
                        Text(
                            text = "Poslední inference klienta: $activeModel",
                            color = OmnisTextMuted,
                            fontSize = 8.5.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Text(
                        text = "🔑 Klíč / režim: $activeKeyName",
                        color = OmnisCyan,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "📦 Modelů v katalogu: ${modelSpecs.size} (dostupných: ${selectableModels.size}) • Kvóta: ${bootstrapConfig?.quotas?.dailyRequests ?: 120} pož./den • Role: ${if (isSignedIn) effectiveRole.name else "ANON"}",
                        color = OmnisTextMuted,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    if (!lastOnlineError.isNullOrBlank()) {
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

                // Jednorázové doporučení k ruční rotaci klíčů (bez zobrazení fragmentů)
                if (showRotationAdvisory) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = OmnisAmber.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, OmnisAmber.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp)
                            .testTag("key_rotation_advisory_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = "Doporučení rotace klíčů",
                                tint = OmnisAmber,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "BEZPEČNOSTNÍ DOPORUČENÍ: RUČNÍ ROTACE KLÍČŮ",
                                    color = OmnisAmber,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                                Text(
                                    text = "Zkontrolujte a ručně rotujte sloty OPENROUTER_PRIMARY, OMNIS_SYNC_PRIMARY a GEMINI_API_KEY po každém exportu snímků.",
                                    color = Color.White.copy(alpha = 0.9f),
                                    fontSize = 9.sp
                                )
                            }
                            IconButton(
                                onClick = { showRotationAdvisory = false },
                                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Skrýt doporučení rotace",
                                    tint = OmnisAmber,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                // 2.5 OVLÁDÁNÍ 3-KLÍČOVÉ SEKVENCE A EXEKUČNÍHO MODELU
                val execCfg = adminExecConfig
                val currentRotMode = execCfg?.keyRotationMode ?: "AUTO"
                val selectionModeEnum = if (currentRotMode.equals("MANUAL", ignoreCase = true)) {
                    VaultSelectionMode.MANUAL_OVERRIDE
                } else {
                    VaultSelectionMode.AUTO_ROTATION
                }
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
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "3-KLÍČOVÁ SEKVENCE & EXEKUCE",
                                color = OmnisCyan,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = if (selectionModeEnum == VaultSelectionMode.MANUAL_OVERRIDE) OmnisAmber.copy(alpha = 0.18f) else OmnisEmerald.copy(alpha = 0.18f),
                                border = BorderStroke(1.dp, if (selectionModeEnum == VaultSelectionMode.MANUAL_OVERRIDE) OmnisAmber else OmnisEmerald)
                            ) {
                                Text(
                                    text = if (selectionModeEnum == VaultSelectionMode.MANUAL_OVERRIDE) {
                                        "${selectionModeEnum.czechLabel} (${pinnedSlot ?: activeSlot ?: "SLOT"})"
                                    } else {
                                        selectionModeEnum.czechLabel
                                    },
                                    color = if (selectionModeEnum == VaultSelectionMode.MANUAL_OVERRIDE) OmnisAmber else OmnisEmerald,
                                    fontSize = 8.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    softWrap = false,
                                    maxLines = 1,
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
                                            vaultStatusFeedback = "✅ ${VaultSelectionMode.AUTO_ROTATION.czechLabel} (${cfg.activeKeySlot ?: "PRIMARY"})."
                                        }.onFailure { err ->
                                            vaultStatusFeedback = "⚠ Přepnutí režimu: ${err.message}"
                                        }
                                        isSequenceBusy = false
                                    }
                                },
                                enabled = !isSequenceBusy,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (selectionModeEnum == VaultSelectionMode.AUTO_ROTATION) OmnisEmerald else OmnisPanelDark,
                                    contentColor = if (selectionModeEnum == VaultSelectionMode.AUTO_ROTATION) Color.Black else Color.White
                                ),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("vault_mode_auto_button")
                            ) {
                                Text("AUTO ROTACE", fontSize = 9.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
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
                                            vaultStatusFeedback = "✅ ${VaultSelectionMode.MANUAL_OVERRIDE.czechLabel}: ${cfg.pinnedKeySlot ?: targetSlot}."
                                        }.onFailure { err ->
                                            vaultStatusFeedback = "⚠ Přepnutí režimu: ${err.message}"
                                        }
                                        isSequenceBusy = false
                                    }
                                },
                                enabled = !isSequenceBusy,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (selectionModeEnum == VaultSelectionMode.MANUAL_OVERRIDE) OmnisAmber else OmnisPanelDark,
                                    contentColor = if (selectionModeEnum == VaultSelectionMode.MANUAL_OVERRIDE) Color.Black else Color.White
                                ),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("vault_mode_manual_button")
                            ) {
                                Text("RUČNÍ VÝBĚR", fontSize = 9.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                            }
                        }

                        // 3-Slot Selector Cards
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            canonicalSlots.forEachIndexed { idx, slotName ->
                                val rt = runtimeBySlot[slotName]
                                val vSummary = vaultBySlot[slotName]
                                val isPinnedHere = selectionModeEnum == VaultSelectionMode.MANUAL_OVERRIDE && pinnedSlot == slotName
                                val isCurrentHere = rt?.isCurrent == true || activeSlot == slotName
                                val statusLabel = rt?.status ?: vSummary?.status ?: "NENASTAVENO"
                                val rawMasked = rt?.masked ?: vSummary?.maskedPreview ?: ""
                                val maskedLabel = if (rawMasked.isBlank()) "[Prázdný slot]" else OmnisCzechFormatter.maskTailOnly(rawMasked)
                                val borderColor = when {
                                    isPinnedHere -> OmnisAmber
                                    isCurrentHere -> OmnisEmerald
                                    statusLabel.contains("LIMIT") || statusLabel.contains("EXHAUST") -> MaterialTheme.colorScheme.error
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
                                                text = "$maskedLabel • Stav: $statusLabel${if ((rt?.cooldownRemainingSeconds ?: 0) > 0) " (${rt?.cooldownRemainingSeconds} s)" else ""}",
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

                        // Rotate Next / Reset Statuses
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
                                                vaultStatusFeedback = "✅ Stavy všech klíčů i jistič kaskády byly obnoveny."
                                            }
                                            .onFailure { err ->
                                                vaultStatusFeedback = "⚠ Obnova stavů: ${err.message}"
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
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = OmnisCyan,
                                    checkedTrackColor = OmnisCyan.copy(alpha = 0.3f)
                                ),
                                modifier = Modifier.testTag("vault_allow_failover_switch")
                            )
                        }

                        HorizontalDivider(color = OmnisBorderDark)

                        // Exact Execution Model Picker (FlowRow bez oříznutí názvů modelů)
                        Text(
                            text = "EXEKUČNÍ MODEL PRO ADMINA (Živý katalog ${modelSpecs.size}):",
                            color = OmnisCyan,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            modelSpecs.forEach { spec ->
                                val isSelectable = spec.isAvailable && spec.isReachable
                                val isModelSelected = activeAdminModelId == spec.modelId || selectedModel == spec.modelId
                                val borderColor = when {
                                    !isSelectable -> MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
                                    isModelSelected -> OmnisViolet
                                    else -> OmnisBorderDark
                                }
                                Surface(
                                    onClick = {
                                        if (!isSelectable) {
                                            vaultStatusFeedback = "⚠ Model ${spec.modelId} je nedostupný: ${spec.unavailableReason ?: "endpoint není nakonfigurován"}."
                                            return@Surface
                                        }
                                        selectedModel = spec.modelId
                                        coroutineScope.launch {
                                            isSequenceBusy = true
                                            DynamicRuntimeConfigManager.updateAdminVaultSequence(
                                                action = "SET_EXECUTION_CONFIG",
                                                executionModel = spec.modelId
                                            ).onSuccess { cfg ->
                                                vaultStatusFeedback = "⚡ Exekuční model uložen: ${cfg.executionModel}"
                                            }.onFailure { err ->
                                                vaultStatusFeedback = "⚠ Model ${spec.modelId}: ${err.message}"
                                            }
                                            isSequenceBusy = false
                                        }
                                    },
                                    enabled = isSelectable,
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (isModelSelected && isSelectable) OmnisViolet.copy(alpha = 0.25f) else OmnisPanelDark,
                                    border = BorderStroke(1.dp, borderColor),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("vault_exec_model_${spec.modelId}")
                                ) {
                                    Column(
                                        verticalArrangement = Arrangement.Center,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text(
                                            text = spec.modelId,
                                            color = if (!isSelectable) OmnisTextMuted else if (isModelSelected) Color.White else OmnisTextLight,
                                            fontSize = 9.5.sp,
                                            fontWeight = if (isModelSelected) FontWeight.Bold else FontWeight.Normal,
                                            fontFamily = FontFamily.Monospace,
                                            softWrap = false,
                                            maxLines = 1
                                        )
                                        if (!isSelectable) {
                                            Text(
                                                text = spec.unavailableReason ?: "Nedostupný",
                                                color = MaterialTheme.colorScheme.error,
                                                fontSize = 8.sp,
                                                fontFamily = FontFamily.Monospace
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // 3. SEZNAM SLOTŮ V POSTGRESQL TREZORU (sjednotěný počet z computeVaultCounts)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "ŠIFROVANÉ KLÍČE V SERVEROVÉM TREZORU (${vaultCounts.totalKeyCount} celkem • ${vaultCounts.activeKeyCount} aktivních):",
                        color = OmnisCyan,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    TextButton(
                        onClick = { refreshAdminConsole() },
                        enabled = !isVaultLoading,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = if (isVaultLoading) "NAČÍTÁM…" else "OBNOVIT",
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
                                                vaultStatusFeedback = "Slot ${slot.slotName} → ${if (!slot.isActive) "AKTIVNÍ" else "POZASTAVENO"}"
                                                refreshAdminConsole()
                                            }
                                            .onFailure { vaultStatusFeedback = "Chyba přepnutí: ${it.message}" }
                                    }
                                },
                                onTestKey = {
                                    coroutineScope.launch {
                                        vaultStatusFeedback = "Testuji ${slot.slotName} na backendu…"
                                        DynamicRuntimeConfigManager.testAdminVaultKey(slot.slotName)
                                            .onSuccess { (st, detail) ->
                                                vaultStatusFeedback = "Test ${slot.slotName}: $st ($detail)"
                                                refreshAdminConsole()
                                            }
                                            .onFailure { vaultStatusFeedback = "Test selhal: ${it.message}" }
                                    }
                                },
                                onDeleteKey = {
                                    pendingDeleteSlot = slot.slotName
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
                    val trimmedEndpoint = endpointUrlInput.trim()
                    val isEndpointValid = trimmedEndpoint.isBlank() ||
                        trimmedEndpoint.startsWith("https://", ignoreCase = true)

                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            (DynamicRuntimeConfigManager.CANONICAL_GEMINI_SLOTS + "OMNIS_SYNC_PRIMARY").forEach { presetSlot ->
                                FilterChip(
                                    selected = slotNameInput == presetSlot,
                                    onClick = {
                                        slotNameInput = presetSlot
                                        selectedProvider = if (presetSlot.contains("SYNC")) VaultProvider.SYNC else VaultProvider.GEMINI
                                    },
                                    label = {
                                        Text(
                                            presetSlot,
                                            fontSize = 8.5.sp,
                                            fontFamily = FontFamily.Monospace,
                                            softWrap = false,
                                            maxLines = 1
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }

                        OutlinedTextField(
                            value = slotNameInput,
                            onValueChange = { slotNameInput = it },
                            label = { Text("Název slotu", maxLines = 1) },
                            supportingText = {
                                Text("Např. GEMINI_PRIMARY, GEMINI_BACKUP_2, OMNIS_SYNC_PRIMARY", fontSize = 9.sp)
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        // Sjednocený enum poskytovatelů VaultProvider (cloud + SYNC)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            VaultProvider.entries.forEach { prov ->
                                FilterChip(
                                    selected = selectedProvider == prov,
                                    onClick = { selectedProvider = prov },
                                    label = {
                                        Text(
                                            prov.name,
                                            fontSize = 9.sp,
                                            fontFamily = FontFamily.Monospace,
                                            softWrap = false,
                                            maxLines = 1
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }

                        // Oddělené maskované pole pro API klíč / token
                        OutlinedTextField(
                            value = rawKeyInput,
                            onValueChange = { rawKeyInput = it },
                            label = { Text("API klíč / tajný token", maxLines = 1) },
                            placeholder = { Text("Vložte tajný klíč nebo token…", fontSize = 10.sp) },
                            visualTransformation = if (isSecretVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(
                                    onClick = { isSecretVisible = !isSecretVisible },
                                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isSecretVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = if (isSecretVisible) "Skrýt klíč" else "Zobrazit klíč",
                                        tint = OmnisCyan
                                    )
                                }
                            },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("vault_api_key_input")
                        )

                        // Samostatné pole pro volitelný Endpoint URL (https://)
                        OutlinedTextField(
                            value = endpointUrlInput,
                            onValueChange = { endpointUrlInput = it },
                            label = { Text("Endpoint URL (volitelné, https://)", maxLines = 1) },
                            placeholder = { Text("https://api.example.com/v1", fontSize = 10.sp) },
                            isError = !isEndpointValid,
                            supportingText = {
                                if (!isEndpointValid) {
                                    Text("Zadejte platnou adresu začínající na https://", color = MaterialTheme.colorScheme.error, fontSize = 9.sp)
                                } else {
                                    Text("Vyžadováno pouze pro vlastní cloudový HTTPS endpoint (např. OMNIS Sync).", fontSize = 9.sp)
                                }
                            },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("vault_endpoint_url_input")
                        )

                        if (rawKeyInput.isNotBlank() && selectedProvider == VaultProvider.GEMINI) {
                            Text(
                                text = "${liveValidation.warningTitle} (${OmnisCzechFormatter.maskTailOnly(rawKeyInput)})",
                                color = when (liveValidation.warningLevel) {
                                    WarningLevel.OK -> OmnisEmerald
                                    WarningLevel.WARNING -> OmnisAmber
                                    WarningLevel.CRITICAL -> MaterialTheme.colorScheme.error
                                },
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }

                        OutlinedTextField(
                            value = priorityInput,
                            onValueChange = { priorityInput = it.filter { ch -> ch.isDigit() } },
                            label = { Text("Priorita (menší číslo = vyšší priorita)", maxLines = 1) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Button(
                            onClick = {
                                coroutineScope.launch {
                                    val prio = priorityInput.toIntOrNull() ?: 100
                                    val normalizedSlot = DynamicRuntimeConfigManager.normalizeSlotAlias(slotNameInput)
                                    DynamicRuntimeConfigManager.upsertAdminVaultKey(
                                        slotName = normalizedSlot,
                                        provider = selectedProvider.name.lowercase(),
                                        rawValue = rawKeyInput.trim(),
                                        priority = prio,
                                        isActive = true,
                                        endpointUrl = trimmedEndpoint.takeIf { it.isNotBlank() }
                                    ).onSuccess { saved ->
                                        rawKeyInput = ""
                                        endpointUrlInput = ""
                                        vaultStatusFeedback = "✅ Klíč ${saved.slotName} (${OmnisCzechFormatter.maskTailOnly(saved.maskedPreview)}) zašifrován a rotován na serveru!"
                                        refreshAdminConsole()
                                    }.onFailure { err ->
                                        vaultStatusFeedback = "❌ Uložení do trezoru selhalo: ${err.message}"
                                    }
                                }
                            },
                            enabled = slotNameInput.isNotBlank() &&
                                rawKeyInput.isNotBlank() &&
                                isEndpointValid,
                            colors = ButtonDefaults.buttonColors(containerColor = OmnisEmerald, contentColor = Color.Black),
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

                // 5. SERVER FEATURE FLAGY & VŠECHNY SYSTÉMOVÉ PROMPTY (15)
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
                        text = if (showFlagsAndPrompts) "SKRÝT FLAGY & SERVER PROMPTY" else "SPRÁVA FEATURE FLAGŮ & PROMPTŮ (${promptsList.size})",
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
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = friendlyFlagTitle(flagKey),
                                            color = Color.White,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = flagKey,
                                            color = OmnisTextMuted,
                                            fontSize = 8.5.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                    Switch(
                                        checked = flagVal,
                                        onCheckedChange = { newVal ->
                                            coroutineScope.launch {
                                                DynamicRuntimeConfigManager.updateAdminRuntimeFlag(
                                                    section = "feature_flags",
                                                    key = flagKey,
                                                    value = newVal
                                                ).onSuccess {
                                                    vaultStatusFeedback = "Feature flag $flagKey → $newVal"
                                                }.onFailure {
                                                    vaultStatusFeedback = "Chyba flagu: ${it.message}"
                                                }
                                            }
                                        },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = OmnisCyan,
                                            checkedTrackColor = OmnisCyan.copy(alpha = 0.3f)
                                        ),
                                        modifier = Modifier.testTag("flag_switch_$flagKey")
                                    )
                                }
                            }
                        }

                        if (promptsList.isNotEmpty()) {
                            HorizontalDivider(color = OmnisBorderDark)
                            val filteredPrompts = remember(promptsList, promptSearchQuery) {
                                val q = promptSearchQuery.trim().lowercase()
                                if (q.isBlank()) promptsList
                                else promptsList.filter {
                                    it.policyKey.lowercase().contains(q) ||
                                        it.title.lowercase().contains(q) ||
                                        it.category.lowercase().contains(q)
                                }
                            }
                            Text(
                                text = "SERVEROVÉ PROMPTY & PERSONY (${filteredPrompts.size} / ${promptsList.size}):",
                                color = OmnisCyan,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )

                            OutlinedTextField(
                                value = promptSearchQuery,
                                onValueChange = { promptSearchQuery = it },
                                label = { Text("Vyhledat politiku nebo personu", maxLines = 1) },
                                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                filteredPrompts.forEachIndexed { idx, prompt ->
                                    FilterChip(
                                        selected = selectedPromptKey == prompt.policyKey,
                                        onClick = {
                                            selectedPromptKey = prompt.policyKey
                                            promptDraftText = prompt.contentText
                                            promptValidationError = null
                                        },
                                        label = {
                                            Text(
                                                text = "${idx + 1}. ${prompt.policyKey}",
                                                fontSize = 8.5.sp,
                                                fontFamily = FontFamily.Monospace,
                                                softWrap = false,
                                                maxLines = 1
                                            )
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("vault_prompt_chip_${prompt.policyKey}")
                                    )
                                }
                            }

                            selectedPromptKey?.let { activeKey ->
                                val selectedSpec = promptsList.firstOrNull { it.policyKey == activeKey }
                                if (selectedSpec != null) {
                                    Text(
                                        text = "Kategorie: ${selectedSpec.category} • Verze v${selectedSpec.version} • Název: ${selectedSpec.title}",
                                        color = OmnisTextMuted,
                                        fontSize = 9.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                OutlinedTextField(
                                    value = promptDraftText,
                                    onValueChange = {
                                        promptDraftText = it
                                        promptValidationError = validateStructuredPolicy(activeKey, it)
                                    },
                                    label = { Text("Strukturovaná politika: $activeKey", maxLines = 1) },
                                    isError = promptValidationError != null,
                                    supportingText = {
                                        if (promptValidationError != null) {
                                            Text(promptValidationError.orEmpty(), color = MaterialTheme.colorScheme.error, fontSize = 9.sp)
                                        }
                                    },
                                    minLines = 3,
                                    maxLines = 8,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Button(
                                    onClick = {
                                        val err = validateStructuredPolicy(activeKey, promptDraftText)
                                        if (err != null) {
                                            promptValidationError = err
                                            return@Button
                                        }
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
                                    enabled = promptValidationError == null && promptDraftText.isNotBlank(),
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

            // 6. PING TEST PŘES BACKEND PROXY (zobrazuje celé ID modelu bez oříznutí prefixu)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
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
                        .weight(1f, fill = true)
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
                            text = "TESTUJI PROXY…",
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
                        val idx = selectableModels.indexOf(selectedModel)
                        selectedModel = selectableModels[(idx + 1).coerceAtLeast(0) % selectableModels.size]
                    },
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, OmnisBorderDark),
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = selectedModel,
                        color = OmnisCyan,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        softWrap = false,
                        maxLines = 1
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
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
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
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteSweep,
                                contentDescription = "Smazat diagnostické logy",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = { showFullLogs = !showFullLogs },
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(
                            imageVector = if (showFullLogs) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = "Zobrazit nebo skrýt log",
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
                            text = "Žádné záznamy. Klepněte na 'OTESTOVAT PING KASKÁDY'.",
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

private fun friendlyFlagTitle(flagKey: String): String = when (flagKey) {
    "ai_lab_enabled" -> "Experimentální AI Laboratoř"
    "eco_mode_default" -> "Výchozí režim Eco"
    "prompt_gateway_enabled" -> "Sémantická brána (Human-in-the-Loop)"
    "akge_8d_enabled" -> "Topologické jádro AKGE-8D"
    "sync_outbox_enabled" -> "Synchronizace Outbox (PostgreSQL 17)"
    else -> flagKey.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

private fun validateStructuredPolicy(policyKey: String, content: String): String? {
    val trimmed = content.trim()
    if (trimmed.isBlank()) return "Obsah politiky nesmí být prázdný."
    val requiresJson = policyKey.contains("threshold", ignoreCase = true) ||
        policyKey.contains("rule", ignoreCase = true) ||
        trimmed.startsWith("{") ||
        trimmed.startsWith("[")
    if (requiresJson) {
        try {
            if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONObject(trimmed)
        } catch (e: Exception) {
            return "Neplatná JSON struktura politiky: ${e.localizedMessage ?: "syntaktická chyba"}"
        }
    }
    return null
}

@OptIn(ExperimentalLayoutApi::class)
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
        Column(modifier = Modifier.padding(10.dp)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f, fill = false)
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
                    text = OmnisCzechFormatter.maskTailOnly(slot.maskedPreview),
                    color = OmnisCyan,
                    fontSize = 9.5.sp,
                    fontFamily = FontFamily.Monospace,
                    softWrap = false,
                    maxLines = 1
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Stav: ${slot.status} • Priorita: ${slot.priority} • OK: ${slot.successCount} • Chyby: ${slot.failCount}",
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
            Spacer(modifier = Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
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
                OutlinedButton(
                    onClick = onDeleteKey,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("vault_delete_${slot.slotName}")
                ) {
                    Text(
                        text = "SMAZAT",
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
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
        GeminiKeyStatus.INVALID_KEY_400_403 -> MaterialTheme.colorScheme.error
        GeminiKeyStatus.SERVER_ERROR_5XX -> MaterialTheme.colorScheme.error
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
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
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
                        softWrap = false,
                        maxLines = 1,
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
