package com.example.auth

import com.example.config.DynamicRuntimeConfigManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class IamUserSummary(
    val id: String,
    val username: String,
    val emailMasked: String,
    val role: String,
    val accountStatus: String,
    val isActive: Boolean,
    val isApproved: Boolean,
    val authProvider: String,
    val tokenVersion: Int,
    val failedLoginCount: Int,
    val activeSessionsCount: Int,
    val quotaUsagePct: Double,
    val lastLoginAt: String?,
    val createdAt: String?
)

data class IamUserSession(
    val id: String,
    val platform: String,
    val deviceLabel: String?,
    val appVersionCode: Int?,
    val ipMasked: String?,
    val lastSeenAt: String,
    val expiresAt: String,
    val isActive: Boolean,
    val revokedReason: String?
)

data class IamUserQuota(
    val usageDateUtc: String,
    val effectiveRpmLimit: Int,
    val effectiveDailyTokenBudget: Int,
    val requestsCount: Int,
    val totalTokensUsed: Int,
    val blocked429Count: Int,
    val usagePct: Double
)

data class IamUserDetail(
    val summary: IamUserSummary,
    val statusReason: String?,
    val quota: IamUserQuota,
    val sessions: List<IamUserSession>
)

data class IamApprovalItem(
    val id: String,
    val targetUserId: String,
    val requestedBy: String,
    val actionType: String,
    val status: String,
    val reason: String,
    val expiresAt: String,
    val createdAt: String
)

data class IamUserPage(
    val items: List<IamUserSummary>,
    val total: Int,
    val page: Int,
    val pageSize: Int,
    val hasNext: Boolean
)

sealed class IamResult<out T> {
    data class Success<T>(val data: T) : IamResult<T>()
    data class Error(val message: String, val httpCode: Int? = null) : IamResult<Nothing>()
}

data class IamActionResponse(
    val status: String,
    val action: String,
    val approvalRequired: Boolean,
    val approvalRequestId: String?,
    val revokedSessionsCount: Int,
    val auditCommitmentHash: String?
)

/**
 * Klient pro Zero-Trust IAM & Account Governance API (`/api/admin/iam`).
 * Všechny vstupní payloady striktně odpovídají backend/schemas/iam.py (`extra="forbid"`).
 */
class AdminIamService(
    private val client: OkHttpClient = defaultClient
) {
    companion object {
        val instance: AdminIamService by lazy { AdminIamService() }

        private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .build()
        }
    }

    private fun iamBaseUrl(): String {
        val root = DynamicRuntimeConfigManager.backendBaseUrl().trimEnd('/')
        return "$root/api/admin/iam"
    }

    suspend fun listUsers(
        token: String,
        statusFilter: String? = null,
        roleFilter: String? = null,
        search: String? = null,
        page: Int = 1,
        pageSize: Int = 50
    ): IamResult<IamUserPage> = withContext(Dispatchers.IO) {
        if (token.isBlank()) {
            return@withContext IamResult.Error("Chybí platný JWT token administrátora.", 401)
        }
        val urlBuilder = "${iamBaseUrl()}/users".toHttpUrlOrNull()?.newBuilder()
            ?: return@withContext IamResult.Error("Neplatná adresa IAM endpointu.")
        urlBuilder.addQueryParameter("page", page.toString())
        urlBuilder.addQueryParameter("page_size", pageSize.toString())
        if (!statusFilter.isNullOrBlank() && statusFilter != "ALL") {
            urlBuilder.addQueryParameter("status", statusFilter)
        }
        if (!roleFilter.isNullOrBlank() && roleFilter != "ALL") {
            urlBuilder.addQueryParameter("role", roleFilter)
        }
        if (!search.isNullOrBlank()) {
            urlBuilder.addQueryParameter("search", search.trim())
        }

        val request = Request.Builder()
            .url(urlBuilder.build())
            .addHeader("Authorization", "Bearer $token")
            .get()
            .build()

        executeAndParse(request) { body ->
            val root = JSONObject(body)
            val arr = root.optJSONArray("items") ?: JSONArray()
            val items = mutableListOf<IamUserSummary>()
            for (i in 0 until arr.length()) {
                items.add(parseUserSummary(arr.getJSONObject(i)))
            }
            IamUserPage(
                items = items,
                total = root.optInt("total", items.size),
                page = root.optInt("page", page),
                pageSize = root.optInt("page_size", pageSize),
                hasNext = root.optBoolean("has_next", false)
            )
        }
    }

    suspend fun getUserDetail(
        token: String,
        userId: String
    ): IamResult<IamUserDetail> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${iamBaseUrl()}/users/$userId")
            .addHeader("Authorization", "Bearer $token")
            .get()
            .build()

        executeAndParse(request) { body ->
            val root = JSONObject(body)
            val summary = parseUserSummary(root.getJSONObject("summary"))
            val qObj = root.getJSONObject("quota")
            val quota = IamUserQuota(
                usageDateUtc = qObj.optString("usage_date_utc", ""),
                effectiveRpmLimit = qObj.optInt("effective_rpm_limit", 0),
                effectiveDailyTokenBudget = qObj.optInt("effective_daily_token_budget", 0),
                requestsCount = qObj.optInt("requests_count", 0),
                totalTokensUsed = qObj.optInt("total_tokens_used", 0),
                blocked429Count = qObj.optInt("blocked_429_count", 0),
                usagePct = qObj.optDouble("usage_pct", 0.0)
            )
            val sArr = root.optJSONArray("sessions") ?: JSONArray()
            val sessions = mutableListOf<IamUserSession>()
            for (i in 0 until sArr.length()) {
                val s = sArr.getJSONObject(i)
                sessions.add(
                    IamUserSession(
                        id = s.getString("id"),
                        platform = s.optString("platform", "unknown"),
                        deviceLabel = s.optString("device_label").takeIf { it.isNotBlank() && it != "null" },
                        appVersionCode = if (s.has("app_version_code") && !s.isNull("app_version_code")) s.optInt("app_version_code") else null,
                        ipMasked = s.optString("ip_masked").takeIf { it.isNotBlank() && it != "null" },
                        lastSeenAt = s.optString("last_seen_at", ""),
                        expiresAt = s.optString("expires_at", ""),
                        isActive = s.optBoolean("is_active", false),
                        revokedReason = s.optString("revoked_reason").takeIf { it.isNotBlank() && it != "null" }
                    )
                )
            }
            IamUserDetail(
                summary = summary,
                statusReason = root.optString("status_reason").takeIf { it.isNotBlank() && it != "null" },
                quota = quota,
                sessions = sessions
            )
        }
    }

    suspend fun updateUserStatus(
        token: String,
        userId: String,
        targetStatus: String,
        reason: String,
        revokeSessions: Boolean = true
    ): IamResult<IamActionResponse> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("target_status", targetStatus)
            put("reason", reason.trim())
            put("revoke_sessions", revokeSessions)
        }
        val request = Request.Builder()
            .url("${iamBaseUrl()}/users/$userId/status")
            .addHeader("Authorization", "Bearer $token")
            .patch(payload.toString().toRequestBody(jsonMediaType))
            .build()

        executeAndParse(request, ::parseActionResponse)
    }

    suspend fun updateUserRole(
        token: String,
        userId: String,
        newRole: String,
        reason: String,
        stepUpPassword: String
    ): IamResult<IamActionResponse> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("new_role", newRole)
            put("reason", reason.trim())
            if (stepUpPassword.isNotBlank()) {
                put("step_up_password", stepUpPassword)
            }
        }
        val request = Request.Builder()
            .url("${iamBaseUrl()}/users/$userId/role")
            .addHeader("Authorization", "Bearer $token")
            .patch(payload.toString().toRequestBody(jsonMediaType))
            .build()

        executeAndParse(request, ::parseActionResponse)
    }

    suspend fun resetDailyQuota(
        token: String,
        userId: String,
        reason: String
    ): IamResult<IamActionResponse> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("reason", reason.trim())
        }
        val request = Request.Builder()
            .url("${iamBaseUrl()}/users/$userId/quota/reset-daily")
            .addHeader("Authorization", "Bearer $token")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        executeAndParse(request, ::parseActionResponse)
    }

    suspend fun revokeSession(
        token: String,
        userId: String,
        sessionId: String,
        reason: String
    ): IamResult<IamActionResponse> = withContext(Dispatchers.IO) {
        val url = "${iamBaseUrl()}/users/$userId/sessions/$sessionId".toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("reason", reason.trim())
            ?.build()
            ?: return@withContext IamResult.Error("Neplatná adresa pro odvolání relace.")
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
            .delete()
            .build()

        executeAndParse(request, ::parseActionResponse)
    }

    suspend fun killAllSessions(
        token: String,
        userId: String,
        reason: String,
        zeroDailyQuota: Boolean = false,
        stepUpPassword: String? = null
    ): IamResult<IamActionResponse> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("reason", reason.trim())
            put("zero_daily_quota", zeroDailyQuota)
            if (!stepUpPassword.isNullOrBlank()) {
                put("step_up_password", stepUpPassword)
            }
        }
        val request = Request.Builder()
            .url("${iamBaseUrl()}/users/$userId/sessions/kill-all")
            .addHeader("Authorization", "Bearer $token")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        executeAndParse(request, ::parseActionResponse)
    }

    suspend fun incidentLockdown(
        token: String,
        userId: String,
        reason: String,
        stepUpPassword: String
    ): IamResult<IamActionResponse> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("reason", reason.trim())
            if (stepUpPassword.isNotBlank()) {
                put("step_up_password", stepUpPassword)
            }
        }
        val request = Request.Builder()
            .url("${iamBaseUrl()}/users/$userId/incident-lockdown")
            .addHeader("Authorization", "Bearer $token")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        executeAndParse(request, ::parseActionResponse)
    }

    suspend fun listApprovals(
        token: String,
        statusFilter: String? = "PENDING"
    ): IamResult<List<IamApprovalItem>> = withContext(Dispatchers.IO) {
        val urlBuilder = "${iamBaseUrl()}/approvals".toHttpUrlOrNull()?.newBuilder()
            ?: return@withContext IamResult.Error("Neplatná adresa pro schvalovací frontu.")
        if (!statusFilter.isNullOrBlank() && statusFilter != "ALL") {
            urlBuilder.addQueryParameter("status", statusFilter)
        }
        val request = Request.Builder()
            .url(urlBuilder.build())
            .addHeader("Authorization", "Bearer $token")
            .get()
            .build()

        executeAndParse(request) { body ->
            val arr = JSONArray(body)
            val list = mutableListOf<IamApprovalItem>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    IamApprovalItem(
                        id = o.getString("id"),
                        targetUserId = o.optString("target_user_id", ""),
                        requestedBy = o.optString("requested_by", ""),
                        actionType = o.optString("action_type", ""),
                        status = o.optString("status", ""),
                        reason = o.optString("reason", ""),
                        expiresAt = o.optString("expires_at", ""),
                        createdAt = o.optString("created_at", "")
                    )
                )
            }
            list
        }
    }

    suspend fun decideApproval(
        token: String,
        requestId: String,
        approve: Boolean,
        decisionNote: String,
        stepUpPassword: String? = null
    ): IamResult<IamActionResponse> = withContext(Dispatchers.IO) {
        val actionSegment = if (approve) "approve" else "reject"
        val payload = JSONObject().apply {
            put("decision_note", decisionNote.trim())
            if (approve && !stepUpPassword.isNullOrBlank()) {
                put("step_up_password", stepUpPassword)
            }
        }
        val request = Request.Builder()
            .url("${iamBaseUrl()}/approvals/$requestId/$actionSegment")
            .addHeader("Authorization", "Bearer $token")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        executeAndParse(request, ::parseActionResponse)
    }

    private fun parseUserSummary(o: JSONObject): IamUserSummary = IamUserSummary(
        id = o.getString("id"),
        username = o.optString("username", ""),
        emailMasked = o.optString("email_masked", "[REDACTED_PII]"),
        role = o.optString("role", "STANDARD_USER"),
        accountStatus = o.optString("account_status", "PENDING_VERIFICATION"),
        isActive = o.optBoolean("is_active", false),
        isApproved = o.optBoolean("is_approved", false),
        authProvider = o.optString("auth_provider", "local"),
        tokenVersion = o.optInt("token_version", 1),
        failedLoginCount = o.optInt("failed_login_count", 0),
        activeSessionsCount = o.optInt("active_sessions_count", 0),
        quotaUsagePct = o.optDouble("quota_usage_pct", 0.0),
        lastLoginAt = o.optString("last_login_at").takeIf { it.isNotBlank() && it != "null" },
        createdAt = o.optString("created_at").takeIf { it.isNotBlank() && it != "null" }
    )

    private fun parseActionResponse(body: String): IamActionResponse {
        val o = JSONObject(body)
        return IamActionResponse(
            status = o.optString("status", "unknown"),
            action = o.optString("action", ""),
            approvalRequired = o.optBoolean("approval_required", false),
            approvalRequestId = o.optString("approval_request_id").takeIf { it.isNotBlank() && it != "null" },
            revokedSessionsCount = o.optInt("revoked_sessions_count", 0),
            auditCommitmentHash = o.optString("audit_commitment_hash").takeIf { it.isNotBlank() && it != "null" }
        )
    }

    private fun <T> executeAndParse(
        request: Request,
        parser: (String) -> T
    ): IamResult<T> {
        return try {
            client.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val detail = extractErrorDetail(rawBody, response.code)
                    return IamResult.Error(detail, response.code)
                }
                IamResult.Success(parser(rawBody))
            }
        } catch (e: Exception) {
            IamResult.Error("Chyba spojení se serverem IAM: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun extractErrorDetail(rawBody: String, httpCode: Int): String {
        return try {
            val obj = JSONObject(rawBody)
            when (val detail = obj.opt("detail")) {
                is String -> detail.ifBlank { "HTTP $httpCode" }
                is JSONArray -> if (detail.length() > 0) detail.getJSONObject(0).optString("msg", "HTTP $httpCode") else "HTTP $httpCode"
                else -> "HTTP $httpCode"
            }
        } catch (_: Exception) {
            if (rawBody.isNotBlank()) "HTTP $httpCode: ${rawBody.take(180)}" else "HTTP $httpCode"
        }
    }
}
