package com.forgemind.app.voice

import com.forgemind.app.data.model.SpeechSocketAudio
import kotlinx.coroutines.CompletableDeferred
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.ArrayDeque

data class SpeechAudioFormat(val encoding: SpeechSocketAudio? = null, val sampleRate: Int = 24000,
    val channels: Int = 1, val synthesizedSpeed: Float = 1f, val androidFallback: Boolean = false)

/** One producer and one reader. Bounded memory, backpressure, explicit EOF and prompt cancellation. */
class SpeechAudioPipe(private val capacityBytes: Int = 256 * 1024) : InputStream() {
    init { require(capacityBytes >= 8192) }
    val format = CompletableDeferred<SpeechAudioFormat>()
    @Volatile var timings: List<SpeechWordTiming> = emptyList()
        internal set
    private val lock = Object()
    private val queue = ArrayDeque<ByteArray>()
    private var headOffset = 0
    private var buffered = 0
    private var ended = false
    private var failure: IOException? = null
    private var total = 0L
    fun bufferedBytes(): Int = synchronized(lock) { buffered }
    fun receivedBytes(): Long = synchronized(lock) { total }
    fun begin(value: SpeechAudioFormat) {
        require(value.sampleRate in 8000..192000 && value.channels in 1..2)
        check(format.complete(value)) { "Audio format already set" }
    }
    fun writeAudio(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        require(offset >= 0 && length >= 0 && offset <= bytes.size - length)
        var pos = offset
        while (pos < offset + length) {
            synchronized(lock) {
                while (buffered >= capacityBytes && !ended) waitForChange()
                failure?.let { throw it }
                if (ended) throw IOException("Speech stream closed")
                val size = minOf(8192, offset + length - pos, capacityBytes - buffered)
                queue.addLast(bytes.copyOfRange(pos, pos + size)); pos += size
                buffered += size; total += size; lock.notifyAll()
            }
        }
    }
    fun finish() = synchronized(lock) { ended = true; lock.notifyAll() }
    fun fail(error: IOException) = synchronized(lock) {
        failure = error; ended = true; queue.clear(); buffered = 0; headOffset = 0
        format.completeExceptionally(error); lock.notifyAll()
    }
    override fun close() = fail(IOException("Speech stream cancelled"))
    override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        require(offset >= 0 && length >= 0 && offset <= bytes.size - length)
        if (length == 0) return 0
        synchronized(lock) {
            while (queue.isEmpty() && !ended) waitForChange()
            failure?.let { throw it }
            val head = queue.peekFirst() ?: return -1
            val size = minOf(length, head.size - headOffset)
            head.copyInto(bytes, offset, headOffset, headOffset + size)
            headOffset += size; buffered -= size
            if (headOffset == head.size) { queue.removeFirst(); headOffset = 0 }
            lock.notifyAll(); return size
        }
    }
    private fun waitForChange() {
        try { lock.wait() } catch (_: InterruptedException) {
            Thread.currentThread().interrupt(); throw InterruptedIOException("Speech stream interrupted")
        }
    }
}
