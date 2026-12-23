package com.forgemind.app.voice.realtime

/** Typed human turns are persisted at submission. A text-only Live socket cannot
 * supply new microphone speech; only its assistant captions belong in history. */
object VoiceTranscriptProvenance {
    fun acceptsProvider(event: VoiceEvent.Transcript, microphoneEnabled: Boolean): Boolean =
        !event.user || microphoneEnabled
}
