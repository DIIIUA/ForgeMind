package com.forgemind.app.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.forgemind.app.R
import com.forgemind.app.data.recovery.*
import com.forgemind.app.data.sync.*
import kotlinx.coroutines.CancellationException
import java.text.DateFormat
import java.util.Date
import java.util.UUID

@Composable fun HistorySyncOwnerSnapshotsDialog(manager:HistorySyncOwnerManager,onDismiss:()->Unit,
    onCopy:((String,()->Unit)->Unit)?=null,onRecovery:((RecoveryPreview)->Unit)?=null) {
    val state by manager.state.collectAsState();val storage by manager.storageState.collectAsState()
    var selected by remember{mutableStateOf<HistorySyncOwnerEntry?>(null)}
    var workspace by remember{mutableStateOf("")};var password by remember{mutableStateOf("")}
    var exporting by remember{mutableStateOf<HistorySyncOwnerEntry?>(null)}
    var confirm by remember{mutableStateOf(false)}
    val open=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)manager.importFile(uri)}
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        val entry=exporting;exporting=null;if(uri!=null && entry!=null)manager.export(entry,uri)
    }
    LaunchedEffect(manager){manager.refresh()}
    DisposableEffect(manager){onDispose{password="";manager.closePreview()}}
    Dialog(onDismissRequest={if(!state.busy)onDismiss()},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxWidth().fillMaxHeight(.95f).padding(8.dp),shape=MaterialTheme.shapes.large) {
            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.history_owner_title),style=MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.history_owner_description),style=MaterialTheme.typography.bodySmall)
                if(state.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(state.issue!=HistorySyncOwnerIssue.NONE)Text(stringResource(when(state.issue) {
                    HistorySyncOwnerIssue.OPEN_FAILED->R.string.history_owner_open_failed
                    HistorySyncOwnerIssue.INVALID_HISTORY->R.string.history_sync_invalid_history
                    HistorySyncOwnerIssue.ARCHIVE_UNAVAILABLE->R.string.history_owner_archive_unavailable
                    HistorySyncOwnerIssue.STALE->R.string.history_owner_stale
                    HistorySyncOwnerIssue.BUSY->R.string.history_sync_busy
                    else->R.string.history_owner_failed
                }),color=MaterialTheme.colorScheme.error)
                if(state.phase==HistorySyncOwnerPhase.SAVED)Text(stringResource(R.string.history_owner_saved))
                if(state.phase==HistorySyncOwnerPhase.RESTORED)Text(stringResource(R.string.storage_recovery_switched))
                val preview=state.preview
                if(preview!=null) {
                    Text(stringResource(R.string.history_owner_counts,preview.counts["sessions"]?:0,preview.counts["messages"]?:0))
                    Text(stringResource(if(preview.originVerified)R.string.history_owner_authenticated else R.string.history_owner_origin_unknown),
                        style=MaterialTheme.typography.bodySmall)
                    if(!preview.graphValid)Text(stringResource(R.string.history_sync_invalid_history),color=MaterialTheme.colorScheme.error)
                    SnapshotRecords(manager,preview,Modifier.weight(1f))
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        if(onCopy!=null)OutlinedButton(enabled=!state.busy && preview.graphValid && preview.archiveReady && storage.phase==StoragePhase.READY,
                            onClick={onCopy(preview.id,onDismiss)}){Text(stringResource(R.string.history_owner_copy))}
                        val allowed=storage.ownerHistoryRepairable && preview.baseline!=null ||
                            storage.phase==StoragePhase.BLOCKED && onRecovery!=null && storage.problem !in
                                setOf(StorageProblem.CONFIGURATION,StorageProblem.PROTECTED_STORAGE,StorageProblem.HISTORY_SYNC)
                        Button(enabled=!state.busy && preview.graphValid && preview.archiveReady && allowed,onClick={confirm=true}) {
                            Text(stringResource(R.string.history_owner_restore))
                        }
                        TextButton(enabled=!state.busy,onClick={manager.closePreview()}){Text(stringResource(R.string.history_owner_back))}
                    }
                }else {
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled=!state.busy,onClick={open.launch(arrayOf("*/*"))}){Text(stringResource(R.string.history_owner_pick))}
                        TextButton(enabled=!state.busy,onClick={manager.refresh()}){Text(stringResource(R.string.history_owner_refresh))}
                    }
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        if(state.entries.isEmpty() && !state.busy)item{Text(stringResource(R.string.history_owner_empty))}
                        items(state.entries,key={it.id}){entry->
                            OutlinedCard(Modifier.fillMaxWidth()) {Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                                Text(stringResource(when(entry.source?.role?:entry.hint?.source?.role) {
                                    HistorySyncOwnerRole.BEFORE->R.string.history_owner_before
                                    HistorySyncOwnerRole.CURSOR->R.string.history_owner_cursor
                                    HistorySyncOwnerRole.LOCAL->R.string.history_owner_local
                                    HistorySyncOwnerRole.REMOTE->R.string.history_owner_remote
                                    else->R.string.history_owner_imported
                                }),style=MaterialTheme.typography.titleMedium)
                                Text(DateFormat.getDateTimeInstance().format(Date(entry.modifiedAt))+" · "+(if(entry.bytes>0L) maxOf(1L,entry.bytes/1024L) else 0L)+" KB")
                                entry.workspace?.let{SelectionContainer{Text(it,style=MaterialTheme.typography.labelSmall)}}
                                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(enabled=!state.busy,onClick={selected=entry;workspace=entry.workspace.orEmpty();password=""}) {
                                        Text(stringResource(R.string.history_owner_view))
                                    }
                                    OutlinedButton(enabled=!state.busy,onClick={exporting=entry;save.launch("forgemind-history-"+entry.modifiedAt+".fmsync")}) {
                                        Text(stringResource(R.string.history_owner_export))
                                    }
                                }
                            }}
                        }
                    }
                }
                TextButton(enabled=!state.busy,onClick=onDismiss){Text(stringResource(R.string.action_cancel))}
            }
        }
    }
    selected?.let{entry->
        val valid=runCatching{UUID.fromString(workspace.trim()).toString()==workspace.trim()}.getOrDefault(false)
        AlertDialog(onDismissRequest={if(!state.busy){selected=null;password=""}},title={Text(stringResource(R.string.history_owner_unlock))},
            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.history_owner_unlock_help))
                OutlinedTextField(value=workspace,onValueChange={workspace=it},singleLine=true,label={Text(stringResource(R.string.history_sync_workspace))})
                OutlinedTextField(value=password,onValueChange={password=it},singleLine=true,
                    label={Text(stringResource(R.string.history_sync_owner_password))},visualTransformation=PasswordVisualTransformation(),
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password))
                OutlinedButton(enabled=valid && !state.busy,onClick={manager.open(entry,workspace.trim(),null);password="";selected=null}) {
                    Text(stringResource(R.string.history_owner_saved_key))
                }
            }},confirmButton={Button(enabled=valid && password.length>=12 && !state.busy,onClick={
                val secret=password.toCharArray();password="";selected=null;manager.open(entry,workspace.trim(),secret)
            }){Text(stringResource(R.string.history_owner_unlock))}},dismissButton={TextButton(onClick={selected=null;password=""}){Text(stringResource(R.string.action_cancel))}})
    }
    if(confirm)state.preview?.let{preview->
        AlertDialog(onDismissRequest={confirm=false},title={Text(stringResource(R.string.history_owner_restore))},
            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.history_owner_counts,preview.counts["sessions"]?:0,preview.counts["messages"]?:0))
                Text(stringResource(if(storage.ownerHistoryRepairable)R.string.history_owner_restore_scope else R.string.history_owner_recovery_scope))
            }},confirmButton={Button(onClick={confirm=false
                if(storage.phase==StoragePhase.BLOCKED && !storage.ownerHistoryRepairable && onRecovery!=null)manager.stageRecovery(preview.id){ready->onRecovery(ready)}
                else manager.restore(preview.id)
            }){Text(stringResource(R.string.action_confirm))}},dismissButton={TextButton(onClick={confirm=false}){Text(stringResource(R.string.action_cancel))}})
    }
}

@Composable private fun SnapshotRecords(manager:HistorySyncOwnerManager,info:HistorySyncOwnerPreviewInfo,modifier:Modifier) {
    var kind by remember(info.id){mutableStateOf(if((info.counts["messages"]?:0)>0)"messages" else "sessions")}
    var group by remember(info.id,kind){mutableStateOf(0)}
    var keys by remember(info.id,kind,group){mutableStateOf<List<HistorySyncRecordKey>>(emptyList())}
    var chosen by remember(info.id,kind,group){mutableStateOf<HistorySyncRecordKey?>(null)}
    var section by remember(info.id,kind){mutableStateOf(if(kind=="messages")HistorySyncReviewSection.TEXT else HistorySyncReviewSection.DETAILS)}
    var history by remember(info.id,chosen,section){mutableStateOf(listOf(0L))}
    var page by remember(info.id,chosen,section){mutableStateOf<HistorySyncReviewPage?>(null)}
    var heading by remember(info.id,chosen){mutableStateOf<HistorySyncReviewHeading?>(null)}
    var failed by remember(info.id,chosen,section){mutableStateOf(false)}
    LaunchedEffect(info.id,kind,group) {
        try{keys=manager.keys(info.id,kind,group*50);chosen=keys.firstOrNull()}
        catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){failed=true}
    }
    LaunchedEffect(info.id,chosen,section,history.last()) {
        page=null;failed=false
        val key=chosen?:return@LaunchedEffect
        try{val loaded=manager.page(info.id,key,section,history.last());heading=loaded.first;page=loaded.second}
        catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){failed=true}
    }
    Column(modifier,verticalArrangement=Arrangement.spacedBy(6.dp)) {
        LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            items(HistorySyncRecordKey.KINDS.toList(),key={it}){value->FilterChip(selected=kind==value,onClick={kind=value},
                label={Text(reviewKind(value)+" ("+(info.counts[value]?:0)+")")})}
        }
        LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            items(keys,key={it.id}){key->FilterChip(selected=chosen==key,onClick={chosen=key},label={Text(key.id)})}
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            TextButton(enabled=group>0,onClick={group--}){Text(stringResource(R.string.history_owner_previous_records))}
            TextButton(enabled=(group+1)*50<(info.counts[kind]?:0),onClick={group++}){Text(stringResource(R.string.history_owner_next_records))}
        }
        heading?.takeIf{it.title.isNotBlank()}?.let{Text(it.title,style=MaterialTheme.typography.titleSmall)}
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            for(value in HistorySyncReviewSection.entries)FilterChip(selected=section==value,onClick={section=value},label={Text(stringResource(when(value) {
                HistorySyncReviewSection.TEXT->R.string.history_sync_review_text
                HistorySyncReviewSection.THINKING->R.string.history_sync_review_thinking
                HistorySyncReviewSection.DETAILS->R.string.history_sync_review_details
            }))})
        }
        if(failed)Text(stringResource(R.string.history_owner_failed),color=MaterialTheme.colorScheme.error)
        if(chosen==null)Text(stringResource(R.string.history_owner_no_records))
        else if(page==null && !failed)LinearProgressIndicator(Modifier.fillMaxWidth())
        key(chosen,section,page?.offset) {SelectionContainer(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            Text(page?.text?.ifEmpty{stringResource(R.string.history_sync_review_empty)}.orEmpty())
        }}
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            TextButton(enabled=history.size>1,onClick={history=history.dropLast(1)}){Text(stringResource(R.string.history_sync_review_previous_page))}
            TextButton(enabled=page?.nextOffset!=null,onClick={page?.nextOffset?.let{history=history+it}}){Text(stringResource(R.string.history_sync_review_next_page))}
        }
    }
}
