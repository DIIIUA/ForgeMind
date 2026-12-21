package com.forgemind.app.ui.screens.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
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
import com.forgemind.app.R
import com.forgemind.app.bridge.RemoteTermuxClient
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.setup.SetupMode
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeType

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TermuxSetupCard(
    vm: MainViewModel,
    autoTriggerOnWizard: Boolean = false
) {
    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.settings_section_termux), initiallyExpanded = autoTriggerOnWizard) {

    val context = LocalContext.current
    val resume = resumeRevision()
    var revision by remember { mutableIntStateOf(0) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { revision++ }
    val installed = remember(resume) { runCatching { context.packageManager.getPackageInfo("com.termux", 0) }.isSuccess }
    val granted = remember(resume, revision) { vm.isTermuxIntentReady() }
    val progress by vm.setupWizard.progress.collectAsState()
    val preparing by vm.setupPreparingTermux.collectAsState()
    val preparationResult by vm.setupTermuxResult.collectAsState()
    val sshProfiles by vm.sshProfiles.collectAsState()
    val remoteClient = remember(context) { RemoteTermuxClient.get(context) }
    val remoteStatus by remoteClient.status.collectAsState()
    val remoteConnected by remoteClient.connected.collectAsState()
    val shortcutState by vm.shortcutRunState.collectAsState()
    val helperDiagOk = shortcutState.diagnostics[com.forgemind.app.setup.ConnectionTarget.TERMUX_HELPER]?.status ==
        com.forgemind.app.setup.ConnectionNodeStatus.OK
    val bridgeReady = remoteConnected || helperDiagOk || com.forgemind.app.BuildConfig.TERMUX_PLUGIN
    var reconnectingBridge by remember { mutableStateOf(false) }
    var sshTestBusy by remember { mutableStateOf(false) }
    var sshTestResult by remember { mutableStateOf<String?>(null) }
    val activeSshProfile = remember(sshProfiles) {
        sshProfiles.firstOrNull { it.enabled && it.isDefault }
            ?: sshProfiles.firstOrNull { it.enabled }
            ?: TermuxBridge.defaultTermuxProfile()
    }

    LaunchedEffect(autoTriggerOnWizard, progress.mode, installed, granted) {
        if (autoTriggerOnWizard && progress.mode == SetupMode.AUTOMATIC && installed && granted && !vm.setupWizard.preparationAttempted) {
            vm.prepareTermuxForSetup()
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = ForgeColors.SurfaceCard),
        border = BorderStroke(
            1.dp,
            if (bridgeReady || granted) ForgeColors.AccentEmerald.copy(alpha = 0.4f) else ForgeColors.BorderSubtle
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Termux", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = ForgeColors.TextPrimary)
                SetupStatusPill(
                    ok = bridgeReady || (installed && granted),
                    label = when {
                        bridgeReady -> stringResource(R.string.setup_termux_bridge_ready)
                        installed && granted -> stringResource(R.string.setup_enabled)
                        installed -> stringResource(R.string.setup_not_enabled)
                        else -> stringResource(R.string.setup_not_installed)
                    }
                )
            }
            Text(
                stringResource(if (installed) R.string.setup_termux_present else R.string.setup_termux_missing),
                style = MaterialTheme.typography.bodySmall,
                color = ForgeColors.TextSecondary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(onClick = {
                    val fallbackUrl = if (com.forgemind.app.BuildConfig.PLAY_STORE_BUILD) {
                        "https://termux.dev/"
                    } else {
                        "https://github.com/termux/termux-app#installation"
                    }
                    val intent = context.packageManager.getLaunchIntentForPackage("com.termux")
                        ?: Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl))
                    openSettings(context, vm, intent)
                }) { Text(stringResource(if (installed) R.string.setup_open_termux else R.string.setup_get_termux)) }
            }
            if (installed) {
                Text(
                    stringResource(if (granted) R.string.setup_termux_granted else R.string.setup_termux_permission_needed),
                    color = if (granted) ForgeColors.AccentEmerald else ForgeColors.AccentAmber,
                    style = MaterialTheme.typography.bodySmall
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(onClick = { request.launch("com.termux.permission.RUN_COMMAND") }) {
                        Text(stringResource(R.string.setup_termux_grant))
                    }
                    TextButton(onClick = { openSettings(context, vm, appSettings(context)) }) {
                        Text(stringResource(R.string.setup_app_settings))
                    }
                }
                Text(
                    stringResource(R.string.setup_termux_external),
                    style = MaterialTheme.typography.bodySmall,
                    color = ForgeColors.TextSecondary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(onClick = {
                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(
                            ClipData.newPlainText(
                                "Termux",
                                "mkdir -p ~/.termux && printf '\\nallow-external-apps = true\\n' >> ~/.termux/termux.properties"
                            )
                        )
                        vm.showToast(context.getString(R.string.copied_to_clipboard))
                    }) { Text(stringResource(R.string.setup_copy_permission_command)) }
                    TextButton(onClick = { openSettings(context, vm, appSettings(context, "com.termux")) }) {
                        Text(stringResource(R.string.setup_termux_background))
                    }
                }
                HorizontalDivider(color = ForgeColors.Divider)
                Text(
                    stringResource(R.string.daemon_scope),
                    style = MaterialTheme.typography.bodySmall,
                    color = ForgeColors.TextSecondary
                )
                if (preparing || reconnectingBridge || sshTestBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    text = preparationResult ?: remoteStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = ForgeColors.TextPrimary
                )
                sshTestResult?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = ForgeColors.AccentText)
                }
                if (!preparing && preparationResult == null && vm.setupWizard.preparationAttempted) {
                    Text(
                        stringResource(R.string.setup_install_unknown),
                        style = MaterialTheme.typography.bodySmall,
                        color = ForgeColors.TextSecondary
                    )
                }
                // Strict connect order: 1. Install / connect helper -> 2. Reconnect -> 3. Test SSH
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = vm::prepareTermuxForSetup,
                        enabled = granted && !preparing && !reconnectingBridge
                    ) {
                        Text(stringResource(if (preparing) R.string.setup_preparing else R.string.daemon_prepare))
                    }
                    OutlinedButton(
                        enabled = granted && !preparing && !reconnectingBridge,
                        onClick = {
                            reconnectingBridge = true
                            vm.reconnectTermuxBridge {
                                revision++
                                reconnectingBridge = false
                            }
                        }
                    ) {
                        Text(stringResource(R.string.adb_connect))
                    }
                    OutlinedButton(
                        enabled = !preparing && !sshTestBusy,
                        onClick = {
                            sshTestBusy = true
                            sshTestResult = context.getString(R.string.ssh_connecting)
                            vm.testSshConnection(activeSshProfile) { res ->
                                sshTestResult = res
                                sshTestBusy = false
                                revision++
                            }
                        }
                    ) {
                        Text(stringResource(R.string.conn_test_ssh))
                    }
                }
            }
        }
    }

    }
}

@Composable
internal fun TermuxAndAdbSettingsPane(
    vm: MainViewModel,
    onOpenEnvironments: () -> Unit
) {
    val context = LocalContext.current
    val authState by vm.permissionAuthState.collectAsState()
    var showA11yDisclosure by remember { mutableStateOf(false) }

    if (showA11yDisclosure) {
        com.forgemind.app.ui.components.AccessibilityDisclosureDialog(
            onAccept = {
                showA11yDisclosure = false
                vm.recordAccessibilityDisclosureAccepted()
                com.forgemind.app.accessibility.ForgeAccessibilityService.openAccessibilitySettings(context)
            },
            onDecline = { showA11yDisclosure = false }
        )
    }

    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.settings_section_quick_help)) {
        Text(
            text = stringResource(R.string.termux_setup_pane_intro),
            fontSize = ForgeType.Caption,
            color = ForgeColors.TextSecondary,
            modifier = Modifier.padding(12.dp)
        )
    }

    TermuxSetupCard(vm = vm, autoTriggerOnWizard = false)

    if (Build.VERSION.SDK_INT >= 30) {
        LocalAdbSetupCard(
            permissionAuthState = authState,
            onRequestA11yDisclosure = { showA11yDisclosure = true },
            onGrantsUpdated = { vm.observeSystemPermissions() }
        )
    } else {
        Card(
            colors = CardDefaults.cardColors(containerColor = ForgeColors.SurfaceCard),
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.adb_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = ForgeColors.TextPrimary
                )
                Text(
                    stringResource(R.string.termux_setup_adb_android11_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = ForgeColors.TextSecondary
                )
            }
        }
    }

    OutlinedButton(
        onClick = onOpenEnvironments,
        modifier = Modifier.fillMaxWidth()
    ) {
        Icon(FmIcons.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.termux_setup_open_envs_btn))
    }
}
