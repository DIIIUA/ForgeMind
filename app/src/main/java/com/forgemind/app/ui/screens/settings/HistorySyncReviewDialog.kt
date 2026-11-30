package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.forgemind.app.R
import com.forgemind.app.data.sync.*
import com.forgemind.app.ui.MainViewModel
import kotlinx.coroutines.*

@Composable internal fun HistorySyncReviewDialog(vm:MainViewModel,review:HistorySyncReview,onDismiss:()->Unit) {
    var reader by remember(review.id){mutableStateOf<HistorySyncReviewReader?>(null)}
    var failed by remember(review.id){mutableStateOf(false)}
    var selected by remember(review.id){mutableStateOf(0)}
    val retained=remember(review.id){vm.historySyncReviewChoices(review)}
    var choices by remember(review.id){mutableStateOf(retained.history)}
    var configurationChoices by remember(review.id){mutableStateOf(retained.configuration)}
    var relatedKey by remember(review.id,selected){mutableStateOf<HistorySyncRecordKey?>(null)}
    val conflict=review.conflicts.getOrNull(selected)
    val configurationConflict=review.configurationConflicts.getOrNull(selected-review.conflicts.size)
    val shownKey=relatedKey?:conflict?.key
    var section by remember(review.id,selected,relatedKey){mutableStateOf(
        if(shownKey?.kind=="messages")HistorySyncReviewSection.TEXT else HistorySyncReviewSection.DETAILS)}
    var confirmed by remember(review.id){mutableStateOf(false)}
    var revealSecrets by remember(review.id,selected){mutableStateOf(false)}
    fun saveChoices(history:Map<HistorySyncRecordKey,HistorySyncSide>,configuration:Map<ConfigurationSyncKey,HistorySyncSide>) {
        choices=history;configurationChoices=configuration;confirmed=false
        vm.keepHistorySyncReviewChoices(review,HistorySyncReviewChoices(review.id,review.scope,review.token,history,configuration))
    }
    val state by vm.historySyncState.collectAsState();val profile by vm.historySyncProfile.collectAsState()
    val settingsBusy by vm.historySyncSettingsBusy.collectAsState()
    val busy=settingsBusy || state.phase in setOf(HistorySyncPhase.QUEUED,HistorySyncPhase.RUNNING,HistorySyncPhase.WAITING)
    val current=profile?.let{it.slot==review.scope.slot && it.revision==review.scope.revision && it.enabled}==true
    LaunchedEffect(review.id) {
        var opened:HistorySyncReviewReader?=null
        try {
            opened=vm.openHistorySyncReview(review);reader=opened
            awaitCancellation()
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){failed=true}
        finally{reader=null;withContext(NonCancellable+Dispatchers.IO){opened?.close()}}
    }
    Dialog(onDismissRequest=onDismiss,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxWidth().fillMaxHeight(.95f).padding(8.dp),shape=MaterialTheme.shapes.large) {
            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.history_sync_review_title),style=MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.history_sync_review_scope),style=MaterialTheme.typography.bodySmall)
                if(!current || state.issue==HistorySyncIssue.REVIEW_STALE)Text(stringResource(R.string.history_sync_review_stale),color=MaterialTheme.colorScheme.error)
                if(state.issue==HistorySyncIssue.SELECTION_INVALID)Text(stringResource(R.string.history_sync_selection_invalid),color=MaterialTheme.colorScheme.error)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled=!busy,onClick=vm::synchronizeHistory){Text(stringResource(R.string.history_sync_review_refresh))}
                    TextButton(onClick=onDismiss){Text(stringResource(android.R.string.cancel))}
                }
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled=selected>0,onClick={selected--;confirmed=false}){Text("←")}
                    Text(stringResource(R.string.history_sync_review_position,selected+1,review.count),Modifier.weight(1f))
                    OutlinedButton(enabled=selected<review.count-1,onClick={selected++;confirmed=false}){Text("→")}
                }
                if(conflict!=null && (conflict.related.isNotEmpty() || conflict.reason!=HistorySyncConflictReason.ROW)) {
                    Text(stringResource(when(conflict.reason) {
                        HistorySyncConflictReason.HIERARCHY->R.string.history_sync_hierarchy_conflict
                        HistorySyncConflictReason.CAPACITY->R.string.history_sync_capacity_conflict
                        else->R.string.history_sync_dependency_conflict
                    }),style=MaterialTheme.typography.bodySmall)
                }
                if(conflict!=null && conflict.related.isNotEmpty()) {
                    Text(stringResource(R.string.history_sync_related_records,conflict.related.size),style=MaterialTheme.typography.labelMedium)
                    LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        item{FilterChip(selected=relatedKey==null,onClick={relatedKey=null},label={Text(stringResource(R.string.history_sync_review_primary))})}
                        items(conflict.related,key={it.kind+":"+it.id}){key->
                            FilterChip(selected=relatedKey==key,onClick={relatedKey=key},label={Text(reviewKind(key.kind)+" · "+key.id)})
                        }
                    }
                }
                if(configurationConflict!=null) {
                    Text(configurationKindLabel(configurationConflict.key.kind),style=MaterialTheme.typography.titleMedium)
                    Text(configurationScopeLabel(configurationConflict.key.kind.scope),style=MaterialTheme.typography.labelMedium)
                    SelectionContainer{Text(configurationConflict.key.id,style=MaterialTheme.typography.labelSmall)}
                    if(configurationConflict.key.kind.scope==ConfigurationSyncScope.SECRETS) {
                        OutlinedButton(onClick={revealSecrets=!revealSecrets}) {
                            Text(stringResource(if(revealSecrets)R.string.history_sync_configuration_hide else R.string.history_sync_configuration_reveal))
                        }
                    }
                }else if(shownKey!=null) {
                    Text(reviewKind(shownKey.kind),style=MaterialTheme.typography.titleMedium)
                    SelectionContainer{Text(shownKey.id,style=MaterialTheme.typography.labelSmall)}
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        for(value in HistorySyncReviewSection.entries)FilterChip(selected=section==value,onClick={section=value},
                            label={Text(stringResource(when(value) {
                                HistorySyncReviewSection.TEXT->R.string.history_sync_review_text
                                HistorySyncReviewSection.THINKING->R.string.history_sync_review_thinking
                                HistorySyncReviewSection.DETAILS->R.string.history_sync_review_details
                            }))})
                    }
                }
                if(failed)Text(stringResource(R.string.history_sync_review_unavailable),color=MaterialTheme.colorScheme.error)
                val opened=reader
                if(opened==null && !failed)LinearProgressIndicator(Modifier.fillMaxWidth())
                LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    if(opened!=null)for(side in HistorySyncSide.entries)item(key=review.id+selected+shownKey.toString()+side+section) {
                        if(configurationConflict!=null)ConfigurationReviewSide(opened,configurationConflict,side,
                            configurationChoices[configurationConflict.key]==side,!busy,
                            hidden=configurationConflict.key.kind.scope==ConfigurationSyncScope.SECRETS && !revealSecrets) {
                            saveChoices(choices,configurationChoices+(configurationConflict.key to side))
                        }else if(shownKey!=null)ReviewSide(opened,shownKey,review.conflicts.singleOrNull{it.key==shownKey},side,section,choices[shownKey]==side,!busy) {
                            saveChoices(choices+(shownKey to side),configurationChoices)
                        }
                    }
                }
                Text(stringResource(R.string.history_sync_review_chosen,choices.size+configurationChoices.size,review.count))
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(enabled=!busy,onClick={saveChoices(review.conflicts.associate{it.key to HistorySyncSide.LOCAL},
                        review.configurationConflicts.associate{it.key to HistorySyncSide.LOCAL})}) {
                        Text(stringResource(R.string.history_sync_review_all_local))
                    }
                    OutlinedButton(enabled=!busy,onClick={saveChoices(review.conflicts.associate{it.key to HistorySyncSide.REMOTE},
                        review.configurationConflicts.associate{it.key to HistorySyncSide.REMOTE})}) {
                        Text(stringResource(R.string.history_sync_review_all_remote))
                    }
                }
                Row {
                    Checkbox(checked=confirmed,enabled=!busy,onCheckedChange={confirmed=it})
                    Text(stringResource(R.string.history_sync_review_confirm),Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                }
                Button(enabled=!failed && opened!=null && current && !busy && confirmed && choices.size+configurationChoices.size==review.count,
                    onClick={vm.resolveHistorySyncReview(review,choices.toMap(),configurationChoices.toMap())}) {
                    Text(stringResource(R.string.history_sync_review_apply))
                }
            }
        }
    }
}
@Composable private fun ConfigurationReviewSide(reader:HistorySyncReviewReader,conflict:ConfigurationSyncConflict,
    side:HistorySyncSide,chosen:Boolean,enabled:Boolean,hidden:Boolean,onChoose:()->Unit) {
    val key=conflict.key
    var page by remember(reader,key,side){mutableStateOf<HistorySyncReviewPage?>(null)}
    var offsets by remember(reader,key,side){mutableStateOf(listOf(0L))}
    var index by remember(reader,key,side){mutableStateOf(0)}
    var failed by remember(reader,key,side){mutableStateOf(false)}
    val offset=offsets[index]
    LaunchedEffect(reader,key,side,offset,hidden) {
        page=null;failed=false
        if(hidden)return@LaunchedEffect
        try {
            page=withContext(Dispatchers.IO){val coroutine=currentCoroutineContext()
                reader.configurationPage(key,side,offset){coroutine.ensureActive()}}
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){failed=true}
    }
    val deleted=if(side==HistorySyncSide.LOCAL)conflict.local==null else conflict.remote==null
    Surface(shape=MaterialTheme.shapes.medium,color=MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text(stringResource(if(side==HistorySyncSide.LOCAL)R.string.history_sync_review_local else R.string.history_sync_review_remote),
                style=MaterialTheme.typography.titleMedium)
            val value=page
            when {
                deleted->Text(stringResource(R.string.history_sync_review_deleted),color=MaterialTheme.colorScheme.error)
                hidden->Text(stringResource(R.string.history_sync_configuration_hidden),style=MaterialTheme.typography.bodySmall)
                failed->Text(stringResource(R.string.history_sync_review_unavailable),color=MaterialTheme.colorScheme.error)
                value==null->LinearProgressIndicator(Modifier.fillMaxWidth())
                value.missing->Text(stringResource(R.string.history_sync_review_unavailable),color=MaterialTheme.colorScheme.error)
                else->SelectionContainer{Text(value.text.ifEmpty{stringResource(R.string.history_sync_review_empty)})}
            }
            if(!hidden && !deleted)Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                TextButton(enabled=index>0,onClick={index--}){Text(stringResource(R.string.history_sync_review_previous_page))}
                TextButton(enabled=value?.nextOffset!=null,onClick={value?.nextOffset?.let{next->
                    if(index==offsets.lastIndex)offsets=offsets+next;index++}}){Text(stringResource(R.string.history_sync_review_next_page))}
            }
            FilterChip(enabled=enabled && (hidden || value!=null && !failed),selected=chosen,onClick=onChoose,
                label={Text(stringResource(if(deleted)R.string.history_sync_review_choose_delete else R.string.history_sync_review_choose))})
        }
    }
}
@Composable private fun configurationKindLabel(kind:ConfigurationSyncKind)=stringResource(when(kind) {
    ConfigurationSyncKind.PREFERENCE->R.string.history_sync_configuration_kind_preference
    ConfigurationSyncKind.PROVIDER->R.string.history_sync_configuration_kind_provider
    ConfigurationSyncKind.MCP->R.string.history_sync_configuration_kind_mcp
    ConfigurationSyncKind.SSH->R.string.history_sync_configuration_kind_ssh
    ConfigurationSyncKind.SECRET->R.string.history_sync_configuration_kind_secret
    ConfigurationSyncKind.PROXY->R.string.history_sync_configuration_kind_proxy
    ConfigurationSyncKind.PROVIDER_PRIVATE->R.string.history_sync_configuration_kind_provider_private
    ConfigurationSyncKind.MCP_PRIVATE->R.string.history_sync_configuration_kind_mcp_private
    ConfigurationSyncKind.SSH_PRIVATE->R.string.history_sync_configuration_kind_ssh_private
    ConfigurationSyncKind.PREFERENCE_PRIVATE->R.string.history_sync_configuration_kind_preference_private
})
@Composable private fun ReviewSide(reader:HistorySyncReviewReader,key:HistorySyncRecordKey,conflict:HistorySyncConflict?,side:HistorySyncSide,
    section:HistorySyncReviewSection,chosen:Boolean,enabled:Boolean,onChoose:()->Unit) {
    var page by remember(reader,key,side,section){mutableStateOf<HistorySyncReviewPage?>(null)}
    var offsets by remember(reader,key,side,section){mutableStateOf(listOf(0L))}
    var index by remember(reader,key,side,section){mutableStateOf(0)}
    var failed by remember(reader,key,side,section){mutableStateOf(false)}
    var heading by remember(reader,key){mutableStateOf<HistorySyncReviewHeading?>(null)}
    val offset=offsets[index]
    LaunchedEffect(reader,key,side,section,offset) {
        page=null;failed=false
        try {
            val loaded=withContext(Dispatchers.IO) {
                val coroutine=currentCoroutineContext()
                reader.heading(key) to reader.page(key,side,section,offset){coroutine.ensureActive()}
            }
            heading=loaded.first;page=loaded.second
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){failed=true}
    }
    Surface(shape=MaterialTheme.shapes.medium,color=MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text(stringResource(if(side==HistorySyncSide.LOCAL)R.string.history_sync_review_local else R.string.history_sync_review_remote),
                style=MaterialTheme.typography.titleMedium)
            heading?.takeIf{it.title.isNotEmpty()}?.let{Text(it.title,maxLines=2,overflow=TextOverflow.Ellipsis)}
            val value=page
            if(failed)Text(stringResource(R.string.history_sync_review_unavailable),color=MaterialTheme.colorScheme.error)
            else if(value==null)LinearProgressIndicator(Modifier.fillMaxWidth())
            else if(value.missing)Text(stringResource(if(conflict==null)R.string.history_sync_review_context_absent else R.string.history_sync_review_deleted),color=MaterialTheme.colorScheme.error)
            else SelectionContainer{Text(value.text.ifEmpty{stringResource(R.string.history_sync_review_empty)})}
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                TextButton(enabled=index>0,onClick={index--}){Text(stringResource(R.string.history_sync_review_previous_page))}
                TextButton(enabled=value?.nextOffset!=null,onClick={
                    value?.nextOffset?.let{next->if(index==offsets.lastIndex)offsets=offsets+next;index++}
                }){Text(stringResource(R.string.history_sync_review_next_page))}
            }
            if(conflict!=null) {
                val deleted=if(side==HistorySyncSide.LOCAL)conflict.local==null else conflict.remote==null
                FilterChip(enabled=enabled && value!=null && !failed,selected=chosen,onClick=onChoose,
                    label={Text(stringResource(if(deleted)R.string.history_sync_review_choose_delete else R.string.history_sync_review_choose))})
            }
        }
    }
}
@Composable internal fun reviewKind(kind:String)=stringResource(when(kind) {
    "messages"->R.string.history_sync_kind_message
    "sessions"->R.string.history_sync_kind_chat
    "folders"->R.string.history_sync_kind_folder
    "assistants"->R.string.history_sync_kind_assistant
    "memoryNotes"->R.string.history_sync_kind_memory
    "memoryProposals"->R.string.history_sync_kind_proposal
    "schedules"->R.string.history_sync_kind_schedule
    "snapshots"->R.string.history_sync_kind_snapshot
    "knowledgeDocuments"->R.string.history_sync_kind_knowledge
    "compactionCheckpoints"->R.string.history_sync_kind_context
    else->R.string.history_sync_kind_usage
})
