package com.example.ui.user

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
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
 * Uživatelská lišta aplikace (TopAppBar).
 * Čistě orientovaná na uživatelskou práci, bez admin odznaků nebo systémových stavů.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UserTopAppBar(
    activeTab: OmnisTab,
    activeThreadTitle: String = "",
    userExperienceMode: com.example.ui.UserExperienceMode = com.example.ui.UserExperienceMode.STANDARD,
    isEcoModeEnabled: Boolean = false,
    isCloudOnline: Boolean = true,
    onToggleUserMode: () -> Unit = {},
    onToggleEcoMode: () -> Unit = {},
    onMenuClick: () -> Unit,
    onDeleteHistoryClick: () -> Unit,
    onNewThreadClick: () -> Unit = {},
    onExportPdfClick: () -> Unit = {},
    onExportMarkdownClick: () -> Unit = {},
    onHelpClick: () -> Unit = {},
    onLogoutClick: () -> Unit = {},
    onTabSelected: (OmnisTab) -> Unit = {},
    canNavigateBack: Boolean = activeTab != OmnisTab.CHAT,
    onBackClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val isCompactWidth = maxWidth < 420.dp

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
                                .testTag("user_topbar_menu_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Menu,
                                contentDescription = if (isEnglish) "Open menu" else "Otevřít nabídku",
                                tint = Color.White
                            )
                        }
                        if (canNavigateBack) {
                            IconButton(
                                onClick = onBackClick,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("user_topbar_back_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = if (isEnglish) "Navigate back" else "Zpět na předchozí obrazovku",
                                    tint = OmnisCyan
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
                        )
                    }
                },
                actions = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.padding(end = 4.dp)
                    ) {
                        if (activeTab == OmnisTab.CHAT) {
                            IconButton(
                                onClick = onNewThreadClick,
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AddComment,
                                    contentDescription = OmnisStrings.topBarNewThread(currentLang),
                                    tint = OmnisCyan,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }

                        var showOverflowMenu by remember { mutableStateOf(false) }
                        Box {
                            IconButton(
                                onClick = { showOverflowMenu = true },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("user_topbar_more_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = if (isEnglish) "More options" else "Více možností",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false },
                            modifier = Modifier.background(OmnisPanelDark)
                        ) {
                            if (isCompactWidth && activeTab == OmnisTab.CHAT) {
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.AddComment,
                                                contentDescription = null,
                                                tint = OmnisCyan,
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
                                        showOverflowMenu = false
                                        onNewThreadClick()
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Settings,
                                            contentDescription = null,
                                            tint = OmnisCyan,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = OmnisStrings.bottomBarSettings(currentLang),
                                            color = Color.White,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp
                                        )
                                    }
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    onTabSelected(OmnisTab.SETTINGS)
                                }
                            )
                            if (activeTab == OmnisTab.CHAT) {
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.PictureAsPdf,
                                                contentDescription = null,
                                                tint = OmnisCyan,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                text = OmnisStrings.topBarExportPdf(currentLang),
                                                color = Color.White,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 12.sp
                                            )
                                        }
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onExportPdfClick()
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Description,
                                                contentDescription = null,
                                                tint = OmnisEmerald,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                text = OmnisStrings.topBarExportMarkdown(currentLang),
                                                color = Color.White,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 12.sp
                                            )
                                        }
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onExportMarkdownClick()
                                    }
                                )
                            }

                            if (activeTab == OmnisTab.CHAT || activeTab == OmnisTab.MEMORY) {
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Delete,
                                                contentDescription = null,
                                                tint = Color(0xFFFF5252),
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                text = OmnisStrings.topBarDeleteHistory(currentLang),
                                                color = Color.White,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 12.sp
                                            )
                                        }
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onDeleteHistoryClick()
                                    }
                                )
                            }

                            DropdownMenuItem(
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Info,
                                            contentDescription = null,
                                            tint = OmnisCyan,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = OmnisStrings.topBarHelp(currentLang),
                                            color = Color.White,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp
                                        )
                                    }
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    onHelpClick()
                                }
                            )

                            DropdownMenuItem(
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
                                    showOverflowMenu = false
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
                    color = OmnisCyan.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(4.dp),
                    modifier = Modifier.border(0.5.dp, OmnisCyan, RoundedCornerShape(4.dp))
                ) {
                    Text(
                        text = getUserTabTitle(activeTab, currentLang),
                        color = OmnisCyan,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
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
                            color = OmnisTextLight,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            softWrap = false,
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
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = if (userExperienceMode == com.example.ui.UserExperienceMode.STANDARD) {
                                if (isEnglish) "🌱 Beg" else "🌱 Zač"
                            } else {
                                "⚡ Exp"
                            },
                            color = if (userExperienceMode == com.example.ui.UserExperienceMode.STANDARD) OmnisEmerald else OmnisViolet,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Default,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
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
                        .testTag("user_topbar_eco_mode_toggle")
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = if (isEcoModeEnabled) "🍃 Eco ON" else "🍃 Eco OFF",
                            color = if (isEcoModeEnabled) OmnisEmerald else OmnisTextMuted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Default,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
            HorizontalDivider(color = OmnisBorderDark, thickness = 0.5.dp)
        }
    }
}

private fun getUserTabTitle(tab: OmnisTab, lang: AppLanguage): String {
    return when (tab) {
        OmnisTab.CHAT -> "Chat"
        OmnisTab.NEXUS -> "Nexus"
        OmnisTab.GOALS -> if (lang == AppLanguage.EN) "Goals" else "Cíle"
        OmnisTab.ARTIFACTS -> if (lang == AppLanguage.EN) "Outputs" else "Výstupy"
        else -> OmnisStrings.tabTitle(tab, lang)
    }
}
