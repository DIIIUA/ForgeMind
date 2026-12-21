package com.forgemind.app.data.model

import kotlinx.serialization.Serializable

/** Public preferences only. Token estimates are budgets, never a claim to extend a model's window. */
@Serializable
data class RealtimeContextSettings(
    val includeHistory: Boolean = true,
    val startupTokenBudget: Int = 0,
    val autoManage: Boolean = true,
    val triggerTokens: Int = 0,
    val targetTokens: Int = 0
) {
    fun validate(protocol: RealtimeVoiceProtocol) {
        require(startupTokenBudget >= 0 && triggerTokens >= 0 && targetTokens >= 0) { "voice_context_invalid" }
        if(protocol == RealtimeVoiceProtocol.GEMINI_LIVE) {
            require(triggerTokens == 0 || triggerTokens in 5000..128000) { "voice_context_invalid" }
            require(targetTokens <= 128000) { "voice_context_invalid" }
        }
        require(targetTokens == 0 || triggerTokens > targetTokens) { "voice_context_invalid" }
    }
    fun startupBudget(protocol: RealtimeVoiceProtocol): Int = if(startupTokenBudget > 0) startupTokenBudget
        else if(protocol == RealtimeVoiceProtocol.GEMINI_LIVE) 128000 else 32768
}
