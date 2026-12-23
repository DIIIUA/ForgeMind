package com.forgemind.app.voice.realtime

/**
 * One meter per socket. Live prompt usage describes a request and can even exceed the
 * nominal model window. Keep that number available separately from the ring's reference.
 * This presentation policy never alters model input or compression.
 */
internal class LivePromptMeter(private val window: Int) {
    private var reference: Int? = null
    private var pending: Int? = null

    /** Null keeps the existing reference. Compression and a real zero are immediate. */
    fun accept(raw: Int): Int? {
        if (raw < 0 || (window > 0 && raw > window)) {
            pending = null
            return null
        }
        val previous = reference
        val band = window / 8
        if (window > 0 && previous != null && raw - previous > band &&
            pending?.let { kotlin.math.abs(it - raw) <= band } != true) {
            pending = raw
            return null
        }
        pending = null
        reference = raw
        return raw
    }
}
