package com.example.ui.apex

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.OmnisRecord
import com.example.gateway.CircuitState
import com.example.gateway.OmnisCircuitBreaker
import com.example.ui.OmnisViewModel
import com.example.ui.common.CircuitBreakerState
import com.example.ui.common.OmnisCzechFormatter
import com.example.ui.common.PanelStateContainer
import com.example.ui.common.PanelUiState
import com.example.ui.theme.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApexTelemetryDashboardView(
    viewModel: OmnisViewModel,
    records: List<OmnisRecord>,
    modifier: Modifier = Modifier
) {
    val isCircuitBreakerTripped by viewModel.isCircuitBreakerTripped.collectAsStateWithLifecycle()
    val isCloudOnline by viewModel.isCloudRunOnline.collectAsStateWithLifecycle()
    val breaker by OmnisCircuitBreaker.telemetry.collectAsStateWithLifecycle()
    val fontScale = LocalDensity.current.fontScale

    val canonicalBreaker = when {
        breaker.state == CircuitState.OPEN -> CircuitBreakerState.OPEN
        breaker.state == CircuitState.HALF_OPEN -> CircuitBreakerState.HALF_OPEN
        isCircuitBreakerTripped -> CircuitBreakerState.OPEN
        else -> CircuitBreakerState.CLOSED
    }

    val assistantRecords = remember(records) {
        records.filter { it.role == "assistant" && it.qOmnisIndex > 0f }
    }

    val avgQOmnis = if (assistantRecords.isNotEmpty()) {
        assistantRecords.map { it.qOmnisIndex }.average().toFloat()
    } else {
        0f
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(OmnisBgDark)
            .navigationBarsPadding()
            .testTag("apex_telemetry_dashboard"),
        contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header & Responsive KPI Grid
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = OmnisPanelDark),
                border = BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth(0.70f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Speed,
                                contentDescription = "APEX Telemetrie",
                                tint = OmnisCyan,
                                modifier = Modifier.size(26.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "APEX TELEMETRIE & PRODUKČNÍ PANEL",
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                                Text(
                                    text = "Průměrné skóre kvality (Q_omnis) & AKGE-8D",
                                    color = OmnisTextMuted,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (isCloudOnline) OmnisEmerald.copy(alpha = 0.15f) else OmnisAmber.copy(alpha = 0.15f),
                            border = BorderStroke(1.dp, if (isCloudOnline) OmnisEmerald else OmnisAmber)
                        ) {
                            Text(
                                text = if (isCloudOnline) "CLOUD ONLINE" else "OFFLINE ZÁLOHA",
                                color = if (isCloudOnline) OmnisEmerald else OmnisAmber,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                softWrap = false,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    val qValueText = if (assistantRecords.isEmpty()) "—" else OmnisCzechFormatter.percent(avgQOmnis)
                    val qSubtitle = when {
                        assistantRecords.isEmpty() -> "Bez dat"
                        avgQOmnis >= 0.85f -> "VYSOKÁ KVALITA"
                        avgQOmnis >= 0.65f -> "STŘEDNÍ KVALITA"
                        else -> "NÍZKÁ KVALITA"
                    }
                    val breakerColor = when (canonicalBreaker) {
                        CircuitBreakerState.CLOSED -> OmnisEmerald
                        CircuitBreakerState.HALF_OPEN -> OmnisAmber
                        CircuitBreakerState.OPEN -> MaterialTheme.colorScheme.error
                    }
                    val breakerSub = when (canonicalBreaker) {
                        CircuitBreakerState.CLOSED -> "Kaskáda v provozu"
                        CircuitBreakerState.HALF_OPEN -> "Testovací obnova"
                        CircuitBreakerState.OPEN -> "Pohotovostní režim"
                    }

                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val useCompactGrid = maxWidth < 420.dp || fontScale >= 1.2f
                        if (useCompactGrid) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    MetricSummaryCard(
                                        title = "Skóre kvality (Q_omnis)",
                                        value = qValueText,
                                        subtitle = qSubtitle,
                                        color = OmnisEmerald,
                                        modifier = Modifier.weight(1f)
                                    )
                                    MetricSummaryCard(
                                        title = "Zpracované relace",
                                        value = OmnisCzechFormatter.integer(assistantRecords.size.toLong()),
                                        subtitle = "Ověřeno v DB",
                                        color = OmnisCyan,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                MetricSummaryCard(
                                    title = "Jistič kaskády",
                                    value = canonicalBreaker.name,
                                    subtitle = breakerSub,
                                    color = breakerColor,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                MetricSummaryCard(
                                    title = "Skóre kvality (Q_omnis)",
                                    value = qValueText,
                                    subtitle = qSubtitle,
                                    color = OmnisEmerald,
                                    modifier = Modifier.weight(1f)
                                )
                                MetricSummaryCard(
                                    title = "Zpracované relace",
                                    value = OmnisCzechFormatter.integer(assistantRecords.size.toLong()),
                                    subtitle = "Ověřeno v DB",
                                    color = OmnisCyan,
                                    modifier = Modifier.weight(1f)
                                )
                                MetricSummaryCard(
                                    title = "Jistič kaskády",
                                    value = canonicalBreaker.name,
                                    subtitle = breakerSub,
                                    color = breakerColor,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Section Title: Recent Audited Artifacts
        item {
            Text(
                text = "POSLEDNÍ CERTIFIKOVANÉ EXEKUCE (Q_OMNIS):",
                color = OmnisCyan,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }

        if (assistantRecords.isEmpty()) {
            item {
                PanelStateContainer(
                    state = PanelUiState.Empty(
                        title = "Zatím žádné zaznamenané exekuce",
                        detail = "Zadejte dotaz v Kognitivním chatu pro spuštění APEX protokolu a výpočet Q_omnis."
                    ),
                    minHeightDp = 150,
                    testTagPrefix = "apex_records"
                ) { }
            }
        } else {
            items(assistantRecords.take(5), key = { it.id }) { record ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = OmnisPanelDark),
                    border = BorderStroke(1.dp, OmnisBorderDark),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "ID: #${record.id} • ${record.qualityTier}",
                                color = OmnisCyan,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = OmnisEmerald.copy(alpha = 0.15f),
                                border = BorderStroke(0.5.dp, OmnisEmerald.copy(alpha = 0.5f))
                            ) {
                                Text(
                                    text = "Q_omnis: ${OmnisCzechFormatter.percent(record.qOmnisIndex)}",
                                    color = OmnisEmerald,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    softWrap = false,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }

                        Text(
                            text = record.content.take(140).let { if (record.content.length > 140) "$it…" else it },
                            color = Color.White,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricSummaryCard(
    title: String,
    value: String,
    subtitle: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = OmnisBgDark,
        border = BorderStroke(1.dp, color.copy(alpha = 0.4f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = title,
                color = OmnisTextMuted,
                fontSize = 9.5.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = value,
                color = color,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                softWrap = false,
                maxLines = 1
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = color.copy(alpha = 0.85f),
                fontSize = 9.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
