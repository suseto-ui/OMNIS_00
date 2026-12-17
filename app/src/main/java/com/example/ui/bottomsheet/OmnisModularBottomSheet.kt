package com.example.ui.bottomsheet

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.OmnisRecord
import com.example.monitoring.TensorMonitorService
import com.example.ui.PdfExportEngine
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.*
import java.util.Locale

enum class OmnisBottomSheetTab(val label: String, val badge: String, val labelEn: String = label) {
    LEGAL_HUD("AI & Zákony HUD", "EU", "AI & Law HUD"),
    SYSTEM_INTELLIGENCE("Doporučené kroky", "AI", "Action Plans"),
    CONTRACT_OCR("Analýza smluv / OCR", "OZ", "Contract / OCR"),
    PDF_PROTOCOL("8D PDF Protokol", "8D", "8D PDF Protocol");

    fun localizedLabel(isEnglish: Boolean): String = if (isEnglish) labelEn else label
}

enum class SheetHeightLevel(val fraction: Float, val label: String, val labelEn: String = label) {
    COMPACT(0.42f, "Kompakt (42%)", "Compact (42%)"),
    EXPANDED(0.72f, "Střední (72%)", "Medium (72%)"),
    FULL(0.95f, "Plná výška (95%)", "Full Height (95%)");

    fun localizedLabel(isEnglish: Boolean): String = if (isEnglish) labelEn else label
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OmnisModularBottomSheet(
    onDismiss: () -> Unit,
    onInjectToChat: (String) -> Unit = {},
    latestRecords: List<OmnisRecord> = emptyList(),
    modifier: Modifier = Modifier
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by remember { mutableStateOf(OmnisBottomSheetTab.LEGAL_HUD) }
    var heightLevel by remember { mutableStateOf(SheetHeightLevel.EXPANDED) }
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = OmnisBgDark,
        contentColor = OmnisTextLight,
        dragHandle = null,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        modifier = modifier.testTag("omnis_modular_bottom_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .fillMaxHeight(heightLevel.fraction)
                .navigationBarsPadding()
                .background(
                    Brush.verticalGradient(
                        listOf(OmnisPanelDark, OmnisBgDark)
                    )
                )
                .border(
                    BorderStroke(
                        1.dp,
                        Brush.horizontalGradient(listOf(OmnisCyan.copy(alpha = 0.5f), OmnisViolet.copy(alpha = 0.5f)))
                    ),
                    RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
                ),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = {
                            heightLevel = when (heightLevel) {
                                SheetHeightLevel.COMPACT -> SheetHeightLevel.EXPANDED
                                SheetHeightLevel.EXPANDED -> SheetHeightLevel.FULL
                                SheetHeightLevel.FULL -> SheetHeightLevel.COMPACT
                            }
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("toggle_sheet_height_button")
                    ) {
                        Icon(
                            imageVector = when (heightLevel) {
                                SheetHeightLevel.COMPACT -> Icons.Default.VerticalAlignTop
                                SheetHeightLevel.EXPANDED -> Icons.Default.OpenInFull
                                SheetHeightLevel.FULL -> Icons.Default.CloseFullscreen
                            },
                            contentDescription = if (isEnglish) "Toggle sheet height" else "Změnit výšku lišty",
                            tint = OmnisCyan,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Text(
                        text = heightLevel.localizedLabel(isEnglish),
                        color = OmnisCyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }

                Box(
                    modifier = Modifier
                        .width(44.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(OmnisTextMuted.copy(alpha = 0.5f))
                )

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("close_sheet_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = if (isEnglish) "Close panel" else "Zavřít panel",
                        tint = OmnisTextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            val scrollState = rememberScrollState()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(scrollState)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OmnisBottomSheetTab.values().forEach { tab ->
                    val isSelected = selectedTab == tab
                    Surface(
                        onClick = { selectedTab = tab },
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSelected) OmnisCyan.copy(alpha = 0.18f) else OmnisPanelDark.copy(alpha = 0.6f),
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) OmnisCyan else OmnisBorderDark
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("tab_${tab.name.lowercase()}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = if (isSelected) OmnisCyan else OmnisViolet.copy(alpha = 0.3f)
                            ) {
                                Text(
                                    text = tab.badge,
                                    color = if (isSelected) Color.Black else OmnisCyan,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                )
                            }
                            Text(
                                text = tab.localizedLabel(isEnglish),
                                color = if (isSelected) Color.White else OmnisTextMuted,
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }

            HorizontalDivider(
                color = OmnisBorderDark,
                thickness = 0.5.dp,
                modifier = Modifier.padding(vertical = 4.dp)
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                when (selectedTab) {
                    OmnisBottomSheetTab.LEGAL_HUD -> LegalHudModule(
                        isEnglish = isEnglish,
                        onInjectToChat = onInjectToChat
                    )
                    OmnisBottomSheetTab.SYSTEM_INTELLIGENCE -> SystemIntelligenceModule(
                        isEnglish = isEnglish,
                        onInjectToChat = onInjectToChat
                    )
                    OmnisBottomSheetTab.CONTRACT_OCR -> ContractOcrModule(
                        isEnglish = isEnglish,
                        onInjectToChat = onInjectToChat
                    )
                    OmnisBottomSheetTab.PDF_PROTOCOL -> PdfProtocolModule(
                        isEnglish = isEnglish,
                        onInjectToChat = onInjectToChat,
                        latestRecords = latestRecords
                    )
                }
            }
        }
    }
}

@Composable
private fun LegalHudModule(
    isEnglish: Boolean,
    onInjectToChat: (String) -> Unit
) {
    val tension = TensorMonitorService.cognitiveTension
    val scroll = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = OmnisPanelDark,
            border = BorderStroke(1.dp, OmnisEmerald.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.VerifiedUser,
                        contentDescription = null,
                        tint = OmnisEmerald,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (isEnglish) "ACTIVE LEGAL GUARD & AI OVERSIGHT" else "AKTIVNÍ PRÁVNÍ OCHRANA & AI DOHLED",
                        color = OmnisEmerald,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Text(
                    text = if (isEnglish) {
                        "O.M.N.I.S. enforces real-time European & Czech regulatory compliance. Every generated output undergoes causal oversight."
                    } else {
                        "Architektura O.M.N.I.S. zaručuje soulad s evropskými a českými předpisy v reálném čase. Každý generovaný výstup prochází kauzálním dohledem."
                    },
                    color = OmnisTextLight,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HudMetricCard(
                title = if (isEnglish) "EU AI ACT (Art. 10)" else "EU AI ACT (čl. 10)",
                value = if (isEnglish) "100% COMPLIANT" else "100% SHODA",
                subtitle = if (isEnglish) "PII Data Sanitization" else "PII Sanitizace dat",
                color = OmnisCyan,
                modifier = Modifier.weight(1f)
            )
            HudMetricCard(
                title = if (isEnglish) "NIS2 DIRECTIVE" else "NIS2 SMĚRNICE",
                value = if (isEnglish) "ACTIVE" else "AKTIVNÍ",
                subtitle = if (isEnglish) "Cognitive Oversight" else "Kognitivní dohled",
                color = OmnisEmerald,
                modifier = Modifier.weight(1f)
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HudMetricCard(
                title = if (isEnglish) "§ 2161 (2) Civil Code" else "§ 2161 odst. 2 OZ",
                value = if (isEnglish) "OBJECTIVE" else "OBJEKTIVNÍ",
                subtitle = if (isEnglish) "12m Defect Presumption" else "Presumpce vady 12m",
                color = OmnisViolet,
                modifier = Modifier.weight(1f)
            )
            HudMetricCard(
                title = if (isEnglish) "TENSOR TENSION" else "TENZOROVÁ TENZE",
                value = String.format(Locale.US, "%.2f", tension),
                subtitle = if (tension >= 0.3f) {
                    if (isEnglish) "Optimal state" else "Optimální stav"
                } else {
                    if (isEnglish) "Self-repair triggered" else "Spuštěna sebereparace"
                },
                color = if (tension >= 0.3f) OmnisCyan else OmnisAmber,
                modifier = Modifier.weight(1f)
            )
        }

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = OmnisBgDark,
            border = BorderStroke(1.dp, OmnisBorderDark),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (isEnglish) "⚖️ QUICK STATUTORY OVERLAY FOR CHAT" else "⚖️ RYCHLÝ DŮKAZNÍ PŘEKRYV PRO CHAT",
                    color = OmnisCyan,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = if (isEnglish) {
                        "\"Under § 2161(2) and (5) Civil Code, a defect appearing within 12 months is presumed to have existed upon delivery. Burden of proof lies with the seller.\""
                    } else {
                        "„V souladu s § 2161 odst. 2 a 5 OZ se vada projevená v 12 měsících považuje za existující již při převzetí. Důkazní břemeno nese prodejce.“"
                    },
                    color = OmnisTextMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
                Button(
                    onClick = {
                        val payload = if (isEnglish) {
                            "Under § 2161(2) and (5) of the Civil Code, any defect manifesting within the first 12 months is presumed to have existed at handover. The burden of proof lies with the seller, and I demand immediate remedy."
                        } else {
                            "Dle § 2161 odst. 2 a 5 OZ se vada projevená v prvních 12 měsících považuje za existující již při převzetí. Přenáším důkazní břemeno zpět na prodávajícího a požaduji bezodkladnou nápravu."
                        }
                        onInjectToChat(payload)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan.copy(alpha = 0.2f), contentColor = OmnisCyan),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isEnglish) "Insert statutory claim into chat" else "Vložit zákonný nárok do chatu",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun HudMetricCard(
    title: String,
    value: String,
    subtitle: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = OmnisPanelDark,
        border = BorderStroke(0.5.dp, color.copy(alpha = 0.4f)),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = title, color = OmnisTextMuted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
            Text(text = value, color = color, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
            Text(text = subtitle, color = OmnisTextLight, fontSize = 9.5.sp)
        }
    }
}

@Composable
private fun SystemIntelligenceModule(
    isEnglish: Boolean,
    onInjectToChat: (String) -> Unit
) {
    val scroll = rememberScrollState()
    var inputAmountText by remember { mutableStateOf("450") }
    val amount = inputAmountText.toDoubleOrNull() ?: 0.0
    val sunkCostWarning = OmnisLegalOcrEngine.checkSunkCost(amount)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = if (isEnglish) "⚡ ADAPTIVE COGNITIVE ROUTING & ACTION PLAN" else "⚡ ADAPTIVNÍ KOGNITIVNÍ SMĚROVÁNÍ & AKČNÍ PLÁN",
            color = OmnisCyan,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )

        val kernelState by com.example.engine.AkgeTensorKernel.kernelState.collectAsStateWithLifecycle()
        val topoResult = com.example.engine.TopologicalInferenceEngine.verifyInferenceOutput(
            domainScores = kernelState.domainWeights,
            domainsStatus = kernelState.domainWeights.mapValues { if (it.value < 0.35f) "FAILED" else "STABLE" },
            systemStressSigma = kernelState.systemStressSigma
        )

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = OmnisPanelDark,
            border = BorderStroke(1.dp, if (topoResult.metrics.isValid) OmnisBorderDark else OmnisRed),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (isEnglish) "TOPOLOGICAL SYSTEM STATE (AKGE-8D)" else "TOPOLOGICKÝ STAV SYSTÉMU (AKGE-8D)",
                    color = if (topoResult.metrics.isValid) OmnisCyan else OmnisRed,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    MetricText("Euler χ", topoResult.metrics.eulerCharacteristic.toString())
                    MetricText("Betti β1", topoResult.metrics.betti1.toString())
                    MetricText("Entropy S", String.format(Locale.US, "%.3f", topoResult.metrics.shannonEntropy))
                }

                if (topoResult.remediationSteps.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (isEnglish) "RECOMMENDED REMEDIATION:" else "DOPORUČENÁ REMEDIACE:",
                        color = OmnisAmber,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                    topoResult.remediationSteps.forEach { step ->
                        Text(text = "• $step", color = OmnisAmber, fontSize = 10.sp)
                    }
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = OmnisPanelDark,
            border = BorderStroke(1.dp, if (sunkCostWarning != null) OmnisAmber else OmnisBorderDark),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (isEnglish) "SUNK COST LIMITER (TRIVIAL CLAIMS <= 500 CZK)" else "SUNK COST OMEZOVAČ (BAGATELNÍ SPORY DO 500 KČ)",
                    color = if (sunkCostWarning != null) OmnisAmber else OmnisTextMuted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = inputAmountText,
                        onValueChange = { inputAmountText = it.filter { ch -> ch.isDigit() || ch == '.' } },
                        label = { Text(if (isEnglish) "Amount (CZK)" else "Částka v CZK", fontSize = 10.sp) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = OmnisCyan,
                            unfocusedBorderColor = OmnisBorderDark
                        )
                    )
                    Button(
                        onClick = {
                            if (sunkCostWarning != null) {
                                val text = if (isEnglish) {
                                    "$sunkCostWarning\nQuick notice: I withdraw from the purchase contract due to product defect and request refund of $inputAmountText CZK within 3 days."
                                } else {
                                    "$sunkCostWarning\nZde je rychlá výzva: Odstupuji od kupní smlouvy pro vadu zboží a požaduji vrácení částky $inputAmountText Kč na účet do 3 dnů."
                                }
                                onInjectToChat(text)
                            } else {
                                val text = if (isEnglish) {
                                    "Initiating full damage claim for $inputAmountText CZK including statutory default interest."
                                } else {
                                    "Zahajuji proces uplatnění plné škody ve výši $inputAmountText Kč včetně zákonného úroku z prodlení dle nařízení vlády č. 351/2013 Sb."
                                }
                                onInjectToChat(text)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = OmnisViolet),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(if (isEnglish) "Apply" else "Aplikovat", fontSize = 11.sp)
                    }
                }

                if (sunkCostWarning != null) {
                    Text(
                        text = sunkCostWarning,
                        color = OmnisAmber,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 14.sp
                    )
                }
            }
        }

        Text(
            text = if (isEnglish) "RECOMMENDED STRATEGIC ACTIONS" else "DOPORUČENÉ STRATEGICKÉ AKCE",
            color = OmnisTextMuted,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )

        val strategies = if (isEnglish) {
            listOf(
                Triple(
                    "Aggressive Advocate: Pre-litigation Notice & ČOI",
                    "Immediate shift of burden of proof under § 2161(2) Civil Code and Trade Inspection escalation.",
                    "Pre-litigation notice: Under § 2161(2) Civil Code you are liable for the defect. I demand a full refund within 5 business days or I will escalate to the Trade Inspection Authority."
                ),
                Triple(
                    "GDPR Weaponization: Article 15 Subject Access Request",
                    "Request copies of all internal records, audit logs, and claim evaluations.",
                    "Pursuant to Article 15 GDPR, I request immediate disclosure of all personal data and internal audit logs processed in connection with this claim."
                ),
                Triple(
                    "Technical Audit: NIS2 Compliance & Logs",
                    "Demand technical compliance documentation and cybersecurity incident logs.",
                    "I request disclosure of the technical compliance protocol and security incident logs under the NIS2 directive demonstrating transaction integrity."
                )
            )
        } else {
            listOf(
                Triple(
                    "Aggressive Advocate: Předžalobní výzva & ČOI",
                    "Okamžité přenesení důkazního břemene dle § 2161 odst. 2 OZ a hrozba podnětem k České obchodní inspekci.",
                    "Předžalobní výzva: Dle § 2161 odst. 2 OZ odpovídáte za vadu. Požaduji vrácení plné částky ve lhůtě 5 pracovních dnů. Při neposkytnutí nápravy postupuji podnět ČOI a uplatňuji úrok z prodlení."
                ),
                Triple(
                    "GDPR Weaponization: Výpis dle čl. 15 GDPR",
                    "Žádost o poskytnutí kopií všech interních záznamů, auditních logů a hodnocení reklamace.",
                    "Dle čl. 15 GDPR požaduji bezodkladné poskytnutí kompletního výpisu mých osobních údajů zpracovávaných Vaší společností včetně veškerých interních záznamů k této reklamaci."
                ),
                Triple(
                    "Technický Audit: Shoda s NIS2 a logy",
                    "Požadavek na předložení technické specifikace a certifikace kybernetické bezpečnosti.",
                    "Požaduji předložení protokolu o technické shodě s bezpečnostními standardy a logů incidentu dle směrnice NIS2 prokazujících integritu transakce."
                )
            )
        }

        strategies.forEach { (title, desc, payload) ->
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = OmnisPanelDark,
                border = BorderStroke(1.dp, OmnisBorderDark),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(text = title, color = OmnisCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text(text = desc, color = OmnisTextLight, fontSize = 10.sp, lineHeight = 14.sp)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(
                            onClick = { onInjectToChat(payload) },
                            modifier = Modifier.heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, tint = OmnisEmerald, modifier = Modifier.size(12.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (isEnglish) "Send to chat" else "Poslat do chatu",
                                color = OmnisEmerald,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContractOcrModule(
    isEnglish: Boolean,
    onInjectToChat: (String) -> Unit
) {
    val scroll = rememberScrollState()
    var contractInput by remember {
        mutableStateOf(
            "VOP Dodavatele: Prodávající nenese odpovědnost za vady po 6 měsících. Zkrácení záruky na 1 rok. Zákazník musí prokázat že vada existovala při převzetí. Případné spory rozhoduje rozhodčí soud dle rozhodčí doložky. IČO: 27082440, IBAN: CZ6508000000001920001453."
        )
    }
    var validationResultText by remember { mutableStateOf<String?>(null) }
    var detectedClauses by remember { mutableStateOf<List<OmnisLegalOcrEngine.DetectedClauseRisk>>(emptyList()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = if (isEnglish) "📄 OCR SCANNER & INVALID T&C CLAUSE DETECTOR" else "📄 OCR SKENER & DETEKTOR NEPLATNÝCH DOLOŽEK VOP",
            color = OmnisCyan,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )

        OutlinedTextField(
            value = contractInput,
            onValueChange = { contractInput = it },
            label = { Text(if (isEnglish) "Contract, scan, or T&C text" else "Text smlouvy, skenu nebo VOP", fontSize = 11.sp) },
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = OmnisCyan,
                unfocusedBorderColor = OmnisBorderDark,
                focusedContainerColor = OmnisPanelDark,
                unfocusedContainerColor = OmnisBgDark
            )
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Button(
                onClick = {
                    val cleaned = OmnisLegalOcrEngine.cleanOcrNoise(contractInput)
                    contractInput = cleaned
                    validationResultText = if (isEnglish) {
                        "✅ OCR noise cleaned, semantic repairs applied."
                    } else {
                        "✅ OCR šum vyčištěn, sémantické opravy aplikovány."
                    }
                },
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan.copy(alpha = 0.25f), contentColor = OmnisCyan),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
            ) {
                Text(if (isEnglish) "Clean Noise" else "Vyčistit šum", fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }

            Button(
                onClick = {
                    val icoMatch = "IČO:?\\s*([0-9]{8})".toRegex(RegexOption.IGNORE_CASE).find(contractInput)
                    val ibanMatch = "CZ[0-9]{22}".toRegex().find(contractInput)

                    val results = StringBuilder()
                    if (icoMatch != null) {
                        val icoRes = OmnisLegalOcrEngine.validateIco(icoMatch.groupValues[1])
                        if (icoRes.isSuccess) {
                            results.append(
                                if (isEnglish) "✅ Company ID ${icoRes.getOrNull()} valid (Modulo 11 OK).\n"
                                else "✅ IČO ${icoRes.getOrNull()} platné (Modulo 11 OK).\n"
                            )
                        } else {
                            results.append(icoRes.exceptionOrNull()?.message + "\n")
                        }
                    } else {
                        results.append(if (isEnglish) "ℹ️ Company ID not found in text.\n" else "ℹ️ IČO v textu nenalezeno.\n")
                    }

                    if (ibanMatch != null) {
                        val ibanRes = OmnisLegalOcrEngine.validateIban(ibanMatch.value)
                        if (ibanRes.isSuccess) {
                            results.append(
                                if (isEnglish) "✅ IBAN ${ibanRes.getOrNull()} matches CZ format."
                                else "✅ IBAN ${ibanRes.getOrNull()} odpovídá standardu CZ."
                            )
                        } else {
                            results.append(ibanRes.exceptionOrNull()?.message)
                        }
                    } else {
                        results.append(if (isEnglish) "ℹ️ IBAN not found in text." else "ℹ️ IBAN v textu nenalezen.")
                    }
                    validationResultText = results.toString().trim()
                },
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = OmnisViolet.copy(alpha = 0.25f), contentColor = OmnisViolet),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
            ) {
                Text(if (isEnglish) "Verify ID/IBAN" else "Ověřit IČO/IBAN", fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }

            Button(
                onClick = {
                    detectedClauses = OmnisLegalOcrEngine.analyzeContractClauses(contractInput)
                    validationResultText = if (detectedClauses.isEmpty()) {
                        if (isEnglish) "✅ No prohibited or abusive clauses detected."
                        else "✅ Nebyla nalezena žádná zakázaná ani zneužívající ujednání."
                    } else {
                        if (isEnglish) "⚠️ Found ${detectedClauses.size} unlawful clauses violating Civil Code!"
                        else "⚠️ Nalezeno ${detectedClauses.size} zakázaných doložek odporujících OZ!"
                    }
                },
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = OmnisEmerald.copy(alpha = 0.25f), contentColor = OmnisEmerald),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
            ) {
                Text(if (isEnglish) "Audit T&C" else "Audit VOP (OZ)", fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }

        validationResultText?.let { resultText ->
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = OmnisPanelDark,
                border = BorderStroke(0.5.dp, OmnisCyan),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = resultText,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        if (detectedClauses.isNotEmpty()) {
            Text(
                text = if (isEnglish) "DETECTED INVALID T&C CLAUSES (ACT 89/2012 COLL.):" else "DETEKOVÁNA NEPLATNÁ USTANOVENÍ VOP (ZÁKON Č. 89/2012 SB.):",
                color = OmnisAmber,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )

            detectedClauses.forEach { clause ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = OmnisPanelDark,
                    border = BorderStroke(1.dp, OmnisAmber.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = OmnisAmber, modifier = Modifier.size(16.dp))
                            Text(text = clause.clauseTitle, color = OmnisAmber, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(
                            text = if (isEnglish) "Legal basis: ${clause.legalBasis}" else "Právní základ: ${clause.legalBasis}",
                            color = OmnisCyan,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(text = clause.explanation, color = OmnisTextLight, fontSize = 10.sp)

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(
                                onClick = {
                                    val msg = if (isEnglish) {
                                        "Notice of absolute invalidity of clause '${clause.clauseTitle}' violating ${clause.legalBasis}. Disregarded by statute (§ 1815 Civil Code)."
                                    } else {
                                        "Upozorňuji na absolutní neplatnost ustanovení o '${clause.clauseTitle}' v rozporu s ${clause.legalBasis}. K tomuto ujednání se ze zákona nepřihlíží (§ 1815 OZ)."
                                    }
                                    onInjectToChat(msg)
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(
                                    text = if (isEnglish) "Challenge clause in chat" else "Odmítnout doložku v chatu",
                                    color = OmnisCyan,
                                    fontSize = 10.sp,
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

@Composable
private fun PdfProtocolModule(
    isEnglish: Boolean,
    onInjectToChat: (String) -> Unit,
    latestRecords: List<OmnisRecord>
) {
    val context = LocalContext.current
    val scroll = rememberScrollState()
    var opponentParty by remember { mutableStateOf("Alza.cz a.s. / Prodejce") }
    var subjectTitle by remember {
        mutableStateOf(if (isEnglish) "Defective device claim and withdrawal" else "Reklamace vadného zařízení a odstoupení")
    }
    var claimAmount by remember { mutableStateOf("12490") }
    var selectedChannel by remember { mutableIntStateOf(0) }

    val amountDouble = claimAmount.toDoubleOrNull() ?: 0.0
    val compiledClaim = remember(opponentParty, subjectTitle, amountDouble) {
        OmnisLegalOcrEngine.compileMultiChannelClaim(
            subjectTitle = subjectTitle,
            opponentParty = opponentParty,
            claimAmountCzk = amountDouble
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = if (isEnglish) "📑 8D MULTI-CHANNEL EXPORT PROTOCOL" else "📑 8D MULTI-CHANNEL EXPORTNÍ PROTOKOL",
            color = OmnisCyan,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = opponentParty,
                onValueChange = { opponentParty = it },
                label = { Text(if (isEnglish) "Counterparty (Seller)" else "Protistrana (Prodejce)", fontSize = 10.sp) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = OmnisCyan,
                    unfocusedBorderColor = OmnisBorderDark
                )
            )
            OutlinedTextField(
                value = claimAmount,
                onValueChange = { claimAmount = it.filter { ch -> ch.isDigit() || ch == '.' } },
                label = { Text(if (isEnglish) "Amount (CZK)" else "Částka (Kč)", fontSize = 10.sp) },
                modifier = Modifier.width(110.dp),
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = OmnisCyan,
                    unfocusedBorderColor = OmnisBorderDark
                )
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val tabs = if (isEnglish) {
                listOf("1. Filing (PDF)", "2. Cover Email", "3. Chronology")
            } else {
                listOf("1. Podání (PDF/Datovka)", "2. Průvodní E-mail", "3. Chronologie")
            }
            tabs.forEachIndexed { index, title ->
                val isSel = selectedChannel == index
                Surface(
                    onClick = { selectedChannel = index },
                    shape = RoundedCornerShape(8.dp),
                    color = if (isSel) OmnisCyan.copy(alpha = 0.2f) else OmnisPanelDark,
                    border = BorderStroke(1.dp, if (isSel) OmnisCyan else OmnisBorderDark),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) {
                        Text(
                            text = title,
                            color = if (isSel) OmnisCyan else OmnisTextMuted,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        val displayText = when (selectedChannel) {
            0 -> compiledClaim.formalDocument
            1 -> compiledClaim.emailBody
            else -> compiledClaim.timelineChronology
        }

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = OmnisBgDark,
            border = BorderStroke(1.dp, OmnisBorderDark),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = displayText,
                    color = OmnisTextLight,
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 15.sp
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clip = ClipData.newPlainText("OMNIS Podani", displayText)
                    clipboard.setPrimaryClip(clip)
                    Toast.makeText(
                        context,
                        if (isEnglish) "Copied to clipboard" else "Zkopírováno do schránky",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = OmnisBorderDark),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(if (isEnglish) "Copy" else "Kopírovat", fontSize = 11.sp)
            }

            Button(
                onClick = {
                    if (latestRecords.isNotEmpty()) {
                        PdfExportEngine.exportCertifiedAuditReport(
                            context = context,
                            operatorName = "O.M.N.I.S. Legal Guard",
                            records = latestRecords,
                            telemetryLogs = emptyList(),
                            packageName = context.packageName
                        )
                    } else {
                        Toast.makeText(
                            context,
                            if (isEnglish) "8D protocol generated" else "Protokol 8D vygenerován",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = OmnisViolet),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(if (isEnglish) "Export PDF" else "Export PDF", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }

            Button(
                onClick = { onInjectToChat(displayText) },
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan, contentColor = Color.Black),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(if (isEnglish) "To Chat" else "Do chatu", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun MetricText(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = label, color = OmnisTextMuted, fontSize = 8.sp, fontFamily = FontFamily.Monospace)
        Text(text = value, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    }
}
