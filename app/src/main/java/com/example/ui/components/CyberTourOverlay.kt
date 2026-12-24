package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ElectricBolt
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Terminal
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.*

data class TourStep(
    val stepIndex: Int,
    val title: String,
    val tag: String,
    val description: String,
    val technicalNote: String,
    val iconEmoji: String
)

private val KYBER_TOUR_STEPS = listOf(
    TourStep(
        stepIndex = 1,
        title = "Gatekeeper G1–G6 & Dual-Gate",
        tag = "PRE-FLIGHT & POST-GEN SHIELD",
        description = "Sekvenční vrstva G1–G6 sanitizuje dotaz, maskuje PII a hlídá NaN či nulové vektory ještě před vstupem do Matice dopadů. Stejná 6-bránová kontrola ověřuje i vygenerovanou odpověď modelu.",
        technicalNote = "GatekeeperChainException • Dual-Gate G1–G6 • Shannon S < 2.08",
        iconEmoji = "⚡"
    ),
    TourStep(
        stepIndex = 2,
        title = "4-Agentní Oponentní Dialektika",
        tag = "DIALECTIC ENGINE & DEBATE",
        description = "Architekt, Skeptik, Regulátor a Inženýr vedou strukturovanou oponentní debatu s kaskádovým stresovým testováním. Výsledkem je oponované a deterministické rozhodnutí.",
        technicalNote = "Kauzální smyčky • Stresové testování Černých labutí • Q_omnis",
        iconEmoji = "⚖️"
    ),
    TourStep(
        stepIndex = 3,
        title = "8D Tenzorová Matice & Octagon",
        tag = "AKGE-8D INFERENCE",
        description = "Multidimenzionální vizualizace 8 ortogonálních os: SYS (Topologie), ECON (Zdroje), PSYCH (Kognitivní zátěž), ECO (Entropie), LAW (Pravidla), SEC (Odolnost), PHYS (Exekuční realita) a SOC (Aktéři).",
        technicalNote = "28-párový korelační tenzor • L2 64D normalizace • Radarový visualizer",
        iconEmoji = "🔮"
    ),
    TourStep(
        stepIndex = 4,
        title = "Kauzální Simulátor do(X)",
        tag = "PEARL CAUSAL ENGINE",
        description = "Modelování systémových dopadů v reálném čase. Operátorem do(X) simulujete intervence v CSR grafu, izolujete přetížené uzly nad perkolačním prahem a sledujete dopad na celý systém.",
        technicalNote = "CSR graf • Judea Pearl P(Y | do(X=x)) • Perkolace p_c >= 0.38",
        iconEmoji = "🌐"
    ),
    TourStep(
        stepIndex = 5,
        title = "Auditní řetězec a odolnost",
        tag = "ZK LEDGER & CIRCUIT BREAKER",
        description = "Každá brána G1–G6 i operace zapisují neměnný auditní otisk. Při HTTP 429 nebo výpadku API přebírá provoz adaptivní Circuit Breaker s řízeným cooldownem a bezpečným záložním režimem.",
        technicalNote = "HMAC-SHA256 Hash-Chain • Room v19 SQLCipher • Retry-After [5–86 400 s]",
        iconEmoji = "🛡️"
    )
)

/**
 * Interaktivní celoobrazovkový průvodce (Cybernetic Tour Overlay).
 * Automaticky nabízí novým uživatelům seznámení se systémem O.M.N.I.S.,
 * s možností kdykoliv průvodce přeskočit nebo přepínat mezi kroky.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CyberTourOverlay(
    isVisible: Boolean,
    onDismissTour: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!isVisible) return

    BackHandler(enabled = true) {
        onDismissTour()
    }

    var currentStep by remember { mutableIntStateOf(0) }
    val step = KYBER_TOUR_STEPS[currentStep]

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.88f))
            .clickable(enabled = false) { /* zamezení prokliku na spodní vrstvu */ }
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(20.dp)
            .testTag("cyber_tour_overlay"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .wrapContentHeight(),
            shape = RoundedCornerShape(16.dp),
            color = OmnisPanelDark,
            border = androidx.compose.foundation.BorderStroke(1.5.dp, OmnisCyan)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                // Horní lišta s tlačítkem zavřít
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
                        Surface(
                            modifier = Modifier.size(34.dp),
                            shape = CircleShape,
                            color = OmnisCyan.copy(alpha = 0.2f),
                            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisCyan)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(step.iconEmoji, fontSize = 16.sp)
                            }
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "PRŮVODCE SYSTÉMEM [${currentStep + 1}/${KYBER_TOUR_STEPS.size}]",
                                color = OmnisCyan,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Black,
                                fontFamily = FontFamily.Monospace,
                                letterSpacing = 1.sp
                            )
                            Text(
                                text = step.tag,
                                color = OmnisMagenta,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }

                    IconButton(
                        onClick = onDismissTour,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("cyber_tour_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Zavřít průvodce",
                            tint = OmnisTextLight,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Nadpis kroku
                Text(
                    text = step.title,
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Popis
                Text(
                    text = step.description,
                    color = OmnisTextLight,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    fontFamily = FontFamily.Default
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Technická poznámka (KYBER-AI nota)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    color = Color.Black.copy(alpha = 0.5f),
                    border = androidx.compose.foundation.BorderStroke(0.8.dp, OmnisBorderDark)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Terminal,
                            contentDescription = null,
                            tint = OmnisEmerald,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = step.technicalNote,
                            color = OmnisEmerald,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Klikací indikátory kroků (48.dp touch target na každou tečku)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalArrangement = Arrangement.Center
                ) {
                    KYBER_TOUR_STEPS.indices.forEach { index ->
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(CircleShape)
                                .clickable { currentStep = index }
                                .padding(horizontal = 6.dp, vertical = 8.dp)
                                .testTag("cyber_tour_step_dot_$index"),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(if (index == currentStep) 22.dp else 8.dp, 8.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(
                                        if (index == currentStep) OmnisCyan else OmnisBorderDark
                                    )
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Akční tlačítka s FlowRow a tlačítkem Zpět
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(
                        onClick = onDismissTour,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("cyber_tour_skip_button"),
                        colors = ButtonDefaults.textButtonColors(contentColor = OmnisTextMuted)
                    ) {
                        Text("PŘESKOČIT", fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }

                    if (currentStep > 0) {
                        OutlinedButton(
                            onClick = { currentStep-- },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("cyber_tour_back_button"),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = OmnisTextLight),
                            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("ZPĚT", fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        }
                    }

                    Button(
                        onClick = {
                            if (currentStep < KYBER_TOUR_STEPS.size - 1) {
                                currentStep++
                            } else {
                                onDismissTour()
                            }
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("cyber_tour_next_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = OmnisCyan,
                            contentColor = Color.Black
                        ),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = if (currentStep < KYBER_TOUR_STEPS.size - 1) "DALŠÍ >>" else "AKTIVOVAT JÁDRO",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Black,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
    }
}

