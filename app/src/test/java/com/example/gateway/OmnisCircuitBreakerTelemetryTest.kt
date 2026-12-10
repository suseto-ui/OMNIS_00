package com.example.gateway

import com.example.auth.UserRole
import com.example.telemetry.TelemetryEngine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], packageName = "com.example")
class OmnisCircuitBreakerTelemetryTest {

    private val fakeClock = AtomicLong(1_000_000L)

    @Before
    fun setUp() {
        OmnisCircuitBreaker.reset()
        OmnisCircuitBreaker.setClockForTesting { fakeClock.get() }
    }

    @After
    fun tearDown() {
        OmnisCircuitBreaker.setClockForTesting(null)
        OmnisCircuitBreaker.reset()
    }

    @Test
    fun `429 telemetry starts OPEN countdown and transitions OPEN to HALF_OPEN to CLOSED`() {
        val telemetry = HttpResponseTelemetryParser.parse(
            httpCode = 429,
            retryAfterHeader = "20",
            limitHeader = "30",
            remainingHeader = "0",
            rawBody = """{"detail":"Rate limited"}""",
            nowMs = fakeClock.get()
        )
        OmnisCircuitBreaker.reportFailure(telemetry)

        val openSnap = OmnisCircuitBreaker.telemetry.value
        assertEquals(CircuitState.OPEN, openSnap.state)
        assertEquals(429, openSnap.lastHttpCode)
        assertEquals(20L, openSnap.retryAfterSeconds)
        assertEquals(20L, openSnap.cooldownRemainingSeconds)
        assertEquals(1_020_000L, openSnap.cooldownExpiresAtMs)
        assertTrue(openSnap.isRateLimitCooldownActive)
        assertEquals(30, openSnap.quota?.limit)
        assertEquals(0, openSnap.quota?.remaining)
        assertEquals(QuotaSource.SERVER_HEADERS, openSnap.quota?.source)
        assertFalse(OmnisCircuitBreaker.tryAcquireRequestPermission())

        // Advance 12s -> 8s remaining
        fakeClock.addAndGet(12_000L)
        OmnisCircuitBreaker.tickNowForTesting()
        assertEquals(8L, OmnisCircuitBreaker.telemetry.value.cooldownRemainingSeconds)
        assertEquals(CircuitState.OPEN, OmnisCircuitBreaker.telemetry.value.state)

        // Advance past deadline -> atomic transition to HALF_OPEN
        fakeClock.addAndGet(8_000L)
        OmnisCircuitBreaker.tickNowForTesting()
        val halfOpenSnap = OmnisCircuitBreaker.telemetry.value
        assertEquals(CircuitState.HALF_OPEN, halfOpenSnap.state)
        assertEquals(0L, halfOpenSnap.cooldownRemainingSeconds)

        // Single probe lock allows first caller, blocks concurrent duplicate
        assertTrue(OmnisCircuitBreaker.tryAcquireRequestPermission())
        assertFalse(OmnisCircuitBreaker.tryAcquireRequestPermission())

        // Success closes breaker and refreshes quota
        val successTelemetry = HttpResponseTelemetryParser.parse(
            httpCode = 200,
            limitHeader = "30",
            remainingHeader = "29"
        )
        OmnisCircuitBreaker.reportSuccess(successTelemetry)
        val closedSnap = OmnisCircuitBreaker.telemetry.value
        assertEquals(CircuitState.CLOSED, closedSnap.state)
        assertNull(closedSnap.lastHttpCode)
        assertEquals(29, closedSnap.quota?.remaining)
    }

    @Test
    fun `HALF_OPEN failed probe returns immediately to OPEN`() {
        OmnisCircuitBreaker.reportFailure(429, "Rate limit", retryAfterSeconds = 10L)
        fakeClock.addAndGet(10_000L)
        OmnisCircuitBreaker.tickNowForTesting()
        assertEquals(CircuitState.HALF_OPEN, OmnisCircuitBreaker.getCurrentState())
        assertTrue(OmnisCircuitBreaker.tryAcquireRequestPermission())

        OmnisCircuitBreaker.reportFailure(503, "Still down")
        assertEquals(CircuitState.OPEN, OmnisCircuitBreaker.getCurrentState())
    }

    @Test
    fun `manual reset blocked during 429 cooldown and operator override requires confirmed ADMIN_OPERATOR`() {
        val telemetry = HttpResponseTelemetryParser.parse(
            httpCode = 429,
            retryAfterHeader = "25",
            limitHeader = "30",
            remainingHeader = "0"
        )
        OmnisCircuitBreaker.reportFailure(telemetry)
        assertFalse(OmnisCircuitBreaker.canManualReset())

        // Standard user & unconfirmed admin are rejected
        assertFalse(OmnisCircuitBreaker.operatorOverrideReset(UserRole.STANDARD_USER, confirmed = true))
        assertFalse(OmnisCircuitBreaker.operatorOverrideReset(UserRole.ADMIN_OPERATOR, confirmed = false))
        assertEquals(CircuitState.OPEN, OmnisCircuitBreaker.getCurrentState())

        // Confirmed ADMIN_OPERATOR succeeds, emits audit event, preserves quota truth
        assertTrue(OmnisCircuitBreaker.operatorOverrideReset(UserRole.ADMIN_OPERATOR, confirmed = true, reason = "Emergency test"))
        val after = OmnisCircuitBreaker.telemetry.value
        assertEquals(CircuitState.CLOSED, after.state)
        assertNotNull(after.quota)
        assertEquals(0, after.quota?.remaining)
        assertTrue(
            TelemetryEngine.events.value.any {
                it.component == "CIRCUIT_BREAKER" && it.message.contains("override", ignoreCase = true)
            }
        )
    }
}
