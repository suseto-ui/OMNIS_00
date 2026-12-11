package com.example.ui.admin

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
 * Obsahuje systémové ovládací prvky, správu vláken všech uživatelů, jističe,
 * kompletní sadu administrátorských a analytických tras i CS/EN lokalizaci.
 */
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
    onLogoutClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN

    var threadToRename by remember { mutableStateOf<ThreadSummary?>(null) }
    var renameInputText by remember { mutableStateOf("") }

    if (threadToRename != null) {
        AlertDialog(
            onDismissRequest = { threadToRename = null },
            title = {
                Text(
                    text = OmnisStrings.drawerRenameTitleAdmin(currentLang),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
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
                    colors = ButtonDefaults.buttonColors(containerColor = OmnisAmber, contentColor = Color.Black)
                ) {
                    Text(OmnisStrings.drawerSave(currentLang), fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                }
            },
            dismissButton = {
                TextButton(onClick = { threadToRename = null }) {
                    Text(OmnisStrings.drawerCancel(currentLang), color = OmnisTextMuted, fontFamily = FontFamily.Monospace)
                }
            },
            containerColor = OmnisPanelDark
        )
    }

    ModalDrawerSheet(
        modifier = modifier
            .width(288.dp)
            .fillMaxHeight(),
        drawerContainerColor = OmnisBgDark,
        drawerContentColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp)
                .verticalScroll(rememberScrollState())
        ) {
            // Hlavička Admin (klikací vstup do profilu operátora)
            val session by com.example.auth.OmnisAuthService.currentSession.collectAsStateWithLifecycle()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onTabSelected(OmnisTab.PROFILE) }
                    .padding(vertical = 8.dp, horizontal = 4.dp)
                    .testTag("admin_drawer_profile_header")
            ) {
                Surface(
                    modifier = Modifier.size(42.dp),
                    shape = CircleShape,
                    color = OmnisAmber.copy(alpha = 0.15f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, OmnisAmber)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.AdminPanelSettings,
                            contentDescription = null,
                            tint = OmnisAmber,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = session?.username ?: "OMNIS by Suseto",
                        color = Color.White,
                        fontWeight = FontWeight.Black,
                        fontSize = 15.sp,
                        fontFamily = FontFamily.Monospace,
                        letterSpacing = 0.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = OmnisStrings.drawerAdminSubtitle(currentLang),
                        color = OmnisAmber,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = OmnisTextMuted,
                    modifier = Modifier.size(16.dp)
                )
            }

            HorizontalDivider(color = OmnisBorderDark, modifier = Modifier.padding(vertical = 6.dp))

            // Sekce: Správa Vláken a Historie (Admin Thread Management)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                AdminSectionHeader(OmnisStrings.drawerManageThreads(availableThreads.size, currentLang))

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
                        .heightIn(min = 36.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("admin_drawer_new_thread_btn"),
                    border = androidx.compose.foundation.BorderStroke(0.5.dp, OmnisAmber.copy(alpha = 0.6f))
                ) {
                    Icon(Icons.Default.Add, contentDescription = OmnisStrings.topBarNewThread(currentLang), modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(OmnisStrings.drawerNewThreadBtn(currentLang), fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                }
            }

            // Filtr podle uživatelů (Admin Filter Selector)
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
                    modifier = Modifier.minimumInteractiveComponentSize(),
                    color = if (isAllSelected) OmnisAmber.copy(alpha = 0.25f) else OmnisPanelDark,
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        if (isAllSelected) OmnisAmber else OmnisBorderDark
                    )
                ) {
                    Text(
                        text = OmnisStrings.drawerAllThreadsFilter(currentLang),
                        color = if (isAllSelected) OmnisAmber else OmnisTextMuted,
                        fontSize = 10.sp,
                        fontWeight = if (isAllSelected) FontWeight.Bold else FontWeight.Normal,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                    )
                }

                allUserNames.forEach { uName ->
                    val isSelected = adminSelectedUserFilter == uName
                    Surface(
                        onClick = { onSelectUserFilter(uName) },
                        modifier = Modifier.minimumInteractiveComponentSize(),
                        color = if (isSelected) OmnisCyan.copy(alpha = 0.25f) else OmnisPanelDark,
                        shape = RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (isSelected) OmnisCyan else OmnisBorderDark
                        )
                    ) {
                        Text(
                            text = "👤 $uName",
                            color = if (isSelected) OmnisCyan else OmnisTextMuted,
                            fontSize = 10.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            // Seznam vláken pro Admina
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
                            .clickable {
                                onSelectThread(thread.threadId, thread.threadTitle)
                                onTabSelected(OmnisTab.CHAT)
                            },
                        color = if (isActive) OmnisAmber.copy(alpha = 0.15f) else OmnisPanelDark.copy(alpha = 0.6f),
                        shape = RoundedCornerShape(8.dp),
                        border = if (isActive) androidx.compose.foundation.BorderStroke(1.dp, OmnisAmber)
                        else androidx.compose.foundation.BorderStroke(0.5.dp, OmnisBorderDark)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (isActive) Icons.Default.ChatBubble else Icons.Default.ChatBubbleOutline,
                                    contentDescription = null,
                                    tint = if (isActive) OmnisAmber else OmnisTextMuted,
                                    modifier = Modifier.size(16.dp)
                                )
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
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Surface(
                                            color = OmnisCyan.copy(alpha = 0.15f),
                                            shape = RoundedCornerShape(3.dp),
                                            border = androidx.compose.foundation.BorderStroke(0.5.dp, OmnisCyan.copy(alpha = 0.4f))
                                        ) {
                                            Text(
                                                text = "👤 ${thread.userName}",
                                                color = OmnisCyan,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                fontFamily = FontFamily.Monospace,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier
                                                    .widthIn(max = 70.dp)
                                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                                            )
                                        }
                                        Text(
                                            text = formatTimestamp(thread.lastTimestamp),
                                            color = OmnisTextMuted,
                                            fontSize = 9.sp,
                                            fontFamily = FontFamily.Monospace,
                                            maxLines = 1
                                        )
                                        Text(
                                            text = if (isEnglish) "• ${thread.messageCount} msgs" else "• ${thread.messageCount} zpr.",
                                            color = if (isActive) OmnisAmber.copy(alpha = 0.8f) else OmnisTextMuted,
                                            fontSize = 9.sp,
                                            fontFamily = FontFamily.Monospace,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                    }
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                IconButton(
                                    onClick = {
                                        renameInputText = thread.threadTitle
                                        threadToRename = thread
                                    },
                                    modifier = Modifier.size(32.dp).minimumInteractiveComponentSize()
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = OmnisStrings.drawerRenameTitle(currentLang),
                                        tint = OmnisTextMuted.copy(alpha = 0.6f),
                                        modifier = Modifier.size(14.dp)
                                    )
                                }

                                IconButton(
                                    onClick = { onDeleteThread(thread.threadId) },
                                    modifier = Modifier.size(32.dp).minimumInteractiveComponentSize()
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = OmnisStrings.drawerDeleteThread(currentLang),
                                        tint = OmnisTextMuted.copy(alpha = 0.6f),
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 8.dp))

            // 1. Sekce: ADMINISTRACE & PROVOZ (Admin-Only Core)
            AdminSectionHeader("🛡️ ${OmnisStrings.drawerSectionAdmin(currentLang)}")

            AdminDrawerItem(
                tab = OmnisTab.ADMIN,
                title = OmnisStrings.tabTitle(OmnisTab.ADMIN, currentLang),
                icon = Icons.Default.AdminPanelSettings,
                selected = activeTab == OmnisTab.ADMIN,
                tint = OmnisAmber,
                onClick = { onTabSelected(OmnisTab.ADMIN) }
            )

            AdminDrawerItem(
                tab = OmnisTab.APEX_DASHBOARD,
                title = OmnisStrings.tabTitle(OmnisTab.APEX_DASHBOARD, currentLang),
                icon = Icons.Default.Insights,
                selected = activeTab == OmnisTab.APEX_DASHBOARD,
                tint = OmnisAmber,
                onClick = { onTabSelected(OmnisTab.APEX_DASHBOARD) }
            )

            AdminDrawerItem(
                tab = OmnisTab.NODES,
                title = OmnisStrings.tabTitle(OmnisTab.NODES, currentLang),
                icon = Icons.Default.Memory,
                selected = activeTab == OmnisTab.NODES,
                tint = OmnisAmber,
                onClick = { onTabSelected(OmnisTab.NODES) }
            )

            AdminDrawerItem(
                tab = OmnisTab.MATRIX,
                title = OmnisStrings.tabTitle(OmnisTab.MATRIX, currentLang),
                icon = Icons.Default.GridOn,
                selected = activeTab == OmnisTab.MATRIX,
                tint = OmnisViolet,
                onClick = { onTabSelected(OmnisTab.MATRIX) }
            )

            AdminDrawerItem(
                tab = OmnisTab.TELEMETRY,
                title = OmnisStrings.tabTitle(OmnisTab.TELEMETRY, currentLang),
                icon = Icons.Default.MonitorHeart,
                selected = activeTab == OmnisTab.TELEMETRY,
                tint = OmnisCyan,
                onClick = { onTabSelected(OmnisTab.TELEMETRY) }
            )

            AdminDrawerItem(
                tab = OmnisTab.DEV_PROMPT_LAB,
                title = OmnisStrings.tabTitle(OmnisTab.DEV_PROMPT_LAB, currentLang),
                icon = Icons.Default.Science,
                selected = activeTab == OmnisTab.DEV_PROMPT_LAB,
                tint = OmnisAmber,
                onClick = { onTabSelected(OmnisTab.DEV_PROMPT_LAB) }
            )

            AdminDrawerItem(
                tab = OmnisTab.TEST_SEMANTIC,
                title = OmnisStrings.tabTitle(OmnisTab.TEST_SEMANTIC, currentLang),
                icon = Icons.Default.Tune,
                selected = activeTab == OmnisTab.TEST_SEMANTIC,
                tint = OmnisCyan,
                onClick = { onTabSelected(OmnisTab.TEST_SEMANTIC) }
            )

            AdminDrawerItem(
                tab = OmnisTab.PRODUCTION_AUDIT,
                title = OmnisStrings.tabTitle(OmnisTab.PRODUCTION_AUDIT, currentLang),
                icon = Icons.Default.FactCheck,
                selected = activeTab == OmnisTab.PRODUCTION_AUDIT,
                tint = OmnisEmerald,
                onClick = { onTabSelected(OmnisTab.PRODUCTION_AUDIT) }
            )

            HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.4f), modifier = Modifier.padding(vertical = 6.dp))

            // 2. Sekce: KONVERZACE & PAMĚŤ
            AdminSectionHeader("💬 ${OmnisStrings.drawerSectionConversation(currentLang)}")

            AdminDrawerItem(
                tab = OmnisTab.CHAT,
                title = OmnisStrings.tabTitle(OmnisTab.CHAT, currentLang),
                icon = Icons.AutoMirrored.Filled.Chat,
                selected = activeTab == OmnisTab.CHAT,
                tint = OmnisCyan,
                onClick = { onTabSelected(OmnisTab.CHAT) }
            )

            AdminDrawerItem(
                tab = OmnisTab.NEXUS,
                title = OmnisStrings.tabTitle(OmnisTab.NEXUS, currentLang),
                icon = Icons.Default.Hub,
                selected = activeTab == OmnisTab.NEXUS,
                tint = OmnisCyan,
                onClick = { onTabSelected(OmnisTab.NEXUS) }
            )

            AdminDrawerItem(
                tab = OmnisTab.MEMORY,
                title = OmnisStrings.tabTitle(OmnisTab.MEMORY, currentLang),
                icon = Icons.Default.Psychology,
                selected = activeTab == OmnisTab.MEMORY,
                tint = OmnisCyan,
                onClick = { onTabSelected(OmnisTab.MEMORY) }
            )

            HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.4f), modifier = Modifier.padding(vertical = 6.dp))

            // 3. Sekce: ANALYTIKA & SIMULACE
            AdminSectionHeader("🔬 ${OmnisStrings.drawerSectionAnalysis(currentLang)}")

            AdminDrawerItem(
                tab = OmnisTab.ANALYTICS,
                title = OmnisStrings.tabTitle(OmnisTab.ANALYTICS, currentLang),
                icon = Icons.Default.DonutLarge,
                selected = activeTab == OmnisTab.ANALYTICS,
                tint = OmnisViolet,
                onClick = { onTabSelected(OmnisTab.ANALYTICS) }
            )

            AdminDrawerItem(
                tab = OmnisTab.DIALECTICS,
                title = OmnisStrings.tabTitle(OmnisTab.DIALECTICS, currentLang),
                icon = Icons.Default.Balance,
                selected = activeTab == OmnisTab.DIALECTICS,
                tint = OmnisViolet,
                onClick = { onTabSelected(OmnisTab.DIALECTICS) }
            )

            AdminDrawerItem(
                tab = OmnisTab.MULTI_AGENT_DEBATE,
                title = OmnisStrings.tabTitle(OmnisTab.MULTI_AGENT_DEBATE, currentLang),
                icon = Icons.Default.Forum,
                selected = activeTab == OmnisTab.MULTI_AGENT_DEBATE,
                tint = OmnisCyan,
                onClick = { onTabSelected(OmnisTab.MULTI_AGENT_DEBATE) }
            )

            AdminDrawerItem(
                tab = OmnisTab.CAUSAL_SIMULATOR,
                title = OmnisStrings.tabTitle(OmnisTab.CAUSAL_SIMULATOR, currentLang),
                icon = Icons.Default.AccountTree,
                selected = activeTab == OmnisTab.CAUSAL_SIMULATOR,
                tint = OmnisCyan,
                onClick = { onTabSelected(OmnisTab.CAUSAL_SIMULATOR) }
            )

            AdminDrawerItem(
                tab = OmnisTab.TENSOR_OVERSIGHT,
                title = OmnisStrings.tabTitle(OmnisTab.TENSOR_OVERSIGHT, currentLang),
                icon = Icons.Default.VerifiedUser,
                selected = activeTab == OmnisTab.TENSOR_OVERSIGHT,
                tint = OmnisEmerald,
                onClick = { onTabSelected(OmnisTab.TENSOR_OVERSIGHT) }
            )

            HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.4f), modifier = Modifier.padding(vertical = 6.dp))

            // 4. Sekce: CÍLE & VÝSTUPY
            AdminSectionHeader("🎯 ${OmnisStrings.drawerSectionPlanning(currentLang)}")

            AdminDrawerItem(
                tab = OmnisTab.DASHBOARD,
                title = OmnisStrings.tabTitle(OmnisTab.DASHBOARD, currentLang),
                icon = Icons.Default.Speed,
                selected = activeTab == OmnisTab.DASHBOARD,
                tint = OmnisEmerald,
                onClick = { onTabSelected(OmnisTab.DASHBOARD) }
            )

            AdminDrawerItem(
                tab = OmnisTab.GOALS,
                title = OmnisStrings.tabTitle(OmnisTab.GOALS, currentLang),
                icon = Icons.Default.Flag,
                selected = activeTab == OmnisTab.GOALS,
                tint = OmnisEmerald,
                onClick = { onTabSelected(OmnisTab.GOALS) }
            )

            AdminDrawerItem(
                tab = OmnisTab.SCENARIOS,
                title = OmnisStrings.tabTitle(OmnisTab.SCENARIOS, currentLang),
                icon = Icons.Default.Timeline,
                selected = activeTab == OmnisTab.SCENARIOS,
                tint = OmnisEmerald,
                onClick = { onTabSelected(OmnisTab.SCENARIOS) }
            )

            AdminDrawerItem(
                tab = OmnisTab.ARTIFACTS,
                title = OmnisStrings.tabTitle(OmnisTab.ARTIFACTS, currentLang),
                icon = Icons.Default.Inventory2,
                selected = activeTab == OmnisTab.ARTIFACTS,
                tint = OmnisViolet,
                onClick = { onTabSelected(OmnisTab.ARTIFACTS) }
            )

            AdminDrawerItem(
                tab = OmnisTab.REPUTATION,
                title = OmnisStrings.tabTitle(OmnisTab.REPUTATION, currentLang),
                icon = Icons.Default.EmojiEvents,
                selected = activeTab == OmnisTab.REPUTATION,
                tint = OmnisEmerald,
                onClick = { onTabSelected(OmnisTab.REPUTATION) }
            )

            HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.4f), modifier = Modifier.padding(vertical = 6.dp))

            // 5. Sekce: STAV & NASTAVENÍ
            AdminSectionHeader("⚙️ ${OmnisStrings.drawerSectionDiagnostics(currentLang)}")

            AdminDrawerItem(
                tab = OmnisTab.CORE_TELEMETRY,
                title = OmnisStrings.tabTitle(OmnisTab.CORE_TELEMETRY, currentLang),
                icon = Icons.Default.Analytics,
                selected = activeTab == OmnisTab.CORE_TELEMETRY,
                tint = OmnisViolet,
                onClick = { onTabSelected(OmnisTab.CORE_TELEMETRY) }
            )

            AdminDrawerItem(
                tab = OmnisTab.SYNC_LOGS,
                title = OmnisStrings.tabTitle(OmnisTab.SYNC_LOGS, currentLang),
                icon = Icons.Default.CloudSync,
                selected = activeTab == OmnisTab.SYNC_LOGS,
                tint = OmnisCyan,
                onClick = { onTabSelected(OmnisTab.SYNC_LOGS) }
            )

            AdminDrawerItem(
                tab = OmnisTab.GUIDE,
                title = OmnisStrings.tabTitle(OmnisTab.GUIDE, currentLang),
                icon = Icons.AutoMirrored.Filled.MenuBook,
                selected = activeTab == OmnisTab.GUIDE,
                tint = OmnisAmber,
                onClick = { onTabSelected(OmnisTab.GUIDE) }
            )

            AdminDrawerItem(
                tab = OmnisTab.SETTINGS,
                title = OmnisStrings.tabTitle(OmnisTab.SETTINGS, currentLang),
                icon = Icons.Default.Settings,
                selected = activeTab == OmnisTab.SETTINGS,
                tint = OmnisAmber,
                onClick = { onTabSelected(OmnisTab.SETTINGS) }
            )

            Spacer(modifier = Modifier.weight(1f, fill = false))
            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider(color = OmnisBorderDark, modifier = Modifier.padding(vertical = 6.dp))

            // Admin Semantic Gateway Switch (Sémantická Brána & Quality Gate)
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                color = OmnisPanelDark,
                shape = RoundedCornerShape(10.dp),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    if (isPromptGatewayEnabled) OmnisCyan else OmnisAmber.copy(alpha = 0.6f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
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

            Spacer(modifier = Modifier.height(4.dp))

            // Admin Circuit Breaker Switch (Hlavní Jistič)
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                color = OmnisPanelDark,
                shape = RoundedCornerShape(10.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, if (isCircuitBreakerTripped) Color.Red else OmnisAmber)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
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

            Spacer(modifier = Modifier.height(8.dp))

            // Odhlášení Admina
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                color = OmnisCardDark,
                shape = RoundedCornerShape(10.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(OmnisAmber)
                        ) { }
                        Text(
                            text = OmnisStrings.drawerAdminOperator(currentLang),
                            color = OmnisAmber,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }

                    IconButton(
                        onClick = onLogoutClick,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("admin_drawer_logout_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                            contentDescription = OmnisStrings.drawerLogout(currentLang),
                            tint = Color.Red,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

private fun formatTimestamp(timestamp: Long): String {
    return try {
        val sdf = SimpleDateFormat("HH:mm dd.MM.", Locale.getDefault())
        sdf.format(Date(timestamp))
    } catch (_: Exception) {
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
        border = if (selected) androidx.compose.foundation.BorderStroke(1.dp, tint.copy(alpha = 0.5f)) else null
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
                fontFamily = FontFamily.Monospace
            )
        }
    }
}
