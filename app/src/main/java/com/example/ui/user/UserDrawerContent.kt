package com.example.ui.user

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
 * Striktně uživatelský navigační panel (Drawer).
 * Obsahuje automaticky načtená vlákna přihlášeného uživatele a lokalizované položky menu (CS/EN).
 */
@Composable
fun UserDrawerContent(
    activeTab: OmnisTab,
    availableThreads: List<ThreadSummary> = emptyList(),
    activeThreadId: String = "",
    userExperienceMode: com.example.ui.UserExperienceMode = com.example.ui.UserExperienceMode.STANDARD,
    onTabSelected: (OmnisTab) -> Unit,
    onSelectThread: (threadId: String, title: String) -> Unit = { _, _ -> },
    onCreateNewThread: () -> Unit = {},
    onDeleteThread: (threadId: String) -> Unit = {},
    onRenameThread: (threadId: String, newTitle: String) -> Unit = { _, _ -> },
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
                    text = OmnisStrings.drawerRenameTitle(currentLang),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = OmnisStrings.drawerRenamePrompt(currentLang),
                        color = OmnisTextLight,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    OutlinedTextField(
                        value = renameInputText,
                        onValueChange = { renameInputText = it },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = OmnisCyan,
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
                    colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan, contentColor = Color.Black)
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
            .width(280.dp)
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
            // Hlavička Uživatel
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
                    .testTag("user_drawer_profile_header")
            ) {
                Surface(
                    modifier = Modifier.size(42.dp),
                    shape = CircleShape,
                    color = OmnisCyan.copy(alpha = 0.15f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, OmnisCyan)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Person,
                            contentDescription = null,
                            tint = OmnisCyan,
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
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (session != null) {
                            if (isEnglish) "OMNIS BY SUSETO • PROFILE" else "OMNIS BY SUSETO • PROFIL"
                        } else {
                            if (isEnglish) "OMNIS BY SUSETO • PORTAL" else "OMNIS BY SUSETO • PORTÁL"
                        },
                        color = OmnisCyan,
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

            // Sekce: Vlákna konverzace (Thread History)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                UserSectionHeader(OmnisStrings.drawerThreadsHeader(availableThreads.size, currentLang))

                Button(
                    onClick = {
                        onCreateNewThread()
                        onTabSelected(OmnisTab.CHAT)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = OmnisCyan.copy(alpha = 0.2f),
                        contentColor = OmnisCyan
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .heightIn(min = 36.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("user_drawer_new_thread_btn"),
                    border = androidx.compose.foundation.BorderStroke(0.5.dp, OmnisCyan.copy(alpha = 0.6f))
                ) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = OmnisStrings.topBarNewThread(currentLang),
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        OmnisStrings.drawerNewThreadBtn(currentLang),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            if (availableThreads.isEmpty()) {
                Text(
                    text = OmnisStrings.drawerNoThreads(currentLang),
                    color = OmnisTextMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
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
                        color = if (isActive) OmnisCyan.copy(alpha = 0.15f) else OmnisPanelDark.copy(alpha = 0.6f),
                        shape = RoundedCornerShape(8.dp),
                        border = if (isActive) androidx.compose.foundation.BorderStroke(1.dp, OmnisCyan)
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
                                    tint = if (isActive) OmnisCyan else OmnisTextMuted,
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
                                        Text(
                                            text = formatTimestamp(thread.lastTimestamp),
                                            color = OmnisTextMuted,
                                            fontSize = 9.sp,
                                            fontFamily = FontFamily.Monospace,
                                            maxLines = 1
                                        )
                                        Text(
                                            text = if (isEnglish) "• ${thread.messageCount} msgs" else "• ${thread.messageCount} zpr.",
                                            color = if (isActive) OmnisCyan.copy(alpha = 0.8f) else OmnisTextMuted,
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

                                if (availableThreads.size > 1) {
                                    IconButton(
                                        onClick = { onDeleteThread(thread.threadId) },
                                        modifier = Modifier.size(32.dp).minimumInteractiveComponentSize()
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = if (isEnglish) "Delete thread" else "Smazat vlákno",
                                            tint = OmnisTextMuted.copy(alpha = 0.6f),
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 8.dp))

            // 1. Sekce: KONVERZACE & PAMĚŤ
            UserSectionHeader("💬 ${OmnisStrings.drawerSectionConversation(currentLang)}")

            UserDrawerItem(
                tab = OmnisTab.CHAT,
                title = OmnisStrings.tabTitle(OmnisTab.CHAT, currentLang),
                icon = Icons.AutoMirrored.Filled.Chat,
                selected = activeTab == OmnisTab.CHAT,
                tint = OmnisCyan,
                onClick = { onTabSelected(OmnisTab.CHAT) }
            )

            UserDrawerItem(
                tab = OmnisTab.NEXUS,
                title = OmnisStrings.tabTitle(OmnisTab.NEXUS, currentLang),
                icon = Icons.Default.Hub,
                selected = activeTab == OmnisTab.NEXUS,
                tint = OmnisCyan,
                onClick = { onTabSelected(OmnisTab.NEXUS) }
            )

            UserDrawerItem(
                tab = OmnisTab.MEMORY,
                title = OmnisStrings.tabTitle(OmnisTab.MEMORY, currentLang),
                icon = Icons.Default.Psychology,
                selected = activeTab == OmnisTab.MEMORY,
                tint = OmnisCyan,
                onClick = { onTabSelected(OmnisTab.MEMORY) }
            )

            HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.4f), modifier = Modifier.padding(vertical = 6.dp))

            // 2. Sekce: ANALYTIKA & SIMULACE
            UserSectionHeader("🔬 ${OmnisStrings.drawerSectionAnalysis(currentLang)}")

            UserDrawerItem(
                tab = OmnisTab.ANALYTICS,
                title = OmnisStrings.tabTitle(OmnisTab.ANALYTICS, currentLang),
                icon = Icons.Default.DonutLarge,
                selected = activeTab == OmnisTab.ANALYTICS,
                tint = OmnisViolet,
                onClick = { onTabSelected(OmnisTab.ANALYTICS) }
            )

            UserDrawerItem(
                tab = OmnisTab.DIALECTICS,
                title = OmnisStrings.tabTitle(OmnisTab.DIALECTICS, currentLang),
                icon = Icons.Default.Balance,
                selected = activeTab == OmnisTab.DIALECTICS,
                tint = OmnisViolet,
                onClick = { onTabSelected(OmnisTab.DIALECTICS) }
            )

            UserDrawerItem(
                tab = OmnisTab.MULTI_AGENT_DEBATE,
                title = OmnisStrings.tabTitle(OmnisTab.MULTI_AGENT_DEBATE, currentLang),
                icon = Icons.Default.Forum,
                selected = activeTab == OmnisTab.MULTI_AGENT_DEBATE,
                tint = OmnisCyan,
                onClick = { onTabSelected(OmnisTab.MULTI_AGENT_DEBATE) }
            )

            UserDrawerItem(
                tab = OmnisTab.CAUSAL_SIMULATOR,
                title = OmnisStrings.tabTitle(OmnisTab.CAUSAL_SIMULATOR, currentLang),
                icon = Icons.Default.AccountTree,
                selected = activeTab == OmnisTab.CAUSAL_SIMULATOR,
                tint = OmnisCyan,
                onClick = { onTabSelected(OmnisTab.CAUSAL_SIMULATOR) }
            )

            UserDrawerItem(
                tab = OmnisTab.TENSOR_OVERSIGHT,
                title = OmnisStrings.tabTitle(OmnisTab.TENSOR_OVERSIGHT, currentLang),
                icon = Icons.Default.VerifiedUser,
                selected = activeTab == OmnisTab.TENSOR_OVERSIGHT,
                tint = OmnisEmerald,
                onClick = { onTabSelected(OmnisTab.TENSOR_OVERSIGHT) }
            )

            HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.4f), modifier = Modifier.padding(vertical = 6.dp))

            // 3. Sekce: CÍLE & VÝSTUPY
            UserSectionHeader("🎯 ${OmnisStrings.drawerSectionPlanning(currentLang)}")

            UserDrawerItem(
                tab = OmnisTab.DASHBOARD,
                title = OmnisStrings.tabTitle(OmnisTab.DASHBOARD, currentLang),
                icon = Icons.Default.Speed,
                selected = activeTab == OmnisTab.DASHBOARD,
                tint = OmnisEmerald,
                onClick = { onTabSelected(OmnisTab.DASHBOARD) }
            )

            UserDrawerItem(
                tab = OmnisTab.GOALS,
                title = OmnisStrings.tabTitle(OmnisTab.GOALS, currentLang),
                icon = Icons.Default.Flag,
                selected = activeTab == OmnisTab.GOALS,
                tint = OmnisEmerald,
                onClick = { onTabSelected(OmnisTab.GOALS) }
            )

            UserDrawerItem(
                tab = OmnisTab.SCENARIOS,
                title = OmnisStrings.tabTitle(OmnisTab.SCENARIOS, currentLang),
                icon = Icons.Default.Timeline,
                selected = activeTab == OmnisTab.SCENARIOS,
                tint = OmnisEmerald,
                onClick = { onTabSelected(OmnisTab.SCENARIOS) }
            )

            UserDrawerItem(
                tab = OmnisTab.ARTIFACTS,
                title = OmnisStrings.tabTitle(OmnisTab.ARTIFACTS, currentLang),
                icon = Icons.Default.Inventory2,
                selected = activeTab == OmnisTab.ARTIFACTS,
                tint = OmnisViolet,
                onClick = { onTabSelected(OmnisTab.ARTIFACTS) }
            )

            UserDrawerItem(
                tab = OmnisTab.REPUTATION,
                title = OmnisStrings.tabTitle(OmnisTab.REPUTATION, currentLang),
                icon = Icons.Default.EmojiEvents,
                selected = activeTab == OmnisTab.REPUTATION,
                tint = OmnisEmerald,
                onClick = { onTabSelected(OmnisTab.REPUTATION) }
            )

            HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.4f), modifier = Modifier.padding(vertical = 6.dp))

            // 4. Sekce: STAV & NASTAVENÍ
            UserSectionHeader("⚙️ ${OmnisStrings.drawerSectionDiagnostics(currentLang)}")

            UserDrawerItem(
                tab = OmnisTab.CORE_TELEMETRY,
                title = OmnisStrings.tabTitle(OmnisTab.CORE_TELEMETRY, currentLang),
                icon = Icons.Default.Analytics,
                selected = activeTab == OmnisTab.CORE_TELEMETRY,
                tint = OmnisViolet,
                onClick = { onTabSelected(OmnisTab.CORE_TELEMETRY) }
            )

            UserDrawerItem(
                tab = OmnisTab.SYNC_LOGS,
                title = OmnisStrings.tabTitle(OmnisTab.SYNC_LOGS, currentLang),
                icon = Icons.Default.CloudSync,
                selected = activeTab == OmnisTab.SYNC_LOGS,
                tint = OmnisCyan,
                onClick = { onTabSelected(OmnisTab.SYNC_LOGS) }
            )

            UserDrawerItem(
                tab = OmnisTab.GUIDE,
                title = OmnisStrings.tabTitle(OmnisTab.GUIDE, currentLang),
                icon = Icons.AutoMirrored.Filled.MenuBook,
                selected = activeTab == OmnisTab.GUIDE,
                tint = OmnisAmber,
                onClick = { onTabSelected(OmnisTab.GUIDE) }
            )

            UserDrawerItem(
                tab = OmnisTab.SETTINGS,
                title = OmnisStrings.tabTitle(OmnisTab.SETTINGS, currentLang),
                icon = Icons.Default.Settings,
                selected = activeTab == OmnisTab.SETTINGS,
                tint = OmnisCyan,
                onClick = { onTabSelected(OmnisTab.SETTINGS) }
            )

            Spacer(modifier = Modifier.weight(1f, fill = false))
            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider(color = OmnisBorderDark, modifier = Modifier.padding(vertical = 6.dp))

            // Odhlášení / Informace o uživatelské relaci
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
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
                                .background(OmnisEmerald)
                        ) { }
                        Text(
                            text = OmnisStrings.drawerActiveSession(currentLang),
                            color = OmnisCyan,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }

                    IconButton(
                        onClick = onLogoutClick,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("user_drawer_logout_button")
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
    } catch (e: Exception) {
        ""
    }
}

@Composable
private fun UserSectionHeader(text: String) {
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
private fun UserDrawerItem(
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
            .testTag("user_drawer_item_${tab.name.lowercase()}")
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

