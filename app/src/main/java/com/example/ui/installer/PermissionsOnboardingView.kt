package com.example.ui.installer

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import com.example.system.PermissionItemStatus
import com.example.system.SystemPermissionManager
import com.example.ui.theme.*

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}

@Composable
fun PermissionsOnboardingView(
    onInstallationComplete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    var permissionsList by remember {
        mutableStateOf(SystemPermissionManager.getPermissionsOverview(context))
    }
    var requestedBefore by remember { mutableStateOf(setOf<String>()) }
    var rationaleTarget by remember { mutableStateOf<PermissionItemStatus?>(null) }
    var settingsTarget by remember { mutableStateOf<PermissionItemStatus?>(null) }

    fun refreshPermissions() {
        permissionsList = SystemPermissionManager.getPermissionsOverview(context)
    }

    fun handlePermissionResult(permission: String, granted: Boolean) {
        requestedBefore = requestedBefore + permission
        refreshPermissions()
        if (!granted) {
            val shouldShowRationale = activity?.let {
                ActivityCompat.shouldShowRequestPermissionRationale(it, permission)
            } ?: false
            val item = permissionsList.find { it.permissionKey == permission }
            if (item != null) {
                if (shouldShowRationale) {
                    rationaleTarget = item
                } else {
                    settingsTarget = item
                }
            }
        }
    }

    // Camera Permission Launcher
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        handlePermissionResult(Manifest.permission.CAMERA, granted)
    }

    // Microphone Permission Launcher
    val audioLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        handlePermissionResult(Manifest.permission.RECORD_AUDIO, granted)
    }

    // Notifications Permission Launcher
    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            handlePermissionResult(Manifest.permission.POST_NOTIFICATIONS, granted)
        } else {
            refreshPermissions()
        }
    }

    fun launchPermission(permissionKey: String) {
        when (permissionKey) {
            Manifest.permission.CAMERA -> cameraLauncher.launch(Manifest.permission.CAMERA)
            Manifest.permission.RECORD_AUDIO -> audioLauncher.launch(Manifest.permission.RECORD_AUDIO)
            Manifest.permission.POST_NOTIFICATIONS, "android.permission.POST_NOTIFICATIONS" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
    }

    fun requestWithFlow(item: PermissionItemStatus) {
        val perm = item.permissionKey
        val shouldShowRationale = activity?.let {
            ActivityCompat.shouldShowRequestPermissionRationale(it, perm)
        } ?: false
        when {
            shouldShowRationale -> rationaleTarget = item
            perm in requestedBefore -> settingsTarget = item
            else -> launchPermission(perm)
        }
    }

    rationaleTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { rationaleTarget = null },
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = target.title, modifier = Modifier.weight(1f))
                    IconButton(
                        onClick = { rationaleTarget = null },
                        modifier = Modifier.testTag("perm_rationale_close_button")
                    ) {
                        Icon(imageVector = Icons.Default.Close, contentDescription = "Zavřít dialog")
                    }
                }
            },
            text = { Text(text = target.description) },
            confirmButton = {
                TextButton(
                    onClick = {
                        rationaleTarget = null
                        launchPermission(target.permissionKey)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Povolit")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { rationaleTarget = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Zrušit")
                }
            }
        )
    }

    settingsTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { settingsTarget = null },
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = "Oprávnění trvale zamítnuto", modifier = Modifier.weight(1f))
                    IconButton(
                        onClick = { settingsTarget = null },
                        modifier = Modifier.testTag("perm_settings_close_button")
                    ) {
                        Icon(imageVector = Icons.Default.Close, contentDescription = "Zavřít dialog")
                    }
                }
            },
            text = { Text(text = "Pro funkci \"${target.title}\" povolte oprávnění v systémovém nastavení aplikace.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        settingsTarget = null
                        openAppSettings(context)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Otevřít nastavení")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { settingsTarget = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Zavřít")
                }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(OmnisBgDark)
            .navigationBarsPadding()
            .imePadding()
            .padding(16.dp)
            .testTag("permissions_installer_container")
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Shield,
                contentDescription = null,
                tint = OmnisCyan,
                modifier = Modifier.size(28.dp)
            )
            Column {
                Text(
                    text = "PRŮVODCE SYSTÉMOVÝMI OPRÁVNĚNÍMI",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = "SYSTÉMOVÁ POVOLENÍ & BEZPEČNOSTNÍ PROTOKOL",
                    color = OmnisTextMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Info Banner
        Card(
            colors = CardDefaults.cardColors(containerColor = OmnisPanelDark),
            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.4f)),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = OmnisEmerald,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Aplikace O.M.N.I.S. plně respektuje soukromí a zásady Google Play. Runtime oprávnění slouží výhradně pro OCR kameru, hlasový vstup a notifikace; obrázky z galerie vybírá systémový Photo Picker bez plošných oprávnění.",
                    color = OmnisTextLight,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Permissions Checklist
        Text(
            text = "KONTROLNÍ SEZNAM SYSTÉMOVÝCH POVOLENÍ:",
            color = OmnisCyan,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )

        Spacer(modifier = Modifier.height(8.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(permissionsList, key = { it.permissionKey }) { item ->
                PermissionCardItem(
                    item = item,
                    onRequestPermission = { requestWithFlow(item) }
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Battery Optimization Banner
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = OmnisPanelDark,
            border = androidx.compose.foundation.BorderStroke(1.dp, OmnisBorderDark),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = SystemPermissionManager.getBatteryOptimizationStatus(context),
                    color = OmnisTextMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = OmnisEmerald.copy(alpha = 0.2f)
                ) {
                    Text(
                        text = "OPTIMÁLNÍ",
                        color = OmnisEmerald,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Complete Installation Button
        Button(
            onClick = onInstallationComplete,
            colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("finish_installation_button")
        ) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = Color.Black,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "DOKONČIT INSTALACI A SPUSTIT O.M.N.I.S.",
                color = Color.Black,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
private fun PermissionCardItem(
    item: PermissionItemStatus,
    onRequestPermission: () -> Unit
) {
    val badgeColor = if (item.isGranted) OmnisEmerald else OmnisAmber
    val isRuntimeRequestable = item.permissionKey == Manifest.permission.CAMERA ||
        item.permissionKey == Manifest.permission.RECORD_AUDIO ||
        item.permissionKey.contains("POST_NOTIFICATIONS")

    Card(
        colors = CardDefaults.cardColors(containerColor = OmnisPanelDark),
        border = androidx.compose.foundation.BorderStroke(1.dp, badgeColor.copy(alpha = 0.4f)),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("perm_item_${item.permissionKey}")
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = when (item.permissionKey) {
                            Manifest.permission.CAMERA -> Icons.Default.CameraAlt
                            Manifest.permission.RECORD_AUDIO -> Icons.Default.Mic
                            Manifest.permission.POST_NOTIFICATIONS, "android.permission.POST_NOTIFICATIONS" -> Icons.Default.Notifications
                            else -> Icons.Default.Shield
                        },
                        contentDescription = null,
                        tint = badgeColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = item.title,
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = "KATEGORIE: ${item.category}",
                            color = OmnisTextMuted,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = badgeColor.copy(alpha = 0.2f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, badgeColor)
                ) {
                    Text(
                        text = if (item.isGranted) "SCHVÁLENO" else "VYŽADOVÁNO",
                        color = badgeColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = item.description,
                color = OmnisTextMuted,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )

            if (!item.isGranted && isRuntimeRequestable) {
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = onRequestPermission,
                    colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan),
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("request_perm_button_${item.permissionKey}")
                ) {
                    Text(
                        text = "POVOLIT OPRÁVNĚNÍ",
                        color = Color.Black,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
