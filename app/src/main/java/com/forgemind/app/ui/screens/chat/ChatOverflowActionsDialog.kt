package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.forgemind.app.R
import com.forgemind.app.data.model.AutoSpeakMode
import com.forgemind.app.ui.components.CompactFeatureDialog
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeType

private data class ChatHubAction(
    val quickId: String,
    val icon: ImageVector,
    val label: String,
    val accent: Color,
    val badge: String? = null,
    val highlighted: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit
)

/**
 * Structured Chat Actions Hub replacing the long 20-item three-dots dropdown.
 * Works identically in Classic mode and floating Edge windows via [CompactFeatureDialog].
 */
@Composable
internal fun ChatOverflowActionsDialog(
    speakMode: AutoSpeakMode,
    tickerOn: Boolean,
    pendingMemoryProposals: Int,
    taskPlanActive: Boolean,
    syncingHistory: Boolean,
    syncActionEnabled: Boolean,
    onDismiss: () -> Unit,
    onCycleSpeakMode: () -> Unit,
    onLaunchHandsFreeVoice: () -> Unit,
    onToggleTicker: () -> Unit,
    onOpenInstructions: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenKnowledge: () -> Unit,
    onOpenAssistants: () -> Unit,
    onOpenTeamWorkspace: () -> Unit,
    onOpenContext: () -> Unit,
    onOpenTaskPlan: () -> Unit,
    onOpenSchedules: () -> Unit,
    onOpenToolPermissions: () -> Unit,
    onOpenUsage: () -> Unit,
    onSyncHistoryToggle: () -> Unit,
    onOpenHistorySyncSettings: () -> Unit,
    onOpenMergeBranch: () -> Unit,
    onContinueInNewChat: () -> Unit,
    onCopyChat: () -> Unit,
    onExportMarkdown: () -> Unit,
    onPinAction: (String, String) -> Unit = { _, _ -> }
) {
    val speakModeShort = when (speakMode) {
        AutoSpeakMode.OFF -> stringResource(R.string.tts_mode_off)
        AutoSpeakMode.AFTER_REPLY -> stringResource(R.string.tts_mode_after)
        AutoSpeakMode.STREAMING -> stringResource(R.string.tts_mode_streaming)
    }

    CompactFeatureDialog(
        title = stringResource(R.string.chat_more),
        onClose = onDismiss,
        scrollable = true
    ) {
        androidx.compose.material3.TextButton(onClick = {
            onPinAction("action:RECONNECT_ALL_STACK", "Переподключить весь стек")
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(FmIcons.Layers, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(com.forgemind.app.quickcontrols.quickText("Вынести кнопку переподключения стека", "Pin the reconnect-all button"))
        }
        // 1) Quick live toggles strip (Voice Hands-Free, Auto-Speak TTS, AI Ticker)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QuickModeTile(
                icon = FmIcons.Mic,
                title = stringResource(R.string.voice_handsfree_btn),
                subtitle = null,
                accent = ForgeColors.AccentEmerald,
                active = true,
                onClick = {
                    onDismiss()
                    onLaunchHandsFreeVoice()
                },
                modifier = Modifier.weight(1f)
            )
            QuickModeTile(
                icon = if (speakMode == AutoSpeakMode.OFF) FmIcons.SpeakerOff else FmIcons.Speaker,
                title = speakModeShort,
                subtitle = stringResource(R.string.chat_menu_voice_fmt, "").trim().trimEnd(':'),
                accent = ForgeColors.AccentText,
                active = speakMode != AutoSpeakMode.OFF,
                onClick = onCycleSpeakMode,
                modifier = Modifier.weight(1f)
            )
            QuickModeTile(
                icon = FmIcons.Ticker,
                title = stringResource(R.string.edge_ticker_short),
                subtitle = stringResource(if (tickerOn) R.string.chat_menu_ticker_on else R.string.chat_menu_ticker_off)
                    .substringAfter(":", "")
                    .trim()
                    .ifBlank { stringResource(if (tickerOn) R.string.sched_enable else R.string.tts_mode_off) },
                accent = ForgeColors.AccentCyan,
                active = tickerOn,
                onClick = onToggleTicker,
                modifier = Modifier.weight(1f)
            )
        }

        HorizontalDivider(color = ForgeColors.Divider)

        // 2) Core AI, Memory & Context (2-column grid)
        val aiActions = listOf(
            ChatHubAction(
                quickId = "chat:instructions",
                icon = FmIcons.Instruction,
                label = stringResource(R.string.chat_menu_instruction),
                accent = ForgeColors.AccentText,
                onClick = { onDismiss(); onOpenInstructions() }
            ),
            ChatHubAction(
                quickId = "chat:memory",
                icon = FmIcons.Memory,
                label = stringResource(R.string.chat_menu_memory),
                accent = if (pendingMemoryProposals > 0) ForgeColors.AccentAmber else ForgeColors.AccentText,
                badge = if (pendingMemoryProposals > 0) stringResource(R.string.memory_pending_badge_fmt, pendingMemoryProposals) else null,
                highlighted = pendingMemoryProposals > 0,
                onClick = { onDismiss(); onOpenMemory() }
            ),
            ChatHubAction(
                quickId = "chat:knowledge",
                icon = FmIcons.Search,
                label = stringResource(R.string.knowledge_title),
                accent = ForgeColors.AccentCyan,
                onClick = { onDismiss(); onOpenKnowledge() }
            ),
            ChatHubAction(
                quickId = "chat:assistants",
                icon = FmIcons.Assistant,
                label = stringResource(R.string.chat_menu_assistants),
                accent = ForgeColors.AccentText,
                onClick = { onDismiss(); onOpenAssistants() }
            ),
            ChatHubAction(
                quickId = "chat:team",
                icon = FmIcons.AiSpark,
                label = stringResource(R.string.team_workspace_title),
                accent = ForgeColors.AccentCyan,
                onClick = { onDismiss(); onOpenTeamWorkspace() }
            ),
            ChatHubAction(
                quickId = "chat:context",
                icon = FmIcons.Context,
                label = stringResource(R.string.chat_menu_context),
                accent = ForgeColors.AccentText,
                onClick = { onDismiss(); onOpenContext() }
            )
        )
        ChatHubGrid(actions = aiActions, onPin = onPinAction)

        HorizontalDivider(color = ForgeColors.Divider)

        // 3) Tasks, Schedules, Permissions & Spend (2-column grid)
        val controlActions = listOf(
            ChatHubAction(
                quickId = "chat:task_plan",
                icon = FmIcons.Checklist,
                label = stringResource(R.string.task_plan_title),
                accent = if (taskPlanActive) ForgeColors.AccentEmerald else ForgeColors.AccentText,
                highlighted = taskPlanActive,
                onClick = { onDismiss(); onOpenTaskPlan() }
            ),
            ChatHubAction(
                quickId = "chat:schedules",
                icon = FmIcons.Clock,
                label = stringResource(R.string.chat_menu_schedules),
                accent = ForgeColors.AccentText,
                onClick = { onDismiss(); onOpenSchedules() }
            ),
            ChatHubAction(
                quickId = "chat:permissions",
                icon = FmIcons.Shield,
                label = stringResource(R.string.chat_menu_tool_perms),
                accent = ForgeColors.AccentAmber,
                onClick = { onDismiss(); onOpenToolPermissions() }
            ),
            ChatHubAction(
                quickId = "chat:usage",
                icon = FmIcons.StatForgemind,
                label = stringResource(R.string.usage_title),
                accent = ForgeColors.AccentEmerald,
                onClick = { onDismiss(); onOpenUsage() }
            )
        )
        ChatHubGrid(actions = controlActions, onPin = onPinAction)

        HorizontalDivider(color = ForgeColors.Divider)

        // 4) Sync, Branches & Export (2-column grid)
        val transferActions = listOf(
            ChatHubAction(
                quickId = "chat:history_sync",
                icon = FmIcons.Sync,
                label = stringResource(if (syncingHistory) R.string.history_sync_stop else R.string.history_sync_now),
                accent = if (syncingHistory) ForgeColors.AccentAmber else ForgeColors.AccentCyan,
                highlighted = syncingHistory,
                enabled = syncActionEnabled,
                onClick = { onDismiss(); onSyncHistoryToggle() }
            ),
            ChatHubAction(
                quickId = "chat:history_sync_settings",
                icon = FmIcons.Cloud,
                label = stringResource(R.string.history_sync_settings),
                accent = ForgeColors.AccentText,
                onClick = { onDismiss(); onOpenHistorySyncSettings() }
            ),
            ChatHubAction(
                quickId = "chat:merge_branch",
                icon = FmIcons.Layers,
                label = stringResource(R.string.drawer_session_merge_branch),
                accent = ForgeColors.AccentText,
                onClick = { onDismiss(); onOpenMergeBranch() }
            ),
            ChatHubAction(
                quickId = "chat:continue_chat",
                icon = FmIcons.Forward,
                label = stringResource(R.string.drawer_session_continue_new),
                accent = ForgeColors.AccentText,
                onClick = { onDismiss(); onContinueInNewChat() }
            ),
            ChatHubAction(
                quickId = "chat:copy_chat",
                icon = FmIcons.Copy,
                label = stringResource(R.string.chat_menu_copy_chat),
                accent = ForgeColors.AccentText,
                onClick = { onDismiss(); onCopyChat() }
            ),
            ChatHubAction(
                quickId = "chat:export_chat",
                icon = FmIcons.FileDoc,
                label = stringResource(R.string.chat_menu_export_md),
                accent = ForgeColors.AccentText,
                onClick = { onDismiss(); onExportMarkdown() }
            )
        )
        ChatHubGrid(actions = transferActions, onPin = onPinAction)
    }
}

@Composable
private fun QuickModeTile(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    accent: Color,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (active) accent.copy(alpha = 0.14f) else ForgeColors.SurfaceElevated
    val border = if (active) accent.copy(alpha = 0.45f) else ForgeColors.BorderSubtle
    val iconTint = if (active) accent else ForgeColors.TextPrimary.copy(alpha = 0.80f)

    Surface(
        modifier = modifier
            .heightIn(min = 74.dp)
            .clip(ForgeRadius.ShapeM)
            .clickable(role = Role.Button, onClick = onClick),
        shape = ForgeRadius.ShapeM,
        color = bg,
        border = BorderStroke(1.dp, border)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 9.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .background(
                        if (active) accent.copy(alpha = 0.18f) else ForgeColors.BgDeep.copy(alpha = 0.55f),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(17.dp))
            }
            Text(
                text = title,
                fontSize = 11.5.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = ForgeColors.TextPrimary,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    color = if (active) accent else ForgeColors.TextSecondary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun ChatHubGrid(actions: List<ChatHubAction>, onPin: (String, String) -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        actions.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                pair.forEach { action ->
                    ChatHubTile(action = action, onPin = { onPin(action.quickId, action.label) }, modifier = Modifier.weight(1f))
                }
                if (pair.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ChatHubTile(
    action: ChatHubAction,
    onPin: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (action.highlighted) action.accent.copy(alpha = 0.13f) else ForgeColors.SurfaceElevated
    val border = if (action.highlighted) action.accent.copy(alpha = 0.45f) else ForgeColors.BorderHighlight.copy(alpha = 0.45f)

    Surface(
        modifier = modifier
            .heightIn(min = 52.dp)
            .clip(ForgeRadius.ShapeM)
            .then(
                if (action.enabled) Modifier.combinedClickable(role = Role.Button, onClick = action.onClick,
                    onLongClickLabel = "Добавить быструю кнопку", onLongClick = onPin)
                else Modifier.alpha(0.45f)
            ),
        shape = ForgeRadius.ShapeM,
        color = bg,
        border = BorderStroke(1.dp, border)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .background(action.accent.copy(alpha = 0.15f), ForgeRadius.ShapeS)
                    .border(1.dp, action.accent.copy(alpha = 0.30f), ForgeRadius.ShapeS),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = action.icon,
                    contentDescription = null,
                    tint = action.accent,
                    modifier = Modifier.size(16.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = action.label,
                    fontSize = ForgeType.Caption,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = ForgeColors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!action.badge.isNullOrBlank()) {
                    Text(
                        text = action.badge,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = action.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
