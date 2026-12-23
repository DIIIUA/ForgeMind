package com.forgemind.app.voice

/** Automatic speech belongs to the selected chat and to the selection that requested it. */
class AutoReplySpeechPolicy {
    data class Ticket internal constructor(val sessionId: String, internal val revision: Long)
    private var focusedSessionId: String? = null
    private var revision = 0L

    @Synchronized fun select(sessionId: String?) {
        if (focusedSessionId == sessionId) return
        focusedSessionId = sessionId
        revision++
    }

    @Synchronized fun capture(sessionId: String): Ticket? =
        if (sessionId.isNotBlank() && focusedSessionId == sessionId) Ticket(sessionId, revision) else null

    @Synchronized fun allows(ticket: Ticket): Boolean =
        ticket.sessionId == focusedSessionId && ticket.revision == revision

    /** Starting voice input also revokes delayed automatic speech from an earlier turn. */
    @Synchronized fun invalidate() { revision++ }
}
