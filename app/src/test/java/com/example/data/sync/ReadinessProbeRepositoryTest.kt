package com.example.data.sync

import com.example.gateway.CircuitState
import com.example.gateway.OmnisCircuitBreaker
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], packageName = "com.example")
class ReadinessProbeRepositoryTest {

    @Before
    fun setUp() {
        ReadinessProbeRepository.resetForTesting()
        OmnisCircuitBreaker.reset()
    }

    @After
    fun tearDown() {
        ReadinessProbeRepository.resetForTesting()
        OmnisCircuitBreaker.reset()
    }

    private fun buildClient(handler: (String) -> Pair<Int, String>): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val (code, body) = handler(req.url.encodedPath)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("Mock")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
    }

    @Test
    fun `readyz 200 populates READY and verified subsystems`() = runBlocking {
        ReadinessProbeRepository.setHttpClientForTesting(
            buildClient { path ->
                assertEquals("/readyz", path)
                200 to """{"status":"ready","service":"OMNIS","version":"4.5.0","database":"connected","vault":"loaded","migrations":"applied"}"""
            }
        )

        val result = ReadinessProbeRepository.probeReadiness("https://mock.omnis.test")
        assertEquals(BackendReadinessStatus.READY, result.status)
        assertEquals(true, result.databaseHealthy)
        assertEquals(true, result.vaultLoaded)
        assertEquals(true, result.migrationsApplied)
        assertFalse(result.legacyHealthFallbackUsed)
    }

    @Test
    fun `readyz 503 parses reasons and marks affected subsystems false without opening or closing circuit breaker`() = runBlocking {
        OmnisCircuitBreaker.reportFailure(429, "Quota exceeded", retryAfterSeconds = 20L)
        ReadinessProbeRepository.setHttpClientForTesting(
            buildClient { _ ->
                503 to """{"status":"not_ready","reasons":["vault_not_loaded","database_query_failed"],"service":"OMNIS"}"""
            }
        )

        val result = ReadinessProbeRepository.probeReadiness("https://mock.omnis.test")
        assertEquals(BackendReadinessStatus.DEGRADED_503, result.status)
        assertEquals(false, result.databaseHealthy)
        assertEquals(false, result.vaultLoaded)
        assertEquals(true, result.migrationsApplied)
        assertEquals(listOf("vault_not_loaded", "database_query_failed"), result.reasons)
        assertEquals(CircuitState.OPEN, OmnisCircuitBreaker.getCurrentState())
    }

    @Test
    fun `readyz 404 falls back to healthz with legacy flag and unverified subsystems`() = runBlocking {
        val calledPaths = mutableListOf<String>()
        ReadinessProbeRepository.setHttpClientForTesting(
            buildClient { path ->
                calledPaths.add(path)
                when (path) {
                    "/readyz" -> 404 to """{"detail":"Not Found"}"""
                    "/healthz" -> 200 to """{"status":"ok"}"""
                    else -> 500 to ""
                }
            }
        )

        val result = ReadinessProbeRepository.probeReadiness("https://mock.omnis.test")
        assertEquals(listOf("/readyz", "/healthz"), calledPaths)
        assertEquals(BackendReadinessStatus.READY, result.status)
        assertTrue(result.legacyHealthFallbackUsed)
        assertNull(result.databaseHealthy)
        assertNull(result.vaultLoaded)
        assertNull(result.migrationsApplied)
    }

    @Test
    fun `network failure maps to UNREACHABLE and leaves inference circuit breaker untouched`() = runBlocking {
        ReadinessProbeRepository.setHttpClientForTesting(
            OkHttpClient.Builder()
                .addInterceptor { _ -> throw IOException("Connection timed out") }
                .build()
        )

        val result = ReadinessProbeRepository.probeReadiness("https://mock.omnis.test")
        assertEquals(BackendReadinessStatus.UNREACHABLE, result.status)
        assertEquals(CircuitState.CLOSED, OmnisCircuitBreaker.getCurrentState())
    }
}
