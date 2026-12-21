package com.forgemind.app.voice

import com.forgemind.app.data.model.TtsProviderType

/** Application request budgets, not provider context limits. A short first phrase starts playback;
 * follow-up phrases grow only when text is already available. No timer may hold the first phrase. */
data class SpeechBatchPolicy(
    val firstChars: Int,
    val nextChars: Int,
    val partialMinChars: Int = 16,
    val partialWaitMs: Long = 250L,
    val followupWaitMs: Long = 120L
) {
    fun limit(first: Boolean): Int = if (first) firstChars else nextChars
    fun coalesceWaitMs(first: Boolean, playbackStarted: Boolean): Long =
        if (first || !playbackStarted) 0L else followupWaitMs

    companion object {
        fun forSettings(settings: com.forgemind.app.data.model.VoiceSettings): SpeechBatchPolicy {
            if(settings.ttsProvider in setOf(TtsProviderType.CUSTOM_HTTP,TtsProviderType.OPENAI_TTS)) {
                val endpoint=SpeechHttpRequest.endpoint(settings,com.forgemind.app.data.model.SpeechEndpointRole.TTS)
                if(SpeechHttpCatalog.isGroq(endpoint) && endpoint.model.startsWith("canopylabs/orpheus")) return SpeechBatchPolicy(96,200)
            }
            return forProvider(settings.ttsProvider)
        }
        fun forProvider(provider: TtsProviderType): SpeechBatchPolicy = when (provider) {
            TtsProviderType.MICROSOFT_EDGE -> SpeechBatchPolicy(96, 480)
            TtsProviderType.XTTS_V2, TtsProviderType.XTTS_EXTERNAL -> SpeechBatchPolicy(96, 220)
            TtsProviderType.OPENAI_TTS, TtsProviderType.CUSTOM_HTTP -> SpeechBatchPolicy(128, 1200)
            TtsProviderType.ANDROID_TTS -> SpeechBatchPolicy(128, 1000)
        }
    }
}
