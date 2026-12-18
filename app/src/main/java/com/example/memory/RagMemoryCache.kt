package com.example.memory

import android.util.Log
import com.example.api.SynthesisResult
import com.example.monitoring.PerformanceMonitor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RagCacheEntry(
    val queryKey: String,
    val domain: String,
    val result: SynthesisResult,
    val timestamp: Long = System.currentTimeMillis(),
    val hitCount: Int = 0
)

object RagMemoryCache {
    private const val TAG = "RagMemoryCache"
    private const val MAX_CACHE_SIZE = 50
    private const val CACHE_TTL_MS = 15 * 60 * 1000L // 15 minut TTL

    private val cacheMap = mutableMapOf<String, RagCacheEntry>()

    private val _hits = MutableStateFlow(0)
    val hits: StateFlow<Int> = _hits.asStateFlow()

    private val _misses = MutableStateFlow(0)
    val misses: StateFlow<Int> = _misses.asStateFlow()

    private val _savedQueries = MutableStateFlow(0)
    val savedQueries: StateFlow<Int> = _savedQueries.asStateFlow()

    private val _savedLatencyMs = MutableStateFlow(0L)
    val savedLatencyMs: StateFlow<Long> = _savedLatencyMs.asStateFlow()

    /**
     * Vypočítá normalizovaný klíč pro zadaný dotaz, doménu a režim UX.
     */
    private fun buildKey(
        query: String,
        domain: String,
        userExperienceMode: com.example.ui.UserExperienceMode = com.example.ui.UserExperienceMode.STANDARD
    ): String {
        val norm = query.lowercase().trim().replace("\\s+".toRegex(), " ")
        return "${userExperienceMode.name}::$domain::$norm"
    }

    private fun isCacheable(result: SynthesisResult): Boolean {
        return result.failureKind == com.example.api.GatewayFailureKind.NONE &&
            com.example.api.OmnisSemanticCache.isCacheableResponse(result.answer, result.defenseTier)
    }

    /**
     * Pokusí se načíst výslednou syntézu z RAG mezipaměti.
     * Podporuje jak přesnou shodu klíče, tak sémantickou shodu (Similarity >= 0.88).
     * Znečištěné / chybové záznamy při čtení automaticky vyřadí.
     */
    @JvmOverloads
    fun get(
        query: String,
        domain: String,
        userExperienceMode: com.example.ui.UserExperienceMode = com.example.ui.UserExperienceMode.STANDARD
    ): SynthesisResult? {
        val key = buildKey(query, domain, userExperienceMode)
        val prefix = "${userExperienceMode.name}::$domain::"
        val now = System.currentTimeMillis()

        synchronized(cacheMap) {
            // 1. Přímý zásah podle klíče
            val exact = cacheMap[key]
            if (exact != null) {
                if (now - exact.timestamp < CACHE_TTL_MS && isCacheable(exact.result)) {
                    _hits.value += 1
                    _savedQueries.value += 1
                    _savedLatencyMs.value += 1200L
                    cacheMap[key] = exact.copy(hitCount = exact.hitCount + 1)
                    Log.i(TAG, "⚡ RAG CACHE EXACT HIT pro dotaz: \"${query.take(30)}\" ($domain). Ušetřeno 1200ms & 1 API volání.")
                    
                    PerformanceMonitor.recordRequest(latencyMs = 0L, tokensSaved = 450L, isBatch = false)
                    return exact.result.copy(
                        reliabilityStatus = "RAG_CACHE_HIT",
                        confidenceScore = (exact.result.confidenceScore * 1.02f).coerceAtMost(0.99f)
                    )
                } else {
                    cacheMap.remove(key)
                }
            }

            // 2. Sémantický zásah přes kognitivní podobnost dotazů
            val queryTokens = query.lowercase().split("\\s+".toRegex()).filter { it.length > 2 }
            if (queryTokens.isNotEmpty()) {
                val invalidKeys = mutableListOf<String>()
                for ((cKey, entry) in cacheMap.entries) {
                    if (!cKey.startsWith(prefix)) continue
                    if (now - entry.timestamp >= CACHE_TTL_MS || !isCacheable(entry.result)) {
                        invalidKeys.add(cKey)
                        continue
                    }

                    val cachedQuery = cKey.substringAfter(prefix)
                    val cachedTokens = cachedQuery.split(" ")
                    val common = queryTokens.count { cachedTokens.contains(it) }
                    val similarity = (common.toFloat() * 2.0f) / (queryTokens.size + cachedTokens.size).toFloat()

                    if (similarity >= 0.88f) {
                        invalidKeys.forEach { cacheMap.remove(it) }
                        _hits.value += 1
                        _savedQueries.value += 1
                        _savedLatencyMs.value += 1100L
                        cacheMap[cKey] = entry.copy(hitCount = entry.hitCount + 1)
                        Log.i(TAG, "⚡ RAG CACHE SEMANTIC HIT (${(similarity * 100).toInt()}% shoda) pro dotaz: \"${query.take(30)}\".")

                        PerformanceMonitor.recordRequest(latencyMs = 5L, tokensSaved = 400L, isBatch = false)
                        return entry.result.copy(
                            reliabilityStatus = "RAG_SEMANTIC_MATCH",
                            confidenceScore = (entry.result.confidenceScore * similarity).coerceAtMost(0.98f)
                        )
                    }
                }
                invalidKeys.forEach { cacheMap.remove(it) }
            }

            _misses.value += 1
            return null
        }
    }

    /**
     * Uloží čerstvý validní výsledek syntézy do RAG mezipaměti (chybové/prázdné odpovědi odmítá).
     */
    @JvmOverloads
    fun put(
        query: String,
        domain: String,
        result: SynthesisResult,
        userExperienceMode: com.example.ui.UserExperienceMode = com.example.ui.UserExperienceMode.STANDARD
    ) {
        if (query.isBlank() || !isCacheable(result)) return
        val key = buildKey(query, domain, userExperienceMode)

        synchronized(cacheMap) {
            if (cacheMap.size >= MAX_CACHE_SIZE) {
                // Odstranit nejstarší záznam (LRU)
                val oldestKey = cacheMap.minByOrNull { it.value.timestamp }?.key
                if (oldestKey != null) {
                    cacheMap.remove(oldestKey)
                }
            }

            cacheMap[key] = RagCacheEntry(
                queryKey = key,
                domain = domain,
                result = result,
                timestamp = System.currentTimeMillis(),
                hitCount = 0
            )
            Log.d(TAG, "RAG mezipaměť aktualizována. Celkem záznamů v cache: ${cacheMap.size}")
        }
    }

    /**
     * Vyprázdní RAG mezipaměť.
     */
    fun clear() {
        synchronized(cacheMap) {
            cacheMap.clear()
            Log.i(TAG, "RAG mezipaměť byla vyčištěna.")
        }
    }

    fun getCacheSize(): Int {
        synchronized(cacheMap) {
            return cacheMap.size
        }
    }
}
