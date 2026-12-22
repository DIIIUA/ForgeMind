package com.forgemind.app.voice

import java.util.UUID

enum class SpeechPlaybackPhase { PREPARING, REQUESTING, RECEIVING, BUFFERING, PLAYING, PAUSED, FINISHED, CANCELLED, FAILED }
data class SpeechPlaybackEvent(val operationId: String, val chunk: Int, val event: String, val elapsedMs: Long,
    val chars: Int, val bytes: Long = 0, val bufferedBytes: Int = 0)

/** Numeric metadata only. No model names, text, endpoints, headers, settings or exception messages. */
class SpeechPlaybackTrace(private val emit: (SpeechPlaybackEvent) -> Unit = {},
    private val clockNanos: () -> Long = System::nanoTime) {
    val operationId: String = UUID.randomUUID().toString()
    private val start = clockNanos()
    private val events = setOf("request_start", "first_byte", "audio_ready", "player_playing", "buffering",
        "pause", "resume", "request_end", "playback_end", "audio_playout_start", "audio_underrun", "cancelled", "failed")
    fun event(chunk: Int, name: String, chars: Int = 0, bytes: Long = 0, bufferedBytes: Int = 0) {
        require(name in events && chunk >= 0 && chars >= 0 && bytes >= 0 && bufferedBytes >= 0)
        emit(SpeechPlaybackEvent(operationId, chunk, name, (clockNanos() - start).coerceAtLeast(0) / 1_000_000,
            chars, bytes, bufferedBytes))
    }
}
