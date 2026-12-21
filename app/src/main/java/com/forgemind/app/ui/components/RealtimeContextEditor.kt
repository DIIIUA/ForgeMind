package com.forgemind.app.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.model.*
import com.forgemind.app.ui.theme.ForgeColors

@Composable
internal fun RealtimeContextEditor(value: RealtimeContextSettings, profile: RealtimeVoiceProfile,
    onChange: (RealtimeContextSettings) -> Unit) {
    val native=profile.protocol==RealtimeVoiceProtocol.GEMINI_LIVE || profile.protocol==RealtimeVoiceProtocol.OPENAI_REALTIME ||
        profile.protocol==RealtimeVoiceProtocol.AZURE_REALTIME && !profile.endpoint.contains("/openai/realtime")
    Row {
        Text(stringResource(R.string.live_context_history),Modifier.weight(1f),color=ForgeColors.TextPrimary)
        Switch(value.includeHistory,{onChange(value.copy(includeHistory=it))})
    }
    ContextNumber(stringResource(R.string.live_context_budget),value.startupTokenBudget) {onChange(value.copy(startupTokenBudget=it))}
    Text(stringResource(R.string.live_context_budget_hint),style=MaterialTheme.typography.bodySmall,color=ForgeColors.TextSecondary)
    if(profile.protocol==RealtimeVoiceProtocol.GEMINI_LIVE) TextButton(onClick={onChange(value.copy(
        includeHistory=true,startupTokenBudget=128000,autoManage=true,triggerTokens=120000,targetTokens=96000))}) {
        Text(stringResource(R.string.live_context_expanded))
    }
    if(native) {
        Row {
            Text(stringResource(R.string.live_context_auto),Modifier.weight(1f),color=ForgeColors.TextPrimary)
            Switch(value.autoManage,{onChange(value.copy(autoManage=it))})
        }
        Text(stringResource(R.string.live_context_auto_hint),style=MaterialTheme.typography.bodySmall,color=ForgeColors.TextSecondary)
        if(value.autoManage) SettingsDisclosure(stringResource(R.string.live_context_thresholds)) {
            ContextNumber(stringResource(R.string.live_context_trigger),value.triggerTokens) {onChange(value.copy(triggerTokens=it))}
            ContextNumber(stringResource(R.string.live_context_target),value.targetTokens) {onChange(value.copy(targetTokens=it))}
            Text(stringResource(R.string.live_context_threshold_hint),style=MaterialTheme.typography.bodySmall,color=ForgeColors.TextSecondary)
        }
    } else Text(stringResource(R.string.live_context_provider_managed),style=MaterialTheme.typography.bodySmall,color=ForgeColors.TextSecondary)
    if(runCatching {value.validate(profile.protocol)}.isFailure)
        Text(stringResource(R.string.live_context_invalid),color=ForgeColors.DangerRed,style=MaterialTheme.typography.bodySmall)
}

@Composable
private fun ContextNumber(label: String, value: Int, onChange: (Int) -> Unit) {
    OutlinedTextField(if(value==0) "" else value.toString(),{text ->
        if(text.isEmpty()) onChange(0) else if(text.all(Char::isDigit)) text.toIntOrNull()?.let(onChange)
    },label={Text(label)},placeholder={Text(stringResource(R.string.live_context_auto_value))},singleLine=true,modifier=Modifier.fillMaxWidth())
}
