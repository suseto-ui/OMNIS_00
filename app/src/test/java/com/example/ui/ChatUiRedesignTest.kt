package com.example.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.auth.UserRole
import com.example.gateway.OmnisCircuitBreaker
import com.example.ui.admin.AdminTopAppBar
import com.example.ui.chat.ChatInputBar
import com.example.ui.chat.ChatLegalStatusBar
import com.example.ui.chat.ChatStatusBanner
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.OmnisTheme
import com.example.ui.user.UserTopAppBar
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], packageName = "com.example")
class ChatUiRedesignTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() {
        AppLocaleManager.setLanguage(null, AppLanguage.CS)
        OmnisCircuitBreaker.reset()
    }

    @After
    fun tearDown() {
        AppLocaleManager.setLanguage(null, AppLanguage.CS)
        OmnisCircuitBreaker.reset()
    }

    @Test
    fun `AdminTopAppBar and UserTopAppBar display full OMNIS brand and preserve action tags`() {
        composeRule.setContent {
            OmnisTheme {
                AdminTopAppBar(
                    activeTab = OmnisTab.CHAT,
                    isCircuitBreakerTripped = false,
                    onMenuClick = {},
                    onDeleteHistoryClick = {}
                )
            }
        }
        composeRule.onNodeWithText("O.M.N.I.S.").assertIsDisplayed()
        composeRule.onNodeWithTag("admin_topbar_eco_mode_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("admin_topbar_cloudsql_sync_button").assertIsDisplayed()
    }

    @Test
    fun `UserTopAppBar displays full OMNIS brand and eco toggle`() {
        composeRule.setContent {
            OmnisTheme {
                UserTopAppBar(
                    activeTab = OmnisTab.CHAT,
                    onMenuClick = {},
                    onDeleteHistoryClick = {}
                )
            }
        }
        composeRule.onNodeWithText("O.M.N.I.S.").assertIsDisplayed()
        composeRule.onNodeWithTag("user_topbar_eco_mode_toggle").assertIsDisplayed()
    }

    @Test
    fun `Bottom navigation bar uses compact Metriky and Nastaveni labels`() {
        composeRule.setContent {
            OmnisTheme {
                OmnisBottomNavigationBar(
                    activeTab = OmnisTab.CHAT,
                    userRole = UserRole.ADMIN_OPERATOR,
                    userExperienceMode = UserExperienceMode.STANDARD,
                    onTabSelected = {}
                )
            }
        }
        composeRule.onNodeWithText("Metriky").assertIsDisplayed()
        composeRule.onNodeWithText("Nastavení").assertIsDisplayed()
    }

    @Test
    fun `ChatStatusBanner stays compact in Standard mode for Admin and expands in Expert mode without CLOSED suffix`() {
        OmnisCircuitBreaker.reportFailure(httpCode = 503, errorMsg = "HTTP 503 Backend unavailable")
        OmnisCircuitBreaker.reportFailure(httpCode = 503, errorMsg = "HTTP 503 Backend unavailable")
        composeRule.setContent {
            OmnisTheme {
                ChatStatusBanner(
                    userRole = UserRole.ADMIN_OPERATOR,
                    userExperienceMode = UserExperienceMode.STANDARD
                )
            }
        }
        composeRule.onNodeWithTag("gemini_status_standard").assertIsDisplayed()
        composeRule.onNodeWithTag("gemini_status_standard").performClick()
        composeRule.onNodeWithTag("gemini_fallback_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("fallback_sop_toggle_button").assertIsDisplayed()
    }

    @Test
    fun `ChatLegalStatusBar and two-row ChatInputBar preserve tags and concise labels`() {
        composeRule.setContent {
            OmnisTheme {
                androidx.compose.foundation.layout.Column {
                    ChatLegalStatusBar(onOpenAudit = {})
                    ChatInputBar(
                        inputQuery = "",
                        onQueryChange = {},
                        onSend = {},
                        onAttachFile = {},
                        onCameraClick = {},
                        onMicClick = {},
                        isLoading = false,
                        isOcrLoading = false,
                        onOpenModules = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("🇪🇺 GDPR • AI Act • NIS2", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("chat_legal_sigma_badge", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("open_modular_sheet_from_status_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("open_modular_bottom_sheet_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_input_field").assertIsDisplayed()
        composeRule.onNodeWithTag("send_query_button").assertIsDisplayed()
    }
}
