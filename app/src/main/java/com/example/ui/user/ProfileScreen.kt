package com.example.ui.user

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.*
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.auth.UserProfileUpdate
import com.example.ui.OmnisViewModel
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    viewModel: OmnisViewModel
) {
    val profile by viewModel.userProfile.collectAsStateWithLifecycle()
    val isLoading by viewModel.isProfileLoading.collectAsStateWithLifecycle()
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN

    var isEditMode by remember { mutableStateOf(false) }
    var bio by remember(profile) { mutableStateOf(profile?.bio ?: "") }
    var avatarUrl by remember(profile) { mutableStateOf(profile?.avatarUrl ?: "") }
    var saveStatusMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        viewModel.loadUserProfile()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OmnisBgDark)
            .navigationBarsPadding()
            .imePadding()
            .padding(16.dp)
    ) {
        if (isLoading && profile == null) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = OmnisCyan
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = OmnisPanelDark,
                    border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark)
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(100.dp)
                                .clip(CircleShape)
                                .background(Brush.linearGradient(listOf(OmnisCyan, OmnisViolet)))
                                .border(2.dp, Color.White.copy(alpha = 0.3f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Person,
                                contentDescription = if (isEnglish) "User avatar" else "Profilový obrázek",
                                tint = Color.Black,
                                modifier = Modifier.size(60.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        Text(
                            text = profile?.username ?: if (isEnglish) "User" else "Uživatel",
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = profile?.email ?: "",
                            color = OmnisCyan,
                            fontSize = 14.sp,
                            fontFamily = FontFamily.Monospace
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        val isAdminRole = profile?.role?.contains("ADMIN", ignoreCase = true) == true
                        val badgeColor = if (isAdminRole) OmnisAmber else OmnisEmerald
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = OmnisBgDark,
                            border = androidx.compose.foundation.BorderStroke(1.dp, badgeColor.copy(alpha = 0.55f)),
                            modifier = Modifier.testTag("profile_role_badge")
                        ) {
                            Text(
                                text = "ROLE: ${profile?.role ?: if (isEnglish) "STANDARD" else "BĚŽNÝ UŽIVATEL"}",
                                color = badgeColor,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }

                saveStatusMessage?.let { status ->
                    Surface(
                        color = OmnisEmerald.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(10.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, OmnisEmerald.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("profile_save_status")
                    ) {
                        Text(
                            text = status,
                            color = OmnisEmerald,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = OmnisPanelDark,
                    border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark)
                ) {
                    Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (isEnglish) "PERSONAL DETAILS" else "OSOBNÍ ÚDAJE",
                                color = OmnisTextMuted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f)
                            )

                            IconButton(
                                onClick = {
                                    if (isEditMode) {
                                        viewModel.updateUserProfile(UserProfileUpdate(bio = bio, avatarUrl = avatarUrl))
                                        saveStatusMessage = if (isEnglish) {
                                            "✓ Profile changes saved."
                                        } else {
                                            "✓ Změny profilu byly uloženy."
                                        }
                                    } else {
                                        saveStatusMessage = null
                                    }
                                    isEditMode = !isEditMode
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("profile_edit_button")
                            ) {
                                Icon(
                                    imageVector = if (isEditMode) Icons.Default.Save else Icons.Default.Edit,
                                    contentDescription = if (isEditMode) {
                                        if (isEnglish) "Save profile" else "Uložit profil"
                                    } else {
                                        if (isEnglish) "Edit profile" else "Upravit profil"
                                    },
                                    tint = OmnisCyan,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        if (isEditMode) {
                            OutlinedTextField(
                                value = bio,
                                onValueChange = { bio = it },
                                label = { Text(if (isEnglish) "Bio / Notes" else "O mně / Poznámky") },
                                modifier = Modifier.fillMaxWidth(),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = OmnisCyan,
                                    unfocusedBorderColor = OmnisBorderDark,
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White
                                )
                            )
                            OutlinedTextField(
                                value = avatarUrl,
                                onValueChange = { avatarUrl = it },
                                label = { Text(if (isEnglish) "Avatar image URL" else "URL profilové fotky") },
                                modifier = Modifier.fillMaxWidth(),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = OmnisCyan,
                                    unfocusedBorderColor = OmnisBorderDark,
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White
                                )
                            )
                            @OptIn(ExperimentalLayoutApi::class)
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        viewModel.updateUserProfile(UserProfileUpdate(bio = bio, avatarUrl = avatarUrl))
                                        saveStatusMessage = if (isEnglish) {
                                            "✓ Profile changes saved."
                                        } else {
                                            "✓ Změny profilu byly uloženy."
                                        }
                                        isEditMode = false
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan, contentColor = Color.Black),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .widthIn(min = 120.dp)
                                        .heightIn(min = 48.dp)
                                        .testTag("profile_save_button")
                                ) {
                                    Text(if (isEnglish) "Save" else "Uložit", fontWeight = FontWeight.Bold)
                                }
                                OutlinedButton(
                                    onClick = {
                                        bio = profile?.bio ?: ""
                                        avatarUrl = profile?.avatarUrl ?: ""
                                        saveStatusMessage = null
                                        isEditMode = false
                                    },
                                    border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .widthIn(min = 104.dp)
                                        .heightIn(min = 48.dp)
                                        .testTag("profile_cancel_edit_button")
                                ) {
                                    Text(if (isEnglish) "Cancel" else "Zrušit", color = Color.White)
                                }
                            }
                        } else {
                            ProfileInfoItem(
                                label = if (isEnglish) "Bio" else "O mně",
                                value = profile?.bio ?: if (isEnglish) "Not specified" else "Neuvedeno"
                            )
                            ProfileInfoItem(
                                label = if (isEnglish) "Date of birth" else "Datum narození",
                                value = profile?.birthDate?.let { SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(it) }
                                    ?: if (isEnglish) "Not set" else "Neuvedeno"
                            )
                            ProfileInfoItem(
                                label = if (isEnglish) "Member since" else "Členem od",
                                value = profile?.createdAt?.let { SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(it) } ?: "-"
                            )
                        }
                    }
                }

                Button(
                    onClick = { viewModel.logout() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("profile_logout_button"),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF5252).copy(alpha = 0.2f)),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFF5252))
                ) {
                    Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = null, tint = Color(0xFFFF5252))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (isEnglish) "LOG OUT" else "ODHLÁSIT SE ZE SYSTÉMU",
                        color = Color(0xFFFF5252),
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun ProfileInfoItem(label: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(text = label, color = OmnisTextMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        Text(text = value, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        HorizontalDivider(color = OmnisBorderDark.copy(alpha = 0.5f), modifier = Modifier.padding(top = 8.dp))
    }
}
