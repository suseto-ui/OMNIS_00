package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.defense.PromptGatewayResult
import com.example.ui.theme.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PromptGatewayReviewModal(
    reviewState: PromptGatewayResult,
    onConfirmed: (String) -> Unit,
    onBypassWithOriginal: () -> Unit,
    onDismiss: () -> Unit
) {
    val initialPrompt = if (reviewState.suggestedPrompt.isNotBlank()) {
        reviewState.suggestedPrompt
    } else {
        reviewState.originalPrompt
    }
    var editedPrompt by remember(reviewState) { mutableStateOf(initialPrompt) }
    var isSourceEditMode by remember(reviewState) { mutableStateOf(false) }
    var targetEnvInput by remember(reviewState) { mutableStateOf("") }
    var dataLayerInput by remember(reviewState) { mutableStateOf("") }
    var extraConstraintsInput by remember(reviewState) { mutableStateOf("") }

    val effectivePrompt = remember(editedPrompt, targetEnvInput, dataLayerInput, extraConstraintsInput) {
        var resolved = editedPrompt
        if (targetEnvInput.isNotBlank()) {
            resolved = resolved.replace("[DOPLŇTE: např. Android Jetpack Compose / Python Backend]", targetEnvInput.trim())
            resolved = resolved.replace("[DOPLŇTE]", targetEnvInput.trim())
        }
        if (dataLayerInput.isNotBlank()) {
            resolved = resolved.replace("[DOPLŇTE: PostgreSQL / Room / API Endpoint]", dataLayerInput.trim())
        }
        if (extraConstraintsInput.isNotBlank()) {
            resolved = "$resolved\n• Upřesněná omezení operátora: ${extraConstraintsInput.trim()}"
        }
        resolved
    }

    val confidencePercent = (reviewState.confidenceScore * 100).toInt()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.90f)
                .navigationBarsPadding()
                .imePadding()
                .testTag("prompt_gateway_modal"),
            shape = RoundedCornerShape(16.dp),
            color = OmnisPanelDark,
            border = BorderStroke(1.dp, OmnisAmber.copy(alpha = 0.8f))
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Pevně ukotvená horní hlavička se zavřením ×
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(OmnisAmber.copy(alpha = 0.2f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.AutoFixHigh,
                            contentDescription = null,
                            tint = OmnisAmber,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "SÉMANTICKÁ BRÁNA",
                            color = OmnisAmber,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Řízená optimalizace vstupu (prevence GIGO)",
                            color = OmnisTextMuted,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = OmnisAmber.copy(alpha = 0.15f),
                        border = BorderStroke(1.dp, OmnisAmber.copy(alpha = 0.5f))
                    ) {
                        Text(
                            text = "Jistota vstupu: $confidencePercent %",
                            color = OmnisAmber,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("prompt_gateway_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Zavřít sémantickou bránu",
                            tint = OmnisTextMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                HorizontalDivider(color = OmnisBorderDark)

                // Posuvný střední obsah
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Diagnostika vstupní neurčitosti a oddělení detekované vs navržené domény
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = OmnisBgDark,
                        border = BorderStroke(1.dp, OmnisBorderDark),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Default.Info, contentDescription = null, tint = OmnisCyan, modifier = Modifier.size(14.dp))
                                Text(
                                    text = "Diagnostika vstupní neurčitosti",
                                    color = OmnisCyan,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Text(
                                text = reviewState.evaluationMessage,
                                color = Color.White,
                                fontSize = 11.sp,
                                lineHeight = 15.sp
                            )
                            val detectedText = reviewState.detectedDomain?.takeIf { it.isNotBlank() }
                                ?: "Neurčena v zadání (vyžaduje upřesnění)"
                            Text(
                                text = "Detekovaná doména: $detectedText",
                                color = if (reviewState.detectedDomain != null) OmnisEmerald else OmnisAmber,
                                fontSize = 10.5.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            if (!reviewState.suggestedDomain.isNullOrBlank()) {
                                Text(
                                    text = "Navržená doména (návrh): ${reviewState.suggestedDomain}",
                                    color = OmnisCyan,
                                    fontSize = 10.5.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            if (reviewState.identifiedGaps.isNotEmpty()) {
                                reviewState.identifiedGaps.forEach { gap ->
                                    Text(
                                        text = "• $gap",
                                        color = OmnisAmber.copy(alpha = 0.9f),
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                        }
                    }

                    // Strukturovaná editovatelná pole místo neinteraktivních hranatých závorek [DOPLŇTE ...]
                    if (initialPrompt.contains("[DOPLŇTE")) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = OmnisBgDark,
                            border = BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.35f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Doplnění chybějících parametrů",
                                    color = OmnisCyan,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                OutlinedTextField(
                                    value = targetEnvInput,
                                    onValueChange = { targetEnvInput = it },
                                    label = { Text("Cílové prostředí / platforma", fontSize = 10.sp) },
                                    placeholder = { Text("např. Android Compose M3 / FastAPI", fontSize = 10.sp) },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("prompt_gateway_env_input"),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedTextColor = Color.White,
                                        unfocusedTextColor = Color.White,
                                        focusedBorderColor = OmnisCyan,
                                        unfocusedBorderColor = OmnisBorderDark
                                    )
                                )
                                OutlinedTextField(
                                    value = dataLayerInput,
                                    onValueChange = { dataLayerInput = it },
                                    label = { Text("Datová vrstva / endpoint", fontSize = 10.sp) },
                                    placeholder = { Text("např. PostgreSQL 17 / Room v19", fontSize = 10.sp) },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("prompt_gateway_data_input"),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedTextColor = Color.White,
                                        unfocusedTextColor = Color.White,
                                        focusedBorderColor = OmnisCyan,
                                        unfocusedBorderColor = OmnisBorderDark
                                    )
                                )
                                OutlinedTextField(
                                    value = extraConstraintsInput,
                                    onValueChange = { extraConstraintsInput = it },
                                    label = { Text("Dodatečná omezení (volitelné)", fontSize = 10.sp) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedTextColor = Color.White,
                                        unfocusedTextColor = Color.White,
                                        focusedBorderColor = OmnisCyan,
                                        unfocusedBorderColor = OmnisBorderDark
                                    )
                                )
                            }
                        }
                    }

                    // Přepínač Náhled / Zdroj
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isSourceEditMode) "Zdrojový text promptu" else "Formátovaný náhled promptu",
                            color = OmnisTextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = !isSourceEditMode,
                                onClick = { isSourceEditMode = false },
                                label = { Text("Náhled", fontSize = 10.5.sp, maxLines = 1, softWrap = false) },
                                leadingIcon = {
                                    Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(14.dp))
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("prompt_gateway_preview_tab")
                            )
                            FilterChip(
                                selected = isSourceEditMode,
                                onClick = { isSourceEditMode = true },
                                label = { Text("Zdroj", fontSize = 10.5.sp, maxLines = 1, softWrap = false) },
                                leadingIcon = {
                                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("prompt_gateway_source_tab")
                            )
                        }
                    }

                    if (isSourceEditMode) {
                        OutlinedTextField(
                            value = editedPrompt,
                            onValueChange = { editedPrompt = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 180.dp, max = 340.dp)
                                .testTag("prompt_gateway_edit_field"),
                            textStyle = androidx.compose.ui.text.TextStyle(
                                color = Color.White,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            ),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = OmnisBgDark,
                                unfocusedContainerColor = OmnisBgDark,
                                focusedBorderColor = OmnisCyan,
                                unfocusedBorderColor = OmnisBorderDark
                            )
                        )
                    } else {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = OmnisBgDark,
                            border = BorderStroke(1.dp, OmnisBorderDark),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("prompt_gateway_rendered_preview")
                        ) {
                            RenderedPromptPreview(
                                markdown = effectivePrompt,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }

                HorizontalDivider(color = OmnisBorderDark)

                // Pevně ukotvená spodní akční lišta nad navigační lištou / klávesnicí
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(OmnisPanelDark)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { onConfirmed(effectivePrompt) },
                        colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan, contentColor = Color.Black),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("prompt_gateway_confirm_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = null,
                            tint = Color.Black,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Potvrdit a odeslat",
                            color = Color.Black,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = { isSourceEditMode = !isSourceEditMode },
                            border = BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.5f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("prompt_gateway_edit_toggle_button")
                        ) {
                            Text(
                                text = if (isSourceEditMode) "Náhled" else "Upravit",
                                color = OmnisCyan,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        OutlinedButton(
                            onClick = onBypassWithOriginal,
                            border = BorderStroke(1.dp, OmnisBorderDark),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("prompt_gateway_bypass_button")
                        ) {
                            Text(
                                text = "Původní",
                                color = OmnisTextMuted,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        TextButton(
                            onClick = onDismiss,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("prompt_gateway_cancel_button")
                        ) {
                            Text(
                                text = "Zrušit",
                                color = OmnisTextMuted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderedPromptPreview(
    markdown: String,
    modifier: Modifier = Modifier
) {
    val lines = remember(markdown) { markdown.lines() }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        lines.forEach { rawLine ->
            val trimmed = rawLine.trim()
            when {
                trimmed.isEmpty() -> Spacer(modifier = Modifier.height(2.dp))
                trimmed.startsWith("#### ") || trimmed.startsWith("### ") || trimmed.startsWith("## ") -> {
                    val headingText = trimmed.trimStart('#').trim()
                    Text(
                        text = stripInlineBoldMarkers(headingText),
                        color = OmnisCyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 16.sp
                    )
                }
                trimmed.startsWith("- ") || trimmed.startsWith("• ") -> {
                    val itemBody = trimmed.drop(2).trim()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(text = "•", color = OmnisAmber, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        BoldFormattedText(
                            text = itemBody,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                else -> BoldFormattedText(text = trimmed)
            }
        }
    }
}

@Composable
private fun BoldFormattedText(
    text: String,
    modifier: Modifier = Modifier
) {
    val annotated = remember(text) {
        buildAnnotatedString {
            var idx = 0
            while (idx < text.length) {
                val start = text.indexOf("**", idx)
                if (start < 0) {
                    append(text.substring(idx))
                    break
                }
                if (start > idx) {
                    append(text.substring(idx, start))
                }
                val end = text.indexOf("**", start + 2)
                if (end < 0) {
                    append(text.substring(start + 2))
                    break
                }
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = Color.White)) {
                    append(text.substring(start + 2, end))
                }
                idx = end + 2
            }
        }
    }
    Text(
        text = annotated,
        color = OmnisTextLight,
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
        modifier = modifier
    )
}

private fun stripInlineBoldMarkers(text: String): String = text.replace("**", "")

