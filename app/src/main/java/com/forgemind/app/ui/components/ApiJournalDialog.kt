package com.forgemind.app.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.forgemind.app.R
import com.forgemind.app.llm.ApiRequestRecord
import com.forgemind.app.ui.MainViewModel
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApiJournalDialog(vm: MainViewModel) {
    val visible by vm.apiJournalVisible.collectAsState()
    if (!visible) return
    val rows by vm.apiRequestRecords.collectAsState()
    val active by vm.activeApiRequests.collectAsState()
    val enabled by vm.apiJournalEnabled.collectAsState()
    val failed by vm.apiJournalStorageError.collectAsState()
    val session by vm.apiJournalSession.collectAsState()
    var query by remember { mutableStateOf("") }
    var onlyChat by remember(session) { mutableStateOf(session != null) }
    var outcome by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val activeRecords = active.associate { it.record.id to it.record }
    val filtered = remember(rows, active, query, onlyChat, session, outcome) {
        val persistedIds = rows.mapTo(HashSet()) { it.id }
        val merged = buildList(rows.size + active.size) {
            active.asReversed().forEach { live ->
                if (live.record.id !in persistedIds) add(live.record)
            }
            rows.forEach { add(activeRecords[it.id] ?: it) }
        }
        merged.filter {
            (!onlyChat || it.sessionId == session) && (outcome == null || it.outcome == outcome) &&
                listOf(it.provider, it.model, it.origin, it.purpose, it.httpCode?.toString().orEmpty(), it.id)
                    .any { value -> value.contains(query, ignoreCase = true) }
        }
    }
    val hasRunning = filtered.any { it.outcome == "RUNNING" }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(hasRunning) {
        if (!hasRunning) return@LaunchedEffect
        while (true) {
            nowMs = System.currentTimeMillis()
            kotlinx.coroutines.delay(250)
        }
    }
    CompactFeatureDialog(stringResource(R.string.api_journal_title), vm::closeApiJournal,scrollable=false) {
                Text(stringResource(R.string.api_journal_privacy), style = MaterialTheme.typography.bodySmall)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    Switch(checked = enabled, onCheckedChange = vm::setApiJournalEnabled)
                    Text(stringResource(R.string.api_journal_enabled))
                }
                if (failed) Text(stringResource(R.string.api_journal_storage_error), color = MaterialTheme.colorScheme.error)
                OutlinedTextField(query, { query = it }, label = { Text(stringResource(R.string.api_journal_search)) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(outcome == null, { outcome = null }, { Text(stringResource(R.string.api_journal_all)) })
                    FilterChip(outcome == "FAILED", { outcome = "FAILED" }, { Text(stringResource(R.string.api_journal_failed)) })
                    FilterChip(outcome == "SUCCEEDED", { outcome = "SUCCEEDED" }, { Text(stringResource(R.string.api_journal_success)) })
                    if (session != null) FilterChip(onlyChat, { onlyChat = !onlyChat }, { Text(stringResource(R.string.api_journal_this_chat)) })
                }
                Text(stringResource(R.string.api_journal_count, filtered.size), style = MaterialTheme.typography.labelSmall)
                LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (filtered.isEmpty()) item { Text(stringResource(R.string.api_journal_empty)) }
                    items(filtered, key = { it.id }) { row -> ApiJournalRow(row, nowMs) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { confirmClear = true }) { Text(stringResource(R.string.api_journal_clear)) }
                }
    }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false },
        title = { Text(stringResource(R.string.api_journal_clear)) },
        text = { Text(stringResource(R.string.api_journal_clear_confirm)) },
        confirmButton = { TextButton(onClick = { vm.clearApiJournal(); confirmClear = false }) { Text(stringResource(R.string.api_journal_clear)) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.action_cancel)) } })
}

@Composable
private fun ApiJournalRow(row: ApiRequestRecord, nowMs: Long) {
    val state = when (row.outcome) {
        "RUNNING" -> R.string.api_journal_running
        "SUCCEEDED" -> R.string.api_journal_success
        "CANCELLED" -> R.string.api_journal_cancelled
        "INTERRUPTED" -> R.string.api_journal_interrupted
        "UNTRACKED" -> R.string.api_journal_untracked
        else -> R.string.api_journal_failed
    }
    val shownDurationMs = if (row.outcome == "RUNNING") {
        (nowMs - row.startedAt).coerceAtLeast(row.durationMs).coerceAtLeast(0L)
    } else row.durationMs
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("${row.provider} · ${row.model}", style = MaterialTheme.typography.titleSmall)
        Text("${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(row.startedAt))} · ${row.purpose}",
            style = MaterialTheme.typography.bodySmall)
        Text("${stringResource(state)} · HTTP ${row.httpCode ?: "—"} · ${shownDurationMs} ms · ${row.bytesRead} B · ${row.exchanges}",
            style = MaterialTheme.typography.bodySmall)
        if (row.failure.isNotBlank()) Text(stringResource(apiFailureLabel(row.failure)), color = MaterialTheme.colorScheme.error)
        row.firstByteMs?.let { Text(stringResource(R.string.api_journal_first_byte, it), style = MaterialTheme.typography.bodySmall) }
        Text(row.origin, style = MaterialTheme.typography.bodySmall)
        Text("ID: ${row.id}", style = MaterialTheme.typography.labelSmall)
        HorizontalDivider()
    }
}

private fun apiFailureLabel(failure: String): Int = when (failure) {
    "auth" -> R.string.api_failure_auth
    "proxy_auth" -> R.string.proxy_auth
    "rate_limit" -> R.string.api_failure_rate_limit
    "server" -> R.string.api_failure_server
    "request" -> R.string.api_failure_request
    "timeout" -> R.string.api_failure_timeout
    "dns" -> R.string.api_failure_dns
    "tls" -> R.string.api_failure_tls
    "connect" -> R.string.api_failure_connect
    "cancelled" -> R.string.api_journal_cancelled
    "process_interrupted" -> R.string.api_journal_interrupted
    "logging_disabled" -> R.string.api_journal_untracked
    else -> R.string.api_failure_network
}
