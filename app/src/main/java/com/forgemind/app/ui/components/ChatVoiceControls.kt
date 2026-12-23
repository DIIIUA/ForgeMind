package com.forgemind.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import com.forgemind.app.R
import com.forgemind.app.data.model.DictationMode
import com.forgemind.app.ui.theme.*

@Composable
fun DictationModeSelector(selected: DictationMode, onSelect: (DictationMode) -> Unit,
    autoSend: (DictationMode) -> Boolean, onAutoSend: (DictationMode, Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DictationMode.entries.forEach { mode ->
            val chosen = selected == mode
            val title = stringResource(if (mode == DictationMode.HOLD_TO_RECORD) R.string.dictation_mode_hold else R.string.dictation_mode_tap)
            Surface(shape = ForgeRadius.ShapeM, color = ForgeColors.SurfaceElevated,
                border = BorderStroke(1.dp, if (selected == mode) ForgeColors.AccentText else ForgeColors.BorderSubtle),
                modifier = Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { onSelect(mode) }
                    .semantics { this.selected = chosen }) {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = chosen, onClick = null)
                        Column(Modifier.weight(1f).padding(start = 8.dp)) {
                            Text(title, color = ForgeColors.TextPrimary, fontSize = ForgeType.Meta)
                            Text(stringResource(if (mode == DictationMode.HOLD_TO_RECORD) R.string.dictation_mode_hold_desc else R.string.dictation_mode_tap_desc),
                                color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.dictation_auto_send), modifier = Modifier.weight(1f),
                            fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                        Switch(checked = autoSend(mode), onCheckedChange = { onAutoSend(mode, it) })
                    }
                }
            }
        }
    }
}

@Composable
fun ChatDictationMic(mode: DictationMode, chatId: String?, recording: Boolean, enabled: Boolean,
    onToggle: () -> Unit, onStartHold: () -> String?, onFinishHold: (String) -> Unit, onCancelHold: (String) -> Unit) {
    val label = stringResource(if (recording) R.string.action_stop else if (mode == DictationMode.HOLD_TO_RECORD) R.string.dictation_mode_hold else R.string.chat_voice_input_desc)
    if (mode == DictationMode.TAP_TO_RECORD) {
        ForgeIconButton(icon = if (recording) FmIcons.Stop else FmIcons.Mic, contentDescription = label,
            onClick = onToggle, enabled = enabled, active = recording, activeColor = ForgeColors.DangerRed,
            size = 48.dp, iconSize = 21.dp)
    } else {
        val start by rememberUpdatedState(onStartHold)
        val finish by rememberUpdatedState(onFinishHold)
        val cancel by rememberUpdatedState(onCancelHold)
        Surface(shape = CircleShape, color = if (recording) ForgeColors.DangerRed.copy(alpha = .14f) else ForgeColors.SurfaceDark,
            modifier = Modifier.size(48.dp).clip(CircleShape)
                .semantics {
                    role = Role.Button; contentDescription = label
                    if (!enabled) disabled()
                    else onClick(label = label) { onToggle(); true } // TalkBack supports a latched start/finish action.
                }
                .onKeyEvent { event ->
                    if (enabled && event.type == KeyEventType.KeyUp && event.key in listOf(Key.Enter, Key.NumPadEnter, Key.Spacebar)) { onToggle(); true } else false
                }.focusable(enabled)
                .pointerInput(enabled, mode, chatId) {
                    if (enabled) detectTapGestures(onPress = {
                        val id = start()
                        var ended = false
                        try {
                            val released = tryAwaitRelease()
                            ended = true
                            if (id != null) { if (released) finish(id) else cancel(id) }
                        } finally { if (!ended && id != null) cancel(id) }
                    })
                }) {
            Box(contentAlignment = Alignment.Center) {
                Icon(if (recording) FmIcons.Stop else FmIcons.Mic, contentDescription = null,
                    tint = if (!enabled) ForgeColors.TextDisabled else if (recording) ForgeColors.DangerRed else ForgeColors.TextPrimary,
                    modifier = Modifier.size(21.dp))
            }
        }
    }
}

@Composable
fun ChatHandsFreeButton(active: Boolean, onStart: () -> Unit, onStop: () -> Unit, enabled: Boolean) {
    val label = stringResource(R.string.voice_handsfree_btn)
    Surface(shape = ForgeRadius.ShapeM, color = if (active) ForgeColors.AccentEmerald.copy(alpha = .14f) else ForgeColors.SurfaceDark,
        modifier = Modifier.width(52.dp).height(48.dp).clip(ForgeRadius.ShapeM)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = if (active) onStop else onStart)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(Icons.Rounded.GraphicEq, contentDescription = label, modifier = Modifier.size(21.dp),
                tint = if (!enabled) ForgeColors.TextDisabled else if (active) ForgeColors.AccentEmerald else ForgeColors.TextPrimary)
            Text(label, fontSize = ForgeType.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (enabled) ForgeColors.TextSecondary else ForgeColors.TextDisabled)
        }
    }
}
