package com.example.ui.telemetry

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.OmnisTelemetry
import com.example.ui.common.PanelStateContainer
import com.example.ui.common.PanelUiState
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TelemetryDashboardView(
    logs: List<OmnisTelemetry>,
    onClearLogs: () -> Unit
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current

    var isBiometricAuthenticated by remember { mutableStateOf(false) }
    var biometricError by remember { mutableStateOf<String?>(null) }

    fun requestAuthentication() {
        com.example.security.BiometricAuthenticator.authenticate(
            context = context,
            title = "Ověření operátora",
            subtitle = "Přístup k zabezpečeným logům telemetrie",
            callback = object : com.example.security.BiometricAuthenticator.AuthenticationCallback {
                override fun onSuccess() {
                    isBiometricAuthenticated = true
                    biometricError = null
                }
                override fun onFailure(error: String) {
                    biometricError = error
                }
            }
        )
    }

    LaunchedEffect(Unit) {
        requestAuthentication()
    }

    if (!isBiometricAuthenticated) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(OmnisBgDark)
                .padding(24.dp)
                .testTag("telemetry_biometric_gate"),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.widthIn(max = 340.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Fingerprint,
                    contentDescription = "Zámek telemetrie",
                    tint = OmnisCyan,
                    modifier = Modifier.size(72.dp)
                )
                Text(
                    text = "TELEMETRIE UZAMČENA",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = "Tento panel obsahuje vysoce citlivé kognitivní stopy, systémové chyby a data o obousměrné synchronizaci konverzací. Pro pokračování je vyžadováno ověření identity.",
                    color = OmnisTextMuted,
                    fontSize = 12.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    lineHeight = 18.sp
                )
                
                if (biometricError != null) {
                    Text(
                        text = "Chyba: $biometricError",
                        color = Color.Red,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                
                Button(
                    onClick = { requestAuthentication() },
                    colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.LockOpen,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = OmnisBgDark
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Ověřit identitu", color = OmnisBgDark, fontWeight = FontWeight.Bold)
                }
            }
        }
        return
    }

    var selectedFilter by remember { mutableStateOf("ALL") }
    var searchQuery by remember { mutableStateOf("") }
    var showClearConfirmDialog by remember { mutableStateOf(false) }

    if (showClearConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showClearConfirmDialog = false },
            containerColor = OmnisPanelDark,
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Smazat systémové logy?",
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { showClearConfirmDialog = false },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("telemetry_clear_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Zavřít",
                            tint = OmnisTextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            },
            text = {
                Text(
                    text = "Opravdu chcete nevratně vymazat všechny záznamy telemetrie (${logs.size})?",
                    color = Color.White,
                    fontSize = 12.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearConfirmDialog = false
                        onClearLogs()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Smazat vše", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showClearConfirmDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Zrušit")
                }
            }
        )
    }

    // Výpočet agregovaných metrik
    val errorCount = remember(logs) { logs.count { it.type == "ERROR" } }
    val warningCount = remember(logs) { logs.count { it.type == "WARNING" } }
    val infoCount = remember(logs) { logs.count { it.type == "INFO" } }

    // Filtrované logy
    val filteredLogs = remember(logs, selectedFilter, searchQuery) {
        logs.filter { log ->
            val matchesFilter = when (selectedFilter) {
                "ALL" -> true
                "ERROR" -> log.type == "ERROR"
                "WARNING" -> log.type == "WARNING"
                "INFO" -> log.type == "INFO"
                "PERFORMANCE" -> log.type == "PERFORMANCE"
                "COGNITIVE_DRIFT" -> log.type == "COGNITIVE_DRIFT"
                else -> true
            }
            val matchesSearch = if (searchQuery.isBlank()) true else {
                val q = searchQuery.lowercase().trim()
                log.message.lowercase().contains(q) ||
                log.component.lowercase().contains(q) ||
                log.metadata.lowercase().contains(q)
            }
            matchesFilter && matchesSearch
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OmnisBgDark)
            .navigationBarsPadding()
            .imePadding()
            .padding(14.dp)
            .testTag("telemetry_dashboard_root")
    ) {
        // 1. Hlavička s akcemi
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Default.Dns, contentDescription = null, tint = OmnisCyan, modifier = Modifier.size(22.dp))
                Column {
                    Text(
                        "SYSTEM TELEMETRY",
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        "Hloubková observabilita a audit kognitivní integrity",
                        color = OmnisTextMuted,
                        fontSize = 10.sp
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                // Export JSON / Markdown tlačítko
                if (logs.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            val exported = buildString {
                                appendLine("# O.M.N.I.S. Telemetry Export (${Date()})")
                                appendLine("Total Logs: ${logs.size} | Errors: $errorCount | Warnings: $warningCount\n")
                                logs.forEach { l ->
                                    val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date(l.timestamp))
                                    appendLine("[$time] [${l.type}] [${l.component}]: ${l.message}")
                                    if (l.metadata != "{}") appendLine("  Metadata: ${l.metadata}")
                                }
                            }
                            clipboardManager.setText(AnnotatedString(exported))
                            Toast.makeText(context, "Telemetrie (${logs.size} záznamů) zkopírována do schránky", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Kopírovat logy", tint = OmnisCyan, modifier = Modifier.size(18.dp))
                    }
                }

                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        showClearConfirmDialog = true
                    },
                    enabled = logs.isNotEmpty(),
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(
                        Icons.Default.DeleteSweep,
                        contentDescription = "Smazat logy",
                        tint = if (logs.isNotEmpty()) MaterialTheme.colorScheme.error else OmnisTextMuted,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Přepínač sekcí Telemetrie (Logy vs. NIS2 ZK Audit) — jednotný akcent OmnisCyan
        var telemetrySection by remember { mutableStateOf(0) }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                onClick = { telemetrySection = 0 },
                shape = RoundedCornerShape(8.dp),
                color = if (telemetrySection == 0) OmnisCyan.copy(alpha = 0.2f) else OmnisPanelDark,
                border = BorderStroke(1.dp, if (telemetrySection == 0) OmnisCyan else OmnisBorderDark),
                modifier = Modifier
                    .widthIn(min = 148.dp)
                    .heightIn(min = 48.dp)
                    .testTag("tab_telemetry_logs")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Dns, contentDescription = null, tint = if (telemetrySection == 0) OmnisCyan else OmnisTextMuted, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "SYSTÉMOVÉ LOGY (${logs.size})",
                        color = if (telemetrySection == 0) OmnisCyan else OmnisTextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        softWrap = false,
                        maxLines = 1
                    )
                }
            }

            Surface(
                onClick = { telemetrySection = 1 },
                shape = RoundedCornerShape(8.dp),
                color = if (telemetrySection == 1) OmnisCyan.copy(alpha = 0.2f) else OmnisPanelDark,
                border = BorderStroke(1.dp, if (telemetrySection == 1) OmnisCyan else OmnisBorderDark),
                modifier = Modifier
                    .widthIn(min = 140.dp)
                    .heightIn(min = 48.dp)
                    .testTag("tab_telemetry_nis2")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = if (telemetrySection == 1) OmnisCyan else OmnisTextMuted, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "NIS2 ZK-AUDIT",
                        color = if (telemetrySection == 1) OmnisCyan else OmnisTextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        softWrap = false,
                        maxLines = 1
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (telemetrySection == 1) {
            Nis2AuditPanel(modifier = Modifier.weight(1f))
        } else {
            // 2. Metrické karty (Summary Stats Bar)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
            MetricCard(
                label = "CELKEM",
                value = logs.size.toString(),
                color = OmnisCyan,
                modifier = Modifier.widthIn(min = 72.dp)
            )
            MetricCard(
                label = "CHYBY",
                value = errorCount.toString(),
                color = if (errorCount > 0) Color.Red else OmnisEmerald,
                modifier = Modifier.widthIn(min = 72.dp)
            )
            MetricCard(
                label = "VAROVÁNÍ",
                value = warningCount.toString(),
                color = if (warningCount > 0) OmnisAmber else OmnisEmerald,
                modifier = Modifier.widthIn(min = 72.dp)
            )
            MetricCard(
                label = "INFO",
                value = infoCount.toString(),
                color = OmnisCyan,
                modifier = Modifier.widthIn(min = 72.dp)
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // 3. Vyhledávací pole
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Filtrovat zprávy, komponenty, metadata...", color = OmnisTextMuted, fontSize = 11.sp) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = OmnisTextMuted, modifier = Modifier.size(15.dp)) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(
                        onClick = { searchQuery = "" },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Vymazat", tint = OmnisTextMuted, modifier = Modifier.size(13.dp))
                    }
                }
            },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = OmnisCyan,
                unfocusedBorderColor = OmnisBorderDark,
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                cursorColor = OmnisCyan
            ),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
        )

        Spacer(modifier = Modifier.height(8.dp))

        // 4. Filtrační čipy podle závažnosti s počtem položek
        val filters = remember(logs) {
            listOf(
                Triple("ALL", "Vše (${logs.size})", OmnisCyan),
                Triple("ERROR", "Chyby (${logs.count { it.type == "ERROR" }})", Color.Red),
                Triple("WARNING", "Varování (${logs.count { it.type == "WARNING" }})", OmnisAmber),
                Triple("INFO", "Info (${logs.count { it.type == "INFO" }})", OmnisCyan),
                Triple("PERFORMANCE", "Výkon (${logs.count { it.type == "PERFORMANCE" }})", OmnisEmerald),
                Triple("COGNITIVE_DRIFT", "Drift (${logs.count { it.type == "COGNITIVE_DRIFT" }})", OmnisViolet)
            )
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(filters) { (filterKey, label, chipColor) ->
                val isSelected = selectedFilter == filterKey
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isSelected) chipColor.copy(alpha = 0.2f) else OmnisPanelDark,
                    border = BorderStroke(1.dp, if (isSelected) chipColor else OmnisBorderDark),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            selectedFilter = filterKey
                        }
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = label,
                            color = if (isSelected) chipColor else OmnisTextMuted,
                            fontSize = 10.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            fontFamily = FontFamily.Monospace,
                            softWrap = false,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // 5. Seznam logů
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            color = OmnisPanelDark,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, OmnisBorderDark)
        ) {
            val logsPanelState: PanelUiState<List<OmnisTelemetry>> = if (filteredLogs.isEmpty()) {
                PanelUiState.Empty(
                    title = if (searchQuery.isNotBlank() || selectedFilter != "ALL") {
                        "Žádné logy neodpovídají filtru"
                    } else {
                        "Systémové logy jsou prázdné"
                    },
                    detail = if (searchQuery.isNotBlank() || selectedFilter != "ALL") {
                        "Upravte hledaný výraz nebo přepněte zpět na všechny záznamy."
                    } else {
                        "Telemetrická fronta zatím nezaznamenala žádné události."
                    },
                    resetActionLabel = if (searchQuery.isNotBlank() || selectedFilter != "ALL") "Zobrazit vše" else null,
                    onResetAction = {
                        searchQuery = ""
                        selectedFilter = "ALL"
                    }
                )
            } else {
                PanelUiState.Data(filteredLogs)
            }

            PanelStateContainer(
                state = logsPanelState,
                minHeightDp = 180,
                testTagPrefix = "telemetry_logs_panel"
            ) { visibleLogs ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 10.dp, top = 10.dp, end = 10.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(visibleLogs, key = { it.id }) { log ->
                        TelemetryLogItem(log)
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun MetricCard(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = OmnisPanelDark,
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                color = color,
                fontSize = 15.sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = label,
                color = OmnisTextMuted,
                fontSize = 8.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
fun TelemetryLogItem(log: OmnisTelemetry) {
    val haptic = LocalHapticFeedback.current
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    var isExpanded by remember { mutableStateOf(false) }

    val typeColor = when(log.type) {
        "ERROR" -> Color.Red
        "WARNING" -> OmnisAmber
        "INFO" -> OmnisCyan
        "COGNITIVE_DRIFT" -> OmnisViolet
        "PERFORMANCE" -> OmnisEmerald
        else -> Color.Gray
    }

    Surface(
        shape = RoundedCornerShape(6.dp),
        color = OmnisBgDark,
        border = BorderStroke(0.5.dp, typeColor.copy(alpha = 0.25f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { isExpanded = !isExpanded }
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(typeColor)
                    )
                    Text(
                        text = log.type,
                        color = typeColor,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "| ${log.component.uppercase()}",
                        color = OmnisTextMuted,
                        fontSize = 8.5.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date(log.timestamp)),
                        color = OmnisTextMuted,
                        fontSize = 8.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            clipboardManager.setText(AnnotatedString("[${log.type}] ${log.component}: ${log.message} | ${log.metadata}"))
                            Toast.makeText(context, "Log zkopírován do schránky", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Kopírovat log", tint = OmnisTextMuted, modifier = Modifier.size(14.dp))
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = log.message,
                color = Color.White.copy(alpha = 0.95f),
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = if (isExpanded) Int.MAX_VALUE else 3
            )

            if (log.metadata != "{}" && log.metadata.isNotBlank()) {
                AnimatedVisibility(visible = isExpanded) {
                    Column(modifier = Modifier.padding(top = 4.dp)) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color.Black.copy(alpha = 0.5f),
                            border = BorderStroke(0.5.dp, OmnisCyan.copy(alpha = 0.3f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Metadata: ${log.metadata}",
                                color = OmnisCyan.copy(alpha = 0.75f),
                                fontSize = 8.5.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(6.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
