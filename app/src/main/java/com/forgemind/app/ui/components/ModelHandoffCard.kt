package com.forgemind.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.agent.ModelHandoffPolicy
import com.forgemind.app.data.db.ChatMessageEntity

@Composable
fun ModelHandoffCard(message: ChatMessageEntity, onCopy: (String) -> Unit) {
    val packet = remember(message.content) { ModelHandoffPolicy.packet(message) }
    var open by remember(message.id) { mutableStateOf(false) }
    val context = LocalContext.current
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Text(stringResource(R.string.handoff_title) + packet?.let { ": ${it.from.modelId} → ${it.to.modelId}" }.orEmpty())
    }
    if (open) AlertDialog(onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.handoff_title)) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (packet == null) item { Text(stringResource(R.string.handoff_unreadable)) }
                else {
                    item { SelectionContainer { Text("${packet.from.label} → ${packet.to.label}") } }
                    item { Text(stringResource(R.string.handoff_snapshot_note)) }
                    item { SelectionContainer { Text(packet.goal) } }
                    item { Text("${packet.taskStatus.orEmpty()} · revision ${packet.taskRevision ?: "—"} · ${packet.stepCounts}") }
                    item {
                        Text(stringResource(R.string.handoff_target_config,
                            packet.target.contextTokens, packet.target.offeredTools.size, packet.target.toolCallingMode))
                    }
                    item { Text(stringResource(R.string.handoff_capabilities,
                        packet.target.vision?.toString() ?: "?", packet.target.nativeTools?.toString() ?: "?",
                        packet.target.reasoning?.toString() ?: "?")) }
                    if (packet.concerns.isNotEmpty()) item {
                        Text(packet.concerns.joinToString("\n"), color = MaterialTheme.colorScheme.error)
                    }
                    if (packet.summary.isNotBlank()) item { SelectionContainer { Text(packet.summary) } }
                    items(packet.references, key = { it.messageId }) { ref ->
                        SelectionContainer {
                            Column {
                                Text("${ref.role} · ${ref.messageId}", style = MaterialTheme.typography.labelSmall)
                                if (ref.isError || ref.incomplete) Text(stringResource(R.string.handoff_incomplete), color = MaterialTheme.colorScheme.error)
                                Text(ref.preview)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = {
            runCatching {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("ForgeMind handoff", message.content))
            }.onSuccess {
                onCopy(context.getString(R.string.copied_to_clipboard))
            }.onFailure {
                onCopy(context.getString(R.string.chat_msg_copy_failed))
            }
        }) { Text(stringResource(R.string.handoff_copy_packet)) } },
        dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.action_close)) } })
}
