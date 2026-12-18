package com.example.ui

import android.app.Application
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.FakeOmnisDao
import com.example.api.GatewayFailureKind
import com.example.api.OmnisGeminiClient
import com.example.auth.OmnisAuthService
import com.example.auth.UserRole
import com.example.data.OmnisRecord
import com.example.data.OmnisRepository
import com.example.gateway.OmnisCircuitBreaker
import com.example.ui.chat.ChatMessageItem
import com.example.ui.chat.ChatView
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.OmnisTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], packageName = "com.example")
class CommunicationResilienceUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() {
        AppLocaleManager.setLanguage(null, AppLanguage.CS)
        OmnisCircuitBreaker.reset()
        OmnisAuthService.cleanup()
    }

    @After
    fun tearDown() {
        AppLocaleManager.setLanguage(null, AppLanguage.CS)
        OmnisCircuitBreaker.reset()
        OmnisAuthService.cleanup()
        OmnisGeminiClient.customApiService = null
    }

    @Test
    fun `chat message bubble hides System Intelligence boilerplate in STANDARD mode and meets 48dp targets`() {
        val record = OmnisRecord(
            id = 42L,
            role = "assistant",
            content = "Toto je čistá, přirozená odpověď bez technického šumu.",
            cognitiveProcess = "Fáze I-V AKGE-8D trace",
            followUpQuestions = "Další krok",
            valSys = 0.9f, valEcon = 0.85f, valPsych = 0.85f, valEco = 0.85f,
            valLaw = 0.9f, valSec = 0.95f, valPhys = 0.85f, valSoc = 0.88f,
            compositeScore = 0.91f,
            confidenceScore = 0.93f,
            qOmnisIndex = 0.94f,
            qualityTier = "EXCELLENT",
            defenseTier = "APPROVED",
            reliabilityStatus = "HIGH"
        )

        composeRule.setContent {
            OmnisTheme {
                ChatMessageItem(
                    record = record,
                    onQuickQuery = {},
                    userRole = UserRole.STANDARD_USER,
                    userExperienceMode = UserExperienceMode.STANDARD
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Asistent OMNIS").assertIsDisplayed()
        composeRule.onNodeWithText("Toto je čistá, přirozená odpověď bez technického šumu.").assertIsDisplayed()
        composeRule.onNodeWithText("O.M.N.I.S. INTELLIGENCE").assertDoesNotExist()
        composeRule.onNodeWithText("KONFIDENCE 93%").assertDoesNotExist()
        composeRule.onNodeWithText("Q_omnis: 94%").assertDoesNotExist()
        composeRule.onNodeWithText("[AKGE-8D: 91% UKOTVENO]").assertDoesNotExist()

        composeRule.onNodeWithContentDescription("Přečíst hlasem")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Kopírovat text")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
    }

    @Test
    fun `chat view displays calm failure banner with 48dp retry button`() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val repo = OmnisRepository(FakeOmnisDao())
        val viewModel = OmnisViewModel(application, repo)
        viewModel.chatFailureState.value = OmnisViewModel.ChatFailureState(
            userMessage = "Nepodařilo se spojit se serverem. Zkuste to prosím znovu.",
            failureKind = GatewayFailureKind.NETWORK,
            failedQuery = "Test banneru chyby"
        )

        composeRule.setContent {
            OmnisTheme {
                ChatView(viewModel = viewModel)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("chat_failure_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Nepodařilo se spojit se serverem. Zkuste to prosím znovu.").assertIsDisplayed()
        composeRule.onNodeWithTag("retry_query_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }
}
