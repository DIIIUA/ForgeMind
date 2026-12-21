package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.sync.*
import com.forgemind.app.ui.MainViewModel
import java.util.UUID

@Composable internal fun HistorySyncControls(vm:MainViewModel) = HistorySyncPanel(vm,compact=false)

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun HistorySyncPanel(vm:MainViewModel,compact:Boolean) {
    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.history_sync_title), initiallyExpanded = false) {

    val profile by vm.historySyncProfile.collectAsState();val saved by vm.historySyncProfiles.collectAsState()
    val state by vm.historySyncState.collectAsState();val busy by vm.historySyncSettingsBusy.collectAsState()
    val comparison by vm.historySyncComparison.collectAsState()
    var showComparison by remember{mutableStateOf(false)}
    var showSnapshots by remember{mutableStateOf(false)}
    var showReconnect by remember{mutableStateOf(false)}
    var showIntents by remember{mutableStateOf(false)}
    if(showIntents)HistorySyncIntentDialog(vm.historyIntentOwner){showIntents=false}
    if(showReconnect)HistorySyncReconnectDialog(vm.historySyncController,profile?.remote){showReconnect=false}
    if(showSnapshots)HistorySyncOwnerSnapshotsDialog(vm.historyOwner,onDismiss={showSnapshots=false},
        onCopy={id,onReady->vm.copyHistoryOwnerSnapshot(id,onReady)})
    comparison?.takeIf{showComparison}?.let{HistorySyncReviewDialog(vm,it){showComparison=false}}
    var creating by remember{mutableStateOf(false)}
    val shown=profile.takeUnless{creating}
    var url by remember(shown?.revision,shown?.generation,creating){mutableStateOf(shown?.remote?.directoryUrl.orEmpty())}
    var user by remember(shown?.revision,shown?.generation,creating){mutableStateOf(shown?.remote?.username.orEmpty())}
    var workspace by remember(shown?.revision,shown?.generation,creating){mutableStateOf(shown?.remote?.workspace?:UUID.randomUUID().toString())}
    var enabled by remember(shown?.revision,shown?.generation,creating){mutableStateOf(shown?.enabled?:true)}
    var background by remember(shown?.revision,shown?.generation,creating){mutableStateOf(shown?.background?:false)}
    var unmetered by remember(shown?.revision,shown?.generation,creating){mutableStateOf(shown?.unmetered?:true)}
    var interval by remember(shown?.revision,shown?.generation,creating){mutableStateOf(shown?.intervalMinutes?:60L)}
    var configurationScopes by remember(shown?.revision,shown?.generation,creating){mutableStateOf(shown?.configurationScopes.orEmpty())}
    var ownerPassword by remember{mutableStateOf("")};var httpPassword by remember{mutableStateOf("")}
    var clearHttpPassword by remember{mutableStateOf(false)}
    DisposableEffect(Unit){onDispose{ownerPassword="";httpPassword=""}}
    LaunchedEffect(vm){vm.refreshHistorySync()}
    LaunchedEffect(profile?.revision,profile?.generation){creating=false;ownerPassword="";httpPassword="";clearHttpPassword=false}
    val remote=HistorySyncRemoteConfig(url.trim(),user.trim(),workspace.trim())
    val valid=runCatching{remote.validate()}.isSuccess
    val same=valid && shown?.slot==runCatching{HistorySyncJobStore.slot(remote)}.getOrNull()
    // Consent is local to this destination; editing a new address never carries secret opt-in over.
    LaunchedEffect(url.trim(),user.trim(),workspace.trim()){if(!same)configurationScopes=emptySet()}
    val existing=saved.singleOrNull{it.slot==runCatching{HistorySyncJobStore.slot(remote)}.getOrNull()}
    val keyNeeded=!same || ownerPassword.isNotEmpty() || httpPassword.isNotEmpty() || clearHttpPassword
    val context=LocalContext.current
    var settingsVisible by remember {mutableStateOf<Boolean?>(null)}
    val showSettings=settingsVisible ?: (!compact || profile==null)
    Surface(Modifier.fillMaxWidth(),shape=MaterialTheme.shapes.medium) {
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.history_sync_title),style=MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.history_sync_description),style=MaterialTheme.typography.bodySmall)
            val active=profile
            active?.let {Text(it.remote.directoryUrl,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style=MaterialTheme.typography.bodySmall)}
            Text(historySyncStatus(state))
            if(busy || state.phase==HistorySyncPhase.RUNNING)LinearProgressIndicator(Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                if(state.phase in setOf(HistorySyncPhase.RUNNING,HistorySyncPhase.QUEUED,HistorySyncPhase.WAITING))
                    OutlinedButton(onClick=vm::stopHistorySync){Text(stringResource(R.string.history_sync_stop))}
                else OutlinedButton(enabled=!busy && active?.enabled==true,onClick=vm::synchronizeHistory){Text(stringResource(R.string.history_sync_now))}
                // Disabling the active connection remains independent of the edited form and busy state.
                OutlinedButton(enabled=active?.enabled==true,onClick=vm::disableHistorySync){Text(stringResource(R.string.history_sync_disable))}
            }
            if(active!=null && !active.enabled)Text(stringResource(R.string.history_sync_disabled))
            if(comparison!=null)OutlinedButton(onClick={showComparison=true}) {Text(stringResource(R.string.history_sync_review_open))}
            TextButton(onClick={settingsVisible=!showSettings}) {
                Text(stringResource(if(showSettings) R.string.history_sync_hide_settings else R.string.history_sync_show_settings))
            }
            if(showSettings) {
                Text(stringResource(R.string.history_sync_pairing_help),style=MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick={showSnapshots=true}){Text(stringResource(R.string.history_owner_open))}
                OutlinedButton(onClick={showIntents=true}){Text(stringResource(R.string.history_intent_open))}
                OutlinedButton(enabled=!busy,onClick={showReconnect=true}){Text(stringResource(R.string.history_sync_reconnect_open))}
                for(item in saved)OutlinedButton(enabled=!busy,onClick={creating=false;vm.selectHistorySyncProfile(item)}) {
                    Text((if(profile?.slot==item.slot)"✓ " else "")+item.remote.directoryUrl+"\n"+
                        item.remote.username+" · "+item.remote.workspace)
                }
                TextButton(enabled=!busy,onClick={creating=true;ownerPassword="";httpPassword=""}){Text(stringResource(R.string.history_sync_new_profile))}
                OutlinedTextField(value=url,onValueChange={url=it},enabled=!busy,label={Text(stringResource(R.string.webdav_directory))},
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Uri),singleLine=true,modifier=Modifier.fillMaxWidth())
                OutlinedTextField(value=user,onValueChange={user=it},enabled=!busy,label={Text(stringResource(R.string.webdav_username))},
                    singleLine=true,modifier=Modifier.fillMaxWidth())
                OutlinedTextField(value=workspace,onValueChange={workspace=it},enabled=!busy,
                    label={Text(stringResource(R.string.history_sync_workspace))},singleLine=true,modifier=Modifier.fillMaxWidth())
                TextButton(onClick={com.forgemind.app.ui.components.copyToClipboard(context,"ForgeMind",workspace)}) {
                    Text(stringResource(R.string.history_sync_copy_workspace))
                }
                OutlinedTextField(value=ownerPassword,onValueChange={ownerPassword=it},enabled=!busy,
                    label={Text(stringResource(R.string.history_sync_owner_password))},singleLine=true,
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),visualTransformation=PasswordVisualTransformation(),
                    modifier=Modifier.fillMaxWidth())
                OutlinedTextField(value=httpPassword,onValueChange={httpPassword=it},enabled=!busy,
                    label={Text(stringResource(R.string.history_sync_http_password))},singleLine=true,
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),visualTransformation=PasswordVisualTransformation(),
                    modifier=Modifier.fillMaxWidth())
                Text(stringResource(R.string.history_sync_password_help),style=MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.history_sync_configuration_title),style=MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.history_sync_configuration_help),style=MaterialTheme.typography.bodySmall)
                for(scope in ConfigurationSyncScope.entries)Row(Modifier.fillMaxWidth()) {
                    Checkbox(enabled=!busy,checked=scope in configurationScopes,onCheckedChange={checked->
                        configurationScopes=if(checked)configurationScopes+scope else configurationScopes-scope
                    })
                    Column(Modifier.weight(1f).padding(top=10.dp)) {
                        Text(configurationScopeLabel(scope))
                        if(scope==ConfigurationSyncScope.SECRETS)Text(stringResource(R.string.history_sync_configuration_secrets_help),
                            style=MaterialTheme.typography.bodySmall)
                    }
                }
                if(existing!=null)Row {
                    Checkbox(enabled=!busy,checked=clearHttpPassword,onCheckedChange={clearHttpPassword=it})
                    Text(stringResource(R.string.history_sync_clear_http_password),Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.history_sync_enabled),Modifier.weight(1f))
                    Switch(enabled=!busy,checked=enabled,onCheckedChange={enabled=it})
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.history_sync_background),Modifier.weight(1f))
                    Switch(enabled=!busy,checked=background,onCheckedChange={background=it})
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.webdav_unmetered),Modifier.weight(1f))
                    Switch(enabled=!busy,checked=unmetered,onCheckedChange={unmetered=it})
                }
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    for(minutes in listOf(15L,60L,360L,1440L))FilterChip(enabled=!busy,selected=interval==minutes,
                        onClick={interval=minutes},label={Text(stringResource(R.string.history_sync_minutes,minutes))})
                }
                Button(enabled=!busy && valid && (!keyNeeded || ownerPassword.length>=12),onClick={
                    if(keyNeeded) {
                        val password=ownerPassword.toCharArray();val http=if(clearHttpPassword)"" else httpPassword;ownerPassword="";httpPassword=""
                        vm.saveHistorySync(remote,password,http,existing?.revision,enabled,background,unmetered,interval,!clearHttpPassword,configurationScopes.toSet())
                    }else shown?.let{vm.scheduleHistorySync(it,enabled,background,unmetered,interval,configurationScopes.toSet())}
                }){Text(stringResource(R.string.webdav_save))}
            }
        }
    }

    }
}
@Composable internal fun configurationScopeLabel(scope:ConfigurationSyncScope)=stringResource(when(scope) {
    ConfigurationSyncScope.SETTINGS->R.string.history_sync_configuration_settings
    ConfigurationSyncScope.PROVIDERS->R.string.history_sync_configuration_providers
    ConfigurationSyncScope.CONNECTIONS->R.string.history_sync_configuration_connections
    ConfigurationSyncScope.SECRETS->R.string.history_sync_configuration_secrets
})
@Composable internal fun historySyncStatus(state:HistorySyncState):String=when(state.phase) {
    HistorySyncPhase.IDLE->stringResource(R.string.history_sync_idle)
    HistorySyncPhase.QUEUED->stringResource(R.string.history_sync_queued)
    HistorySyncPhase.RUNNING->stringResource(R.string.history_sync_running)
    HistorySyncPhase.WAITING->stringResource(if(state.issue==HistorySyncIssue.BUSY)R.string.history_sync_busy else R.string.history_sync_retry)
    HistorySyncPhase.CANCELLED->stringResource(R.string.history_sync_cancelled)
    HistorySyncPhase.CONFLICTS->when(state.issue) {
        HistorySyncIssue.REVIEW_STALE->stringResource(R.string.history_sync_review_stale)
        HistorySyncIssue.SELECTION_INVALID->stringResource(R.string.history_sync_selection_invalid)
        HistorySyncIssue.INVALID_HISTORY->stringResource(R.string.history_sync_invalid_history)
        else->stringResource(R.string.history_sync_conflicts,state.conflicts)
    }
    HistorySyncPhase.COMPLETE->stringResource(R.string.history_sync_complete,state.records)
    HistorySyncPhase.FAILED->when(state.issue) {
        HistorySyncIssue.BUSY->stringResource(R.string.history_sync_busy)
        HistorySyncIssue.WRONG_PASSWORD->stringResource(R.string.history_sync_wrong_password)
        HistorySyncIssue.KEY_UNAVAILABLE->stringResource(R.string.history_sync_key_unavailable)
        HistorySyncIssue.INVALID_SETTINGS->stringResource(R.string.history_sync_invalid_settings)
        HistorySyncIssue.OUTDATED->stringResource(R.string.history_sync_outdated)
        HistorySyncIssue.SCHEDULER->stringResource(R.string.history_sync_scheduler_error)
        HistorySyncIssue.REVIEW_UNAVAILABLE->stringResource(R.string.history_sync_review_unavailable)
        HistorySyncIssue.REVIEW_STALE->stringResource(R.string.history_sync_review_stale)
        HistorySyncIssue.SELECTION_INVALID->stringResource(R.string.history_sync_selection_invalid)
        HistorySyncIssue.INVALID_HISTORY->stringResource(R.string.history_sync_invalid_history)
        HistorySyncIssue.SERVER->if(state.httpCode!=0)stringResource(R.string.history_sync_http_error,state.httpCode)else stringResource(R.string.history_sync_server_error)
        else->stringResource(R.string.history_sync_recovery_failed)
    }
}
