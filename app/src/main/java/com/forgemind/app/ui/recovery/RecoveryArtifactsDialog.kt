package com.forgemind.app.ui.recovery

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.forgemind.app.R
import com.forgemind.app.data.recovery.*
import kotlinx.coroutines.*
import java.io.File
import java.text.DateFormat
import java.util.Date

/** This surface also runs without a usable chat database or MainViewModel. */
@Composable
fun RecoveryArtifactsDialog(recovery:DatabaseRecoveryManager,onDismiss:()->Unit,onRestore:((RecoveryArtifactToken)->Unit)?,
    onResume:((RecoveryArtifactToken)->Unit)?=null) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var artifacts by remember{mutableStateOf<List<RecoveryArtifact>>(emptyList())}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf(false)}
    var pending by remember{mutableStateOf<RecoveryArtifactToken?>(null)}
    var textFile by remember{mutableStateOf<File?>(null)}
    var page by remember{mutableStateOf<RecoveryTextPage?>(null)}
    var offsets by remember{mutableStateOf(listOf(0L))}
    fun operation(action:suspend ()->Unit) {
        if(busy)return
        busy=true;error=false
        scope.launch {try{action()}catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){error=true}finally{busy=false}}
    }
    fun loadPage(file:File,offset:Long,history:List<Long>) {operation {
        val loaded=withContext(Dispatchers.IO){val job=currentCoroutineContext();RecoveryTextPages.read(file,offset){job.ensureActive()}}
        page=loaded;offsets=history
    }}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {uri->
        val token=pending;pending=null
        if(uri!=null && token!=null)operation {withContext(Dispatchers.IO) {
            requireNotNull(context.contentResolver.openOutputStream(uri,"w")).use{recovery.exportArtifact(token,it)}
        }}
    }
    LaunchedEffect(recovery) {operation{artifacts=withContext(Dispatchers.IO){recovery.retainedArtifacts()}}}
    DisposableEffect(textFile) {val owned=textFile;onDispose{owned?.delete()}}
    Dialog(onDismissRequest={if(!busy)onDismiss()}) {
        Surface(shape=MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.9f).padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.recovery_artifacts_title),style=MaterialTheme.typography.titleLarge)
                if(textFile!=null) {
                    Text(stringResource(R.string.recovery_artifacts_text_hint),style=MaterialTheme.typography.bodySmall)
                    key(page?.offset) {
                        SelectionContainer(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                            Text(page?.text.orEmpty(),style=MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled=!busy && offsets.size>1,onClick={
                            val previous=offsets.dropLast(1);loadPage(requireNotNull(textFile),previous.last(),previous)
                        }) {Text(stringResource(R.string.recovery_artifacts_previous))}
                        OutlinedButton(enabled=!busy && page?.nextOffset!=null,onClick={
                            val next=requireNotNull(page?.nextOffset);loadPage(requireNotNull(textFile),next,offsets+next)
                        }) {Text(stringResource(R.string.recovery_artifacts_next))}
                    }
                    TextButton(enabled=!busy,onClick={textFile=null;page=null;offsets=listOf(0L)}) {
                        Text(stringResource(R.string.recovery_artifacts_back))
                    }
                } else {
                    Text(stringResource(R.string.recovery_artifacts_description),style=MaterialTheme.typography.bodySmall)
                    if(artifacts.isEmpty() && !busy)Text(stringResource(R.string.recovery_artifacts_empty))
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        items(artifacts,key={"${it.token.kind}:${it.token.id}:${it.token.child}:${it.token.fingerprint}"}) {artifact->
                            OutlinedCard(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                    Text(stringResource(when(artifact.token.kind) {
                                        RecoveryArtifactKind.DATABASE->R.string.recovery_artifacts_database
                                        RecoveryArtifactKind.SAVED_TEXT->R.string.recovery_artifacts_saved_text
                                        RecoveryArtifactKind.VOLATILE->R.string.recovery_artifacts_capture
                                        RecoveryArtifactKind.LEGACY->R.string.recovery_artifacts_legacy
                                        RecoveryArtifactKind.IMPORT->R.string.recovery_artifacts_import
                                        RecoveryArtifactKind.IMPORT_RECEIPT->R.string.recovery_artifacts_import_receipt
                                        RecoveryArtifactKind.RECOVERY_DATABASE->R.string.recovery_attempt_database
                                        RecoveryArtifactKind.RECOVERY_INPUT->R.string.recovery_attempt_input
                                        RecoveryArtifactKind.RECOVERY_TEXT->R.string.recovery_attempt_text
                                    }),style=MaterialTheme.typography.titleSmall)
                                    Text(stringResource(R.string.recovery_artifacts_meta,
                                        DateFormat.getDateTimeInstance().format(Date(artifact.modifiedAt)),artifact.bytes),style=MaterialTheme.typography.bodySmall)
                                    Text((artifact.database?:stringResource(R.string.recovery_artifacts_unknown_source))+
                                        (artifact.revision?.let{" · $it"}?:"")+"\n"+artifact.token.id+
                                        artifact.token.child.takeIf{it.isNotBlank()}?.let{"\n$it"}.orEmpty(),style=MaterialTheme.typography.bodySmall)
                                    if(!artifact.classified || artifact.partial)Text(stringResource(R.string.recovery_artifacts_unclassified),style=MaterialTheme.typography.bodySmall)
                                    artifact.recoveryPhase?.let{phase->Text(stringResource(when(phase) {
                                        RecoveryAttemptPhase.CREATING->R.string.recovery_attempt_creating
                                        RecoveryAttemptPhase.PREPARED->R.string.recovery_attempt_prepared
                                        RecoveryAttemptPhase.SELECTED->R.string.recovery_attempt_selected
                                        RecoveryAttemptPhase.COMPLETED->R.string.recovery_attempt_completed
                                    }),style=MaterialTheme.typography.bodySmall)}
                                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                                        if(!artifact.isZip)OutlinedButton(enabled=!busy,onClick={operation {
                                            val loaded=recovery.artifactText(artifact.token)
                                            try {val first=withContext(Dispatchers.IO){val job=currentCoroutineContext();RecoveryTextPages.read(loaded){job.ensureActive()}}
                                                textFile=loaded;page=first;offsets=listOf(0L)
                                            } finally {if(textFile!=loaded)loaded.delete()}
                                        }}) {Text(stringResource(R.string.recovery_artifacts_read))}
                                        OutlinedButton(enabled=!busy && artifact.canExport,onClick={pending=artifact.token
                                            export.launch("forgemind-retained-${artifact.token.id}"+(if(artifact.isZip)".zip" else ".json"))
                                        }) {Text(stringResource(R.string.recovery_artifacts_export))}
                                        if(artifact.canPreviewImport && onRestore!=null)OutlinedButton(enabled=!busy,onClick={onRestore(artifact.token)}) {
                                            Text(stringResource(R.string.recovery_artifacts_preview))
                                        }
                                        if(artifact.canResume && onResume!=null)OutlinedButton(enabled=!busy,onClick={onResume(artifact.token)}) {
                                            Text(stringResource(R.string.recovery_attempt_check))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    TextButton(enabled=!busy,onClick={operation{artifacts=withContext(Dispatchers.IO){recovery.retainedArtifacts()}}}) {
                        Text(stringResource(R.string.recovery_artifacts_refresh))
                    }
                }
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(error)Text(stringResource(R.string.recovery_artifacts_failure),color=MaterialTheme.colorScheme.error)
                TextButton(enabled=!busy,onClick=onDismiss,modifier=Modifier.fillMaxWidth()) {Text(stringResource(R.string.action_close))}
            }
        }
    }
}
