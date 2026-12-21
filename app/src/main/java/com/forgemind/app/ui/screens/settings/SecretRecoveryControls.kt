package com.forgemind.app.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.forgemind.app.BuildConfig
import com.forgemind.app.ForgeMindApp
import com.forgemind.app.R
import com.forgemind.app.data.archive.SettingsBackupCipher
import com.forgemind.app.data.credentials.*
import com.forgemind.app.data.prefs.SettingsRepository
import kotlinx.coroutines.*

/** Owner UI only; it can be opened without a chat ViewModel or an available keystore. */
@Composable
fun SecretRecoveryControls(settings:SettingsRepository,running:Boolean=false) {
    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.secret_recovery_title), initiallyExpanded = false) {

    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val store=remember(settings){settings.protectedSecrets}
    var open by remember{mutableStateOf(false)}
    var info by remember{mutableStateOf(SecretRecoveryInfo(false))}
    var busy by remember{mutableStateOf(false)}
    var notice by remember{mutableIntStateOf(0)}
    var passwordMode by remember{mutableStateOf<String?>(null)}
    var password by remember{mutableStateOf("")}
    var repeated by remember{mutableStateOf("")}
    var pending by remember{mutableStateOf<Pair<String,CharArray>?>(null)}
    var preview by remember{mutableStateOf<SecretBackupPreview?>(null)}
    fun operation(action:suspend ()->Unit):Boolean {
        if(busy || running)return false
        busy=true;notice=0
        scope.launch{try{action()}catch(cancelled:CancellationException){throw cancelled}
            catch(error:Exception){notice=when(error){is javax.crypto.AEADBadTagException->R.string.settings_transfer_bad_password
                is IllegalArgumentException->R.string.settings_transfer_bad_file
                else->R.string.secret_recovery_failure}}
            finally{busy=false}}
        return true
    }
    suspend fun refresh(){info=withContext(Dispatchers.IO){store.inspect()}
        if(info.available && !settings.initialization.value)withContext(Dispatchers.IO){runCatching{settings.loadAll()}}
    }
    suspend fun reload(){withContext(Dispatchers.IO){settings.loadAll()
        if(!BuildConfig.PLAY_STORE_BUILD) {
            runCatching{(context.applicationContext as ForgeMindApp).container.licenseManager.refreshFromStorage()}
        }};refresh()}
    val create=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        val request=pending;pending=null
        if(uri!=null && request!=null) {val accepted=operation {
            try{withContext(Dispatchers.IO){
                val data=ProtectedSecretBackup.export(store,request.second,legacyOnly=request.first=="legacy")
                requireNotNull(context.contentResolver.openOutputStream(uri,"w")).use{it.write(data);it.flush()}
                val readback=requireNotNull(context.contentResolver.openInputStream(uri)).use{SettingsBackupCipher.readBounded(it)}
                check(readback.contentEquals(data))
            };notice=R.string.secret_recovery_exported;refresh()}finally{request.second.fill('\u0000')}
        };if(!accepted)request.second.fill('\u0000')} else request?.second?.fill('\u0000')
    }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        val request=pending;pending=null
        if(uri!=null && request!=null) {val accepted=operation {
            try {val loaded=withContext(Dispatchers.IO){
                val bytes=requireNotNull(context.contentResolver.openInputStream(uri)).use{SettingsBackupCipher.readBounded(it)}
                ProtectedSecretBackup.preview(bytes,request.second,store)
            };preview?.close();preview=loaded}finally{request.second.fill('\u0000')}
        };if(!accepted)request.second.fill('\u0000')} else request?.second?.fill('\u0000')
    }
    DisposableEffect(Unit){onDispose{pending?.second?.fill('\u0000');preview?.close()}}
    Column(Modifier.fillMaxWidth().padding(top=10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.secret_recovery_title),style=MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.secret_recovery_description),style=MaterialTheme.typography.bodySmall)
        OutlinedButton(enabled=!running && !busy && pending==null,onClick={open=true;operation{refresh()}}) {
            Text(stringResource(R.string.secret_recovery_open))
        }
    }
    ProtectedStoreRecoveryControls(settings,running=running || busy)
    if(open)Dialog(onDismissRequest={if(!busy && pending==null){open=false;preview?.close();preview=null}}) {
        Surface(shape=MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.9f).padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.secret_recovery_title),style=MaterialTheme.typography.titleLarge)
                if(!info.available)Text(stringResource(R.string.secret_recovery_unavailable),color=MaterialTheme.colorScheme.error)
                if(info.legacyPending>0)Text(stringResource(R.string.secret_recovery_pending,info.legacyPending))
                Text(stringResource(R.string.secret_recovery_values_hidden),style=MaterialTheme.typography.bodySmall)
                val visibleVersions=remember(info.versions) {
                    if(BuildConfig.PLAY_STORE_BUILD)info.versions.filterNot{it.key=="license_token_sf1"} else info.versions
                }
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    items(visibleVersions,key={it.id}) {item->
                        OutlinedCard(Modifier.fillMaxWidth()) {Column(Modifier.padding(10.dp)) {
                            val label=when {
                                item.key.startsWith("api_key_")->context.getString(R.string.secret_recovery_provider,item.key.removePrefix("api_key_"))
                                item.key=="license_token_sf1"->context.getString(R.string.secret_recovery_license)
                                item.key.startsWith("ssh_")->context.getString(R.string.secret_recovery_ssh)
                                item.key.startsWith("voice_") || item.key.startsWith("xtts_") || item.key=="openai_tts_key"->context.getString(R.string.secret_recovery_voice)
                                item.key.startsWith("search_")->context.getString(R.string.secret_recovery_search)
                                item.key=="mcp_host_token" || item.key.startsWith("mcp_headers_")->context.getString(R.string.secret_recovery_mcp)
                                else->context.getString(R.string.secret_recovery_other)
                            }
                            Text(label,style=MaterialTheme.typography.titleSmall)
                            Text(item.key,style=MaterialTheme.typography.bodySmall)
                            if(item.capturedAt>0)Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(item.capturedAt)),style=MaterialTheme.typography.bodySmall)
                            Text(stringResource(when(item.origin){SecretVersionOrigin.LEGACY->R.string.secret_recovery_legacy
                                SecretVersionOrigin.PREVIOUS->R.string.secret_recovery_previous
                                SecretVersionOrigin.IMPORTED->R.string.secret_recovery_imported}))
                            if(item.active)Text(stringResource(R.string.secret_recovery_active))
                            else OutlinedButton(enabled=!busy && !running && info.available,onClick={operation {
                                withContext(Dispatchers.IO){store.select(item.id,info.revision)};reload();notice=R.string.secret_recovery_selected
                            }}) {Text(stringResource(R.string.secret_recovery_select))}
                        }}
                    }
                }
                if(visibleVersions.isEmpty() && info.available)Text(stringResource(R.string.secret_recovery_empty))
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(enabled=!busy && !running && pending==null && info.available,onClick={passwordMode="all"}) {Text(stringResource(R.string.secret_recovery_export))}
                    OutlinedButton(enabled=!busy && !running && pending==null && info.legacyPending>0,onClick={passwordMode="legacy"}) {Text(stringResource(R.string.secret_recovery_export_legacy))}
                    OutlinedButton(enabled=!busy && !running && pending==null,onClick={passwordMode="import"}) {Text(stringResource(R.string.secret_recovery_import))}
                    TextButton(enabled=!busy,onClick={operation{refresh()}}){Text(stringResource(R.string.recovery_artifacts_refresh))}
                }
                if(notice!=0)Text(stringResource(notice))
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(enabled=!busy && pending==null,onClick={open=false;preview?.close();preview=null}) {Text(stringResource(R.string.action_close))}
            }
        }
    }
    passwordMode?.let{mode->
        fun dismiss(){password="";repeated="";passwordMode=null}
        AlertDialog(onDismissRequest={dismiss()},title={Text(stringResource(R.string.secret_recovery_password_title))},
            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.secret_recovery_backup_scope))
                OutlinedTextField(value=password,onValueChange={password=it},label={Text(stringResource(R.string.settings_transfer_password))},
                    singleLine=true,visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password))
                if(mode!="import")OutlinedTextField(value=repeated,onValueChange={repeated=it},label={Text(stringResource(R.string.settings_transfer_repeat))},
                    singleLine=true,visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password))
            }},confirmButton={TextButton(enabled=password.length>=12 && (mode=="import" || password==repeated),onClick={
                pending=mode to password.toCharArray();dismiss()
                if(mode=="import")pick.launch(arrayOf("*/*")) else create.launch("forgemind-keys.fmk")
            }){Text(stringResource(R.string.settings_transfer_choose))}},dismissButton={TextButton(onClick={dismiss()}){Text(stringResource(R.string.action_cancel))}})
    }
    preview?.let {ready->
        AlertDialog(onDismissRequest={if(!busy){preview=null;ready.close()}},title={Text(stringResource(R.string.secret_recovery_preview,ready.keys.size))},
            text={Text(stringResource(R.string.secret_recovery_backup_scope))},
            confirmButton={TextButton(enabled=!busy && !running && info.available,onClick={
                preview=null
                val accepted=operation {
                    try{withContext(Dispatchers.IO){ready.apply(store)};reload();notice=R.string.secret_recovery_selected}
                    finally{ready.close()}
                }
                if(!accepted)ready.close()
            }){Text(stringResource(R.string.secret_recovery_apply))}},
            dismissButton={TextButton(enabled=!busy,onClick={preview=null;ready.close()}){Text(stringResource(R.string.action_cancel))}})
    }

    }
}
