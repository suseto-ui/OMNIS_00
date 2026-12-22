package com.example.ui.audit

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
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
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.monitoring.TensorMonitorService
import com.example.monitoring.TensorOversightLog
import com.example.ui.OmnisTab
import com.example.ui.OmnisViewModel
import com.example.ui.common.OmnisCzechFormatter
import com.example.ui.common.PanelStateContainer
import com.example.ui.common.PanelUiState
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Vizuální logovací panel pro Autoregresivní kontrolní cyklus (Tenzorový dohled).
 * Odděluje ortogonální veličiny: systémové pnutí σ (0,0 ≤ σ < 0,85; nižší = lepší)
 * a koherenci C (0,0 ≤ C ≤ 1,0; vyšší = lepší).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TensorOversightView(
    viewModel: OmnisViewModel,
    onSendToChat: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val logs by viewModel.tensorOversightLogs.collectAsStateWithLifecycle()
    var selectedFilter by remember { mutableStateOf("ALL") }
    var showClearConfirm by remember { mutableStateOf(false) }

    val stressSigma = TensorMonitorService.stressTensorSigma.value
    val coherence = TensorMonitorService.confidenceScore.value
    val isAutoregressionTriggered = coherence < 0.30f || stressSigma >= 0.75f

    val dataSupplementCount = remember(logs) {
        logs.count { it.correctionType.contains("Doplnění", ignoreCase = true) }
    }
    val techRefineCount = remember(logs) {
        logs.count {
            it.correctionType.contains("zpřesnění", ignoreCase = true) ||
                it.correctionType.contains("Technické", ignoreCase = true)
        }
    }
    val legalCount = remember(logs) {
        logs.count {
            it.correctionType.contains("právní", ignoreCase = true) ||
                it.correctionType.contains("citace", ignoreCase = true)
        }
    }

    val filteredLogs = remember(logs, selectedFilter) {
        when (selectedFilter) {
            "ALL" -> logs
            "DATA_SUPPLEMENT" -> logs.filter { it.correctionType.contains("Doplnění", ignoreCase = true) }
            "TECH_REFINE" -> logs.filter {
                it.correctionType.contains("zpřesnění", ignoreCase = true) ||
                    it.correctionType.contains("Technické", ignoreCase = true)
            }
            "LEGAL" -> logs.filter {
                it.correctionType.contains("právní", ignoreCase = true) ||
                    it.correctionType.contains("citace", ignoreCase = true)
            }
            else -> logs
        }
    }

    val avgConfidenceGain = remember(logs) {
        if (logs.isEmpty()) 0f
        else logs.map { it.confidenceAfter - it.confidenceBefore }.average().toFloat()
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
                        "Vymazat historii dohledů?",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { showClearConfirm = false },
                        modifier = Modifier.testTag("tensor_oversight_clear_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Zavřít dialog",
                            tint = OmnisTextMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            },
            text = {
                Text(
                    "Opravdu chcete odstranit všechny záznamy autoregresivních zásahů (${logs.size})?",
                    color = OmnisTextLight,
                    fontSize = 12.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.clearTensorOversightLogs()
                        showClearConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Vymazat")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showClearConfirm = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Zrušit", color = Color.White)
                }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(OmnisBgDark)
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("tensor_oversight_view_root"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Hlavička panelu & Ortogonální tenzorový stav
        Surface(
            color = OmnisPanelDark,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, OmnisViolet.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    Brush.linearGradient(
                                        listOf(OmnisViolet.copy(alpha = 0.3f), OmnisCyan.copy(alpha = 0.3f))
                                    )
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Autorenew,
                                contentDescription = "Tenzorový dohled",
                                tint = OmnisViolet,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "TENZOROVÝ DOHLED & AUTOREGRESE",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp
                            )
                            Text(
                                text = "Autoregresní cyklus při koherenci C < 0,30 nebo pnutí σ ≥ 0,75",
                                color = OmnisTextMuted,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }

                    val pillColor = if (isAutoregressionTriggered) OmnisAmber else OmnisEmerald
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = pillColor.copy(alpha = 0.15f),
                        border = BorderStroke(0.5.dp, pillColor)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(pillColor)
                            )
                            Text(
                                text = if (isAutoregressionTriggered) "ZÁSAH AKTIVNÍ" else "CYKLUS PŘIPRAVEN",
                                color = pillColor,
                                fontWeight = FontWeight.Bold,
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace,
                                softWrap = false,
                                maxLines = 1
                            )
                        }
                    }
                }

                // Statistické dlaždice (2x2 grid)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatCard(
                            title = "CELKEM ZÁSAHŮ",
                            value = OmnisCzechFormatter.integer(logs.size.toLong()),
                            accentColor = OmnisCyan,
                            modifier = Modifier.weight(1f)
                        )
                        StatCard(
                            title = "PRŮMĚRNÝ NÁRŮST C",
                            value = "+${OmnisCzechFormatter.percent(avgConfidenceGain)}",
                            accentColor = OmnisEmerald,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val sigmaStatus = when {
                            stressSigma >= 0.85f -> "BLOCKED (≥ 0,85)"
                            stressSigma >= 0.75f -> "ZÁSAH (≥ 0,75)"
                            else -> "OK (< 0,85)"
                        }
                        StatCard(
                            title = "PNUTÍ σ (NIŽŠÍ = LEPŠÍ)",
                            value = "${OmnisCzechFormatter.decimal(stressSigma, 2)} • $sigmaStatus",
                            accentColor = when {
                                stressSigma >= 0.85f -> MaterialTheme.colorScheme.error
                                stressSigma >= 0.75f -> OmnisAmber
                                else -> OmnisEmerald
                            },
                            modifier = Modifier.weight(1f)
                        )
                        StatCard(
                            title = "KOHERENCE C (VYŠŠÍ = LEPŠÍ)",
                            value = "${OmnisCzechFormatter.decimal(coherence, 2)} (${OmnisCzechFormatter.percent(coherence)})",
                            accentColor = if (coherence < 0.30f) OmnisAmber else OmnisViolet,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // 2. Filtrovací lišta & Smazání historie
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LazyRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    FilterChip(
                        selected = selectedFilter == "ALL",
                        onClick = { selectedFilter = "ALL" },
                        modifier = Modifier.heightIn(min = 48.dp),
                        label = {
                            Text(
                                "Všechny (${logs.size})",
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                softWrap = false,
                                maxLines = 1
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = OmnisCyan.copy(alpha = 0.2f),
                            selectedLabelColor = OmnisCyan
                        )
                    )
                }
                item {
                    FilterChip(
                        selected = selectedFilter == "DATA_SUPPLEMENT",
                        onClick = { selectedFilter = "DATA_SUPPLEMENT" },
                        modifier = Modifier.heightIn(min = 48.dp),
                        label = {
                            Text(
                                "Doplnění dat ($dataSupplementCount)",
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                softWrap = false,
                                maxLines = 1
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = OmnisEmerald.copy(alpha = 0.2f),
                            selectedLabelColor = OmnisEmerald
                        )
                    )
                }
                item {
                    FilterChip(
                        selected = selectedFilter == "TECH_REFINE",
                        onClick = { selectedFilter = "TECH_REFINE" },
                        modifier = Modifier.heightIn(min = 48.dp),
                        label = {
                            Text(
                                "Technické zpřesnění ($techRefineCount)",
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                softWrap = false,
                                maxLines = 1
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = OmnisViolet.copy(alpha = 0.2f),
                            selectedLabelColor = OmnisViolet
                        )
                    )
                }
                item {
                    FilterChip(
                        selected = selectedFilter == "LEGAL",
                        onClick = { selectedFilter = "LEGAL" },
                        modifier = Modifier.heightIn(min = 48.dp),
                        label = {
                            Text(
                                "Právní citace ($legalCount)",
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                softWrap = false,
                                maxLines = 1
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = OmnisAmber.copy(alpha = 0.2f),
                            selectedLabelColor = OmnisAmber
                        )
                    )
                }
            }

            IconButton(
                onClick = { showClearConfirm = true },
                enabled = logs.isNotEmpty(),
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("tensor_oversight_clear_button")
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteSweep,
                    contentDescription = "Vymazat historii dohledů",
                    tint = if (logs.isNotEmpty()) MaterialTheme.colorScheme.error else OmnisTextMuted,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // 3. Seznam událostí Tenzorového dohledu (4-stavový kontrakt)
        val panelState: PanelUiState<List<TensorOversightLog>> = if (filteredLogs.isEmpty()) {
            PanelUiState.Empty(
                title = "Žádné záznamy o zásazích pro vybraný filtr",
                detail = "Koherence C ≥ 0,30 a pnutí σ < 0,75 jsou stabilní nebo nebyl spuštěn autoregresní zásah.",
                resetActionLabel = if (selectedFilter != "ALL") "Zobrazit vše" else null,
                onResetAction = if (selectedFilter != "ALL") ({ selectedFilter = "ALL" }) else null
            )
        } else {
            PanelUiState.Data(filteredLogs)
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            PanelStateContainer(
                state = panelState,
                minHeightDp = 180,
                testTagPrefix = "tensor_oversight_logs"
            ) { activeLogs ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 80.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(activeLogs, key = { it.id }) { log ->
                        TensorOversightCard(
                            log = log,
                            onSendToChat = {
                                viewModel.setTab(OmnisTab.CHAT)
                                onSendToChat(it)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatCard(
    title: String,
    value: String,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = OmnisBgDark,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, OmnisBorderDark),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                color = OmnisTextMuted,
                fontSize = 8.5.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                color = accentColor,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TensorOversightCard(
    log: TensorOversightLog,
    onSendToChat: (String) -> Unit
) {
    var isExpanded by remember { mutableStateOf(false) }
    val dateFormat = remember { SimpleDateFormat("HH:mm:ss • dd.MM.yyyy", Locale.forLanguageTag("cs-CZ")) }
    val formattedTime = remember(log.timestamp) { dateFormat.format(Date(log.timestamp)) }
    val confidenceGain = log.confidenceAfter - log.confidenceBefore

    Surface(
        color = OmnisPanelDark,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, OmnisBorderDark),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = OmnisViolet.copy(alpha = 0.15f),
                    border = BorderStroke(0.5.dp, OmnisViolet)
                ) {
                    Text(
                        text = log.correctionType.uppercase(),
                        color = OmnisViolet,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "${OmnisCzechFormatter.integer(log.executionLatencyMs)} ms",
                        color = OmnisTextMuted,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = formattedTime,
                        color = OmnisTextMuted,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Chat,
                    contentDescription = null,
                    tint = OmnisCyan,
                    modifier = Modifier
                        .size(14.dp)
                        .padding(top = 2.dp)
                )
                Text(
                    text = log.query,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Bolt,
                    contentDescription = null,
                    tint = OmnisAmber,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = "Důvod zásahu: ${log.triggerReason}",
                    color = OmnisAmber,
                    fontSize = 9.5.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            Surface(
                color = OmnisBgDark,
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(0.5.dp, OmnisBorderDark),
                modifier = Modifier.fillMaxWidth()
            ) {
                FlowRow(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Koherence C:",
                            color = OmnisTextMuted,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = OmnisCzechFormatter.percent(log.confidenceBefore),
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            tint = OmnisTextMuted,
                            modifier = Modifier.size(11.dp)
                        )
                        Text(
                            text = OmnisCzechFormatter.percent(log.confidenceAfter),
                            color = OmnisEmerald,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = OmnisEmerald.copy(alpha = 0.15f),
                        border = BorderStroke(0.5.dp, OmnisEmerald)
                    ) {
                        Text(
                            text = "+${OmnisCzechFormatter.percent(confidenceGain)} ZPŘESNĚNO",
                            color = OmnisEmerald,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            softWrap = false,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { isExpanded = !isExpanded }
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isExpanded) "Skrýt srovnání obsahu" else "Zobrazit srovnání původní vs. doplněný obsah",
                    color = OmnisCyan,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (isExpanded) "Skrýt detail" else "Rozbalit detail",
                    tint = OmnisCyan,
                    modifier = Modifier.size(18.dp)
                )
            }

            AnimatedVisibility(visible = isExpanded) {
                Column(
                    modifier = Modifier.padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f),
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = "PŮVODNÍ VÝSTUP (NÍZKÁ KOHERENCE / VYSOKÉ PNUTÍ):",
                                    color = MaterialTheme.colorScheme.error,
                                    fontSize = 8.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            Text(
                                text = log.originalContent,
                                color = OmnisTextLight,
                                fontSize = 10.sp,
                                lineHeight = 14.sp
                            )
                        }
                    }

                    Surface(
                        color = Color(0x2210B981),
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(0.5.dp, OmnisEmerald.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = OmnisEmerald,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = "AUTONOMNĚ DOPLNĚNÝ OBSAH (AUTOREGRESE):",
                                    color = OmnisEmerald,
                                    fontSize = 8.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            Text(
                                text = log.supplementedContent,
                                color = Color.White,
                                fontSize = 10.sp,
                                lineHeight = 14.sp
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = { onSendToChat(log.query) },
                        border = BorderStroke(1.dp, OmnisCyan),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Chat,
                            contentDescription = null,
                            tint = OmnisCyan,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Otevřít a pokračovat v chatu",
                            color = OmnisCyan,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
    }
}
