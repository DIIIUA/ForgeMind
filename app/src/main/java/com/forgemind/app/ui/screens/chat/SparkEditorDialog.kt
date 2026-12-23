package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.model.*
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.components.sparkAccentColor

/** Connection metadata only: no editable or copied credentials in a chat's profile. */
@Composable
internal fun SparkEditorDialog(vm: MainViewModel, request: MainViewModel.SparkEditorRequest,
    current: ChatSessionEntity?, onConnections: () -> Unit) {
    val settings by vm.voiceSettings.collectAsState()
    val loadedCatalog by vm.realtimeVoiceCatalog.collectAsState()
    val original=current?.takeIf { it.id==request.sessionId }
    val initial=remember(request) { original?.let { SparkChatConfig.decode(it.sparkConfigJson) } ?: SparkChatConfig() }
    val connections=settings.speechConnections.filter { it.kind==SpeechConnectionKind.REALTIME }
    var title by remember(request) { mutableStateOf(original?.title.orEmpty()) }
    var selected by remember(request) { mutableStateOf(initial.speechConnectionId.ifBlank {
        connections.firstOrNull { it.id==settings.activeRealtimeConnectionId }?.id ?: connections.firstOrNull()?.id.orEmpty()
    }) }
    var model by remember(request) { mutableStateOf(original?.modelId ?: connections.firstOrNull { it.id==selected }?.realtime?.model.orEmpty()) }
    var voice by remember(request) { mutableStateOf(initial.voice.ifBlank { connections.firstOrNull { it.id==selected }?.realtime?.voice.orEmpty() }) }
    var context by remember(request) {mutableStateOf(initial.context ?: connections.firstOrNull {it.id==selected}?.realtime?.context ?: RealtimeContextSettings())}
    val projection=SparkChatConfig(selected,voice,context).resolve(settings,model)
    val target = projection?.let { projected ->
        com.forgemind.app.voice.realtime.RealtimeVoiceCatalog.target(projected.effectiveRealtimeProfile(), vm.realtimeConfig(projected))
    }
    val catalog = loadedCatalog.takeIf { it.target == target }
        ?: com.forgemind.app.voice.realtime.RealtimeCatalogState()
    // The per-Spark profile is always realtime; do not write the global hands-free backend.
    LaunchedEffect(target) {
        kotlinx.coroutines.delay(400)
        projection?.let { vm.loadRealtimeVoiceCatalog(it) }
    }
    AlertDialog(
        onDismissRequest={ vm.sparkEditor.value=null }, containerColor=ForgeColors.SurfaceCard,
        title={ Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Icon(FmIcons.AiSpark,null,tint=sparkAccentColor(),modifier=Modifier.size(24.dp))
            Text(stringResource(if(request.voiceOnly) R.string.voice_handsfree_title else if(request.sessionId==null) R.string.spark_new else R.string.spark_profile))
        } },
        text={ Column(Modifier.fillMaxWidth().heightIn(max=480.dp).verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(12.dp)) {
            if(request.voiceOnly) {
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected=false, enabled=false, onClick={}, label={Text(stringResource(R.string.voice_standard))})
                    FilterChip(selected=true, onClick={}, label={Text(stringResource(R.string.voice_realtime))})
                }
            } else {
                Text(stringResource(R.string.spark_about),color=ForgeColors.TextSecondary,style=MaterialTheme.typography.bodySmall)
                OutlinedTextField(title,{title=it},label={Text(stringResource(R.string.spark_title))},singleLine=true,modifier=Modifier.fillMaxWidth())
            }
            if(connections.isEmpty()) Text(stringResource(R.string.spark_connection_required),color=ForgeColors.TextSecondary)
            SparkChoiceField(stringResource(R.string.spark_connection),connections.firstOrNull { it.id==selected }?.name.orEmpty(),
                connections.map { it.id to it.name },editable=false,onValue={ id ->
                    if(selected!=id) connections.firstOrNull { it.id==id }?.realtime?.let { profile ->
                        model=profile.model;voice=profile.voice;context=profile.context
                    }
                    selected=id
                })
            SparkChoiceField(stringResource(R.string.spark_model),model,catalog.models.options.map { it.id to it.name },onValue={model=it})
            SparkChoiceField(stringResource(R.string.spark_voice),voice,catalog.voices.options.map { it.id to it.name },onValue={voice=it})
            TextButton(onClick={projection?.let {vm.loadRealtimeVoiceCatalog(it,force=true)}},enabled=projection!=null && !catalog.loading) {
                Text(stringResource(if(catalog.loading) R.string.spark_loading else R.string.spark_load_catalogs))
            }
            if(catalog.models.issue!=null || catalog.voices.issue!=null)
                Text(stringResource(R.string.spark_catalog_hint),style=MaterialTheme.typography.bodySmall,color=ForgeColors.TextSecondary)
            if(!request.voiceOnly) com.forgemind.app.ui.components.SettingsDisclosure(stringResource(R.string.live_context_title)) {
                com.forgemind.app.ui.components.RealtimeContextEditor(context,
                    connections.firstOrNull {it.id==selected}?.realtime ?: RealtimeVoiceProfile()) {context=it}
            }
            TextButton(onClick={vm.sparkEditor.value=null;onConnections()}) {Text(stringResource(R.string.spark_connections))}
        } },
        confirmButton={ TextButton(onClick={vm.saveSpark(title,selected,model,voice,context)},enabled=projection!=null && model.isNotBlank()) {
            Text(stringResource(if(request.sessionId==null) R.string.spark_create_action else R.string.spark_save))
        } },
        dismissButton={TextButton(onClick={vm.sparkEditor.value=null}) {Text(stringResource(android.R.string.cancel))}}
    )
}

@Composable
private fun SparkChoiceField(label: String, value: String, choices: List<Pair<String,String>>,
    editable: Boolean = true, onValue: (String) -> Unit) {
    var expanded by remember {mutableStateOf(false)}
    Box(Modifier.fillMaxWidth()) {
        OutlinedTextField(value,onValueChange={if(editable) onValue(it)},readOnly=!editable,
            modifier=Modifier.fillMaxWidth(),label={Text(label)},singleLine=true,
            trailingIcon={TextButton(onClick={expanded=!expanded},enabled=choices.isNotEmpty()) {Text("▾")}})
        DropdownMenu(expanded,{expanded=false},modifier=Modifier.heightIn(max=260.dp)) {
            choices.filter { !editable || value.isBlank() || it.first.contains(value,true) || it.second.contains(value,true) }
                .ifEmpty { choices }.forEach { (id,name) ->
                    DropdownMenuItem(text={Text(name)},onClick={onValue(id);expanded=false})
                }
        }
    }
}
