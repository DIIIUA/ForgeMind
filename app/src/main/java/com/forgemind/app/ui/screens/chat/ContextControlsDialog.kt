package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.prefs.CompactionEvent
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeType
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt
import com.forgemind.app.ui.components.CompactFeatureDialog

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContextControlsDialog(
    session: ChatSessionEntity,
    contextWindow: Int,
    reserve: Int,
    inheritedLimit: Int,
    displayedTokens: Int = session.estimatedContextTokens,
    preserveFullHistoryPrefix: Boolean = true,
    checkpoints: Int,
    busy: Boolean,
    agentBusy: Boolean,
    omitted: Int,
    folded: Int,
    compactionHistory: List<CompactionEvent> = emptyList(),
    autoCompactionPaused: Boolean = false,
    databaseMode: Boolean = false,
    effectiveSummaryLength: Int = session.compactedSummary.length,
    onLimit: (Int) -> Unit,
    onCompact: () -> Unit,
    onArchive: () -> Unit,
    onUndo: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    var limit by remember(session.id, session.historyMessageLimit) { mutableStateOf(session.historyMessageLimit.toString()) }
    CompactFeatureDialog(stringResource(R.string.chat_menu_context),onDismiss) {
                Text(
                    stringResource(R.string.context_dlg_estimate_fmt, displayedTokens, contextWindow, reserve),
                    fontSize = ForgeType.Body
                )
                if (com.forgemind.app.data.model.ContextWindowResolver.isNearContextLimit(displayedTokens, reserve, contextWindow)) {
                    Text(stringResource(R.string.context_dlg_near_limit), color = ForgeColors.DangerRed, fontSize = ForgeType.Meta)
                }
                Text(
                    stringResource(R.string.context_dlg_stats_fmt, effectiveSummaryLength, omitted, folded),
                    fontSize = ForgeType.Meta,
                    color = ForgeColors.TextSecondary
                )
                if (preserveFullHistoryPrefix) {
                    Text(
                        stringResource(R.string.context_dlg_infinite_active),
                        fontSize = ForgeType.Meta,
                        color = ForgeColors.AccentEmerald
                    )
                }
                run {
                    OutlinedTextField(
                        value = limit,
                        onValueChange = { limit = it },
                        label = { Text(stringResource(R.string.context_dlg_limit_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Slider(value=(limit.toIntOrNull() ?: -1).coerceIn(-1,200).toFloat(),
                        onValueChange={ limit=it.roundToInt().toString() },valueRange=-1f..200f,steps=200,
                        modifier=Modifier.fillMaxWidth())
                    Text(stringResource(R.string.context_dlg_slider_range),style=MaterialTheme.typography.labelSmall,color=ForgeColors.TextSecondary)
                    Text(
                        stringResource(R.string.context_dlg_limit_hint_fmt, inheritedLimit),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(enabled = limit.toIntOrNull() in -1..10000, onClick = { limit.toIntOrNull()?.let(onLimit) }) {
                            Text(stringResource(R.string.context_dlg_save_limit))
                        }
                        TextButton(onClick = { limit = "0"; onLimit(0) }) {
                            Text(stringResource(R.string.context_dlg_unlimited_btn))
                        }
                        TextButton(onClick = {limit="-1";onLimit(-1)}) {Text(stringResource(R.string.context_dlg_inherit_btn))}
                    }
                }
                if (autoCompactionPaused) Text(stringResource(R.string.context_dlg_auto_paused),
                    color=ForgeColors.AccentAmber,style=MaterialTheme.typography.bodySmall)
                Text(stringResource(if(databaseMode) R.string.context_dlg_database_active else R.string.context_dlg_database_hint),
                    color=if(databaseMode) ForgeColors.AccentEmerald else ForgeColors.TextSecondary,
                    style=MaterialTheme.typography.bodySmall)
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick = onCancel) { Text(stringResource(R.string.context_dlg_cancel_compact)) }
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        Button(enabled = !agentBusy, onClick = onCompact) {
                            Text(stringResource(if(autoCompactionPaused) R.string.context_dlg_retry else R.string.context_dlg_compact_now))
                        }
                        OutlinedButton(enabled=!agentBusy,onClick=onArchive) {Text(stringResource(R.string.context_dlg_archive))}
                        if (checkpoints > 0) {
                            OutlinedButton(enabled = !agentBusy, onClick = onUndo) {
                                Text(stringResource(R.string.context_dlg_undo_fmt, checkpoints))
                            }
                        }
                    }
                }
                if (compactionHistory.isNotEmpty()) {
                    HorizontalDivider(color = ForgeColors.Divider)
                    Text(stringResource(R.string.context_dlg_history_title), fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                    val autoLabel = stringResource(R.string.context_dlg_mode_auto)
                    val manualLabel = stringResource(R.string.context_dlg_mode_manual)
                    val restoredSuffix = stringResource(R.string.context_dlg_restored_suffix)
                    compactionHistory.asReversed().take(8).forEach { event ->
                        val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(event.createdAt))
                        val mode = if (event.automatic) autoLabel else manualLabel
                        val suffix = if (event.restored) restoredSuffix else ""
                        Text(
                            "$date ($mode): ≈${event.before} → ≈${event.after}$suffix",
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextSecondary
                        )
                    }
                }
    }
}
