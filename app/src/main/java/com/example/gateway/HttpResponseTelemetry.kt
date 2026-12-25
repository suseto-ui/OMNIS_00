package com.example.gateway

import okhttp3.Response
import org.json.JSONObject
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

data class HttpResponseTelemetry(
    val httpCode: Int,
    val retryAfterSeconds: Long? = null,
    val rateLimitLimit: Int? = null,
    val rateLimitRemaining: Int? = null,
    val serverDetail: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
    val retryScope: String? = null
)

data class BackendProxyResponse<T>(
    val data: T?,
    val telemetry: HttpResponseTelemetry
)

object HttpResponseTelemetryParser {

    const val BURST_MIN_RETRY_AFTER_SEC = 5L
    const val BURST_MAX_RETRY_AFTER_SEC = 300L
    const val DAILY_QUOTA_MIN_RETRY_AFTER_SEC = 5L
    const val DAILY_QUOTA_MAX_RETRY_AFTER_SEC = 86_400L
    const val MIN_RETRY_AFTER_SEC = DAILY_QUOTA_MIN_RETRY_AFTER_SEC
    const val MAX_RETRY_AFTER_SEC = DAILY_QUOTA_MAX_RETRY_AFTER_SEC
    const val DEFAULT_429_RETRY_AFTER_SEC = 15L
    const val MAX_SERVER_DETAIL_LENGTH = 240

    private val DECIMAL_DIGITS_REGEX = Regex("^\\d+$")
    private val SECRET_TOKEN_REGEX = Regex(
        "(?i)(bearer\\s+[A-Za-z0-9._\\-=+/]+|AIza[0-9A-Za-z\\-_]{10,}|sk-[A-Za-z0-9\\-_]{10,}|gsk_[A-Za-z0-9\\-_]{10,})"
    )

    fun parse(
        httpCode: Int,
        retryAfterHeader: String? = null,
        limitHeader: String? = null,
        remainingHeader: String? = null,
        rawBody: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        retryScopeHeader: String? = null
    ): HttpResponseTelemetry {
        val parsedScope = retryScopeHeader?.trim()?.uppercase()?.takeIf { it == "BURST" || it == "DAILY_QUOTA" }
        val parsedRetryAfter = parseRetryAfterSeconds(
            httpCode = httpCode,
            retryAfterHeader = retryAfterHeader,
            nowMs = nowMs,
            retryScope = parsedScope
        )
        val parsedLimit = parseNonNegativeInt(limitHeader)
        val rawRemaining = parseNonNegativeInt(remainingHeader)
        val clampedRemaining = if (rawRemaining != null && parsedLimit != null) {
            rawRemaining.coerceIn(0, parsedLimit)
        } else {
            rawRemaining
        }
        val detail = extractServerDetail(rawBody)

        return HttpResponseTelemetry(
            httpCode = httpCode,
            retryAfterSeconds = parsedRetryAfter,
            rateLimitLimit = parsedLimit,
            rateLimitRemaining = clampedRemaining,
            serverDetail = detail,
            timestampMs = nowMs,
            retryScope = parsedScope
        )
    }

    fun fromOkHttpResponse(
        response: Response,
        rawBody: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): HttpResponseTelemetry {
        return parse(
            httpCode = response.code,
            retryAfterHeader = response.header("Retry-After"),
            limitHeader = response.header("X-RateLimit-Limit"),
            remainingHeader = response.header("X-RateLimit-Remaining"),
            rawBody = rawBody,
            nowMs = nowMs,
            retryScopeHeader = response.header("X-Omnis-Retry-Scope")
        )
    }

    internal fun parseRetryAfterSeconds(
        httpCode: Int,
        retryAfterHeader: String?,
        nowMs: Long = System.currentTimeMillis(),
        retryScope: String? = null
    ): Long? {
        val isDailyQuota = retryScope?.equals("DAILY_QUOTA", ignoreCase = true) == true
        val minBound = if (isDailyQuota) DAILY_QUOTA_MIN_RETRY_AFTER_SEC else BURST_MIN_RETRY_AFTER_SEC
        val maxBound = if (isDailyQuota) DAILY_QUOTA_MAX_RETRY_AFTER_SEC else BURST_MAX_RETRY_AFTER_SEC
        val trimmed = retryAfterHeader?.trim()
        val rawDeltaSec: Long? = if (trimmed.isNullOrEmpty()) {
            null
        } else if (DECIMAL_DIGITS_REGEX.matches(trimmed)) {
            trimmed.toLongOrNull()?.takeIf { it >= 0L }
        } else {
            // PROČ: RFC 9110 povoluje v hlavičce Retry-After jak delta sekundy, tak HTTP-date (IMF-fixdate).
            runCatching {
                val targetEpochMs = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant()
                    .toEpochMilli()
                if (targetEpochMs <= nowMs) 0L else (targetEpochMs - nowMs + 999L) / 1000L
            }.getOrNull()
        }
        if (rawDeltaSec != null) {
            if (retryScope == null && httpCode == 429 && rawDeltaSec > BURST_MAX_RETRY_AFTER_SEC) {
                java.util.logging.Logger.getLogger("HttpResponseTelemetry").warning(
                    "HTTP 429 Retry-After=${rawDeltaSec}s without X-Omnis-Retry-Scope header; fail-safe clamped to BURST max ${BURST_MAX_RETRY_AFTER_SEC}s."
                )
            }
            return rawDeltaSec.coerceIn(minBound, maxBound)
        }
        return if (httpCode == 429) DEFAULT_429_RETRY_AFTER_SEC else null
    }

    internal fun parseNonNegativeInt(rawHeader: String?): Int? {
        val trimmed = rawHeader?.trim() ?: return null
        if (trimmed.isEmpty() || !DECIMAL_DIGITS_REGEX.matches(trimmed)) return null
        return trimmed.toIntOrNull()?.takeIf { it >= 0 }
    }

    internal fun extractServerDetail(rawBody: String?): String? {
        val raw = rawBody?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (raw.startsWith("<!doctype", ignoreCase = true) || raw.startsWith("<html", ignoreCase = true)) {
            return null
        }

        val extracted = try {
            val root = JSONObject(raw)
            when (val detail = root.opt("detail")) {
                is JSONObject -> detail.optString("message", "").ifBlank { detail.toString() }
                is String -> detail
                else -> root.optString("message", "")
            }.trim()
        } catch (_: Exception) {
            if (raw.startsWith("{") || raw.startsWith("[")) "" else raw
        }

        if (extracted.isBlank()) return null

        val sanitized = extracted
            .replace(SECRET_TOKEN_REGEX, "[REDACTED]")
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .replace(Regex("\\s{2,}"), " ")
            .trim()

        return sanitized.take(MAX_SERVER_DETAIL_LENGTH).takeIf { it.isNotBlank() }
    }
}
