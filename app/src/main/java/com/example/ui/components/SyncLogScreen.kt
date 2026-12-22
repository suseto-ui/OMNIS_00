package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.SyncLogEntry
import com.example.data.SyncLogManager
import com.example.ui.common.OmnisCzechFormatter
import com.example.ui.common.PanelStateContainer
import com.example.ui.common.PanelUiState
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.*

@Composable
fun SyncLogScreen(
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {}
) {
    BackHandler { onBack() }

    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN
    val logs by SyncLogManager.logs.collectAsStateWithLifecycle()
    var filterMode by remember { mutableStateOf("ALL") }
    var showClearConfirm by remember { mutableStateOf(false) }

    val stats = remember(logs) {
        val total = logs.size
        val succeeded = logs.count { it.success }
        val successRate = if (total > 0) (succeeded * 100) / total else 0
        val totalBytes = logs.sumOf { it.payloadSizeBytes }
        val avgDurationMs = if (total > 0) logs.sumOf { it.durationMs } / total else 0L
        SyncDiagnosticSummary(total, succeeded, successRate, totalBytes, avgDurationMs)
    }

    val filteredLogs = remember(logs, filterMode) {
        when (filterMode) {
            "SUCCESS" -> logs.filter { it.success }
            "FAILURE" -> logs.filter { !it.success }
            else -> logs
        }
    }

    val dateFormat = remember(isEnglish) {
        SimpleDateFormat(
            "HH:mm:ss dd.MM.yyyy",
            if (isEnglish) Locale.US else Locale.forLanguageTag("cs-CZ")
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            containerColor = OmnisPanelDark,
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isEnglish) "Clear sync logs?" else "Vymazat záznamy synchronizace?",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { showClearConfirm = false },
                        modifier = Modifier.testTag("btn_clear_sync_logs_close")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = if (isEnglish) "Close" else "Zavřít",
                            tint = OmnisTextMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            },
            text = {
                Text(
                    text = if (isEnglish) {
                        "Are you sure you want to delete all ${logs.size} synchronization diagnostic entries?"
                    } else {
                        "Opravdu chcete odstranit všechny záznamy historie synchronizace (${logs.size})?"
                    },
                    color = OmnisTextLight,
                    fontSize = 12.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        SyncLogManager.clearLogs()
                        showClearConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(if (isEnglish) "Clear All" else "Vymazat")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showClearConfirm = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(if (isEnglish) "Cancel" else "Zrušit", color = Color.White)
                }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(OmnisBgDark)
            .navigationBarsPadding()
            .padding(16.dp)
            .testTag("sync_log_screen")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("btn_sync_logs_back")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = if (isEnglish) "Back" else "Zpět",
                        tint = Color.White
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isEnglish) "SYNC DIAGNOSTIC LOGS" else "DIAGNOSTIKA SYNCHRONIZACE",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = if (isEnglish) "ElectricSQL & PostgreSQL 17 Sync History" else "Historie synchronizací ElectricSQL a PostgreSQL 17",
                        color = OmnisTextMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            IconButton(
                onClick = { showClearConfirm = true },
                enabled = logs.isNotEmpty(),
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("btn_clear_sync_logs")
            ) {
                Icon(
                    imageVector = Icons.Default.ClearAll,
                    contentDescription = if (isEnglish) "Clear logs" else "Vymazat záznamy",
                    tint = if (logs.isNotEmpty()) MaterialTheme.colorScheme.error else OmnisTextMuted
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        SyncDiagnosticSummaryStrip(stats = stats, isEnglish = isEnglish)

        Spacer(modifier = Modifier.height(12.dp))

        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                FilterChip(
                    selected = filterMode == "ALL",
                    onClick = { filterMode = "ALL" },
                    label = {
                        Text(
                            if (isEnglish) "All (${logs.size})" else "Všechny (${logs.size})",
                            softWrap = false,
                            maxLines = 1
                        )
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("chip_sync_all")
                )
            }
            item {
                FilterChip(
                    selected = filterMode == "SUCCESS",
                    onClick = { filterMode = "SUCCESS" },
                    label = {
                        Text(
                            if (isEnglish) "Succeeded (${stats.succeededCount})" else "Úspěšné (${stats.succeededCount})",
                            softWrap = false,
                            maxLines = 1
                        )
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("chip_sync_success")
                )
            }
            item {
                val failureCount = stats.totalRuns - stats.succeededCount
                FilterChip(
                    selected = filterMode == "FAILURE",
                    onClick = { filterMode = "FAILURE" },
                    label = {
                        Text(
                            if (isEnglish) "Failed ($failureCount)" else "Chyby ($failureCount)",
                            softWrap = false,
                            maxLines = 1
                        )
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("chip_sync_failure")
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        val panelState: PanelUiState<List<SyncLogEntry>> = if (filteredLogs.isEmpty()) {
            PanelUiState.Empty(
                title = if (isEnglish) "No synchronization logs" else "Žádné záznamy synchronizace",
                detail = if (isEnglish) "Synchronization queue and history match zero entries for this filter." else "Pro zvolený filtr nejsou zaznamenány žádné operace synchronizace.",
                resetActionLabel = if (filterMode != "ALL") (if (isEnglish) "Show all" else "Zobrazit vše") else null,
                onResetAction = if (filterMode != "ALL") ({ filterMode = "ALL" }) else null
            )
        } else {
            PanelUiState.Data(filteredLogs)
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            PanelStateContainer(
                state = panelState,
                minHeightDp = 180,
                testTagPrefix = "sync_logs_panel"
            ) { itemsList ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(itemsList, key = { it.id }) { entry ->
                        SyncLogItemCard(entry, dateFormat, isEnglish)
                    }
                }
            }
        }
    }
}

private data class SyncDiagnosticSummary(
    val totalRuns: Int,
    val succeededCount: Int,
    val successRatePercent: Int,
    val totalPayloadBytes: Long,
    val avgDurationMs: Long
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SyncDiagnosticSummaryStrip(stats: SyncDiagnosticSummary, isEnglish: Boolean = false) {
    val totalPayloadText = remember(stats.totalPayloadBytes, isEnglish) {
        formatSyncPayloadBytes(stats.totalPayloadBytes, isEnglish)
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sync_diagnostic_summary"),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = OmnisCardDark),
        border = BorderStroke(1.dp, OmnisBorderDark)
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SummaryMetricCell(
                label = if (isEnglish) "RUNS" else "OPERACÍ",
                value = OmnisCzechFormatter.integer(stats.totalRuns.toLong()),
                valueColor = Color.White
            )
            SummaryMetricCell(
                label = if (isEnglish) "SUCCESS" else "ÚSPĚŠNOST",
                value = "${stats.successRatePercent} %",
                valueColor = if (stats.successRatePercent >= 80 || stats.totalRuns == 0) OmnisEmerald else OmnisAmber
            )
            SummaryMetricCell(
                label = if (isEnglish) "TRANSFERRED" else "PŘENESENO",
                value = totalPayloadText,
                valueColor = OmnisCyan
            )
            SummaryMetricCell(
                label = if (isEnglish) "AVG TIME" else "PRŮM. ČAS",
                value = "${OmnisCzechFormatter.integer(stats.avgDurationMs)} ms",
                valueColor = OmnisViolet
            )
        }
    }
}

@Composable
private fun SummaryMetricCell(label: String, value: String, valueColor: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            color = OmnisTextMuted,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            color = valueColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.ExtraBold,
            fontFamily = FontFamily.Monospace
        )
    }
}

private fun formatSyncPayloadBytes(bytes: Long, isEnglish: Boolean): String {
    return if (bytes < 1024L) {
        "$bytes B"
    } else if (isEnglish) {
        String.format(Locale.US, "%.2f KB", bytes / 1024.0)
    } else {
        "${OmnisCzechFormatter.decimal(bytes / 1024.0, 2)} KB"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SyncLogItemCard(entry: SyncLogEntry, dateFormat: SimpleDateFormat, isEnglish: Boolean = false) {
    val statusColor = if (entry.success) OmnisEmerald else MaterialTheme.colorScheme.error
    val statusIcon = if (entry.success) Icons.Default.CheckCircle else Icons.Default.Error
    val formattedTime = remember(entry.timestamp) { dateFormat.format(Date(entry.timestamp)) }
    val payloadText = remember(entry.payloadSizeBytes, isEnglish) { formatSyncPayloadBytes(entry.payloadSizeBytes, isEnglish) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sync_log_item_${entry.id}"),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = OmnisCardDark),
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.3f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = statusIcon,
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = entry.taskType,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Text(
                    text = formattedTime,
                    color = OmnisTextMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            Text(
                text = entry.message,
                color = if (entry.success) Color.White.copy(alpha = 0.9f) else MaterialTheme.colorScheme.error,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = if (isEnglish) "Items: ${entry.syncedCount}" else "Položky: ${entry.syncedCount}",
                    color = OmnisTextMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = if (isEnglish) "Time: ${entry.durationMs} ms" else "Čas: ${OmnisCzechFormatter.integer(entry.durationMs)} ms",
                    color = OmnisViolet,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = if (isEnglish) "Payload: $payloadText" else "Velikost dat: $payloadText",
                    color = OmnisCyan,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
    }
}
