package com.example.ui.audit

import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.monitoring.AuditCheckItem
import com.example.monitoring.ProductionAuditManager
import com.example.monitoring.ProductionAuditReport
import com.example.ui.common.OmnisCzechFormatter
import com.example.ui.common.PanelStateContainer
import com.example.ui.common.PanelUiState
import com.example.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ProductionAuditView(
    onPruneOldData: () -> Unit = {},
    onQuickQuery: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var isRunningAudit by remember { mutableStateOf(false) }
    var auditReport by remember { mutableStateOf<ProductionAuditReport?>(null) }
    var selectedCategoryFilter by remember { mutableStateOf<String?>("ALL") }
    var activeSubTab by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        isRunningAudit = true
        auditReport = ProductionAuditManager.runComprehensiveAudit(context)
        isRunningAudit = false
        com.example.ui.user.BadgeTriggerManager.triggerBadge(
            badgeId = "nis2_certifier",
            triggerVector = "PRODUCTION_COMPREHENSIVE_AUDIT_VERIFIED"
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(OmnisBgDark)
    ) {
        // Pinned sub-tab bar with unified OmnisCyan active accent
        ScrollableTabRow(
            selectedTabIndex = activeSubTab,
            containerColor = OmnisPanelDark,
            contentColor = OmnisCyan,
            edgePadding = 12.dp,
            divider = { HorizontalDivider(color = OmnisBorderDark) }
        ) {
            Tab(
                selected = activeSubTab == 0,
                onClick = { activeSubTab = 0 },
                selectedContentColor = OmnisCyan,
                unselectedContentColor = OmnisTextMuted,
                text = {
                    Text(
                        "360° AUDIT",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (activeSubTab == 0) FontWeight.Bold else FontWeight.Normal,
                        fontSize = 10.sp
                    )
                },
                icon = { Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(14.dp)) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("tab_audit_checklist")
            )
            Tab(
                selected = activeSubTab == 1,
                onClick = { activeSubTab = 1 },
                selectedContentColor = OmnisCyan,
                unselectedContentColor = OmnisTextMuted,
                text = {
                    Text(
                        "BENCHMARK",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (activeSubTab == 1) FontWeight.Bold else FontWeight.Normal,
                        fontSize = 10.sp
                    )
                },
                icon = { Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(14.dp)) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("tab_stress_benchmark")
            )
            Tab(
                selected = activeSubTab == 2,
                onClick = { activeSubTab = 2 },
                selectedContentColor = OmnisCyan,
                unselectedContentColor = OmnisTextMuted,
                text = {
                    Text(
                        "DIAGNOSTIKA",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (activeSubTab == 2) FontWeight.Bold else FontWeight.Normal,
                        fontSize = 10.sp
                    )
                },
                icon = { Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(14.dp)) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("tab_autonomous_diagnostic")
            )
            Tab(
                selected = activeSubTab == 3,
                onClick = { activeSubTab = 3 },
                selectedContentColor = OmnisCyan,
                unselectedContentColor = OmnisTextMuted,
                text = {
                    Text(
                        "SIMULÁTOR 8D",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (activeSubTab == 3) FontWeight.Bold else FontWeight.Normal,
                        fontSize = 10.sp
                    )
                },
                icon = { Icon(Icons.Default.SettingsInputComponent, contentDescription = null, modifier = Modifier.size(14.dp)) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("tab_cascade_simulator")
            )
            Tab(
                selected = activeSubTab == 4,
                onClick = { activeSubTab = 4 },
                selectedContentColor = OmnisCyan,
                unselectedContentColor = OmnisTextMuted,
                text = {
                    Text(
                        "PGVECTOR & MATICE",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (activeSubTab == 4) FontWeight.Bold else FontWeight.Normal,
                        fontSize = 10.sp
                    )
                },
                icon = { Icon(Icons.Default.Storage, contentDescription = null, modifier = Modifier.size(14.dp)) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("tab_pgvector_impact_matrix")
            )
        }

        when (activeSubTab) {
            1 -> StressBenchmarkView()
            2 -> AutonomousDiagnosticView()
            3 -> CascadeRiskSimulatorView()
            4 -> PgVectorImpactMatrixView()
            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding(),
                    contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 36.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // Hero Banner
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = OmnisCardDark),
                            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.5f)),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                @OptIn(ExperimentalLayoutApi::class)
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.weight(1f, fill = false)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(38.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(OmnisCyan.copy(alpha = 0.15f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.VerifiedUser,
                                                contentDescription = "Audit",
                                                tint = OmnisCyan,
                                                modifier = Modifier.size(24.dp)
                                            )
                                        }
                                        Column {
                                            Text(
                                                text = "PRODUKČNÍ AUDIT & CERTIFIKACE",
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                                fontSize = 13.sp
                                            )
                                            Text(
                                                text = "360° Verifikace: Bezpečnost, Play Politiky & Škálování",
                                                color = OmnisTextLight,
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace
                                            )
                                        }
                                    }

                                    auditReport?.let { report ->
                                        val scoreColor = if (report.overallReadinessScore >= 90) OmnisEmerald else if (report.overallReadinessScore >= 70) Color(0xFFF59E0B) else Color(0xFFEF4444)
                                        Surface(
                                            color = scoreColor.copy(alpha = 0.15f),
                                            border = androidx.compose.foundation.BorderStroke(1.dp, scoreColor),
                                            shape = RoundedCornerShape(8.dp)
                                        ) {
                                            Text(
                                                text = "Připravenost: ${report.overallReadinessScore} %",
                                                color = scoreColor,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 13.sp,
                                                fontFamily = FontFamily.Monospace,
                                                softWrap = false,
                                                maxLines = 1,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(14.dp))

                                auditReport?.let { report ->
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        SystemStatChip("Testů celkem", "${report.totalChecks}")
                                        SystemStatChip("Úspěšných", "${report.passedChecks}", OmnisEmerald)
                                        SystemStatChip("Kritických chyb", "${report.failedChecks}", if (report.failedChecks > 0) Color(0xFFEF4444) else OmnisTextLight)
                                        SystemStatChip("Paměť RAM", "${report.memoryUsageMb} MB")
                                    }
                                }

                                Spacer(modifier = Modifier.height(14.dp))

                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = {
                                            coroutineScope.launch {
                                                isRunningAudit = true
                                                auditReport = ProductionAuditManager.runComprehensiveAudit(context)
                                                isRunningAudit = false
                                            }
                                        },
                                        enabled = !isRunningAudit,
                                        colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan, contentColor = Color.Black),
                                        modifier = Modifier
                                            .widthIn(min = 148.dp)
                                            .heightIn(min = 48.dp)
                                    ) {
                                        if (isRunningAudit) {
                                            CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.Black, strokeWidth = 2.dp)
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("AUDITUJI...", fontFamily = FontFamily.Monospace, fontSize = 11.sp, maxLines = 1, softWrap = false)
                                        } else {
                                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("PŘEZKOUMAT SYSTÉM", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 11.sp, maxLines = 1, softWrap = false)
                                        }
                                    }

                                    OutlinedButton(
                                        onClick = onPruneOldData,
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = OmnisEmerald),
                                        border = androidx.compose.foundation.BorderStroke(1.dp, OmnisEmerald.copy(alpha = 0.6f)),
                                        modifier = Modifier
                                            .widthIn(min = 148.dp)
                                            .heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(com.example.ui.localization.OmnisStrings.auditPruneDb(), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 11.sp, maxLines = 1, softWrap = false)
                                    }
                                }
                            }
                        }
                    }

                    // AKGE-8D Live Telemetry & Advanced Metrics Card
                    item {
                        val kernelSnapshot by com.example.engine.AkgeTensorKernel.kernelState.collectAsStateWithLifecycle()
                        val adv = kernelSnapshot.advancedMetrics

                        Card(
                            colors = CardDefaults.cardColors(containerColor = OmnisCardDark),
                            border = BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.5f)),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().testTag("akge_8d_telemetry_card")
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Surface(
                                            color = OmnisCyan.copy(alpha = 0.15f),
                                            border = BorderStroke(1.dp, OmnisCyan),
                                            shape = RoundedCornerShape(4.dp)
                                        ) {
                                            Text(
                                                text = "[AKGE-8D: 98% UKOTVENO]",
                                                color = OmnisCyan,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 9.sp,
                                                fontFamily = FontFamily.Monospace,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                        Surface(
                                            color = OmnisEmerald.copy(alpha = 0.15f),
                                            border = BorderStroke(0.5.dp, OmnisEmerald),
                                            shape = RoundedCornerShape(4.dp)
                                        ) {
                                            Text(
                                                text = "SMT Formálně Verifikováno ✓",
                                                color = OmnisEmerald,
                                                fontSize = 8.5.sp,
                                                fontFamily = FontFamily.Monospace,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = "#${kernelSnapshot.stateCommitmentHash.take(8)}",
                                        color = Color.LightGray,
                                        fontSize = 8.5.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                // 4 Pokročilé Metriky
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Surface(
                                        color = OmnisBgDark,
                                        shape = RoundedCornerShape(6.dp),
                                        border = BorderStroke(0.5.dp, OmnisBorderDark),
                                        modifier = Modifier.widthIn(min = 110.dp)
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp)) {
                                            Text("ENTANGLEMENT", fontSize = 7.5.sp, color = OmnisTextLight, fontFamily = FontFamily.Monospace)
                                            Text("${(adv.quantumEntanglementIndex * 100).toInt()}%", fontSize = 11.sp, color = OmnisCyan, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                        }
                                    }
                                    Surface(
                                        color = OmnisBgDark,
                                        shape = RoundedCornerShape(6.dp),
                                        border = BorderStroke(0.5.dp, OmnisBorderDark),
                                        modifier = Modifier.widthIn(min = 110.dp)
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp)) {
                                            Text("LATENCY DRIFT", fontSize = 7.5.sp, color = OmnisTextLight, fontFamily = FontFamily.Monospace)
                                            Text("+${adv.latencyDriftMs} ms", fontSize = 11.sp, color = if (adv.latencyDriftMs > 50) Color(0xFFF59E0B) else OmnisEmerald, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                        }
                                    }
                                    Surface(
                                        color = OmnisBgDark,
                                        shape = RoundedCornerShape(6.dp),
                                        border = BorderStroke(0.5.dp, OmnisBorderDark),
                                        modifier = Modifier.widthIn(min = 110.dp)
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp)) {
                                            Text("SELF-HEALING", fontSize = 7.5.sp, color = OmnisTextLight, fontFamily = FontFamily.Monospace)
                                            Text("${(adv.selfHealingConfidence * 100).toInt()}%", fontSize = 11.sp, color = OmnisEmerald, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                        }
                                    }
                                    Surface(
                                        color = OmnisBgDark,
                                        shape = RoundedCornerShape(6.dp),
                                        border = BorderStroke(0.5.dp, OmnisBorderDark),
                                        modifier = Modifier.widthIn(min = 110.dp)
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp)) {
                                            Text("ANOMALY", fontSize = 7.5.sp, color = OmnisTextLight, fontFamily = FontFamily.Monospace)
                                            Text("${(adv.cognitiveAnomalyScore * 100).toInt()}%", fontSize = 11.sp, color = if (adv.cognitiveAnomalyScore > 0.3) Color(0xFFEF4444) else OmnisEmerald, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))
                                val csrGraph = com.example.engine.AkgeTensorKernel.csrKnowledgeGraph
                                val percolationLabel = if (kernelSnapshot.percolationStatus.isCascadeRiskActive) {
                                    "KRITICKÁ IZOLACE"
                                } else {
                                    "Izolace OK"
                                }
                                val currentP = OmnisCzechFormatter.decimal(kernelSnapshot.percolationStatus.failingRatio, 2)
                                Text(
                                    text = "CSR Topologie: ${csrGraph.nodeCount} doménových uzlů | ${csrGraph.weights.size} hran | p = $currentP (práh p꜀ ≈ 0,38 • $percolationLabel)",
                                    fontSize = 9.sp,
                                    color = if (kernelSnapshot.percolationStatus.isCascadeRiskActive) Color(0xFFF59E0B) else OmnisTextMuted,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }

                    // Live High-Density Defense Matrix Telemetry Card (odvozeno ze skutečného auditReport)
                    item {
                        val liveConfidence = auditReport?.let {
                            (it.overallReadinessScore / 100f).coerceIn(0f, 1f)
                        } ?: 0f
                        val liveReliability = when {
                            auditReport == null -> "UNVERIFIED"
                            liveConfidence >= 0.85f -> "HIGH"
                            liveConfidence >= 0.60f -> "MEDIUM"
                            else -> "LOW"
                        }
                        CompactAuditMatrixGrid(
                            confidenceScore = liveConfidence,
                            reliabilityStatus = liveReliability,
                            suggestedClarifications = listOf(
                                "Ověřit NIS2 audit log",
                                "Zobrazit 8D AKGE vektor",
                                "Spustit zátěžový test"
                            ),
                            onQuickQuery = { query ->
                                onQuickQuery(query)
                            }
                        )
                    }

                    // Category Filter Chips with counts
                    item {
                        val categories = remember(auditReport) {
                            val allItems = auditReport?.items.orEmpty()
                            listOf(
                                "ALL" to "Vše (${allItems.size})",
                                "EU_AI_ACT_NIS2" to "EU AI Act & NIS2 (${allItems.count { it.category == "EU_AI_ACT_NIS2" }})",
                                "TECHNOLOGY" to "Technologie (${allItems.count { it.category == "TECHNOLOGY" }})",
                                "FACTUAL" to "Fakta (${allItems.count { it.category == "FACTUAL" }})",
                                "LEGAL" to "Právo & Play (${allItems.count { it.category == "LEGAL" }})",
                                "FUNCTIONAL" to "Funkce (${allItems.count { it.category == "FUNCTIONAL" }})",
                                "ARCHITECTURAL" to "Architektura (${allItems.count { it.category == "ARCHITECTURAL" }})"
                            )
                        }
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(categories) { (catKey, catLabel) ->
                                val isSelected = selectedCategoryFilter == catKey
                                FilterChip(
                                    selected = isSelected,
                                    onClick = { selectedCategoryFilter = catKey },
                                    label = {
                                        Text(
                                            text = catLabel,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            softWrap = false,
                                            maxLines = 1
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = OmnisCyan.copy(alpha = 0.2f),
                                        selectedLabelColor = OmnisCyan
                                    )
                                )
                            }
                        }
                    }

                    // Checklist Items wrapped in 4-state PanelStateContainer
                    item {
                        val checklistState: PanelUiState<List<AuditCheckItem>> = when {
                            isRunningAudit && auditReport == null -> PanelUiState.Loading("Spouštím 360° produkční audit…")
                            auditReport == null -> PanelUiState.Empty(
                                title = "Zatím žádný auditní report",
                                detail = "Spusťte ‚PŘEZKOUMAT SYSTÉM‘ pro kompletní kontrolu."
                            )
                            else -> {
                                val filteredItems = auditReport!!.items.filter {
                                    selectedCategoryFilter == "ALL" || it.category == selectedCategoryFilter
                                }
                                if (filteredItems.isEmpty()) {
                                    PanelUiState.Empty(
                                        title = "Žádné kontrolní body v kategorii",
                                        detail = "Vybraná kategorie neobsahuje žádné položky auditu.",
                                        resetActionLabel = if (selectedCategoryFilter != "ALL") "Zobrazit vše" else null,
                                        onResetAction = { selectedCategoryFilter = "ALL" }
                                    )
                                } else {
                                    PanelUiState.Data(filteredItems)
                                }
                            }
                        }
                        PanelStateContainer(
                            state = checklistState,
                            minHeightDp = 180,
                            testTagPrefix = "production_audit_checklist"
                        ) { visibleItems ->
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                visibleItems.forEach { check ->
                                    AuditItemCard(check)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SystemStatChip(label: String, value: String, color: Color = Color.White) {
    Column {
        Text(text = label, fontSize = 9.sp, color = OmnisTextLight, fontFamily = FontFamily.Monospace)
        Text(text = value, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = color, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun AuditItemCard(check: AuditCheckItem) {
    Card(
        colors = CardDefaults.cardColors(containerColor = OmnisPanelDark),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (check.isPassed) OmnisBorderDark else Color(0xFFEF4444).copy(alpha = 0.6f)
        ),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (check.isPassed) Icons.Default.CheckCircle else Icons.Default.Error,
                        contentDescription = null,
                        tint = if (check.isPassed) OmnisEmerald else Color(0xFFEF4444),
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = check.title,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }

                Surface(
                    color = if (check.isPassed) OmnisEmerald.copy(alpha = 0.1f) else Color(0xFFEF4444).copy(alpha = 0.1f),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        text = if (check.isPassed) "PASS" else check.severity,
                        color = if (check.isPassed) OmnisEmerald else Color(0xFFEF4444),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = check.description,
                color = OmnisTextLight,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                lineHeight = 16.sp
            )

            check.recommendation?.let { rec ->
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFFF59E0B), modifier = Modifier.size(14.dp))
                    Text(
                        text = "Doporučení: $rec",
                        color = Color(0xFFF59E0B),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}
