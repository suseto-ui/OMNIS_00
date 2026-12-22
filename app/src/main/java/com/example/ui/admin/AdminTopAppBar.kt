package com.example.ui.admin

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.OmnisTab
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.localization.OmnisStrings
import com.example.ui.theme.*

/**
 * Administrátorská horní lišta (TopAppBar).
 * Obsahuje systémové indikátory, stav jističe, název vlákna a bezpečnostní odznak Admin / Operátor.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AdminTopAppBar(
    activeTab: OmnisTab,
    isCircuitBreakerTripped: Boolean,
    isPromptGatewayEnabled: Boolean = true,
    activeThreadTitle: String = "",
    userExperienceMode: com.example.ui.UserExperienceMode = com.example.ui.UserExperienceMode.STANDARD,
    isEcoModeEnabled: Boolean = false,
    onToggleUserMode: () -> Unit = {},
    onToggleEcoMode: () -> Unit = {},
    onMenuClick: () -> Unit,
    onDeleteHistoryClick: () -> Unit,
    onNewThreadClick: () -> Unit = {},
    onExportPdfClick: () -> Unit = {},
    onExportMarkdownClick: () -> Unit = {},
    onExportCertifiedAuditClick: () -> Unit = {},
    onHelpClick: () -> Unit = {},
    syncStatus: com.example.data.CloudSqlSyncManager.SyncStatus = com.example.data.CloudSqlSyncManager.SyncStatus.Idle,
    isCloudOnline: Boolean = true,
    onSyncClick: () -> Unit = {},
    onLogoutClick: () -> Unit = {},
    onTabSelected: (OmnisTab) -> Unit = {},
    onOpenAdminSection: (String) -> Unit = {},
    canNavigateBack: Boolean = activeTab != OmnisTab.CHAT,
    onBackClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val isCompactWidth = maxWidth < 420.dp
        val isWideWidth = maxWidth >= 540.dp

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(OmnisBgDark)
        ) {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = OmnisBgDark,
                    titleContentColor = Color.White
                ),
                navigationIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onMenuClick,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("admin_topbar_menu_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Menu,
                                contentDescription = if (currentLang == AppLanguage.EN) "Open admin menu" else "Otevřít administrátorskou nabídku",
                                tint = OmnisAmber
                            )
                        }
                        if (canNavigateBack) {
                            IconButton(
                                onClick = onBackClick,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("admin_topbar_back_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = if (currentLang == AppLanguage.EN) "Navigate back" else "Zpět na předchozí obrazovku",
                                    tint = OmnisAmber
                                )
                            }
                        }
                    }
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "O.M.N.I.S.",
                            fontWeight = FontWeight.Black,
                            fontSize = if (isCompactWidth) 15.sp else 16.sp,
                            fontFamily = FontFamily.Default,
                            letterSpacing = 0.6.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (isCloudOnline) OmnisEmerald else MaterialTheme.colorScheme.error)
                                .testTag("admin_topbar_online_dot")
                        )
                    }
                },
                actions = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.padding(end = 4.dp)
                    ) {
                        val isSpinning = syncStatus is com.example.data.CloudSqlSyncManager.SyncStatus.Syncing ||
                                syncStatus is com.example.data.CloudSqlSyncManager.SyncStatus.Connecting
                        val syncRotation = if (isSpinning) {
                            rememberInfiniteTransition(label = "adm_sync_rot").animateFloat(
                                initialValue = 0f,
                                targetValue = 360f,
                                animationSpec = infiniteRepeatable(
                                    animation = tween(1000, easing = LinearEasing),
                                    repeatMode = RepeatMode.Restart
                                ),
                                label = "adm_sync_spin"
                            ).value
                        } else {
                            0f
                        }
                        val (syncTint, syncIcon) = when (syncStatus) {
                            is com.example.data.CloudSqlSyncManager.SyncStatus.Syncing,
                            is com.example.data.CloudSqlSyncManager.SyncStatus.Connecting -> Pair(OmnisCyan, Icons.Default.Sync)
                            is com.example.data.CloudSqlSyncManager.SyncStatus.Offline -> Pair(OmnisAmber, Icons.Default.CloudOff)
                            is com.example.data.CloudSqlSyncManager.SyncStatus.Success -> Pair(OmnisEmerald, Icons.Default.CloudDone)
                            com.example.data.CloudSqlSyncManager.SyncStatus.Idle -> Pair(OmnisTextMuted, Icons.Default.Sync)
                        }

                        IconButton(
                            onClick = onSyncClick,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("admin_topbar_cloudsql_sync_button")
                        ) {
                            Icon(
                                imageVector = syncIcon,
                                contentDescription = if (currentLang == AppLanguage.EN) "PostgreSQL 17 Sync" else "PostgreSQL 17 Synchronizace",
                                tint = syncTint,
                                modifier = Modifier
                                    .size(20.dp)
                                    .then(if (isSpinning) Modifier.rotate(syncRotation) else Modifier)
                            )
                        }

                        var showAdminOverflowMenu by remember { mutableStateOf(false) }
                        Box {
                            IconButton(
                                onClick = { showAdminOverflowMenu = true },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("admin_topbar_more_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = if (currentLang == AppLanguage.EN) "More options" else "Více možností",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                        DropdownMenu(
                            expanded = showAdminOverflowMenu,
                            onDismissRequest = { showAdminOverflowMenu = false },
                            modifier = Modifier.background(OmnisPanelDark)
                        ) {
                            if (activeTab == OmnisTab.CHAT) {
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.AddComment,
                                                contentDescription = null,
                                                tint = OmnisAmber,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                text = OmnisStrings.topBarNewThread(currentLang),
                                                color = Color.White,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 12.sp
                                            )
                                        }
                                    },
                                    onClick = {
                                        showAdminOverflowMenu = false
                                        onNewThreadClick()
                                    }
                                )
                            }
                            DropdownMenuItem(
                                modifier = Modifier.testTag("admin_topbar_iam_accounts_item"),
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ManageAccounts,
                                            contentDescription = null,
                                            tint = OmnisEmerald,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = if (currentLang == AppLanguage.EN) "Accounts & IAM" else "Správa účtů & IAM",
                                            color = Color.White,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp
                                        )
                                    }
                                },
                                onClick = {
                                    showAdminOverflowMenu = false
                                    onOpenAdminSection("IAM_ACCOUNTS")
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Settings,
                                            contentDescription = null,
                                            tint = OmnisAmber,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = if (currentLang == AppLanguage.EN) "Settings" else "Nastavení",
                                            color = Color.White,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp
                                        )
                                    }
                                },
                                onClick = {
                                    showAdminOverflowMenu = false
                                    onTabSelected(OmnisTab.SETTINGS)
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(Icons.Default.Info, contentDescription = null, tint = OmnisAmber, modifier = Modifier.size(16.dp))
                                        Text(
                                            text = if (currentLang == AppLanguage.EN) "Interactive Help" else "Interaktivní nápověda",
                                            color = Color.White,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp
                                        )
                                    }
                                },
                                onClick = {
                                    showAdminOverflowMenu = false
                                    onHelpClick()
                                }
                            )

                            DropdownMenuItem(
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(Icons.Default.Delete, contentDescription = null, tint = Color(0xFFEF4444), modifier = Modifier.size(16.dp))
                                        Text(
                                            text = if (currentLang == AppLanguage.EN) "Clear Memory History" else "Vymazat historii paměti",
                                            color = Color.White,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp
                                        )
                                    }
                                },
                                onClick = {
                                    showAdminOverflowMenu = false
                                    onDeleteHistoryClick()
                                }
                            )

                            if (activeTab == OmnisTab.CHAT) {
                                HorizontalDivider(color = OmnisBorderDark)
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(Icons.Default.PictureAsPdf, contentDescription = null, tint = OmnisAmber, modifier = Modifier.size(16.dp))
                                            Text(
                                                text = OmnisStrings.topBarExportPdf(currentLang),
                                                color = Color.White,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 12.sp
                                            )
                                        }
                                    },
                                    onClick = {
                                        showAdminOverflowMenu = false
                                        onExportPdfClick()
                                    }
                                )

                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(Icons.Default.Description, contentDescription = null, tint = OmnisEmerald, modifier = Modifier.size(16.dp))
                                            Text(
                                                text = if (currentLang == AppLanguage.EN) "Export to Markdown (.md)" else "Exportovat do Markdownu (.md)",
                                                color = Color.White,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 12.sp
                                            )
                                        }
                                    },
                                    onClick = {
                                        showAdminOverflowMenu = false
                                        onExportMarkdownClick()
                                    }
                                )

                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(Icons.Default.PictureAsPdf, contentDescription = null, tint = Color(0xFFFF5252), modifier = Modifier.size(16.dp))
                                            Text(
                                                text = if (currentLang == AppLanguage.EN) "Certified Audit Report" else "Certifikovaný auditní protokol",
                                                color = Color.White,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 12.sp
                                            )
                                        }
                                    },
                                    onClick = {
                                        showAdminOverflowMenu = false
                                        onExportCertifiedAuditClick()
                                    }
                                )
                            }

                            HorizontalDivider(color = OmnisBorderDark)
                            DropdownMenuItem(
                                modifier = Modifier.testTag("admin_topbar_logout_item"),
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Lock,
                                            contentDescription = null,
                                            tint = Color(0xFFFF5252),
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = OmnisStrings.drawerLogout(currentLang),
                                            color = Color(0xFFFF5252),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                },
                                onClick = {
                                    showAdminOverflowMenu = false
                                    onLogoutClick()
                                }
                            )
                        }
                        }
                    }
                }
            )

            // Kompaktní sekundární stavová lišta (Beg/Exp, Eco ON/OFF, aktivní karta a vlákno)
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(OmnisPanelDark.copy(alpha = 0.72f))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Surface(
                    color = OmnisAmber.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(4.dp),
                    modifier = Modifier.border(0.5.dp, OmnisAmber, RoundedCornerShape(4.dp))
                ) {
                    Text(
                        text = getAdminTabTitle(activeTab, currentLang),
                        color = OmnisAmber,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }

                if (activeTab == OmnisTab.CHAT && activeThreadTitle.isNotBlank()) {
                    Surface(
                        color = OmnisBgDark,
                        shape = RoundedCornerShape(4.dp),
                        modifier = Modifier.border(0.5.dp, OmnisBorderDark, RoundedCornerShape(4.dp))
                    ) {
                        Text(
                            text = "🧵 $activeThreadTitle",
                            color = OmnisAmber,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .widthIn(max = 220.dp)
                                .padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }

                Surface(
                    onClick = onToggleUserMode,
                    shape = RoundedCornerShape(14.dp),
                    color = if (userExperienceMode == com.example.ui.UserExperienceMode.STANDARD) {
                        OmnisEmerald.copy(alpha = 0.18f)
                    } else {
                        OmnisViolet.copy(alpha = 0.25f)
                    },
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        if (userExperienceMode == com.example.ui.UserExperienceMode.STANDARD) OmnisEmerald else OmnisViolet
                    ),
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(
                        text = if (userExperienceMode == com.example.ui.UserExperienceMode.STANDARD) {
                            if (currentLang == AppLanguage.EN) "🌱 Beginner" else "🌱 Začátečník"
                        } else {
                            "⚡ Expert"
                        },
                        color = if (userExperienceMode == com.example.ui.UserExperienceMode.STANDARD) OmnisEmerald else OmnisViolet,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Default,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                    )
                }

                Surface(
                    onClick = onToggleEcoMode,
                    shape = RoundedCornerShape(14.dp),
                    color = if (isEcoModeEnabled) OmnisEmerald.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.05f),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        if (isEcoModeEnabled) OmnisEmerald else OmnisBorderDark
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("admin_topbar_eco_mode_toggle")
                ) {
                    Text(
                        text = if (isEcoModeEnabled) "🍃 Eco ON" else "🍃 Eco OFF",
                        color = if (isEcoModeEnabled) OmnisEmerald else OmnisTextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Default,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                    )
                }
            }
            HorizontalDivider(color = OmnisBorderDark, thickness = 0.5.dp)
        }
    }
}

private fun getAdminTabTitle(tab: OmnisTab, lang: AppLanguage): String {
    return when (tab) {
        OmnisTab.ADMIN -> "Admin"
        OmnisTab.MATRIX -> if (lang == AppLanguage.EN) "Matrix" else "Matice"
        OmnisTab.TELEMETRY -> if (lang == AppLanguage.EN) "Metrics" else "Metriky"
        OmnisTab.CHAT -> "Chat"
        OmnisTab.NEXUS -> "Nexus"
        OmnisTab.GOALS -> if (lang == AppLanguage.EN) "Goals" else "Cíle"
        OmnisTab.ARTIFACTS -> if (lang == AppLanguage.EN) "Outputs" else "Artefakty"
        else -> OmnisStrings.tabTitle(tab, lang)
    }
}

