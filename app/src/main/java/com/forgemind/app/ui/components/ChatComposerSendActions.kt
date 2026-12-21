package com.forgemind.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.forgemind.app.R
import com.forgemind.app.ui.theme.*

internal enum class ComposerPrimaryAction { SEND, SEND_DICTATION, SEND_NOW, REVIEW_COMMAND, STOP }
internal data class ComposerActions(val primary: ComposerPrimaryAction, val enabled: Boolean,
    val showAfter: Boolean, val showStop: Boolean)

/** One stable primary slot; secondary run actions never crowd the text field. */
internal fun composerActions(command: Boolean, running: Boolean, hasDraft: Boolean, dictating: Boolean): ComposerActions {
    val primary = when {
        dictating -> ComposerPrimaryAction.SEND_DICTATION
        command -> ComposerPrimaryAction.REVIEW_COMMAND
        running && hasDraft -> ComposerPrimaryAction.SEND_NOW
        running -> ComposerPrimaryAction.STOP
        else -> ComposerPrimaryAction.SEND
    }
    return ComposerActions(primary,
        dictating || primary == ComposerPrimaryAction.STOP || hasDraft,
        showAfter = running && hasDraft && !command && !dictating,
        showStop = running && primary != ComposerPrimaryAction.STOP)
}

@Composable
fun ChatComposerPrimaryAction(command: Boolean, running: Boolean, hasDraft: Boolean, dictating: Boolean,
    onSend: () -> Unit, onNow: () -> Unit, onStop: () -> Unit) {
    val state = composerActions(command, running, hasDraft, dictating)
    val stop = state.primary == ComposerPrimaryAction.STOP
    val label = stringResource(when (state.primary) {
        ComposerPrimaryAction.SEND_DICTATION -> R.string.dictation_send_now
        ComposerPrimaryAction.REVIEW_COMMAND -> R.string.chat_review_command_desc
        ComposerPrimaryAction.SEND_NOW -> R.string.queue_send_now
        ComposerPrimaryAction.STOP -> R.string.action_stop_full
        ComposerPrimaryAction.SEND -> R.string.action_send
    })
    // Width matches the hands-free button below; no changing action count can shift this slot.
    val firstLineShift = with(LocalDensity.current) { (13.dp + 22.sp.toDp() / 2 - 24.dp).coerceAtLeast(0.dp) }
    Box(Modifier.width(52.dp).padding(top = firstLineShift).height(48.dp), contentAlignment = Alignment.Center) {
        if (stop) {
            // Compact visible Stop; keep the full touch target and the shared action alignment.
            IconButton(onClick = onStop, enabled = state.enabled, modifier = Modifier.size(48.dp)) {
                Box(Modifier.size(36.dp).background(ForgeColors.DangerRed.copy(alpha = .16f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    Icon(FmIcons.Stop, contentDescription = label, tint = ForgeColors.DangerRed,
                        modifier = Modifier.size(18.dp))
                }
            }
        } else ForgeIconButton(FmIcons.ArrowUp, label,
            onClick = when (state.primary) {
                ComposerPrimaryAction.STOP -> onStop
                ComposerPrimaryAction.SEND_NOW -> onNow
                else -> onSend
            }, enabled = state.enabled, active = state.enabled,
            activeColor = if (stop) ForgeColors.DangerRed else ForgeColors.AccentText,
            size = 48.dp, iconSize = 21.dp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatComposerSecondaryActions(command: Boolean, running: Boolean, hasDraft: Boolean, dictating: Boolean,
    onAfter: () -> Unit, onStop: () -> Unit) {
    val state = composerActions(command, running, hasDraft, dictating)
    if (!state.showAfter && !state.showStop) return
    FlowRow(Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state.showAfter) ForgeActionPill(text = stringResource(R.string.queue_send_after),
            icon = FmIcons.Clock, onClick = onAfter, fontSize = ForgeType.Caption,
            minHeight = 40.dp, horizontalPadding = 10.dp)
        if (state.showStop) ForgeActionPill(text = stringResource(R.string.action_stop_full),
            icon = FmIcons.Stop, onClick = onStop, accentColor = ForgeColors.DangerRed,
            contentColor = ForgeColors.DangerRed, fontSize = ForgeType.Caption,
            minHeight = 40.dp, horizontalPadding = 10.dp)
    }
}
