package com.forgemind.app.voice

import kotlinx.coroutines.withTimeoutOrNull

/** Watchdog for user-controlled dictation, independent of Android's utterance endpointing. */
internal class AndroidSpeechProgress(private val now: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private var lastActivity = now()
    private var finalDeadline: Long? = null
    private var partial = ""
    private val segments = mutableListOf<String>()

    @Synchronized fun activity() {
        if (finalDeadline == null) lastActivity = now()
    }
    @Synchronized fun rms(value: Float) {
        // This is a service-progress watchdog, not another volume-based VAD. Quiet speech counts too.
        if (value.isFinite()) activity()
    }
    @Synchronized fun partial(text: String?) {
        text?.trim()?.takeIf { it.isNotEmpty() }?.let { partial = it; activity() }
    }
    @Synchronized fun segment(text: String?) {
        // Equal consecutive phrases are legitimate speech, not duplicate callbacks to discard.
        (text?.trim()?.takeIf(String::isNotEmpty) ?: partial).takeIf(String::isNotEmpty)?.let(segments::add)
        partial = ""
        activity()
    }
    @Synchronized fun awaitFinal(userStopped: Boolean = false): Boolean {
        val first = finalDeadline == null
        val deadline = now() + if (userStopped) 5_000L else 25_000L
        finalDeadline = finalDeadline?.coerceAtMost(deadline) ?: deadline
        return first
    }
    @Synchronized fun remainingMs(): Long =
        ((finalDeadline ?: (lastActivity + 25_000L)) - now()).coerceAtLeast(0L)

    /** Partial callbacks are snapshots, not deltas; an empty final cannot erase the latest text. */
    @Synchronized fun result(finalText: String?): String {
        val prefix = segments.joinToString(" ")
        val final = finalText?.trim()?.takeIf(String::isNotEmpty)
        val tail = final ?: partial
        if (prefix.isEmpty()) return tail
        if (tail.isEmpty()) return prefix
        // Some recognizers return a full final snapshot despite segment callbacks.
        if (final != null && (final == prefix || final.startsWith("$prefix "))) return final
        return "$prefix $tail"
    }
}

internal object AndroidDictationRetry {
    /** Slow only rapid empty/error loops; normal completed utterances retain the short restart. */
    fun delayMs(emptyStreak: Int, attemptMs: Long): Long =
        if (emptyStreak <= 0 || attemptMs >= 2_000L) 100L
        else (400L shl (emptyStreak - 1).coerceIn(0, 3)).coerceAtMost(2_000L)

    suspend fun awaitRestart(ticket: DictationTicket, emptyStreak: Int, attemptMs: Long): Boolean {
        withTimeoutOrNull(delayMs(emptyStreak, attemptMs)) { ticket.awaitStop() }
        return !ticket.stopRequested
    }
}
