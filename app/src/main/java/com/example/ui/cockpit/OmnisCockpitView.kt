package com.example.ui.cockpit

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import com.example.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.OmnisArtifact
import com.example.data.OmnisGoal
import com.example.data.OmnisRecord
import com.example.data.to8DVector
import com.example.ui.OmnisTab
import com.example.ui.artifacts.getArtifactIcon
import com.example.ui.artifacts.getArtifactTypeColor
import com.example.ui.goals.CreateGoalDialog
import com.example.ui.octagon.AdaptiveOctagonDashboard
import com.example.ui.common.OmnisCzechFormatter
import com.example.ui.theme.*
import androidx.compose.ui.text.style.TextOverflow

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OmnisCockpitView(
    latestRecord: OmnisRecord?,
    activeGoals: List<OmnisGoal>,
    recentArtifacts: List<OmnisArtifact>,
    onTabSwitch: (OmnisTab) -> Unit,
    onSendToChat: ((String) -> Unit)? = null,
    onCreateGoal: ((String, String) -> Unit)? = null,
    isEcoMode: Boolean = true,
    onToggleEcoMode: (() -> Unit)? = null,
    pendingOutboxCount: Int = 0,
    onNewThread: (() -> Unit)? = null,
    onSyncNow: (() -> Unit)? = null
) {
    val scrollState = rememberScrollState()
    val haptic = LocalHapticFeedback.current
    val context = androidx.compose.ui.platform.LocalContext.current

    var showCreateGoalDialog by remember { mutableStateOf(false) }
    var quickPromptText by remember { mutableStateOf("") }
    var isHeroVisible by remember { mutableStateOf(true) }
    var isHeroActionsExpanded by remember { mutableStateOf(false) }

    if (showCreateGoalDialog && onCreateGoal != null) {
        CreateGoalDialog(
            onDismiss = { showCreateGoalDialog = false },
            onConfirm = { title, desc ->
                onCreateGoal(title, desc)
                showCreateGoalDialog = false
            }
        )
    }

    val kernelSnapshot by com.example.engine.AkgeTensorKernel.kernelState.collectAsStateWithLifecycle()
    val stabilizerState by com.example.engine.AkgeAutonomousStabilizer.stabilizerState.collectAsStateWithLifecycle()
    val syncLogs by com.example.data.SyncLogManager.logs.collectAsStateWithLifecycle()
    val lastRefusalVerdict by com.example.gateway.PromptGateway.lastVerdict.collectAsStateWithLifecycle()
    val currentRole by com.example.auth.OmnisAuthService.currentUserRole.collectAsStateWithLifecycle()
    val isPreviewingAsUser by com.example.auth.OmnisAuthService.isPreviewingAsUser.collectAsStateWithLifecycle()
    val effectiveRole = if (currentRole == com.example.auth.UserRole.ADMIN_OPERATOR && !isPreviewingAsUser) {
        com.example.auth.UserRole.ADMIN_OPERATOR
    } else {
        com.example.auth.UserRole.STANDARD_USER
    }

    // PROČ: H_w composite je počítán výhradně z reálného záznamu nebo AKGE-8D kernelu bez natvrdo vepsaných ukázkových čísel.
    val hwComposite = remember(latestRecord, kernelSnapshot.domainWeights) {
        when {
            latestRecord != null -> latestRecord.compositeScore.coerceIn(0f, 1f)
            kernelSnapshot.domainWeights.isNotEmpty() -> {
                val values = kernelSnapshot.domainWeights.values.filter { it.isFinite() }
                if (values.isNotEmpty()) values.average().toFloat().coerceIn(0f, 1f) else 0f
            }
            else -> 0f
        }
    }
    val hasLiveRecord = latestRecord != null
    val telemetryEvents by com.example.telemetry.TelemetryEngine.events.collectAsStateWithLifecycle()
    val gatewayStatus by com.example.data.sync.OmnisApiGatewayClient.gatewayStatus.collectAsStateWithLifecycle()
    val isAdmin = effectiveRole == com.example.auth.UserRole.ADMIN_OPERATOR
    val matrixTargetTab = if (isAdmin) OmnisTab.MATRIX else OmnisTab.ANALYTICS
    val telemetryTargetTab = if (isAdmin) OmnisTab.TELEMETRY else OmnisTab.TENSOR_OVERSIGHT
    val auditTargetTab = if (isAdmin) OmnisTab.TELEMETRY else OmnisTab.ANALYTICS

    val lowestDim = remember(latestRecord, kernelSnapshot.domainWeights) {
        val vector = latestRecord?.to8DVector() ?: kernelSnapshot.domainWeights
        val list = listOf(
            Triple("SYS", vector["SYS"] ?: 0.5f, "Systémová architektura a stabilita"),
            Triple("ECON", vector["ECON"] ?: 0.5f, "Ekonomická a nákladová efektivita"),
            Triple("PSYCH", vector["PSYCH"] ?: 0.5f, "Kognitivní a psychologická ergonomie"),
            Triple("ECO", vector["ECO"] ?: 0.5f, "Udržitelnost a environmentální stopa"),
            Triple("LAW", vector["LAW"] ?: 0.5f, "Právní a regulatorní soulad"),
            Triple("SEC", vector["SEC"] ?: 0.5f, "Kybernetická a aplikační bezpečnost"),
            Triple("PHYS", vector["PHYS"] ?: 0.5f, "Fyzikální a HW optimalizace"),
            Triple("SOC", vector["SOC"] ?: 0.5f, "Sociální a etická harmonizace")
        )
        list.minByOrNull { it.second }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OmnisBgDark)
            .verticalScroll(scrollState)
            .padding(14.dp)
            .navigationBarsPadding()
            .testTag("cockpit_root")
    ) {
        // Top Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "OMNIS by Suseto",
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "AUTONOMNÍ ŘÍDICÍ KOKPIT",
                        color = OmnisCyan,
                        fontSize = 9.5.sp,
                        letterSpacing = 1.2.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Box(modifier = Modifier.size(5.dp).clip(CircleShape).background(OmnisEmerald))
                }
            }
            
            // Role Badge & H_w composite KPI
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = if (isAdmin) OmnisViolet.copy(alpha = 0.25f) else OmnisCyan.copy(alpha = 0.15f),
                    border = BorderStroke(0.5.dp, if (isAdmin) OmnisViolet else OmnisCyan),
                    modifier = Modifier.testTag("role_switcher_chip")
                ) {
                    Text(
                        text = if (isAdmin) "ROLE: ADMIN" else "ROLE: USER",
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isAdmin) OmnisViolet else OmnisCyan,
                        fontFamily = FontFamily.Monospace,
                        softWrap = false,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    SystemHealthGauge(hwComposite)
                    Text(
                        text = "H_w composite",
                        color = OmnisTextMuted,
                        fontSize = 8.sp,
                        fontFamily = FontFamily.Monospace,
                        softWrap = false,
                        maxLines = 1
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Akce + Nové vlákno a odkaz Dialektická aréna (FlowRow proti přetečení)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onNewThread?.invoke()
                    onTabSwitch(OmnisTab.CHAT)
                },
                colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan, contentColor = Color.Black),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .widthIn(min = 148.dp)
                    .heightIn(min = 48.dp)
                    .testTag("cockpit_new_thread_button")
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "+ Nové vlákno",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    softWrap = false
                )
            }

            OutlinedButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onTabSwitch(OmnisTab.DIALECTICS)
                },
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, OmnisViolet.copy(alpha = 0.7f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = OmnisViolet),
                modifier = Modifier
                    .widthIn(min = 148.dp)
                    .heightIn(min = 48.dp)
                    .testTag("cockpit_dialectic_arena_link")
            ) {
                Icon(Icons.AutoMirrored.Filled.CompareArrows, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Dialektická aréna",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Sci-Fi Hero Banner Card (interaktivní, rozbalitelná a bezpečně zavíratelná)
        if (isHeroVisible) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        isHeroActionsExpanded = !isHeroActionsExpanded
                    }
                    .testTag("hero_banner_card"),
                colors = CardDefaults.cardColors(containerColor = OmnisCardDark),
                border = BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.4f))
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 144.dp)
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.img_omnis_hero_banner),
                            contentDescription = "O.M.N.I.S. 8D Hero Banner",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize()
                        )
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .background(
                                    androidx.compose.ui.graphics.Brush.verticalGradient(
                                        colors = listOf(Color(0x550B0F19), Color(0xEE0B0F19))
                                    )
                                )
                        )
                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                isHeroVisible = false
                            },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(4.dp)
                                .minimumInteractiveComponentSize()
                                .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                                .testTag("hero_banner_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Skrýt Hero kartu",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 52.dp, top = 48.dp, bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "AKGE-8D COGNITIVE INTELLIGENCE",
                                color = OmnisCyan,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = "Multidisciplinární autonomní rozhodování v reálném čase",
                                color = Color.White.copy(alpha = 0.92f),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = if (isHeroActionsExpanded) {
                                    "Skrýt rychlé akce ▲"
                                } else {
                                    "Klepnutím vyberte modul nebo akci ▼"
                                },
                                color = OmnisCyan.copy(alpha = 0.85f),
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }

                    androidx.compose.animation.AnimatedVisibility(visible = isHeroActionsExpanded) {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(OmnisPanelDark)
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onTabSwitch(matrixTargetTab)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan, contentColor = Color.Black),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("hero_open_matrix_button")
                            ) {
                                Text("Otevřít 8D Matici", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onTabSwitch(OmnisTab.CHAT)
                                },
                                border = BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.6f)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = OmnisCyan),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("hero_open_chat_button")
                            ) {
                                Text("Přejít do Chatu", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onTabSwitch(OmnisTab.SCENARIOS)
                                },
                                border = BorderStroke(1.dp, OmnisViolet.copy(alpha = 0.6f)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = OmnisViolet),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("hero_open_scenarios_button")
                            ) {
                                Text("Scénáře do(X)", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        } else {
            OutlinedButton(
                onClick = { isHeroVisible = true },
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.45f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = OmnisCyan),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("hero_banner_restore_button")
            ) {
                Icon(Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Zobrazit AKGE-8D Hero kartu",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Quick Action Command Strip
        QuickActionStrip(userRole = effectiveRole, onTabSwitch = onTabSwitch)

        Spacer(modifier = Modifier.height(14.dp))

        // Interaktivní Adaptivní 8D Oktagon Dashboard s postupným rozbalováním dimenzí
        val effective8DValues = latestRecord?.to8DVector() ?: kernelSnapshot.domainWeights
        val effectiveSigma = if (latestRecord != null) (1.0f - latestRecord.compositeScore).coerceIn(0.05f, 0.95f) else kernelSnapshot.systemStressSigma

        AdaptiveOctagonDashboard(
            values = effective8DValues,
            systemStressSigma = effectiveSigma,
            isCompact = false,
            onDimensionClick = { dim ->
                onSendToChat?.invoke("Proveď analýzu a doporučení pro dimenzi $dim")
            }
        )
        Spacer(modifier = Modifier.height(14.dp))

        // Karta 28-párové provázanosti (podíl vazeb + Self-healing z AkgeTensorKernel)
        val activeCouplingPairs = remember(kernelSnapshot.csrMatrix) {
            val dim = kernelSnapshot.csrMatrix.dimension
            val unique = mutableSetOf<Pair<Int, Int>>()
            for (i in 0 until dim) {
                val start = kernelSnapshot.csrMatrix.rowPointers[i]
                val end = kernelSnapshot.csrMatrix.rowPointers[i + 1]
                for (k in start until end) {
                    val j = kernelSnapshot.csrMatrix.columnIndices[k]
                    if (i != j && kernelSnapshot.csrMatrix.values[k] > 0f) {
                        val a = minOf(i, j)
                        val b = maxOf(i, j)
                        unique.add(a to b)
                    }
                }
            }
            unique.size
        }
        val selfHealingStatusText = when (stabilizerState.status) {
            com.example.engine.StabilizationStatus.STABILIZING -> "Self-healing: STABILIZUJE"
            else -> "Self-healing: ${if (stabilizerState.isAutonomousTriggerEnabled) "AKTIVNÍ" else "PAUZA"} (${(kernelSnapshot.advancedMetrics.selfHealingConfidence * 100).toInt()}%)"
        }
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = OmnisCardDark,
            border = BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.35f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("cockpit_28_pair_card")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "28-párová provázanost",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = selfHealingStatusText,
                        color = if (stabilizerState.status == com.example.engine.StabilizationStatus.STABILIZING) OmnisAmber else OmnisEmerald,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "$activeCouplingPairs / 28 (${(kernelSnapshot.advancedMetrics.quantumEntanglementIndex * 100).toInt()} %)",
                        color = OmnisCyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.Monospace,
                        softWrap = false,
                        maxLines = 1
                    )
                    Text(
                        text = "H_w = ${OmnisCzechFormatter.decimal(hwComposite, 2)}",
                        color = OmnisTextMuted,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        softWrap = false,
                        maxLines = 1
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(14.dp))

        // Karta Synchronizace Outbox s reálným počtem čekajících záznamů a logů
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = OmnisCardDark,
            border = BorderStroke(1.dp, if (pendingOutboxCount > 0) OmnisAmber.copy(alpha = 0.6f) else OmnisEmerald.copy(alpha = 0.45f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("cockpit_outbox_sync_card")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Synchronizace Outbox",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "Čekající: $pendingOutboxCount • Logy: ${syncLogs.size}",
                        color = if (pendingOutboxCount > 0) OmnisAmber else OmnisEmerald,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (onSyncNow != null) {
                            onSyncNow()
                        } else {
                            com.example.data.OmnisBatchSyncScheduler.scheduleNetworkRecoverySync(context)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan, contentColor = Color.Black),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("cockpit_outbox_sync_button")
                ) {
                    Text(
                        text = "Synchronizovat",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(14.dp))

        // 6-Gate Refusal Ladder Status Strip
        com.example.ui.gateway.RefusalLadderStatusBadge(
            verdict = lastRefusalVerdict,
            userRole = effectiveRole
        )
        Spacer(modifier = Modifier.height(14.dp))
        com.example.ui.components.SyncStatusComponent(
            onTriggerSync = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                if (onSyncNow != null) {
                    onSyncNow()
                } else {
                    com.example.data.OmnisBatchSyncScheduler.scheduleNetworkRecoverySync(context)
                }
            },
            onOpenLogs = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onTabSwitch(OmnisTab.SYNC_LOGS)
            }
        )
        val refusalVerdict = lastRefusalVerdict
        if (refusalVerdict != null && !refusalVerdict.isApproved) {
            Spacer(modifier = Modifier.height(8.dp))
            com.example.ui.gateway.RefusalComplianceCard(
                verdict = refusalVerdict,
                onOverride = if (isAdmin) {
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        com.example.gateway.PromptGateway.overrideVerdict(
                            "Single-click ADMIN_OPERATOR Executive Override (MODIFY_SYSTEM_STATE)"
                        )
                    }
                } else {
                    null
                }
            )
        }
        Spacer(modifier = Modifier.height(10.dp))

        // Direct Cognitive Command Bar
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = OmnisPanelDark,
            border = BorderStroke(1.dp, OmnisBorderDark),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.Terminal, contentDescription = null, tint = OmnisCyan, modifier = Modifier.size(13.dp))
                        Text(
                            "RYCHLÝ KOGNITIVNÍ VSTUP",
                            color = OmnisCyan,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        if (onToggleEcoMode != null) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = if (isEcoMode) OmnisEmerald.copy(alpha = 0.2f) else OmnisPanelDark,
                                border = BorderStroke(0.5.dp, if (isEcoMode) OmnisEmerald else OmnisBorderDark),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onToggleEcoMode()
                                    }
                                    .testTag("eco_mode_toggle_chip")
                            ) {
                                Text(
                                    text = if (isEcoMode) "ECO 1-CALL" else "FULL-REFINE",
                                    fontSize = 7.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isEcoMode) OmnisEmerald else Color.Gray,
                                    fontFamily = FontFamily.Monospace,
                                    softWrap = false,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                    if (onCreateGoal != null) {
                        TextButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                showCreateGoalDialog = true
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("cockpit_new_mission_button")
                        ) {
                            Text(
                                "+ Nová mise",
                                color = OmnisAmber,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                softWrap = false,
                                maxLines = 1
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = quickPromptText,
                        onValueChange = { quickPromptText = it },
                        placeholder = { Text("Zadejte dotaz, cíl nebo kognitivní prompt...", color = OmnisTextMuted, fontSize = 11.sp) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("cockpit_quick_prompt_input"),
                        textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = OmnisCyan,
                            unfocusedBorderColor = OmnisBorderDark,
                            focusedContainerColor = OmnisBgDark,
                            unfocusedContainerColor = OmnisBgDark
                        ),
                        shape = RoundedCornerShape(6.dp),
                        singleLine = true
                    )
                    Button(
                        onClick = {
                            if (quickPromptText.isNotBlank()) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                val text = quickPromptText
                                quickPromptText = ""
                                onSendToChat?.invoke(text)
                            }
                        },
                        enabled = quickPromptText.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = OmnisCyan,
                            contentColor = Color.Black,
                            disabledContainerColor = OmnisBorderDark,
                            disabledContentColor = OmnisTextMuted
                        ),
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("cockpit_quick_send_button")
                    ) {
                        Text("Odeslat", fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    }
                }

                // 3 referenční rychlé čipy
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val templates = listOf(
                        "Analyzovat 8D matici",
                        "Syntéza priorit cílů",
                        "Bezpečnostní prověrka NIS2"
                    )
                    templates.forEachIndexed { idx, tpl ->
                        Surface(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                quickPromptText = tpl
                            },
                            shape = RoundedCornerShape(6.dp),
                            color = OmnisBgDark,
                            border = BorderStroke(0.5.dp, OmnisBorderDark),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("cockpit_quick_chip_$idx")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    tpl,
                                    color = OmnisTextLight,
                                    fontSize = 9.5.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            }
        }

        // Cognitive Insight Recommendation Banner
        if (lowestDim != null && lowestDim.second < 0.85f) {
            Spacer(modifier = Modifier.height(14.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = OmnisViolet.copy(alpha = 0.08f),
                border = BorderStroke(1.dp, OmnisViolet.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .background(OmnisViolet.copy(alpha = 0.2f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Psychology, contentDescription = null, tint = OmnisViolet, modifier = Modifier.size(18.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "KOGNITIVNÍ RADAR O.M.N.I.S.",
                            color = OmnisViolet,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            "Dimenze ${lowestDim.first} (${(lowestDim.second * 100).toInt()}%): ${lowestDim.third}.",
                            color = Color.White,
                            fontSize = 10.5.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            val prompt = "Proveď transdisciplinární analýzu a navrhni optimalizační plán pro dimenzi ${lowestDim.first} (${lowestDim.third}), která aktuálně dosahuje ${(lowestDim.second * 100).toInt()}%."
                            onSendToChat?.invoke(prompt)
                        },
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(0.5.dp, OmnisViolet),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Vyřešit", color = OmnisViolet, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 8D Matrix State Bar
        SectionHeader("8D TRANSDISCIPLINÁRNÍ MATICE", Icons.Default.Grid4x4) { 
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onTabSwitch(matrixTargetTab) 
        }
        Spacer(modifier = Modifier.height(8.dp))
        Matrix8DOverviewCard(
            latestRecord = latestRecord,
            fallbackWeights = kernelSnapshot.domainWeights,
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onTabSwitch(matrixTargetTab)
            }
        )

        Spacer(modifier = Modifier.height(18.dp))

        // Dialectical Multi-Agent Arena Card
        SectionHeader("DIALEKTICKÁ MULTI-AGENTNÍ ARÉNA", Icons.AutoMirrored.Filled.CompareArrows) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onTabSwitch(OmnisTab.DIALECTICS)
        }
        Spacer(modifier = Modifier.height(8.dp))
        CockpitAgentArenaCard(
            lowestDim = lowestDim,
            onSendToChat = { text -> onSendToChat?.invoke(text) },
            onTabSwitch = onTabSwitch
        )

        Spacer(modifier = Modifier.height(18.dp))

        // AKGE-8D Tensor Graph Kernel Card
        SectionHeader("AKGE-8D TENZOROVÝ GRAFOVÝ KERNEL", Icons.Default.Hub) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onTabSwitch(matrixTargetTab)
        }
        AkgeKernelStatusCard()

        Spacer(modifier = Modifier.height(14.dp))

        // Interaktivní topologický graf s detekcí vazeb a cyklů
        com.example.ui.graph.AkgeTopologicalGraphCanvas(
            initialRole = currentRole,
            onNavigateToDialectics = { prompt ->
                onSendToChat?.invoke(prompt)
                onTabSwitch(OmnisTab.DIALECTICS)
            }
        )

        // Grid of Quick Stats
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatCard(
                modifier = Modifier.weight(1f),
                title = "AKTIVNÍ CÍLE",
                value = "${activeGoals.size} V BĚHU",
                icon = Icons.Default.Flag,
                color = OmnisAmber,
                onClick = { 
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onTabSwitch(OmnisTab.GOALS) 
                }
            )
            StatCard(
                modifier = Modifier.weight(1f),
                title = "ARTEFAKTY",
                value = "${recentArtifacts.size} ULOŽENO",
                icon = Icons.Default.Inventory2,
                color = OmnisCyan,
                onClick = { 
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onTabSwitch(OmnisTab.ARTIFACTS) 
                }
            )
        }

        Spacer(modifier = Modifier.height(18.dp))

        // Active Goals Section
        SectionHeader("AKTIVNÍ MISE & CÍLE", Icons.Default.Flag) { 
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onTabSwitch(OmnisTab.GOALS) 
        }
        Spacer(modifier = Modifier.height(8.dp))
        if (activeGoals.isEmpty()) {
            EmptyStateBox("Žádné aktivní cíle. Zadejte novou vizi v sekci Cíle.")
        } else {
            activeGoals.take(3).forEach { goal ->
                GoalSummaryItem(goal = goal, onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onTabSwitch(OmnisTab.GOALS)
                })
                Spacer(modifier = Modifier.height(6.dp))
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        // Recent Artifacts
        SectionHeader("ZNALOSTNÍ ARTEFAKTY", Icons.Default.Code) { 
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onTabSwitch(OmnisTab.ARTIFACTS) 
        }
        Spacer(modifier = Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(recentArtifacts.take(6), key = { it.id }) { artifact ->
                ArtifactMiniCard(artifact = artifact, onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onTabSwitch(OmnisTab.ARTIFACTS)
                })
            }
            if (recentArtifacts.isEmpty()) {
                item { EmptyStateBox("Žádné vygenerované artefakty", modifier = Modifier.width(240.dp)) }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        // Telemetry Preview
        SectionHeader("SYSTÉMOVÁ TELEMETRIE", Icons.Default.Dns) { 
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onTabSwitch(telemetryTargetTab)
        }
        Spacer(modifier = Modifier.height(8.dp))
        CockpitTelemetryPreviewCard(
            gatewayStatus = gatewayStatus,
            telemetryCount = telemetryEvents.size,
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onTabSwitch(telemetryTargetTab)
            }
        )

        Spacer(modifier = Modifier.height(18.dp))

        // NIS2 HMAC-SHA256 Hash-Chain Regulatory Compliance Card
        SectionHeader("NIS2 KRYPTOGRAFICKÝ AUDIT", Icons.Default.VerifiedUser) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onTabSwitch(auditTargetTab)
        }
        Spacer(modifier = Modifier.height(8.dp))
        CockpitNis2ComplianceCard(
            healthScore = hwComposite,
            refusalVerdict = refusalVerdict,
            onOpenAudit = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onTabSwitch(auditTargetTab)
            }
        )

        Spacer(modifier = Modifier.height(16.dp))

        // Dolní odkazy: Navrhnout řešení, Všechny cíle (GOALS), Galerie artefaktů (ARTIFACTS)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    val prompt = if (hasLiveRecord && lowestDim != null) {
                        "Navrhni konkrétní řešení pro nejslabší dimenzi ${lowestDim.first} (${(lowestDim.second * 100).toInt()}%)."
                    } else {
                        "Navrhni úvodní strategické řešení na základě 8D rámce."
                    }
                    onSendToChat?.invoke(prompt)
                },
                colors = ButtonDefaults.buttonColors(containerColor = OmnisViolet, contentColor = Color.White),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("cockpit_propose_solution_link")
            ) {
                Text("Navrhnout řešení", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            }

            OutlinedButton(
                onClick = { onTabSwitch(OmnisTab.GOALS) },
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, OmnisAmber.copy(alpha = 0.7f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = OmnisAmber),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("cockpit_all_goals_link")
            ) {
                Text("Všechny cíle", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            }

            OutlinedButton(
                onClick = { onTabSwitch(OmnisTab.ARTIFACTS) },
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.7f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = OmnisCyan),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("cockpit_artifacts_gallery_link")
            ) {
                Text("Galerie artefaktů", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            }
        }

        Spacer(modifier = Modifier.height(90.dp)) // Nav bar padding
    }
}

@Composable
private fun CockpitTelemetryPreviewCard(
    gatewayStatus: com.example.data.sync.OmnisApiGatewayClient.GatewayStatus,
    telemetryCount: Int,
    onClick: () -> Unit
) {
    val (statusText, statusColor, latencyText) = when (gatewayStatus) {
        is com.example.data.sync.OmnisApiGatewayClient.GatewayStatus.Connected ->
            Triple("ONLINE", OmnisEmerald, "${gatewayStatus.latencyMs} ms")
        is com.example.data.sync.OmnisApiGatewayClient.GatewayStatus.Synchronizing ->
            Triple("SYNCING", OmnisCyan, "SYNC...")
        is com.example.data.sync.OmnisApiGatewayClient.GatewayStatus.FallbackMode ->
            Triple("OFFLINE", OmnisAmber, "OUTBOX")
        com.example.data.sync.OmnisApiGatewayClient.GatewayStatus.Standby ->
            Triple("LOCAL", OmnisCyan, "ROOM v19")
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        color = OmnisCardDark,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, OmnisBorderDark)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("PG17 / SYNC", color = OmnisTextMuted, fontSize = 8.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                Spacer(modifier = Modifier.height(2.dp))
                Text(statusText, color = statusColor, fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
            }
            Box(modifier = Modifier.width(1.dp).height(24.dp).background(OmnisBorderDark))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("LATENCE", color = OmnisTextMuted, fontSize = 8.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                Spacer(modifier = Modifier.height(2.dp))
                Text(latencyText, color = OmnisCyan, fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
            }
            Box(modifier = Modifier.width(1.dp).height(24.dp).background(OmnisBorderDark))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("UDÁLOSTI", color = OmnisTextMuted, fontSize = 8.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                Spacer(modifier = Modifier.height(2.dp))
                Text("$telemetryCount LOGŮ", color = OmnisViolet, fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CockpitNis2ComplianceCard(
    healthScore: Float,
    refusalVerdict: com.example.gateway.RefusalLadderVerdict?,
    onOpenAudit: () -> Unit
) {
    val isApproved = refusalVerdict?.isApproved ?: true
    val badgeColor = if (isApproved) OmnisEmerald else OmnisAmber
    val badgeText = if (isApproved) {
        "${(healthScore * 100).toInt()}% SHODA"
    } else {
        "VETO (${refusalVerdict?.refusingGate?.gateId?.code ?: "GATE"})"
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onOpenAudit)
            .testTag("cockpit_nis2_audit_card"),
        color = OmnisCardDark,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.35f))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Shield, contentDescription = null, tint = OmnisCyan, modifier = Modifier.size(18.dp))
                    Column {
                        Text(
                            "STATUTÁRNÍ SHODA NIS2 & ZoKB",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            "Gatekeeper G1–G6 & HMAC-SHA256 Audit",
                            color = OmnisTextMuted,
                            fontSize = 8.5.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = badgeColor.copy(alpha = 0.2f),
                    border = BorderStroke(0.5.dp, badgeColor)
                ) {
                    Text(
                        text = badgeText,
                        color = badgeColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        softWrap = false,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "HMAC-SHA256 auditní řetězec aktivní. Data šifrována v Room v19 SQLCipher.",
                    color = OmnisEmerald,
                    fontSize = 9.5.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = onOpenAudit,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(0.5.dp, OmnisCyan),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Otevřít Audit", color = OmnisCyan, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, softWrap = false, maxLines = 1)
                }
            }
        }
    }
}

@Composable
fun QuickActionStrip(
    userRole: com.example.auth.UserRole = com.example.auth.UserRole.STANDARD_USER,
    onTabSwitch: (OmnisTab) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val isAdmin = userRole == com.example.auth.UserRole.ADMIN_OPERATOR
    val actions = listOf(
        Triple("Chat", Icons.AutoMirrored.Filled.Chat, OmnisTab.CHAT),
        Triple("Tenzorový Dohled", Icons.Default.Autorenew, OmnisTab.TENSOR_OVERSIGHT),
        if (isAdmin) Triple("Matice", Icons.Default.Grid4x4, OmnisTab.MATRIX) else Triple("Analytika", Icons.Default.Analytics, OmnisTab.ANALYTICS),
        Triple("Aréna", Icons.AutoMirrored.Filled.CompareArrows, OmnisTab.DIALECTICS),
        Triple("Debata", Icons.Default.Groups, OmnisTab.MULTI_AGENT_DEBATE),
        Triple("Scénáře", Icons.Default.Timeline, OmnisTab.SCENARIOS),
        Triple("Cíle", Icons.Default.Flag, OmnisTab.GOALS),
        Triple("Nexus", Icons.Default.Hub, OmnisTab.NEXUS),
        Triple("Artefakty", Icons.Default.Code, OmnisTab.ARTIFACTS),
        if (isAdmin) Triple("Telemetrie", Icons.Default.Dns, OmnisTab.TELEMETRY) else Triple("Reputace", Icons.Default.EmojiEvents, OmnisTab.REPUTATION)
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        actions.forEach { (label, icon, tab) ->
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = OmnisPanelDark,
                border = BorderStroke(0.8.dp, OmnisBorderDark),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onTabSwitch(tab)
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(icon, contentDescription = null, tint = OmnisCyan, modifier = Modifier.size(14.dp))
                    Text(
                        text = label,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        softWrap = false,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
fun Matrix8DOverviewCard(
    latestRecord: OmnisRecord?,
    fallbackWeights: Map<String, Float> = emptyMap(),
    onClick: () -> Unit
) {
    // PROČ: Žádné vymyšlené ukázkové procenta — při absenci měření se zobrazí skutečný stav kernelu nebo 0% ("—").
    val vector = latestRecord?.to8DVector() ?: fallbackWeights
    val dimensions = listOf(
        Triple("SYS", vector["SYS"], OmnisCyan),
        Triple("ECON", vector["ECON"], OmnisAmber),
        Triple("PSYCH", vector["PSYCH"], OmnisViolet),
        Triple("ECO", vector["ECO"], OmnisEmerald),
        Triple("LAW", vector["LAW"], Color(0xFF60A5FA)),
        Triple("SEC", vector["SEC"], Color(0xFFEF4444)),
        Triple("PHYS", vector["PHYS"], Color(0xFFF97316)),
        Triple("SOC", vector["SOC"], Color(0xFFEC4899))
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        color = OmnisCardDark,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, OmnisBorderDark)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("STAV KOGNITIVNÍCH DIMENZÍ", color = OmnisTextMuted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                Text("DETAIL MATICE →", color = OmnisCyan, fontSize = 9.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                dimensions.forEach { (dim, score, color) ->
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        val safeScore = score?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                        Text(
                            text = if (safeScore != null) "${(safeScore * 100).toInt()}%" else "—",
                            color = color,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(26.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(OmnisPanelDark)
                        ) {
                            if (safeScore != null && safeScore > 0f) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .fillMaxHeight(safeScore.coerceIn(0.05f, 1.0f))
                                        .align(Alignment.BottomCenter)
                                        .background(color)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = dim,
                            color = OmnisTextMuted,
                            fontSize = 7.5.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SystemHealthGauge(score: Float) {
    val color = when {
        score > 0.8f -> OmnisEmerald
        score > 0.5f -> OmnisCyan
        else -> Color.Red
    }
    
    Box(contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            progress = { score },
            modifier = Modifier.size(52.dp),
            color = color,
            strokeWidth = 3.5.dp,
            trackColor = OmnisBorderDark
        )
        Text(
            "${(score * 100).toInt()}%",
            color = color,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
fun StatCard(
    modifier: Modifier = Modifier,
    title: String,
    value: String,
    icon: ImageVector,
    color: Color,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .defaultMinSize(minHeight = 84.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        color = OmnisCardDark,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, OmnisBorderDark)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    color = OmnisTextMuted,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = value,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
    }
}

@Composable
fun SectionHeader(title: String, icon: ImageVector, onMore: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(icon, contentDescription = null, tint = OmnisCyan, modifier = Modifier.size(15.dp))
            Text(
                title,
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            "DETAIL",
            color = OmnisCyan,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            softWrap = false,
            maxLines = 1,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .clickable { onMore() }
                .padding(horizontal = 6.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun GoalSummaryItem(goal: OmnisGoal, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        color = OmnisPanelDark,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(0.8.dp, OmnisBorderDark)
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .background(OmnisCyan.copy(alpha = 0.12f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text("${(goal.progress * 100).toInt()}%", color = OmnisCyan, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(goal.title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
                Text(goal.status, color = OmnisTextMuted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = OmnisTextMuted, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
fun ArtifactMiniCard(artifact: OmnisArtifact, onClick: () -> Unit) {
    val typeColor = getArtifactTypeColor(artifact.type)
    Surface(
        modifier = Modifier
            .width(170.dp)
            .height(84.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        color = OmnisPanelDark,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(0.8.dp, OmnisBorderDark)
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(getArtifactIcon(artifact.type), contentDescription = null, tint = typeColor, modifier = Modifier.size(14.dp))
                Text(artifact.type, color = typeColor, fontSize = 7.5.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            }
            Text(artifact.title, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1, fontFamily = FontFamily.Monospace)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(modifier = Modifier.size(5.dp).clip(CircleShape).background(OmnisCyan))
                Text(artifact.language.uppercase(), color = OmnisCyan, fontSize = 8.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
fun EmptyStateBox(text: String, modifier: Modifier = Modifier.fillMaxWidth()) {
    Box(
        modifier = modifier
            .height(54.dp)
            .background(Color.Black.copy(alpha = 0.2f), RoundedCornerShape(10.dp))
            .border(1.dp, OmnisBorderDark.copy(alpha = 0.5f), RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = OmnisTextMuted, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
    }
}
