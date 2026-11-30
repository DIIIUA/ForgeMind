package com.forgemind.app.ui.components

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.history.*
import com.forgemind.app.ui.MainViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import java.text.DateFormat
import java.util.Date

@Composable
fun ColumnScope.TaskJournalPanel(vm:MainViewModel,sessionId:String,checkpoint:Long) {
    var onlyErrors by remember(sessionId) { mutableStateOf(false) }
    var cursors by remember(sessionId,onlyErrors) { mutableStateOf(listOf<String?>(null)) }
    val before=cursors.last()
    var refresh by remember(sessionId) { mutableLongStateOf(0) }
    var page by remember(sessionId,before,onlyErrors) { mutableStateOf<ActionJournalPage?>(null) }
    var loading by remember(sessionId,before,onlyErrors) { mutableStateOf(false) }
    var error by remember(sessionId,before,onlyErrors) { mutableStateOf<String?>(null) }
    var selected by remember(sessionId) { mutableStateOf<ActionJournalRow?>(null) }
    LaunchedEffect(sessionId,before,onlyErrors,refresh,if(before==null) checkpoint else 0L) {
        loading=true;error=null
        try {
            val loaded=vm.taskJournalPage(sessionId,before,onlyErrors)
            currentCoroutineContext().ensureActive();page=loaded
        } catch(cancelled:CancellationException) {throw cancelled}
        catch(failure:Exception) {error=failure.message.orEmpty()}
        finally {if(currentCoroutineContext().isActive) loading=false}
    }
    Text(stringResource(R.string.task_journal_scope),style=MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        FilterChip(onlyErrors,{onlyErrors=!onlyErrors},{Text(stringResource(R.string.task_journal_errors))})
        TextButton(onClick={refresh++},enabled=!loading) {Text(stringResource(R.string.task_journal_refresh))}
    }
    if(loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    error?.let {Text(stringResource(R.string.task_journal_load_error)+"\n"+it,color=MaterialTheme.colorScheme.error)}
    val rows=page?.takeIf {it.sessionId==sessionId}?.rows.orEmpty()
    LazyColumn(Modifier.weight(1f,fill=false).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        if(rows.isEmpty() && !loading && error==null) item {Text(stringResource(R.string.task_journal_empty))}
        items(rows,key={it.messageId}) {row ->
            Column(verticalArrangement=Arrangement.spacedBy(2.dp)) {
                Text(row.tool,style=MaterialTheme.typography.titleSmall)
                Text(DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(row.createdAt)),style=MaterialTheme.typography.labelSmall)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    Text(stringResource(if(row.isError) R.string.task_journal_failed else R.string.task_journal_ok),
                        color=if(row.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        modifier=Modifier.padding(top=10.dp),style=MaterialTheme.typography.labelMedium)
                    TextButton(onClick={selected=row}) {Text(stringResource(R.string.task_journal_result))}
                }
                HorizontalDivider()
            }
        }
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        TextButton(onClick={cursors=cursors.dropLast(1)},enabled=cursors.size>1 && !loading) {Text(stringResource(R.string.task_journal_newer))}
        TextButton(onClick={page?.nextBeforeId?.let {cursors=cursors+it}},enabled=page?.nextBeforeId!=null && !loading) {Text(stringResource(R.string.task_journal_older))}
    }
    selected?.takeIf {it.sessionId==sessionId}?.let {row -> TaskJournalResultDialog(vm,row) {selected=null}}
}

@Composable
private fun TaskJournalResultDialog(vm:MainViewModel,row:ActionJournalRow,onClose:()->Unit) {
    var loaded by remember(row.sessionId,row.messageId) {mutableStateOf<ActionJournalResult?>(null)}
    var error by remember(row.sessionId,row.messageId) {mutableStateOf<String?>(null)}
    var retry by remember(row.sessionId,row.messageId) {mutableLongStateOf(0)}
    LaunchedEffect(row.sessionId,row.messageId,retry) {
        error=null
        try {
            val result=vm.taskJournalResult(row.sessionId,row.messageId)
            currentCoroutineContext().ensureActive();loaded=result
        } catch(cancelled:CancellationException) {throw cancelled}
        catch(failure:Exception) {error=failure.message.orEmpty()}
    }
    val clipboard=LocalClipboardManager.current
    val context=LocalContext.current
    val copyError=stringResource(R.string.task_journal_copy_error)
    val result=loaded?.takeIf {it.row.sessionId==row.sessionId && it.row.messageId==row.messageId}
    if(result!=null) FullTextDialog(row.tool,result.text,onClose) {
        try {clipboard.setText(AnnotatedString(result.text))}
        catch(_:Exception) {Toast.makeText(context,copyError,Toast.LENGTH_LONG).show()}
    } else CompactFeatureDialog(row.tool,onClose) {
        if(error==null) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
            Text(stringResource(R.string.task_journal_load_error)+"\n"+error,color=MaterialTheme.colorScheme.error)
            TextButton(onClick={retry++}) {Text(stringResource(R.string.task_journal_refresh))}
        }
    }
}
