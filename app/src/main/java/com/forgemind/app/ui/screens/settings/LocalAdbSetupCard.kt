package com.forgemind.app.ui.screens.settings

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.forgemind.app.R
import com.forgemind.app.setup.*
import com.forgemind.app.ui.theme.ForgeColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LocalAdbSetupCard(
    permissionAuthState: PermissionAuthState? = null,
    onRequestA11yDisclosure: (() -> Unit)? = null,
    onGrantsUpdated: (() -> Unit)? = null
) {
    if (Build.VERSION.SDK_INT < 30) return

    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.adb_title), initiallyExpanded = false) {
    val context = LocalContext.current
    val client = remember { LocalAdb.get(context) }
    val state by client.state.collectAsState()
    val scope = rememberCoroutineScope()
    var manual by remember { mutableStateOf(false) }
    var pairPort by remember { mutableStateOf("") }
    var connectPort by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var allowNeverGranted by remember { mutableStateOf(false) }

    val eligibleFromRegistry = remember(permissionAuthState) {
        permissionAuthState?.let {
            PermissionAuthPolicy.eligibleForAdbRecovery(SetupGrant.entries.toSet(), it)
        }
    }

    var selected by remember(eligibleFromRegistry) {
        mutableStateOf(
            if (eligibleFromRegistry != null) {
                eligibleFromRegistry.ifEmpty { emptySet() }
            } else {
                setOf(SetupGrant.OVERLAY, SetupGrant.ACCESSIBILITY, SetupGrant.SECURE_SETTINGS, SetupGrant.TERMUX_COMMAND)
            }
        )
    }

    fun begin() {
        runCatching { context.startForegroundService(Intent(context, AdbPairingService::class.java)) }
            .onFailure { manual = true }
    }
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
                    stringResource(if (permissionAuthState != null) R.string.perm_rec_adb_section_title else R.string.adb_title),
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
                            state.paired -> R.string.adb_paired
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
            if (permissionAuthState != null) {
                Text(
                    stringResource(R.string.perm_rec_adb_manual_only_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = ForgeColors.AccentText
                )
            }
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
                    val notifEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
                    when {
                        !notifEnabled && Build.VERSION.SDK_INT >= 33 ->
                            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                        !notifEnabled -> manual = true
                        else -> begin()
                    }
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
                OutlinedTextField(
                    pairPort,
                    { pairPort = it.filter(Char::isDigit).take(5) },
                    label = { Text(stringResource(R.string.adb_pair_port)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    code,
                    { code = it.filter(Char::isDigit).take(6) },
                    label = { Text(stringResource(R.string.adb_code)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(enabled = !state.busy, onClick = {
                    val p = runCatching { LocalAdbPolicy.port(pairPort) }.getOrNull()
                    val c = runCatching { LocalAdbPolicy.pairingCode(code) }.getOrNull()
                    error = p == null || c == null
                    if (!error) {
                        scope.launch {
                            if (client.pair(p!!, c!!)) {
                                code = ""
                            }
                        }
                    }
                }) { Text(stringResource(R.string.adb_pair)) }
                OutlinedTextField(
                    connectPort,
                    { connectPort = it.filter(Char::isDigit).take(5) },
                    label = { Text(stringResource(R.string.adb_connect_port)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(enabled = !state.busy, onClick = {
                    val p = runCatching { LocalAdbPolicy.port(connectPort) }.getOrNull()
                    error = p == null
                    if (p != null) scope.launch { client.connect(p) }
                }) { Text(stringResource(R.string.adb_connect)) }
                if (error) Text(stringResource(R.string.adb_invalid_input), color = ForgeColors.DangerRed, style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider(color = ForgeColors.Divider)

            if (permissionAuthState != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = allowNeverGranted,
                        enabled = !state.busy,
                        onCheckedChange = { checked ->
                            allowNeverGranted = checked
                            if (!checked && eligibleFromRegistry != null) {
                                selected = selected.filter { it in eligibleFromRegistry }.toSet()
                            }
                        }
                    )
                    Text(
                        stringResource(R.string.perm_rec_adb_show_all_toggle),
                        style = MaterialTheme.typography.bodySmall,
                        color = ForgeColors.TextSecondary
                    )
                }
            }

            SetupGrant.entries.forEach { grant ->
                val isEligible = eligibleFromRegistry == null || grant in eligibleFromRegistry || allowNeverGranted
                val a11yBlockedByDisclosure = grant == SetupGrant.ACCESSIBILITY &&
                    permissionAuthState != null && !permissionAuthState.hasAccessibilityDisclosure
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = grant in selected && isEligible && !a11yBlockedByDisclosure,
                        enabled = !state.busy && isEligible && !a11yBlockedByDisclosure,
                        onCheckedChange = { checked ->
                            selected = if (checked) selected + grant else selected - grant
                        }
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(grant.titleRes()),
                            color = if (isEligible && !a11yBlockedByDisclosure) ForgeColors.TextPrimary else ForgeColors.TextTertiary
                        )
                        if (a11yBlockedByDisclosure) {
                            Text(
                                stringResource(R.string.perm_rec_adb_needs_disclosure),
                                style = MaterialTheme.typography.bodySmall,
                                color = ForgeColors.AccentAmber
                            )
                            onRequestA11yDisclosure?.let { openDisclosure ->
                                TextButton(
                                    onClick = openDisclosure,
                                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp)
                                ) {
                                    Text(stringResource(R.string.setup_configure), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        } else {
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
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val effectiveSelected = selected.filter { grant ->
                    val eligible = eligibleFromRegistry == null || grant in eligibleFromRegistry || allowNeverGranted
                    val a11yAllowed = grant != SetupGrant.ACCESSIBILITY ||
                        permissionAuthState == null || permissionAuthState.hasAccessibilityDisclosure
                    eligible && a11yAllowed
                }.toSet()
                Button(
                    enabled = state.connected && !state.busy && effectiveSelected.isNotEmpty(),
                    onClick = {
                        scope.launch {
                            client.grant(effectiveSelected)
                            onGrantsUpdated?.invoke()
                        }
                    }
                ) {
                    Text(stringResource(R.string.adb_apply))
                }
                if (state.connected) {
                    TextButton(onClick = client::disconnect) { Text(stringResource(R.string.adb_disconnect)) }
                }
            }
        }
    }

    }
}
