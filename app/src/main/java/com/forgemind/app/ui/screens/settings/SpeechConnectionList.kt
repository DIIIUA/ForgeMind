package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.model.*
import com.forgemind.app.quickcontrols.QuickControlPinButton
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.*
import com.forgemind.app.ui.theme.*
import com.forgemind.app.voice.SpeechEndpointTemplate
import java.util.UUID

/** Shared by full-screen settings and the floating chat. Templates never overwrite saved records. */
@Composable
internal fun SpeechConnectionList(vm: MainViewModel, kind: SpeechConnectionKind, onOpenCredentials: (() -> Unit)? = null) {
    val saved by vm.voiceSettings.collectAsState()
    val entries = saved.speechConnections.filter { it.kind == kind }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<SpeechConnection?>(null) }
    var deleting by remember { mutableStateOf<SpeechConnection?>(null) }
    val builtins = when(kind) {
        SpeechConnectionKind.STT -> listOf("android" to stringResource(R.string.speech_android))
        SpeechConnectionKind.TTS -> listOf("edge" to "Microsoft Edge", "android" to stringResource(R.string.speech_android))
        SpeechConnectionKind.REALTIME -> listOf("standard" to stringResource(R.string.voice_standard))
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        builtins.forEach { (id, name) ->
            val selected = when(kind) {
                SpeechConnectionKind.STT -> saved.sttProvider == SttProviderType.ANDROID_SPEECH
                SpeechConnectionKind.TTS -> saved.ttsProvider == if(id == "edge") TtsProviderType.MICROSOFT_EDGE else TtsProviderType.ANDROID_TTS
                SpeechConnectionKind.REALTIME -> saved.handsFreeBackend == HandsFreeBackend.STANDARD
            }
            Row(Modifier.fillMaxWidth().clickable { vm.selectSpeechBuiltin(kind,id) }, verticalAlignment=Alignment.CenterVertically) {
                RadioButton(selected, { vm.selectSpeechBuiltin(kind,id) })
                Text(name, Modifier.weight(1f), color=ForgeColors.TextPrimary)
            }
        }
        entries.forEach { entry ->
            val selected = SpeechConnections.isSelected(saved,entry)
            Surface(color=if(selected) ForgeColors.AccentTint else ForgeColors.SurfaceElevated, shape=ForgeRadius.ShapeM,
                border=BorderStroke(1.dp,if(selected) ForgeColors.AccentText else ForgeColors.BorderSubtle)) {
                Column(Modifier.padding(horizontal=8.dp,vertical=4.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        RadioButton(selected,{ vm.selectSpeechConnection(entry.id) })
                        Column(Modifier.weight(1f).clickable { vm.selectSpeechConnection(entry.id) }) {
                            Text(entry.name,color=ForgeColors.TextPrimary,maxLines=2,overflow=TextOverflow.Ellipsis)
                            Text(listOf(entry.model,entry.voice).filter { it.isNotBlank() }.joinToString(" · ").ifBlank {
                                stringResource(R.string.speech_endpoint)
                            },color=ForgeColors.TextSecondary,fontSize=ForgeType.Caption,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                        QuickControlPinButton("speech:${entry.id}",entry.name)
                    }
                    Row(Modifier.align(Alignment.End)) {
                        TextButton(onClick={ editing=entry }) { Text(stringResource(R.string.speech_connection_edit)) }
                        TextButton(onClick={ deleting=entry }) { Text(stringResource(R.string.speech_connection_delete)) }
                    }
                }
            }
        }
        OutlinedButton(onClick={ adding=true },modifier=Modifier.fillMaxWidth()) {
            Icon(FmIcons.Add,null,Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.speech_connection_add))
        }
        if(kind==SpeechConnectionKind.REALTIME) {
            Text(stringResource(if(saved.handsFreeBackend==HandsFreeBackend.STANDARD) R.string.voice_standard_hint else R.string.voice_realtime_hint),
                color=ForgeColors.TextSecondary,fontSize=ForgeType.Caption)
            QuickControlPinButton("chat:hands_free",stringResource(R.string.voice_handsfree_title))
        }
    }
    if(adding) CompactFeatureDialog(stringResource(R.string.speech_connection_add),{adding=false}) {
        if(kind==SpeechConnectionKind.REALTIME) RealtimeVoiceProvider.entries.forEach { provider ->
            val title=when(provider) { RealtimeVoiceProvider.OPENAI -> "OpenAI"; RealtimeVoiceProvider.GEMINI -> "Gemini"
                RealtimeVoiceProvider.GROK -> "Grok (xAI)"; RealtimeVoiceProvider.CUSTOM -> stringResource(R.string.voice_custom) }
            OutlinedButton(onClick={
                val fresh=VoiceSettings(handsFreeBackend=HandsFreeBackend.REALTIME,realtimeProvider=provider)
                val own=fresh.withRealtimeProfile(fresh.realtimeProfile().copy(credentialSource=RealtimeCredentialSource.INDEPENDENT))
                editing=SpeechConnections.capture(UUID.randomUUID().toString(),title,kind,own);adding=false
            },modifier=Modifier.fillMaxWidth()) {Text(title)}
        } else {
            val role=if(kind==SpeechConnectionKind.STT) SpeechEndpointRole.STT else SpeechEndpointRole.TTS
            SpeechEndpointTemplate.entries.filter { it.supports(role) }.forEach { template ->
                val title = if(template == SpeechEndpointTemplate.JSON) stringResource(if(role == SpeechEndpointRole.TTS) R.string.speech_custom_tts else R.string.speech_custom_stt) else template.label
                OutlinedButton(onClick={
                    editing=SpeechConnections.capture(UUID.randomUUID().toString(),title,kind,template.applyTo(VoiceSettings(),role))
                    adding=false
                },modifier=Modifier.fillMaxWidth()) {Text(title)}
            }
        }
    }
    editing?.let { entry -> key(entry.id) {
        SpeechConnectionEditor(vm,entry,saved,onOpenCredentials) { editing=null }
    } }
    deleting?.let { entry -> RestoreDialogDensity {
        AlertDialog(onDismissRequest={deleting=null},title={Text(stringResource(R.string.speech_connection_delete))},
            text={Text(stringResource(R.string.speech_connection_delete_confirm,entry.name))},
            confirmButton={TextButton(onClick={vm.deleteSpeechConnection(entry.id);deleting=null}) {Text(stringResource(R.string.speech_connection_delete))}},
            dismissButton={TextButton(onClick={deleting=null}) {Text(stringResource(R.string.action_cancel))}})
    } }
}

@Composable
private fun SpeechConnectionEditor(vm: MainViewModel, entry: SpeechConnection, current: VoiceSettings,
    onOpenCredentials: (() -> Unit)?, close: () -> Unit) {
    val existing=remember {current.speechConnections.any {it.id==entry.id}}
    val credentials=remember {vm.speechConnectionCredentials(entry.id)}
    var draft by remember {mutableStateOf(SpeechConnections.apply(current,entry,credentials))}
    var ownKey by remember {mutableStateOf(credentials.key)}
    var name by remember {mutableStateOf(entry.name)}
    var select by remember {mutableStateOf(!existing)}
    var saving by remember {mutableStateOf(false)}
    CompactFeatureDialog(stringResource(if(existing) R.string.speech_connection_edit else R.string.speech_connection_add),{if(!saving) close()}) {
        OutlinedTextField(name,{name=it},label={Text(stringResource(R.string.speech_connection_name))},singleLine=true,modifier=Modifier.fillMaxWidth())
        if(entry.kind==SpeechConnectionKind.REALTIME) RealtimeVoiceSettingsCard(vm,onOpenCredentials,
            externalValue=draft,externalKey=ownKey,onExternalChange={draft=it},onExternalKeyChange={ownKey=it},quickConnectionId=entry.id.takeIf {existing})
        else {
            SpeechEndpointEditor(draft,if(entry.kind==SpeechConnectionKind.STT) SpeechEndpointRole.STT else SpeechEndpointRole.TTS,
                pinPrefix=if(existing) "speech-field:${entry.id}:" else null) {draft=it}
            OutlinedTextField(if(entry.kind==SpeechConnectionKind.STT) draft.sttLanguage else draft.xttsLanguage,{ value ->
                draft=if(entry.kind==SpeechConnectionKind.STT) draft.copy(sttLanguage=value) else draft.copy(xttsLanguage=value)
            },label={Text(stringResource(R.string.settings_language_label))},singleLine=true,modifier=Modifier.fillMaxWidth(),
                trailingIcon={QuickControlPinButton(if(existing) "speech-field:${entry.id}:language" else null,stringResource(R.string.settings_language_label))})
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            Checkbox(select,{select=it});Text(stringResource(R.string.speech_connection_select_after_save),Modifier.weight(1f))
        }
        Text(stringResource(R.string.speech_connection_private),color=ForgeColors.TextSecondary,fontSize=ForgeType.Caption)
        Button(enabled=!saving && name.isNotBlank(),onClick={
            saving=true
            val metadata=SpeechConnections.capture(entry.id,name,entry.kind,draft)
            val keys=if(entry.kind==SpeechConnectionKind.REALTIME) credentials.copy(key=ownKey) else SpeechConnections.credentials(draft,entry.kind)
            vm.saveSpeechConnection(metadata,keys,select,before=entry.takeIf {existing},beforeCredentials=credentials.takeIf {existing}) {ok -> saving=false;if(ok) close()}
        },modifier=Modifier.fillMaxWidth()) {Text(stringResource(R.string.action_save))}
    }
}
