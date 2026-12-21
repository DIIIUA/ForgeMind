package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.forgemind.app.R
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.prefs.CompactionEvent
import com.forgemind.app.ui.components.CompactFeatureDialog
import com.forgemind.app.ui.components.ForgeActionPill
import com.forgemind.app.ui.components.ForgeBadge
import com.forgemind.app.ui.components.ForgeFilledButton
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeType
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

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
    compactionChunkTokens: Int = 0,
    onCompactionChunkTokens: ((Int) -> Unit)? = null,
    onLimit: (Int) -> Unit,
    onCompact: () -> Unit,
    onArchive: () -> Unit,
    onUndo: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    var limit by remember(session.id, session.historyMessageLimit) { mutableStateOf(session.historyMessageLimit.toString()) }
    val nearLimit = com.forgemind.app.data.model.ContextWindowResolver.isNearContextLimit(displayedTokens, reserve, contextWindow)
    val safeAutoChunkTokens = ((contextWindow - reserve - 700).coerceAtLeast(2000)).coerceAtMost(64_000)

    CompactFeatureDialog(stringResource(R.string.chat_menu_context), onDismiss) {
        // 1) Context overview card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = ForgeRadius.ShapeM,
            color = ForgeColors.SurfaceElevated,
            border = BorderStroke(
                1.dp,
                if (nearLimit) ForgeColors.DangerRed.copy(alpha = 0.45f) else ForgeColors.BorderSubtle
            )
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = stringResource(R.string.context_dlg_estimate_fmt, displayedTokens, contextWindow, reserve),
                    fontSize = ForgeType.Meta,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary
                )
                if (nearLimit) {
                    Text(
                        text = stringResource(R.string.context_dlg_near_limit),
                        color = ForgeColors.DangerRed,
                        fontSize = ForgeType.Caption,
                        fontWeight = FontWeight.Medium
                    )
                }
                Text(
                    text = stringResource(R.string.context_dlg_stats_fmt, effectiveSummaryLength, omitted, folded),
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary
                )
                if (preserveFullHistoryPrefix) {
                    Text(
                        text = stringResource(R.string.context_dlg_infinite_active),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.AccentEmerald
                    )
                }
            }
        }

        // 2) History message limit card
        com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.context_dlg_limit_label)) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = ForgeRadius.ShapeM,
                color = ForgeColors.SurfaceElevated,
                border = BorderStroke(1.dp, ForgeColors.BorderSubtle)
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = limit,
                        onValueChange = { limit = it },
                        label = { Text(stringResource(R.string.context_dlg_limit_label), fontSize = ForgeType.Caption) },
                        singleLine = true,
                        shape = ForgeRadius.ShapeS,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ForgeColors.AccentText,
                            unfocusedBorderColor = ForgeColors.BorderSubtle,
                            focusedLabelColor = ForgeColors.AccentText,
                            unfocusedLabelColor = ForgeColors.TextSecondary,
                            cursorColor = ForgeColors.AccentText
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Slider(
                        value = (limit.toIntOrNull() ?: -1).coerceIn(-1, 200).toFloat(),
                        onValueChange = { limit = it.roundToInt().toString() },
                        valueRange = -1f..200f,
                        steps = 200,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = stringResource(R.string.context_dlg_slider_range),
                        fontSize = 11.sp,
                        color = ForgeColors.TextTertiary
                    )
                    Text(
                        text = stringResource(R.string.context_dlg_limit_hint_fmt, inheritedLimit),
                        fontSize = ForgeType.Caption,
                        lineHeight = 16.sp,
                        color = ForgeColors.TextSecondary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ForgeActionPill(
                            text = stringResource(R.string.context_dlg_save_limit),
                            icon = FmIcons.Check,
                            active = true,
                            enabled = limit.toIntOrNull() in -1..10000,
                            borderColor = ForgeColors.AccentText.copy(alpha = 0.45f),
                            fontSize = ForgeType.Caption,
                            minHeight = 34.dp,
                            horizontalPadding = 11.dp,
                            onClick = { limit.toIntOrNull()?.let(onLimit) }
                        )
                        ForgeActionPill(
                            text = stringResource(R.string.context_dlg_unlimited_btn),
                            active = limit.toIntOrNull() == 0,
                            borderColor = ForgeColors.BorderSubtle,
                            fontSize = ForgeType.Caption,
                            minHeight = 34.dp,
                            horizontalPadding = 11.dp,
                            onClick = { limit = "0"; onLimit(0) }
                        )
                        ForgeActionPill(
                            text = stringResource(R.string.context_dlg_inherit_btn),
                            active = limit.toIntOrNull() == -1,
                            borderColor = ForgeColors.BorderSubtle,
                            fontSize = ForgeType.Caption,
                            minHeight = 34.dp,
                            horizontalPadding = 11.dp,
                            onClick = { limit = "-1"; onLimit(-1) }
                        )
                    }
                }
            }
        }

        // 3) Compaction chunk size card (Auto or exact custom token chunks)
        if (onCompactionChunkTokens != null) {
            com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.context_dlg_chunk_title)) {
                var chunkDraft by remember(compactionChunkTokens) {
                    mutableStateOf(if (compactionChunkTokens > 0) compactionChunkTokens.toString() else "")
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = ForgeRadius.ShapeM,
                    color = ForgeColors.SurfaceElevated,
                    border = BorderStroke(1.dp, ForgeColors.BorderSubtle)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.context_dlg_chunk_title),
                                fontSize = ForgeType.Meta,
                                fontWeight = FontWeight.SemiBold,
                                color = ForgeColors.TextPrimary
                            )
                            ForgeBadge(
                                text = if (compactionChunkTokens <= 0) {
                                    stringResource(R.string.context_dlg_chunk_auto)
                                } else if (compactionChunkTokens % 1000 == 0) {
                                    "${compactionChunkTokens / 1000}K"
                                } else {
                                    "$compactionChunkTokens"
                                },
                                color = ForgeColors.AccentText
                            )
                        }
                        Text(
                            text = stringResource(R.string.context_dlg_chunk_hint_fmt, safeAutoChunkTokens),
                            fontSize = ForgeType.Caption,
                            lineHeight = 16.sp,
                            color = ForgeColors.TextSecondary
                        )
                        val presets = listOf(
                            0 to stringResource(R.string.context_dlg_chunk_auto),
                            8_000 to "8K",
                            16_000 to "16K",
                            32_000 to "32K",
                            64_000 to "64K",
                            128_000 to "128K"
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            presets.forEach { (tokens, label) ->
                                val selected = compactionChunkTokens == tokens
                                ForgeActionPill(
                                    text = label,
                                    active = selected,
                                    borderColor = if (selected) ForgeColors.AccentText.copy(alpha = 0.5f) else ForgeColors.BorderSubtle,
                                    fontSize = ForgeType.Caption,
                                    minHeight = 32.dp,
                                    horizontalPadding = 11.dp,
                                    verticalPadding = 4.dp,
                                    onClick = {
                                        chunkDraft = if (tokens > 0) tokens.toString() else ""
                                        onCompactionChunkTokens(tokens)
                                    }
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = chunkDraft,
                                onValueChange = { raw -> chunkDraft = raw.filter(Char::isDigit).take(7) },
                                placeholder = {
                                    Text(
                                        text = "${stringResource(R.string.context_dlg_chunk_auto)} (≈$safeAutoChunkTokens)",
                                        fontSize = ForgeType.Caption,
                                        color = ForgeColors.TextTertiary
                                    )
                                },
                                singleLine = true,
                                shape = ForgeRadius.ShapeS,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = ForgeColors.AccentText,
                                    unfocusedBorderColor = ForgeColors.BorderSubtle,
                                    cursorColor = ForgeColors.AccentText
                                ),
                                modifier = Modifier.weight(1f)
                            )
                            val parsedChunk = chunkDraft.toIntOrNull()
                            val canSaveCustom = (chunkDraft.isEmpty() && compactionChunkTokens != 0) ||
                                (parsedChunk != null && parsedChunk in 1_000..1_000_000 && parsedChunk != compactionChunkTokens)
                            ForgeActionPill(
                                text = stringResource(R.string.action_save),
                                icon = FmIcons.Check,
                                active = canSaveCustom,
                                enabled = canSaveCustom,
                                borderColor = if (canSaveCustom) ForgeColors.AccentText.copy(alpha = 0.5f) else ForgeColors.BorderSubtle,
                                fontSize = ForgeType.Caption,
                                minHeight = 40.dp,
                                horizontalPadding = 12.dp,
                                onClick = {
                                    val nextVal = if (chunkDraft.isEmpty()) 0 else (parsedChunk ?: 0).coerceIn(1_000, 1_000_000)
                                    onCompactionChunkTokens(nextVal)
                                }
                            )
                        }
                    }
                }
            }

        }

        // 4) Status callouts & Compaction actions
        if (autoCompactionPaused) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = ForgeRadius.ShapeS,
                color = ForgeColors.AccentAmber.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.38f))
            ) {
                Text(
                    text = stringResource(R.string.context_dlg_auto_paused),
                    color = ForgeColors.AccentAmber,
                    fontSize = ForgeType.Caption,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = ForgeRadius.ShapeS,
            color = if (databaseMode) ForgeColors.AccentEmerald.copy(alpha = 0.10f) else ForgeColors.SurfaceElevated,
            border = BorderStroke(
                1.dp,
                if (databaseMode) ForgeColors.AccentEmerald.copy(alpha = 0.35f) else ForgeColors.BorderSubtle
            )
        ) {
            Text(
                text = stringResource(if (databaseMode) R.string.context_dlg_database_active else R.string.context_dlg_database_hint),
                color = if (databaseMode) ForgeColors.AccentEmerald else ForgeColors.TextSecondary,
                fontSize = ForgeType.Caption,
                lineHeight = 17.sp,
                modifier = Modifier.padding(10.dp)
            )
        }

        if (busy) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = ForgeColors.AccentText,
                trackColor = ForgeColors.SurfaceElevated
            )
            ForgeActionPill(
                text = stringResource(R.string.context_dlg_cancel_compact),
                icon = FmIcons.Close,
                accentColor = ForgeColors.DangerRed,
                contentColor = ForgeColors.DangerRed,
                containerColor = ForgeColors.DangerRed.copy(alpha = 0.14f),
                borderColor = ForgeColors.DangerRed.copy(alpha = 0.35f),
                minHeight = 36.dp,
                onClick = onCancel
            )
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ForgeFilledButton(
                    text = stringResource(if (autoCompactionPaused) R.string.context_dlg_retry else R.string.context_dlg_compact_now),
                    icon = FmIcons.Context,
                    enabled = !agentBusy,
                    height = 38.dp,
                    horizontalPadding = 14.dp,
                    onClick = onCompact
                )
                ForgeActionPill(
                    text = stringResource(R.string.context_dlg_archive),
                    icon = FmIcons.Archive,
                    enabled = !agentBusy,
                    borderColor = ForgeColors.BorderSubtle,
                    fontSize = ForgeType.Caption,
                    minHeight = 38.dp,
                    horizontalPadding = 12.dp,
                    onClick = onArchive
                )
                if (checkpoints > 0) {
                    ForgeActionPill(
                        text = stringResource(R.string.context_dlg_undo_fmt, checkpoints),
                        icon = FmIcons.Restore,
                        enabled = !agentBusy,
                        borderColor = ForgeColors.BorderSubtle,
                        fontSize = ForgeType.Caption,
                        minHeight = 38.dp,
                        horizontalPadding = 12.dp,
                        onClick = onUndo
                    )
                }
            }
        }

        if (compactionHistory.isNotEmpty()) {
            com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.context_dlg_history_title)) {
                HorizontalDivider(color = ForgeColors.Divider)
                Text(
                    text = stringResource(R.string.context_dlg_history_title),
                    fontSize = ForgeType.Meta,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary
                )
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
}
