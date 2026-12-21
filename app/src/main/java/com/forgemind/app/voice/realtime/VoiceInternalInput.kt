package com.forgemind.app.voice.realtime

/** Only correlate app-authored input. Never guess human/assistant authorship from similar speech. */
internal class VoiceInternalInput(private val now: () -> Long = System::currentTimeMillis) {
    private data class Pending(val text: String, val at: Long, var offset: Int = 0)
    private val pending = ArrayDeque<Pending>()
    private var active: Pending? = null
    private fun normalized(text: String) = text.filterNot(Char::isWhitespace).lowercase()

    @Synchronized fun remember(text: String) {
        expire()
        if(pending.size >= 32) pending.removeFirst()
        pending.addLast(Pending(normalized(text),now()))
    }
    /** A compatible endpoint may echo a submitted context update through its input transcript. */
    @Synchronized fun consumes(text: String, final: Boolean): Boolean {
        expire()
        val piece = normalized(text)
        if(piece.isEmpty()) return active != null
        val current = active ?: pending.firstOrNull {
            it.offset == 0 && piece.startsWith("[") && it.text.startsWith(piece)
        } ?: return false
        if(!current.text.substring(current.offset).startsWith(piece)) {
            pending.remove(current); active = null
            return false // Preserve unknown or mixed human input rather than suppressing it.
        }
        current.offset += piece.length
        active = current
        if(final || current.offset == current.text.length) { pending.remove(current); active = null }
        return true
    }
    private fun expire() {
        pending.removeAll { now() - it.at > 60_000 }
        if(active !in pending) active = null
    }
    companion object { const val MARKER = "[FORGEMIND_INTERNAL_NOTIFICATION]" }
}
