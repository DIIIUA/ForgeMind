package com.forgemind.app.ui.screens.chat

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.forgemind.app.R
import com.forgemind.app.agent.team.*
import com.forgemind.app.data.db.AssistantProfileEntity
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.theme.ForgeColors
import java.text.DateFormat
import java.util.Date
import com.forgemind.app.ui.components.CompactFeatureDialog

@Composable
fun TeamWorkspaceDialog(vm: MainViewModel,parentId: String) {
    val providers by vm.providerConfigs.collectAsState()
    val profiles by vm.assistantProfiles.collectAsState()
    val settings by vm.agentSettings.collectAsState()
    val observedPage by vm.teamWorkspace.collectAsState()
    val page=TeamWorkspacePolicy.visiblePage(observedPage,parentId)
    val error by vm.teamWorkspaceError.collectAsState()
    val runningIds by vm.runningAgentSessionIds.collectAsState()
    val running = parentId in runningIds
    val busy by vm.groupWorkspaceBusy.collectAsState()
    val groupView by vm.groupConversation.collectAsState()
    val group=groupView.takeIf { it.sessionId==parentId }?.state?.takeIf { it.enabled }
    val parent by vm.currentSession.collectAsState()
    val context=LocalContext.current
    var question by remember(parentId) { mutableStateOf("") }
    var useTools by remember(parentId) { mutableStateOf(false) }
    var shownError by remember(parentId) { mutableStateOf<String?>(null) }
    var errorOffset by remember(parentId) { mutableStateOf(0) }
    var targetRows by remember(parentId) {
        val configured=providers.values.filter { !it.requiresApiKey() || it.parsedKeys().isNotEmpty() }
        val first=providers[parent?.providerId] ?: configured.firstOrNull() ?: providers.values.firstOrNull()
        val second=configured.firstOrNull { it.providerId!=first?.providerId } ?: first
        mutableStateOf(listOfNotNull(first,second).map {
            java.util.UUID.randomUUID().toString() to TeamComparisonTarget(it.modelId.take(120).ifBlank { it.providerId },it.providerId,it.modelId)
        })
    }
    LaunchedEffect(parentId, providers.isNotEmpty()) {
        if (targetRows.isEmpty() && providers.isNotEmpty()) {
            val configured = providers.values.filter { !it.requiresApiKey() || it.parsedKeys().isNotEmpty() }
            val first = providers[parent?.providerId] ?: configured.firstOrNull() ?: providers.values.firstOrNull()
            val second = configured.firstOrNull { it.providerId != first?.providerId } ?: first
            targetRows = listOfNotNull(first, second).map {
                java.util.UUID.randomUUID().toString() to TeamComparisonTarget(it.modelId.take(120).ifBlank { it.providerId }, it.providerId, it.modelId)
            }
        }
    }
    val targets = remember(targetRows) { targetRows.map { it.second } }
    val valid=runCatching { TeamWorkspacePolicy.tasks(question,targets,useTools) }.isSuccess
    val groupValid=runCatching { GroupConversationPolicy.tasks(question,targets,useTools) }.isSuccess
    val profilesReady=targets.all { it.profileId==null || profiles.any { profile -> profile.id==it.profileId } }
    val credentialsReady=targets.all { target -> providers[target.providerId]?.let { !it.requiresApiKey() || it.parsedKeys().isNotEmpty() }==true }
    CompactFeatureDialog(stringResource(if(group!=null) R.string.group_title else R.string.team_workspace_title),vm::closeTeamWorkspace,scrollable=false) {
            LazyColumn(Modifier.fillMaxWidth().weight(1f,fill=false),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                item {
                    Text(stringResource(if(group!=null) R.string.group_description else R.string.team_workspace_description),style=MaterialTheme.typography.bodySmall)
                }
                if(group!=null) item {
                    group.participants.forEach { member ->
                        Text("${member.role} · ${member.providerId} / ${member.modelId}",style=MaterialTheme.typography.bodyMedium)
                        if(member.started) TextButton(onClick={vm.closeTeamWorkspace();vm.selectSession(member.childSessionId)}) {
                            Text(stringResource(R.string.group_open_participant))
                        }
                    }
                    OutlinedButton(enabled=!running && !busy,onClick={vm.leaveGroupConversation(parentId,group.revision)}) {
                        Text(stringResource(R.string.group_leave))
                    }
                    Text(stringResource(R.string.group_leave_hint),style=MaterialTheme.typography.bodySmall)
                }
                item { OutlinedTextField(question,{question=it},label={Text(stringResource(R.string.team_question))},
                    minLines=3,modifier=Modifier.fillMaxWidth(),enabled=!running && !busy) }
                if(group==null) items(targetRows,key={"target-${it.first}"}) { (uid, target) ->
                    val index = targetRows.indexOfFirst { it.first == uid }.coerceAtLeast(0)
                    TeamTargetEditor(index,target,providers,profiles,!running && !busy,
                        onChange={ value -> targetRows=targetRows.map { if (it.first == uid) uid to value else it } },
                        onRemove=if(targetRows.size>2) ({ targetRows=targetRows.filterNot { it.first == uid } }) else null)
                }
                item {
                    if(group==null) {
                    if(targetRows.size<4) TextButton(enabled=!running && providers.isNotEmpty(),onClick={
                        providers.values.firstOrNull()?.let { provider ->
                            targetRows=targetRows+(java.util.UUID.randomUUID().toString() to TeamComparisonTarget(provider.modelId.take(120).ifBlank { provider.providerId },provider.providerId,provider.modelId))
                        }
                    }) { Text(stringResource(R.string.team_add_participant)) }
                    Row {
                        Checkbox(useTools,{useTools=it},enabled=!running && !busy && (settings.enableTools || useTools))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.team_use_tools))
                            Text(stringResource(R.string.team_use_tools_hint),style=MaterialTheme.typography.bodySmall)
                        }
                    }
                    if(!profilesReady) Text(stringResource(R.string.vm_err_profile_deleted),color=MaterialTheme.colorScheme.error)
                    if(!credentialsReady) Text(stringResource(R.string.team_credentials_needed),color=MaterialTheme.colorScheme.error)
                    if(targets.size>=2 && targets.distinctBy { Triple(it.profileId,it.providerId,it.modelId) }.size!=targets.size)
                        Text(stringResource(R.string.group_same_model_hint),style=MaterialTheme.typography.bodySmall)
                    if(error!=null) Text(error.orEmpty(),color=MaterialTheme.colorScheme.error)
                    Button(enabled=!running && !busy && valid && credentialsReady && profilesReady && (!useTools || settings.enableTools),onClick={
                        vm.startTeamComparison(parentId,question,targets,useTools)
                    }) { Text(stringResource(R.string.team_compare)) }
                    OutlinedButton(enabled=!running && !busy && groupValid && credentialsReady && profilesReady && (!useTools || settings.enableTools),onClick={
                        vm.createGroupConversation(parentId,question,targets,useTools)
                    }) { Text(stringResource(R.string.group_create)) }
                    Text(stringResource(R.string.group_create_hint),style=MaterialTheme.typography.bodySmall)
                    } else {
                        Button(enabled=!running && !busy && question.isNotBlank(),onClick={
                            if(vm.sendGroupConversation(parentId,question)) question=""
                        }) { Text(stringResource(R.string.group_send)) }
                        if(error!=null) Text(error.orEmpty(),color=MaterialTheme.colorScheme.error)
                    }
                    if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if(running) Text(stringResource(R.string.team_running),style=MaterialTheme.typography.bodySmall)
                    HorizontalDivider(Modifier.padding(top=12.dp))
                    Text(stringResource(R.string.team_saved_results),style=MaterialTheme.typography.titleMedium)
                }
                if(page.entries.isEmpty()) item { Text(stringResource(R.string.team_no_results),style=MaterialTheme.typography.bodySmall) }
                page.entries.groupBy { it.record.groupId }.forEach { (_,entries) ->
                    item(key="group-${entries.first().record.groupId}") {
                        Text(DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(entries.first().record.createdAt)),
                            style=MaterialTheme.typography.labelLarge)
                    }
                    items(entries,key={it.record.childSessionId}) { entry ->
                        OutlinedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                                Text(entry.record.role,style=MaterialTheme.typography.titleMedium)
                                if(group==null && entry.questionPreview.isNotEmpty()) Text(entry.questionPreview,style=MaterialTheme.typography.bodySmall)
                                Text(entry.record.providerId+" / "+entry.record.modelId,style=MaterialTheme.typography.bodySmall)
                                Text(stringResource(if(entry.record.mode=="agent") R.string.team_mode_agent else R.string.team_mode_review),style=MaterialTheme.typography.labelSmall)
                                Text(teamStatusLabel(entry.status),color=if(entry.status=="COMPLETED") ForgeColors.AccentEmerald else ForgeColors.TextSecondary)
                                Text(stringResource(R.string.team_result_sizes,Formatter.formatShortFileSize(context,entry.contentBytes),
                                    Formatter.formatShortFileSize(context,entry.thinkingBytes)),style=MaterialTheme.typography.bodySmall)
                                if(entry.preview.isNotEmpty()) {
                                    Text(stringResource(R.string.team_answer_preview),style=MaterialTheme.typography.labelSmall)
                                    Text(entry.preview+if(entry.contentBytes>entry.preview.toByteArray(Charsets.UTF_8).size) "…" else "",style=MaterialTheme.typography.bodyMedium)
                                }
                                if(!entry.record.error.isNullOrBlank()) TextButton(onClick={shownError=entry.record.error;errorOffset=0}) {
                                    Text(stringResource(R.string.team_error_details))
                                }
                                TextButton(enabled=entry.status!="DELETED",onClick={vm.closeTeamWorkspace();vm.selectSession(entry.record.childSessionId)}) {
                                    Text(stringResource(R.string.team_open_answer))
                                }
                            }
                        }
                    }
                }
                item {
                    if(page.invalidRecords>0) Text(stringResource(R.string.team_unavailable_records),style=MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        if(page.offset>0) OutlinedButton(onClick={vm.teamWorkspacePage((page.offset-40).coerceAtLeast(0))}) { Text(stringResource(R.string.team_previous)) }
                        if(page.hasNext) OutlinedButton(onClick={vm.teamWorkspacePage(page.offset+40)}) { Text(stringResource(R.string.team_next)) }
                    }
                }
            }
    }
    shownError?.let { full ->
        val part=AgentTeamPolicy.page(full,errorOffset,1200)
        AlertDialog(onDismissRequest={shownError=null},title={Text(stringResource(R.string.team_error_title))},
            text={Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState())) {
                Text(part.second)
                Row {
                    if(part.first>0) TextButton(onClick={errorOffset=(part.first-1200).coerceAtLeast(0)}) { Text(stringResource(R.string.team_previous)) }
                    if(part.first+part.second.length<full.length) TextButton(onClick={errorOffset=part.first+part.second.length}) { Text(stringResource(R.string.team_next)) }
                }
            }},confirmButton={TextButton(onClick={shownError=null}) {Text(stringResource(R.string.action_close))}})
    }
}

@Composable
private fun TeamTargetEditor(index: Int,target: TeamComparisonTarget,providers: Map<String,ProviderConfig>,
    profiles: List<AssistantProfileEntity>,enabled: Boolean,onChange: (TeamComparisonTarget)->Unit,onRemove: (() -> Unit)?) {
    var providerMenu by remember { mutableStateOf(false) }
    var profileMenu by remember { mutableStateOf(false) }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.team_participant,index+1),style=MaterialTheme.typography.titleSmall)
            Box {
                OutlinedButton(enabled=enabled,onClick={profileMenu=true}) {
                    Text(profiles.firstOrNull { it.id==target.profileId }?.name ?: stringResource(R.string.team_without_profile))
                }
                DropdownMenu(profileMenu,{profileMenu=false},modifier=Modifier.heightIn(max=300.dp)) {
                    DropdownMenuItem(text={Text(stringResource(R.string.team_without_profile))},onClick={onChange(target.copy(profileId=null,role=target.modelId.take(120).ifBlank { target.providerId }));profileMenu=false})
                    profiles.forEach { profile -> DropdownMenuItem(text={Text(profile.name)},onClick={
                        val provider=profile.defaultProviderId.ifBlank { target.providerId }
                        val model=profile.defaultModelId.ifBlank { providers[provider]?.modelId ?: target.modelId }
                        onChange(target.copy(role=profile.name.take(120),profileId=profile.id,providerId=provider,modelId=model));profileMenu=false
                    }) }
                }
            }
            Box {
                OutlinedButton(enabled=enabled,onClick={providerMenu=true}) { Text(providers[target.providerId]?.customDisplayName?.ifBlank { target.providerId } ?: target.providerId) }
                DropdownMenu(providerMenu,{providerMenu=false},modifier=Modifier.heightIn(max=300.dp)) {
                    providers.values.forEach { provider -> DropdownMenuItem(text={Text(provider.customDisplayName.ifBlank { provider.providerId })},onClick={
                        val updatedRole = if (target.profileId == null) provider.modelId.take(120).ifBlank { provider.providerId } else target.role
                        onChange(target.copy(providerId=provider.providerId,modelId=provider.modelId,role=updatedRole));providerMenu=false
                    }) }
                }
            }
            OutlinedTextField(target.modelId,{onChange(target.copy(modelId=it,role=(profiles.firstOrNull { p -> p.id==target.profileId }?.name ?: it).take(120)))},
                label={Text(stringResource(R.string.assistant_default_model_label))},singleLine=true,enabled=enabled,modifier=Modifier.fillMaxWidth())
            if(onRemove!=null) TextButton(enabled=enabled,onClick=onRemove) { Text(stringResource(R.string.action_delete)) }
        }
    }
}

@Composable
private fun teamStatusLabel(status: String): String = stringResource(when(status) {
    "RUNNING" -> R.string.team_status_running
    "COMPLETED" -> R.string.team_status_completed
    "PAUSED" -> R.string.team_status_paused
    "OUTPUT_LIMIT","BUDGET_LIMIT" -> R.string.team_status_limit
    "STOPPED" -> R.string.team_status_stopped
    "TIMED_OUT" -> R.string.team_status_timeout
    "DELETED" -> R.string.team_status_deleted
    "SUPERSEDED" -> R.string.team_status_superseded
    "FAILED" -> R.string.team_status_failed
    "SKIPPED" -> R.string.team_status_skipped
    else -> R.string.team_status_incomplete
})
