package com.example.api

import android.util.Log
import com.example.telemetry.TelemetryEngine
import java.util.concurrent.atomic.AtomicInteger

/**
 * Telemetrický monitor serverových slotů kaskády O.M.N.I.S.
 * V Zero-Secret APK neukládá ani nečte žádné klientské API klíče; sleduje pouze rotaci a stav slotů.
 */
object GeminiKeyPool {

    private const val TAG = "GeminiKeyPool"

    // Nepověřuje žádné surové tajné klíče na klientovi — pouze označení serverových slotů
    private val slotLabels = arrayOf(
        "server-vault-slot-0",
        "server-vault-slot-1",
        "server-vault-slot-2"
    )

    private val currentIndex = AtomicInteger(0)
    private val failureCounts = IntArray(3) { 0 }

    fun getActiveKey(): String {
        val idx = (currentIndex.get() % slotLabels.size + slotLabels.size) % slotLabels.size
        return slotLabels[idx]
    }

    fun rotateKey(reason: String = "ROUND_ROBIN"): String {
        val oldIdx = (currentIndex.get() % slotLabels.size + slotLabels.size) % slotLabels.size
        val newIdx = (currentIndex.incrementAndGet() % slotLabels.size + slotLabels.size) % slotLabels.size

        TelemetryEngine.log(
            type = "SECURITY",
            component = "GEMINI_KEY_POOL",
            message = "Rotace serverového slotu kaskády: slot $oldIdx -> slot $newIdx ($reason)",
            metadata = "{\"old_slot\":$oldIdx,\"new_slot\":$newIdx,\"reason\":\"$reason\"}"
        )
        return slotLabels[newIdx]
    }

    fun reportKeyFailure(httpCode: Int) {
        val idx = (currentIndex.get() % slotLabels.size + slotLabels.size) % slotLabels.size
        failureCounts[idx]++
        Log.w(TAG, "Serverový slot $idx zaznamenal chybu HTTP $httpCode (celkem: ${failureCounts[idx]})")
        rotateKey("HTTP_$httpCode")
    }

    fun registerKey(slotIndex: Int, apiKey: String) {
        if (slotIndex in 0 until slotLabels.size && apiKey.isNotBlank()) {
            slotLabels[slotIndex] = "server-vault-slot-$slotIndex"
            failureCounts[slotIndex] = 0
            Log.i(TAG, "Zaregistrován serverový slot $slotIndex (Zero-Secret režim)")
        }
    }

    fun getPoolStatus(): Map<String, Any> {
        val active = (currentIndex.get() % slotLabels.size + slotLabels.size) % slotLabels.size
        val serverSummaryCount = com.example.config.DynamicRuntimeConfigManager.bootstrapConfig.value
            ?.adminVaultSummary?.count { it.isActive } ?: 0
        return mapOf(
            "activeSlot" to active,
            "totalSlots" to slotLabels.size,
            "configuredSlots" to serverSummaryCount,
            "failureStats" to failureCounts.toList()
        )
    }
}
