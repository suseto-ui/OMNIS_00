package com.example.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.example.auth.OmnisAuthService
import com.example.auth.UserRole
import com.example.data.OmnisRecord
import com.example.ui.admin.AdminTopAppBar
import com.example.ui.beginner.BeginnerGuideDialog
import com.example.ui.cockpit.CockpitAgentArenaCard
import com.example.ui.cockpit.OmnisCockpitView
import com.example.ui.components.CyberTourOverlay
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.OmnisTheme
import com.example.ui.user.UserTopAppBar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", packageName = "com.example")
class HeroCardsModalsAndNavigationTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() {
        AppLocaleManager.setLanguage(null, AppLanguage.CS)
        OmnisAuthService.cleanup()
    }

    @After
    fun tearDown() {
        AppLocaleManager.setLanguage(null, AppLanguage.CS)
        OmnisAuthService.cleanup()
    }

    @Test
    fun userAndAdminTopAppBars_renderBackButtonWhenNavigableAndInvokeCallback() {
        var userBackClicks = 0
        var adminBackClicks = 0

        composeRule.setContent {
            OmnisTheme {
                androidx.compose.foundation.layout.Column {
                    UserTopAppBar(
                        activeTab = OmnisTab.GOALS,
                        canNavigateBack = true,
                        onMenuClick = {},
                        onDeleteHistoryClick = {},
                        onBackClick = { userBackClicks++ }
                    )
                    AdminTopAppBar(
                        activeTab = OmnisTab.MATRIX,
                        isCircuitBreakerTripped = false,
                        canNavigateBack = true,
                        onMenuClick = {},
                        onDeleteHistoryClick = {},
                        onBackClick = { adminBackClicks++ }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("user_topbar_back_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag("admin_topbar_back_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, userBackClicks)
        assertEquals(1, adminBackClicks)
    }

    @Test
    fun cockpitHeroBannerCard_expandsActionsClosesAndRestores() {
        OmnisAuthService.setRoleForTesting(UserRole.STANDARD_USER)
        var selectedTab: OmnisTab? = null

        composeRule.setContent {
            OmnisTheme {
                OmnisCockpitView(
                    latestRecord = null,
                    activeGoals = emptyList(),
                    recentArtifacts = emptyList(),
                    onTabSwitch = { selectedTab = it }
                )
            }
        }
        composeRule.waitForIdle()

        // Expand quick action buttons inside hero card
        composeRule.onNodeWithTag("hero_banner_card")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hero_open_matrix_button")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(OmnisTab.ANALYTICS, selectedTab)

        // Close hero banner and restore it cleanly
        composeRule.onNodeWithTag("hero_banner_close_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hero_banner_card").assertDoesNotExist()
        composeRule.onNodeWithTag("hero_banner_restore_button")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hero_banner_card").assertIsDisplayed()
    }

    @Test
    fun cockpitAgentArenaCard_allowsSelectingArchetypesAndClosingPicker() {
        composeRule.setContent {
            OmnisTheme {
                CockpitAgentArenaCard(
                    lowestDim = Triple("SEC", 0.62f, "Kybernetická bezpečnost"),
                    onSendToChat = {},
                    onTabSwitch = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cockpit_agent_a_selector")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        // Close button exists and works, or user can pick a preset archetype
        composeRule.onNodeWithTag("cockpit_agent_picker_close_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("cockpit_agent_preset_regulator")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Regulátor").assertIsDisplayed()

        // Re-open Agent B picker and dismiss via X close button
        composeRule.onNodeWithTag("cockpit_agent_b_selector")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cockpit_agent_picker_close_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cockpit_agent_picker_close_button").assertDoesNotExist()
    }

    @Test
    fun cyberTourOverlay_supportsStepBackAndCloseControls() {
        var tourDismissed = false

        composeRule.setContent {
            OmnisTheme {
                CyberTourOverlay(
                    isVisible = true,
                    onDismissTour = { tourDismissed = true }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("cyber_tour_next_button")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cyber_tour_back_button")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cyber_tour_close_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(true, tourDismissed)
    }

    @Test
    fun beginnerGuideDialog_supportsStepBackAndCloseControls() {
        var guideDismissed = false

        composeRule.setContent {
            OmnisTheme {
                BeginnerGuideDialog(onDismiss = { guideDismissed = true })
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("beginner_guide_next_button")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("beginner_guide_back_button")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("beginner_guide_close_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(true, guideDismissed)
    }

    @Test
    fun domainDetailContent_closeButtonInvokesCallbackAndMeetsTouchTarget() {
        var domainClosed = false

        composeRule.setContent {
            OmnisTheme {
                DomainDetailContent(
                    domain = "SEC",
                    record = OmnisRecord(id = 7L, role = "assistant", content = "Audit OK"),
                    onOptimize = {},
                    onClose = { domainClosed = true }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("domain_detail_close_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(true, domainClosed)
    }
}
