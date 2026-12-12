package com.example.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.TestSemanticChatView
import com.example.auth.OmnisAuthService
import com.example.auth.UserRole
import com.example.data.OmnisArtifact
import com.example.data.OmnisGoal
import com.example.data.OmnisRecord
import com.example.mapOmnisRecordsToSemanticRecords
import com.example.ui.admin.AdminDrawerContent
import com.example.ui.admin.AdminHubView
import com.example.ui.admin.AdminTopAppBar
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.settings.SettingsView
import com.example.ui.theme.OmnisTheme
import com.example.ui.user.UserDrawerContent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], packageName = "com.example")
class NavigationParityAndPanelsTest {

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
    fun bottomNavigationBar_localizesMetricsForExpertStandardUser() {
        composeRule.setContent {
            OmnisTheme {
                OmnisBottomNavigationBar(
                    activeTab = OmnisTab.CHAT,
                    userRole = UserRole.STANDARD_USER,
                    userExperienceMode = UserExperienceMode.EXPERT,
                    onTabSelected = {}
                )
            }
        }
        composeRule.onNodeWithText("Metriky").assertIsDisplayed()
        composeRule.onNodeWithTag("bottom_nav_core_telemetry").assertIsDisplayed()

        AppLocaleManager.setLanguage(null, AppLanguage.EN)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Metrics").assertIsDisplayed()
    }

    @Test
    fun userDrawer_exposesAll18UserRoutesAndBlocksAllAdminRoutes() {
        composeRule.setContent {
            OmnisTheme {
                UserDrawerContent(
                    activeTab = OmnisTab.CHAT,
                    onTabSelected = {},
                    onLogoutClick = {}
                )
            }
        }

        composeRule.onNodeWithTag("user_drawer_profile_header").assertExists()

        val expectedUserTags = listOf(
            "user_drawer_item_chat",
            "user_drawer_item_nexus",
            "user_drawer_item_memory",
            "user_drawer_item_analytics",
            "user_drawer_item_dialectics",
            "user_drawer_item_multi_agent_debate",
            "user_drawer_item_causal_simulator",
            "user_drawer_item_tensor_oversight",
            "user_drawer_item_dashboard",
            "user_drawer_item_goals",
            "user_drawer_item_scenarios",
            "user_drawer_item_artifacts",
            "user_drawer_item_reputation",
            "user_drawer_item_core_telemetry",
            "user_drawer_item_sync_logs",
            "user_drawer_item_guide",
            "user_drawer_item_settings"
        )
        expectedUserTags.forEach { tag ->
            composeRule.onNodeWithTag(tag).assertExists()
        }

        val forbiddenAdminTags = listOf(
            "user_drawer_item_admin",
            "user_drawer_item_nodes",
            "user_drawer_item_matrix",
            "user_drawer_item_telemetry",
            "user_drawer_item_test_semantic",
            "user_drawer_item_dev_prompt_lab",
            "user_drawer_item_production_audit",
            "user_drawer_item_apex_dashboard"
        )
        forbiddenAdminTags.forEach { tag ->
            composeRule.onNodeWithTag(tag).assertDoesNotExist()
        }
    }

    @Test
    fun adminDrawer_exposesAdminRoutesAndLocalizesOnEnglishSwitch() {
        composeRule.setContent {
            OmnisTheme {
                AdminDrawerContent(
                    activeTab = OmnisTab.ADMIN,
                    isCircuitBreakerTripped = false,
                    onTabSelected = {},
                    onToggleCircuitBreaker = {},
                    onLogoutClick = {}
                )
            }
        }

        val expectedAdminTags = listOf(
            "admin_drawer_profile_header",
            "admin_drawer_gateway_switch",
            "admin_drawer_breaker_switch",
            "admin_drawer_item_admin",
            "admin_drawer_item_apex_dashboard",
            "admin_drawer_item_nodes",
            "admin_drawer_item_matrix",
            "admin_drawer_item_telemetry",
            "admin_drawer_item_dev_prompt_lab",
            "admin_drawer_item_test_semantic",
            "admin_drawer_item_production_audit"
        )
        expectedAdminTags.forEach { tag ->
            composeRule.onNodeWithTag(tag).assertExists()
        }

        AppLocaleManager.setLanguage(null, AppLanguage.EN)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Production Audit", substring = true).assertExists()
    }

    @Test
    fun adminHubView_displaysVaultChipAndRendersServerVaultCardOnClick() {
        OmnisAuthService.setRoleForTesting(UserRole.ADMIN_OPERATOR)

        composeRule.setContent {
            OmnisTheme {
                AdminHubView(
                    records = emptyList(),
                    onExecuteAction = {},
                    isRunningAction = false,
                    actionLogs = emptyList(),
                    fragments = emptyList(),
                    isConsolidating = false,
                    onConsolidateMemory = {},
                    onDeleteMemoryFragment = {},
                    onNavigateToChat = {},
                    onPurgeSyncedRecords = {}
                )
            }
        }

        composeRule.onNodeWithTag("admin_hub_chip_vault").assertIsDisplayed()
        composeRule.onNodeWithTag("admin_hub_chip_vault").performClick()
        composeRule.onNodeWithTag("gemini_api_key_diagnostic_card").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_sequence_controller").assertExists()
        composeRule.onNodeWithTag("vault_mode_auto_button").assertExists()
        composeRule.onNodeWithTag("vault_mode_manual_button").assertExists()
        composeRule.onNodeWithTag("vault_slot_select_GEMINI_PRIMARY").assertExists()
        composeRule.onNodeWithTag("vault_rotate_next_key_button").assertExists()
        composeRule.onNodeWithTag("vault_exec_model_gemini-3.5-flash").assertExists()
    }

    @Test
    fun adminTopAppBar_rendersOnlineDotAndLogoutMenuItem() {
        var logoutClicked = false
        composeRule.setContent {
            OmnisTheme {
                AdminTopAppBar(
                    activeTab = OmnisTab.CHAT,
                    isCircuitBreakerTripped = false,
                    isCloudOnline = true,
                    onMenuClick = {},
                    onDeleteHistoryClick = {},
                    onLogoutClick = { logoutClicked = true }
                )
            }
        }

        composeRule.onNodeWithTag("admin_topbar_online_dot").assertIsDisplayed()
        composeRule.onNodeWithTag("admin_topbar_more_button").performClick()
        composeRule.onNodeWithTag("admin_topbar_logout_item").assertIsDisplayed()
        composeRule.onNodeWithTag("admin_topbar_logout_item").performClick()
        assertEquals(true, logoutClicked)
    }

    @Test
    fun settingsView_displaysModelSelectorAndExportsRealBackupCounts() {
        OmnisAuthService.setRoleForTesting(UserRole.STANDARD_USER)
        val sampleRecords = listOf(
            OmnisRecord(
                id = 42L,
                role = "assistant",
                content = "Verified 8D synthesis"
            )
        )
        val sampleGoals = listOf(
            OmnisGoal(
                id = 1L,
                title = "Stabilize Vault",
                description = "Verify Server Vault slots",
                status = "ACTIVE",
                priority = 1,
                progress = 0.5f,
                tasksJson = "[]"
            )
        )
        val sampleArtifacts = listOf(
            OmnisArtifact(
                id = 2L,
                title = "Audit Script",
                type = "SCRIPT",
                language = "kotlin",
                content = "println(\"OK\")"
            )
        )

        composeRule.setContent {
            OmnisTheme {
                SettingsView(
                    userExperienceMode = UserExperienceMode.STANDARD,
                    onExperienceModeChange = {},
                    onSpeak = {},
                    records = sampleRecords,
                    goals = sampleGoals,
                    artifacts = sampleArtifacts
                )
            }
        }

        composeRule.onNodeWithTag("ai_model_settings_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("admin_execution_override_card").assertDoesNotExist()
        composeRule.onNodeWithTag("export_backup_button").performScrollTo().performClick()
        composeRule.onNodeWithText("1 záznamů", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun settingsView_showsAdminExecutionOverrideOnlyForAdminOperator() {
        OmnisAuthService.setRoleForTesting(UserRole.ADMIN_OPERATOR)

        composeRule.setContent {
            OmnisTheme {
                SettingsView(
                    userExperienceMode = UserExperienceMode.EXPERT,
                    onExperienceModeChange = {},
                    onSpeak = {}
                )
            }
        }

        composeRule.onNodeWithTag("admin_execution_override_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_admin_mode_auto").assertExists()
        composeRule.onNodeWithTag("settings_admin_mode_manual").assertExists()
        composeRule.onNodeWithTag("admin_exec_next_key_button").assertExists()
        composeRule.onNodeWithTag("admin_exec_slot_GEMINI_PRIMARY").assertExists()
        composeRule.onNodeWithTag("admin_exec_slot_GEMINI_BACKUP_2").assertExists()
        composeRule.onNodeWithTag("admin_exec_slot_GEMINI_BACKUP_3").assertExists()
        composeRule.onNodeWithTag("admin_exec_model_gemini-3.1-pro-preview").assertExists()
    }

    @Test
    fun semanticRecordMapper_andTestSemanticChatView_wire8DAnchors() {
        val records = listOf(
            OmnisRecord(
                id = 99L,
                role = "assistant",
                content = "Cauzální analýza dokončena",
                valSys = 0.91f,
                valSec = 0.88f
            )
        )
        val mapped = mapOmnisRecordsToSemanticRecords(
            records = records,
            weightOverrides = mapOf((99L to "SYS") to 0.77f),
            isEnglish = true
        )
        assertEquals(1, mapped.size)
        val anchors = mapped.first().anchors["AKGE-8D Tensor Dimensions"].orEmpty()
        assertEquals(8, anchors.size)
        assertEquals(0.77f, anchors.first { it.word == "SYS" }.weight, 0.001f)

        composeRule.setContent {
            OmnisTheme {
                TestSemanticChatView(
                    records = mapped,
                    isLoading = false,
                    inputQuery = "",
                    onQueryChange = {},
                    onSend = {},
                    onWeightChange = { _, _, _, _ -> },
                    onReSynthesize = { _, _ -> }
                )
            }
        }
        composeRule.onNodeWithTag("test_semantic_chat_view").assertIsDisplayed()
        composeRule.onNodeWithTag("test_semantic_resynth_btn").assertExists()
    }
}
