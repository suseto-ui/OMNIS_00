package com.example

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.OmnisRecord
import com.example.data.OmnisSemanticRecord
import com.example.data.SemanticAnchor
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.*

fun mapOmnisRecordsToSemanticRecords(
    records: List<OmnisRecord>,
    weightOverrides: Map<Pair<Long, String>, Float> = emptyMap(),
    isEnglish: Boolean = false
): List<OmnisSemanticRecord> {
    val domainGroup = if (isEnglish) "AKGE-8D Tensor Dimensions" else "AKGE-8D Tenzorové Dimenze"
    return records.map { rec ->
        val anchors = if (rec.role == "assistant") {
            mapOf(
                domainGroup to listOf(
                    SemanticAnchor("SYS", weightOverrides[rec.id to "SYS"] ?: rec.valSys),
                    SemanticAnchor("ECON", weightOverrides[rec.id to "ECON"] ?: rec.valEcon),
                    SemanticAnchor("PSYCH", weightOverrides[rec.id to "PSYCH"] ?: rec.valPsych),
                    SemanticAnchor("ECO", weightOverrides[rec.id to "ECO"] ?: rec.valEco),
                    SemanticAnchor("LAW", weightOverrides[rec.id to "LAW"] ?: rec.valLaw),
                    SemanticAnchor("SEC", weightOverrides[rec.id to "SEC"] ?: rec.valSec),
                    SemanticAnchor("PHYS", weightOverrides[rec.id to "PHYS"] ?: rec.valPhys),
                    SemanticAnchor("SOC", weightOverrides[rec.id to "SOC"] ?: rec.valSoc)
                )
            )
        } else {
            emptyMap()
        }
        OmnisSemanticRecord(
            id = rec.id,
            role = rec.role,
            content = rec.content,
            anchors = anchors,
            timestamp = rec.timestamp
        )
    }
}

@Composable
fun TestSemanticChatView(
    records: List<OmnisSemanticRecord>,
    isLoading: Boolean,
    inputQuery: String,
    onQueryChange: (String) -> Unit,
    onSend: () -> Unit,
    onWeightChange: (Long, String, String, Float) -> Unit,
    onReSynthesize: (Long, String) -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("test_semantic_chat_view")
    ) {
        if (records.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isEnglish) {
                        "No semantic records in active thread yet. Submit a prompt below to inspect and tune 8D anchors."
                    } else {
                        "V aktivním vlákně zatím nejsou žádné sémantické záznamy. Odešlete dotaz níže pro ladění 8D kotev."
                    },
                    color = OmnisTextMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                items(records, key = { "${it.id}_${it.timestamp}" }) { record ->
                    TestSemanticRecordItem(
                        record = record,
                        isEnglish = isEnglish,
                        onWeightChange = onWeightChange,
                        onReSynthesize = onReSynthesize
                    )
                }
            }
        }

        // Input
        Surface(
            color = OmnisPanelDark,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = inputQuery,
                    onValueChange = onQueryChange,
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { isFocused = it.isFocused }
                        .testTag("test_semantic_input"),
                    placeholder = if (!isFocused) {
                        {
                            Text(
                                text = if (isEnglish) {
                                    "Enter prompt: [Cognitive Domain] + [Action] + [Criterion]..."
                                } else {
                                    "Zadejte prompt: [Kognitivní doména] + [Akce] + [Kritérium]..."
                                },
                                color = OmnisTextMuted,
                                fontSize = 12.sp
                            )
                        }
                    } else null,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = OmnisCyan,
                        unfocusedBorderColor = OmnisBorderDark,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White
                    ),
                    shape = RoundedCornerShape(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                FloatingActionButton(
                    onClick = onSend,
                    containerColor = OmnisCyan,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .size(52.dp)
                        .testTag("test_semantic_send_btn")
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(color = Color.Black, modifier = Modifier.size(24.dp))
                    } else {
                        Icon(
                            Icons.AutoMirrored.Filled.Send,
                            contentDescription = if (isEnglish) "Send" else "Odeslat",
                            tint = Color.Black
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun TestSemanticRecordItem(
    record: OmnisSemanticRecord,
    isEnglish: Boolean = false,
    onWeightChange: (Long, String, String, Float) -> Unit,
    onReSynthesize: (Long, String) -> Unit
) {
    val isUser = record.role == "user"
    val align = if (isUser) Alignment.End else Alignment.Start
    val bgColor = if (isUser) OmnisViolet.copy(alpha = 0.15f) else OmnisPanelDark
    val borderColor = if (isUser) OmnisViolet.copy(alpha = 0.5f) else OmnisBorderDark

    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = align) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = bgColor,
            border = androidx.compose.foundation.BorderStroke(1.dp, borderColor),
            modifier = Modifier.widthIn(max = 360.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                if (isUser) {
                    Text(
                        text = record.content,
                        color = Color.White,
                        fontSize = 14.sp,
                        lineHeight = 20.sp
                    )
                } else {
                    com.example.ui.OmnisMarkdownText(
                        text = record.content,
                        color = Color.White
                    )
                }

                if (!isUser && record.anchors.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = if (isEnglish) "SEMANTIC ANCHORS (TEST)" else "SÉMANTICKÉ KOTVY (TEST)",
                        color = OmnisCyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )

                    record.anchors.forEach { (domain, anchors) ->
                        Text(
                            text = domain.uppercase(),
                            color = Color.White,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                        )
                        anchors.forEach { anchor ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(anchor.word, color = OmnisTextMuted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                                Slider(
                                    value = anchor.weight.coerceIn(0f, 1f),
                                    onValueChange = { onWeightChange(record.id, domain, anchor.word, it) },
                                    modifier = Modifier.weight(1.5f),
                                    colors = SliderDefaults.colors(thumbColor = OmnisCyan, activeTrackColor = OmnisCyan)
                                )
                                Text(
                                    text = "${(anchor.weight * 100).toInt()}%",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    modifier = Modifier.width(36.dp)
                                )
                            }
                        }

                        Button(
                            onClick = { onReSynthesize(record.id, domain) },
                            colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .padding(top = 8.dp)
                                .testTag("test_semantic_resynth_btn")
                        ) {
                            Text(
                                text = if (isEnglish) "RE-SYNTHESIZE CONTEXT" else "RE-SYNTÉZA KONTEXTU",
                                color = Color.Black,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}
