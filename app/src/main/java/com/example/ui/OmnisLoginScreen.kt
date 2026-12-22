package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.auth.OmnisAuthService
import com.example.config.ClientGateState
import com.example.config.DynamicRuntimeConfigManager
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.localization.LanguageToggleChip
import com.example.ui.theme.*
import kotlinx.coroutines.launch

/**
 * Vstupní přihlašovací rozhraní O.M.N.I.S. (Strict Online-Only Zero-Secret Client).
 * Před přihlášením je dostupné pouze přihlášení/registrace a krátký úvodní přehled aplikace.
 */
@Composable
fun OmnisLoginScreen(
    onLoginSuccess: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val authNotice by OmnisAuthService.authNotice.collectAsStateWithLifecycle()
    val currentSession by OmnisAuthService.currentSession.collectAsStateWithLifecycle()
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val clientGate by DynamicRuntimeConfigManager.clientGate.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN

    var isRegisterMode by remember { mutableStateOf(false) }
    var showIntroPreview by remember { mutableStateOf(false) }
    var username by remember { mutableStateOf(currentSession?.username ?: "") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var emailInput by remember { mutableStateOf("") }
    var isPasswordVisible by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var successMessage by remember { mutableStateOf<String?>(null) }
    var pendingApprovalInfo by remember { mutableStateOf<PendingApprovalInfo?>(null) }
    var isLoading by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        DynamicRuntimeConfigManager.fetchClientGate()
    }

    LaunchedEffect(currentSession) {
        if (username.isBlank() && !currentSession?.username.isNullOrBlank()) {
            username = currentSession?.username.orEmpty()
        }
    }

    if (showIntroPreview) {
        OmnisIntroPreviewScreen(
            clientGate = clientGate,
            isEnglish = isEnglish,
            onBackToAuth = { showIntroPreview = false }
        )
        return
    }

    if (clientGate.maintenanceMode || clientGate.isUpdateRequired) {
        OmnisClientGateBlockingScreen(
            clientGate = clientGate,
            isEnglish = isEnglish,
            onRetry = {
                coroutineScope.launch { DynamicRuntimeConfigManager.fetchClientGate() }
            }
        )
        return
    }

    pendingApprovalInfo?.let { pendingInfo ->
        PendingApprovalScreen(
            info = pendingInfo,
            onBackToLogin = {
                pendingApprovalInfo = null
                isRegisterMode = false
                errorMessage = null
                successMessage = if (isEnglish) {
                    "Once an administrator approves your account, you can log in."
                } else {
                    "Jakmile administrátor účet schválí, můžete se přihlásit."
                }
            }
        )
        return
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OmnisBgDark)
            .imePadding()
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .testTag("omnis_login_card"),
            shape = RoundedCornerShape(20.dp),
            color = OmnisPanelDark,
            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark),
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Top Row: System Status Pill + Language Switcher
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = OmnisBgDark,
                        border = androidx.compose.foundation.BorderStroke(1.dp, OmnisEmerald.copy(alpha = 0.5f)),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(OmnisEmerald)
                            )
                            Text(
                                text = if (isEnglish) "SYSTEM ONLINE • PROTECTED" else "SYSTÉM ONLINE • CHRÁNĚNO",
                                color = OmnisEmerald,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                letterSpacing = 0.4.sp
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    LanguageToggleChip(isCompact = true)
                }

                // Header Logo and Title
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Brush.linearGradient(listOf(OmnisCyan, OmnisViolet))),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Ω", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 26.sp)
                    }

                    Column {
                        Text(
                            text = "O.M.N.I.S. OPERATING SYSTEM",
                            color = Color.White,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 15.sp,
                            letterSpacing = 1.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = if (isRegisterMode) {
                                if (isEnglish) "New Account • Secure Registration" else "Nová registrace • Zabezpečené přihlášení"
                            } else {
                                if (isEnglish) "Structured Decision Assistant • Access Gate" else "Chytrý rozhodovací asistent • Vstupní brána"
                            },
                            color = OmnisCyan,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                // Banner pro vynucené odhlášení z AuthInterceptoru
                authNotice?.let { notice ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0x33FF5252),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFF5252)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_notice_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = Color(0xFFFF5252),
                                modifier = Modifier.size(18.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (isEnglish) "SESSION ENDED BY SECURITY GUARD" else "RELACE UKONČENA BEZPEČNOSTNÍ OCHRANOU",
                                    color = Color(0xFFFF5252),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                                Text(
                                    text = notice,
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp
                                )
                            }
                            IconButton(
                                onClick = { OmnisAuthService.clearAuthNotice() },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Text("✕", color = OmnisTextMuted, fontSize = 12.sp)
                            }
                        }
                    }
                }

                // Login vs Register Switcher
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(OmnisBgDark, RoundedCornerShape(10.dp))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        color = if (!isRegisterMode) OmnisCyan.copy(alpha = 0.2f) else Color.Transparent,
                        border = if (!isRegisterMode) androidx.compose.foundation.BorderStroke(1.dp, OmnisCyan) else null,
                        onClick = {
                            isRegisterMode = false
                            errorMessage = null
                            successMessage = null
                        }
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (isEnglish) "LOG IN" else "PŘIHLÁŠENÍ",
                                color = if (!isRegisterMode) Color.White else OmnisTextMuted,
                                fontSize = 12.sp,
                                fontWeight = if (!isRegisterMode) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        color = if (isRegisterMode) OmnisViolet.copy(alpha = 0.25f) else Color.Transparent,
                        border = if (isRegisterMode) androidx.compose.foundation.BorderStroke(1.dp, OmnisViolet) else null,
                        onClick = {
                            isRegisterMode = true
                            errorMessage = null
                            successMessage = null
                        }
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (isEnglish) "REGISTER" else "REGISTRACE",
                                color = if (isRegisterMode) Color.White else OmnisTextMuted,
                                fontSize = 12.sp,
                                fontWeight = if (isRegisterMode) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }

                if (isRegisterMode) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = OmnisCyan.copy(alpha = 0.1f),
                        shape = RoundedCornerShape(8.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.3f))
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Security, contentDescription = null, tint = OmnisCyan, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (isEnglish) {
                                    "New registrations require administrator approval before activation."
                                } else {
                                    "Nová registrace podléhá schválení administrátorem. Účet bude aktivován po ověření."
                                },
                                color = Color.White,
                                fontSize = 11.sp,
                                lineHeight = 15.sp
                            )
                        }
                    }
                }

                // Form Fields
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it; errorMessage = null },
                    label = {
                        Text(
                            if (isRegisterMode) {
                                if (isEnglish) "Username" else "Uživatelské jméno"
                            } else {
                                if (isEnglish) "Username or e-mail" else "Uživatelské jméno nebo e-mail"
                            }
                        )
                    },
                    leadingIcon = { Icon(Icons.Default.Person, contentDescription = null, tint = OmnisCyan) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = OmnisCyan,
                        unfocusedBorderColor = OmnisBorderDark,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedLabelColor = OmnisCyan,
                        unfocusedLabelColor = OmnisTextMuted
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auth_username_field")
                )

                if (isRegisterMode) {
                    OutlinedTextField(
                        value = emailInput,
                        onValueChange = { emailInput = it; errorMessage = null },
                        label = { Text(if (isEnglish) "E-mail address" else "E-mailová adresa") },
                        leadingIcon = { Icon(Icons.Default.Email, contentDescription = null, tint = OmnisViolet) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = OmnisViolet,
                            unfocusedBorderColor = OmnisBorderDark,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedLabelColor = OmnisViolet,
                            unfocusedLabelColor = OmnisTextMuted
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_email_field")
                    )
                }

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it; errorMessage = null },
                    label = {
                        Text(
                            if (isRegisterMode) {
                                if (isEnglish) "New password (min. 6 characters)" else "Nové heslo (min. 6 znaků)"
                            } else {
                                if (isEnglish) "Password" else "Heslo"
                            }
                        )
                    },
                    leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, tint = if (isRegisterMode) OmnisViolet else OmnisCyan) },
                    trailingIcon = {
                        IconButton(
                            onClick = { isPasswordVisible = !isPasswordVisible },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(
                                imageVector = if (isPasswordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                contentDescription = if (isPasswordVisible) {
                                    if (isEnglish) "Hide password" else "Skrýt heslo"
                                } else {
                                    if (isEnglish) "Show password" else "Zobrazit heslo"
                                },
                                tint = OmnisTextMuted
                            )
                        }
                    },
                    visualTransformation = if (isPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = if (isRegisterMode) OmnisViolet else OmnisCyan,
                        unfocusedBorderColor = OmnisBorderDark,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedLabelColor = if (isRegisterMode) OmnisViolet else OmnisCyan,
                        unfocusedLabelColor = OmnisTextMuted
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auth_password_field")
                )

                if (isRegisterMode) {
                    OutlinedTextField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it; errorMessage = null },
                        label = { Text(if (isEnglish) "Confirm password" else "Potvrzení hesla") },
                        leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, tint = OmnisViolet) },
                        visualTransformation = if (isPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = OmnisViolet,
                            unfocusedBorderColor = OmnisBorderDark,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedLabelColor = OmnisViolet,
                            unfocusedLabelColor = OmnisTextMuted
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("auth_reg_confirm_password_input")
                    )
                }

                // Error and Success Feedback Messages
                errorMessage?.let { msg ->
                    Text(
                        text = msg,
                        color = Color(0xFFFF5252),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(vertical = 2.dp)
                    )
                }

                successMessage?.let { msg ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = OmnisEmerald.copy(alpha = 0.15f),
                        border = androidx.compose.foundation.BorderStroke(1.dp, OmnisEmerald)
                    ) {
                        Text(
                            text = msg,
                            color = OmnisEmerald,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                if (isRegisterMode) {
                    Button(
                        onClick = {
                            val cleanUsername = username.trim()
                            val cleanEmail = emailInput.trim()
                            if (cleanUsername.length < 3) {
                                errorMessage = if (isEnglish) {
                                    "Username must be at least 3 characters."
                                } else {
                                    "Uživatelské jméno musí mít alespoň 3 znaky."
                                }
                                return@Button
                            }
                            if (!cleanEmail.contains("@") || !cleanEmail.contains(".")) {
                                errorMessage = if (isEnglish) {
                                    "Please enter a valid e-mail address."
                                } else {
                                    "Zadejte prosím platnou e-mailovou adresu."
                                }
                                return@Button
                            }
                            if (password.length < 12 || password != confirmPassword) {
                                errorMessage = if (isEnglish) {
                                    "Please check your password (min. 12 chars and matching confirmation)."
                                } else {
                                    "Ověřte prosím heslo (min. 12 znaků a shodné potvrzení)."
                                }
                                return@Button
                            }
                            isLoading = true
                            errorMessage = null
                            successMessage = null
                            coroutineScope.launch {
                                when (val res = OmnisAuthService.register(context, cleanUsername, password, cleanEmail)) {
                                    is com.example.auth.RegistrationResult.Success -> onLoginSuccess()
                                    is com.example.auth.RegistrationResult.Pending -> {
                                        pendingApprovalInfo = PendingApprovalInfo(
                                            username = cleanUsername,
                                            email = cleanEmail,
                                            message = res.message
                                        )
                                        password = ""
                                        confirmPassword = ""
                                    }
                                    is com.example.auth.RegistrationResult.Failure -> {
                                        errorMessage = res.reason
                                    }
                                }
                                isLoading = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("auth_register_button"),
                        colors = ButtonDefaults.buttonColors(containerColor = OmnisViolet),
                        enabled = !isLoading
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(if (isEnglish) "CREATE ACCOUNT" else "ZAREGISTROVAT SE")
                    }
                } else {
                    Button(
                        onClick = {
                            val cleanIdentifier = username.trim()
                            if (cleanIdentifier.isBlank() || password.isBlank()) {
                                errorMessage = if (isEnglish) {
                                    "Enter your username or e-mail and password."
                                } else {
                                    "Zadejte uživatelské jméno nebo e-mail a heslo."
                                }
                                return@Button
                            }
                            isLoading = true
                            errorMessage = null
                            successMessage = null
                            coroutineScope.launch {
                                when (val res = OmnisAuthService.loginWithDb(context, cleanIdentifier, password)) {
                                    is com.example.auth.AuthResult.Success -> onLoginSuccess()
                                    is com.example.auth.AuthResult.PendingApproval -> {
                                        pendingApprovalInfo = PendingApprovalInfo(
                                            username = cleanIdentifier,
                                            email = res.email.orEmpty(),
                                            message = res.message
                                        )
                                    }
                                    is com.example.auth.AuthResult.Failure -> {
                                        errorMessage = res.reason
                                    }
                                }
                                isLoading = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("auth_login_button"),
                        colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan),
                        enabled = !isLoading
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = Color.Black
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(if (isEnglish) "LOG IN" else "PŘIHLÁSIT SE", color = Color.Black)
                    }
                }

                // Pre-auth náhled funkcí aplikace bez přístupu k funkcím (Online-only Zero-Secret Client)
                OutlinedButton(
                    onClick = {
                        errorMessage = null
                        successMessage = null
                        showIntroPreview = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("auth_intro_button"),
                    border = androidx.compose.foundation.BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.45f)),
                    enabled = !isLoading
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = OmnisCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isEnglish) "WHAT IS O.M.N.I.S.? • APP PREVIEW" else "CO JE O.M.N.I.S.? • ÚVODNÍ PŘEHLED",
                        color = OmnisCyan,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }

                Text(
                    text = if (isEnglish) {
                        "Online-only mode • API keys & AI models unlock after sign-in"
                    } else {
                        "Pouze online režim • Klíče, modely a funkce se zpřístupní po přihlášení"
                    },
                    color = OmnisTextMuted,
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
    }
}

@Composable
private fun OmnisIntroPreviewScreen(
    clientGate: ClientGateState,
    isEnglish: Boolean,
    onBackToAuth: () -> Unit
) {
    BackHandler(onBack = onBackToAuth)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OmnisBgDark)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .testTag("omnis_intro_screen"),
            shape = RoundedCornerShape(20.dp),
            color = OmnisPanelDark,
            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IconButton(
                            onClick = onBackToAuth,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("intro_topbar_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = if (isEnglish) "Back to login" else "Zpět na přihlášení",
                                tint = OmnisCyan
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Brush.linearGradient(listOf(OmnisCyan, OmnisViolet))),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Ω", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "O.M.N.I.S. SYSTEM PREVIEW",
                                color = Color.White,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 13.5.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = if (isEnglish) "Brief Overview • Sign-In Required" else "Stručný úvod • Přístup po přihlášení",
                                color = OmnisCyan,
                                fontSize = 10.5.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    LanguageToggleChip(isCompact = true)
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = OmnisEmerald.copy(alpha = 0.12f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, OmnisEmerald.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CloudDone,
                            contentDescription = null,
                            tint = OmnisEmerald,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = if (isEnglish) {
                                "OMNIS by Suseto (v4.5.1-GA) runs strictly online with zero API keys inside this APK. Sign in to unlock 18 user modules (26 for admins): Cockpit, 8D Octagon, Causal Simulator, Dialectical Arena, Goals, OCR, and encrypted PostgreSQL 17 memory."
                            } else {
                                "OMNIS by Suseto (v4.5.1-GA) pracuje výhradně online bez jakýchkoli API klíčů v aplikaci. Po přihlášení zpřístupní 18 uživatelských modulů (26 pro adminy): Kokpit, 8D Oktagon, Kauzální Simulátor, Dialektickou Arénu, Cíle & Mise, OCR a šifrovanou paměť PostgreSQL 17."
                            },
                            color = Color.White,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                }

                clientGate.introHighlights.forEach { highlight ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = OmnisBgDark,
                        border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = highlight.title,
                                color = OmnisCyan,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = highlight.subtitle,
                                color = OmnisTextLight,
                                fontSize = 12.sp,
                                lineHeight = 17.sp
                            )
                        }
                    }
                }

                Button(
                    onClick = onBackToAuth,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("intro_back_to_login_button"),
                    colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = null,
                        tint = Color.Black,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isEnglish) "BACK TO LOGIN / REGISTRATION" else "ZPĚT K PŘIHLÁŠENÍ / REGISTRACI",
                        color = Color.Black,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Composable
private fun OmnisClientGateBlockingScreen(
    clientGate: ClientGateState,
    isEnglish: Boolean,
    onRetry: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OmnisBgDark)
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 440.dp)
                .testTag("client_gate_blocking_card"),
            shape = RoundedCornerShape(18.dp),
            color = OmnisPanelDark,
            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisMagenta)
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = Icons.Default.Security,
                    contentDescription = null,
                    tint = OmnisMagenta,
                    modifier = Modifier.size(36.dp)
                )
                Text(
                    text = if (clientGate.isUpdateRequired) {
                        if (isEnglish) "CLIENT UPDATE REQUIRED" else "VYŽADOVÁNA AKTUALIZACE APLIKACE"
                    } else {
                        if (isEnglish) "SERVER MAINTENANCE IN PROGRESS" else "PROBÍHÁ ÚDRŽBA SERVERU"
                    },
                    color = OmnisMagenta,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp
                )
                Text(
                    text = clientGate.maintenanceMessage.ifBlank {
                        if (clientGate.isUpdateRequired) {
                            if (isEnglish) {
                                "Minimum supported version is ${clientGate.minSupportedVersionCode}."
                            } else {
                                "Minimální podporovaná verze klienta je ${clientGate.minSupportedVersionCode}. Stáhněte prosím novější verzi."
                            }
                        } else {
                            if (isEnglish) "Please try again shortly." else "Zkuste to prosím za chvíli znovu."
                        }
                    },
                    color = Color.White,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp
                )
                Button(
                    onClick = onRetry,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("client_gate_retry_button"),
                    colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan)
                ) {
                    Text(
                        text = if (isEnglish) "RETRY CHECK" else "ZKUSIT ZNOVU",
                        color = Color.Black,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
