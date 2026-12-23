package com.forgemind.app.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** PCM stays in a bounded in-memory pipe. No file, global volume change or cloud API of our own. */
internal class AndroidSpeechAudioSource private constructor(
    private val record: AudioRecord,
    private val pipe: Array<ParcelFileDescriptor>,
    private val onFrame: (Float) -> Unit,
    private val onFailure: (Throwable) -> Unit
) : Closeable {
    val descriptor: ParcelFileDescriptor get() = pipe[0]
    private val lock = Any()
    private val closed = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    @Volatile private var stopped = false
    @Volatile private var stopDeadline = Long.MAX_VALUE
    private var worker: Thread? = null

    @SuppressLint("MissingPermission")
    fun start() = synchronized(lock) {
        if (closed.get() || stopped || worker != null) return@synchronized
        record.startRecording()
        check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone did not start" }
        worker = Thread({ pump() }, "ForgeMind-dictation-PCM").apply { isDaemon = true; start() }
    }

    /** Stop capture, drain the current frame briefly, then EOF requests the recognizer's final segments. */
    fun requestStop() = synchronized(lock) {
        if (stopped) return@synchronized
        stopped = true
        stopDeadline = PcmPipePump.nowMs() + 750L
        runCatching { record.stop() }
        if (worker == null) { runCatching { pipe[1].close() }; releaseRecord() }
    }

    private fun pump() {
        try {
            val bytes = ByteArray(4096)
            while (!stopped && !closed.get()) {
                val size = record.read(bytes, 0, bytes.size)
                if (size < 0) {
                    if (!stopped && !closed.get()) throw IOException("Microphone read failed ($size)")
                    break
                }
                if (size == 0) continue
                var peak = 0
                for (i in 0 until (size - 1) step 2) {
                    val value = ((bytes[i + 1].toInt() shl 8) or (bytes[i].toInt() and 255)).toShort().toInt()
                    peak = maxOf(peak, abs(value))
                }
                onFrame((peak / 32768f).coerceIn(0f, 1f))
                val sent = PcmPipePump.writeFrame(bytes, size,
                    write = { buffer, offset, length ->
                        try { Os.write(pipe[1].fileDescriptor, buffer, offset, length) }
                        catch (e: ErrnoException) {
                            if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) 0 else throw e
                        }
                    }, cancelled = { closed.get() }, deadline = { stopDeadline })
                if (!sent) break
            }
        } catch (failure: Throwable) {
            if (!closed.get() && !stopped) onFailure(failure)
        } finally {
            runCatching { record.stop() }
            releaseRecord()
            runCatching { pipe[1].close() }
        }
    }

    private fun releaseRecord() { if (released.compareAndSet(false, true)) runCatching { record.release() } }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        requestStop()
        // The writer is non-blocking, so descriptor teardown cannot strand a blocked pipe write.
        pipe.forEach { runCatching { it.close() } }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        @androidx.annotation.RequiresApi(30)
        @SuppressLint("MissingPermission")
        fun open(onFrame: (Float) -> Unit, onFailure: (Throwable) -> Unit): AndroidSpeechAudioSource {
            val size = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            require(size > 0) { "Microphone PCM format unavailable" }
            val record = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(maxOf(size * 2, 8192)).build()
            var pipe: Array<ParcelFileDescriptor>? = null
            try {
                check(record.state == AudioRecord.STATE_INITIALIZED) { "Microphone initialization failed" }
                val descriptors = ParcelFileDescriptor.createPipe().also { pipe = it }
                val fd = descriptors[1].fileDescriptor
                Os.fcntlInt(fd, OsConstants.F_SETFL, Os.fcntlInt(fd, OsConstants.F_GETFL, 0) or OsConstants.O_NONBLOCK)
                return AndroidSpeechAudioSource(record, descriptors, onFrame, onFailure)
            } catch (failure: Throwable) {
                pipe?.forEach { runCatching { it.close() } }
                record.release()
                throw failure
            }
        }
    }
}
