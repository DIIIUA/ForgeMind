package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.sync.HistorySyncManager
import com.forgemind.app.data.sync.HistorySyncJobProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owner-only emergency access; no chat DB/ViewModel/model/tool is needed to rewrap a key. */
@Composable fun HistorySyncRecoveryControls(manager:HistorySyncManager) {
    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.settings_section_sync_recovery), initiallyExpanded = false) {

    val scope=rememberCoroutineScope()
    var profiles by remember{mutableStateOf<List<HistorySyncJobProfile>>(emptyList())}
    fun identity(profile:HistorySyncJobProfile)=profile.clientEpoch.orEmpty()+"/"+profile.slot
    var selected by remember{mutableStateOf<String?>(null)}
    var ownerPassword by remember{mutableStateOf("")};var httpPassword by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)};var errorRes by remember{mutableIntStateOf(0)}
    var reconnectOpen by remember{mutableStateOf(false)}
    DisposableEffect(Unit){onDispose{ownerPassword="";httpPassword=""}}
    if(reconnectOpen)HistorySyncReconnectDialog(manager,profiles.firstOrNull{identity(it)==selected}?.remote){reconnectOpen=false}
    LaunchedEffect(manager){try{profiles=withContext(Dispatchers.IO){manager.profiles()};selected=profiles.firstOrNull()?.let(::identity)}catch(_:Exception){errorRes=R.string.history_sync_recovery_failed}}
    fun run(action:suspend ()->Unit) {
        if(busy)return
        scope.launch {
            busy=true;errorRes=0
            try{action();profiles=withContext(Dispatchers.IO){manager.profiles()}}
            catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
            catch(error:Exception){errorRes=when(error){
                is javax.crypto.AEADBadTagException, is com.forgemind.app.data.sync.HistorySyncOwnerPasswordMismatch->R.string.history_sync_wrong_password
                is IllegalArgumentException->R.string.settings_transfer_bad_file
                else->R.string.history_sync_recovery_failed
            }}
            finally{busy=false}
        }
    }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.history_sync_recovery_pending))
        OutlinedButton(enabled=!busy,onClick={reconnectOpen=true}){Text(stringResource(R.string.history_sync_reconnect_open))}
        OutlinedButton(enabled=!busy,onClick={run{manager.resume()}}){Text(stringResource(R.string.history_sync_resume))}
        Text(stringResource(R.string.history_sync_key_recovery_description))
        for(profile in profiles)Row {
            RadioButton(selected=selected==identity(profile),enabled=!busy,onClick={selected=identity(profile)})
            Text(profile.remote.directoryUrl+"\n"+profile.remote.workspace+profile.clientEpoch?.let{"\n"+it}.orEmpty(),modifier=Modifier.weight(1f))
        }
        OutlinedTextField(value=ownerPassword,onValueChange={ownerPassword=it},enabled=!busy,
            label={Text(stringResource(R.string.history_sync_owner_password))},singleLine=true,
            keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),
            visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
        OutlinedTextField(value=httpPassword,onValueChange={httpPassword=it},enabled=!busy,
            label={Text(stringResource(R.string.history_sync_http_password))},singleLine=true,
            keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),
            visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
        val profile=profiles.singleOrNull{identity(it)==selected}
        Button(enabled=!busy && profile!=null && ownerPassword.length>=12,onClick={
            val owner=ownerPassword.toCharArray();val http=httpPassword;ownerPassword="";httpPassword=""
            run{try{manager.restoreKey(checkNotNull(profile),owner,http)}finally{owner.fill('\u0000')}}
        }){Text(stringResource(R.string.history_sync_restore_key))}
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(errorRes!=0)Text(stringResource(errorRes),color=MaterialTheme.colorScheme.error)
    }

    }
}
