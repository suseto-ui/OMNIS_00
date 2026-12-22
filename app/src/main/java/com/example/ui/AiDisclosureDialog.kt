package com.example.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.accessibility.OmnisAccessibilityHelper.accessibleButton
import com.example.accessibility.OmnisAccessibilityHelper.accessibleHeading
import com.example.ai.transparency.AiDisclosureManager
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager

/**
 * AiDisclosureDialog:
 * Povinný pop-up dialog informující uživatele před prvním předáním dat,
 * že komunikuje s algoritmickým systémem umělé inteligence, nikoliv s člověkem
 * (shoda s čl. 50 odst. 1 a 2 EU AI Act).
 */
@Composable
fun AiDisclosureDialog(
    onConfirmed: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN

    val titleText = if (isEnglish) "AI Communication Notice" else "Upozornění o AI komunikaci"
    val bodyText = if (isEnglish) {
        "In accordance with the EU Artificial Intelligence Act (EU AI Act), please note that in this interface you are interacting with an automated AI assistant rather than a human operator."
    } else {
        "V souladu s evropským nařízením o umělé inteligenci (EU AI Act) vás informujeme, že v tomto rozhraní komunikujete s automatizovaným AI asistentem, nikoliv s lidským operátorem."
    }
    val watermarkText = if (isEnglish) {
        "All AI-generated responses carry a machine-readable transparency marker indicating automated origin (Art. 50(2))."
    } else {
        "Všechny vygenerované odpovědi nesou neviditelnou strojově čitelnou značku dokládající jejich AI původ (čl. 50 odst. 2)."
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        icon = {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = if (isEnglish) "AI notice icon" else "Ikona upozornění na AI",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp)
            )
        },
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .weight(1f)
                        .accessibleHeading(titleText)
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("ai_disclosure_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = if (isEnglish) "Close notice" else "Zavřít upozornění",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = bodyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = watermarkText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    AiDisclosureManager.confirmDisclosure(context)
                    onConfirmed()
                },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("confirm_ai_disclosure_button")
                    .accessibleButton(
                        if (isEnglish) "Acknowledge AI communication and continue"
                        else "Rozumím a beru na vědomí komunikaci s AI"
                    )
            ) {
                Text(
                    text = if (isEnglish) "Acknowledge & Continue" else "Beru na vědomí a pokračovat",
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("dismiss_ai_disclosure_button")
                    .accessibleButton(if (isEnglish) "Close notice" else "Zavřít upozornění")
            ) {
                Text(if (isEnglish) "Close" else "Zavřít")
            }
        }
    )
}

