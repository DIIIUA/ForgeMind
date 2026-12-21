package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.backup.BackupPhase
import com.forgemind.app.ui.MainViewModel
import java.text.DateFormat
import java.util.Date

@Composable
internal fun WebDavBackupControls(vm: MainViewModel) {
    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.webdav_title), initiallyExpanded = false) {

    val config by vm.webDavBackupConfig.collectAsState()
    val status by vm.webDavBackupStatus.collectAsState()
    val busy by vm.webDavSettingsBusy.collectAsState()
    val running by vm.webDavBackupRunning.collectAsState()
    val restoring by vm.archiveBusy.collectAsState()
    var draft by remember(config.revision) { mutableStateOf(config) }
    var password by remember { mutableStateOf("") }
    DisposableEffect(Unit) { onDispose { password = "" } }
    val draftTargetKey = remember(draft.directoryUrl, draft.username) { draft.targetKey() }
    val savedTargetKey = remember(config.directoryUrl, config.username) { config.targetKey() }
    fun save(runNow: Boolean) {
        vm.configureWebDavBackup(draft, password.takeIf { it.isNotEmpty() }, runNow)
        password = ""
    }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.webdav_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.webdav_description), style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(value = draft.directoryUrl, onValueChange = { draft = draft.copy(directoryUrl = it) },
                label = { Text(stringResource(R.string.webdav_directory)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = draft.username, onValueChange = { draft = draft.copy(username = it) },
                label = { Text(stringResource(R.string.webdav_username)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            com.forgemind.app.ui.components.SecretOutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text(stringResource(R.string.webdav_password)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.webdav_enabled), Modifier.weight(1f))
                Switch(checked = draft.enabled, onCheckedChange = { draft = draft.copy(enabled = it) })
            }
            Text(stringResource(R.string.webdav_interval))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (hours in listOf(6, 12, 24, 168)) FilterChip(selected = draft.intervalHours == hours,
                    onClick = { draft = draft.copy(intervalHours = hours) }, label = { Text(stringResource(R.string.webdav_hours_fmt, hours)) })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.webdav_unmetered), Modifier.weight(1f))
                Switch(checked = draft.wifiOnly, onCheckedChange = { draft = draft.copy(wifiOnly = it) })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.webdav_charging), Modifier.weight(1f))
                Switch(checked = draft.chargingOnly, onCheckedChange = { draft = draft.copy(chargingOnly = it) })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = !busy, onClick = { save(false) }) { Text(stringResource(R.string.webdav_save)) }
                OutlinedButton(enabled = !busy && !running && draft.directoryUrl.isNotBlank(), onClick = { save(true) }) {
                    Text(stringResource(R.string.webdav_run_now))
                }
            }
            val phaseLabel = when(status.phase) {
                BackupPhase.IDLE -> if(config.enabled) R.string.webdav_scheduled else R.string.webdav_disabled
                BackupPhase.QUEUED -> R.string.webdav_queued
                BackupPhase.BUILDING -> R.string.webdav_building
                BackupPhase.UPLOADING -> R.string.webdav_uploading
                BackupPhase.VERIFYING -> R.string.webdav_verifying
                BackupPhase.SUCCEEDED -> R.string.webdav_succeeded
                BackupPhase.FAILED -> R.string.webdav_failed
                BackupPhase.CANCELLED -> R.string.webdav_cancelled
            }
            val staleActive = !running && status.phase in setOf(BackupPhase.BUILDING, BackupPhase.UPLOADING, BackupPhase.VERIFYING)
            Text(stringResource(if(staleActive) R.string.webdav_inactive_run else phaseLabel), style = MaterialTheme.typography.bodyMedium)
            if (status.error.isNotEmpty()) Text(status.error, color = MaterialTheme.colorScheme.error)
            if (status.lastSuccessAt > 0) Text(stringResource(R.string.webdav_last_success_fmt,
                DateFormat.getDateTimeInstance().format(Date(status.lastSuccessAt)),
                if (status.bytes > 0L) maxOf(1L, status.bytes / 1024L) else 0L), style = MaterialTheme.typography.bodySmall)
            if (status.warningCount > 0) Text(stringResource(R.string.webdav_warnings_fmt, status.warningCount), color = MaterialTheme.colorScheme.error)
            OutlinedButton(enabled = !restoring && !running && status.remoteFile.isNotBlank() &&
                draftTargetKey == savedTargetKey && status.targetKey == savedTargetKey, onClick = vm::restoreLastWebDavBackup) {
                Text(stringResource(R.string.webdav_restore_last))
            }
            TextButton(enabled = !busy && !running && draftTargetKey == savedTargetKey, onClick = vm::forgetWebDavPassword) { Text(stringResource(R.string.webdav_forget_password)) }
            if (busy || running || restoring) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }

    }
}
