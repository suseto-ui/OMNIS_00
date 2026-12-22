package com.example.ui

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import com.example.FakeOmnisDao
import com.example.api.OmnisGeminiClient
import com.example.auth.OmnisAuthService
import com.example.auth.UserRole
import com.example.data.OmnisRepository
import com.example.data.sync.BackendReadiness
import com.example.data.sync.BackendReadinessStatus
import com.example.monitoring.TensorMonitorService
import com.example.ui.chat.ChatLegalStatusBar
import com.example.ui.chat.buildDiagnosticCopyPayload
import com.example.ui.common.TierAttemptTelemetry
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.OmnisTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", packageName = "com.example")
class CascadeDiagnosticsAndLegalBarTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        AppLocaleManager.setLanguage(null, AppLanguage.CS)
        TensorMonitorService.stressTensorSigma.value = 0.0f
        OmnisAuthService.cleanup()
    }

    @After
    fun tearDown() {
        OmnisAuthService.cleanup()
        TensorMonitorService.stressTensorSigma.value = 0.18f
    }

    @Test
    fun `parseTierAttempts reads nested FastAPI detail payload and tier alias`() {
        val rawGeminiSecret = "AIza" + "A1b2C3d4".repeat(4)
        val payload = JSONObject().apply {
            put(
                "detail",
                JSONObject().apply {
                    put("error_code", "RATE_LIMITED")
                    put(
                        "tier_attempts",
                        JSONArray().apply {
                            put(
                                JSONObject().apply {
                                    put("tier", 2)
                                    put("provider", "GEMINI")
                                    put("model_id", "gemini-flash-latest")
                                    put("slot_alias", "GEMINI_PRIMARY")
                                    put("http_status", 404)
                                    put("latency_ms", 120)
                                    put("error_code", "HTTP_404")
                                    put("error_detail", "Model not found key=$rawGeminiSecret")
                                }
                            )
                        }
                    )
                }
            )
        }

        val attempts = OmnisGeminiClient.parseTierAttemptsForTesting(payload)
        assertEquals(1, attempts.size)
        val first = attempts.first()
        assertEquals(2, first.tierIndex)
        assertEquals("GEMINI", first.provider)
        assertEquals(404, first.httpStatus)
        assertEquals(120L, first.latencyMs)
        assertFalse(first.errorDetail.orEmpty().contains(rawGeminiSecret))
        assertTrue(first.errorDetail.orEmpty().contains("[REDACTED_KEY]"))

        val reason = OmnisGeminiClient.formatExhaustedReason(attempts, httpCode = 503)
        assertTrue(reason.contains("HTTP 503"))
        assertTrue(reason.contains("HTTP 404"))
        assertTrue(reason.contains("GEMINI_PRIMARY"))
        assertTrue(reason.contains("120 ms"))
        assertFalse(reason.contains(rawGeminiSecret))
    }

    @Test
    fun `buildDiagnosticCopyPayload redacts secrets while keeping readiness and tier telemetry`() {
        val fakeSecret = "sk-or-v1-" + "m1n2b3v4".repeat(4)
        val output = buildDiagnosticCopyPayload(
            headerTitle = "AI služba nedostupná",
            summaryText = "Bearer eyJhbGciOiJIUzI1NiJ9.abcdef",
            readiness = BackendReadiness(
                status = BackendReadinessStatus.READY,
                databaseHealthy = true,
                vaultLoaded = true,
                migrationsApplied = true
            ),
            tierAttempts = listOf(
                TierAttemptTelemetry(
                    tierIndex = 1,
                    provider = "OPENROUTER",
                    modelId = "openrouter/free",
                    slotAlias = "OPENROUTER_PRIMARY",
                    httpStatus = 429,
                    latencyMs = 450,
                    errorCode = "HTTP_429",
                    errorDetail = "Quota hit token=$fakeSecret"
                )
            )
        )
        assertTrue(output.contains("Infra (/readyz): READY"))
        assertTrue(output.contains("http=429"))
        assertTrue(output.contains("code=HTTP_429"))
        assertFalse(output.contains(fakeSecret))
        assertTrue(output.contains("[REDACTED_KEY]"))
    }

    @Test
    fun `ChatLegalStatusBar renders Czech comma sigma and accurate GDPR AI Act NIS2 copy`() {
        TensorMonitorService.stressTensorSigma.value = 0.0f
        composeRule.setContent {
            OmnisTheme {
                androidx.compose.foundation.layout.Column(
                    modifier = androidx.compose.ui.Modifier.fillMaxSize()
                ) {
                    ChatLegalStatusBar()
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("σ 0,00", substring = true, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("chat_legal_sigma_badge", useUnmergedTree = true).assertExists()

        // Expand compliance bar and verify separated legal references
        composeRule.onNodeWithTag("chat_legal_status_toggle_row")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("v normě (< 0,85 = OK)", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("GDPR (čl. 5, 25, 32)", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("EU AI Act (čl. 5 a 50)", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("NIS2 (čl. 21)", substring = true).assertIsDisplayed()
    }

    @Test
    fun `openAdminServerVault enforces RBAC between STANDARD_USER and ADMIN_OPERATOR`() {
        Dispatchers.setMain(testDispatcher)
        try {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val vm = OmnisViewModel(app, OmnisRepository(FakeOmnisDao()), testDispatcher, testDispatcher)

            OmnisAuthService.setRoleForTesting(UserRole.STANDARD_USER)
            assertFalse(vm.openAdminServerVault())
            assertFalse(vm.pendingOpenServerVault.value)
            assertEquals(OmnisTab.CHAT, vm.activeTab.value)

            OmnisAuthService.setRoleForTesting(UserRole.ADMIN_OPERATOR)
            assertTrue(vm.openAdminServerVault())
            assertTrue(vm.pendingOpenServerVault.value)
            assertEquals(OmnisTab.ADMIN, vm.activeTab.value)

            vm.consumePendingOpenServerVault()
            assertFalse(vm.pendingOpenServerVault.value)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
