package com.example.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.auth.UserRole
import com.example.ui.localization.AppLocaleManager
import com.example.ui.localization.OmnisStrings
import com.example.ui.theme.*

data class NavigationTabItem(
    val tab: OmnisTab,
    val label: String,
    val icon: ImageVector,
    val activeColor: Color = OmnisCyan
)

@Composable
fun OmnisBottomNavigationBar(
    activeTab: OmnisTab,
    userRole: UserRole,
    userExperienceMode: UserExperienceMode = UserExperienceMode.STANDARD,
    onTabSelected: (OmnisTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isTechnical = userRole == UserRole.ADMIN_OPERATOR || userExperienceMode == UserExperienceMode.EXPERT

    val items = if (userRole == UserRole.ADMIN_OPERATOR) {
        listOf(
            NavigationTabItem(OmnisTab.ADMIN, OmnisStrings.bottomBarAdmin(currentLang), Icons.Default.AdminPanelSettings, OmnisAmber),
            NavigationTabItem(OmnisTab.CHAT, OmnisStrings.bottomBarChat(currentLang), Icons.AutoMirrored.Filled.Chat, OmnisCyan),
            NavigationTabItem(OmnisTab.NEXUS, OmnisStrings.bottomBarNexus(currentLang), Icons.Default.Hub, OmnisCyan),
            NavigationTabItem(OmnisTab.CORE_TELEMETRY, OmnisStrings.bottomBarTelemetry(true, currentLang), Icons.Default.Speed, OmnisViolet),
            NavigationTabItem(OmnisTab.SETTINGS, OmnisStrings.bottomBarSettings(currentLang), Icons.Default.Settings, OmnisCyan)
        )
    } else {
        listOf(
            NavigationTabItem(
                tab = OmnisTab.CHAT,
                label = OmnisStrings.bottomBarChat(currentLang),
                icon = Icons.AutoMirrored.Filled.Chat,
                activeColor = OmnisCyan
            ),
            NavigationTabItem(
                tab = OmnisTab.NEXUS,
                label = OmnisStrings.bottomBarNexus(currentLang),
                icon = Icons.Default.Hub,
                activeColor = OmnisCyan
            ),
            NavigationTabItem(
                tab = OmnisTab.GOALS,
                label = OmnisStrings.bottomBarGoals(currentLang),
                icon = Icons.Default.Flag,
                activeColor = OmnisEmerald
            ),
            NavigationTabItem(
                tab = OmnisTab.CORE_TELEMETRY,
                label = OmnisStrings.bottomBarTelemetry(isTechnical, currentLang),
                icon = Icons.Default.Speed,
                activeColor = OmnisViolet
            ),
            NavigationTabItem(
                tab = OmnisTab.SETTINGS,
                label = OmnisStrings.bottomBarSettings(currentLang),
                icon = Icons.Default.Settings,
                activeColor = OmnisCyan
            )
        )
    }

    NavigationBar(
        containerColor = OmnisPanelDark,
        tonalElevation = 0.dp,
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
    ) {
        items.forEach { item ->
            val isSelected = activeTab == item.tab
            val tint = if (isSelected) item.activeColor else OmnisTextMuted

            NavigationBarItem(
                selected = isSelected,
                onClick = { onTabSelected(item.tab) },
                modifier = Modifier.testTag("bottom_nav_${item.tab.name.lowercase()}"),
                icon = {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = item.label,
                        tint = tint,
                        modifier = Modifier.size(20.dp)
                    )
                },
                label = {
                    Text(
                        text = item.label,
                        color = tint,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Default,
                        letterSpacing = (-0.2).sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                alwaysShowLabel = true,
                colors = NavigationBarItemDefaults.colors(
                    indicatorColor = item.activeColor.copy(alpha = 0.18f),
                    selectedIconColor = item.activeColor,
                    selectedTextColor = item.activeColor,
                    unselectedIconColor = OmnisTextMuted,
                    unselectedTextColor = OmnisTextMuted
                )
            )
        }
    }
}
