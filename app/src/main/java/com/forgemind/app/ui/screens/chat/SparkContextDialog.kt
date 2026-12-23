package com.forgemind.app.ui.screens.chat

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import com.forgemind.app.R
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.model.*
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.*
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.voice.realtime.RealtimeCallState
import com.forgemind.app.voice.realtime.SparkUsage
import com.forgemind.app.voice.realtime.SparkUsageSource

@Composable
internal fun SparkContextDialog(vm: MainViewModel, chat: ChatSessionEntity, voice: VoiceSettings,
    live: RealtimeCallState?, usage: SparkUsage, onDismiss: () -> Unit) {
    val profile=SparkChatConfig.decode(chat.sparkConfigJson).resolve(voice,chat.modelId)?.effectiveRealtimeProfile()
    var draft by remember(chat.id,chat.sparkConfigJson) {mutableStateOf(profile?.context ?: RealtimeContextSettings())}
    CompactFeatureDialog(stringResource(R.string.live_context_title),onDismiss) {
        val measured = live?.takeIf { it.sessionId == chat.id && it.ownDialogue &&
            (chat.modelId.isBlank() || it.model == chat.modelId) && it.promptUnconfirmed }?.lastPromptTokens
        val usageText = if (measured != null) stringResource(R.string.live_context_usage_actual,measured)
        else when(usage.source) {
            SparkUsageSource.WAITING -> stringResource(R.string.live_context_waiting)
            SparkUsageSource.PREVIOUS -> stringResource(R.string.live_context_previous,usage.tokens)
            SparkUsageSource.SAVED -> stringResource(R.string.live_context_saved_usage,usage.tokens)
            SparkUsageSource.ESTIMATE -> stringResource(R.string.live_context_usage_estimate,usage.tokens)
            SparkUsageSource.PROVIDER -> stringResource(R.string.live_context_usage_actual,usage.tokens)
        }
        Text(usageText,color=ForgeColors.TextPrimary)
        if (measured != null) Text(
            if (usage.source == SparkUsageSource.WAITING) stringResource(R.string.live_context_waiting)
            else stringResource(R.string.live_context_ring_reference,usage.tokens),
            style=MaterialTheme.typography.bodySmall,color=ForgeColors.TextSecondary)
        if(live!=null && !live.connecting) Text(stringResource(R.string.live_context_history_stats,live.contextMessages,live.contextOmitted),
            style=MaterialTheme.typography.bodySmall,color=ForgeColors.TextSecondary)
        Text(stringResource(R.string.live_context_safe),style=MaterialTheme.typography.bodySmall,color=ForgeColors.TextSecondary)
        if(profile!=null) RealtimeContextEditor(draft,profile) {draft=it}
        Text(stringResource(R.string.live_context_apply_hint),style=MaterialTheme.typography.bodySmall,color=ForgeColors.TextSecondary)
        val valid=profile!=null && runCatching {draft.validate(profile.protocol)}.isSuccess
        Button(onClick={vm.saveSparkContext(chat.id,draft,reload=true);onDismiss()},
            enabled=valid && live?.working!=true && live?.speaking!=true && live?.connecting!=true) {
            Text(stringResource(R.string.live_context_reload))
        }
        TextButton(onClick={vm.saveSparkContext(chat.id,draft);onDismiss()},enabled=valid) {
            Text(stringResource(R.string.live_context_save))
        }
    }
}
