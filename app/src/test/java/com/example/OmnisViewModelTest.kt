package com.example

import com.example.ui.OmnisTab
import com.example.ui.OmnisViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import androidx.test.core.app.ApplicationProvider
import android.app.Application

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class OmnisViewModelTest {

    private lateinit var viewModel: OmnisViewModel
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        com.example.api.OmnisGeminiClient.ioDispatcher = testDispatcher
        com.example.auth.OmnisAuthService.cleanup()
        com.example.auth.OmnisAuthService.setRoleForTesting(com.example.auth.UserRole.STANDARD_USER)
        val application = ApplicationProvider.getApplicationContext<Application>()
        val repository = com.example.data.OmnisRepository(FakeOmnisDao())
        viewModel = OmnisViewModel(application, repository, testDispatcher, testDispatcher)
    }

    @After
    fun tearDown() {
        com.example.auth.OmnisAuthService.cleanup()
        com.example.api.OmnisGeminiClient.ioDispatcher = Dispatchers.IO
        Dispatchers.resetMain()
    }

    @Test
    fun `test initial tab is CHAT for standard user`() {
        com.example.auth.OmnisAuthService.setRoleForTesting(com.example.auth.UserRole.STANDARD_USER)
        assertEquals(OmnisTab.CHAT, viewModel.activeTab.value)
    }

    @Test
    fun `test RBAC protection prevents standard user from accessing admin tabs`() {
        com.example.auth.OmnisAuthService.setRoleForTesting(com.example.auth.UserRole.STANDARD_USER)
        viewModel.setTab(OmnisTab.NODES)
        // Admin tab NODES must be rejected and fallback to CHAT
        assertEquals(OmnisTab.CHAT, viewModel.activeTab.value)

        viewModel.setTab(OmnisTab.MATRIX)
        assertEquals(OmnisTab.CHAT, viewModel.activeTab.value)
    }

    @Test
    fun `test state transitions between all tabs for admin`() {
        com.example.auth.OmnisAuthService.setRoleForTesting(com.example.auth.UserRole.ADMIN_OPERATOR)

        // Test CHAT to ANALYTICS
        viewModel.setTab(OmnisTab.ANALYTICS)
        assertEquals(OmnisTab.ANALYTICS, viewModel.activeTab.value)

        // Test ANALYTICS to MEMORY
        viewModel.setTab(OmnisTab.MEMORY)
        assertEquals(OmnisTab.MEMORY, viewModel.activeTab.value)

        // Test MEMORY to NODES
        viewModel.setTab(OmnisTab.NODES)
        assertEquals(OmnisTab.NODES, viewModel.activeTab.value)

        // Test NODES to DASHBOARD
        viewModel.setTab(OmnisTab.DASHBOARD)
        assertEquals(OmnisTab.DASHBOARD, viewModel.activeTab.value)

        // Test DASHBOARD to MATRIX
        viewModel.setTab(OmnisTab.MATRIX)
        assertEquals(OmnisTab.MATRIX, viewModel.activeTab.value)

        // Test MATRIX to TEST_SEMANTIC
        viewModel.setTab(OmnisTab.TEST_SEMANTIC)
        assertEquals(OmnisTab.TEST_SEMANTIC, viewModel.activeTab.value)

        // Test TEST_SEMANTIC back to CHAT
        viewModel.setTab(OmnisTab.CHAT)
        assertEquals(OmnisTab.CHAT, viewModel.activeTab.value)
    }

    @Test
    fun `test proficiency level switching`() {
        assertEquals(com.example.auth.ProficiencyLevel.BEGINNER, viewModel.proficiencyLevel.value)
        viewModel.setProficiencyLevel(com.example.auth.ProficiencyLevel.EXPERT)
        assertEquals(com.example.auth.ProficiencyLevel.EXPERT, viewModel.proficiencyLevel.value)
        viewModel.setProficiencyLevel(com.example.auth.ProficiencyLevel.BEGINNER)
        assertEquals(com.example.auth.ProficiencyLevel.BEGINNER, viewModel.proficiencyLevel.value)
    }

    @Test
    fun `test admin in beginner mode maintains admin permissions`() {
        com.example.auth.OmnisAuthService.setRoleForTesting(com.example.auth.UserRole.ADMIN_OPERATOR)
        viewModel.setProficiencyLevel(com.example.auth.ProficiencyLevel.BEGINNER)

        // Admin can still switch to admin tabs even when in BEGINNER proficiency level
        viewModel.setTab(OmnisTab.ADMIN)
        assertEquals(OmnisTab.ADMIN, viewModel.activeTab.value)
    }

    @Test
    fun `test LIFO tab backstack popTab and canNavigateBack transitions`() {
        com.example.auth.OmnisAuthService.setRoleForTesting(com.example.auth.UserRole.ADMIN_OPERATOR)
        assertEquals(OmnisTab.CHAT, viewModel.activeTab.value)
        assertEquals(false, viewModel.canNavigateBack.value)

        viewModel.setTab(OmnisTab.GOALS)
        viewModel.setTab(OmnisTab.ARTIFACTS)
        viewModel.setTab(OmnisTab.ADMIN)
        assertEquals(true, viewModel.canNavigateBack.value)
        assertEquals(OmnisTab.ADMIN, viewModel.activeTab.value)

        assertEquals(true, viewModel.popTab())
        assertEquals(OmnisTab.ARTIFACTS, viewModel.activeTab.value)
        assertEquals(true, viewModel.canNavigateBack.value)

        assertEquals(true, viewModel.popTab())
        assertEquals(OmnisTab.GOALS, viewModel.activeTab.value)
        assertEquals(true, viewModel.canNavigateBack.value)

        assertEquals(true, viewModel.popTab())
        assertEquals(OmnisTab.CHAT, viewModel.activeTab.value)
        assertEquals(false, viewModel.canNavigateBack.value)

        assertEquals(false, viewModel.popTab())
        assertEquals(OmnisTab.CHAT, viewModel.activeTab.value)
    }

    @Test
    fun `test switchToUserPreview strips admin tabs from backstack and resets active admin tab`() {
        com.example.auth.OmnisAuthService.setRoleForTesting(com.example.auth.UserRole.ADMIN_OPERATOR)
        viewModel.setTab(OmnisTab.GOALS)
        viewModel.setTab(OmnisTab.MATRIX)
        viewModel.setTab(OmnisTab.ADMIN)
        assertEquals(OmnisTab.ADMIN, viewModel.activeTab.value)

        assertEquals(true, viewModel.switchToUserPreview())
        assertEquals(OmnisTab.CHAT, viewModel.activeTab.value)
        assertEquals(true, viewModel.canNavigateBack.value)

        // Popping from CHAT after stripping MATRIX/ADMIN should return to GOALS, never MATRIX
        assertEquals(true, viewModel.popTab())
        assertEquals(OmnisTab.GOALS, viewModel.activeTab.value)
    }

    @Test
    fun `test logout clears backstack and resets active tab to CHAT`() {
        com.example.auth.OmnisAuthService.setRoleForTesting(com.example.auth.UserRole.STANDARD_USER)
        viewModel.setTab(OmnisTab.GOALS)
        viewModel.setTab(OmnisTab.SETTINGS)
        assertEquals(true, viewModel.canNavigateBack.value)

        viewModel.logout()
        assertEquals(OmnisTab.CHAT, viewModel.activeTab.value)
        assertEquals(false, viewModel.canNavigateBack.value)
    }
}
