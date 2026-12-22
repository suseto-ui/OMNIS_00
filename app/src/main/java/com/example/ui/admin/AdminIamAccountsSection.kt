package com.example.ui.admin

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.auth.AdminIamService
import com.example.auth.IamApprovalItem
import com.example.auth.IamResult
import com.example.auth.IamUserDetail
import com.example.auth.IamUserSummary
import com.example.auth.OmnisAuthService
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.OmnisAmber
import com.example.ui.theme.OmnisBgDark
import com.example.ui.theme.OmnisBorderDark
import com.example.ui.theme.OmnisCyan
import com.example.ui.theme.OmnisEmerald
import com.example.ui.theme.OmnisPanelDark
import com.example.ui.theme.OmnisTextLight
import com.example.ui.theme.OmnisTextMuted
import com.example.ui.theme.OmnisViolet
import kotlinx.coroutines.launch
import java.util.Locale

private enum class PendingIamDialogAction {
    STATUS_ACTIVE,
    STATUS_SUSPENDED,
    STATUS_LOCKED,
    ROLE_CHANGE,
    KILL_ALL_SESSIONS,
    RESET_QUOTA,
    INCIDENT_LOCKDOWN
}

private data class IamActionDialogState(
    val user: IamUserSummary,
    val action: PendingIamDialogAction,
    val targetRole: String = "STANDARD_USER"
)

private data class ApprovalDecisionState(
    val item: IamApprovalItem,
    val approve: Boolean
)

/**
 * Plnohodnotná správa uživatelských účtů a Zero-Trust IAM (`/api/admin/iam`).
 * Umožňuje filtrování adresáře účtů, detail relací/kvót, řízenou změnu stavu/role
 * se step-up ověřením heslem, nouzový incident lockdown a schvalovací frontu Four-Eyes.
 */
@Composable
fun AdminIamAccountsSection(
    onOpenLegacyRequests: () -> Unit = {}
) {
    val coroutineScope = rememberCoroutineScope()
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN
    val session by OmnisAuthService.currentSession.collectAsStateWithLifecycle()

    var users by remember { mutableStateOf<List<IamUserSummary>>(emptyList()) }
    var totalUsers by remember { mutableStateOf(0) }
    var approvals by remember { mutableStateOf<List<IamApprovalItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    var isBusyAction by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var statusFilter by remember { mutableStateOf("ALL") }
    var roleFilter by remember { mutableStateOf("ALL") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var infoMessage by remember { mutableStateOf<String?>(null) }

    var selectedDetail by remember { mutableStateOf<IamUserDetail?>(null) }
    var isLoadingDetail by remember { mutableStateOf(false) }
    var actionDialog by remember { mutableStateOf<IamActionDialogState?>(null) }
    var approvalDialog by remember { mutableStateOf<ApprovalDecisionState?>(null) }

    fun loadDirectory() {
        val token = session?.token
        if (token.isNullOrBlank()) {
            errorMessage = if (isEnglish) "Valid administrator session required." else "Chybí platná relace administrátora."
            return
        }
        coroutineScope.launch {
            isLoading = true
            errorMessage = null
            val usersRes = AdminIamService.instance.listUsers(
                token = token,
                statusFilter = statusFilter,
                roleFilter = roleFilter,
                search = searchQuery.takeIf { it.isNotBlank() }
            )
            when (usersRes) {
                is IamResult.Success -> {
                    users = usersRes.data.items
                    totalUsers = usersRes.data.total
                }
                is IamResult.Error -> {
                    errorMessage = usersRes.message
                }
            }
            when (val appRes = AdminIamService.instance.listApprovals(token, statusFilter = "PENDING")) {
                is IamResult.Success -> approvals = appRes.data
                is IamResult.Error -> {
                    if (errorMessage == null) errorMessage = appRes.message
                }
            }
            isLoading = false
        }
    }

    fun openDetail(userId: String) {
        val token = session?.token ?: return
        coroutineScope.launch {
            isLoadingDetail = true
            errorMessage = null
            when (val res = AdminIamService.instance.getUserDetail(token, userId)) {
                is IamResult.Success -> selectedDetail = res.data
                is IamResult.Error -> errorMessage = res.message
            }
            isLoadingDetail = false
        }
    }

    LaunchedEffect(session?.token, statusFilter, roleFilter) {
        loadDirectory()
    }

    // Detail uživatelského účtu (relace + kvóta + rychlé akce)
    selectedDetail?.let { detail ->
        IamUserDetailDialog(
            detail = detail,
            isEnglish = isEnglish,
            isBusy = isBusyAction,
            onDismiss = { selectedDetail = null },
            onRevokeSession = { sessionId ->
                val token = session?.token ?: return@IamUserDetailDialog
                coroutineScope.launch {
                    isBusyAction = true
                    val res = AdminIamService.instance.revokeSession(
                        token = token,
                        userId = detail.summary.id,
                        sessionId = sessionId,
                        reason = "Admin revoked device session from mobile IAM console"
                    )
                    when (res) {
                        is IamResult.Success -> {
                            infoMessage = if (isEnglish) "Session revoked." else "Relace byla odvolána."
                            openDetail(detail.summary.id)
                            loadDirectory()
                        }
                        is IamResult.Error -> errorMessage = res.message
                    }
                    isBusyAction = false
                }
            },
            onTriggerAction = { action, targetRole ->
                selectedDetail = null
                actionDialog = IamActionDialogState(
                    user = detail.summary,
                    action = action,
                    targetRole = targetRole
                )
            }
        )
    }

    // Potvrzovací dialog pro IAM mutace (reason min 8 znaků + volitelné/povinné step-up heslo)
    actionDialog?.let { dlg ->
        IamActionConfirmDialog(
            state = dlg,
            isEnglish = isEnglish,
            isBusy = isBusyAction,
            onDismiss = { actionDialog = null },
            onConfirm = { reason, stepUpPassword, selectedRole ->
                val token = session?.token ?: return@IamActionConfirmDialog
                coroutineScope.launch {
                    isBusyAction = true
                    errorMessage = null
                    infoMessage = null
                    val res = when (dlg.action) {
                        PendingIamDialogAction.STATUS_ACTIVE ->
                            AdminIamService.instance.updateUserStatus(token, dlg.user.id, "ACTIVE", reason)
                        PendingIamDialogAction.STATUS_SUSPENDED ->
                            AdminIamService.instance.updateUserStatus(token, dlg.user.id, "SUSPENDED", reason)
                        PendingIamDialogAction.STATUS_LOCKED ->
                            AdminIamService.instance.updateUserStatus(token, dlg.user.id, "LOCKED_SECURITY", reason)
                        PendingIamDialogAction.ROLE_CHANGE ->
                            AdminIamService.instance.updateUserRole(token, dlg.user.id, selectedRole, reason, stepUpPassword)
                        PendingIamDialogAction.KILL_ALL_SESSIONS ->
                            AdminIamService.instance.killAllSessions(token, dlg.user.id, reason, false, stepUpPassword.ifBlank { null })
                        PendingIamDialogAction.RESET_QUOTA ->
                            AdminIamService.instance.resetDailyQuota(token, dlg.user.id, reason)
                        PendingIamDialogAction.INCIDENT_LOCKDOWN ->
                            AdminIamService.instance.incidentLockdown(token, dlg.user.id, reason, stepUpPassword)
                    }
                    when (res) {
                        is IamResult.Success -> {
                            infoMessage = if (res.data.approvalRequired) {
                                if (isEnglish) {
                                    "Four-Eyes approval request created (${res.data.approvalRequestId ?: "PENDING"})."
                                } else {
                                    "Vytvořena žádost ke schválení druhým administrátorem (${res.data.approvalRequestId ?: "PENDING"})."
                                }
                            } else {
                                if (isEnglish) {
                                    "Action ${res.data.action} completed (revoked sessions: ${res.data.revokedSessionsCount})."
                                } else {
                                    "Akce ${res.data.action} dokončena (odvolaných relací: ${res.data.revokedSessionsCount})."
                                }
                            }
                            actionDialog = null
                            loadDirectory()
                        }
                        is IamResult.Error -> errorMessage = res.message
                    }
                    isBusyAction = false
                }
            }
        )
    }

    // Dialog pro Four-Eyes schválení / zamítnutí
    approvalDialog?.let { dlg ->
        ApprovalDecisionDialog(
            state = dlg,
            isEnglish = isEnglish,
            isBusy = isBusyAction,
            onDismiss = { approvalDialog = null },
            onConfirm = { note, stepUpPassword ->
                val token = session?.token ?: return@ApprovalDecisionDialog
                coroutineScope.launch {
                    isBusyAction = true
                    errorMessage = null
                    val res = AdminIamService.instance.decideApproval(
                        token = token,
                        requestId = dlg.item.id,
                        approve = dlg.approve,
                        decisionNote = note,
                        stepUpPassword = stepUpPassword.ifBlank { null }
                    )
                    when (res) {
                        is IamResult.Success -> {
                            infoMessage = if (dlg.approve) {
                                if (isEnglish) "Approval request approved." else "Schvalovací žádost byla schválena."
                            } else {
                                if (isEnglish) "Approval request rejected." else "Schvalovací žádost byla zamítnuta."
                            }
                            approvalDialog = null
                            loadDirectory()
                        }
                        is IamResult.Error -> errorMessage = res.message
                    }
                    isBusyAction = false
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_iam_accounts_section"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Hlavička a rychlé statistiky IAM
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = OmnisPanelDark,
            border = BorderStroke(1.dp, OmnisBorderDark),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Default.ManageAccounts,
                        contentDescription = null,
                        tint = OmnisAmber,
                        modifier = Modifier.size(22.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isEnglish) "ACCOUNT & IAM MANAGEMENT" else "SPRÁVA ÚČTŮ A IAM",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = if (isEnglish) {
                                "Total accounts: $totalUsers • Four-Eyes pending: ${approvals.size}"
                            } else {
                                "Celkem účtů: $totalUsers • Ke schválení (4 oči): ${approvals.size}"
                            },
                            color = OmnisTextMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    IconButton(
                        onClick = { loadDirectory() },
                        enabled = !isLoading,
                        modifier = Modifier.testTag("admin_iam_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = if (isEnglish) "Refresh accounts" else "Obnovit účty",
                            tint = OmnisCyan,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                // Vyhledávání a filtry
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        label = { Text(if (isEnglish) "Search username, email, ID" else "Hledat jméno, e-mail, ID", fontSize = 11.sp) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = OmnisCyan,
                            unfocusedBorderColor = OmnisBorderDark,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("admin_iam_search_input")
                    )
                    IconButton(
                        onClick = { loadDirectory() },
                        modifier = Modifier.testTag("admin_iam_search_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = if (isEnglish) "Search" else "Vyhledat",
                            tint = OmnisAmber,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "ALL" to if (isEnglish) "All" else "Vše",
                        "ACTIVE" to if (isEnglish) "Active" else "Aktivní",
                        "PENDING_VERIFICATION" to if (isEnglish) "Pending" else "Čekající",
                        "SUSPENDED" to if (isEnglish) "Suspended" else "Pozastavené",
                        "LOCKED_SECURITY" to if (isEnglish) "Locked" else "Zamčené"
                    ).forEach { (code, label) ->
                        FilterChip(
                            selected = statusFilter == code,
                            onClick = { statusFilter = code },
                            label = { Text(label, fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = OmnisAmber.copy(alpha = 0.22f),
                                selectedLabelColor = OmnisAmber,
                                labelColor = OmnisTextMuted
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("admin_iam_filter_status_${code.lowercase()}")
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "ALL" to if (isEnglish) "All roles" else "Všechny role",
                        "ADMIN_OPERATOR" to "ADMIN",
                        "AUDITOR" to "AUDITOR",
                        "STANDARD_USER" to "USER"
                    ).forEach { (code, label) ->
                        FilterChip(
                            selected = roleFilter == code,
                            onClick = { roleFilter = code },
                            label = { Text(label, fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = OmnisCyan.copy(alpha = 0.22f),
                                selectedLabelColor = OmnisCyan,
                                labelColor = OmnisTextMuted
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("admin_iam_filter_role_${code.lowercase()}")
                        )
                    }
                }

                OutlinedButton(
                    onClick = onOpenLegacyRequests,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("admin_iam_open_registration_requests")
                ) {
                    Text(
                        text = if (isEnglish) "Open new registration requests" else "Otevřít žádosti o novou registraci",
                        color = OmnisCyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }

                infoMessage?.let { msg ->
                    Surface(
                        color = OmnisEmerald.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, OmnisEmerald.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = msg,
                            color = OmnisEmerald,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                errorMessage?.let { msg ->
                    Surface(
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = msg,
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }

        // Fronta Four-Eyes schvalování (pokud jsou položky)
        if (approvals.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = OmnisPanelDark,
                border = BorderStroke(1.dp, OmnisAmber.copy(alpha = 0.7f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = if (isEnglish) "FOUR-EYES APPROVAL QUEUE (${approvals.size})" else "SCHVALOVACÍ FRONTA 4 OČI (${approvals.size})",
                        color = OmnisAmber,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    approvals.forEach { item ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = OmnisBgDark,
                            border = BorderStroke(1.dp, OmnisBorderDark),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "${item.actionType} • ${item.targetUserId.take(12)}",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                                Text(
                                    text = item.reason,
                                    color = OmnisTextLight,
                                    fontSize = 11.sp
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { approvalDialog = ApprovalDecisionState(item, approve = true) },
                                        colors = ButtonDefaults.buttonColors(containerColor = OmnisEmerald, contentColor = Color.Black),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("admin_iam_approve_${item.id}")
                                    ) {
                                        Text(if (isEnglish) "Approve" else "Schválit", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                    OutlinedButton(
                                        onClick = { approvalDialog = ApprovalDecisionState(item, approve = false) },
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("admin_iam_reject_${item.id}")
                                    ) {
                                        Text(
                                            if (isEnglish) "Reject" else "Zamítnout",
                                            color = MaterialTheme.colorScheme.error,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Adresář účtů
        if (isLoading || isLoadingDetail) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = OmnisPanelDark,
                border = BorderStroke(1.dp, OmnisBorderDark),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), color = OmnisCyan, strokeWidth = 2.dp)
                    Text(
                        text = if (isEnglish) "Loading IAM directory…" else "Načítám adresář účtů IAM…",
                        color = OmnisTextMuted,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }

        if (!isLoading && users.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = OmnisPanelDark,
                border = BorderStroke(1.dp, OmnisBorderDark),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (isEnglish) "No accounts match the selected filter." else "Zvolenému filtru neodpovídá žádný účet.",
                    color = OmnisTextMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(20.dp)
                )
            }
        } else {
            users.forEach { user ->
                IamUserCard(
                    user = user,
                    isEnglish = isEnglish,
                    onOpenDetail = { openDetail(user.id) },
                    onQuickApprove = {
                        actionDialog = IamActionDialogState(user, PendingIamDialogAction.STATUS_ACTIVE)
                    },
                    onQuickSuspend = {
                        actionDialog = IamActionDialogState(user, PendingIamDialogAction.STATUS_SUSPENDED)
                    },
                    onQuickRole = {
                        actionDialog = IamActionDialogState(user, PendingIamDialogAction.ROLE_CHANGE, user.role)
                    },
                    onQuickLockdown = {
                        actionDialog = IamActionDialogState(user, PendingIamDialogAction.INCIDENT_LOCKDOWN)
                    }
                )
            }
        }
    }
}

@Composable
private fun IamUserCard(
    user: IamUserSummary,
    isEnglish: Boolean,
    onOpenDetail: () -> Unit,
    onQuickApprove: () -> Unit,
    onQuickSuspend: () -> Unit,
    onQuickRole: () -> Unit,
    onQuickLockdown: () -> Unit
) {
    val statusColor = when (user.accountStatus) {
        "ACTIVE" -> OmnisEmerald
        "PENDING_VERIFICATION" -> OmnisAmber
        "SUSPENDED" -> OmnisViolet
        "LOCKED_SECURITY", "DELETED_TOMBSTONE" -> MaterialTheme.colorScheme.error
        else -> OmnisTextMuted
    }
    val roleColor = when (user.role) {
        "ADMIN_OPERATOR" -> OmnisAmber
        "AUDITOR" -> OmnisViolet
        else -> OmnisCyan
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = OmnisPanelDark,
        border = BorderStroke(1.dp, OmnisBorderDark),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("admin_iam_user_card_${user.id}")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = user.username,
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${user.emailMasked} • ${user.authProvider.uppercase()}",
                        color = OmnisTextMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    color = roleColor.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(0.5.dp, roleColor)
                ) {
                    Text(
                        text = user.role.replace("_OPERATOR", "").replace("STANDARD_", ""),
                        color = roleColor,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    color = statusColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(0.5.dp, statusColor)
                ) {
                    Text(
                        text = user.accountStatus,
                        color = statusColor,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
                Text(
                    text = if (isEnglish) {
                        "Sessions: ${user.activeSessionsCount} • Quota: ${String.format(Locale.US, "%.0f", user.quotaUsagePct)}%"
                    } else {
                        "Relace: ${user.activeSessionsCount} • Kvóta: ${String.format(Locale.US, "%.0f", user.quotaUsagePct)}%"
                    },
                    color = OmnisTextLight,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            if (user.accountStatus != "DELETED_TOMBSTONE") {
                HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.6f))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = onOpenDetail,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("admin_iam_detail_${user.id}")
                    ) {
                        Text(if (isEnglish) "Detail" else "Detail", color = OmnisCyan, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                    if (user.accountStatus != "ACTIVE") {
                        Button(
                            onClick = onQuickApprove,
                            colors = ButtonDefaults.buttonColors(containerColor = OmnisEmerald, contentColor = Color.Black),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(4.dp))
                            Text(if (isEnglish) "Activate" else "Aktivovat", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        OutlinedButton(
                            onClick = onQuickSuspend,
                            border = BorderStroke(1.dp, OmnisViolet),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Block, contentDescription = null, tint = OmnisViolet, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(4.dp))
                            Text(if (isEnglish) "Suspend" else "Pozastavit", color = OmnisViolet, fontSize = 11.sp)
                        }
                    }
                    OutlinedButton(
                        onClick = onQuickRole,
                        border = BorderStroke(1.dp, OmnisAmber),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.AdminPanelSettings, contentDescription = null, tint = OmnisAmber, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.size(4.dp))
                        Text(if (isEnglish) "Role" else "Role", color = OmnisAmber, fontSize = 11.sp)
                    }
                    OutlinedButton(
                        onClick = onQuickLockdown,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.size(4.dp))
                        Text("Lockdown", color = MaterialTheme.colorScheme.error, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IamUserDetailDialog(
    detail: IamUserDetail,
    isEnglish: Boolean,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onRevokeSession: (String) -> Unit,
    onTriggerAction: (PendingIamDialogAction, String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = OmnisPanelDark,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Security, contentDescription = null, tint = OmnisCyan)
                Text(
                    text = detail.summary.username,
                    color = Color.White,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("admin_iam_detail_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = if (isEnglish) "Close" else "Zavřít",
                        tint = OmnisTextMuted
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "${detail.summary.emailMasked} • ${detail.summary.role} • ${detail.summary.accountStatus}",
                    color = OmnisAmber,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = "ID: ${detail.summary.id}\n" +
                        (if (isEnglish) "Token version: " else "Verze tokenu: ") + "${detail.summary.tokenVersion}\n" +
                        (if (isEnglish) "Failed logins: " else "Neúspěšná přihlášení: ") + "${detail.summary.failedLoginCount}",
                    color = OmnisTextLight,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
                HorizontalDivider(color = OmnisBorderDark)
                Text(
                    text = if (isEnglish) "DAILY QUOTA (${detail.quota.usageDateUtc})" else "DENNÍ KVÓTA (${detail.quota.usageDateUtc})",
                    color = OmnisCyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = "${detail.quota.totalTokensUsed} / ${detail.quota.effectiveDailyTokenBudget} tokens " +
                        "(${String.format(Locale.US, "%.1f", detail.quota.usagePct)}%)\n" +
                        "RPM limit: ${detail.quota.effectiveRpmLimit} • 429: ${detail.quota.blocked429Count}",
                    color = OmnisTextLight,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onTriggerAction(PendingIamDialogAction.RESET_QUOTA, detail.summary.role) },
                        enabled = !isBusy,
                        modifier = Modifier.widthIn(min = 112.dp).heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.size(4.dp))
                        Text(if (isEnglish) "Reset" else "Resetovat", fontSize = 11.sp)
                    }
                    OutlinedButton(
                        onClick = { onTriggerAction(PendingIamDialogAction.KILL_ALL_SESSIONS, detail.summary.role) },
                        enabled = !isBusy,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                        modifier = Modifier.widthIn(min = 120.dp).heightIn(min = 48.dp)
                    ) {
                        Text(
                            if (isEnglish) "Kill sessions" else "Odpojit vše",
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 11.sp
                        )
                    }
                }
                HorizontalDivider(color = OmnisBorderDark)
                Text(
                    text = if (isEnglish) "SESSIONS (${detail.sessions.size})" else "RELACE (${detail.sessions.size})",
                    color = OmnisCyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                if (detail.sessions.isEmpty()) {
                    Text(
                        text = if (isEnglish) "No recorded sessions." else "Žádné zaznamenané relace.",
                        color = OmnisTextMuted,
                        fontSize = 11.sp
                    )
                } else {
                    detail.sessions.take(8).forEach { s ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = OmnisBgDark,
                            border = BorderStroke(0.5.dp, OmnisBorderDark),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${s.platform} • ${s.deviceLabel ?: "device"}",
                                        color = if (s.isActive) Color.White else OmnisTextMuted,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                    Text(
                                        text = "${s.ipMasked ?: "—"} • v${s.appVersionCode ?: "?"}",
                                        color = OmnisTextMuted,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                if (s.isActive) {
                                    TextButton(
                                        onClick = { onRevokeSession(s.id) },
                                        enabled = !isBusy,
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(
                                            if (isEnglish) "Revoke" else "Odvolat",
                                            color = MaterialTheme.colorScheme.error,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(if (isEnglish) "Close" else "Zavřít", color = OmnisCyan)
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IamActionConfirmDialog(
    state: IamActionDialogState,
    isEnglish: Boolean,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (reason: String, stepUpPassword: String, selectedRole: String) -> Unit
) {
    var reason by remember { mutableStateOf("") }
    var stepUpPassword by remember { mutableStateOf("") }
    var selectedRole by remember { mutableStateOf(state.targetRole) }

    val requiresStepUp = state.action == PendingIamDialogAction.ROLE_CHANGE ||
        state.action == PendingIamDialogAction.INCIDENT_LOCKDOWN ||
        (state.action == PendingIamDialogAction.KILL_ALL_SESSIONS && state.user.role == "ADMIN_OPERATOR")

    val title = when (state.action) {
        PendingIamDialogAction.STATUS_ACTIVE -> if (isEnglish) "Activate account" else "Aktivovat účet"
        PendingIamDialogAction.STATUS_SUSPENDED -> if (isEnglish) "Suspend account" else "Pozastavit účet"
        PendingIamDialogAction.STATUS_LOCKED -> if (isEnglish) "Security lock" else "Bezpečnostní zámek"
        PendingIamDialogAction.ROLE_CHANGE -> if (isEnglish) "Change role" else "Změnit roli"
        PendingIamDialogAction.KILL_ALL_SESSIONS -> if (isEnglish) "Revoke all sessions" else "Odvolat všechny relace"
        PendingIamDialogAction.RESET_QUOTA -> if (isEnglish) "Reset daily quota" else "Resetovat denní kvótu"
        PendingIamDialogAction.INCIDENT_LOCKDOWN -> "Incident Lockdown"
    }

    val isValid = reason.trim().length >= 8 && (!requiresStepUp || stepUpPassword.isNotBlank())

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = OmnisPanelDark,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "$title • ${state.user.username}",
                    color = Color.White,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("admin_iam_action_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = if (isEnglish) "Close" else "Zavřít",
                        tint = OmnisTextMuted
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (state.action == PendingIamDialogAction.ROLE_CHANGE) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("STANDARD_USER", "AUDITOR", "ADMIN_OPERATOR").forEach { roleOpt ->
                            FilterChip(
                                selected = selectedRole == roleOpt,
                                onClick = { selectedRole = roleOpt },
                                label = { Text(roleOpt.replace("_OPERATOR", "").replace("STANDARD_", ""), fontSize = 10.sp) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                    if (selectedRole == "ADMIN_OPERATOR") {
                        Text(
                            text = if (isEnglish) {
                                "Promoting to ADMIN_OPERATOR creates a Four-Eyes approval request."
                            } else {
                                "Povýšení na ADMIN_OPERATOR vytvoří žádost ke schválení druhým administrátorem."
                            },
                            color = OmnisAmber,
                            fontSize = 11.sp
                        )
                    }
                }
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text(if (isEnglish) "Audit reason (min 8 chars)" else "Auditní důvod (min. 8 znaků)", fontSize = 11.sp) },
                    modifier = Modifier.fillMaxWidth().testTag("admin_iam_action_reason_input")
                )
                if (requiresStepUp) {
                    OutlinedTextField(
                        value = stepUpPassword,
                        onValueChange = { stepUpPassword = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text(if (isEnglish) "Your admin password (step-up)" else "Vaše heslo administrátora (step-up)", fontSize = 11.sp) },
                        modifier = Modifier.fillMaxWidth().testTag("admin_iam_step_up_input")
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(reason.trim(), stepUpPassword, selectedRole) },
                enabled = isValid && !isBusy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (state.action == PendingIamDialogAction.INCIDENT_LOCKDOWN) MaterialTheme.colorScheme.error else OmnisAmber,
                    contentColor = if (state.action == PendingIamDialogAction.INCIDENT_LOCKDOWN) Color.White else Color.Black
                ),
                modifier = Modifier.heightIn(min = 48.dp).testTag("admin_iam_action_confirm_button")
            ) {
                Text(if (isEnglish) "Execute" else "Provést", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (isEnglish) "Cancel" else "Zrušit", color = OmnisTextMuted)
            }
        }
    )
}

@Composable
private fun ApprovalDecisionDialog(
    state: ApprovalDecisionState,
    isEnglish: Boolean,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (note: String, stepUpPassword: String) -> Unit
) {
    var note by remember { mutableStateOf("") }
    var stepUpPassword by remember { mutableStateOf("") }
    val isValid = note.trim().length >= 8 && (!state.approve || stepUpPassword.isNotBlank())

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = OmnisPanelDark,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (state.approve) {
                        if (isEnglish) "Approve Four-Eyes request" else "Schválit žádost (4 oči)"
                    } else {
                        if (isEnglish) "Reject Four-Eyes request" else "Zamítnout žádost (4 oči)"
                    },
                    color = Color.White,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("admin_iam_approval_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = if (isEnglish) "Close" else "Zavřít",
                        tint = OmnisTextMuted
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "${state.item.actionType}\n${state.item.reason}",
                    color = OmnisTextLight,
                    fontSize = 11.sp
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text(if (isEnglish) "Decision note (min 8 chars)" else "Poznámka k rozhodnutí (min. 8 znaků)", fontSize = 11.sp) },
                    modifier = Modifier.fillMaxWidth()
                )
                if (state.approve) {
                    OutlinedTextField(
                        value = stepUpPassword,
                        onValueChange = { stepUpPassword = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text(if (isEnglish) "Your admin password (step-up)" else "Vaše heslo administrátora (step-up)", fontSize = 11.sp) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(note.trim(), stepUpPassword) },
                enabled = isValid && !isBusy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (state.approve) OmnisEmerald else MaterialTheme.colorScheme.error,
                    contentColor = if (state.approve) Color.Black else Color.White
                ),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(if (state.approve) (if (isEnglish) "Approve" else "Schválit") else (if (isEnglish) "Reject" else "Zamítnout"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (isEnglish) "Cancel" else "Zrušit", color = OmnisTextMuted)
            }
        }
    )
}
