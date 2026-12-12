package com.forgemind.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.db.ApiRequestLogDao
import com.forgemind.app.llm.ApiRequestRecord
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApiJournalDialog(vm: MainViewModel) {
    val visible by vm.apiJournalVisible.collectAsState()
    if (!visible) return
    CompactFeatureDialog(stringResource(R.string.api_journal_title), vm::closeApiJournal, scrollable = false) {
        ApiJournalContent(vm = vm, embedded = false)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApiJournalContent(vm: MainViewModel, embedded: Boolean = false) {
    val context = LocalContext.current
    val rows by vm.apiRequestRecords.collectAsState()
    val active by vm.activeApiRequests.collectAsState()
    val enabled by vm.apiJournalEnabled.collectAsState()
    val failed by vm.apiJournalStorageError.collectAsState()
    val session by vm.apiJournalSession.collectAsState()
    var query by remember { mutableStateOf("") }
    var onlyChat by remember(session) { mutableStateOf(!embedded && session != null) }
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
        }.take(ApiRequestLogDao.MAX_ROWS)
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
    fun copyTextToClipboard(label: String, text: String) {
        if (text.isBlank()) return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        vm.showToast(context.getString(R.string.copied_to_clipboard))
    }
    var privacyExpanded by remember { mutableStateOf(false) }
    Column(
        modifier = if (embedded) Modifier.fillMaxWidth() else Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
                Text(
                    stringResource(R.string.api_journal_privacy),
                    style = MaterialTheme.typography.labelSmall,
                    color = ForgeColors.TextSecondary,
                    maxLines = if (privacyExpanded) Int.MAX_VALUE else 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { privacyExpanded = !privacyExpanded }
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Switch(checked = enabled, onCheckedChange = vm::setApiJournalEnabled)
                    Text(stringResource(R.string.api_journal_enabled), style = MaterialTheme.typography.bodySmall)
                }
                if (failed) Text(stringResource(R.string.api_journal_storage_error), color = MaterialTheme.colorScheme.error)
                OutlinedTextField(
                    query,
                    { query = it },
                    placeholder = { Text(stringResource(R.string.api_journal_search), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(outcome == null, { outcome = null }, { Text(stringResource(R.string.api_journal_all), maxLines = 1) })
                    FilterChip(outcome == "FAILED", { outcome = "FAILED" }, { Text(stringResource(R.string.api_journal_failed), maxLines = 1) })
                    FilterChip(outcome == "SUCCEEDED", { outcome = "SUCCEEDED" }, { Text(stringResource(R.string.api_journal_success), maxLines = 1) })
                    if (session != null) FilterChip(onlyChat, { onlyChat = !onlyChat }, { Text(stringResource(R.string.api_journal_this_chat), maxLines = 1) })
                }
                Text(stringResource(R.string.api_journal_count, filtered.size), style = MaterialTheme.typography.labelSmall)
                if (embedded) {
                    if (filtered.isEmpty()) {
                        Text(stringResource(R.string.api_journal_empty))
                    } else {
                        filtered.take(80).forEach { row ->
                            ApiJournalRow(
                                row = row,
                                nowMs = nowMs,
                                onCopy = {
                                    copyTextToClipboard(
                                        label = "API Journal Entry",
                                        text = formatApiJournalRecordForCopy(context, row, nowMs)
                                    )
                                }
                            )
                        }
                    }
                } else {
                    LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (filtered.isEmpty()) item { Text(stringResource(R.string.api_journal_empty)) }
                        items(filtered, key = { it.id }) { row ->
                            ApiJournalRow(
                                row = row,
                                nowMs = nowMs,
                                onCopy = {
                                    copyTextToClipboard(
                                        label = "API Journal Entry",
                                        text = formatApiJournalRecordForCopy(context, row, nowMs)
                                    )
                                }
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        enabled = rows.isNotEmpty() || active.isNotEmpty(),
                        onClick = { confirmClear = true }
                    ) { Text(stringResource(R.string.api_journal_clear)) }
                    TextButton(
                        enabled = filtered.isNotEmpty(),
                        onClick = {
                            val allText = filtered.joinToString("\n\n---\n\n") { row ->
                                formatApiJournalRecordForCopy(context, row, nowMs)
                            }
                            copyTextToClipboard(label = "API Journal", text = allText)
                        }
                    ) {
                        Icon(
                            imageVector = FmIcons.Copy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.action_copy))
                    }
                }
    }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false },
        title = { Text(stringResource(R.string.api_journal_clear)) },
        text = { Text(stringResource(R.string.api_journal_clear_confirm)) },
        confirmButton = { TextButton(onClick = { vm.clearApiJournal(); confirmClear = false }) { Text(stringResource(R.string.api_journal_clear)) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.action_cancel)) } })
}

@Composable
private fun ApiJournalRow(row: ApiRequestRecord, nowMs: Long, onCopy: () -> Unit) {
    val state = apiOutcomeLabel(row.outcome)
    val shownDurationMs = if (row.outcome == "RUNNING") {
        (nowMs - row.startedAt).coerceAtLeast(row.durationMs).coerceAtLeast(0L)
    } else row.durationMs
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            SelectionContainer(modifier = Modifier.weight(1f)) {
                Text("${row.provider} · ${row.model}", style = MaterialTheme.typography.titleSmall)
            }
            IconButton(
                onClick = onCopy,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = FmIcons.Copy,
                    contentDescription = stringResource(R.string.action_copy),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    "${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(row.startedAt))} · ${row.purpose}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "${stringResource(state)} · HTTP ${row.httpCode ?: "—"} · ${shownDurationMs} ms · ${row.bytesRead} B · ${row.exchanges}",
                    style = MaterialTheme.typography.bodySmall
                )
                if (row.failure.isNotBlank()) Text(stringResource(apiFailureLabel(row.failure)), color = MaterialTheme.colorScheme.error)
                row.firstByteMs?.let { Text(stringResource(R.string.api_journal_first_byte, it), style = MaterialTheme.typography.bodySmall) }
                Text(row.origin, style = MaterialTheme.typography.bodySmall)
                Text("ID: ${row.id}", style = MaterialTheme.typography.labelSmall)
            }
        }
        HorizontalDivider()
    }
}

private fun formatApiJournalRecordForCopy(context: Context, row: ApiRequestRecord, nowMs: Long): String {
    val stateText = context.getString(apiOutcomeLabel(row.outcome))
    val failureText = row.failure.takeIf { it.isNotBlank() }?.let { context.getString(apiFailureLabel(it)) }
    val firstByteText = row.firstByteMs?.let { context.getString(R.string.api_journal_first_byte, it) }
    val timestamp = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(row.startedAt))
    return formatApiJournalRecordLines(
        row = row,
        nowMs = nowMs,
        formattedTimestamp = timestamp,
        stateLabel = stateText,
        failureLabel = failureText,
        firstByteLabel = firstByteText
    )
}

internal fun formatApiJournalRecordLines(
    row: ApiRequestRecord,
    nowMs: Long,
    formattedTimestamp: String,
    stateLabel: String,
    failureLabel: String? = null,
    firstByteLabel: String? = null
): String {
    val shownDurationMs = if (row.outcome == "RUNNING") {
        (nowMs - row.startedAt).coerceAtLeast(row.durationMs).coerceAtLeast(0L)
    } else row.durationMs
    return buildString {
        appendLine("${row.provider} · ${row.model}")
        appendLine("$formattedTimestamp · ${row.purpose}")
        appendLine("$stateLabel · HTTP ${row.httpCode ?: "—"} · ${shownDurationMs} ms · ${row.bytesRead} B · ${row.exchanges}")
        if (!failureLabel.isNullOrBlank()) appendLine(failureLabel)
        if (!firstByteLabel.isNullOrBlank()) appendLine(firstByteLabel)
        if (row.origin.isNotBlank()) appendLine(row.origin)
        append("ID: ${row.id}")
    }
}

private fun apiOutcomeLabel(outcome: String): Int = when (outcome) {
    "RUNNING" -> R.string.api_journal_running
    "SUCCEEDED" -> R.string.api_journal_success
    "CANCELLED" -> R.string.api_journal_cancelled
    "INTERRUPTED" -> R.string.api_journal_interrupted
    "UNTRACKED" -> R.string.api_journal_untracked
    else -> R.string.api_journal_failed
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
