package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.backup.BackupPhase
import com.forgemind.app.ui.MainViewModel
import java.text.DateFormat
import java.util.Date

@Composable
internal fun LocalBackupControls(vm: MainViewModel) {
    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.local_backup_title), initiallyExpanded = false) {

    val config by vm.localBackupConfig.collectAsState()
    val status by vm.localBackupStatus.collectAsState()
    val copies by vm.localBackupCopies.collectAsState()
    val running by vm.localBackupRunning.collectAsState()
    val saving by vm.localBackupSettingsBusy.collectAsState()
    val restoring by vm.archiveBusy.collectAsState()
    var draft by remember(config.revision) { mutableStateOf(config) }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.local_backup_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.local_backup_description), style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.local_backup_enabled), Modifier.weight(1f))
                Switch(checked = draft.enabled, onCheckedChange = { draft = draft.copy(enabled = it) }, enabled = !saving)
            }
            Text(stringResource(R.string.local_backup_interval))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (hours in listOf(1, 6, 12, 24, 168)) FilterChip(selected = draft.intervalHours == hours,
                    onClick = { draft = draft.copy(intervalHours = hours) }, enabled = !saving,
                    label = { Text(stringResource(R.string.webdav_hours_fmt, hours)) })
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = !saving, onClick = { vm.configureLocalBackup(draft) }) {
                    Text(stringResource(R.string.webdav_save))
                }
                OutlinedButton(enabled = !saving && !running, onClick = vm::createLocalBackup) {
                    Text(stringResource(R.string.local_backup_create))
                }
            }
            val label = when {
                running -> R.string.local_backup_building
                status.phase == BackupPhase.BUILDING -> R.string.local_backup_interrupted
                status.phase == BackupPhase.QUEUED -> R.string.webdav_queued
                status.phase == BackupPhase.FAILED -> R.string.webdav_failed
                status.phase == BackupPhase.CANCELLED -> R.string.local_backup_interrupted
                status.phase == BackupPhase.SUCCEEDED -> R.string.local_backup_succeeded
                config.enabled -> R.string.local_backup_scheduled
                else -> R.string.local_backup_disabled
            }
            Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
            if (status.error.isNotBlank()) Text(status.error, color = MaterialTheme.colorScheme.error)
            if (status.lastSuccessAt > 0) Text(stringResource(R.string.local_backup_last_success,
                DateFormat.getDateTimeInstance().format(Date(status.lastSuccessAt))), style = MaterialTheme.typography.bodySmall)
            if (copies.isNotEmpty()) {
                Text(stringResource(R.string.webdav_local_copies), style = MaterialTheme.typography.titleSmall)
                for (copy in copies) OutlinedButton(enabled = !restoring && !running,
                    onClick = { vm.restoreLocalBackup(copy.name) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.webdav_local_copy_fmt,
                        DateFormat.getDateTimeInstance().format(Date(copy.modifiedAt)),
                        if (copy.bytes > 0L) maxOf(1L, copy.bytes / 1024L) else 0L))
                }
            }
            if (saving || running || restoring) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }

    }
}
