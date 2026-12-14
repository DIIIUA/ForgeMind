package com.forgemind.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.ui.MainViewModel.HandsFreeVoicePhase
import com.forgemind.app.ui.MainViewModel.HandsFreeVoiceState
import com.forgemind.app.ui.theme.*

/** Part of the chat layout: it owns no window, microphone, or lifecycle cleanup. */
@Composable
fun HandsFreeVoiceBar(
    state: HandsFreeVoiceState,
    amplitude: Float,
    onAction: () -> Unit,
    onPause: () -> Unit,
    onEnd: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val realtime = state.voiceModel.isNotBlank()
    val paused = state.phase == HandsFreeVoicePhase.PAUSED
    val accent by animateColorAsState(when (state.phase) {
        HandsFreeVoicePhase.LISTENING -> ForgeColors.AccentEmerald
        HandsFreeVoicePhase.CONNECTING, HandsFreeVoicePhase.TRANSCRIBING -> ForgeColors.AccentCyan
        HandsFreeVoicePhase.THINKING -> ForgeColors.AccentAmber
        HandsFreeVoicePhase.SPEAKING -> ForgeColors.AccentBlue
        else -> ForgeColors.TextSecondary
    }, label = "handsfree_phase")
    val pulse by animateFloatAsState(
        if (state.phase == HandsFreeVoicePhase.LISTENING) 1f + amplitude.coerceIn(0f, 1f) * .12f else 1f,
        label = "handsfree_mic"
    )
    val phase = stringResource(when (state.phase) {
        HandsFreeVoicePhase.CONNECTING -> R.string.voice_connecting
        HandsFreeVoicePhase.LISTENING -> R.string.voice_handsfree_listening
        HandsFreeVoicePhase.TRANSCRIBING -> R.string.voice_handsfree_transcribing
        HandsFreeVoicePhase.THINKING -> R.string.voice_handsfree_thinking
        HandsFreeVoicePhase.SPEAKING -> R.string.voice_handsfree_speaking
        HandsFreeVoicePhase.PAUSED -> R.string.voice_handsfree_paused
        else -> R.string.voice_handsfree_title
    })
    val action = stringResource(if (realtime) when (state.phase) {
        HandsFreeVoicePhase.SPEAKING -> R.string.voice_handsfree_tap_interrupt
        HandsFreeVoicePhase.PAUSED -> R.string.voice_handsfree_resume
        else -> R.string.voice_handsfree_pause
    } else when (state.phase) {
        HandsFreeVoicePhase.LISTENING -> R.string.voice_handsfree_tap_send
        HandsFreeVoicePhase.PAUSED -> R.string.voice_handsfree_resume
        else -> R.string.voice_handsfree_tap_interrupt
    })
    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(1.dp, Brush.horizontalGradient(listOf(accent.copy(alpha = .7f), ForgeColors.BorderSubtle))),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    Modifier.size(44.dp).scale(pulse).clip(CircleShape).background(accent.copy(alpha = .14f))
                        .clickable(enabled = state.phase !in setOf(HandsFreeVoicePhase.TRANSCRIBING, HandsFreeVoicePhase.CONNECTING), role = Role.Button,
                            onClickLabel = action, onClick = onAction),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(if (state.phase == HandsFreeVoicePhase.SPEAKING) FmIcons.Speaker else FmIcons.Mic,
                        contentDescription = action, tint = ForgeColors.AccentText, modifier = Modifier.size(22.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.voice_handsfree_title), color = ForgeColors.TextPrimary,
                        fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Text(if (state.voiceModel.isNotBlank()) "$phase · ${state.voiceModel}" else phase, color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                ForgeIconButton(icon = FmIcons.Settings,
                    contentDescription = stringResource(R.string.voice_connection_details), onClick = onSettings, size = 36.dp, iconSize = 18.dp)
                if (!realtime) ForgeIconButton(icon = if (paused) FmIcons.Play else FmIcons.Pause,
                    contentDescription = stringResource(if (paused) R.string.voice_handsfree_resume else R.string.voice_handsfree_pause),
                    onClick = onPause, active = paused, size = 40.dp, iconSize = 19.dp)
                ForgeIconButton(icon = FmIcons.Close,
                    contentDescription = stringResource(R.string.voice_handsfree_end),
                    onClick = onEnd, size = 40.dp, iconSize = 19.dp)
            }
            state.error?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = ForgeColors.DangerRed, fontSize = ForgeType.Caption,
                    modifier = Modifier.padding(start = 4.dp, bottom = 4.dp), maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
