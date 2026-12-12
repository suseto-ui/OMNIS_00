package com.example.action

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Centrální správa stability a jističů (Circuit Breaker) sjednocená s gateway.OmnisCircuitBreaker.
 */
object ResilienceManager {
    enum class CircuitState { CLOSED, OPEN, HALF_OPEN }

    private val _circuitState = MutableStateFlow(CircuitState.CLOSED)
    val circuitState = _circuitState.asStateFlow()

    private val _isChaosModeEnabled = MutableStateFlow(false)
    val isChaosModeEnabled = _isChaosModeEnabled.asStateFlow()

    internal fun syncStateFromGateway(gatewayState: com.example.gateway.CircuitState) {
        val mapped = when (gatewayState) {
            com.example.gateway.CircuitState.CLOSED -> CircuitState.CLOSED
            com.example.gateway.CircuitState.OPEN -> CircuitState.OPEN
            com.example.gateway.CircuitState.HALF_OPEN -> CircuitState.HALF_OPEN
        }
        if (_circuitState.value != mapped) {
            _circuitState.value = mapped
            val defenseMapped = when (gatewayState) {
                com.example.gateway.CircuitState.CLOSED -> com.example.defense.OmnisCircuitBreaker.State.CLOSED
                com.example.gateway.CircuitState.OPEN -> com.example.defense.OmnisCircuitBreaker.State.OPEN
                com.example.gateway.CircuitState.HALF_OPEN -> com.example.defense.OmnisCircuitBreaker.State.HALF_OPEN
            }
            com.example.api.OmnisGeminiClient.circuitBreaker.syncLocalState(defenseMapped)
        }
    }

    fun setCircuitState(state: CircuitState) {
        _circuitState.value = state
        when (state) {
            CircuitState.CLOSED -> {
                com.example.api.OmnisGeminiClient.circuitBreaker.syncLocalState(
                    com.example.defense.OmnisCircuitBreaker.State.CLOSED
                )
                com.example.gateway.OmnisCircuitBreaker.reset()
            }
            CircuitState.OPEN -> {
                com.example.api.OmnisGeminiClient.circuitBreaker.syncLocalState(
                    com.example.defense.OmnisCircuitBreaker.State.OPEN
                )
                com.example.gateway.OmnisCircuitBreaker.forceOpen("ResilienceManager / Admin OPEN")
            }
            CircuitState.HALF_OPEN -> {
                com.example.api.OmnisGeminiClient.circuitBreaker.syncLocalState(
                    com.example.defense.OmnisCircuitBreaker.State.HALF_OPEN
                )
            }
        }
    }

    fun toggleChaosMode(enabled: Boolean) {
        _isChaosModeEnabled.value = enabled
    }

    fun getStatusSummary(): String {
        return "Circuit: ${circuitState.value}, Chaos: ${if (isChaosModeEnabled.value) "ACTIVE" else "INACTIVE"}"
    }
}
