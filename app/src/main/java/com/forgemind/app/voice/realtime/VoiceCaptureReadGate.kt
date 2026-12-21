package com.forgemind.app.voice.realtime

/** Admit microphone reads only after startRecording, and discard native reads spanning a stop/restart.
 * The blocking read itself must never hold this monitor: stopRecording needs to unblock it.
 */
internal class VoiceCaptureReadGate {
    private enum class State { ACTIVE, PAUSED, CLOSED }
    @Volatile private var state = State.ACTIVE
    @Volatile private var revision = 0L

    fun beginRead(): Long? {
        val ticket = revision
        return ticket.takeIf { state == State.ACTIVE }
    }

    fun accepts(ticket: Long): Boolean = state == State.ACTIVE && ticket == revision

    @Synchronized fun pause(stopCapture: () -> Unit) {
        if (state == State.CLOSED) return
        state = State.PAUSED
        revision++
        stopCapture()
    }

    @Synchronized fun resume(startCapture: () -> Unit): Boolean {
        if (state == State.CLOSED) return false
        state = State.PAUSED
        revision++
        // A failed start leaves reads paused; it must never expose an unstarted recorder.
        startCapture()
        state = State.ACTIVE
        return true
    }

    @Synchronized fun close() {
        state = State.CLOSED
        revision++
    }
}
