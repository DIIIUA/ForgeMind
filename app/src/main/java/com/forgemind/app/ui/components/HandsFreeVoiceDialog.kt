package com.forgemind.app.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.forgemind.app.R
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.MainViewModel.HandsFreeVoicePhase
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeSpace
import com.forgemind.app.ui.theme.ForgeType

@Composable
fun HandsFreeVoiceDialog(
    vm: MainViewModel,
    onDismiss: () -> Unit
) {
    val state by vm.handsFreeState.collectAsState()
    val amp by vm.voiceAmplitude.collectAsState()
    val voiceCfg by vm.voiceSettings.collectAsState()
    val session by vm.currentSession.collectAsState()

    DisposableEffect(Unit) {
        onDispose {
            if (vm.handsFreeState.value.active) {
                vm.stopHandsFreeVoice()
            }
        }
    }

    val accent = when (state.phase) {
        HandsFreeVoicePhase.LISTENING -> ForgeColors.AccentEmerald
        HandsFreeVoicePhase.TRANSCRIBING -> ForgeColors.AccentCyan
        HandsFreeVoicePhase.THINKING -> ForgeColors.AccentAmber
        HandsFreeVoicePhase.SPEAKING -> ForgeColors.AccentBlue
        HandsFreeVoicePhase.PAUSED, HandsFreeVoicePhase.IDLE -> ForgeColors.TextSecondary
    }

    val phaseTitle = when (state.phase) {
        HandsFreeVoicePhase.LISTENING -> stringResource(R.string.voice_handsfree_listening)
        HandsFreeVoicePhase.TRANSCRIBING -> stringResource(R.string.voice_handsfree_transcribing)
        HandsFreeVoicePhase.THINKING -> stringResource(R.string.voice_handsfree_thinking)
        HandsFreeVoicePhase.SPEAKING -> stringResource(R.string.voice_handsfree_speaking)
        HandsFreeVoicePhase.PAUSED -> stringResource(R.string.voice_handsfree_paused)
        HandsFreeVoicePhase.IDLE -> stringResource(R.string.voice_handsfree_title)
    }

    val orbHint = when (state.phase) {
        HandsFreeVoicePhase.LISTENING -> stringResource(R.string.voice_handsfree_tap_send)
        HandsFreeVoicePhase.SPEAKING -> stringResource(R.string.voice_handsfree_tap_interrupt)
        HandsFreeVoicePhase.PAUSED -> stringResource(R.string.voice_handsfree_resume)
        else -> ""
    }

    val infiniteTransition = rememberInfiniteTransition(label = "handsfree_pulse")
    val breathScale by infiniteTransition.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breath"
    )
    val smoothAmp by animateFloatAsState(
        targetValue = if (state.phase == HandsFreeVoicePhase.LISTENING) amp.coerceIn(0f, 1f) else 0f,
        animationSpec = tween(durationMillis = 90),
        label = "amp"
    )
    val outerScale = when (state.phase) {
        HandsFreeVoicePhase.LISTENING -> 1.0f + smoothAmp * 0.38f
        HandsFreeVoicePhase.THINKING, HandsFreeVoicePhase.SPEAKING, HandsFreeVoicePhase.TRANSCRIBING -> breathScale
        else -> 0.95f
    }

    Dialog(
        onDismissRequest = {
            vm.stopHandsFreeVoice()
            onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        RestoreDialogDensity {
            Surface(
                color = ForgeColors.BgDeep,
                modifier = Modifier.fillMaxSize()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Header bar
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.voice_handsfree_title),
                                fontSize = ForgeType.Title,
                                fontWeight = FontWeight.Bold,
                                color = ForgeColors.TextPrimary
                            )
                            val subtitle = buildString {
                                append(session?.modelId?.ifBlank { null } ?: session?.providerId.orEmpty())
                                append(" · ")
                                append(voiceCfg.sttProvider.name.lowercase().replace('_', ' '))
                                append(" → ")
                                append(voiceCfg.ttsProvider.name.lowercase().replace('_', ' '))
                            }
                            Text(
                                text = subtitle,
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        ForgeIconButton(
                            icon = FmIcons.Close,
                            contentDescription = stringResource(R.string.action_close),
                            onClick = {
                                vm.stopHandsFreeVoice()
                                onDismiss()
                            },
                            size = 40.dp
                        )
                    }

                    Spacer(Modifier.weight(1f))

                    // Pulsing Voice Orb
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(210.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(176.dp)
                                .scale(outerScale)
                                .clip(CircleShape)
                                .background(
                                    Brush.radialGradient(
                                        colors = listOf(
                                            accent.copy(alpha = 0.34f),
                                            accent.copy(alpha = 0.06f),
                                            Color.Transparent
                                        )
                                    )
                                )
                        )
                        Surface(
                            color = accent.copy(alpha = 0.22f),
                            shape = CircleShape,
                            border = BorderStroke(2.dp, accent.copy(alpha = 0.85f)),
                            modifier = Modifier
                                .size(128.dp)
                                .clip(CircleShape)
                                .clickable { vm.onHandsFreeOrbTap() }
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                val orbIcon = when (state.phase) {
                                    HandsFreeVoicePhase.SPEAKING -> FmIcons.Speaker
                                    HandsFreeVoicePhase.PAUSED -> FmIcons.Pause
                                    HandsFreeVoicePhase.THINKING -> FmIcons.AiSpark
                                    else -> FmIcons.Mic
                                }
                                Icon(
                                    imageVector = orbIcon,
                                    contentDescription = phaseTitle,
                                    tint = accent,
                                    modifier = Modifier.size(44.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = phaseTitle,
                        fontSize = ForgeType.Display,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        textAlign = TextAlign.Center
                    )
                    if (orbHint.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = orbHint,
                            fontSize = ForgeType.Meta,
                            color = ForgeColors.TextSecondary,
                            textAlign = TextAlign.Center
                        )
                    }

                    state.error?.takeIf { it.isNotBlank() }?.let { err ->
                        Spacer(Modifier.height(10.dp))
                        Surface(
                            color = ForgeColors.DangerRed.copy(alpha = 0.14f),
                            shape = ForgeRadius.ShapeS,
                            border = BorderStroke(1.dp, ForgeColors.DangerRed.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = err,
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.DangerRed,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }

                    Spacer(Modifier.height(18.dp))

                    // Live transcript & reply preview
                    if (state.lastUserTranscript.isNotBlank() || state.lastAssistantSnippet.isNotBlank()) {
                        Surface(
                            color = ForgeColors.SurfaceCard,
                            shape = ForgeRadius.ShapeM,
                            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 180.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .verticalScroll(rememberScrollState())
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (state.lastUserTranscript.isNotBlank()) {
                                    Text(
                                        text = state.lastUserTranscript,
                                        fontSize = ForgeType.Body,
                                        color = ForgeColors.TextPrimary,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (state.lastAssistantSnippet.isNotBlank()) {
                                    Text(
                                        text = state.lastAssistantSnippet,
                                        fontSize = ForgeType.Meta,
                                        color = ForgeColors.TextSecondary,
                                        maxLines = 5,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.weight(1f))

                    // Bottom controls: Pause/Resume & End
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val isPaused = state.phase == HandsFreeVoicePhase.PAUSED
                        OutlinedButton(
                            onClick = { vm.toggleHandsFreePause() },
                            modifier = Modifier.weight(1f).height(48.dp)
                        ) {
                            Icon(
                                imageVector = if (isPaused) FmIcons.Play else FmIcons.Pause,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(ForgeSpace.XS))
                            Text(
                                text = stringResource(if (isPaused) R.string.voice_handsfree_resume else R.string.voice_handsfree_pause),
                                fontSize = ForgeType.Body
                            )
                        }
                        Button(
                            onClick = {
                                vm.stopHandsFreeVoice()
                                onDismiss()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.DangerRed),
                            modifier = Modifier.weight(1f).height(48.dp)
                        ) {
                            Icon(
                                imageVector = FmIcons.Stop,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(ForgeSpace.XS))
                            Text(
                                text = stringResource(R.string.voice_handsfree_end),
                                fontSize = ForgeType.Body
                            )
                        }
                    }
                }
            }
        }
    }
}
