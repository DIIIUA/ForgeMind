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
import com.forgemind.app.data.sync.*
import kotlinx.coroutines.CancellationException
import java.text.DateFormat
import java.util.Date
import java.util.UUID

@Composable fun HistorySyncIntentDialog(manager:HistorySyncIntentOwnerManager,onDismiss:()->Unit) {
    val state by manager.state.collectAsState()
    var unlocking by remember{mutableStateOf<HistorySyncIntentEntry?>(null)};var exporting by remember{mutableStateOf<HistorySyncIntentEntry?>(null)}
    var workspace by remember{mutableStateOf("")};var password by remember{mutableStateOf("")}
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)manager.importFile(uri)}
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        val selected=exporting;exporting=null;if(uri!=null && selected!=null)manager.export(selected,uri)}
    LaunchedEffect(manager){manager.refresh()}
    DisposableEffect(manager){onDispose{password="";manager.closePreview()}}
    Dialog(onDismissRequest={if(!state.busy)onDismiss()},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxWidth().fillMaxHeight(.95f).padding(8.dp),shape=MaterialTheme.shapes.large) {
            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.history_intent_open),style=MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.history_intent_description),style=MaterialTheme.typography.bodySmall)
                if(state.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(state.issue!=HistorySyncIntentIssue.NONE)Text(stringResource(when(state.issue) {
                    HistorySyncIntentIssue.OPEN_FAILED->R.string.history_owner_open_failed
                    HistorySyncIntentIssue.CHANGED->R.string.history_owner_stale
                    else->R.string.history_owner_failed
                }),color=MaterialTheme.colorScheme.error)
                if(state.saved)Text(stringResource(R.string.history_owner_saved))
                val preview=state.preview
                if(preview==null) {
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled=!state.busy,onClick={pick.launch(arrayOf("*/*"))}){Text(stringResource(R.string.history_owner_pick))}
                        TextButton(enabled=!state.busy,onClick={manager.refresh()}){Text(stringResource(R.string.history_owner_refresh))}
                    }
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        if(state.entries.isEmpty() && !state.busy)item{Text(stringResource(R.string.history_owner_empty))}
                        items(state.entries,key={it.id}){entry->OutlinedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                                Text(stringResource(when(entry.source?.role?:entry.hint?.source?.role) {
                                    HistorySyncOwnerRole.CONFIGURATION_INTENT->R.string.history_intent_kind_configuration
                                    HistorySyncOwnerRole.INTENT->R.string.history_intent_kind_schedule
                                    else->R.string.history_intent_kind_file
                                }),style=MaterialTheme.typography.titleSmall)
                                Text(DateFormat.getDateTimeInstance().format(Date(entry.modifiedAt))+" · "+(if(entry.bytes>0L) maxOf(1L,entry.bytes/1024L) else 0L)+" KB")
                                entry.workspace?.let{SelectionContainer{Text(it,style=MaterialTheme.typography.labelSmall)}}
                                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(enabled=!state.busy,onClick={unlocking=entry;workspace=entry.workspace.orEmpty();password=""}){Text(stringResource(R.string.history_owner_view))}
                                    OutlinedButton(enabled=!state.busy,onClick={exporting=entry;save.launch("forgemind-operation-"+entry.modifiedAt+".fmsintent")}){Text(stringResource(R.string.history_owner_export))}
                                }
                            }
                        }}
                    }
                }else {
                    Text(stringResource(R.string.history_intent_phase,preview.configurationPhase?.let{configurationIntentPhase(it)}
                        ?:intentPhase(checkNotNull(preview.phase))),style=MaterialTheme.typography.titleMedium)
                    if(preview.isConfiguration) {
                        Text(stringResource(R.string.history_intent_configuration_saved),style=MaterialTheme.typography.bodySmall)
                        SelectionContainer{Text(stringResource(R.string.history_intent_configuration_fingerprints,preview.operationId,preview.source.id,
                            preview.source.binding,preview.beforeFingerprint,preview.afterFingerprint,preview.expectedLocal),style=MaterialTheme.typography.labelSmall)}
                    }else {
                        Text(stringResource(R.string.history_intent_match,intentMatch(preview.match)),style=MaterialTheme.typography.bodySmall)
                        SelectionContainer {Text(stringResource(R.string.history_intent_fingerprints,preview.operationId,preview.source.id,
                            preview.source.binding,preview.beforeFingerprint,preview.afterFingerprint,preview.current?.binding.orEmpty(),preview.current?.fingerprint.orEmpty()),
                            style=MaterialTheme.typography.labelSmall)}
                    }
                    IntentPages(manager,preview,Modifier.weight(1f))
                    TextButton(enabled=!state.busy,onClick={manager.closePreview()}){Text(stringResource(R.string.history_owner_back))}
                }
                TextButton(enabled=!state.busy,onClick=onDismiss){Text(stringResource(R.string.action_cancel))}
            }
        }
    }
    unlocking?.let{entry->
        val valid=runCatching{UUID.fromString(workspace.trim()).toString()==workspace.trim()}.getOrDefault(false)
        AlertDialog(onDismissRequest={unlocking=null;password=""},title={Text(stringResource(R.string.history_owner_unlock))},
            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.history_owner_unlock_help))
                OutlinedTextField(value=workspace,onValueChange={workspace=it},singleLine=true,label={Text(stringResource(R.string.history_sync_workspace))})
                OutlinedTextField(value=password,onValueChange={password=it},singleLine=true,label={Text(stringResource(R.string.history_sync_owner_password))},
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),
                    visualTransformation=PasswordVisualTransformation())
                OutlinedButton(enabled=valid && !state.busy,onClick={manager.open(entry,workspace.trim(),null);password="";unlocking=null}){Text(stringResource(R.string.history_owner_saved_key))}
            }},confirmButton={Button(enabled=valid && password.length>=12 && !state.busy,onClick={
                val key=password.toCharArray();password="";unlocking=null;manager.open(entry,workspace.trim(),key)
            }){Text(stringResource(R.string.history_owner_unlock))}},dismissButton={TextButton(onClick={unlocking=null;password=""}){Text(stringResource(R.string.action_cancel))}})
    }
}
@Composable private fun intentPhase(phase:HistorySyncSchedulePhase)=stringResource(when(phase) {
    HistorySyncSchedulePhase.PREPARED->R.string.history_intent_prepared
    HistorySyncSchedulePhase.DATABASE_APPLIED->R.string.history_intent_database
    HistorySyncSchedulePhase.PREFERENCES_APPLIED->R.string.history_intent_preferences
    HistorySyncSchedulePhase.COMPLETE->R.string.history_intent_complete
    HistorySyncSchedulePhase.ABORTED->R.string.history_intent_aborted
})
@Composable private fun intentMatch(match:HistorySyncIntentMatch)=stringResource(when(match) {
    HistorySyncIntentMatch.BEFORE->R.string.history_intent_match_before
    HistorySyncIntentMatch.AFTER->R.string.history_intent_match_after
    HistorySyncIntentMatch.BOTH->R.string.history_intent_match_both
    HistorySyncIntentMatch.OTHER->R.string.history_intent_match_other
    HistorySyncIntentMatch.DIFFERENT_SELECTION->R.string.history_intent_match_selection
    HistorySyncIntentMatch.UNAVAILABLE->R.string.history_intent_match_unavailable
})
@Composable private fun configurationIntentPhase(phase:ConfigurationSyncPhase)=stringResource(when(phase) {
    ConfigurationSyncPhase.PREPARED->R.string.history_intent_prepared
    ConfigurationSyncPhase.DATABASE_APPLIED->R.string.history_intent_database
    ConfigurationSyncPhase.PROXY_APPLIED->R.string.history_intent_configuration_proxy
    ConfigurationSyncPhase.SECRETS_APPLIED->R.string.history_intent_configuration_secrets
    ConfigurationSyncPhase.PREFERENCES_APPLIED->R.string.history_intent_preferences
    ConfigurationSyncPhase.SCHEDULES_APPLIED->R.string.history_intent_configuration_schedules
    ConfigurationSyncPhase.LANGUAGE_APPLIED->R.string.history_intent_configuration_language
    ConfigurationSyncPhase.COMPLETE->R.string.history_intent_complete
    ConfigurationSyncPhase.ABORTED->R.string.history_intent_aborted
})
@Composable private fun intentItemName(item:HistorySyncIntentTask)=when(item.kind) {
    HistorySyncIntentItemKind.TASK->item.name
    HistorySyncIntentItemKind.CONFIGURATION_NATIVE->stringResource(R.string.history_intent_configuration_native)
    HistorySyncIntentItemKind.CONFIGURATION_SELECTED->stringResource(R.string.history_intent_configuration_selected)
    HistorySyncIntentItemKind.CONFIGURATION_SCHEDULES->stringResource(R.string.history_intent_configuration_tasks)
    HistorySyncIntentItemKind.CONFIGURATION_WITNESS->stringResource(R.string.history_intent_configuration_witness)
}
@Composable private fun IntentPages(manager:HistorySyncIntentOwnerManager,preview:HistorySyncIntentPreview,modifier:Modifier) {
    var selected by remember(preview.id){mutableStateOf(preview.tasks.firstOrNull()?.id)}
    var side by remember(preview.id){mutableStateOf(HistorySyncIntentSide.BEFORE)}
    var section by remember(preview.id){mutableStateOf(if(preview.isConfiguration)HistorySyncIntentSection.DETAILS else HistorySyncIntentSection.PROMPT)}
    var reveal by remember(preview.id,selected){mutableStateOf(false)}
    val hidden=preview.tasks.singleOrNull{it.id==selected}?.privateValues==true && !reveal
    var history by remember(preview.id,selected,side,section,reveal){mutableStateOf(listOf(0L))}
    var page by remember(preview.id,selected,side,section){mutableStateOf<HistorySyncReviewPage?>(null)}
    var failed by remember(preview.id,selected,side,section){mutableStateOf(false)}
    LaunchedEffect(preview.id,selected,side,section,history.last(),hidden) {
        page=null;failed=false;val id=selected?:return@LaunchedEffect
        if(hidden)return@LaunchedEffect
        try{page=manager.page(preview.id,id,side,section,history.last())}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){failed=true}
    }
    Column(modifier,verticalArrangement=Arrangement.spacedBy(6.dp)) {
        LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {items(preview.tasks,key={it.id}){task->
            FilterChip(selected=selected==task.id,onClick={selected=task.id},label={Text(intentItemName(task))})}}
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            for(value in HistorySyncIntentSide.entries)FilterChip(selected=side==value,onClick={side=value},label={Text(stringResource(
                if(value==HistorySyncIntentSide.BEFORE)R.string.history_intent_before else R.string.history_intent_after))})
            if(!preview.isConfiguration)for(value in HistorySyncIntentSection.entries)FilterChip(selected=section==value,onClick={section=value},label={Text(stringResource(
                if(value==HistorySyncIntentSection.PROMPT)R.string.history_intent_prompt else R.string.history_sync_review_details))})
        }
        if(preview.tasks.singleOrNull{it.id==selected}?.privateValues==true)OutlinedButton(onClick={reveal=!reveal}) {
            Text(stringResource(if(reveal)R.string.history_sync_configuration_hide else R.string.history_sync_configuration_reveal))
        }
        if(failed)Text(stringResource(R.string.history_owner_failed),color=MaterialTheme.colorScheme.error)
        key(selected,side,section,page?.offset,hidden){SelectionContainer(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            Text(when{selected==null->stringResource(R.string.history_owner_no_records)
                hidden->stringResource(R.string.history_intent_private_hidden)
                page?.missing==true->stringResource(R.string.history_intent_absent)
                page!=null->page?.text?.ifEmpty{stringResource(R.string.history_sync_review_empty)}.orEmpty()
                else->""})
        }}
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            TextButton(enabled=!hidden && history.size>1,onClick={history=history.dropLast(1)}){Text(stringResource(R.string.history_sync_review_previous_page))}
            TextButton(enabled=!hidden && page?.nextOffset!=null,onClick={page?.nextOffset?.let{history=history+it}}){Text(stringResource(R.string.history_sync_review_next_page))}
        }
    }
}
