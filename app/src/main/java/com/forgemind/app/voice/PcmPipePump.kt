package com.forgemind.app.voice

import java.io.IOException

/** Partial writes/backpressure must neither drop bytes nor block Stop/cancellation indefinitely. */
internal object PcmPipePump {
    fun nowMs(): Long = System.nanoTime() / 1_000_000L
    fun writeFrame(bytes: ByteArray, size: Int, write: (ByteArray, Int, Int) -> Int,
        cancelled: () -> Boolean, deadline: () -> Long,
        now: () -> Long = ::nowMs, pause: () -> Unit = { Thread.sleep(10L) }): Boolean {
        var offset = 0
        var lastProgress = now()
        while (offset < size) {
            if (cancelled() || now() >= deadline()) return false
            val written = write(bytes, offset, size - offset)
            if (written < 0 || written > size - offset) throw IOException("Invalid audio pipe write")
            if (written == 0) {
                if (now() - lastProgress >= 4_000L) throw IOException("Speech recognizer stopped accepting audio")
                pause()
            } else {
                offset += written
                lastProgress = now()
            }
        }
        return true
    }
}
