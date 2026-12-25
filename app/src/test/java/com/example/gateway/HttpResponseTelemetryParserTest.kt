package com.example.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], packageName = "com.example")
class HttpResponseTelemetryParserTest {

    @Test
    fun `parses 429 Retry-After and X-RateLimit headers accurately`() {
        val telemetry = HttpResponseTelemetryParser.parse(
            httpCode = 429,
            retryAfterHeader = " 25 ",
            limitHeader = "30",
            remainingHeader = "0",
            rawBody = """{"detail":"Překročen rychlostní limit uživatele (requests/min)."}""",
            nowMs = 1_000_000L
        )

        assertEquals(429, telemetry.httpCode)
        assertEquals(25L, telemetry.retryAfterSeconds)
        assertEquals(30, telemetry.rateLimitLimit)
        assertEquals(0, telemetry.rateLimitRemaining)
        assertEquals("Překročen rychlostní limit uživatele (requests/min).", telemetry.serverDetail)
        assertEquals(1_000_000L, telemetry.timestampMs)
    }

    @Test
    fun `clamps Retry-After to 5 to 300s and falls back to 15s on malformed 429 header`() {
        val low = HttpResponseTelemetryParser.parse(httpCode = 429, retryAfterHeader = "1")
        assertEquals(5L, low.retryAfterSeconds)

        val high = HttpResponseTelemetryParser.parse(httpCode = 429, retryAfterHeader = "999")
        assertEquals(300L, high.retryAfterSeconds)

        val missing = HttpResponseTelemetryParser.parse(httpCode = 429, retryAfterHeader = null)
        assertEquals(15L, missing.retryAfterSeconds)

        val negative = HttpResponseTelemetryParser.parse(httpCode = 429, retryAfterHeader = "-5")
        assertEquals(15L, negative.retryAfterSeconds)

        val targetMs = java.time.ZonedDateTime.parse(
            "Wed, 21 Oct 2026 07:28:00 GMT",
            java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
        ).toInstant().toEpochMilli()
        val futureHttpDate = HttpResponseTelemetryParser.parse(
            httpCode = 429,
            retryAfterHeader = "Wed, 21 Oct 2026 07:28:00 GMT",
            nowMs = targetMs - 42_000L
        )
        assertEquals(42L, futureHttpDate.retryAfterSeconds)

        val pastHttpDate = HttpResponseTelemetryParser.parse(
            httpCode = 429,
            retryAfterHeader = "Wed, 21 Oct 2026 07:28:00 GMT",
            nowMs = targetMs + 10_000L
        )
        assertEquals(5L, pastHttpDate.retryAfterSeconds)

        val malformed = HttpResponseTelemetryParser.parse(httpCode = 429, retryAfterHeader = "not-a-valid-retry-after")
        assertEquals(15L, malformed.retryAfterSeconds)

        val overflow = HttpResponseTelemetryParser.parse(httpCode = 429, retryAfterHeader = "99999999999999999999999")
        assertEquals(15L, overflow.retryAfterSeconds)

        val burstHigh = HttpResponseTelemetryParser.parse(
            httpCode = 429,
            retryAfterHeader = "3600",
            retryScopeHeader = "BURST"
        )
        assertEquals("BURST", burstHigh.retryScope)
        assertEquals(300L, burstHigh.retryAfterSeconds)

        val burstHttpDateHigh = HttpResponseTelemetryParser.parse(
            httpCode = 429,
            retryAfterHeader = "Wed, 21 Oct 2026 07:28:00 GMT",
            nowMs = targetMs - 600_000L,
            retryScopeHeader = "BURST"
        )
        assertEquals(300L, burstHttpDateHigh.retryAfterSeconds)

        val dailyValid = HttpResponseTelemetryParser.parse(
            httpCode = 429,
            retryAfterHeader = "3600",
            retryScopeHeader = "DAILY_QUOTA"
        )
        assertEquals("DAILY_QUOTA", dailyValid.retryScope)
        assertEquals(3600L, dailyValid.retryAfterSeconds)

        val dailyMax = HttpResponseTelemetryParser.parse(
            httpCode = 429,
            retryAfterHeader = "86400",
            retryScopeHeader = "DAILY_QUOTA"
        )
        assertEquals(86_400L, dailyMax.retryAfterSeconds)

        val dailyOverMax = HttpResponseTelemetryParser.parse(
            httpCode = 429,
            retryAfterHeader = "100000",
            retryScopeHeader = "DAILY_QUOTA"
        )
        assertEquals(86_400L, dailyOverMax.retryAfterSeconds)

        val dailyHttpDateOverMax = HttpResponseTelemetryParser.parse(
            httpCode = 429,
            retryAfterHeader = "Wed, 21 Oct 2026 07:28:00 GMT",
            nowMs = targetMs - 172_800_000L,
            retryScopeHeader = "DAILY_QUOTA"
        )
        assertEquals(86_400L, dailyHttpDateOverMax.retryAfterSeconds)

        val missingScopeLarge = HttpResponseTelemetryParser.parse(
            httpCode = 429,
            retryAfterHeader = "3600"
        )
        assertNull(missingScopeLarge.retryScope)
        assertEquals(300L, missingScopeLarge.retryAfterSeconds)
    }

    @Test
    fun `keeps missing rate-limit headers null and clamps remaining to limit`() {
        val okMissing = HttpResponseTelemetryParser.parse(httpCode = 200)
        assertNull(okMissing.retryAfterSeconds)
        assertNull(okMissing.rateLimitLimit)
        assertNull(okMissing.rateLimitRemaining)

        val clamped = HttpResponseTelemetryParser.parse(
            httpCode = 200,
            limitHeader = "30",
            remainingHeader = "42"
        )
        assertEquals(30, clamped.rateLimitLimit)
        assertEquals(30, clamped.rateLimitRemaining)

        val badLimit = HttpResponseTelemetryParser.parse(
            httpCode = 429,
            limitHeader = "-10",
            remainingHeader = "abc"
        )
        assertNull(badLimit.rateLimitLimit)
        assertNull(badLimit.rateLimitRemaining)
    }

    @Test
    fun `extractServerDetail redacts secrets skips html and clamps length`() {
        val secretBody = """{"detail":{"message":"Failed with Bearer supersecret.jwt.token and AIzaSyD1234567890"}}"""
        val detail = HttpResponseTelemetryParser.extractServerDetail(secretBody)
        assertNotNull(detail)
        assertTrue(detail!!.contains("[REDACTED]"))
        assertTrue(!detail.contains("supersecret"))

        assertNull(HttpResponseTelemetryParser.extractServerDetail("<html><body>502 Bad Gateway</body></html>"))

        val longBody = """{"detail":"${"X".repeat(400)}"}"""
        val truncated = HttpResponseTelemetryParser.extractServerDetail(longBody)
        assertNotNull(truncated)
        assertEquals(HttpResponseTelemetryParser.MAX_SERVER_DETAIL_LENGTH, truncated!!.length)
    }
}
