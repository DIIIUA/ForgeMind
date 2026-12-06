package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeType

@Composable
fun ConversationFeatureDialogs(vm: MainViewModel) {
    val schedules by vm.showSchedules.collectAsState()
    if (schedules) SchedulesDialog(vm)
    BranchMergeDialog(vm)
    ContinueProjectDialog(vm)
    val history by vm.showCompactionHistory.collectAsState()
    val events by vm.compactionEvents.collectAsState()
    val session by vm.currentSession.collectAsState()
    val running by vm.isAgentRunning.collectAsState()

    if (history) {
        AlertDialog(
            onDismissRequest = { vm.showCompactionHistory.value = false },
            containerColor = ForgeColors.SurfaceCard,
            titleContentColor = ForgeColors.TextPrimary,
            textContentColor = ForgeColors.TextPrimary,
            title = { Text(stringResource(R.string.context_dlg_history_title), fontSize = ForgeType.Title, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(
                    Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val own = events.filter { it.sessionId == session?.id }.asReversed()
                    if (own.isEmpty()) {
                        Text(stringResource(R.string.compaction_hist_empty), fontSize = ForgeType.Body, color = ForgeColors.TextSecondary)
                    } else {
                        val autoFull = stringResource(R.string.context_dlg_mode_auto_full)
                        val manualLabel = stringResource(R.string.context_dlg_mode_manual)
                        val restoredSuffix = stringResource(R.string.context_dlg_restored_suffix)
                        own.forEach { event ->
                            Text(
                                "${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(event.createdAt))}: ${if (event.automatic) autoFull else manualLabel}, ≈${event.before} → ≈${event.after}${if (event.restored) restoredSuffix else ""}",
                                fontSize = ForgeType.Meta
                            )
                        }
                    }
                    TextButton(
                        enabled = !running,
                        onClick = { vm.undoCompaction(); vm.showCompactionHistory.value = false }
                    ) { Text(stringResource(R.string.compaction_hist_undo_last)) }
                }
            },
            confirmButton = { TextButton(onClick = { vm.showCompactionHistory.value = false }) { Text(stringResource(R.string.action_close)) } }
        )
    }

    val regeneration by vm.regenerationRequest.collectAsState()
    val fragment by vm.fragmentBranch.collectAsState()
    val fragmentOwner by vm.currentSessionId.collectAsState()
    val undo by vm.branchUndo.collectAsState()

    val activeRegen = regeneration?.takeIf { it.sessionId == fragmentOwner }
    activeRegen?.let {
        AlertDialog(
            onDismissRequest = { vm.regenerationRequest.value = null },
            containerColor = ForgeColors.SurfaceCard,
            titleContentColor = ForgeColors.TextPrimary,
            textContentColor = ForgeColors.TextPrimary,
            title = { Text(stringResource(R.string.regen_confirm_title), fontSize = ForgeType.Title, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    stringResource(R.string.regen_confirm_body),
                    fontSize = ForgeType.Body,
                    color = ForgeColors.TextSecondary
                )
            },
            confirmButton = { TextButton(onClick = vm::confirmRegeneration) { Text(stringResource(R.string.regen_confirm_btn)) } },
            dismissButton = { TextButton(onClick = { vm.regenerationRequest.value = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }

    fragment?.takeIf { it.sessionId == fragmentOwner }?.let { request ->
        var text by remember(request) { mutableStateOf(request.text) }
        var question by remember(request) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { vm.dismissFragmentBranch(request) },
            containerColor = ForgeColors.SurfaceCard,
            titleContentColor = ForgeColors.TextPrimary,
            textContentColor = ForgeColors.TextPrimary,
            title = { Text(stringResource(R.string.frag_branch_title), fontSize = ForgeType.Title, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.frag_branch_desc),
                        fontSize = ForgeType.Meta,
                        color = ForgeColors.TextSecondary
                    )
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        minLines = 3,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = question,
                        onValueChange = { question = it },
                        label = { Text(stringResource(R.string.frag_branch_question_hint), fontSize = ForgeType.Caption) },
                        minLines = 1,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        enabled = text.isNotBlank(),
                        onClick = { vm.createFragmentBranch(request, text, sendImmediately = false, question = question) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(stringResource(R.string.frag_branch_open_draft), fontSize = ForgeType.Caption)
                    }
                    Button(
                        enabled = text.isNotBlank(),
                        onClick = { vm.createFragmentBranch(request, text, sendImmediately = true, question = question) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(stringResource(R.string.frag_branch_create_send), fontSize = ForgeType.Caption)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { vm.dismissFragmentBranch(request) }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    val activeUndo = undo?.takeIf { it.sessionId == fragmentOwner }
    if (activeUndo != null && !running && activeRegen == null && fragment == null) {
        AlertDialog(
            onDismissRequest = { vm.branchUndo.value = null },
            containerColor = ForgeColors.SurfaceCard,
            titleContentColor = ForgeColors.TextPrimary,
            textContentColor = ForgeColors.TextPrimary,
            title = { Text(stringResource(R.string.regen_saved_title), fontSize = ForgeType.Title, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    stringResource(R.string.regen_saved_body),
                    fontSize = ForgeType.Body,
                    color = ForgeColors.TextSecondary
                )
            },
            confirmButton = { TextButton(onClick = { vm.branchUndo.value = null }) { Text(stringResource(R.string.regen_keep_new)) } },
            dismissButton = { TextButton(onClick = vm::undoRegeneration) { Text(stringResource(R.string.regen_return_prev)) } }
        )
    }
}
