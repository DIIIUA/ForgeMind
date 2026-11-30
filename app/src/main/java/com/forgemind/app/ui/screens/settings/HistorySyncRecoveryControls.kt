package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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
    val scope=rememberCoroutineScope()
    var profiles by remember{mutableStateOf<List<HistorySyncJobProfile>>(emptyList())}
    fun identity(profile:HistorySyncJobProfile)=profile.clientEpoch.orEmpty()+"/"+profile.slot
    var selected by remember{mutableStateOf<String?>(null)}
    var ownerPassword by remember{mutableStateOf("")};var httpPassword by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)};var failed by remember{mutableStateOf(false)}
    var reconnectOpen by remember{mutableStateOf(false)}
    if(reconnectOpen)HistorySyncReconnectDialog(manager,profiles.firstOrNull{identity(it)==selected}?.remote){reconnectOpen=false}
    LaunchedEffect(manager){try{profiles=withContext(Dispatchers.IO){manager.profiles()};selected=profiles.firstOrNull()?.let(::identity)}catch(_:Exception){failed=true}}
    fun run(action:suspend ()->Unit) {
        scope.launch {
            busy=true;failed=false
            try{action();profiles=withContext(Dispatchers.IO){manager.profiles()}}
            catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
            catch(_:Exception){failed=true}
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
            visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
        OutlinedTextField(value=httpPassword,onValueChange={httpPassword=it},enabled=!busy,
            label={Text(stringResource(R.string.history_sync_http_password))},singleLine=true,
            visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
        val profile=profiles.singleOrNull{identity(it)==selected}
        Button(enabled=!busy && profile!=null && ownerPassword.length>=12,onClick={
            val owner=ownerPassword.toCharArray();val http=httpPassword;ownerPassword="";httpPassword=""
            run{try{manager.restoreKey(checkNotNull(profile),owner,http)}finally{owner.fill('\u0000')}}
        }){Text(stringResource(R.string.history_sync_restore_key))}
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(failed)Text(stringResource(R.string.history_sync_recovery_failed),color=MaterialTheme.colorScheme.error)
    }
}
