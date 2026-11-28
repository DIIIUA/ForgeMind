package com.forgemind.app.ui.screens.settings

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.forgemind.app.R
import com.forgemind.app.setup.*
import com.forgemind.app.ui.theme.ForgeColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LocalAdbSetupCard() {
    if (Build.VERSION.SDK_INT < 30) return
    val context = LocalContext.current
    val client = remember { LocalAdb.get(context) }
    val state by client.state.collectAsState()
    val scope = rememberCoroutineScope()
    var manual by remember { mutableStateOf(false) }
    var pairPort by remember { mutableStateOf("") }
    var connectPort by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf(SetupGrant.OVERLAY, SetupGrant.ACCESSIBILITY, SetupGrant.SECURE_SETTINGS, SetupGrant.TERMUX_COMMAND)) }
    fun begin() { context.startForegroundService(Intent(context, AdbPairingService::class.java)) }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) begin() else manual = true }
    Card(
        colors = CardDefaults.cardColors(containerColor = ForgeColors.SurfaceCard),
        border = BorderStroke(
            1.dp,
            if (state.connected) ForgeColors.AccentEmerald.copy(alpha = 0.45f) else ForgeColors.BorderSubtle
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    stringResource(R.string.adb_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = ForgeColors.TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                SetupStatusPill(
                    ok = state.connected,
                    label = stringResource(
                        when {
                            state.connected -> R.string.setup_enabled
                            state.paired -> R.string.adb_pair
                            else -> R.string.adb_not_paired
                        }
                    )
                )
            }
            Text(
                stringResource(R.string.adb_intro),
                style = MaterialTheme.typography.bodySmall,
                color = ForgeColors.TextSecondary
            )
            Text(
                stringResource(if (state.connected) R.string.adb_connected else if (state.paired) R.string.adb_paired else R.string.adb_not_paired),
                style = MaterialTheme.typography.bodySmall,
                color = if (state.connected) ForgeColors.AccentEmerald else ForgeColors.TextPrimary
            )
            if (state.message.isNotBlank()) {
                Text(state.message, style = MaterialTheme.typography.bodySmall, color = ForgeColors.TextSecondary)
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(onClick = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                        .onFailure {
                            runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
                        }
                }) {
                    Text(stringResource(R.string.adb_developer_settings))
                }
                Button(enabled = !state.busy, onClick = {
                    if (Build.VERSION.SDK_INT >= 33 && !NotificationManagerCompat.from(context).areNotificationsEnabled())
                        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else begin()
                }) { Text(stringResource(R.string.adb_pair_notification)) }
                OutlinedButton(enabled = !state.busy, onClick = { scope.launch { client.connect() } }) {
                    Text(stringResource(R.string.adb_connect))
                }
            }
            TextButton(onClick = { manual = !manual }) { Text(stringResource(R.string.adb_manual_ports)) }
            if (manual) {
                Text(
                    stringResource(R.string.adb_split_screen),
                    style = MaterialTheme.typography.bodySmall,
                    color = ForgeColors.TextSecondary
                )
                OutlinedTextField(pairPort, { pairPort = it }, label = { Text(stringResource(R.string.adb_pair_port)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(code, { code = it }, label = { Text(stringResource(R.string.adb_code)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(enabled = !state.busy, onClick = {
                    val p = runCatching { LocalAdbPolicy.port(pairPort) }.getOrNull()
                    val c = runCatching { LocalAdbPolicy.pairingCode(code) }.getOrNull()
                    error = p == null || c == null
                    if (!error) { code = ""; scope.launch { client.pair(p!!, c!!) } }
                }) { Text(stringResource(R.string.adb_pair)) }
                OutlinedTextField(connectPort, { connectPort = it }, label = { Text(stringResource(R.string.adb_connect_port)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedButton(enabled = !state.busy, onClick = {
                    val p = runCatching { LocalAdbPolicy.port(connectPort) }.getOrNull()
                    error = p == null
                    if (p != null) scope.launch { client.connect(p) }
                }) { Text(stringResource(R.string.adb_connect)) }
                if (error) Text(stringResource(R.string.adb_invalid_input), color = ForgeColors.DangerRed, style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider(color = ForgeColors.Divider)
            val labels = listOf(R.string.setup_overlay, R.string.setup_screen_control, R.string.adb_secure_settings,
                R.string.adb_termux_commands, R.string.setup_microphone, R.string.setup_notifications, R.string.setup_storage, R.string.setup_battery)
            SetupGrant.entries.forEachIndexed { i, grant ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(grant in selected, enabled = !state.busy, onCheckedChange = { selected = if (it) selected + grant else selected - grant })
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(labels[i]), color = ForgeColors.TextPrimary)
                        state.results[grant]?.let {
                            Text(
                                stringResource(if (it) R.string.setup_enabled else R.string.setup_not_enabled),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (it) ForgeColors.AccentEmerald else ForgeColors.AccentAmber
                            )
                        }
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(enabled = state.connected && !state.busy && selected.isNotEmpty(), onClick = { scope.launch { client.grant(selected) } }) {
                    Text(stringResource(R.string.adb_apply))
                }
                if (state.connected) {
                    TextButton(onClick = client::disconnect) { Text(stringResource(R.string.adb_disconnect)) }
                }
            }
        }
    }
}
