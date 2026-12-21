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

@Composable
internal fun SparkContextDialog(vm: MainViewModel, chat: ChatSessionEntity, voice: VoiceSettings,
    live: RealtimeCallState?, onDismiss: () -> Unit) {
    val profile=SparkChatConfig.decode(chat.sparkConfigJson).resolve(voice,chat.modelId)?.effectiveRealtimeProfile()
    var draft by remember(chat.id,chat.sparkConfigJson) {mutableStateOf(profile?.context ?: RealtimeContextSettings())}
    CompactFeatureDialog(stringResource(R.string.live_context_title),onDismiss) {
        Text(stringResource(if(live?.contextEstimated==false) R.string.live_context_usage_actual else R.string.live_context_usage_estimate,
            live?.contextTokens ?: chat.estimatedContextTokens),color=ForgeColors.TextPrimary)
        if(live!=null) Text(stringResource(R.string.live_context_history_stats,live.contextMessages,live.contextOmitted),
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
