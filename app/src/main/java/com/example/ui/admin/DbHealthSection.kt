package com.example.ui.admin

import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.CloudSqlSyncManager
import com.example.data.DatabaseConfig
import com.example.data.sync.BackendReadinessStatus
import com.example.data.sync.ReadinessProbeRepository
import com.example.ui.chat.ReadinessStatusBadge
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.example.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdminDbHealthCard(
    localCount: Int,
    postgresSyncedCount: Int,
    unSyncedCount: Int,
    syncStatus: CloudSqlSyncManager.SyncStatus = CloudSqlSyncManager.SyncStatus.Idle,
    pendingOutboxCount: Int = 0,
    lastOutboxSyncTimestamp: Long? = null,
    onSyncNow: () -> Unit = {},
    onTestConnection: () -> Unit = {}
) {
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN
    val readiness by ReadinessProbeRepository.readiness.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()
    val isSyncing = syncStatus is CloudSqlSyncManager.SyncStatus.Syncing || syncStatus is CloudSqlSyncManager.SyncStatus.Connecting
    val rotation = if (isSyncing) rememberSyncSpinAngle() else 0f

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = OmnisCardDark,
        border = BorderStroke(1.dp, OmnisBorderDark),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Header: Title + Status Chip
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Default.Storage, contentDescription = null, tint = OmnisEmerald, modifier = Modifier.size(18.dp))
                    Text(
                        text = if (isEnglish) "HYBRID DATABASE (ROOM v19 + PG17)" else "HYBRIDNÍ DATABÁZE (ROOM v19 + PG17)",
                        color = OmnisEmerald,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }

                // Live Sync Status Chip
                val (chipColor, chipText, _) = when (syncStatus) {
                    is CloudSqlSyncManager.SyncStatus.Syncing -> Triple(OmnisCyan, "SYNCING…", Icons.Default.CloudSync)
                    is CloudSqlSyncManager.SyncStatus.Connecting -> Triple(OmnisAmber, "CONNECTING…", Icons.Default.CloudSync)
                    is CloudSqlSyncManager.SyncStatus.Success -> Triple(OmnisEmerald, "ONLINE", Icons.Default.CloudDone)
                    is CloudSqlSyncManager.SyncStatus.Offline -> Triple(Color(0xFFF87171), "OFFLINE (CACHED)", Icons.Default.CloudOff)
                    CloudSqlSyncManager.SyncStatus.Idle -> Triple(OmnisTextMuted, "STANDBY", Icons.Default.Storage)
                }

                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = chipColor.copy(alpha = 0.15f),
                    border = BorderStroke(1.dp, chipColor.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .background(chipColor, CircleShape)
                        )
                        Text(
                            text = chipText,
                            color = chipColor,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            softWrap = false,
                            maxLines = 1
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                DbMetricBox(
                    label = if (isEnglish) "TOTAL (ROOM)" else "CELKEM (ROOM)",
                    value = localCount.toString(),
                    color = Color.White,
                    modifier = Modifier.weight(1f)
                )
                DbMetricBox(
                    label = if (isEnglish) "PG17 SYNCED" else "PG17 SYNCHRO",
                    value = postgresSyncedCount.toString(),
                    color = OmnisEmerald,
                    modifier = Modifier.weight(1f)
                )
                DbMetricBox(
                    label = if (isEnglish) "PENDING SYNC" else "ČEKÁ NA SYNC",
                    value = unSyncedCount.toString(),
                    color = if (unSyncedCount > 0) OmnisAmber else OmnisTextMuted,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            val formattedLastSync = lastOutboxSyncTimestamp?.let {
                java.text.SimpleDateFormat("dd.MM.yyyy HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(it))
            } ?: if (isEnglish) "Awaiting first batch" else "Čeká na první dávku"

            // Connection Info Box (Sovereign Non-GCP Outbox -> PostgreSQL 17 / ElectricSQL)
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = OmnisPanelDark.copy(alpha = 0.6f),
                border = BorderStroke(1.dp, OmnisBorderDark),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            if (isEnglish) "Primary Sync Layer:" else "Primární Sync Vrstva:",
                            color = OmnisTextMuted,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text("Room Outbox -> PG17 / ElectricSQL", color = OmnisEmerald, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            if (isEnglish) "Outbox Queue:" else "Čeká v Outbox frontě:",
                            color = OmnisTextMuted,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = if (isEnglish) "$pendingOutboxCount items" else "$pendingOutboxCount položek",
                            color = if (pendingOutboxCount > 0) OmnisAmber else OmnisEmerald,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            if (isEnglish) "Last Sync:" else "Poslední synchronizace:",
                            color = OmnisTextMuted,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(formattedLastSync, color = Color.White, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("PostgreSQL 17 (Direct):", color = OmnisTextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        Text(
                            text = if (DatabaseConfig.isCloudSqlConfigured) "${DatabaseConfig.host}:${DatabaseConfig.port}" else "REST Sync Gateway",
                            color = OmnisCyan,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }

                    HorizontalDivider(color = OmnisBorderDark, modifier = Modifier.padding(vertical = 4.dp))

                    fun subsystemStatusText(v: Boolean?): Pair<String, Color> = when (v) {
                        true -> "OK" to OmnisEmerald
                        false -> "FAILED" to Color(0xFFF87171)
                        null -> (if (isEnglish) "UNVERIFIED" else "NEOVĚŘENO") to OmnisTextMuted
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Backend /readyz:", color = OmnisTextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        ReadinessStatusBadge(readiness = readiness, isEnglish = isEnglish)
                    }
                    val (dbTxt, dbCol) = subsystemStatusText(readiness.databaseHealthy)
                    val (vaultTxt, vaultCol) = subsystemStatusText(readiness.vaultLoaded)
                    val (migTxt, migCol) = subsystemStatusText(readiness.migrationsApplied)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Database:", color = OmnisTextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        Text(dbTxt, color = dbCol, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Server Vault:", color = OmnisTextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        Text(vaultTxt, color = vaultCol, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Alembic Migrations:", color = OmnisTextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        Text(migTxt, color = migCol, fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    }
                    if (readiness.legacyHealthFallbackUsed) {
                        Text(
                            text = if (isEnglish)
                                "Legacy /healthz fallback active (HTTP 404 on /readyz) — subsystems unverified."
                            else
                                "Aktivní záložní /healthz (404 na /readyz) — podsystémy neověřeny.",
                            color = OmnisAmber,
                            fontSize = 9.5.sp
                        )
                    }
                    if (readiness.status == BackendReadinessStatus.DEGRADED_503 && readiness.reasons.isNotEmpty()) {
                        Text(
                            text = "Reasons: ${readiness.reasons.joinToString(", ")}",
                            color = OmnisAmber,
                            fontSize = 9.5.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }

            // Sync Status Details
            if (syncStatus is CloudSqlSyncManager.SyncStatus.Offline) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = if (isEnglish) "⚠️ Connection state: ${syncStatus.reason}" else "⚠️ Stav spojení: ${syncStatus.reason}",
                    color = OmnisAmber,
                    fontSize = 10.sp,
                    lineHeight = 13.sp
                )
            } else if (syncStatus is CloudSqlSyncManager.SyncStatus.Success && syncStatus.syncedCount > 0) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = if (isEnglish) "✓ Last batch: ${syncStatus.syncedCount} records synced." else "✓ Poslední dávka: synchronizováno ${syncStatus.syncedCount} záznamů.",
                    color = OmnisEmerald,
                    fontSize = 10.sp
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Interactive Actions: Live Sync Now + Test Connection (min 48.dp touch targets)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onSyncNow,
                    enabled = !isSyncing,
                    colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .widthIn(min = 160.dp)
                        .heightIn(min = 48.dp)
                        .testTag("btn_live_cloudsql_sync"),
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Sync,
                        contentDescription = null,
                        tint = Color.Black,
                        modifier = Modifier
                            .size(16.dp)
                            .then(if (isSyncing) Modifier.rotate(rotation) else Modifier)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = when {
                            isSyncing && isEnglish -> "SYNCING..."
                            isSyncing -> "SYNCHRONIZUJI..."
                            isEnglish -> "FORCE SYNC (SYNC NOW)"
                            else -> "VYNUTIT SYNC (SYNC NOW)"
                        },
                        color = Color.Black,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }

                OutlinedButton(
                    onClick = {
                        coroutineScope.launch { ReadinessProbeRepository.probeReadiness() }
                        onTestConnection()
                    },
                    enabled = !isSyncing,
                    border = BorderStroke(1.dp, OmnisBorderDark),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .widthIn(min = 128.dp)
                        .heightIn(min = 48.dp)
                        .testTag("btn_test_cloudsql_conn"),
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.NetworkCheck,
                        contentDescription = null,
                        tint = OmnisCyan,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (isEnglish) "TEST CONN" else "TEST SPOJENÍ",
                        color = OmnisCyan,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = if (isEnglish) {
                    "Local Room v19 (SQLCipher AES-256) provides encrypted zero-latency primary storage. Changes queue atomically via Outbox to PostgreSQL 17."
                } else {
                    "Lokální Room v19 (SQLCipher AES-256) slouží jako šifrovaná primární vrstva s nulovou latencí. Změny se atomicky ukládají do Outboxu a replikují do PostgreSQL 17."
                },
                color = OmnisTextMuted,
                fontSize = 10.sp,
                lineHeight = 13.sp
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdminSqlCipherAndAuthCard(
    onTestProtectedApi: (withoutToken: Boolean, adminPath: Boolean) -> Unit = { _, _ -> }
) {
    val currentContext = androidx.compose.ui.platform.LocalContext.current
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = OmnisCardDark,
        border = BorderStroke(1.dp, OmnisBorderDark),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sqlcipher_auth_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = androidx.compose.material.icons.Icons.Default.Storage,
                        contentDescription = null,
                        tint = OmnisCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "SQLCIPHER AES-256 & AUTH INTERCEPTOR",
                        color = OmnisCyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }

                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = OmnisEmerald.copy(alpha = 0.15f),
                    border = BorderStroke(1.dp, OmnisEmerald.copy(alpha = 0.4f))
                ) {
                    Text(
                        text = "ENCRYPTED",
                        color = OmnisEmerald,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        softWrap = false,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            // Specs
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = OmnisPanelDark.copy(alpha = 0.6f),
                border = BorderStroke(1.dp, OmnisBorderDark),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DbSpecRow(
                        label = if (isEnglish) "Client Room DB:" else "Klient Room DB:",
                        value = "omnis_encrypted_db (SQLCipher AES-256-CBC)",
                        valueColor = Color.White
                    )
                    DbSpecRow(
                        label = if (isEnglish) "Local Encryption:" else "Lokální šifrování:",
                        value = if (isEnglish) "AES-256-CBC (Disk pages)" else "AES-256-CBC (Diskové stránky)",
                        valueColor = OmnisEmerald,
                        boldValue = true
                    )
                    DbSpecRow(
                        label = if (isEnglish) "Server Vault:" else "Server Vault:",
                        value = "AES-256-GCM / VAULT_MASTER_KEY",
                        valueColor = OmnisCyan,
                        boldValue = true
                    )
                    DbSpecRow(
                        label = if (isEnglish) "Key Management:" else "Správa klíče klienta:",
                        value = "Android KeyStore (Master Key)",
                        valueColor = OmnisCyan
                    )
                    DbSpecRow(
                        label = if (isEnglish) "User Passwords:" else "Uživatelská hesla:",
                        value = if (isEnglish) "PBKDF2WithHmacSHA256 (16B salt)" else "PBKDF2WithHmacSHA256 (16B sůl)",
                        valueColor = OmnisAmber
                    )
                    DbSpecRow(
                        label = "OkHttp Middleware:",
                        value = "JwtAuthInterceptor (Strict)",
                        valueColor = Color.White
                    )
                    DbSpecRow(
                        label = if (isEnglish) "Biometric Sensor:" else "Biometrický senzor:",
                        value = if (isEnglish) "Active (BiometricPrompt v1.2)" else "Aktivní (BiometricPrompt v1.2)",
                        valueColor = OmnisEmerald,
                        boldValue = true
                    )
                }
            }

            // Test biometrie tlačítko
            OutlinedButton(
                onClick = {
                    com.example.security.BiometricAuthenticator.authenticate(
                        context = currentContext,
                        title = if (isEnglish) "O.M.N.I.S. Biometric Test" else "O.M.N.I.S. Test Biometrie",
                        subtitle = if (isEnglish) "Sensor diagnostics in Admin Hub" else "Diagnostika senzoru v Admin Hubu",
                        callback = object : com.example.security.BiometricAuthenticator.AuthenticationCallback {
                            override fun onSuccess() {
                                val msg = if (isEnglish) "Biometric verification succeeded!" else "Biometrické ověření bylo úspěšné!"
                                android.widget.Toast.makeText(currentContext, msg, android.widget.Toast.LENGTH_SHORT).show()
                            }

                            override fun onFailure(error: String) {
                                android.widget.Toast.makeText(currentContext, error, android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                },
                border = BorderStroke(1.dp, OmnisCyan),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("btn_test_biometric_prompt")
            ) {
                Icon(
                    imageVector = Icons.Default.Fingerprint,
                    contentDescription = null,
                    tint = OmnisCyan,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isEnglish) "DIAGNOSE BIOMETRIC SENSOR" else "DIAGNOSTIKA BIOMETRICKÉHO SENZORU",
                    color = OmnisCyan,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }

            Text(
                text = if (isEnglish) "NETWORK INTERCEPTOR SIMULATION & TESTING" else "SIMULACE A TESTOVÁNÍ SÍŤOVÉHO INTERCEPTORU",
                color = OmnisTextMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Test 1: S platným tokenem
                OutlinedButton(
                    onClick = { onTestProtectedApi(false, false) },
                    border = BorderStroke(1.dp, OmnisEmerald),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .widthIn(min = 104.dp)
                        .heightIn(min = 48.dp)
                        .testTag("btn_test_with_jwt"),
                    contentPadding = PaddingValues(horizontal = 10.dp)
                ) {
                    Text(
                        text = if (isEnglish) "VALID JWT" else "S PLATNÝM JWT",
                        color = OmnisEmerald,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }

                // Test 2: Bez tokenu (vyvolá 401 a odhlášení na login)
                Button(
                    onClick = { onTestProtectedApi(true, false) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0x33FF5252)),
                    border = BorderStroke(1.dp, Color(0xFFFF5252)),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .widthIn(min = 104.dp)
                        .heightIn(min = 48.dp)
                        .testTag("btn_test_without_jwt"),
                    contentPadding = PaddingValues(horizontal = 10.dp)
                ) {
                    Text(
                        text = if (isEnglish) "NO JWT (401)" else "BEZ JWT (401)",
                        color = Color(0xFFFF5252),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }

                // Test 3: Admin endpoint
                OutlinedButton(
                    onClick = { onTestProtectedApi(false, true) },
                    border = BorderStroke(1.dp, OmnisAmber),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .widthIn(min = 104.dp)
                        .heightIn(min = 48.dp)
                        .testTag("btn_test_admin_jwt"),
                    contentPadding = PaddingValues(horizontal = 10.dp)
                ) {
                    Text(
                        text = if (isEnglish) "ADMIN ROUTE" else "ADMIN TRASA",
                        color = OmnisAmber,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Text(
                text = if (isEnglish) {
                    "When unauthorized access (missing/expired JWT) is detected, the interceptor returns HTTP 401/403 and triggers immediate sign-out."
                } else {
                    "Při detekci neautorizovaného přístupu (chybějící/expirovaný JWT) interceptor vrátí lokální HTTP 401/403 a okamžitě vyvolá odhlášení do přihlašovací obrazovky."
                },
                color = OmnisTextMuted,
                fontSize = 9.sp,
                lineHeight = 12.sp
            )
        }
    }
}

@Composable
private fun DbSpecRow(
    label: String,
    value: String,
    valueColor: Color,
    boldValue: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            color = OmnisTextMuted,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(0.44f)
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = 10.sp,
            fontWeight = if (boldValue) FontWeight.Bold else FontWeight.Normal,
            fontFamily = FontFamily.Monospace,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(0.56f)
        )
    }
}

@Composable
private fun rememberSyncSpinAngle(): Float {
    val rotation by rememberInfiniteTransition(label = "sync_spin").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sync_spin_anim"
    )
    return rotation
}
