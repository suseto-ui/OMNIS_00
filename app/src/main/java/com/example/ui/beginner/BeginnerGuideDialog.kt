package com.example.ui.beginner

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
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.*

data class BeginnerGuideStep(
    val stepNumber: Int,
    val titleCs: String,
    val titleEn: String,
    val descriptionCs: String,
    val descriptionEn: String,
    val tipCs: String,
    val tipEn: String,
    val icon: ImageVector,
    val color: Color
)

private val guideSteps = listOf(
    BeginnerGuideStep(
        stepNumber = 1,
        titleCs = "1. Jak se jednoduše zeptat rádce",
        titleEn = "1. How to easily ask the assistant",
        descriptionCs = "Zeptejte se úplně běžnou lidskou řečí, diktujte hlasem nebo přiložte dokument či fotku. Ochranný štít Gatekeeper G1–G6 automaticky ohlídá bezpečnost vašeho zadání.",
        descriptionEn = "Ask in plain language, use voice input, or attach a document or photo. The Gatekeeper G1–G6 shield automatically keeps your request safe.",
        tipCs = "Tip: Vyzkoušejte: 'Chci změnit zaměstnání, na co si dát pozor a jaká jsou rizika?'",
        tipEn = "Tip: Try asking: 'I want to change jobs, what risks and benefits should I consider?'",
        icon = Icons.AutoMirrored.Filled.Chat,
        color = OmnisCyan
    ),
    BeginnerGuideStep(
        stepNumber = 2,
        titleCs = "2. Srozumitelné a ověřené odpovědi",
        titleEn = "2. Clear and verified answers",
        descriptionCs = "V režimu pro začátečníky rádce nepoužívá složité vzorce ani žargon. Pracuje bezpečně online přes serverovou bránu a při přetížení spustí ochranný jistič s automatickým opakováním.",
        descriptionEn = "In Beginner mode, the assistant avoids heavy formulas and jargon. It runs strictly online through the secure server gateway and uses Circuit Breaker protection with automatic retry when busy.",
        tipCs = "Tip: Barevné štítky vám ukáží dotčené oblasti a v záložce Debata můžete porovnat pohledy více specialistů.",
        tipEn = "Tip: Colored badges show affected areas, and the Debate tab lets you compare multiple specialist perspectives.",
        icon = Icons.Default.Psychology,
        color = OmnisEmerald
    ),
    BeginnerGuideStep(
        stepNumber = 3,
        titleCs = "3. Záznam a sledování vašich cílů",
        titleEn = "3. Recording and tracking your goals",
        descriptionCs = "V části 'Moje cíle' si snadno zapíšete, čeho chcete dosáhnout. Vaše konverzace i cíle se synchronizují s účtem na serveru PostgreSQL 17 a jsou šifrovány i v paměti telefonu.",
        descriptionEn = "In 'My Goals', easily track what you want to achieve. Your conversations and goals sync with your PostgreSQL 17 backend account and remain encrypted in local cache.",
        tipCs = "Tip: V 'Jednoduchém přehledu' máte všechny rozdělané úkoly, uložené artefakty i poslední shrnutí pohromadě.",
        tipEn = "Tip: In 'Quick Overview', all your active tasks, saved artifacts, and latest insights stay in one place.",
        icon = Icons.Default.Flag,
        color = Color(0xFF8B5CF6)
    )
)

/**
 * Uživatelsky přívětivý průvodce krok za krokem pro začínající uživatele.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BeginnerGuideDialog(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    var currentStepIndex by remember { mutableIntStateOf(0) }
    val step = guideSteps[currentStepIndex]

    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = OmnisPanelDark),
            border = androidx.compose.foundation.BorderStroke(1.dp, step.color.copy(alpha = 0.6f)),
            modifier = modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(12.dp)
                .testTag("beginner_guide_dialog")
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (currentLang == AppLanguage.EN) {
                            "STEP ${currentStepIndex + 1} OF ${guideSteps.size}"
                        } else {
                            "KROK ${currentStepIndex + 1} Z ${guideSteps.size}"
                        },
                        color = step.color,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("beginner_guide_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = if (currentLang == AppLanguage.EN) "Close guide" else "Zavřít průvodce",
                            tint = OmnisTextLight,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                // Ikona kroku
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(step.color.copy(alpha = 0.18f))
                        .border(1.5.dp, step.color, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = step.icon,
                        contentDescription = null,
                        tint = step.color,
                        modifier = Modifier.size(28.dp)
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Titulek
                Text(
                    text = if (currentLang == AppLanguage.EN) step.titleEn else step.titleCs,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Popis
                Text(
                    text = if (currentLang == AppLanguage.EN) step.descriptionEn else step.descriptionCs,
                    color = OmnisTextLight,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Tip Box
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = OmnisBgDark,
                    border = androidx.compose.foundation.BorderStroke(0.5.dp, step.color.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lightbulb,
                            contentDescription = null,
                            tint = Color(0xFFF59E0B),
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (currentLang == AppLanguage.EN) step.tipEn else step.tipCs,
                            color = Color(0xFFF3F4F6),
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Klikací indikátor teček (48.dp touch target)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    guideSteps.forEachIndexed { idx, s ->
                        val isCurrent = idx == currentStepIndex
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(CircleShape)
                                .clickable { currentStepIndex = idx }
                                .padding(horizontal = 6.dp, vertical = 6.dp)
                                .testTag("beginner_guide_step_dot_$idx"),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(if (isCurrent) 12.dp else 8.dp)
                                    .clip(CircleShape)
                                    .background(if (isCurrent) s.color else OmnisBorderDark)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Tlačítka navigace (FlowRow + 48.dp výška)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (currentStepIndex > 0) {
                        OutlinedButton(
                            onClick = { currentStepIndex-- },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("beginner_guide_back_button"),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = OmnisTextLight),
                            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(if (currentLang == AppLanguage.EN) "Back" else "Zpět", fontSize = 11.sp)
                        }
                    } else {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("beginner_guide_skip_button")
                        ) {
                            Text(if (currentLang == AppLanguage.EN) "Skip" else "Přeskočit", color = OmnisTextMuted, fontSize = 11.sp)
                        }
                    }

                    if (currentStepIndex < guideSteps.size - 1) {
                        Button(
                            onClick = { currentStepIndex++ },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("beginner_guide_next_button"),
                            colors = ButtonDefaults.buttonColors(containerColor = step.color, contentColor = Color.Black),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(if (currentLang == AppLanguage.EN) "Next" else "Další", fontWeight = FontWeight.Bold, fontSize = 11.sp)
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(14.dp))
                        }
                    } else {
                        Button(
                            onClick = onDismiss,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("beginner_guide_finish_button"),
                            colors = ButtonDefaults.buttonColors(containerColor = OmnisEmerald, contentColor = Color.Black),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(if (currentLang == AppLanguage.EN) "Got it! Start" else "Rozumím, začít!", fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

