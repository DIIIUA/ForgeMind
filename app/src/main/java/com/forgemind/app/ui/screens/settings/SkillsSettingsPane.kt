package com.forgemind.app.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.skills.SkillRecord
import com.forgemind.app.ui.MainViewModel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SkillsSettingsPane(vm: MainViewModel) {
    val records by vm.skillRecords.collectAsState()
    val unavailable by vm.skillLibraryError.collectAsState()
    val busy by vm.skillBusy.collectAsState()
    var preview by remember { mutableStateOf<SkillRecord?>(null) }
    var updating by remember { mutableStateOf<SkillRecord?>(null) }
    var deleting by remember { mutableStateOf<SkillRecord?>(null) }
    var showUrl by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("") }
    var editor by remember { mutableStateOf(false) }
    var draftTarget by remember { mutableStateOf<SkillRecord?>(null) }
    var draftName by remember { mutableStateOf("") }
    var draftBody by remember { mutableStateOf("") }
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importSkill(it,updating) };updating=null
    }
    LaunchedEffect(Unit) { vm.refreshSkills() }
    Text(stringResource(R.string.skills_description))
    if(unavailable) {
        Text(stringResource(R.string.skills_unavailable),color=MaterialTheme.colorScheme.error)
        TextButton(onClick=vm::refreshSkills,enabled=!busy) { Text(stringResource(R.string.credentials_retry)) }
    }
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Button(onClick={ updating=null;importer.launch(arrayOf("application/json","text/markdown","text/plain","application/zip","application/octet-stream")) },enabled=!busy && !unavailable) { Text(stringResource(R.string.skills_import_file)) }
        OutlinedButton(onClick={ updating=null;showUrl=true },enabled=!busy && !unavailable) { Text(stringResource(R.string.skills_import_url)) }
    }
    TextButton(onClick={ draftTarget=null;draftName="";draftBody="";editor=true },enabled=!busy && !unavailable) { Text(stringResource(R.string.skills_create)) }
    Text(stringResource(R.string.skills_package_hint),style=MaterialTheme.typography.bodySmall)
    if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    records.forEach { record -> com.forgemind.app.ui.components.SettingsDisclosure(title = record.bundle.name) { Column(Modifier.padding(12.dp)) {
        Text(record.bundle.name,style=MaterialTheme.typography.titleMedium)
        Text(stringResource(if(record.approved) R.string.skills_enabled else R.string.skills_pending))
        if(record.bundle.description.isNotBlank()) Text(record.bundle.description)
        Text(record.source,style=MaterialTheme.typography.bodySmall)
        Text("SHA-256: ${record.digest}",style=MaterialTheme.typography.bodySmall)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            TextButton(onClick = { preview = record }, enabled = !busy && !unavailable) {
                Text(stringResource(R.string.skills_review), maxLines = 1)
            }
            if (record.approved) {
                TextButton(onClick = { vm.disableSkill(record) }, enabled = !busy) {
                    Text(stringResource(R.string.skills_disable), maxLines = 1)
                }
            }
            TextButton(
                onClick = { draftTarget = record; draftName = record.bundle.name; draftBody = record.bundle.instructions; editor = true },
                enabled = !busy && !unavailable
            ) { Text(stringResource(R.string.action_edit), maxLines = 1) }
            TextButton(
                onClick = { updating = record; importer.launch(arrayOf("*/*")) },
                enabled = !busy && !unavailable
            ) { Text(stringResource(R.string.skills_update_file), maxLines = 1) }
            TextButton(
                onClick = { updating = record; url = record.source.takeIf { it.startsWith("https://") }.orEmpty(); showUrl = true },
                enabled = !busy && !unavailable
            ) { Text(stringResource(R.string.skills_update_url), maxLines = 1) }
            TextButton(onClick = { deleting = record }, enabled = !busy) {
                Text(stringResource(R.string.action_delete), maxLines = 1)
            }
        }
    } } }
    preview?.let { record ->
        val selected=remember(record.id,record.revision) { mutableStateMapOf<String,Boolean>().apply { record.granted.forEach { put(it.key(),true) } } }
        val known=vm.skillKnownTools
        AlertDialog(onDismissRequest={preview=null},title={Text(record.bundle.name)},
            text={Column(Modifier.heightIn(max=520.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.skills_review_hint))
                Text("${record.source}\nSHA-256: ${record.digest}\nRevision: ${record.revision}",style=MaterialTheme.typography.bodySmall)
                Text(record.bundle.instructions)
                if(record.bundle.script.isNotBlank()) {Text(stringResource(R.string.skills_script));Text(record.bundle.script,style=MaterialTheme.typography.bodySmall)}
                record.bundle.resources.forEach { (path,body) ->
                    Text(path,style=MaterialTheme.typography.titleSmall);Text(body,style=MaterialTheme.typography.bodySmall)
                }
                Text(stringResource(R.string.skills_capabilities))
                if(record.bundle.capabilities.isEmpty()) Text(stringResource(R.string.skills_no_capabilities))
                record.bundle.capabilities.forEach { cap -> Row {
                    Checkbox(checked=selected[cap.key()]==true,onCheckedChange={selected[cap.key()]=it},enabled=cap.tool in known)
                    Text(cap.key()+if(cap.tool in known) "" else " (?)",Modifier.weight(1f))
                } }
            }},
            confirmButton={TextButton(onClick={vm.approveSkill(record,record.bundle.capabilities.filter {selected[it.key()]==true});preview=null},enabled=!busy && !unavailable) {Text(stringResource(R.string.skills_enable))}},
            dismissButton={TextButton(onClick={preview=null}) {Text(stringResource(R.string.action_cancel))}})
    }
    if(showUrl) AlertDialog(onDismissRequest={showUrl=false;updating=null},
        containerColor=com.forgemind.app.ui.theme.ForgeColors.SurfaceCard,
        title={Text(stringResource(R.string.skills_import_url))},
        text={
            val trimmedUrl = url.trim()
            OutlinedTextField(
                value=url,
                onValueChange={url=it},
                singleLine=true,
                isError=trimmedUrl.isNotEmpty() && !trimmedUrl.startsWith("https://", ignoreCase = true),
                label={Text("HTTPS URL")},
                modifier=Modifier.fillMaxWidth()
            )
        },
        confirmButton={TextButton(onClick={vm.importSkillUrl(url.trim(),updating);showUrl=false;updating=null},enabled=!busy && url.trim().startsWith("https://", ignoreCase = true)) {Text(stringResource(R.string.skills_import_url))}},
        dismissButton={TextButton(onClick={showUrl=false;updating=null}) {Text(stringResource(R.string.action_cancel))}})
    if(editor) AlertDialog(onDismissRequest={editor=false},
        containerColor=com.forgemind.app.ui.theme.ForgeColors.SurfaceCard,
        title={Text(stringResource(if (draftTarget == null) R.string.skills_create else R.string.action_edit))},
        text={Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(value=draftName,onValueChange={draftName=it},label={Text(stringResource(R.string.credentials_label))},modifier=Modifier.fillMaxWidth())
            OutlinedTextField(value=draftBody,onValueChange={draftBody=it},label={Text(stringResource(R.string.skills_instructions))},minLines=4,modifier=Modifier.fillMaxWidth())
        }},
        confirmButton={TextButton(onClick={vm.saveSkillDraft(draftName.trim(),draftBody.trim(),draftTarget);editor=false},enabled=!busy && draftName.isNotBlank() && draftBody.isNotBlank()) {Text(stringResource(R.string.action_save))}},
        dismissButton={TextButton(onClick={editor=false}) {Text(stringResource(R.string.action_cancel))}})
    deleting?.let { record -> AlertDialog(onDismissRequest={deleting=null},
        containerColor=com.forgemind.app.ui.theme.ForgeColors.SurfaceCard,
        title={Text(stringResource(R.string.credentials_delete_title,record.bundle.name))},
        text={Text(stringResource(R.string.skills_delete_hint))},
        confirmButton={TextButton(onClick={vm.deleteSkill(record);deleting=null}) {Text(stringResource(R.string.action_delete))}},
        dismissButton={TextButton(onClick={deleting=null}) {Text(stringResource(R.string.action_cancel))}}) }
}
