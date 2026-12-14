package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.CompactFeatureDialog
import com.forgemind.app.ui.theme.ForgeColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatInstructionsDialog(vm: MainViewModel, session: ChatSessionEntity, onClose: () -> Unit) {
    val presets by vm.instructionPresets.collectAsState()
    val scope=rememberCoroutineScope()
    var draft by remember(session.id,session.customSystemPrompt) {mutableStateOf(session.customSystemPrompt)}
    var selectedId by remember(session.id) {mutableStateOf<String?>(null)}
    var name by remember(session.id) {mutableStateOf("")}
    var library by remember(session.id) {mutableStateOf(false)}
    var error by remember(session.id) {mutableStateOf<String?>(null)}
    var busy by remember(session.id) {mutableStateOf(false)}
    var confirmDelete by remember(session.id,selectedId) {mutableStateOf(false)}
    val builtins=listOf(stringResource(R.string.role_preset_clear) to "",
        stringResource(R.string.role_preset_coder_label) to stringResource(R.string.role_preset_coder_prompt),
        stringResource(R.string.role_preset_research_label) to stringResource(R.string.role_preset_research_prompt),
        stringResource(R.string.role_preset_concise_label) to stringResource(R.string.role_preset_concise_prompt),
        stringResource(R.string.role_preset_operator_label) to stringResource(R.string.role_preset_operator_prompt))
    CompactFeatureDialog(stringResource(R.string.chat_prompt_dialog_title),onClose) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            builtins.forEach {(title,text) ->
                FilterChip(selected=selectedId==null && draft==text,enabled=!busy,
                    onClick={selectedId=null;name="";draft=text;error=null},label={Text(title)})
            }
        }
        OutlinedTextField(draft,{draft=it;error=null},placeholder={Text(stringResource(R.string.chat_prompt_dialog_hint))},
            minLines=3,maxLines=7,enabled=!busy,modifier=Modifier.fillMaxWidth())
        com.forgemind.app.ui.components.InstructionFileImportButton(session.id, enabled = !busy) { draft = it; error = null }
        Text(stringResource(R.string.instruction_preset_scope_hint),style=MaterialTheme.typography.bodySmall,color=ForgeColors.TextSecondary)
        Button(enabled=!busy,onClick={vm.updateSessionCustomPrompt(draft,session.id);onClose()}) {
            Text(stringResource(R.string.chat_prompt_apply))
        }
        TextButton(onClick={library=!library}) {Text(stringResource(R.string.instruction_preset_library,presets.size))}
        if(library) {
            if(vm.instructionPresetsLoadFailed) Text(stringResource(R.string.instruction_preset_load_error),color=ForgeColors.DangerRed)
            if(presets.isNotEmpty()) FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                presets.forEach {preset ->
                    FilterChip(selected=selectedId==preset.id,enabled=!busy,
                        onClick={selectedId=preset.id;name=preset.name;draft=preset.text;error=null},label={Text(preset.name)})
                }
            }
            OutlinedTextField(name,{name=it;error=null},label={Text(stringResource(R.string.instruction_preset_name))},
                singleLine=true,enabled=!busy,modifier=Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                OutlinedButton(enabled=!busy && !vm.instructionPresetsLoadFailed && name.isNotBlank() && draft.isNotBlank(),
                    onClick={scope.launch {
                        busy=true;error=null
                        try {val saved=vm.saveInstructionPreset(selectedId,name,draft);selectedId=saved.id;name=saved.name}
                        catch(cancelled:CancellationException) {throw cancelled}
                        catch(failure:Exception) {error=failure.message}
                        finally {busy=false}
                    }}) {Text(stringResource(if(selectedId==null) R.string.instruction_preset_save else R.string.instruction_preset_update))}
                TextButton(enabled=!busy,onClick={selectedId=null;name="";error=null}) {
                    Text(stringResource(R.string.instruction_preset_new))
                }
                if(selectedId!=null) TextButton(enabled=!busy,onClick={confirmDelete=true}) {
                    Text(stringResource(R.string.action_delete),color=ForgeColors.DangerRed)
                }
            }
            if(confirmDelete) {
                Text(stringResource(R.string.instruction_preset_delete_hint),style=MaterialTheme.typography.bodySmall)
                Row {
                    TextButton(enabled=!busy,onClick={
                        val id=selectedId ?: return@TextButton
                        scope.launch {
                            busy=true;error=null
                            try {vm.deleteInstructionPreset(id);selectedId=null;name="";confirmDelete=false}
                            catch(cancelled:CancellationException) {throw cancelled}
                            catch(failure:Exception) {error=failure.message}
                            finally {busy=false}
                        }
                    }) {Text(stringResource(R.string.action_delete),color=ForgeColors.DangerRed)}
                TextButton(enabled=!busy,onClick={confirmDelete=false}) {Text(stringResource(R.string.action_cancel))}
                }
            }
        }
        error?.let {Text(it,color=ForgeColors.DangerRed,style=MaterialTheme.typography.bodySmall)}
    }
}
