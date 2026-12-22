package com.example.ui.user

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.OmnisRecord
import com.example.ui.OmnisNavigationState
import com.example.ui.OmnisSmartHelpDialog
import com.example.ui.OmnisTab
import com.example.ui.OmnisViewModel
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.localization.OmnisStrings
import com.example.ui.theme.OmnisBgDark
import kotlinx.coroutines.launch

/**
 * Hlavní uživatelské rozhraní (User Scaffold & Navigation Layout).
 * Fyzicky a architektonicky izolováno od administrátorského rozhraní.
 */
@Composable
fun UserNavigationLayout(
    viewModel: OmnisViewModel,
    onSpeak: (String) -> Unit,
    onExportPdf: (OmnisRecord) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeTab by viewModel.activeTab.collectAsStateWithLifecycle()
    val canNavigateBack by viewModel.canNavigateBack.collectAsStateWithLifecycle()
    val userExperienceMode by viewModel.userExperienceMode.collectAsStateWithLifecycle()
    val isEcoModeEnabled by viewModel.isEcoModeEnabled.collectAsStateWithLifecycle()
    val records by viewModel.records.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    val inputQuery by viewModel.inputQuery.collectAsStateWithLifecycle()
    val isCloudOnline by viewModel.isCloudRunOnline.collectAsStateWithLifecycle()
    val ocrValidationState by viewModel.ocrValidationState.collectAsStateWithLifecycle()
    val pendingGatewayReview by viewModel.pendingGatewayReview.collectAsStateWithLifecycle()
    val pendingSharePayload by viewModel.pendingSharePayload.collectAsStateWithLifecycle()

    val navState = remember { OmnisNavigationState() }
    val showDeleteConfirm by navState.showDeleteConfirm.collectAsStateWithLifecycle()
    val isActionExecuting by viewModel.isActionExecuting.collectAsStateWithLifecycle()
    val actionLogs by viewModel.actionLogs.collectAsStateWithLifecycle()
    val lastActionResult by viewModel.lastActionResult.collectAsStateWithLifecycle()
    val memoryFragments by viewModel.memoryFragments.collectAsStateWithLifecycle()
    val isConsolidating by viewModel.isConsolidating.collectAsStateWithLifecycle()
    val availableThreads by viewModel.availableThreads.collectAsStateWithLifecycle()
    val activeThreadId by viewModel.activeThreadId.collectAsStateWithLifecycle()
    val activeThreadTitle by viewModel.activeThreadTitle.collectAsStateWithLifecycle()
    val isPreviewingAsUser by viewModel.isPreviewingAsUser.collectAsStateWithLifecycle()

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN
    var showSmartHelp by remember { mutableStateOf(false) }

    // Interaktivní automatický průvodce s možností přeskočení (ukládá stav do SharedPreferences)
    val prefs = remember { context.getSharedPreferences("omnis_tour_prefs", android.content.Context.MODE_PRIVATE) }
    var showTourOverlay by remember {
        mutableStateOf(!prefs.getBoolean("has_completed_tour", false))
    }

    // Sledování nově odemčených odznaků pro zobrazení HUD banneru
    var latestUnlockedBadgeEvent by remember { mutableStateOf<BadgeUnlockEvent?>(null) }
    LaunchedEffect(Unit) {
        BadgeTriggerManager.unlockEvents.collect { event ->
            latestUnlockedBadgeEvent = event
        }
    }

    if (showSmartHelp) {
        OmnisSmartHelpDialog(onDismiss = { showSmartHelp = false })
    }

    var lastBackPressTimestamp by remember { mutableLongStateOf(0L) }

    // Android Hardware / Gesture Back Handling pro uživatele (Plynulý zpětný krok napříč celou aplikací)
    BackHandler(enabled = true) {
        if (drawerState.isOpen) {
            scope.launch { drawerState.close() }
        } else if (viewModel.popTab()) {
            // Úspěšný návrat na předchozí okno / záložku v historii
        } else {
            // Uživatel je na domovské záložce a historie je prázdná -> Ochrana před nechtěným zavřením (Double Back to Exit)
            val now = System.currentTimeMillis()
            if (now - lastBackPressTimestamp < 2000L) {
                (context as? android.app.Activity)?.finish()
            } else {
                lastBackPressTimestamp = now
                android.widget.Toast.makeText(
                    context,
                    OmnisStrings.doubleBackExitPrompt(currentLang),
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    // Share Sheet Bottom Sheet (příjem sdíleného obsahu z jiných aplikací)
    pendingSharePayload?.let { payload ->
        com.example.ui.share.ShareActionBottomSheet(
            payload = payload,
            onInsertIntoChat = viewModel::applyShareToChatInput,
            onSummarizeNow = viewModel::summarizeSharedPayload,
            onExtractOcrOrPdf = viewModel::extractShareOcrOrPdf,
            onAnalyzeRisks = viewModel::analyzeSharedRisks,
            onDismiss = viewModel::dismissPendingShare
        )
    }

    // OCR Validation Dialog
    ocrValidationState?.let { state ->
        com.example.ui.OcrValidationDialog(
            state = state,
            onTextChanged = viewModel::updateOcrValidationText,
            onConfirm = viewModel::confirmOcrValidation,
            onCancel = viewModel::cancelOcrValidation
        )
    }

    // Prompt Gateway Review Modal
    pendingGatewayReview?.let { reviewState ->
        com.example.ui.PromptGatewayReviewModal(
            reviewState = reviewState,
            onConfirmed = { optimizedPrompt -> viewModel.confirmGatewayReview(optimizedPrompt) },
            onBypassWithOriginal = { viewModel.bypassGatewayReview() },
            onDismiss = { viewModel.dismissGatewayReview() }
        )
    }

    // Modal Potvrzení Smazání Historie
    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { navState.setShowDeleteConfirm(false) },
            title = { Text(if (isEnglish) "Confirm deletion" else "Potvrdit smazání") },
            text = {
                Text(
                    if (isEnglish) {
                        "Are you sure you want to clear session history? This removes local records."
                    } else {
                        "Opravdu chcete vymazat historii relace? Tato akce smaže lokální záznamy."
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.clearAllHistory()
                        navState.setShowDeleteConfirm(false)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.Red)
                ) { Text(if (isEnglish) "Delete" else "Smazat", color = Color.White) }
            },
            dismissButton = {
                TextButton(onClick = { navState.setShowDeleteConfirm(false) }) {
                    Text(OmnisStrings.drawerCancel(currentLang))
                }
            }
        )
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            UserDrawerContent(
                activeTab = activeTab,
                availableThreads = availableThreads,
                activeThreadId = activeThreadId,
                userExperienceMode = userExperienceMode,
                isAdminPreviewMode = isPreviewingAsUser,
                onTabSelected = { tab ->
                    viewModel.setTab(tab)
                    scope.launch { drawerState.close() }
                },
                onSelectThread = { threadId, title ->
                    viewModel.selectThread(threadId, title)
                    scope.launch { drawerState.close() }
                },
                onCreateNewThread = {
                    viewModel.createNewThread()
                    scope.launch { drawerState.close() }
                },
                onDeleteThread = { threadId ->
                    viewModel.deleteThread(threadId)
                },
                onRenameThread = { threadId, newTitle ->
                    viewModel.renameThread(threadId, newTitle)
                },
                onSwitchToAdmin = if (isPreviewingAsUser) {
                    {
                        viewModel.switchToAdminView()
                        scope.launch { drawerState.close() }
                    }
                } else {
                    null
                },
                onCloseClick = {
                    scope.launch { drawerState.close() }
                },
                onLogoutClick = {
                    viewModel.logout()
                    scope.launch { drawerState.close() }
                }
            )
        }
    ) {
        @OptIn(ExperimentalLayoutApi::class)
        val isImeVisible = WindowInsets.isImeVisible

        Scaffold(
            topBar = {
                UserTopAppBar(
                    activeTab = activeTab,
                    activeThreadTitle = activeThreadTitle,
                    userExperienceMode = userExperienceMode,
                    isEcoModeEnabled = isEcoModeEnabled,
                    isCloudOnline = isCloudOnline,
                    onToggleUserMode = { viewModel.toggleUserExperienceMode() },
                    onToggleEcoMode = { viewModel.toggleEcoMode() },
                    onMenuClick = { scope.launch { drawerState.open() } },
                    onDeleteHistoryClick = { navState.setShowDeleteConfirm(true) },
                    onNewThreadClick = { viewModel.createNewThread() },
                    onExportPdfClick = {
                        val username = com.example.auth.OmnisAuthService.currentSession.value?.username ?: "operator"
                        com.example.ui.PdfExportEngine.exportThreadToPdf(context, activeThreadTitle.ifBlank { "Vlákno" }, username, records, context.packageName)
                    },
                    onExportMarkdownClick = {
                        val username = com.example.auth.OmnisAuthService.currentSession.value?.username ?: "operator"
                        com.example.ui.PdfExportEngine.exportThreadToMarkdown(context, activeThreadTitle.ifBlank { "Vlákno" }, username, records, context.packageName)
                    },
                    onHelpClick = { showSmartHelp = true },
                    onLogoutClick = { viewModel.logout() },
                    onTabSelected = { viewModel.setTab(it) },
                    canNavigateBack = canNavigateBack || activeTab != OmnisTab.CHAT,
                    onBackClick = { viewModel.popTab() }
                )
            },
            bottomBar = {
                if (!isImeVisible) {
                    com.example.ui.OmnisBottomNavigationBar(
                        activeTab = activeTab,
                        userRole = com.example.auth.UserRole.STANDARD_USER,
                        userExperienceMode = userExperienceMode,
                        onTabSelected = { viewModel.setTab(it) }
                    )
                }
            },
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            containerColor = OmnisBgDark
        ) { innerPadding ->
            Box(modifier = Modifier.fillMaxSize()) {
                UserTabRouter(
                    activeTab = activeTab,
                    records = records,
                    isLoading = isLoading,
                    inputQuery = inputQuery,
                    lastActionResult = lastActionResult,
                    isActionExecuting = isActionExecuting,
                    actionLogs = actionLogs,
                    fragments = memoryFragments,
                    isConsolidating = isConsolidating,
                    onConsolidateMemory = { viewModel.triggerMemoryConsolidation() },
                    onDeleteMemoryFragment = { id -> viewModel.deleteMemoryFragment(id) },
                    onSpeak = onSpeak,
                    onExportPdf = onExportPdf,
                    onRunNexusCollaboration = { query, agents -> viewModel.runNexusCollaboration(query, agents) },
                    viewModel = viewModel,
                    modifier = Modifier
                        .padding(
                            top = innerPadding.calculateTopPadding(),
                            bottom = if (isImeVisible) 0.dp else innerPadding.calculateBottomPadding()
                        )
                        .imePadding()
                )

                // Plovoucí HUD notifikace o nově získaném odznaku
                com.example.ui.components.BadgeUnlockedHudNotification(
                    event = latestUnlockedBadgeEvent,
                    onDismiss = { latestUnlockedBadgeEvent = null },
                    onNavigateToReputation = { viewModel.setTab(OmnisTab.REPUTATION) }
                )

                // Celoobrazovkový interaktivní kybernetický průvodce
                com.example.ui.components.CyberTourOverlay(
                    isVisible = showTourOverlay,
                    onDismissTour = {
                        showTourOverlay = false
                        prefs.edit().putBoolean("has_completed_tour", true).apply()
                    }
                )
            }
        }
    }
}
