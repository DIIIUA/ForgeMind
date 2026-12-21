package com.forgemind.app.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.config.ConfigurationRecoveryManager
import com.forgemind.app.data.config.ConfigurationRecoveryStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Standalone emergency owner controls. No chat, model, plaintext credentials or password persistence. */
@Composable
fun ConfigurationRecoveryControls(manager:ConfigurationRecoveryManager) {
    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.settings_section_backup_recovery), initiallyExpanded = false) {

    val context=LocalContext.current;val scope=rememberCoroutineScope()
    var status by remember{mutableStateOf(ConfigurationRecoveryStatus())}
    var busy by remember{mutableStateOf(false)};var errorRes by remember{mutableIntStateOf(0)}
    var rollback by remember{mutableStateOf(false)}
    var ownerRollback by remember{mutableStateOf<Boolean?>(null)}
    var ownerPassword by remember{mutableStateOf("")}
    DisposableEffect(Unit){onDispose{ownerPassword=""}}

    LaunchedEffect(manager){status=withContext(Dispatchers.IO){manager.status()}}
    fun operate(action:suspend ()->Unit){if(busy)return;busy=true;errorRes=0;scope.launch(start=kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
        try{action()}catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
        catch(error:Exception){errorRes=when(error){
            is javax.crypto.AEADBadTagException->R.string.settings_transfer_bad_password
            is IllegalArgumentException->R.string.settings_transfer_bad_file
            else->R.string.configuration_recovery_failed
        }}finally{status=withContext(Dispatchers.IO){manager.status()};busy=false}
    }}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        if(uri!=null)operate{withContext(Dispatchers.IO){
            val expected=requireNotNull(context.contentResolver.openOutputStream(uri,"w")).use{manager.exportOriginal(it)}
            val actual=requireNotNull(context.contentResolver.openInputStream(uri)).use{com.forgemind.app.data.archive.SettingsBackupCipher.readBounded(it)}
            try{check(com.forgemind.app.data.config.ConfigurationJournalFiles.hash(actual)==expected)}finally{actual.fill(0)}
        }}
    }
    if(status.retained || status.unavailable)Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(stringResource(when{status.unavailable->R.string.configuration_recovery_unavailable
            status.ownerPending->R.string.configuration_owner_restore_pending
            status.pending->R.string.configuration_recovery_pending;else->R.string.configuration_recovery_finished}))
        if(status.retained) {
            Button(enabled=!busy,onClick={operate{manager.resume(false)}}){Text(stringResource(when{status.ownerPending->R.string.configuration_owner_restore_resume;status.pending->R.string.configuration_recovery_resume;else->R.string.configuration_recovery_finish}))}
            if(status.pending && !status.ownerPending)OutlinedButton(enabled=!busy && !status.rollback,onClick={rollback=true}){Text(stringResource(R.string.configuration_recovery_rollback))}
        }
        if(status.ownerRecoverable) {
            Text(stringResource(R.string.configuration_owner_restore_info))
            Button(enabled=!busy,onClick={ownerPassword="";ownerRollback=false}){Text(stringResource(R.string.configuration_owner_restore_forward))}
            OutlinedButton(enabled=!busy,onClick={ownerPassword="";ownerRollback=true}){Text(stringResource(R.string.configuration_owner_restore_rollback))}
        }
        if(status.retained)OutlinedButton(enabled=!busy,onClick={export.launch("forgemind-original-settings.fms")}){Text(stringResource(R.string.configuration_recovery_export))}
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(errorRes!=0)Text(stringResource(errorRes),color=androidx.compose.material3.MaterialTheme.colorScheme.error)
    }
    if(rollback)AlertDialog(onDismissRequest={rollback=false},title={Text(stringResource(R.string.configuration_recovery_rollback))},
        text={Text(stringResource(R.string.configuration_recovery_rollback_info))},
        confirmButton={TextButton(onClick={rollback=false;operate{manager.resume(true)}}){Text(stringResource(R.string.configuration_recovery_rollback))}},
        dismissButton={TextButton(onClick={rollback=false}){Text(stringResource(R.string.action_cancel))}})
    if(ownerRollback!=null)AlertDialog(
        onDismissRequest={if(!busy){ownerPassword="";ownerRollback=null}},
        title={Text(stringResource(R.string.configuration_owner_restore_title))},
        text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text(stringResource(if(ownerRollback==true)R.string.configuration_owner_restore_rollback else R.string.configuration_owner_restore_forward))
            Text(stringResource(R.string.configuration_owner_restore_info))
            status.operation?.let{Text(stringResource(R.string.configuration_owner_restore_operation,it))}
            OutlinedTextField(value=ownerPassword,onValueChange={ownerPassword=it},enabled=!busy,singleLine=true,
                label={Text(stringResource(R.string.configuration_owner_restore_password))},
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),visualTransformation=PasswordVisualTransformation())
        }},
        confirmButton={TextButton(enabled=!busy && ownerPassword.length>=12,onClick={if(!busy){
            val password=ownerPassword.toCharArray();val direction=checkNotNull(ownerRollback)
            ownerPassword="";ownerRollback=null
            operate{try{manager.restoreWithPassword(direction,password)}finally{password.fill('\u0000')}}
        }}){Text(stringResource(if(ownerRollback==true)R.string.configuration_owner_restore_rollback else R.string.configuration_owner_restore_forward))}},
        dismissButton={TextButton(enabled=!busy,onClick={ownerPassword="";ownerRollback=null}){Text(stringResource(R.string.action_cancel))}})


    }
}
