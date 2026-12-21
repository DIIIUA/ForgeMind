package com.forgemind.app.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.forgemind.app.ForgeMindApp
import com.forgemind.app.R
import com.forgemind.app.data.archive.SettingsBackupCipher
import com.forgemind.app.data.config.ConfigurationJournalFiles
import com.forgemind.app.data.credentials.*
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.data.recovery.StoragePhase
import com.forgemind.app.data.recovery.StorageProblem
import kotlinx.coroutines.*

/** Independent owner recovery; plaintext and passwords never enter saveable state. */
@Composable
fun ProtectedStoreRecoveryControls(settings:SettingsRepository,running:Boolean=false) {
    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.protected_generation_title), initiallyExpanded = false) {

    val context=LocalContext.current;val container=(context.applicationContext as ForgeMindApp).container
    val manager=container.protectedStoreRecovery;val storage by container.databaseRecovery.state.collectAsState()
    val scope=rememberCoroutineScope();var busy by remember{mutableStateOf(false)};var errorRes by remember{mutableIntStateOf(0)}
    var status by remember{mutableStateOf(ProtectedStoreRecoveryStatus())}
    var dialog by remember{mutableStateOf(false)};var password by remember{mutableStateOf("")}
    var pending by remember{mutableStateOf<CharArray?>(null)}
    var preview by remember{mutableStateOf<ProtectedStoreRecoveryPreview?>(null)}
    val canRestore=storage.phase==StoragePhase.READY || storage.problem==StorageProblem.PROTECTED_STORAGE
    LaunchedEffect(manager,storage){status=withContext(Dispatchers.IO){manager.status()}}
    fun operation(action:suspend ()->Unit):Boolean {
        if(busy || running || !scope.isActive)return false
        busy=true;errorRes=0
        scope.launch(start=CoroutineStart.UNDISPATCHED) {
            try{action()}catch(cancelled:CancellationException){throw cancelled}
            catch(error:Exception){errorRes=when(error){
                is javax.crypto.AEADBadTagException->R.string.settings_transfer_bad_password
                is IllegalArgumentException->R.string.settings_transfer_bad_file
                else->R.string.protected_generation_failed
            }}
            finally{busy=false}
        };return true
    }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        val secret=pending;pending=null
        if(uri!=null && secret!=null) {
            val accepted=operation{try{
                val next=withContext(Dispatchers.IO){
                    val bytes=requireNotNull(context.contentResolver.openInputStream(uri)).use{SettingsBackupCipher.readBounded(it)}
                    try{ProtectedStoreRecovery.preview(bytes,secret,settings::validatePortableSettings)}finally{bytes.fill(0)}
                };preview?.close();preview=next
            }finally{secret.fill('\u0000')}}
            if(!accepted)secret.fill('\u0000')
        }else secret?.fill('\u0000')
    }
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        if(uri!=null)operation{withContext(Dispatchers.IO){
            val expected=requireNotNull(context.contentResolver.openOutputStream(uri,"w")).use{manager.exportOriginal(it)}
            val bytes=requireNotNull(context.contentResolver.openInputStream(uri)).use{SettingsBackupCipher.readBounded(it)}
            try{check(ConfigurationJournalFiles.hash(bytes)==expected)}finally{bytes.fill(0)}
        }}
    }
    DisposableEffect(Unit){onDispose{password="";pending?.fill('\u0000');preview?.close()}}
    Column(Modifier.fillMaxWidth().padding(top=10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.protected_generation_title),style=MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.protected_generation_description),style=MaterialTheme.typography.bodySmall)
        if(status.pending || storage.problem==StorageProblem.PROTECTED_STORAGE)Text(stringResource(R.string.protected_generation_pending))
        if(status.unavailable)Text(stringResource(R.string.protected_generation_failed),color=MaterialTheme.colorScheme.error)
        OutlinedButton(enabled=canRestore && !running && !busy && pending==null,onClick={dialog=true}){Text(stringResource(R.string.protected_generation_choose))}
        if(storage.problem==StorageProblem.PROTECTED_STORAGE && status.retained)OutlinedButton(enabled=!busy && !running,onClick={operation{manager.resume()}}){Text(stringResource(R.string.protected_generation_resume))}
        if(status.retained)OutlinedButton(enabled=!busy && !running,onClick={save.launch("forgemind-protected-recovery-source.bin")}){Text(stringResource(R.string.protected_generation_export))}
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(errorRes!=0)Text(stringResource(errorRes),color=MaterialTheme.colorScheme.error)
    }
    if(dialog)AlertDialog(onDismissRequest={dialog=false;password=""},title={Text(stringResource(R.string.protected_generation_choose))},
        text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.protected_generation_scope))
            OutlinedTextField(value=password,onValueChange={password=it},singleLine=true,label={Text(stringResource(R.string.settings_transfer_password))},
                visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password))
        }},confirmButton={TextButton(enabled=password.length>=12 && !running && !busy,onClick={
            pending=password.toCharArray();password="";dialog=false;pick.launch(arrayOf("*/*"))
        }){Text(stringResource(R.string.settings_transfer_choose))}},dismissButton={TextButton(onClick={password="";dialog=false}){Text(stringResource(R.string.action_cancel))}})
    preview?.let{ready->
        val review=ready.review
        AlertDialog(onDismissRequest={if(!busy){preview=null;ready.close()}},title={Text(stringResource(R.string.protected_generation_review_title))},
            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.protected_generation_scope))
                Text(stringResource(R.string.protected_generation_counts,review.providerFields,
                    review.credentials?.toString()?:stringResource(R.string.configuration_review_keep),
                    review.proxies?.toString()?:stringResource(R.string.configuration_review_keep)))
                if(review.localRecoveryKey)Text(stringResource(R.string.protected_generation_local_key))
                Text(stringResource(R.string.protected_generation_preserved))
            }},confirmButton={TextButton(enabled=canRestore && !busy && !running,onClick={
                preview=null
                val accepted=operation {
                    try{manager.apply(ready)}finally{ready.close()}
                }
                if(!accepted)ready.close()
            }){Text(stringResource(R.string.protected_generation_apply))}},
            dismissButton={TextButton(enabled=!busy,onClick={preview=null;ready.close()}){Text(stringResource(R.string.action_cancel))}})
    }

    }
}
