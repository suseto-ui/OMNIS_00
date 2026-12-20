package com.example.monitoring

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class TensorOversightTest {

    @Before
    fun setUp() {
        TensorMonitorService.clearLogs()
    }

    @Test
    fun testTensionThresholdCalculationAndSelfHealingTrigger() {
        // Vysoká koherence C (0.95) a nízké pnutí σ (0.05) -> stabilní stav, nespouští samo-opravu
        val shouldNotTriggerNominal = TensorMonitorService.shouldTriggerSelfHealing(0.95f)
        assertFalse(shouldNotTriggerNominal)
        assertEquals(0.05f, TensorMonitorService.stressTensorSigma.value, 0.01f)

        // Nízká koherence C (0.20 < 0.30) a vysoké pnutí σ (0.80 >= 0.75) -> spustí samo-opravu
        val shouldTriggerOnLowCoherence = TensorMonitorService.shouldTriggerSelfHealing(0.20f)
        assertTrue(shouldTriggerOnLowCoherence)
        assertEquals(0.80f, TensorMonitorService.cognitiveTension, 0.01f)

        // Střední koherence C (0.50 >= 0.30) a pnutí σ (0.50 < 0.75) -> nespouští samo-opravu
        val shouldNotTriggerBalanced = TensorMonitorService.shouldTriggerSelfHealing(0.50f)
        assertFalse(shouldNotTriggerBalanced)

        // Ortogonální vysoké pnutí σ (0.80 >= 0.75) i při vyšší koherenci (0.80) -> spustí samo-opravu
        val shouldTriggerOnOrthogonalStress = TensorMonitorService.shouldTriggerSelfHealing(0.80f, 0.80f)
        assertTrue(shouldTriggerOnOrthogonalStress)
    }

    @Test
    fun testRecordingOversightLogPreservesBeforeAndAfterMetrics() = runBlocking {
        val entry = TensorMonitorService.recordOversight(
            query = "Kinetika loužení mědi",
            originalContent = "Měď se louží kyselinou.",
            supplementedContent = "Měď se louží ve zředěné H2SO4 za přítomnosti Fe3+ oxidačních iontů při 40 °C.",
            confidenceBefore = 0.52f,
            confidenceAfter = 0.95f,
            correctionType = "Doplnění chemické kinetiky",
            triggerReason = "Koherence C < 0,30 nebo pnutí σ ≥ 0,75",
            latencyMs = 450L
        )

        assertNotNull(entry.id)
        assertTrue(entry.timestamp > 0)
        assertEquals("Kinetika loužení mědi", entry.query)
        assertEquals("Měď se louží kyselinou.", entry.originalContent)
        assertEquals(0.52f, entry.confidenceBefore, 0.01f)
        assertEquals(0.95f, entry.confidenceAfter, 0.01f)
        assertEquals(0.48f, entry.tensionBefore, 0.01f)
        assertEquals(0.05f, entry.tensionAfter, 0.01f)
        assertEquals(450L, entry.executionLatencyMs)

        val logs = TensorMonitorService.oversightLogs.first()
        assertTrue(logs.isNotEmpty())
        assertEquals(entry.id, logs.first().id)
    }

    @Test
    fun testClearLogsEmptiesOversightHistory() = runBlocking {
        TensorMonitorService.recordOversight(
            query = "Testovací dotaz",
            originalContent = "Původní text",
            supplementedContent = "Doplněný text",
            confidenceBefore = 0.50f,
            confidenceAfter = 0.90f
        )
        val logsBefore = TensorMonitorService.oversightLogs.first()
        assertTrue(logsBefore.isNotEmpty())

        TensorMonitorService.clearLogs()
        val logsAfter = TensorMonitorService.oversightLogs.first()
        assertTrue(logsAfter.isEmpty())
    }
}
