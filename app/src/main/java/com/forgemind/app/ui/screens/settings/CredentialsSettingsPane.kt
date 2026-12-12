package com.forgemind.app.ui.screens.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.forgemind.app.R
import com.forgemind.app.data.credentials.CredentialMetadata
import com.forgemind.app.ui.MainViewModel

@Composable
fun CredentialsSettingsPane(vm: MainViewModel) {
    val records by vm.credentialMetadata.collectAsState()
    val error by vm.credentialError.collectAsState()
    val busy by vm.credentialBusy.collectAsState()
    var editing by remember { mutableStateOf<CredentialMetadata?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<CredentialMetadata?>(null) }
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importCredentials) }
    LaunchedEffect(Unit) { vm.refreshCredentials() }
    Text(stringResource(R.string.credentials_description))
    if(error!=null) {
        Text(stringResource(R.string.credentials_unavailable),color=MaterialTheme.colorScheme.error)
        TextButton(onClick=vm::refreshCredentials,enabled=!busy) { Text(stringResource(R.string.credentials_retry)) }
    }
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Button(onClick={ creating=true },enabled=!busy && error==null) { Text(stringResource(R.string.action_add)) }
        OutlinedButton(onClick={ importer.launch(arrayOf("application/json","text/plain")) },enabled=!busy && error==null) {
            Text(stringResource(R.string.credentials_import))
        }
    }
    Text(stringResource(R.string.credentials_import_hint),style=MaterialTheme.typography.bodySmall)
    if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    records.forEach { record ->
        OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
            Text(record.label,style=MaterialTheme.typography.titleMedium)
            Text(record.fields.joinToString(", "))
            Text((record.apps+record.origins).joinToString("\n"),style=MaterialTheme.typography.bodySmall)
            Row {
                TextButton(onClick={ editing=record },enabled=!busy && error==null) { Text(stringResource(R.string.action_edit)) }
                TextButton(onClick={ deleting=record },enabled=!busy && error==null) { Text(stringResource(R.string.action_delete)) }
            }
        } }
    }
    if(creating || editing!=null) CredentialEditor(editing,busy,onClose={ creating=false;editing=null },onSave={label,values,removed,apps,origins ->
        vm.saveCredential(editing?.id,label,values,removed,apps,origins,editing?.revision) { saved ->
            if(saved) { creating=false;editing=null }
        }
    })
    deleting?.let { selected -> AlertDialog(onDismissRequest={ deleting=null },
        title={ Text(stringResource(R.string.credentials_delete_title,selected.label)) },
        text={ Text(stringResource(R.string.credentials_delete_body)) },
        confirmButton={ TextButton(onClick={vm.deleteCredential(selected);deleting=null},enabled=!busy) { Text(stringResource(R.string.action_delete)) } },
        dismissButton={ TextButton(onClick={deleting=null}) { Text(stringResource(R.string.action_cancel)) } }) }
}

@Composable
private fun CredentialEditor(record: CredentialMetadata?,busy: Boolean,onClose: ()->Unit,
    onSave: (String,Map<String,String>,Set<String>,Set<String>,Set<String>)->Unit) {
    var label by remember(record?.id) { mutableStateOf(record?.label.orEmpty()) }
    var apps by remember(record?.id) { mutableStateOf(record?.apps?.joinToString("\n").orEmpty()) }
    var origins by remember(record?.id) { mutableStateOf(record?.origins?.joinToString("\n").orEmpty()) }
    var names by remember(record?.id) { mutableStateOf(record?.fields ?: listOf("username","password")) }
    var newName by remember { mutableStateOf("") }
    val values=remember(record?.id) { mutableStateMapOf<String,String>() }
    val removed=remember(record?.id) { mutableStateMapOf<String,Boolean>() }
    fun lines(text: String)=text.lineSequence().map(String::trim).filter(String::isNotEmpty).toSet()
    AlertDialog(onDismissRequest={ if(!busy) onClose() },
        properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
        title={Text(stringResource(R.string.credentials_title))},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(label={Text(stringResource(R.string.credentials_label))},value=label,onValueChange={label=it},enabled=!busy)
            Text(stringResource(R.string.credentials_keep_hint),style=MaterialTheme.typography.bodySmall)
            names.forEach { name ->
                val isNonSecret = name.lowercase() in setOf("username", "user", "login", "email", "account", "host", "url", "domain")
                Row {
                    if (isNonSecret) {
                        OutlinedTextField(
                            value = values[name].orEmpty(),
                            onValueChange = { values[name] = it },
                            label = { Text(name) },
                            singleLine = true,
                            enabled = !busy && removed[name] != true,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        com.forgemind.app.ui.components.SecretOutlinedTextField(
                            value = values[name].orEmpty(),
                            onValueChange = { values[name] = it },
                            label = { Text(name) },
                            singleLine = true,
                            enabled = !busy && removed[name] != true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if(name in record?.fields.orEmpty()) Checkbox(checked=removed[name]==true,onCheckedChange={removed[name]=it},enabled=!busy)
                }
            }
            OutlinedTextField(value=newName,onValueChange={newName=it},label={Text(stringResource(R.string.credentials_field_name))},enabled=!busy)
            TextButton(onClick={names=names+newName;newName=""},enabled=!busy && names.size<16 && newName.matches(Regex("[A-Za-z][A-Za-z0-9_.-]{0,63}")) && newName !in names) {
                Text(stringResource(R.string.credentials_add_field))
            }
            OutlinedTextField(value=apps,onValueChange={apps=it},label={Text(stringResource(R.string.credentials_apps))},enabled=!busy)
            OutlinedTextField(value=origins,onValueChange={origins=it},label={Text(stringResource(R.string.credentials_origins))},enabled=!busy)
            Text(stringResource(R.string.credentials_scope_hint),style=MaterialTheme.typography.bodySmall)
        }},
        confirmButton={TextButton(onClick={
            onSave(label,values.filter { it.value.isNotEmpty() },removed.filterValues { it }.keys,lines(apps),lines(origins))
        },enabled=!busy && label.isNotBlank() && (apps.isNotBlank() || origins.isNotBlank())) {Text(stringResource(R.string.action_save))}},
        dismissButton={TextButton(onClick=onClose,enabled=!busy) {Text(stringResource(R.string.action_cancel))}})
}
