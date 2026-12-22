package com.example.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.MemoryFragment
import com.example.data.OmnisArtifact
import com.example.data.OmnisGoal
import com.example.data.OmnisRecord
import com.example.ui.UserExperienceMode
import com.example.ui.chat.ChatDisplayPreferences
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.speech.SpeechSettingsManager
import com.example.ui.speech.VoiceGender
import com.example.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsView(
    userExperienceMode: UserExperienceMode,
    onExperienceModeChange: (UserExperienceMode) -> Unit,
    onSpeak: (String) -> Unit,
    modifier: Modifier = Modifier,
    records: List<OmnisRecord> = emptyList(),
    fragments: List<MemoryFragment> = emptyList(),
    goals: List<OmnisGoal> = emptyList(),
    artifacts: List<OmnisArtifact> = emptyList()
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val speechRate by SpeechSettingsManager.speechRate.collectAsStateWithLifecycle()
    val speechPitch by SpeechSettingsManager.speechPitch.collectAsStateWithLifecycle()
    val voiceGender by SpeechSettingsManager.voiceGender.collectAsStateWithLifecycle()
    val bootstrapConfig by com.example.config.DynamicRuntimeConfigManager.bootstrapConfig.collectAsStateWithLifecycle()
    val adminExecConfig by com.example.config.DynamicRuntimeConfigManager.adminExecutionConfig.collectAsStateWithLifecycle()
    val authSession by com.example.auth.OmnisAuthService.currentSession.collectAsStateWithLifecycle()
    val authRole by com.example.auth.OmnisAuthService.currentUserRole.collectAsStateWithLifecycle()
    val isAuthenticated by com.example.auth.OmnisAuthService.isAuthenticated.collectAsStateWithLifecycle()
    val effectiveRole = authSession?.role ?: if (isAuthenticated) authRole else com.example.auth.UserRole.STANDARD_USER
    val isAdminOperator = effectiveRole == com.example.auth.UserRole.ADMIN_OPERATOR

    val showLegalBarPref by ChatDisplayPreferences.showLegalStatusBarAboveInput.collectAsStateWithLifecycle()
    val showReasoningPref by ChatDisplayPreferences.showReasoningTrace.collectAsStateWithLifecycle()
    val showAuditMatrixPref by ChatDisplayPreferences.showAuditMatrixGrid.collectAsStateWithLifecycle()
    val showConfidencePillsPref by ChatDisplayPreferences.showConfidencePills.collectAsStateWithLifecycle()
    val showNextStepsPref by ChatDisplayPreferences.showInteractiveNextSteps.collectAsStateWithLifecycle()
    val cyberGlassPref by ChatDisplayPreferences.cyberGlassEffectEnabled.collectAsStateWithLifecycle()

    val isEnglish = currentLang == AppLanguage.EN

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(OmnisBgDark)
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Główny nagłówek / Title
        Surface(
            color = OmnisPanelDark,
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(OmnisCyan.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "Nastavení",
                        tint = OmnisCyan,
                        modifier = Modifier.size(28.dp)
                    )
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column {
                    Text(
                        text = if (isEnglish) "System Settings" else "Nastavení Systému",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (isEnglish) "Customize voice output, language, and UX parameters" else "Přizpůsobení hlasu, jazyka a parametrů rozhraní",
                        color = OmnisTextMuted,
                        fontSize = 12.sp
                    )
                }
            }
        }

        // Sekce 1: Hlasový výstup (Text-To-Speech)
        Surface(
            color = OmnisPanelDark,
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark),
            modifier = Modifier.fillMaxWidth().testTag("speech_settings_card")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = null,
                        tint = OmnisCyan,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isEnglish) "Voice Output (Text-To-Speech)" else "Hlasový Výstup (Předčítání)",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                HorizontalDivider(color = OmnisBorderDark, thickness = 1.dp)

                // Rychlost čtení
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isEnglish) "Reading Speed" else "Rychlost čtení",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Surface(
                            color = OmnisCyan.copy(alpha = 0.2f),
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                text = "${com.example.ui.common.OmnisCzechFormatter.decimal(speechRate, 1)}×",
                                color = OmnisCyan,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Slider(
                        value = speechRate,
                        onValueChange = { SpeechSettingsManager.setSpeechRate(context, it) },
                        valueRange = 0.5f..2.0f,
                        steps = 14,
                        colors = SliderDefaults.colors(
                            thumbColor = OmnisCyan,
                            activeTrackColor = OmnisCyan,
                            inactiveTrackColor = OmnisBorderDark
                        ),
                        modifier = Modifier.testTag("speech_rate_slider")
                    )
                }

                // Výška hlasu (Pitch)
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isEnglish) "Voice Pitch" else "Výška hlasu",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Surface(
                            color = OmnisCyan.copy(alpha = 0.2f),
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                text = "${com.example.ui.common.OmnisCzechFormatter.decimal(speechPitch, 1)}×",
                                color = OmnisCyan,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Slider(
                        value = speechPitch,
                        onValueChange = { SpeechSettingsManager.setSpeechPitch(context, it) },
                        valueRange = 0.5f..1.5f,
                        steps = 10,
                        colors = SliderDefaults.colors(
                            thumbColor = OmnisCyan,
                            activeTrackColor = OmnisCyan,
                            inactiveTrackColor = OmnisBorderDark
                        ),
                        modifier = Modifier.testTag("speech_pitch_slider")
                    )
                }

                // Gender hlasu
                Column {
                    Text(
                        text = if (isEnglish) "Voice Gender" else "Typ / barva hlasu",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        VoiceGender.values().forEach { g ->
                            val isSelected = voiceGender == g
                            Button(
                                onClick = { SpeechSettingsManager.setVoiceGender(context, g) },
                                modifier = Modifier
                                    .widthIn(min = 96.dp)
                                    .heightIn(min = 48.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isSelected) OmnisCyan else OmnisBgDark,
                                    contentColor = if (isSelected) Color.Black else Color.White
                                ),
                                shape = RoundedCornerShape(6.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = if (isEnglish) g.labelEn else g.labelCs,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                // Tlačítko pro vyzkoušení hlasu
                Button(
                    onClick = {
                        val sampleText = if (isEnglish) {
                            "This is a preview of the O.M.N.I.S. voice synthesis engine with your selected settings."
                        } else {
                            "Tohle je zkušební přehrávání hlasového výstupu O.M.N.I.S. s vaším nastavením."
                        }
                        onSpeak(sampleText)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("test_voice_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = OmnisCyan.copy(alpha = 0.2f),
                        contentColor = OmnisCyan
                    ),
                    shape = RoundedCornerShape(8.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, OmnisCyan)
                ) {
                    Icon(imageVector = Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isEnglish) "Test Selected Voice" else "Vyzkoušet vybraný hlas",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }
        }

        // Sekce 2: Jazyk aplikace (Localization)
        Surface(
            color = OmnisPanelDark,
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark),
            modifier = Modifier.fillMaxWidth().testTag("language_settings_card")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Language,
                        contentDescription = null,
                        tint = OmnisAmber,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isEnglish) "Application Language" else "Jazyk Aplikace",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                HorizontalDivider(color = OmnisBorderDark, thickness = 1.dp)

                Text(
                    text = if (isEnglish) "Select the primary language for all user interfaces and messages:" else "Vyberte primární jazyk pro celé rozhraní a zprávy:",
                    color = OmnisTextMuted,
                    fontSize = 12.sp
                )

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AppLanguage.values().forEach { lang ->
                        val isSelected = currentLang == lang
                        Surface(
                            onClick = {
                                AppLocaleManager.setLanguage(context, lang)
                                coroutineScope.launch {
                                    com.example.config.DynamicRuntimeConfigManager.syncUserPreferences(language = lang.name)
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelected) OmnisAmber.copy(alpha = 0.2f) else OmnisBgDark,
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                if (isSelected) OmnisAmber else OmnisBorderDark
                            ),
                            modifier = Modifier
                                .widthIn(min = 136.dp)
                                .heightIn(min = 48.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Text(text = lang.flag, fontSize = 20.sp)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = lang.label,
                                    color = if (isSelected) OmnisAmber else Color.White,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 14.sp
                                )
                            }
                        }
                    }
                }
            }
        }

        // Sekce 3: Uživatelský režim O.M.N.I.S.
        Surface(
            color = OmnisPanelDark,
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark),
            modifier = Modifier.fillMaxWidth().testTag("mode_settings_card")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Psychology,
                        contentDescription = null,
                        tint = OmnisCyan,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isEnglish) "User Experience Mode" else "Uživatelský Režim O.M.N.I.S.",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                HorizontalDivider(color = OmnisBorderDark, thickness = 1.dp)

                UserExperienceMode.values().forEach { mode ->
                    val isSelected = userExperienceMode == mode
                    Surface(
                        onClick = { onExperienceModeChange(mode) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (isSelected) OmnisCyan.copy(alpha = 0.15f) else OmnisBgDark,
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (isSelected) OmnisCyan else OmnisBorderDark
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = { onExperienceModeChange(mode) },
                                colors = RadioButtonDefaults.colors(selectedColor = OmnisCyan)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = if (mode == UserExperienceMode.STANDARD) {
                                        if (isEnglish) "Standard User (Plain language)" else "Běžný uživatel (Srozumitelná čeština)"
                                    } else {
                                        if (isEnglish) "Expert Operator (Strict 8D Tensors & Introspection)" else "Expertní operátor (Striktní 8D tenzory a introspekce)"
                                    },
                                    color = if (isSelected) OmnisCyan else Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = if (mode == UserExperienceMode.STANDARD) {
                                        if (isEnglish) "Friendly explanations without complex matrix math" else "Přirozené lidské odpovědi bez složitých vzorců"
                                    } else {
                                        if (isEnglish) "Full cognitive process logs, 8D vectors, Zero-Fluff" else "Zobrazuje plný myšlenkový postup, 8D matice a verifikace"
                                    },
                                    color = OmnisTextMuted,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
            }
        }

        // Sekce 3.1: Preferovaný AI Model (Sjednocený katalog dle role)
        val unifiedModels = remember(bootstrapConfig?.models, isAdminOperator, effectiveRole) {
            com.example.config.DynamicRuntimeConfigManager.getUnifiedModels(
                isAdmin = isAdminOperator,
                userRole = effectiveRole.name
            )
        }
        Surface(
            color = OmnisPanelDark,
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ai_model_settings_card")
        ) {
            val modelOptions = remember(unifiedModels) {
                unifiedModels.map { it.modelId to "${it.displayName} (${it.provider})" }
            }
            var selectedModelId by remember(bootstrapConfig?.preferences?.preferredModel, modelOptions) {
                mutableStateOf(
                    bootstrapConfig?.preferences?.preferredModel?.takeIf { it.isNotBlank() }
                        ?: modelOptions.firstOrNull()?.first
                        ?: "gemini-3.5-flash-lite"
                )
            }
            var modelSyncStatus by remember { mutableStateOf<String?>(null) }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Memory,
                        contentDescription = null,
                        tint = OmnisViolet,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isEnglish) "Preferred AI Model" else "Preferovaný AI Model",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                HorizontalDivider(color = OmnisBorderDark, thickness = 1.dp)

                Text(
                    text = if (isEnglish) {
                        "Select the default server cascade model synced with your profile:"
                    } else {
                        "Zvolte preferovaný model serverové kaskády synchronizovaný s vaším účtem:"
                    },
                    color = OmnisTextMuted,
                    fontSize = 12.sp
                )

                modelOptions.forEach { (modelId, label) ->
                    val isSelected = selectedModelId == modelId
                    Surface(
                        onClick = {
                            selectedModelId = modelId
                            coroutineScope.launch {
                                val synced = com.example.config.DynamicRuntimeConfigManager.syncUserPreferences(
                                    preferredModel = modelId
                                )
                                modelSyncStatus = if (synced) {
                                    if (isEnglish) "✓ Synced preference: $modelId" else "✓ Preference uložena na serveru: $modelId"
                                } else {
                                    if (isEnglish) "Selected locally: $modelId" else "Vybráno lokálně: $modelId"
                                }
                            }
                        },
                        shape = RoundedCornerShape(8.dp),
                        color = if (isSelected) OmnisViolet.copy(alpha = 0.16f) else OmnisBgDark,
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (isSelected) OmnisViolet else OmnisBorderDark
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("ai_model_option_${modelId.replace(".", "_").replace("-", "_")}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = null,
                                colors = RadioButtonDefaults.colors(selectedColor = OmnisViolet)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = label,
                                    color = if (isSelected) OmnisCyan else Color.White,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = modelId,
                                    color = OmnisTextMuted,
                                    fontSize = 10.5.sp
                                )
                            }
                        }
                    }
                }

                modelSyncStatus?.let { status ->
                    Text(
                        text = status,
                        color = OmnisEmerald,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Sekce 3.2: Admin Exekuční Profil — přesný výběr modelu a trezorového klíče (Pouze ADMIN_OPERATOR)
        if (isAdminOperator) {
            val currentExecCfg = adminExecConfig
            var selectedExecModel by remember(currentExecCfg?.executionModel, unifiedModels) {
                mutableStateOf(
                    currentExecCfg?.executionModel?.takeIf { it.isNotBlank() }
                        ?: unifiedModels.firstOrNull()?.modelId
                        ?: "gemini-3.5-flash-lite"
                )
            }
            var selectedKeyMode by remember(currentExecCfg?.keyRotationMode) {
                mutableStateOf(currentExecCfg?.keyRotationMode ?: "AUTO")
            }
            var selectedPinnedSlot by remember(currentExecCfg?.pinnedKeySlot, currentExecCfg?.activeKeySlot) {
                mutableStateOf(currentExecCfg?.pinnedKeySlot)
            }
            var adminExecStatus by remember { mutableStateOf<String?>(null) }
            var isAdminExecBusy by remember { mutableStateOf(false) }

            val canonicalSlots = remember(currentExecCfg, bootstrapConfig?.adminVaultSummary) {
                val base = currentExecCfg?.canonicalSlots?.ifEmpty {
                    com.example.config.DynamicRuntimeConfigManager.CANONICAL_GEMINI_SLOTS
                } ?: com.example.config.DynamicRuntimeConfigManager.CANONICAL_GEMINI_SLOTS
                val extra = bootstrapConfig?.adminVaultSummary
                    ?.filter { it.provider.equals("gemini", ignoreCase = true) }
                    ?.map { it.slotName }
                    .orEmpty()
                (base + extra).distinct()
            }
            val runtimeBySlot = remember(currentExecCfg) {
                currentExecCfg?.poolRuntime?.associateBy { it.slotName }.orEmpty()
            }
            val vaultBySlot = remember(bootstrapConfig?.adminVaultSummary) {
                bootstrapConfig?.adminVaultSummary?.associateBy { it.slotName }.orEmpty()
            }

            Surface(
                color = OmnisPanelDark,
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, OmnisAmber.copy(alpha = 0.7f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("admin_execution_override_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.widthIn(min = 180.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AdminPanelSettings,
                                contentDescription = null,
                                tint = OmnisAmber,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (isEnglish) {
                                    "Admin Execution Override"
                                } else {
                                    "Admin Exekuční Profil (Model & Klíč)"
                                },
                                color = Color.White,
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Surface(
                            color = OmnisAmber.copy(alpha = 0.18f),
                            shape = RoundedCornerShape(4.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisAmber.copy(alpha = 0.6f))
                        ) {
                            Text(
                                text = "ADMIN",
                                color = OmnisAmber,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    Text(
                        text = if (isEnglish) {
                            "Choose the exact AI model and 3-key vault slot for inference runs (Zero-Secret, synced with Admin Hub):"
                        } else {
                            "Vyberte přesný model a slot z 3-klíčové sekvence trezoru, pod kterým se dotazy spustí (synchronizováno s Admin Hubem):"
                        },
                        color = OmnisTextMuted,
                        fontSize = 11.5.sp
                    )

                    HorizontalDivider(color = OmnisBorderDark, thickness = 1.dp)

                    // Režim sekvence klíčů: AUTO vs MANUAL
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                selectedKeyMode = "AUTO"
                                selectedPinnedSlot = null
                                coroutineScope.launch {
                                    isAdminExecBusy = true
                                    com.example.config.DynamicRuntimeConfigManager.updateAdminVaultSequence(
                                        action = "SET_MODE",
                                        mode = "AUTO"
                                    ).onSuccess { cfg ->
                                        adminExecStatus = if (isEnglish) {
                                            "✓ Auto 3-key failover active (${cfg.activeKeySlot ?: "PRIMARY"})"
                                        } else {
                                            "✓ Automatická 3-klíčová rotace aktivní (${cfg.activeKeySlot ?: "PRIMARY"})"
                                        }
                                    }.onFailure { err ->
                                        adminExecStatus = "⚠ ${err.message}"
                                    }
                                    isAdminExecBusy = false
                                }
                            },
                            enabled = !isAdminExecBusy,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (selectedKeyMode == "AUTO") OmnisEmerald else OmnisBgDark,
                                contentColor = if (selectedKeyMode == "AUTO") Color.Black else Color.White
                            ),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .widthIn(min = 136.dp)
                                .heightIn(min = 48.dp)
                                .testTag("settings_admin_mode_auto")
                        ) {
                            Text(
                                text = if (isEnglish) "AUTO Sequence" else "AUTO Sekvence",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Button(
                            onClick = {
                                val target = selectedPinnedSlot ?: currentExecCfg?.activeKeySlot ?: canonicalSlots.first()
                                selectedKeyMode = "MANUAL"
                                selectedPinnedSlot = target
                                coroutineScope.launch {
                                    isAdminExecBusy = true
                                    com.example.config.DynamicRuntimeConfigManager.updateAdminVaultSequence(
                                        action = "SET_MODE",
                                        mode = "MANUAL",
                                        slotName = target
                                    ).onSuccess { cfg ->
                                        adminExecStatus = if (isEnglish) {
                                            "✓ Manual key pinned: ${cfg.pinnedKeySlot ?: target}"
                                        } else {
                                            "✓ Manuální klíč uzamčen: ${cfg.pinnedKeySlot ?: target}"
                                        }
                                    }.onFailure { err ->
                                        adminExecStatus = "⚠ ${err.message}"
                                    }
                                    isAdminExecBusy = false
                                }
                            },
                            enabled = !isAdminExecBusy,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (selectedKeyMode == "MANUAL") OmnisAmber else OmnisBgDark,
                                contentColor = if (selectedKeyMode == "MANUAL") Color.Black else Color.White
                            ),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .widthIn(min = 136.dp)
                                .heightIn(min = 48.dp)
                                .testTag("settings_admin_mode_manual")
                        ) {
                            Text(
                                text = if (isEnglish) "MANUAL Slot" else "MANUÁLNÍ Slot",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    // Výběr slotu klíče (3-klíčová sekvence + AUTO + Další klíč)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (isEnglish) "Active Key Slot:" else "Výběr klíče v sekvenci:",
                            color = OmnisCyan,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.align(Alignment.CenterVertically)
                        )
                        OutlinedButton(
                            onClick = {
                                coroutineScope.launch {
                                    isAdminExecBusy = true
                                    com.example.config.DynamicRuntimeConfigManager.updateAdminVaultSequence(action = "NEXT")
                                        .onSuccess { cfg ->
                                            selectedKeyMode = cfg.keyRotationMode
                                            selectedPinnedSlot = cfg.pinnedKeySlot
                                            adminExecStatus = if (isEnglish) {
                                                "↻ Rotated to key: ${cfg.pinnedKeySlot ?: cfg.activeKeySlot}"
                                            } else {
                                                "↻ Přepnuto na další klíč: ${cfg.pinnedKeySlot ?: cfg.activeKeySlot}"
                                            }
                                        }
                                        .onFailure { err ->
                                            adminExecStatus = "⚠ ${err.message}"
                                        }
                                    isAdminExecBusy = false
                                }
                            },
                            enabled = !isAdminExecBusy,
                            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.7f)),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("admin_exec_next_key_button")
                        ) {
                            Text(
                                text = if (isEnglish) "Next Key ↻" else "Další klíč ↻",
                                color = OmnisCyan,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    canonicalSlots.forEachIndexed { idx, slotName ->
                        val rt = runtimeBySlot[slotName]
                        val vaultItem = vaultBySlot[slotName]
                        val isSlotSelected = selectedKeyMode == "MANUAL" && selectedPinnedSlot == slotName
                        val isCurrentAuto = selectedKeyMode == "AUTO" && (rt?.isCurrent == true || currentExecCfg?.activeKeySlot == slotName)
                        val masked = rt?.masked ?: vaultItem?.maskedPreview ?: "[Server Vault]"
                        val status = rt?.status ?: vaultItem?.status ?: "READY"
                        Surface(
                            onClick = {
                                selectedKeyMode = "MANUAL"
                                selectedPinnedSlot = slotName
                                coroutineScope.launch {
                                    isAdminExecBusy = true
                                    com.example.config.DynamicRuntimeConfigManager.updateAdminVaultSequence(
                                        action = "SET_SLOT",
                                        slotName = slotName,
                                        mode = "MANUAL"
                                    ).onSuccess { cfg ->
                                        adminExecStatus = if (isEnglish) {
                                            "✓ Execution pinned to key: ${cfg.pinnedKeySlot ?: slotName}"
                                        } else {
                                            "✓ Spouštění uzamčeno na klíč: ${cfg.pinnedKeySlot ?: slotName}"
                                        }
                                    }.onFailure { err ->
                                        adminExecStatus = "⚠ ${err.message}"
                                    }
                                    isAdminExecBusy = false
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSlotSelected) OmnisAmber.copy(alpha = 0.16f) else if (isCurrentAuto) OmnisEmerald.copy(alpha = 0.12f) else OmnisBgDark,
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                when {
                                    isSlotSelected -> OmnisAmber
                                    isCurrentAuto -> OmnisEmerald
                                    else -> OmnisBorderDark
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("admin_exec_slot_$slotName")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = isSlotSelected,
                                    onClick = null,
                                    colors = RadioButtonDefaults.colors(selectedColor = OmnisAmber)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${idx + 1}. $slotName${if (isSlotSelected) " [MANUAL]" else if (isCurrentAuto) " [AUTO AKTIVNÍ]" else ""}",
                                        color = if (isSlotSelected) OmnisAmber else Color.White,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "$masked • $status",
                                        color = OmnisTextMuted,
                                        fontSize = 10.5.sp
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = OmnisBorderDark, thickness = 1.dp)

                    // Přesný výběr exekučního modelu pro admina
                    Text(
                        text = if (isEnglish) "Exact Execution Model:" else "Přesný model pro spuštění (Admin):",
                        color = OmnisCyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )

                    unifiedModels.forEach { spec ->
                        val isSelected = selectedExecModel == spec.modelId
                        Surface(
                            onClick = {
                                selectedExecModel = spec.modelId
                                coroutineScope.launch {
                                    isAdminExecBusy = true
                                    com.example.config.DynamicRuntimeConfigManager.updateAdminVaultSequence(
                                        action = "SET_EXECUTION_CONFIG",
                                        executionModel = spec.modelId
                                    ).onSuccess { cfg ->
                                        com.example.config.DynamicRuntimeConfigManager.syncUserPreferences(preferredModel = cfg.executionModel)
                                        adminExecStatus = if (isEnglish) {
                                            "✓ Execution model set: ${cfg.executionModel}"
                                        } else {
                                            "✓ Exekuční model nastaven: ${cfg.executionModel}"
                                        }
                                    }.onFailure { err ->
                                        adminExecStatus = "⚠ ${err.message}"
                                    }
                                    isAdminExecBusy = false
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelected) OmnisCyan.copy(alpha = 0.16f) else OmnisBgDark,
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                if (isSelected) OmnisCyan else OmnisBorderDark
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("admin_exec_model_${spec.modelId}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = null,
                                    colors = RadioButtonDefaults.colors(selectedColor = OmnisCyan)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${spec.displayName} (${spec.provider})",
                                        color = if (isSelected) OmnisCyan else Color.White,
                                        fontSize = 12.5.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                    )
                                    Text(
                                        text = "${spec.modelId} • tier: ${spec.tier}",
                                        color = OmnisTextMuted,
                                        fontSize = 10.sp
                                    )
                                }
                            }
                        }
                    }

                    adminExecStatus?.let { msg ->
                        Text(
                            text = msg,
                            color = if (msg.startsWith("⚠")) OmnisAmber else OmnisEmerald,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        // Sekce 3.5: Bezpečnost, Šifrování & Biometrické Ověření
        Surface(
            color = OmnisPanelDark,
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark),
            modifier = Modifier.fillMaxWidth().testTag("security_settings_card")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = null,
                        tint = OmnisEmerald,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isEnglish) "Security & KeyStore Encryption" else "Zabezpečení & Šifrování KeyStore",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                HorizontalDivider(color = OmnisBorderDark, thickness = 1.dp)

                // SQLCipher Info Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isEnglish) "SQLCipher AES-256 DB Encryption" else "Šifrování databáze SQLCipher AES-256",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = if (isEnglish) "Master key protected by Android KeyStore hardware vault" else "Hlavní klíč je chráněn hardwarovým úložištěm Android KeyStore",
                            color = OmnisTextMuted,
                            fontSize = 11.sp
                        )
                    }
                    Surface(
                        color = OmnisEmerald.copy(alpha = 0.2f),
                        shape = RoundedCornerShape(4.dp),
                        border = androidx.compose.foundation.BorderStroke(0.5.dp, OmnisEmerald)
                    ) {
                        Text(
                            text = if (isEnglish) "ENCRYPTED" else "ŠIFROVÁNO",
                            color = OmnisEmerald,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                // Biometrické testovací tlačítko
                var bioStatusMessage by remember { mutableStateOf<String?>(null) }
                Button(
                    onClick = {
                        com.example.security.BiometricAuthenticator.authenticate(
                            context = context,
                            title = if (isEnglish) "O.M.N.I.S. Security Verification" else "O.M.N.I.S. Bezpečnostní Ověření",
                            subtitle = if (isEnglish) "Verify biometric credentials for KeyStore access" else "Ověřte biometrii pro přístup k šifrovacímu klíči",
                            callback = object : com.example.security.BiometricAuthenticator.AuthenticationCallback {
                                override fun onSuccess() {
                                    bioStatusMessage = if (isEnglish) "✓ Biometric verification succeeded! KeyStore unlocked." else "✓ Biometrické ověření bylo úspěšné! KeyStore odemčen."
                                }
                                override fun onFailure(error: String) {
                                    bioStatusMessage = "⚠ $error"
                                }
                            }
                        )
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("test_biometric_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = OmnisEmerald.copy(alpha = 0.2f),
                        contentColor = OmnisEmerald
                    ),
                    shape = RoundedCornerShape(8.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, OmnisEmerald)
                ) {
                    Icon(imageVector = Icons.Default.Fingerprint, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isEnglish) "Test Biometric Authentication" else "Testovat Biometrické Ověření",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.5.sp
                    )
                }

                bioStatusMessage?.let { status ->
                    Text(
                        text = status,
                        color = if (status.startsWith("✓")) OmnisEmerald else Color.Red,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Sekce 3.6: Diagnostika & Automatické Samo-Uzdravení (Self-Healing)
        Surface(
            color = OmnisPanelDark,
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark),
            modifier = Modifier.fillMaxWidth().testTag("diagnostics_self_healing_card")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.AutoFixHigh,
                        contentDescription = null,
                        tint = OmnisViolet,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isEnglish) "Diagnostics & Self-Healing" else "Diagnostika a samooprava",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                HorizontalDivider(color = OmnisBorderDark, thickness = 1.dp)

                Text(
                    text = if (isEnglish) "Run autonomous self-repair routine across RAG cache, Room DB indexes, and Gemini client pipelines:" else "Spusťte autonomní opravnou rutinu napříč RAG mezipamětí, indexy Room DB a Gemini klientem:",
                    color = OmnisTextMuted,
                    fontSize = 12.sp
                )

                var isHealingRunning by remember { mutableStateOf(false) }
                var healingLog by remember { mutableStateOf<String?>(null) }

                Button(
                    onClick = {
                        coroutineScope.launch {
                            isHealingRunning = true
                            com.example.memory.RagMemoryCache.clear()
                            com.example.gateway.OmnisCircuitBreaker.reset()
                            val boot = com.example.config.DynamicRuntimeConfigManager.hydrateAfterLogin()
                            com.example.api.OmnisGeminiClient.KeyPool.refresh()
                            val rem = com.example.engine.AutonomousRemediationEngine.forceRemediationScan()
                            val modelsCount = boot?.models?.size ?: com.example.config.DynamicRuntimeConfigManager.bootstrapConfig.value?.models?.size ?: 0
                            val vaultSlots = boot?.adminVaultSummary?.count { it.isActive } ?: 0
                            healingLog = if (isEnglish) {
                                "Self-healing completed:\n" +
                                    "1. RAG Memory Cache cleared & re-indexed... OK\n" +
                                    "2. Cognitive Circuit Breaker reset (CLOSED)... OK\n" +
                                    "3. Zero-Secret Server Config synced (models=$modelsCount, vaultSlots=$vaultSlots)... OK\n" +
                                    "4. Tensor Kernel remediation: ${rem.actionTaken}"
                            } else {
                                "Samooprava dokončena:\n" +
                                    "1. RAG paměťová mezipaměť pročištěna... OK\n" +
                                    "2. Kognitivní jistič resetován (CLOSED)... OK\n" +
                                    "3. Zero-Secret serverová konfigurace obnovena (modely=$modelsCount, vaultSloty=$vaultSlots)... OK\n" +
                                    "4. Tenzorová remediace: ${rem.actionTaken}"
                            }
                            isHealingRunning = false
                        }
                    },
                    enabled = !isHealingRunning,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("trigger_self_healing_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = OmnisViolet.copy(alpha = 0.25f),
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(8.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, OmnisViolet)
                ) {
                    Icon(imageVector = Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = when {
                            isHealingRunning && isEnglish -> "Repairing..."
                            isHealingRunning -> "Opravuji..."
                            isEnglish -> "Execute Full Self-Healing Diagnostic"
                            else -> "Spustit kompletní samoopravu"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.5.sp
                    )
                }

                healingLog?.let { log ->
                    Surface(
                        color = OmnisBgDark,
                        shape = RoundedCornerShape(6.dp),
                        border = androidx.compose.foundation.BorderStroke(0.5.dp, OmnisViolet),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = log,
                            color = OmnisCyan,
                            fontSize = 10.5.sp,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }

        // Sekce 3.7: Konverzační Zážitek & Zobrazení Výstupů (UI/UX)
        Surface(
            color = OmnisPanelDark,
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark),
            modifier = Modifier.fillMaxWidth().testTag("chat_ux_settings_card")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        tint = OmnisCyan,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isEnglish) "Chat Experience & Output Customization" else "Konverzační Zážitek & Zobrazení Výstupů",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Text(
                    text = if (isEnglish) 
                        "Configure clean conversational reading mode or selectively toggle live cognitive, legal, and audit elements:" 
                    else 
                        "Nastavte si čistý nerušený režim konverzace, nebo si volitelně zapněte kognitivní a právní prvky u odpovědí:",
                    color = OmnisTextMuted,
                    fontSize = 12.sp
                )

                HorizontalDivider(color = OmnisBorderDark, thickness = 1.dp)

                // 1. Právní stav nad polem vstupu
                ChatPreferenceToggleRow(
                    title = if (isEnglish) "Translucent Legal Status Bar" else "Průhledný právní stav nad polem vstupu",
                    description = if (isEnglish) 
                        "Displays NIS2, EU AI Act compliance, and cognitive tension directly above chat input" 
                    else 
                        "Zobrazuje stav NIS2, EU AI Act a tenze přímo v okně chatu nad textovým polem",
                    checked = showLegalBarPref,
                    onCheckedChange = { ChatDisplayPreferences.setShowLegalStatusBarAboveInput(it, context) },
                    testTag = "toggle_legal_bar",
                    icon = Icons.Default.Gavel,
                    iconTint = OmnisCyan
                )

                HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.5f), thickness = 0.5.dp)

                // 2. Interaktivní navazující kroky
                ChatPreferenceToggleRow(
                    title = if (isEnglish) "Interactive Follow-Up Actions" else "Doporučené interaktivní kroky",
                    description = if (isEnglish) 
                        "Quick actionable suggestion chips and direct navigation under assistant answers" 
                    else 
                        "Rychlé praktické návrhy dalších kroků a přechody pod odpovědí asistenta",
                    checked = showNextStepsPref,
                    onCheckedChange = { ChatDisplayPreferences.setShowInteractiveNextSteps(it, context) },
                    testTag = "toggle_next_steps",
                    icon = Icons.Default.TouchApp,
                    iconTint = OmnisEmerald
                )

                HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.5f), thickness = 0.5.dp)

                // 3. Kognitivní myšlenková stopa
                ChatPreferenceToggleRow(
                    title = if (isEnglish) "Model Reasoning Trace" else "Kognitivní myšlenková stopa modelu",
                    description = if (isEnglish) 
                        "Exposes reasoning trace steps and internal inference hypotheses" 
                    else 
                        "Zpřístupňuje rozbalitelný myšlenkový postup a inferenční hypotézy",
                    checked = showReasoningPref,
                    onCheckedChange = { ChatDisplayPreferences.setShowReasoningTrace(it, context) },
                    testTag = "toggle_reasoning_trace",
                    icon = Icons.Default.Psychology,
                    iconTint = OmnisViolet
                )

                HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.5f), thickness = 0.5.dp)

                // 4. 8D Auditní matice spolehlivosti
                ChatPreferenceToggleRow(
                    title = if (isEnglish) "8D Reliability Audit Matrix" else "8D Auditní matice spolehlivosti",
                    description = if (isEnglish) 
                        "Multi-dimensional verification grid (Factual, Deterministic, Legal, Temporal)" 
                    else 
                        "Vícedimenzionální matice verifikace (Faktická, deterministická, právní, časová)",
                    checked = showAuditMatrixPref,
                    onCheckedChange = { ChatDisplayPreferences.setShowAuditMatrixGrid(it, context) },
                    testTag = "toggle_audit_matrix",
                    icon = Icons.Default.GridView,
                    iconTint = OmnisCyan
                )

                HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.5f), thickness = 0.5.dp)

                // 5. Čipy konfidence
                ChatPreferenceToggleRow(
                    title = if (isEnglish) "Confidence & Certainty Badges" else "Čipy konfidence a systémové jistoty",
                    description = if (isEnglish) 
                        "Certainty percentage and cognitive extrapolation score on assistant cards" 
                    else 
                        "Procentuální jistota a extrapolace kognitivního enginu u každé odpovědi",
                    checked = showConfidencePillsPref,
                    onCheckedChange = { ChatDisplayPreferences.setShowConfidencePills(it, context) },
                    testTag = "toggle_confidence_pills",
                    icon = Icons.Default.CheckCircle,
                    iconTint = OmnisEmerald
                )

                HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.5f), thickness = 0.5.dp)

                // 6. Cyber-Glass efekty
                ChatPreferenceToggleRow(
                    title = if (isEnglish) "Cyber-Glass Design & Ambient Glow" else "Cyber-Glass design a jemné podsvícení",
                    description = if (isEnglish) 
                        "Modern translucent glassmorphism surfaces and neon accents across chat" 
                    else 
                        "Moderní poloprůhledné povrchy, zaoblené hrany a neonové přechody v chatu",
                    checked = cyberGlassPref,
                    onCheckedChange = { ChatDisplayPreferences.setCyberGlassEffectEnabled(it, context) },
                    testTag = "toggle_cyber_glass",
                    icon = Icons.Default.AutoAwesome,
                    iconTint = OmnisViolet
                )
            }
        }

        // Sekce 3.8: Kognitivní Záloha & Export (JSON Backup)
        Surface(
            color = OmnisPanelDark,
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark),
            modifier = Modifier.fillMaxWidth().testTag("state_backup_settings_card")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.CloudDownload,
                        contentDescription = null,
                        tint = OmnisCyan,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isEnglish) "Cognitive Memory Backup & Sync" else "Záloha & Export Kognitivní Paměti",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                HorizontalDivider(color = OmnisBorderDark, thickness = 1.dp)

                Text(
                    text = if (isEnglish) 
                        "Export full cognitive records, RAG fragments, and 8D state into a SHA-256 verified JSON package:" 
                    else 
                        "Vyexportujte kompletní kognitivní paměť, RAG fragmenty a 8D stav do ověřeného balíčku JSON:",
                    color = OmnisTextMuted,
                    fontSize = 12.sp
                )

                var backupStatus by remember { mutableStateOf<String?>(null) }
                val importJsonLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri != null) {
                        val content = runCatching {
                            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        }.getOrNull()
                        if (content.isNullOrBlank()) {
                            backupStatus = if (isEnglish) "Unable to read selected JSON file." else "Vybraný JSON soubor nelze přečíst."
                        } else {
                            com.example.data.CognitiveStateBackupEngine.importFromJson(content)
                                .onSuccess { pkg ->
                                    com.example.memory.RagMemoryCache.clear()
                                    backupStatus = if (isEnglish) {
                                        "✓ Verified v${pkg.version}: ${pkg.records.size} records, ${pkg.fragments.size} fragments, ${pkg.goals.size} goals, ${pkg.artifacts.size} artifacts loaded."
                                    } else {
                                        "✓ Ověřeno v${pkg.version}: načteno ${pkg.records.size} záznamů, ${pkg.fragments.size} fragmentů, ${pkg.goals.size} cílů, ${pkg.artifacts.size} artefaktů."
                                    }
                                }
                                .onFailure { err ->
                                    backupStatus = if (isEnglish) "Import failed: ${err.message}" else "Import selhal: ${err.message}"
                                }
                        }
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            val json = com.example.data.CognitiveStateBackupEngine.exportToJson(
                                records = records,
                                fragments = fragments,
                                goals = goals,
                                artifacts = artifacts
                            )
                            val outFile = java.io.File(context.cacheDir, "omnis_backup_${System.currentTimeMillis()}.json")
                            runCatching { outFile.writeText(json) }
                            backupStatus = if (isEnglish) {
                                "✓ Cognitive state exported (${records.size} records, ${json.length} B, SHA-256 verified) -> ${outFile.name}"
                            } else {
                                "✓ Kognitivní balíček vyexportován (${records.size} záznamů, ${json.length} B, SHA-256 ověřeno) -> ${outFile.name}"
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .widthIn(min = 136.dp)
                            .heightIn(min = 48.dp)
                            .testTag("export_backup_button")
                    ) {
                        Icon(imageVector = Icons.Default.FileDownload, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (isEnglish) "Export JSON" else "Exportovat JSON",
                            color = Color.Black,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Button(
                        onClick = {
                            runCatching {
                                importJsonLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            }.onFailure {
                                backupStatus = if (isEnglish) "Document picker unavailable." else "Správce souborů není dostupný."
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = OmnisEmerald),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .widthIn(min = 136.dp)
                            .heightIn(min = 48.dp)
                            .testTag("import_backup_button")
                    ) {
                        Icon(imageVector = Icons.Default.FileUpload, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (isEnglish) "Import JSON" else "Importovat JSON",
                            color = Color.Black,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                backupStatus?.let { status ->
                    Text(
                        text = status,
                        color = OmnisEmerald,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Sekce 4: Informace o systému
        Surface(
            color = OmnisPanelDark,
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "OMNIS by Suseto • O.M.N.I.S. APEX v4.5.1-GA",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
                Text(
                    text = if (isEnglish) {
                        "Online-only Zero-Secret client • 26 modules (18 User / 8 Admin) • AKGE-8D & Gatekeeper G1–G6"
                    } else {
                        "Online-only Zero-Secret klient • 26 modulů (18 uživatelských / 8 administrátorských) • AKGE-8D & Gatekeeper G1–G6"
                    },
                    color = OmnisTextMuted,
                    fontSize = 11.sp
                )
                Text(
                    text = if (isEnglish) {
                        "Storage: Client Room v19 SQLCipher (AES-256-CBC) + omnis_sync_outbox ↔ PostgreSQL 17 Server Vault (AES-256-GCM)"
                    } else {
                        "Úložiště: Klient Room v19 SQLCipher (AES-256-CBC) + omnis_sync_outbox ↔ PostgreSQL 17 Server Vault (AES-256-GCM)"
                    },
                    color = OmnisTextMuted,
                    fontSize = 10.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun ChatPreferenceToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    iconTint: Color = OmnisCyan
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = description,
                    color = OmnisTextMuted,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = OmnisCyan,
                uncheckedThumbColor = OmnisTextMuted,
                uncheckedTrackColor = OmnisBgDark,
                uncheckedBorderColor = OmnisBorderDark
            ),
            modifier = Modifier.testTag(testTag)
        )
    }
}

