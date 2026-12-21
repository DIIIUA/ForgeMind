package com.forgemind.app.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.forgemind.app.R
import com.forgemind.app.data.archive.SettingsBackupCipher
import com.forgemind.app.data.config.*
import kotlinx.coroutines.*

/** Cipher copies are immutable. Browsing/export needs neither a chat nor the original Keystore key. */
@Composable
fun ConfigurationSnapshotControls(manager:ConfigurationRecoveryManager,running:Boolean=false) {
    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.configuration_owner_title), initiallyExpanded = false) {

    val context=LocalContext.current;val scope=rememberCoroutineScope()
    var open by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(false)}
    var failed by remember{mutableStateOf(false)};var exported by remember{mutableStateOf(false)}
    var entries by remember{mutableStateOf<List<ConfigurationOwnerArtifact>>(emptyList())}
    var pending by remember{mutableStateOf<ConfigurationOwnerToken?>(null)}
    fun operation(action:suspend ()->Unit) {
        if(busy || running || !scope.isActive)return
        busy=true;failed=false;exported=false
        scope.launch(start=CoroutineStart.UNDISPATCHED){try{action()}
            catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){failed=true}finally{busy=false}}
    }
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        val token=pending;pending=null
        if(uri!=null && token!=null)operation{
            withContext(Dispatchers.IO){
                val expected=requireNotNull(context.contentResolver.openOutputStream(uri,"w")).use{manager.exportOwnerArtifact(token,it)}
                val actual=requireNotNull(context.contentResolver.openInputStream(uri)).use{SettingsBackupCipher.readBounded(it)}
                try{check(ConfigurationJournalFiles.hash(actual)==expected)}finally{actual.fill(0)}
            };exported=true
        }
    }
    OutlinedButton(enabled=!busy && !running && pending==null,onClick={open=true;operation{entries=manager.ownerArtifacts()}}) {
        Text(stringResource(R.string.configuration_owner_open))
    }
    if(open)Dialog(onDismissRequest={if(!busy && pending==null)open=false}) {
        Surface(shape=MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.9f).padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.configuration_owner_title),style=MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.configuration_owner_description),style=MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    items(entries,key={it.token.id+":"+it.token.role.name}){entry->
                        OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                            val role=when(entry.token.role){ConfigurationOwnerRole.SOURCE->R.string.configuration_owner_source
                                ConfigurationOwnerRole.BEFORE->R.string.configuration_owner_before;ConfigurationOwnerRole.AFTER->R.string.configuration_owner_after}
                            Text(stringResource(role),style=MaterialTheme.typography.titleSmall)
                            if(entry.createdAt>0)Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(entry.createdAt)))
                            Text(entry.token.id,style=MaterialTheme.typography.bodySmall)
                            if(!entry.recordVerified)Text(stringResource(R.string.configuration_owner_unverified),style=MaterialTheme.typography.bodySmall)
                            if(!entry.encrypted)Text(stringResource(R.string.configuration_owner_unrecognized),color=MaterialTheme.colorScheme.error)
                            OutlinedButton(enabled=entry.encrypted && !busy && !running && pending==null,onClick={
                                pending=entry.token;save.launch("forgemind-${entry.token.role.name.lowercase()}-${entry.token.id}.fms")
                            }){Text(stringResource(R.string.configuration_owner_save))}
                        }}
                    }
                }
                if(entries.isEmpty() && !busy)Text(stringResource(R.string.configuration_owner_empty))
                if(failed)Text(stringResource(R.string.configuration_owner_failed),color=MaterialTheme.colorScheme.error)
                if(exported)Text(stringResource(R.string.configuration_owner_saved))
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    TextButton(enabled=!busy && pending==null,onClick={operation{entries=manager.ownerArtifacts()}}){Text(stringResource(R.string.recovery_artifacts_refresh))}
                    TextButton(enabled=!busy && pending==null,onClick={open=false}){Text(stringResource(R.string.action_close))}
                }
            }
        }
    }

    }
}
