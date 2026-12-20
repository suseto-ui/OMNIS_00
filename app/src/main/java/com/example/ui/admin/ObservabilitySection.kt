package com.example.ui.admin

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.AttachMoney
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Token
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.api.GeminiModelPricing
import com.example.config.DynamicRuntimeConfigManager
import com.example.monitoring.PerformanceMonitor
import com.example.ui.common.BillingTier
import com.example.ui.common.OmnisCzechFormatter
import com.example.ui.theme.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdminObservabilityCard() {
    val trigger by PerformanceMonitor.metricsUpdateTrigger.collectAsStateWithLifecycle()
    val adminExecConfig by DynamicRuntimeConfigManager.adminExecutionConfig.collectAsStateWithLifecycle()
    val activeAdminModel = remember(adminExecConfig?.executionModel) {
        DynamicRuntimeConfigManager.activeAdminModelId()
    }

    val totalBatches = remember(trigger) { PerformanceMonitor.getTotalBatches() }
    val avgLatency = remember(trigger) { PerformanceMonitor.getAverageLatency() }
    val efficiency = remember(trigger) { PerformanceMonitor.getEfficiencyRatio() }
    val savedTokens = remember(trigger) { PerformanceMonitor.getTotalTokensSaved() }
    val totalInputTokens = remember(trigger) { PerformanceMonitor.getTotalInputTokens() }
    val totalOutputTokens = remember(trigger) { PerformanceMonitor.getTotalOutputTokens() }
    val estimatedTokenValueUsd = remember(trigger) { PerformanceMonitor.getTotalCostUsd() }
    val ecoSavingsUsd = remember(trigger) { PerformanceMonitor.getTotalEcoSavingsUsd() }
    val ecoBaselineUsd = remember(trigger, totalInputTokens, totalOutputTokens) {
        GeminiModelPricing.calculateEcoBaselineUsd(totalInputTokens, totalOutputTokens)
    }
    val domainCostMap = remember(trigger) { PerformanceMonitor.getDomainCostMap() }
    val lastCostUsd by PerformanceMonitor.lastPromptCostUsd.collectAsStateWithLifecycle()
    val lastTokens by PerformanceMonitor.lastPromptTokens.collectAsStateWithLifecycle()
    val lastModel by PerformanceMonitor.lastModelUsed.collectAsStateWithLifecycle()
    val displayedModelId = activeAdminModel.ifBlank { lastModel }
    val billingTier = remember(displayedModelId) { GeminiModelPricing.resolveBillingTier(displayedModelId) }
    val actualBilledUsd = if (billingTier == BillingTier.FREE_TIER) 0.0 else estimatedTokenValueUsd

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = OmnisBgDark,
        border = BorderStroke(1.dp, OmnisBorderDark),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.Analytics, contentDescription = null, tint = OmnisEmerald, modifier = Modifier.size(18.dp))
                Text(
                    text = "SYSTÉMOVÁ OBSERVABILITA A TOKENOMIKA",
                    color = OmnisEmerald,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Latency Gauge
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = OmnisPanelDark,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Default.Speed, contentDescription = null, tint = OmnisTextMuted, modifier = Modifier.size(14.dp))
                            Text("PRŮMĚRNÁ LATENCE API", color = OmnisTextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(
                            "${OmnisCzechFormatter.integer(avgLatency)} ms",
                            color = if (avgLatency < 1200) OmnisEmerald else OmnisAmber,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Black,
                            fontFamily = FontFamily.Monospace,
                            softWrap = false,
                            maxLines = 1
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    LinearProgressIndicator(
                        progress = { (avgLatency.toFloat() / 3000f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(4.dp),
                        color = if (avgLatency < 1200) OmnisEmerald else if (avgLatency < 2500) OmnisAmber else Color.Red,
                        trackColor = OmnisBorderDark
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Finance & Prompt Cost Card
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = OmnisPanelDark,
                border = BorderStroke(0.5.dp, OmnisCyan.copy(alpha = 0.3f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Default.AttachMoney, contentDescription = null, tint = OmnisCyan, modifier = Modifier.size(16.dp))
                            Text(
                                "FINANČNÍ NÁKLADY & ÚSPORA ECO",
                                color = OmnisCyan,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Surface(
                            color = OmnisCyan.copy(alpha = 0.15f),
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                text = displayedModelId,
                                color = OmnisCyan,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                softWrap = false,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column {
                            Text("Odhadovaná hodnota tokenů", color = OmnisTextMuted, fontSize = 9.sp)
                            Text(
                                text = "${GeminiModelPricing.formatUsd(estimatedTokenValueUsd)} (${GeminiModelPricing.formatCzk(estimatedTokenValueUsd)})",
                                color = Color.White,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = "Skutečně účtováno: ${GeminiModelPricing.formatUsd(actualBilledUsd)} (${billingTier.czechLabel})",
                                color = if (billingTier == BillingTier.FREE_TIER) OmnisEmerald else OmnisAmber,
                                fontSize = 9.5.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Column {
                            Text("Úspora Eco (vs. ${GeminiModelPricing.ECO_BASELINE_MODEL})", color = OmnisEmerald, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            Text(
                                text = "${GeminiModelPricing.formatUsd(ecoSavingsUsd)} (${GeminiModelPricing.formatCzk(ecoSavingsUsd)})",
                                color = OmnisEmerald,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = "Referenční baseline: ${GeminiModelPricing.formatUsd(ecoBaselineUsd)}",
                                color = OmnisTextMuted,
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = OmnisBgDark,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Poslední dotaz: ${GeminiModelPricing.formatUsd(lastCostUsd)} (${GeminiModelPricing.formatCzk(lastCostUsd)}) • ${OmnisCzechFormatter.integer(lastTokens.toLong())} tokenů",
                                color = OmnisTextLight,
                                fontSize = 9.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = "Režim účtování: ${billingTier.czechLabel} • Kurz: 1 USD = ${OmnisCzechFormatter.decimal(GeminiModelPricing.CZK_PER_USD, 2)} Kč (${GeminiModelPricing.FX_SOURCE_LABEL}, ${GeminiModelPricing.FX_UPDATED_AT})",
                                color = OmnisTextMuted,
                                fontSize = 8.5.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Efficiency Row
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = OmnisPanelDark,
                    modifier = Modifier.weight(1f)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text("BATCH EFEKTIVITA", color = OmnisTextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "${OmnisCzechFormatter.decimal(efficiency, 1)} %",
                            color = OmnisEmerald,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Black,
                            fontFamily = FontFamily.Monospace
                        )
                        Text("Celkem $totalBatches dávek", color = OmnisTextMuted, fontSize = 8.sp)
                    }
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = OmnisPanelDark,
                    modifier = Modifier.weight(1f)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text("UŠETŘENO TOKENŮ", color = OmnisTextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Default.Token, contentDescription = null, tint = OmnisAmber, modifier = Modifier.size(14.dp))
                            Text(
                                OmnisCzechFormatter.integer(savedTokens),
                                color = OmnisAmber,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Black,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Text("Optimalizace kontextu", color = OmnisTextMuted, fontSize = 8.sp)
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 8D Domain Cost Breakdown
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = OmnisPanelDark,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text("ROZPAD NÁKLADŮ PODLE 8 DOMÉN O.M.N.I.S.", color = OmnisTextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    Spacer(modifier = Modifier.height(8.dp))

                    val domains = listOf("Sys", "Econ", "Psych", "Eco", "Law", "Sec", "Phys", "Soc")
                    val chunked = domains.chunked(4)

                    chunked.forEach { rowDomains ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            rowDomains.forEach { dom ->
                                val domCost = domainCostMap[dom] ?: 0.0
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 2.dp)
                                        .background(OmnisBgDark, RoundedCornerShape(4.dp))
                                        .padding(4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(dom, color = OmnisCyan, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                    Text(
                                        text = GeminiModelPricing.formatUsd(domCost),
                                        color = Color.White,
                                        fontSize = 8.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "Odhadovaná hodnota se počítá dle ceníku aktivního modelu; na Free Tier je skutečná fakturovaná částka 0,00 USD. Cílová latence < 1 500 ms.",
                color = OmnisTextMuted,
                fontSize = 10.sp
            )
        }
    }
}
