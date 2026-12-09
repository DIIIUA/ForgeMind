package com.forgemind.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.bridge.RemoteTermuxClient
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TermuxBridgeCard(
    vm: MainViewModel,
    compact: Boolean = false,
    onOpenTermuxSetup: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val client = remember { RemoteTermuxClient.get(context) }
    val status by client.status.collectAsState()
    val preparing by vm.setupPreparingTermux.collectAsState()
    val result by vm.setupTermuxResult.collectAsState()
    val sshProfiles by vm.sshProfiles.collectAsState()
    var reconnectingBridge by remember { mutableStateOf(false) }
    var sshTestBusy by remember { mutableStateOf(false) }
    var sshTestResult by remember { mutableStateOf<String?>(null) }
    val activeSshProfile = remember(sshProfiles) {
        sshProfiles.firstOrNull { it.enabled && it.isDefault }
            ?: sshProfiles.firstOrNull { it.enabled }
            ?: TermuxBridge.defaultTermuxProfile()
    }
    val openTermuxSetupAction: () -> Unit = onOpenTermuxSetup ?: { vm.openSettingsTab("TERMUX_SETUP") }
    if (compact) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = status,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall,
                color = ForgeColors.TextSecondary
            )
            Text(
                text = stringResource(R.string.termux_setup_open_short),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = ForgeColors.AccentBlue,
                modifier = Modifier
                    .clickable(onClick = openTermuxSetupAction)
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            )
        }
        return
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.daemon_status), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.daemon_scope))
            Text(result ?: status)
            sshTestResult?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (preparing || reconnectingBridge || sshTestBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
            // Strict connect order: 1. Install / connect helper -> 2. Reconnect -> 3. Test SSH
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(enabled = !preparing && !reconnectingBridge, onClick = vm::prepareTermuxForSetup) { Text(stringResource(R.string.daemon_prepare)) }
                OutlinedButton(enabled = !preparing && !reconnectingBridge, onClick = {
                    reconnectingBridge = true
                    vm.reconnectTermuxBridge {
                        reconnectingBridge = false
                    }
                }) { Text(stringResource(R.string.adb_connect)) }
                OutlinedButton(enabled = !preparing && !sshTestBusy, onClick = {
                    sshTestBusy = true
                    sshTestResult = context.getString(R.string.ssh_connecting)
                    vm.testSshConnection(activeSshProfile) { res ->
                        sshTestResult = res
                        sshTestBusy = false
                    }
                }) { Text(stringResource(R.string.conn_test_ssh)) }
                OutlinedButton(onClick = openTermuxSetupAction) {
                    Text(stringResource(R.string.settings_tab_termux_setup))
                }
            }
        }
    }
}
