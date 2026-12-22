package com.example.security

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import com.example.action.ResilienceManager
import com.example.api.OmnisGeminiClient
import com.example.auth.AuthSession
import com.example.auth.AuthenticationManager
import com.example.auth.OmnisAuthService
import com.example.auth.UserRole
import com.example.auth.jwt.JwtTokenManager
import com.example.config.DynamicRuntimeConfigManager
import com.example.defense.OmnisCircuitBreaker as DefenseCircuitBreaker
import com.example.gateway.CircuitState
import com.example.gateway.OmnisCircuitBreaker as GatewayCircuitBreaker
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], packageName = "com.example")
class ProductionAuditHardeningTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ResilienceManager.setCircuitState(ResilienceManager.CircuitState.CLOSED)
        OmnisAuthService.logout(context)
        DynamicRuntimeConfigManager.clearOnLogout()
    }

    @After
    fun tearDown() {
        ResilienceManager.setCircuitState(ResilienceManager.CircuitState.CLOSED)
        OmnisAuthService.logout(context)
        DynamicRuntimeConfigManager.clearOnLogout()
    }

    @Test
    fun circuitBreaker_gatewayResilienceManagerAndClientStaySynchronized() {
        assertEquals(2, OmnisGeminiClient.circuitBreaker.failureThreshold)
        assertEquals(CircuitState.CLOSED, GatewayCircuitBreaker.getCurrentState())
        assertEquals(ResilienceManager.CircuitState.CLOSED, ResilienceManager.circuitState.value)
        assertTrue(OmnisGeminiClient.circuitBreaker.canExecute())

        ResilienceManager.setCircuitState(ResilienceManager.CircuitState.OPEN)
        assertEquals(CircuitState.OPEN, GatewayCircuitBreaker.getCurrentState())
        assertEquals(DefenseCircuitBreaker.State.OPEN, OmnisGeminiClient.circuitBreaker.getState())
        assertFalse(OmnisGeminiClient.circuitBreaker.canExecute())

        ResilienceManager.setCircuitState(ResilienceManager.CircuitState.CLOSED)
        assertEquals(CircuitState.CLOSED, GatewayCircuitBreaker.getCurrentState())
        assertEquals(DefenseCircuitBreaker.State.CLOSED, OmnisGeminiClient.circuitBreaker.getState())
        assertTrue(OmnisGeminiClient.circuitBreaker.canExecute())

        GatewayCircuitBreaker.reportFailure(httpCode = 429, errorMsg = "Quota exceeded", retryAfterSeconds = 1L)
        assertEquals(ResilienceManager.CircuitState.OPEN, ResilienceManager.circuitState.value)
        assertEquals(5L, GatewayCircuitBreaker.telemetry.value.retryAfterSeconds)
        assertFalse(OmnisGeminiClient.circuitBreaker.canExecute())
    }

    @Test
    fun requireSecureBackendUrl_allowsHttpsAndRejectsPlaintextPublicHosts() {
        assertEquals(
            "https://omnisbysuseto.duckdns.org",
            DynamicRuntimeConfigManager.requireSecureBackendUrl("https://omnisbysuseto.duckdns.org/")
        )

        var rejectedInsecure = false
        try {
            DynamicRuntimeConfigManager.requireSecureBackendUrl("http://omnisbysuseto.duckdns.org")
        } catch (_: IllegalStateException) {
            rejectedInsecure = true
        }
        assertTrue("Public plain HTTP backend URL must be rejected", rejectedInsecure)
    }

    @Test
    fun unifiedModelRegistry_matchesBackendDefaultsAndRespectsRole() {
        val selectableIds = DynamicRuntimeConfigManager.UNIFIED_FALLBACK_MODELS
            .filter { it.isAvailable && it.isReachable }
            .map { it.modelId }
        assertEquals(
            listOf(
                "gemini-3.5-flash",
                "gemini-2.5-flash",
                "gemini-flash-latest",
                "gemini-3.1-pro-preview",
                "llama-3.3-70b-versatile",
                "openrouter/free"
            ),
            selectableIds
        )
        assertEquals(6, DynamicRuntimeConfigManager.UNIFIED_FALLBACK_MODELS.size)
        assertFalse(
            DynamicRuntimeConfigManager.UNIFIED_FALLBACK_MODELS.any {
                it.modelId.contains("gemma", ignoreCase = true) || it.provider.contains("ollama", ignoreCase = true)
            }
        )

        val stdToken = JwtTokenManager.createToken("std_user", UserRole.STANDARD_USER.name, 3600)
        AuthenticationManager.instance.saveExternalSession(
            context,
            AuthSession(token = stdToken, username = "std_user", role = UserRole.STANDARD_USER)
        )
        OmnisAuthService.init(context)
        assertEquals("gemini-3.5-flash", DynamicRuntimeConfigManager.getPreferredTextModel(ecoMode = true))
        assertEquals("gemini-2.5-flash", DynamicRuntimeConfigManager.getPreferredTextModel(ecoMode = false))

        val adminToken = JwtTokenManager.createToken("admin_op", UserRole.ADMIN_OPERATOR.name, 3600)
        AuthenticationManager.instance.saveExternalSession(
            context,
            AuthSession(token = adminToken, username = "admin_op", role = UserRole.ADMIN_OPERATOR)
        )
        OmnisAuthService.init(context)
        assertEquals("gemini-3.1-pro-preview", DynamicRuntimeConfigManager.getPreferredTextModel(ecoMode = false))
    }

    @Test
    fun manifestAndNetworkSecurityConfig_disableCleartextTraffic() {
        val appInfo = context.applicationInfo
        val cleartextFlagSet = (appInfo.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC) != 0
        assertFalse("AndroidManifest must have usesCleartextTraffic=false", cleartextFlagSet)

        val resId = context.resources.getIdentifier("network_security_config", "xml", context.packageName)
        assertTrue("res/xml/network_security_config.xml must exist", resId != 0)
    }
}
