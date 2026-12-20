package com.example.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.example.api.OmnisGeminiClient
import com.example.auth.UserRole
import com.example.data.sync.BackendReadiness
import com.example.data.sync.BackendReadinessStatus
import com.example.data.sync.ReadinessProbeRepository
import com.example.defense.OmnisPromptGateway
import com.example.engine.TopologicalInferenceEngine
import com.example.engine.TopologicalMetrics
import com.example.gateway.CircuitState
import com.example.gateway.GateId
import com.example.gateway.GatekeeperChainException
import com.example.gateway.GatekeeperG1G6
import com.example.gateway.GatekeeperPayload
import com.example.gateway.OmnisCircuitBreaker
import com.example.monitoring.TensorMonitorService
import com.example.ui.bottomsheet.OmnisModularBottomSheetContent
import com.example.ui.chat.ChatStatusBanner
import com.example.ui.common.EntropyStatus
import com.example.ui.common.OmnisCzechFormatter
import com.example.ui.common.PanelStateContainer
import com.example.ui.common.PanelUiState
import com.example.ui.common.TierAttemptTelemetry
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.OmnisTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], packageName = "com.example")
class Phase2MasterUnificationRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() {
        AppLocaleManager.setLanguage(null, AppLanguage.CS)
        OmnisCircuitBreaker.reset()
        OmnisGeminiClient.clearLastOnlineError()
        ReadinessProbeRepository.resetForTesting()
    }

    @After
    fun tearDown() {
        AppLocaleManager.setLanguage(null, AppLanguage.CS)
        OmnisCircuitBreaker.reset()
        OmnisGeminiClient.clearLastOnlineError()
        ReadinessProbeRepository.resetForTesting()
    }

    @Test
    fun `tensor monitor enforces orthogonal polarity for coherence C and stress sigma`() {
        assertFalse(TensorMonitorService.shouldTriggerSelfHealing(score = 0.88f, stressSigma = 0.18f))
        assertTrue(TensorMonitorService.shouldTriggerSelfHealing(score = 0.29f, stressSigma = 0.20f))
        assertTrue(TensorMonitorService.shouldTriggerSelfHealing(score = 0.90f, stressSigma = 0.75f))
    }

    @Test
    fun `topological engine computes euler chi dynamically and classifies entropy margin`() {
        val metrics = TopologicalInferenceEngine.evaluateTopologicalMetrics(
            domainScores = mapOf("SYS" to 0.9f, "ECON" to 0.8f),
            customNodesCount = 6,
            customEdgesCount = 10,
            customFacesCount = 0
        )
        assertEquals(1, metrics.betti0)
        assertEquals(5, metrics.betti1)
        assertEquals(0, metrics.betti2)
        assertEquals(-4, metrics.eulerCharacteristic)

        assertEquals(EntropyStatus.NOMINAL, EntropyStatus.fromEntropy(1.65f))
        assertEquals(EntropyStatus.WARNING, EntropyStatus.fromEntropy(2.068f))
        assertEquals(EntropyStatus.BLOCKED, EntropyStatus.fromEntropy(2.08f))

        try {
            TopologicalMetrics(
                vertices = 6,
                edges = 10,
                faces = 0,
                eulerCharacteristic = 1,
                betti0 = 1,
                betti1 = 5,
                betti2 = 0,
                shannonEntropy = 1.8f,
                isValid = true
            )
            fail("Expected IllegalArgumentException for inconsistent Euler characteristic")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("Euler"))
        }
    }

    @Test
    fun `gatekeeper G1-G6 redacts AQ secrets maps regulatory norms and blocks sigma over 0_85`() {
        val sanitized = GatekeeperG1G6.validateAndSanitize(
            GatekeeperPayload(
                query = "Ověř bezpečnost klíče AQ.SyntheticTestKey12345678 v produkci",
                systemStressSigma = 0.18f
            )
        )
        assertTrue(sanitized.redacted)
        assertTrue(sanitized.sanitizedQuery.contains("[REDACTED_KEY]"))
        assertFalse(sanitized.sanitizedQuery.contains("SyntheticTestKey12345678"))
        assertTrue(sanitized.auditTrail.any { it.gateId == GateId.G4 && it.passed })

        try {
            GatekeeperG1G6.validateAndSanitize(
                GatekeeperPayload(
                    query = "Analýza systémové stability v režimu vysoké zátěže",
                    systemStressSigma = 0.85f
                )
            )
            fail("Expected GatekeeperChainException at G5")
        } catch (ex: GatekeeperChainException) {
            assertEquals(GateId.G5, ex.gateId)
            assertTrue(ex.regulatoryNorm.contains("AKGE-8D"))
        }
    }

    @Test
    fun `prompt gateway separates detected vs suggested domain and review modal exposes close toggle and sticky actions`() {
        val gatewayResult = OmnisPromptGateway.processPromptGateway(
            rawText = "Pomoz mi",
            domain = "SYSTEMS_INTELLIGENCE",
            threshold = 0.70f
        )
        assertEquals("needs_review", gatewayResult.status)
        assertNull(gatewayResult.detectedDomain)
        assertNotNull(gatewayResult.suggestedDomain)

        var confirmedPrompt: String? = null
        var dismissed = false

        composeRule.setContent {
            OmnisTheme {
                PromptGatewayReviewModal(
                    reviewState = gatewayResult,
                    onConfirmed = { confirmedPrompt = it },
                    onBypassWithOriginal = {},
                    onDismiss = { dismissed = true }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("prompt_gateway_modal").assertIsDisplayed()
        composeRule.onNodeWithTag("prompt_gateway_close_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("prompt_gateway_rendered_preview")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithTag("prompt_gateway_source_tab")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("prompt_gateway_edit_field")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithTag("prompt_gateway_preview_tab")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("prompt_gateway_env_input").performScrollTo().performTextInput("Android Compose M3")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("prompt_gateway_confirm_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertNotNull(confirmedPrompt)

        composeRule.onNodeWithTag("prompt_gateway_close_button").performClick()
        composeRule.waitForIdle()
        assertTrue(dismissed)
    }

    @Test
    fun `chat status banner separates readyz infra from cascade attempts and requires manual reset confirmation`() {
        ReadinessProbeRepository.setReadinessForTesting(
            BackendReadiness(
                status = BackendReadinessStatus.READY,
                databaseHealthy = true,
                vaultLoaded = true,
                migrationsApplied = true
            )
        )
        OmnisCircuitBreaker.reportFailure(httpCode = 503, errorMsg = "All cascade tiers exhausted")
        OmnisCircuitBreaker.reportFailure(httpCode = 503, errorMsg = "All cascade tiers exhausted")
        OmnisGeminiClient.setTierAttemptsForTesting(
            listOf(
                TierAttemptTelemetry(
                    tierIndex = 1,
                    provider = "GEMINI",
                    modelId = "gemini-2.5-flash",
                    slotAlias = "GEMINI_PRIMARY",
                    httpStatus = 404,
                    latencyMs = 112L,
                    errorCode = "MODEL_NOT_FOUND",
                    errorDetail = "Model endpoint returned 404"
                ),
                TierAttemptTelemetry(
                    tierIndex = 2,
                    provider = "GROQ",
                    modelId = "llama-3.3-70b-versatile",
                    slotAlias = "GROQ_PRIMARY",
                    httpStatus = 503,
                    latencyMs = 240L,
                    errorCode = "UPSTREAM_UNAVAILABLE",
                    errorDetail = "Upstream pool overloaded"
                )
            )
        )

        composeRule.setContent {
            OmnisTheme {
                ChatStatusBanner(
                    userRole = UserRole.ADMIN_OPERATOR,
                    userExperienceMode = UserExperienceMode.EXPERT
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("gemini_fallback_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("readiness_status_badge").assertIsDisplayed()
        composeRule.onNodeWithText("Infra (/readyz): OK").assertIsDisplayed()
        composeRule.onNodeWithTag("cascade_tier_attempts_card").assertIsDisplayed()
        composeRule.onNodeWithTag("copy_cascade_diagnostics_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithTag("cascade_tier_attempts_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Model endpoint returned 404").assertIsDisplayed()

        composeRule.onNodeWithTag("circuit_breaker_reset_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("confirm_manual_reset_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(CircuitState.CLOSED, OmnisCircuitBreaker.telemetry.value.state)
    }

    @Test
    fun `bottom sheet isolates consumer OZ 2161_5 templates from technical sessions`() {
        composeRule.setContent {
            OmnisTheme {
                OmnisModularBottomSheetContent(
                    onDismiss = {},
                    onInjectToChat = {},
                    inputQuery = "Spustit zátěžový test"
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("domain_isolation_legal_notice")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("consumer_legal_oz_card").assertDoesNotExist()

        composeRule.onNodeWithTag("toggle_consumer_legal_domain_button")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("consumer_legal_oz_card")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("inject_oz_claim_button")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `panel state container renders loading empty error and data states`() {
        var uiState by mutableStateOf<PanelUiState<String>>(PanelUiState.Loading("Načítání dat…"))
        var resetClicks = 0
        var retryClicks = 0

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.setContent {
                OmnisTheme {
                    PanelStateContainer(
                        state = uiState,
                        testTagPrefix = "test_panel"
                    ) { value ->
                        androidx.compose.material3.Text(value)
                    }
                }
            }
            composeRule.mainClock.advanceTimeBy(100L)
            composeRule.onNodeWithTag("test_panel_loading").assertIsDisplayed()

            uiState = PanelUiState.Empty(
                title = "Prázdný přehled",
                detail = "Žádné záznamy neodpovídají filtru.",
                resetActionLabel = "Zobrazit vše",
                onResetAction = { resetClicks++ }
            )
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("test_panel_empty").assertIsDisplayed()
            composeRule.onNodeWithTag("test_panel_empty_reset_button").performClick()
            assertEquals(1, resetClicks)

            uiState = PanelUiState.Error(
                diagnosticCode = "E_503",
                message = "Dočasná chyba připojení",
                retryable = true,
                onRetry = { retryClicks++ }
            )
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("test_panel_error").assertIsDisplayed()
            composeRule.onNodeWithTag("test_panel_retry_button").performClick()
            assertEquals(1, retryClicks)

            uiState = PanelUiState.Data("Telemetrie OK")
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Telemetrie OK").assertIsDisplayed()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun `czech formatter formats comma decimals and masks key prefix safely`() {
        assertEquals("0,85", OmnisCzechFormatter.decimal(0.85, 2))
        assertEquals("••••1234", OmnisCzechFormatter.maskTailOnly("sk-or-v1-abcd1234"))
        assertFalse(OmnisCzechFormatter.maskTailOnly("sk-or-v1-abcd1234").contains("sk-or"))
    }
}
