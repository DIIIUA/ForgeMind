package com.forgemind.app.voice

import java.util.concurrent.atomic.AtomicLong

enum class DictationChatKind { CHAT, SPARK, UNKNOWN }
enum class DictationTraceStage { AUDIO_READY, RESULT, FAILED }
enum class DictationTraceFailure { NO_SPEECH, OTHER }
/** No strings, chat IDs, speech, paths, endpoints or exception messages. */
data class DictationTraceEvent(val operation: Long, val kind: DictationChatKind,
    val stage: DictationTraceStage, val elapsedMs: Long, val bytes: Long = 0,
    val silent: Boolean = false, val chars: Int = 0, val failure: DictationTraceFailure? = null)
class DictationTrace(private val kind: DictationChatKind, private val emit: (DictationTraceEvent) -> Unit = {},
    private val clockNanos: () -> Long = System::nanoTime) {
    private val operation = ids.incrementAndGet()
    private val started = clockNanos()
    fun event(stage: DictationTraceStage, bytes: Long = 0, silent: Boolean = false, chars: Int = 0,
        failure: DictationTraceFailure? = null) {
        emit(DictationTraceEvent(operation, kind, stage, (clockNanos()-started).coerceAtLeast(0)/1_000_000,
            bytes.coerceAtLeast(0), silent, chars.coerceAtLeast(0), failure))
    }
    companion object {
        private val ids = AtomicLong()
        fun android(kind: DictationChatKind) = DictationTrace(kind, { android.util.Log.i("ForgeDictation", it.toString()) })
    }
}
