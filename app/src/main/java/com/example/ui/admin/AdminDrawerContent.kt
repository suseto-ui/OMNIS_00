package com.example.ui.admin

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.auth.OmnisAuthService
import com.example.data.ThreadSummary
import com.example.ui.OmnisTab
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.localization.OmnisStrings
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Striktně administrátorský navigační panel (Admin Drawer).
 * Obsahuje přesně 26 tras ve 4 referenčních sekcích, správu vláken, přepínač náhledu
 * Switch to User (pouze pro serverově ověřeného ADMIN_OPERATOR) a provozní jističe.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdminDrawerContent(
    activeTab: OmnisTab,
    isCircuitBreakerTripped: Boolean,
    isPromptGatewayEnabled: Boolean = true,
    availableThreads: List<ThreadSummary> = emptyList(),
    activeThreadId: String = "",
    allUserNames: List<String> = emptyList(),
    adminSelectedUserFilter: String? = null,
    onTabSelected: (OmnisTab) -> Unit,
    onSelectUserFilter: (String?) -> Unit = {},
    onSelectThread: (threadId: String, title: String) -> Unit = { _, _ -> },
    onCreateNewThread: () -> Unit = {},
    onDeleteThread: (threadId: String) -> Unit = {},
    onRenameThread: (threadId: String, newTitle: String) -> Unit = { _, _ -> },
    onToggleCircuitBreaker: () -> Unit,
    onTogglePromptGateway: () -> Unit = {},
    onSwitchToUser: (() -> Unit)? = null,
    onCloseClick: () -> Unit = {},
    onLogoutClick: () -> Unit,
    onOpenAdminSection: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN
    val session by OmnisAuthService.currentSession.collectAsStateWithLifecycle()
    val canSwitchToUser = OmnisAuthService.isVerifiedAdminOperator() && onSwitchToUser != null

    var threadToRename by remember { mutableStateOf<ThreadSummary?>(null) }
    var renameInputText by remember { mutableStateOf("") }
    var threadToDelete by remember { mutableStateOf<ThreadSummary?>(null) }

    if (threadToRename != null) {
        AlertDialog(
            onDismissRequest = { threadToRename = null },
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = OmnisStrings.drawerRenameTitleAdmin(currentLang),
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { threadToRename = null },
                        modifier = Modifier.testTag("admin_drawer_rename_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = OmnisStrings.drawerCloseCd(currentLang),
                            tint = OmnisTextMuted
                        )
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = OmnisStrings.drawerRenamePromptAdmin(threadToRename?.userName.orEmpty(), currentLang),
                        color = OmnisTextLight,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    OutlinedTextField(
                        value = renameInputText,
                        onValueChange = { renameInputText = it },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = OmnisAmber,
                            unfocusedBorderColor = OmnisBorderDark,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        threadToRename?.let { thread ->
                            if (renameInputText.isNotBlank()) {
                                onRenameThread(thread.threadId, renameInputText.trim())
                            }
                        }
                        threadToRename = null
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = OmnisAmber, contentColor = Color.Black)
                ) {
                    Text(OmnisStrings.drawerSave(currentLang), fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { threadToRename = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(OmnisStrings.drawerCancel(currentLang), color = OmnisTextMuted, fontFamily = FontFamily.Monospace)
                }
            },
            containerColor = OmnisPanelDark
        )
    }

    threadToDelete?.let { pendingDelete ->
        AlertDialog(
            onDismissRequest = { threadToDelete = null },
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = OmnisStrings.drawerDeleteConfirmTitle(currentLang),
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { threadToDelete = null },
                        modifier = Modifier.testTag("admin_drawer_delete_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = OmnisStrings.drawerCloseCd(currentLang),
                            tint = OmnisTextMuted
                        )
                    }
                }
            },
            text = {
                Text(
                    text = OmnisStrings.drawerDeleteConfirmBody(pendingDelete.threadTitle, currentLang),
                    color = OmnisTextLight,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteThread(pendingDelete.threadId)
                        threadToDelete = null
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("admin_drawer_confirm_delete_thread_button"),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)
                ) {
                    Text(OmnisStrings.drawerDeleteAction(currentLang), fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { threadToDelete = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(OmnisStrings.drawerCancel(currentLang), color = OmnisTextMuted, fontFamily = FontFamily.Monospace)
                }
            },
            containerColor = OmnisPanelDark
        )
    }

    ModalDrawerSheet(
        modifier = modifier
            .width(304.dp)
            .fillMaxHeight(),
        drawerContainerColor = OmnisBgDark,
        drawerContentColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            // Hlavička Admin se skutečnou identitou relace a tlačítkem zavření ×
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onTabSelected(OmnisTab.PROFILE) }
                        .padding(vertical = 6.dp, horizontal = 4.dp)
                        .testTag("admin_drawer_profile_header")
                ) {
                    Surface(
                        modifier = Modifier.size(40.dp),
                        shape = CircleShape,
                        color = OmnisAmber.copy(alpha = 0.15f),
                        border = BorderStroke(1.dp, OmnisAmber)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.AdminPanelSettings,
                                contentDescription = null,
                                tint = OmnisAmber,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "OMNIS by Suseto",
                            color = Color.White,
                            fontWeight = FontWeight.Black,
                            fontSize = 14.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = session?.username?.takeIf { it.isNotBlank() } ?: "—",
                                color = OmnisTextLight,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = OmnisAmber.copy(alpha = 0.2f),
                                border = BorderStroke(0.5.dp, OmnisAmber)
                            ) {
                                Text(
                                    text = "ADMIN",
                                    color = OmnisAmber,
                                    fontSize = 8.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                }

                IconButton(
                    onClick = onCloseClick,
                    modifier = Modifier.testTag("drawer_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = OmnisStrings.drawerCloseCd(currentLang),
                        tint = OmnisTextMuted,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            HorizontalDivider(color = OmnisBorderDark, modifier = Modifier.padding(vertical = 6.dp))

            // 1. Sekce: Hlavní moduly (5 položek)
            AdminSectionHeader(OmnisStrings.drawerSectionMain(currentLang))
            AdminDrawerItem(OmnisTab.DASHBOARD, OmnisStrings.tabTitle(OmnisTab.DASHBOARD, currentLang), Icons.Default.Speed, activeTab == OmnisTab.DASHBOARD, OmnisEmerald) { onTabSelected(OmnisTab.DASHBOARD) }
            AdminDrawerItem(OmnisTab.CHAT, OmnisStrings.tabTitle(OmnisTab.CHAT, currentLang), Icons.AutoMirrored.Filled.Chat, activeTab == OmnisTab.CHAT, OmnisCyan) { onTabSelected(OmnisTab.CHAT) }
            AdminDrawerItem(OmnisTab.CAUSAL_SIMULATOR, OmnisStrings.tabTitle(OmnisTab.CAUSAL_SIMULATOR, currentLang), Icons.Default.AccountTree, activeTab == OmnisTab.CAUSAL_SIMULATOR, OmnisCyan) { onTabSelected(OmnisTab.CAUSAL_SIMULATOR) }
            AdminDrawerItem(OmnisTab.DIALECTICS, OmnisStrings.tabTitle(OmnisTab.DIALECTICS, currentLang), Icons.Default.Balance, activeTab == OmnisTab.DIALECTICS, OmnisViolet) { onTabSelected(OmnisTab.DIALECTICS) }
            AdminDrawerItem(OmnisTab.ANALYTICS, OmnisStrings.tabTitle(OmnisTab.ANALYTICS, currentLang), Icons.Default.DonutLarge, activeTab == OmnisTab.ANALYTICS, OmnisViolet) { onTabSelected(OmnisTab.ANALYTICS) }

            HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.45f), modifier = Modifier.padding(vertical = 6.dp))

            // 2. Sekce: Kognitivní systémy (4 položky)
            AdminSectionHeader(OmnisStrings.drawerSectionCognitive(currentLang))
            AdminDrawerItem(OmnisTab.NEXUS, OmnisStrings.tabTitle(OmnisTab.NEXUS, currentLang), Icons.Default.Hub, activeTab == OmnisTab.NEXUS, OmnisCyan) { onTabSelected(OmnisTab.NEXUS) }
            AdminDrawerItem(OmnisTab.MULTI_AGENT_DEBATE, OmnisStrings.tabTitle(OmnisTab.MULTI_AGENT_DEBATE, currentLang), Icons.Default.Forum, activeTab == OmnisTab.MULTI_AGENT_DEBATE, OmnisCyan) { onTabSelected(OmnisTab.MULTI_AGENT_DEBATE) }
            AdminDrawerItem(OmnisTab.SCENARIOS, OmnisStrings.tabTitle(OmnisTab.SCENARIOS, currentLang), Icons.Default.Timeline, activeTab == OmnisTab.SCENARIOS, OmnisEmerald) { onTabSelected(OmnisTab.SCENARIOS) }
            AdminDrawerItem(OmnisTab.TENSOR_OVERSIGHT, OmnisStrings.tabTitle(OmnisTab.TENSOR_OVERSIGHT, currentLang), Icons.Default.VerifiedUser, activeTab == OmnisTab.TENSOR_OVERSIGHT, OmnisEmerald) { onTabSelected(OmnisTab.TENSOR_OVERSIGHT) }

            HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.45f), modifier = Modifier.padding(vertical = 6.dp))

            // 3. Sekce: Pracovní prostor (9 položek včetně PROFILE)
            AdminSectionHeader(OmnisStrings.drawerSectionWorkspace(currentLang))
            AdminDrawerItem(OmnisTab.GOALS, OmnisStrings.tabTitle(OmnisTab.GOALS, currentLang), Icons.Default.Flag, activeTab == OmnisTab.GOALS, OmnisEmerald) { onTabSelected(OmnisTab.GOALS) }
            AdminDrawerItem(OmnisTab.ARTIFACTS, OmnisStrings.tabTitle(OmnisTab.ARTIFACTS, currentLang), Icons.Default.Inventory2, activeTab == OmnisTab.ARTIFACTS, OmnisViolet) { onTabSelected(OmnisTab.ARTIFACTS) }
            AdminDrawerItem(OmnisTab.MEMORY, OmnisStrings.tabTitle(OmnisTab.MEMORY, currentLang), Icons.Default.Psychology, activeTab == OmnisTab.MEMORY, OmnisCyan) { onTabSelected(OmnisTab.MEMORY) }
            AdminDrawerItem(OmnisTab.SYNC_LOGS, OmnisStrings.tabTitle(OmnisTab.SYNC_LOGS, currentLang), Icons.Default.CloudSync, activeTab == OmnisTab.SYNC_LOGS, OmnisCyan) { onTabSelected(OmnisTab.SYNC_LOGS) }
            AdminDrawerItem(OmnisTab.CORE_TELEMETRY, OmnisStrings.tabTitle(OmnisTab.CORE_TELEMETRY, currentLang), Icons.Default.Analytics, activeTab == OmnisTab.CORE_TELEMETRY, OmnisViolet) { onTabSelected(OmnisTab.CORE_TELEMETRY) }
            AdminDrawerItem(OmnisTab.GUIDE, OmnisStrings.tabTitle(OmnisTab.GUIDE, currentLang), Icons.AutoMirrored.Filled.MenuBook, activeTab == OmnisTab.GUIDE, OmnisAmber) { onTabSelected(OmnisTab.GUIDE) }
            AdminDrawerItem(OmnisTab.REPUTATION, OmnisStrings.tabTitle(OmnisTab.REPUTATION, currentLang), Icons.Default.EmojiEvents, activeTab == OmnisTab.REPUTATION, OmnisEmerald) { onTabSelected(OmnisTab.REPUTATION) }
            AdminDrawerItem(OmnisTab.PROFILE, OmnisStrings.tabTitle(OmnisTab.PROFILE, currentLang), Icons.Default.Badge, activeTab == OmnisTab.PROFILE, OmnisCyan) { onTabSelected(OmnisTab.PROFILE) }
            AdminDrawerItem(OmnisTab.SETTINGS, OmnisStrings.tabTitle(OmnisTab.SETTINGS, currentLang), Icons.Default.Settings, activeTab == OmnisTab.SETTINGS, OmnisAmber) { onTabSelected(OmnisTab.SETTINGS) }

            HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.45f), modifier = Modifier.padding(vertical = 6.dp))

            // 4. Sekce: Administrace (8 položek končících APEX_DASHBOARD)
            AdminSectionHeader(OmnisStrings.drawerSectionAdmin(currentLang))
            AdminDrawerItem(OmnisTab.ADMIN, OmnisStrings.tabTitle(OmnisTab.ADMIN, currentLang), Icons.Default.AdminPanelSettings, activeTab == OmnisTab.ADMIN, OmnisAmber) { onTabSelected(OmnisTab.ADMIN) }
            AdminDrawerShortcutItem(
                title = if (isEnglish) "Accounts & IAM" else "Správa účtů & IAM",
                icon = Icons.Default.ManageAccounts,
                tint = OmnisEmerald,
                testTag = "admin_drawer_shortcut_iam_accounts",
                onClick = { onOpenAdminSection("IAM_ACCOUNTS") }
            )
            AdminDrawerShortcutItem(
                title = if (isEnglish) "Account Requests" else "Žádosti o účet",
                icon = Icons.Default.PersonAdd,
                tint = OmnisCyan,
                testTag = "admin_drawer_shortcut_pending_users",
                onClick = { onOpenAdminSection("PENDING_USERS") }
            )
            AdminDrawerItem(OmnisTab.MATRIX, OmnisStrings.tabTitle(OmnisTab.MATRIX, currentLang), Icons.Default.GridOn, activeTab == OmnisTab.MATRIX, OmnisViolet) { onTabSelected(OmnisTab.MATRIX) }
            AdminDrawerItem(OmnisTab.NODES, OmnisStrings.tabTitle(OmnisTab.NODES, currentLang), Icons.Default.Memory, activeTab == OmnisTab.NODES, OmnisAmber) { onTabSelected(OmnisTab.NODES) }
            AdminDrawerItem(OmnisTab.TELEMETRY, OmnisStrings.tabTitle(OmnisTab.TELEMETRY, currentLang), Icons.Default.MonitorHeart, activeTab == OmnisTab.TELEMETRY, OmnisCyan) { onTabSelected(OmnisTab.TELEMETRY) }
            AdminDrawerItem(OmnisTab.TEST_SEMANTIC, OmnisStrings.tabTitle(OmnisTab.TEST_SEMANTIC, currentLang), Icons.Default.Tune, activeTab == OmnisTab.TEST_SEMANTIC, OmnisCyan) { onTabSelected(OmnisTab.TEST_SEMANTIC) }
            AdminDrawerItem(OmnisTab.DEV_PROMPT_LAB, OmnisStrings.tabTitle(OmnisTab.DEV_PROMPT_LAB, currentLang), Icons.Default.Science, activeTab == OmnisTab.DEV_PROMPT_LAB, OmnisAmber) { onTabSelected(OmnisTab.DEV_PROMPT_LAB) }
            AdminDrawerItem(OmnisTab.PRODUCTION_AUDIT, OmnisStrings.tabTitle(OmnisTab.PRODUCTION_AUDIT, currentLang), Icons.Default.FactCheck, activeTab == OmnisTab.PRODUCTION_AUDIT, OmnisEmerald) { onTabSelected(OmnisTab.PRODUCTION_AUDIT) }
            AdminDrawerItem(OmnisTab.APEX_DASHBOARD, OmnisStrings.tabTitle(OmnisTab.APEX_DASHBOARD, currentLang), Icons.Default.Insights, activeTab == OmnisTab.APEX_DASHBOARD, OmnisAmber) { onTabSelected(OmnisTab.APEX_DASHBOARD) }

            HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 8.dp))

            // Sekce: Konverzační vlákna (Admin správa vláken + uživatelský filtr)
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AdminSectionHeader(OmnisStrings.drawerThreadsHeader(availableThreads.size, currentLang))
                Button(
                    onClick = {
                        onCreateNewThread()
                        onTabSelected(OmnisTab.CHAT)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = OmnisAmber.copy(alpha = 0.2f),
                        contentColor = OmnisAmber
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("admin_drawer_new_thread_btn"),
                    border = BorderStroke(0.5.dp, OmnisAmber.copy(alpha = 0.6f))
                ) {
                    Text(OmnisStrings.drawerNewThreadBtn(currentLang), fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                }
            }

            if (allUserNames.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val isAllSelected = adminSelectedUserFilter == null
                    Surface(
                        onClick = { onSelectUserFilter(null) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        color = if (isAllSelected) OmnisAmber.copy(alpha = 0.25f) else OmnisPanelDark,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, if (isAllSelected) OmnisAmber else OmnisBorderDark)
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                            Text(
                                text = OmnisStrings.drawerAllThreadsFilter(currentLang),
                                color = if (isAllSelected) OmnisAmber else OmnisTextMuted,
                                fontSize = 10.sp,
                                fontWeight = if (isAllSelected) FontWeight.Bold else FontWeight.Normal,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }

                    allUserNames.forEach { uName ->
                        val isSelected = adminSelectedUserFilter == uName
                        Surface(
                            onClick = { onSelectUserFilter(uName) },
                            modifier = Modifier.heightIn(min = 48.dp),
                            color = if (isSelected) OmnisCyan.copy(alpha = 0.25f) else OmnisPanelDark,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, if (isSelected) OmnisCyan else OmnisBorderDark)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                                Text(
                                    text = uName,
                                    color = if (isSelected) OmnisCyan else OmnisTextMuted,
                                    fontSize = 10.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            }

            if (availableThreads.isEmpty()) {
                Text(
                    text = OmnisStrings.drawerNoMatchingThreads(currentLang),
                    color = OmnisTextMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                )
            } else {
                availableThreads.take(8).forEach { thread ->
                    val isActive = thread.threadId == activeThreadId
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                            .testTag("admin_drawer_thread_${thread.threadId}"),
                        color = if (isActive) OmnisAmber.copy(alpha = 0.15f) else OmnisPanelDark.copy(alpha = 0.6f),
                        shape = RoundedCornerShape(8.dp),
                        border = if (isActive) BorderStroke(1.dp, OmnisAmber) else BorderStroke(0.5.dp, OmnisBorderDark)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 2.dp, top = 2.dp, bottom = 2.dp, end = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable {
                                        onSelectThread(thread.threadId, thread.threadTitle)
                                        onTabSelected(OmnisTab.CHAT)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (isActive) Icons.Default.ChatBubble else Icons.Default.ChatBubbleOutline,
                                    contentDescription = null,
                                    tint = if (isActive) OmnisAmber else OmnisTextMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = thread.threadTitle,
                                        color = if (isActive) Color.White else OmnisTextLight,
                                        fontSize = 12.sp,
                                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${thread.userName} • ${formatTimestamp(thread.lastTimestamp)} • ${thread.messageCount} ${if (isEnglish) "msgs" else "zpr."}",
                                        color = if (isActive) OmnisAmber.copy(alpha = 0.85f) else OmnisTextMuted,
                                        fontSize = 9.sp,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    renameInputText = thread.threadTitle
                                    threadToRename = thread
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = OmnisStrings.drawerRenameTitle(currentLang),
                                    tint = OmnisTextMuted.copy(alpha = 0.7f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            IconButton(
                                onClick = { threadToDelete = thread },
                                modifier = Modifier.testTag("admin_drawer_delete_thread_${thread.threadId}")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = OmnisStrings.drawerDeleteThread(currentLang),
                                    tint = OmnisTextMuted.copy(alpha = 0.7f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = OmnisBorderDark, modifier = Modifier.padding(vertical = 6.dp))

            // Admin Semantic Gateway Switch
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                color = OmnisPanelDark,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, if (isPromptGatewayEnabled) OmnisCyan else OmnisAmber.copy(alpha = 0.6f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = if (isPromptGatewayEnabled) Icons.Default.Shield else Icons.Default.GppMaybe,
                            contentDescription = null,
                            tint = if (isPromptGatewayEnabled) OmnisCyan else OmnisAmber,
                            modifier = Modifier.size(20.dp)
                        )
                        Column {
                            Text(
                                text = OmnisStrings.drawerSemanticGateway(currentLang),
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = OmnisStrings.drawerSemanticGatewayDesc(isPromptGatewayEnabled, currentLang),
                                color = if (isPromptGatewayEnabled) OmnisCyan else OmnisAmber,
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    Switch(
                        checked = isPromptGatewayEnabled,
                        onCheckedChange = { onTogglePromptGateway() },
                        modifier = Modifier.testTag("admin_drawer_gateway_switch"),
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = OmnisCyan,
                            uncheckedThumbColor = OmnisAmber,
                            checkedTrackColor = OmnisCyan.copy(alpha = 0.3f),
                            uncheckedTrackColor = OmnisAmber.copy(alpha = 0.3f)
                        )
                    )
                }
            }

            // Admin Circuit Breaker Switch
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                color = OmnisPanelDark,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, if (isCircuitBreakerTripped) Color.Red else OmnisAmber)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.PowerSettingsNew,
                            contentDescription = null,
                            tint = if (isCircuitBreakerTripped) Color.Red else OmnisAmber,
                            modifier = Modifier.size(20.dp)
                        )
                        Column {
                            Text(
                                text = OmnisStrings.drawerCircuitBreaker(currentLang),
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = OmnisStrings.drawerCircuitBreakerDesc(isCircuitBreakerTripped, currentLang),
                                color = if (isCircuitBreakerTripped) Color.Red else OmnisEmerald,
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    Switch(
                        checked = !isCircuitBreakerTripped,
                        onCheckedChange = { onToggleCircuitBreaker() },
                        modifier = Modifier.testTag("admin_drawer_breaker_switch"),
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = OmnisEmerald,
                            uncheckedThumbColor = Color.Red,
                            checkedTrackColor = OmnisEmerald.copy(alpha = 0.3f),
                            uncheckedTrackColor = Color.Red.copy(alpha = 0.3f)
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Přepínač klientského náhledu Switch to User výhradně pro serverově ověřeného ADMIN_OPERATOR
            if (canSwitchToUser) {
                OutlinedButton(
                    onClick = { onSwitchToUser?.invoke() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("drawer_switch_to_user_button"),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.7f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = OmnisCyan)
                ) {
                    Icon(Icons.Default.SwitchAccount, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = OmnisStrings.drawerSwitchToUser(currentLang),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            // Patička: Role & Odhlášení
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                color = OmnisCardDark,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, OmnisBorderDark)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(OmnisAmber)
                        )
                        Text(
                            text = OmnisStrings.drawerAdminOperator(currentLang),
                            color = OmnisAmber,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    IconButton(
                        onClick = onLogoutClick,
                        modifier = Modifier.testTag("admin_drawer_logout_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                            contentDescription = OmnisStrings.drawerLogout(currentLang),
                            tint = Color.Red,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

private fun formatTimestamp(timestamp: Long): String {
    return try {
        val sdf = SimpleDateFormat("HH:mm dd.MM.", Locale.getDefault())
        sdf.format(Date(timestamp))
    } catch (e: Exception) {
        android.util.Log.w("AdminDrawerContent", "Neplatný časový údaj vlákna: ${e.javaClass.simpleName}")
        ""
    }
}

@Composable
private fun AdminSectionHeader(text: String) {
    Text(
        text = text,
        color = OmnisTextMuted,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace,
        modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 4.dp)
    )
}

@Composable
private fun AdminDrawerItem(
    tab: OmnisTab,
    title: String,
    icon: ImageVector,
    selected: Boolean,
    tint: Color,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(vertical = 2.dp)
            .testTag("admin_drawer_item_${tab.name.lowercase()}")
            .clickable { onClick() },
        color = if (selected) tint.copy(alpha = 0.15f) else Color.Transparent,
        shape = RoundedCornerShape(8.dp),
        border = if (selected) BorderStroke(1.dp, tint.copy(alpha = 0.5f)) else null
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) tint else OmnisTextMuted,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = title,
                color = if (selected) Color.White else OmnisTextMuted,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AdminDrawerShortcutItem(
    title: String,
    icon: ImageVector,
    tint: Color,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(vertical = 2.dp)
            .testTag(testTag)
            .clickable { onClick() },
        color = tint.copy(alpha = 0.08f),
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(0.5.dp, tint.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = title,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
