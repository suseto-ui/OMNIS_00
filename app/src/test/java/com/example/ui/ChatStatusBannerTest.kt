package com.example.ui

import android.content.Context
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.auth.UserRole
import com.example.data.sync.BackendReadiness
import com.example.data.sync.BackendReadinessStatus
import com.example.data.sync.ReadinessProbeRepository
import com.example.gateway.HttpResponseTelemetryParser
import com.example.gateway.OmnisCircuitBreaker
import com.example.ui.admin.AdminDbHealthCard
import com.example.ui.admin.AdminSqlCipherAndAuthCard
import com.example.ui.chat.ChatStatusBanner
import com.example.ui.components.SyncStatusComponent
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.OmnisTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], packageName = "com.example")
class ChatStatusBannerTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() {
        AppLocaleManager.setLanguage(null, AppLanguage.CS)
        OmnisCircuitBreaker.reset()
        ReadinessProbeRepository.resetForTesting()
    }

    @After
    fun tearDown() {
        AppLocaleManager.setLanguage(null, AppLanguage.CS)
        OmnisCircuitBreaker.reset()
        ReadinessProbeRepository.resetForTesting()
    }

    @Test
    fun `standard user 429 cooldown renders calm pill without quota or reset controls`() {
        val telemetry = HttpResponseTelemetryParser.parse(
            httpCode = 429,
            retryAfterHeader = "20",
            limitHeader = "30",
            remainingHeader = "0"
        )
        OmnisCircuitBreaker.reportFailure(telemetry)

        composeRule.setContent {
            OmnisTheme {
                ChatStatusBanner(
                    userRole = UserRole.STANDARD_USER,
                    userExperienceMode = UserExperienceMode.STANDARD
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("gemini_status_standard").assertIsDisplayed()
        composeRule.onNodeWithTag("rate_limit_cooldown_pill").assertIsDisplayed()
        composeRule.onNodeWithText("Limit požadavků aktivní — opakování za 20 s").assertIsDisplayed()
        composeRule.onNodeWithTag("rate_limit_quota_detail").assertDoesNotExist()
        composeRule.onNodeWithTag("circuit_breaker_reset_button").assertDoesNotExist()
    }

    @Test
    fun `expert mode 429 cooldown shows quota disables reset and exposes 48dp recheck`() {
        val telemetry = HttpResponseTelemetryParser.parse(
            httpCode = 429,
            retryAfterHeader = "14",
            limitHeader = "30",
            remainingHeader = "0"
        )
        OmnisCircuitBreaker.reportFailure(telemetry)
        ReadinessProbeRepository.setReadinessForTesting(
            BackendReadiness(
                status = BackendReadinessStatus.READY,
                databaseHealthy = true,
                vaultLoaded = true,
                migrationsApplied = true
            )
        )
        var recheckCount = 0

        composeRule.setContent {
            OmnisTheme {
                ChatStatusBanner(
                    userRole = UserRole.STANDARD_USER,
                    userExperienceMode = UserExperienceMode.EXPERT,
                    onRecheckReadiness = { recheckCount++ }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("gemini_fallback_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("rate_limit_cooldown_pill").assertIsDisplayed()
        composeRule.onNodeWithTag("rate_limit_quota_detail").assertIsDisplayed()
        composeRule.onNodeWithText("Zbývající požadavky: 0 / 30").assertIsDisplayed()
        composeRule.onNodeWithTag("circuit_breaker_reset_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("readiness_status_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("readiness_recheck_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, recheckCount)
    }

    @Test
    fun `admin operator override requires dialog confirmation and resets breaker while preserving quota`() {
        val telemetry = HttpResponseTelemetryParser.parse(
            httpCode = 429,
            retryAfterHeader = "25",
            limitHeader = "30",
            remainingHeader = "0"
        )
        OmnisCircuitBreaker.reportFailure(telemetry)

        composeRule.setContent {
            OmnisTheme {
                ChatStatusBanner(
                    userRole = UserRole.ADMIN_OPERATOR,
                    userExperienceMode = UserExperienceMode.EXPERT
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("circuit_breaker_reset_button")
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("confirm_operator_override_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val after = OmnisCircuitBreaker.telemetry.value
        assertEquals(com.example.gateway.CircuitState.CLOSED, after.state)
        assertTrue(after.quota?.hasRpmData == true)
    }

    @Test
    fun `sync and admin health cards render readyz subsystems and 48dp touch targets`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().build()
        )
        ReadinessProbeRepository.setReadinessForTesting(
            BackendReadiness(
                status = BackendReadinessStatus.DEGRADED_503,
                databaseHealthy = true,
                vaultLoaded = false,
                migrationsApplied = true,
                reasons = listOf("vault_not_loaded")
            )
        )

        composeRule.setContent {
            OmnisTheme {
                androidx.compose.foundation.layout.Column(
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    SyncStatusComponent()
                    AdminDbHealthCard(
                        localCount = 12,
                        postgresSyncedCount = 10,
                        unSyncedCount = 2
                    )
                    AdminSqlCipherAndAuthCard()
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sync_status_component").assertIsDisplayed()
        composeRule.onNodeWithTag("readiness_recheck_button").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("btn_live_cloudsql_sync").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("btn_test_cloudsql_conn").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("btn_test_biometric_prompt").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("btn_test_with_jwt").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("btn_test_without_jwt").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("btn_test_admin_jwt").performScrollTo().assertHeightIsAtLeast(48.dp)
    }
}
