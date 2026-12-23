package com.forgemind.app.voice.realtime

/** Capture completions immediately, independently of speech. Delivery waits for a free conversational turn. */
class VoiceCompletionInbox(private val startedAt: Long, private val accepts: (String) -> Boolean) {
    private val pending = LinkedHashMap<String, VoiceChatRun>()
    private val delivered = HashSet<String>()
    private var closed = false

    @Synchronized fun offer(run: VoiceChatRun): Boolean {
        if(closed || run.updatedAt < startedAt || !accepts(run.sessionId) || run.status !in TERMINAL ||
            run.runId in delivered || run.runId in pending) return false
        pending[run.runId] = run
        return true
    }
    @Synchronized fun peek(limit: Int = 8): List<VoiceChatRun> = pending.values.take(limit.coerceIn(1,32))
    @Synchronized fun delivered(ids: Collection<String>) {
        ids.forEach { id -> pending.remove(id); delivered.add(id) }
    }
    /** A terminal result already delivered by the tool must not trigger a second model turn. */
    @Synchronized fun applicationResultRead(jobId: String, status: String?) {
        if (jobId.isNotBlank() && status in TERMINAL) delivered(listOf("application-$jobId"))
    }
    @Synchronized fun close() { closed = true; pending.clear() }
    companion object { val TERMINAL = setOf("completed", "failed", "stopped", "cancelled") }
}
