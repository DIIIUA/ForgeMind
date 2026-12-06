package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.sync.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Explicit two-step owner recovery; never appears in an ordinary conversation. */
@Composable fun HistorySyncReconnectDialog(manager:HistorySyncManager,initial:HistorySyncRemoteConfig?=null,onDismiss:()->Unit) {
    val busy by manager.settingsBusy.collectAsState();val prepared by manager.reconnectPreview.collectAsState()
    val state by manager.state.collectAsState()
    var hints by remember{mutableStateOf<List<HistorySyncJobProfile>>(emptyList())}
    var url by remember{mutableStateOf(initial?.directoryUrl.orEmpty())};var user by remember{mutableStateOf(initial?.username.orEmpty())}
    var workspace by remember{mutableStateOf(initial?.workspace.orEmpty())}
    var password by remember{mutableStateOf("")};var http by remember{mutableStateOf("")}
    LaunchedEffect(manager){try{hints=withContext(Dispatchers.IO){manager.reconnectHints()}}
        catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}catch(_:Exception){hints=emptyList()}}
    DisposableEffect(manager){onDispose{password="";http="";manager.dismissReconnect()}}
    val remote=HistorySyncRemoteConfig(url.trim(),user.trim(),workspace.trim())
    val valid=runCatching{remote.validate()}.isSuccess
    val preview=prepared?.takeIf{it.remote==remote}
    AlertDialog(onDismissRequest={if(!busy)onDismiss()},title={Text(stringResource(R.string.history_sync_reconnect_open))},
        text={Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.history_sync_reconnect_scope))
            if(preview?.committed==true)Text(stringResource(R.string.history_sync_reconnect_done))
            else {
                for(hint in hints)OutlinedButton(enabled=!busy,onClick={url=hint.remote.directoryUrl;user=hint.remote.username;workspace=hint.remote.workspace}) {
                    Text(hint.remote.directoryUrl+"\n"+hint.remote.username+" · "+hint.remote.workspace)
                }
                OutlinedTextField(value=url,onValueChange={url=it},enabled=!busy,label={Text(stringResource(R.string.webdav_directory))},modifier=Modifier.fillMaxWidth())
                OutlinedTextField(value=user,onValueChange={user=it},enabled=!busy,label={Text(stringResource(R.string.webdav_username))},singleLine=true)
                OutlinedTextField(value=workspace,onValueChange={workspace=it},enabled=!busy,label={Text(stringResource(R.string.history_sync_workspace))},singleLine=true)
                OutlinedTextField(value=password,onValueChange={password=it},enabled=!busy,label={Text(stringResource(R.string.history_sync_owner_password))},
                    singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),visualTransformation=PasswordVisualTransformation())
                OutlinedTextField(value=http,onValueChange={http=it},enabled=!busy,label={Text(stringResource(R.string.history_sync_http_password))},
                    singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),visualTransformation=PasswordVisualTransformation())
                OutlinedButton(enabled=!busy && valid && password.length>=12,onClick={
                    val secret=password.toCharArray();val transport=http;password="";http="";manager.requestReconnect(remote,secret,transport)
                }){Text(stringResource(R.string.history_sync_reconnect_prepare))}
                preview?.let{Text(stringResource(R.string.history_sync_reconnect_counts,it.localChats,it.localMessages,it.remoteChats,it.remoteMessages))
                    Text(stringResource(R.string.history_sync_reconnect_confirm_scope))}
                Text(historySyncStatus(state))
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        }},confirmButton={
            if(preview!=null && !preview.committed)Button(enabled=!busy,onClick={manager.requestConfirmReconnect(preview.id)}) {
                Text(stringResource(R.string.history_sync_reconnect_confirm))
            }
        },dismissButton={TextButton(enabled=!busy,onClick=onDismiss){Text(stringResource(R.string.action_cancel))}})
}
