package com.forgemind.app.voice.realtime

/** Watches for a missing response start, never for slow reasoning or a running tool.
 * It sends only a bounded application nudge; it never replays a human turn or a tool. */
internal class VoiceResponseRecovery(private val graceMs: Long = 20_000, private val maxAttempts: Int = 2) {
    enum class Action { NONE, NUDGE, EXHAUSTED }
    private var expectedAt: Long? = null
    private var attempts = 0
    @get:Synchronized val pending: Boolean get() = expectedAt != null
    @Synchronized fun newInput(now: Long) { attempts = 0; expectedAt = now }
    @Synchronized fun expect(now: Long) { expectedAt = now }
    @Synchronized fun progress() { expectedAt = null }
    @Synchronized fun cancel() { expectedAt = null }
    @Synchronized fun reset() { expectedAt = null; attempts = 0 }
    @Synchronized fun poll(now: Long, blocked: Boolean): Action {
        val start = expectedAt ?: return Action.NONE
        // A pause, human speech or tool execution does not consume the recovery budget.
        if (blocked) { expectedAt = now; return Action.NONE }
        if (now - start < graceMs) return Action.NONE
        if (attempts >= maxAttempts) { expectedAt = null; return Action.EXHAUSTED }
        attempts++; expectedAt = now
        return Action.NUDGE
    }
    companion object {
        const val NOTICE = "[FORGEMIND_INTERNAL_NOTIFICATION: response continuation. No new human message. " +
            "Continue the existing request from the actual conversation and tool results. " +
            "Acknowledge a failed operation and choose a valid next step if possible. " +
            "Do not replay a completed, cancelled, denied or uncertain-effect operation. " +
            "Inspect current status/results before deciding whether another operation is needed. " +
            "Use actual tool calls to act; a spoken promise is not execution. " +
            "If finished, blocked, or waiting for the owner, explain that and stop.]"
    }
}
