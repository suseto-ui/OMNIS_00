package com.example.localization

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.ui.OmnisTab
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.localization.OmnisStrings
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppLocaleManagerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppLocaleManager.initialize(context)
    }

    @Test
    fun `test language toggle switches between Czech and English`() {
        AppLocaleManager.setLanguage(context, AppLanguage.CS)
        assertEquals(AppLanguage.CS, AppLocaleManager.currentLanguage.value)
        assertFalse(AppLocaleManager.isEnglish)

        AppLocaleManager.toggleLanguage(context)
        assertEquals(AppLanguage.EN, AppLocaleManager.currentLanguage.value)
        assertTrue(AppLocaleManager.isEnglish)

        AppLocaleManager.toggleLanguage(context)
        assertEquals(AppLanguage.CS, AppLocaleManager.currentLanguage.value)
        assertFalse(AppLocaleManager.isEnglish)
    }

    @Test
    fun `test OmnisStrings localization returns correct titles for CS and EN`() {
        assertEquals("Kognitivní Chat", OmnisStrings.tabTitle(OmnisTab.CHAT, AppLanguage.CS))
        assertEquals("Cognitive Chat", OmnisStrings.tabTitle(OmnisTab.CHAT, AppLanguage.EN))

        assertEquals("Kokpit", OmnisStrings.tabTitle(OmnisTab.DASHBOARD, AppLanguage.CS))
        assertEquals("Cockpit", OmnisStrings.tabTitle(OmnisTab.DASHBOARD, AppLanguage.EN))

        assertEquals("Produkční Audit", OmnisStrings.tabTitle(OmnisTab.PRODUCTION_AUDIT, AppLanguage.CS))
        assertEquals("Production Audit", OmnisStrings.tabTitle(OmnisTab.PRODUCTION_AUDIT, AppLanguage.EN))

        assertEquals("Matice Dopadů", OmnisStrings.tabTitle(OmnisTab.MATRIX, AppLanguage.CS))
        assertEquals("Impact Matrix", OmnisStrings.tabTitle(OmnisTab.MATRIX, AppLanguage.EN))

        assertEquals("Plánovač Scénářů", OmnisStrings.tabTitle(OmnisTab.SCENARIOS, AppLanguage.CS))
        assertEquals("Scenario Planner", OmnisStrings.tabTitle(OmnisTab.SCENARIOS, AppLanguage.EN))

        assertEquals("Kauzální Simulátor", OmnisStrings.tabTitle(OmnisTab.CAUSAL_SIMULATOR, AppLanguage.CS))
        assertEquals("Causal Simulator", OmnisStrings.tabTitle(OmnisTab.CAUSAL_SIMULATOR, AppLanguage.EN))

        assertEquals("Synchronizační Fronta", OmnisStrings.tabTitle(OmnisTab.SYNC_LOGS, AppLanguage.CS))
        assertEquals("Sync Queue", OmnisStrings.tabTitle(OmnisTab.SYNC_LOGS, AppLanguage.EN))

        assertEquals("APEX Telemetrie", OmnisStrings.tabTitle(OmnisTab.APEX_DASHBOARD, AppLanguage.CS))
        assertEquals("APEX Telemetry", OmnisStrings.tabTitle(OmnisTab.APEX_DASHBOARD, AppLanguage.EN))

        assertEquals("PROČISTIT DB", OmnisStrings.auditPruneDb(AppLanguage.CS))
        assertEquals("PRUNE DB", OmnisStrings.auditPruneDb(AppLanguage.EN))
        assertEquals("Přepnout na Experta ⚡", OmnisStrings.beginnerSwitchToExpert(AppLanguage.CS))
    }
}
