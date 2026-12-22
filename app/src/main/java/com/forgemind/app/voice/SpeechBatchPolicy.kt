package com.forgemind.app.voice

import com.forgemind.app.data.model.TtsProviderType

/** Request limits, never an artificial short introduction. Zero configured limit means no app split.
 * Live text is drained immediately; a partial-word idle flush remains independent of request size. */
data class SpeechBatchPolicy(
    val firstChars: Int,
    val nextChars: Int,
    val partialMinChars: Int = 16,
    val partialWaitMs: Long = 250L,
    val followupWaitMs: Long = 0L
) {
    fun limit(first: Boolean): Int = if (first) firstChars else nextChars
    fun coalesceWaitMs(first: Boolean, playbackStarted: Boolean): Long =
        if (first || !playbackStarted) 0L else followupWaitMs

    companion object {
        fun forSettings(settings: com.forgemind.app.data.model.VoiceSettings): SpeechBatchPolicy {
            val configured = settings.ttsHttp.maxInputChars
            require(configured >= 0) { "Speech input limit must be zero or positive" }
            var limit = if (configured == 0) Int.MAX_VALUE else configured
            if(settings.ttsProvider in setOf(TtsProviderType.CUSTOM_HTTP,TtsProviderType.OPENAI_TTS)) {
                val endpoint=SpeechHttpRequest.endpoint(settings,com.forgemind.app.data.model.SpeechEndpointRole.TTS)
                limit = minOf(limit, serviceLimit(endpoint))
            }
            limit = minOf(limit, forProvider(settings.ttsProvider).nextChars)
            return SpeechBatchPolicy(limit, limit)
        }
        // These are service limits, not an arbitrary introduction size. Compatible/custom hosts
        // retain their own limit; a protocol name alone must not impose another vendor's cap.
        private fun serviceLimit(endpoint: SpeechHttpEndpoint): Int {
            if(SpeechHttpCatalog.isGroq(endpoint) && endpoint.model.startsWith("canopylabs/orpheus")) return 200
            val host = runCatching {SpeechHttpRequest.validateAddress(endpoint.url).host}.getOrNull()
            if(host == "api.openai.com" && endpoint.options.protocol == com.forgemind.app.data.model.SpeechHttpProtocol.OPENAI) return 4096
            if(host == "api.elevenlabs.io" && endpoint.options.protocol == com.forgemind.app.data.model.SpeechHttpProtocol.ELEVENLABS) return when(endpoint.model) {
                "eleven_v4", "eleven_v4_turbo" -> 100000
                "eleven_v3" -> 5000
                "eleven_multilingual_v2" -> 10000
                "eleven_flash_v2_5", "eleven_turbo_v2_5" -> 40000
                "eleven_flash_v2", "eleven_turbo_v2" -> 30000
                else -> Int.MAX_VALUE
            }
            return Int.MAX_VALUE
        }
        fun forProvider(provider: TtsProviderType): SpeechBatchPolicy = when (provider) {
            // Exact escaped SSML/frame size is checked at the Edge request boundary.
            TtsProviderType.MICROSOFT_EDGE -> SpeechBatchPolicy(Int.MAX_VALUE, Int.MAX_VALUE)
            TtsProviderType.XTTS_V2, TtsProviderType.XTTS_EXTERNAL,
            TtsProviderType.OPENAI_TTS, TtsProviderType.CUSTOM_HTTP -> SpeechBatchPolicy(Int.MAX_VALUE, Int.MAX_VALUE)
            TtsProviderType.ANDROID_TTS -> SpeechBatchPolicy(4000, 4000)
        }
    }
}
