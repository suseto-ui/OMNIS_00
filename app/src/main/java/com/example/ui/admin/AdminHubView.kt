package com.example.ui.admin

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.action.ActionPayload
import com.example.action.OrchestrationManager
import com.example.action.ResilienceManager
import com.example.data.OmnisRecord
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminHubView(
    records: List<OmnisRecord>,
    onExecuteAction: (ActionPayload) -> Unit,
    isRunningAction: Boolean,
    actionLogs: List<String>,
    fragments: List<com.example.data.MemoryFragment>,
    isConsolidating: Boolean,
    onConsolidateMemory: () -> Unit,
    onDeleteMemoryFragment: (Long) -> Unit,
    onNavigateToChat: (String) -> Unit,
    onPurgeSyncedRecords: (Int) -> Unit,
    isHealing: Boolean = false,
    selfHealingLogs: List<String> = emptyList(),
    onTriggerHealing: () -> Unit = {},
    syncStatus: com.example.data.CloudSqlSyncManager.SyncStatus = com.example.data.CloudSqlSyncManager.SyncStatus.Idle,
    pendingOutboxCount: Int = 0,
    lastOutboxSyncTimestamp: Long? = null,
    onSyncCloudSql: () -> Unit = {},
    onTestCloudSqlConnection: () -> Unit = {},
    onTestProtectedApi: (withoutToken: Boolean, adminPath: Boolean) -> Unit = { _, _ -> },
    openServerVault: Boolean = false,
    onServerVaultOpened: () -> Unit = {},
    requestedSection: String? = null,
    onRequestedSectionHandled: () -> Unit = {}
) {
    var selectedSection by remember {
        mutableStateOf(
            when {
                !requestedSection.isNullOrBlank() -> requestedSection
                openServerVault -> "VAULT"
                else -> "DB_HEALTH"
            }
        )
    }
    LaunchedEffect(openServerVault, requestedSection) {
        when {
            !requestedSection.isNullOrBlank() -> {
                selectedSection = requestedSection
                onRequestedSectionHandled()
            }
            openServerVault -> {
                selectedSection = "VAULT"
                onServerVaultOpened()
            }
        }
    }

    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN

    val circuitState by ResilienceManager.circuitState.collectAsStateWithLifecycle()
    val isChaosMode by ResilienceManager.isChaosModeEnabled.collectAsStateWithLifecycle()

    val isBatchingEnabled by OrchestrationManager.isSmartBatchingEnabled.collectAsStateWithLifecycle()
    val batchWindow by OrchestrationManager.batchingWindowMs.collectAsStateWithLifecycle()

    val localCount = records.size
    val postgresSyncedCount = remember(records) { records.count { it.isSyncedToPostgres } }
    val unSyncedCount = remember(records) { records.count { !it.isSyncedToPostgres } }

    val rawRole by com.example.auth.OmnisAuthService.currentUserRole.collectAsStateWithLifecycle()
    val isPreviewingAsUser by com.example.auth.OmnisAuthService.isPreviewingAsUser.collectAsStateWithLifecycle()
    val effectiveRole = if (isPreviewingAsUser) com.example.auth.UserRole.STANDARD_USER else rawRole

    if (effectiveRole != com.example.auth.UserRole.ADMIN_OPERATOR) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = if (isEnglish) "Access denied: ADMIN_OPERATOR role required" else "Přístup odepřen: Vyžadována role ADMIN_OPERATOR",
                color = OmnisTextMuted
            )
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OmnisBgDark)
            .navigationBarsPadding()
            .imePadding()
    ) {
        // Horizontal Navigation across all Admin Hub domains (LazyRow with edge content padding)
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                AdminNavChip(
                    title = "DB Health",
                    icon = Icons.Default.Storage,
                    isSelected = selectedSection == "DB_HEALTH",
                    onClick = { selectedSection = "DB_HEALTH" },
                    modifier = Modifier.testTag("admin_hub_chip_db_health")
                )
            }
            item {
                AdminNavChip(
                    title = "Server Vault",
                    icon = Icons.Default.VpnKey,
                    isSelected = selectedSection == "VAULT",
                    onClick = { selectedSection = "VAULT" },
                    modifier = Modifier.testTag("admin_hub_chip_vault")
                )
            }
            item {
                AdminNavChip(
                    title = if (isEnglish) "Accounts & IAM" else "Správa účtů",
                    icon = Icons.Default.ManageAccounts,
                    isSelected = selectedSection == "IAM_ACCOUNTS",
                    onClick = { selectedSection = "IAM_ACCOUNTS" },
                    modifier = Modifier.testTag("admin_hub_chip_iam_accounts")
                )
            }
            item {
                AdminNavChip(
                    title = if (isEnglish) "Requests" else "Žádosti",
                    icon = Icons.Default.PersonAdd,
                    isSelected = selectedSection == "PENDING_USERS",
                    onClick = { selectedSection = "PENDING_USERS" },
                    modifier = Modifier.testTag("admin_hub_chip_pending_users")
                )
            }
            item {
                AdminNavChip(
                    title = if (isEnglish) "Memory" else "Paměť",
                    icon = Icons.Default.Memory,
                    isSelected = selectedSection == "MEMORY",
                    onClick = { selectedSection = "MEMORY" },
                    modifier = Modifier.testTag("admin_hub_chip_memory")
                )
            }
            item {
                AdminNavChip(
                    title = if (isEnglish) "Orchestration" else "Orchestrace",
                    icon = Icons.Default.SettingsSuggest,
                    isSelected = selectedSection == "ORCHESTRATION",
                    onClick = { selectedSection = "ORCHESTRATION" },
                    modifier = Modifier.testTag("admin_hub_chip_orchestration")
                )
            }
            item {
                AdminNavChip(
                    title = "Monitor",
                    icon = Icons.Default.Analytics,
                    isSelected = selectedSection == "OBSERVABILITY",
                    onClick = { selectedSection = "OBSERVABILITY" },
                    modifier = Modifier.testTag("admin_hub_chip_observability")
                )
            }
            item {
                AdminNavChip(
                    title = if (isEnglish) "Stability" else "Stabilita",
                    icon = Icons.Default.Security,
                    isSelected = selectedSection == "STABILITY",
                    onClick = { selectedSection = "STABILITY" },
                    modifier = Modifier.testTag("admin_hub_chip_stability")
                )
            }
            item {
                AdminNavChip(
                    title = if (isEnglish) "Dispatcher" else "Dispečer",
                    icon = Icons.Default.Terminal,
                    isSelected = selectedSection == "DISPATCHER",
                    onClick = { selectedSection = "DISPATCHER" },
                    modifier = Modifier.testTag("admin_hub_chip_dispatcher")
                )
            }
            item {
                AdminNavChip(
                    title = if (isEnglish) "NIS2 Governance" else "NIS2 & NÚKIB",
                    icon = Icons.Default.Policy,
                    isSelected = selectedSection == "NIS2_GOVERNANCE",
                    onClick = { selectedSection = "NIS2_GOVERNANCE" },
                    modifier = Modifier.testTag("admin_hub_chip_nis2_governance")
                )
            }
            item {
                AdminNavChip(
                    title = "AI Act & Stego",
                    icon = Icons.Default.AutoAwesome,
                    isSelected = selectedSection == "AI_ACT_INSPECTOR",
                    onClick = { selectedSection = "AI_ACT_INSPECTOR" },
                    modifier = Modifier.testTag("admin_hub_chip_ai_act_inspector")
                )
            }
            item {
                AdminNavChip(
                    title = if (isEnglish) "Integrity" else "Integrita",
                    icon = Icons.Default.Shield,
                    isSelected = selectedSection == "INTEGRITY",
                    onClick = { selectedSection = "INTEGRITY" },
                    modifier = Modifier.testTag("admin_hub_chip_integrity")
                )
            }
            item {
                AdminNavChip(
                    title = if (isEnglish) "Data Purge" else "Správa Dat",
                    icon = Icons.Default.Delete,
                    isSelected = selectedSection == "PURGE",
                    onClick = { selectedSection = "PURGE" },
                    modifier = Modifier.testTag("admin_hub_chip_purge")
                )
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(bottom = 80.dp)
        ) {
            when (selectedSection) {
                "DB_HEALTH" -> {
                    item {
                        AdminDbHealthCard(
                            localCount = localCount,
                            postgresSyncedCount = postgresSyncedCount,
                            unSyncedCount = unSyncedCount,
                            syncStatus = syncStatus,
                            pendingOutboxCount = pendingOutboxCount,
                            lastOutboxSyncTimestamp = lastOutboxSyncTimestamp,
                            onSyncNow = onSyncCloudSql,
                            onTestConnection = onTestCloudSqlConnection
                        )
                    }
                    item {
                        AdminSqlCipherAndAuthCard(
                            onTestProtectedApi = onTestProtectedApi
                        )
                    }
                    item {
                        AdminLearningLabsCard(isEnglish = isEnglish)
                    }
                }
                "VAULT" -> {
                    item {
                        GeminiApiKeyDiagnosticCard()
                    }
                }
                "IAM_ACCOUNTS" -> {
                    item {
                        AdminIamAccountsSection(
                            onOpenLegacyRequests = { selectedSection = "PENDING_USERS" }
                        )
                    }
                }
                "PENDING_USERS" -> {
                    item {
                        AdminPendingUsersSection()
                    }
                }
                "MEMORY" -> {
                    item {
                        AdminMemoryCard(
                            fragments = fragments,
                            isConsolidating = isConsolidating,
                            onConsolidate = onConsolidateMemory,
                            onDeleteFragment = onDeleteMemoryFragment
                        )
                    }
                }
                "ORCHESTRATION" -> {
                    item {
                        AdminOrchestrationCard(
                            isBatchingEnabled = isBatchingEnabled,
                            batchWindow = batchWindow,
                            onToggleBatching = { OrchestrationManager.toggleSmartBatching(it) },
                            onWindowChange = { OrchestrationManager.setBatchingWindow(it) }
                        )
                    }
                }
                "OBSERVABILITY" -> {
                    item {
                        AdminObservabilityCard()
                    }
                }
                "STABILITY" -> {
                    item {
                        ResilienceStabilityCard(
                            circuitState = circuitState,
                            isChaosMode = isChaosMode,
                            onToggleChaos = { enabled ->
                                onExecuteAction(
                                    ActionPayload(
                                        intent = "manual_resilience_override",
                                        actionId = "resilience_circuit_breaker_audit",
                                        parameters = mapOf("chaos_simulation" to enabled)
                                    )
                                )
                            }
                        )
                    }
                    item {
                        AdminSelfHealingCard(
                            isHealing = isHealing,
                            logs = selfHealingLogs,
                            onTriggerHealing = onTriggerHealing
                        )
                    }
                }
                "DISPATCHER" -> {
                    item {
                        ActionDrivenInteractivePanel(
                            onExecuteAction = onExecuteAction,
                            isRunning = isRunningAction,
                            logs = actionLogs
                        )
                    }
                }
                "NIS2_GOVERNANCE" -> {
                    item {
                        Nis2GovernanceSection()
                    }
                }
                "AI_ACT_INSPECTOR" -> {
                    item {
                        AiActInspectorSection()
                    }
                }
                "INTEGRITY" -> {
                    item {
                        AdminDataIntegrityCard()
                    }
                }
                "PURGE" -> {
                    item {
                        AdminDataPurgeCard(postgresSyncedCount, onPurgeSyncedRecords)
                    }
                }
            }
        }
    }
}

@Composable
fun AdminLearningLabsCard(isEnglish: Boolean = false) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = OmnisBgDark,
        border = BorderStroke(1.dp, OmnisBorderDark),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.Science, contentDescription = null, tint = OmnisAmber, modifier = Modifier.size(18.dp))
                Text(
                    text = "COGNITIVE LEARNING LABS",
                    color = OmnisAmber,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = if (isEnglish) {
                    "Experimental sandbox for tuning cloud LLM cascade parameters and the 8D tensor kernel."
                } else {
                    "Experimentální prostředí pro ladění parametrů cloudové LLM kaskády a 8D tensorového jádra."
                },
                color = OmnisTextMuted,
                fontSize = 11.sp
            )
        }
    }
}
