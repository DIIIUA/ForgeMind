package com.forgemind.app.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Lightweight amplitude-based end-of-speech detector for Hands-Free voice mode.
 * Waits until speech exceeds [speechThreshold] for at least [minSpeechMs], then triggers
 * auto-stop once amplitude stays below [silenceThreshold] continuously for [silenceStopMs].
 */
class VoiceSilenceDetector(
    private val speechThreshold: Float = 0.045f,
    private val silenceThreshold: Float = 0.025f,
    private val minSpeechMs: Long = 180L,
    private val silenceStopMs: Long = 1400L
) {
    private var speechAccumMs: Long = 0L
    private var hasSpoken: Boolean = false
    private var silenceAccumMs: Long = 0L

    val detectedSpeech: Boolean get() = hasSpoken

    fun reset() {
        speechAccumMs = 0L
        hasSpoken = false
        silenceAccumMs = 0L
    }

    /**
     * Feed a buffer's normalized peak amplitude [0f..1f] and buffer duration in milliseconds.
     * Returns true when sustained silence after detected speech triggers auto-stop.
     */
    fun onFrame(amplitude: Float, frameDurationMs: Long): Boolean {
        if (frameDurationMs <= 0L) return false
        if (!hasSpoken) {
            if (amplitude >= speechThreshold) {
                speechAccumMs += frameDurationMs
                if (speechAccumMs >= minSpeechMs) {
                    hasSpoken = true
                    silenceAccumMs = 0L
                }
            } else if (amplitude < silenceThreshold) {
                speechAccumMs = (speechAccumMs - frameDurationMs / 2L).coerceAtLeast(0L)
            }
            return false
        }
        if (amplitude >= silenceThreshold) {
            silenceAccumMs = 0L
            return false
        }
        silenceAccumMs += frameDurationMs
        return silenceAccumMs >= silenceStopMs
    }
}

class AudioRecorder(private val context: Context? = null) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val focusController = VoiceAudioFocusController(context)
    private val stateLock = Any()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _amplitude = MutableStateFlow(0f)
    val amplitude: StateFlow<Float> = _amplitude.asStateFlow()

    private val _lastCaptureWasSilent = MutableStateFlow(false)
    val lastCaptureWasSilent: StateFlow<Boolean> = _lastCaptureWasSilent.asStateFlow()

    private var recordJob: Job? = null
    private var recorder: AudioRecord? = null
    private var currentFile: File? = null
    private val cancelled = AtomicBoolean(false)

    init {
        context?.cacheDir?.let { dir ->
            scope.launch { VoiceTempFileCleaner.sweepOrphanedTempFiles(dir) }
        }
    }

    @Volatile
    var onUnexpectedStop: (() -> Unit)? = null

    @SuppressLint("MissingPermission")
    fun startRecording(
        outputFile: File,
        autoStopOnSilenceMs: Long = 0L,
        onSilenceAutoStop: (() -> Unit)? = null
    ): Result<Unit> {
        synchronized(stateLock) {
            if (_isRecording.value) {
                return Result.failure(IllegalStateException("Recording is already in progress"))
            }
            return runCatching {
                val sampleRate = SAMPLE_RATE
                val channelConfig = AudioFormat.CHANNEL_IN_MONO
                val encoding = AudioFormat.ENCODING_PCM_16BIT
                val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, encoding).coerceAtLeast(4096)

                val ar = createAudioRecord(sampleRate, channelConfig, encoding, minBuf * 2)
                outputFile.parentFile?.mkdirs()

                focusController.requestCaptureFocus()
                try {
                    ar.startRecording()
                } catch (e: Throwable) {
                    runCatching { ar.release() }
                    focusController.abandonCaptureFocus()
                    throw e
                }

                cancelled.set(false)
                _lastCaptureWasSilent.value = false
                currentFile = outputFile
                recorder = ar
                _isRecording.value = true

                recordJob = scope.launch {
                    val buf = ByteArray(minBuf)
                    var raf: RandomAccessFile? = null
                    var totalPcmBytes = 0L
                    var sawNonZeroSample = false
                    var stoppedBySilence = false
                    val vad = if (autoStopOnSilenceMs > 0L) {
                        VoiceSilenceDetector(silenceStopMs = autoStopOnSilenceMs)
                    } else null
                    try {
                        raf = RandomAccessFile(outputFile, "rw").apply {
                            setLength(0L)
                            write(ByteArray(WAV_HEADER_SIZE))
                        }
                        while (isActive && _isRecording.value && !cancelled.get() && totalPcmBytes < MAX_PCM_BYTES) {
                            val read = ar.read(buf, 0, buf.size)
                            if (read < 0) {
                                android.util.Log.w("ForgeMindAudio", "AudioRecord.read returned error=$read; stopping capture")
                                break
                            }
                            if (read > 1) {
                                val toWrite = minOf(read.toLong(), MAX_PCM_BYTES - totalPcmBytes).toInt()
                                val alignedWrite = toWrite and 1.inv()
                                if (alignedWrite > 0) {
                                    raf.write(buf, 0, alignedWrite)
                                    totalPcmBytes += alignedWrite
                                }
                                var peak = 0
                                var i = 0
                                while (i + 1 < read) {
                                    val sample = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toInt()
                                    val a = abs(sample)
                                    if (a > peak) peak = a
                                    i += 2
                                }
                                if (peak > 0) sawNonZeroSample = true
                                val normAmp = (peak / 32767f).coerceIn(0f, 1f)
                                _amplitude.value = normAmp
                                if (vad != null && alignedWrite > 0) {
                                    val frameMs = (alignedWrite.toLong() * 1000L) / (sampleRate.toLong() * 2L)
                                    if (vad.onFrame(normAmp, frameMs)) {
                                        stoppedBySilence = true
                                        break
                                    }
                                }
                            }
                        }
                    } catch (t: Throwable) {
                        if (t !is kotlinx.coroutines.CancellationException) {
                            android.util.Log.w("ForgeMindAudio", "Recording loop error: ${t.message}")
                        }
                    } finally {
                        runCatching { ar.stop() }
                        runCatching { ar.release() }
                        if (cancelled.get() || totalPcmBytes <= 0L) {
                            runCatching { raf?.close() }
                            runCatching { if (outputFile.exists()) outputFile.delete() }
                        } else {
                            runCatching {
                                raf?.let { fileHandle ->
                                    fileHandle.seek(0L)
                                    fileHandle.write(buildWavHeader(totalPcmBytes.toInt(), sampleRate, 1, 16))
                                    fileHandle.close()
                                }
                            }.onFailure {
                                runCatching { raf?.close() }
                                runCatching { if (outputFile.exists()) outputFile.delete() }
                            }
                        }
                        _lastCaptureWasSilent.value = totalPcmBytes > 0L && !sawNonZeroSample
                        val stoppedUnexpectedly = synchronized(stateLock) {
                            val wasStillActive = _isRecording.value && !cancelled.get()
                            if (recorder === ar) recorder = null
                            _isRecording.value = false
                            if (stoppedBySilence && recordJob === this@launch.coroutineContext[Job]) {
                                recordJob = null
                            }
                            wasStillActive && !stoppedBySilence
                        }
                        _amplitude.value = 0f
                        focusController.abandonCaptureFocus()
                        if (stoppedBySilence) {
                            scope.launch { runCatching { onSilenceAutoStop?.invoke() } }
                        } else if (stoppedUnexpectedly) {
                            runCatching { onUnexpectedStop?.invoke() }
                        }
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(sampleRate: Int, channelConfig: Int, encoding: Int, bufferSize: Int): AudioRecord {
        val sources = intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        for (source in sources) {
            val candidate = runCatching {
                AudioRecord(source, sampleRate, channelConfig, encoding, bufferSize)
            }.getOrNull() ?: continue
            if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            runCatching { candidate.release() }
        }
        error("Failed to initialize microphone (AudioRecord)")
    }

    suspend fun stopRecording(): File? {
        val jobToJoin: Job?
        val fileRef: File?
        synchronized(stateLock) {
            if (!_isRecording.value && recordJob == null) {
                val leftover = currentFile
                currentFile = null
                return leftover?.takeIf { it.exists() && it.length() > WAV_HEADER_SIZE }
            }
            _isRecording.value = false
            jobToJoin = recordJob
            fileRef = currentFile
            currentFile = null
        }
        jobToJoin?.join()
        synchronized(stateLock) {
            if (recordJob === jobToJoin) recordJob = null
        }
        if (fileRef == null) return null
        if (!fileRef.exists() || fileRef.length() <= WAV_HEADER_SIZE) {
            runCatching { if (fileRef.exists()) fileRef.delete() }
            return null
        }
        return fileRef
    }

    fun cancelRecording() {
        val jobToCancel: Job?
        val arToStop: AudioRecord?
        val fileToDelete: File?
        synchronized(stateLock) {
            cancelled.set(true)
            _isRecording.value = false
            jobToCancel = recordJob
            recordJob = null
            arToStop = recorder
            fileToDelete = currentFile
            currentFile = null
        }
        runCatching { arToStop?.stop() }
        jobToCancel?.cancel()
        _amplitude.value = 0f
        if (jobToCancel == null) {
            // No active coroutine owns cleanup — delete file and abandon focus immediately.
            fileToDelete?.let { runCatching { if (it.exists()) it.delete() } }
            focusController.abandonCaptureFocus()
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val WAV_HEADER_SIZE = 44
        // 10 minutes of 16 kHz 16-bit mono PCM (~19.2 MB), safely under Whisper's 25 MB upload limit.
        internal const val MAX_PCM_BYTES = 16_000L * 2L * 60L * 10L

        internal fun buildWavHeader(dataLen: Int, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
            val byteRate = sampleRate * channels * bitsPerSample / 8
            val blockAlign = (channels * bitsPerSample / 8).toShort()
            val chunkLen = 36 + dataLen
            val out = ByteArray(WAV_HEADER_SIZE)
            fun putStr(pos: Int, s: String) {
                val bytes = s.toByteArray(Charsets.US_ASCII)
                System.arraycopy(bytes, 0, out, pos, bytes.size)
            }
            fun putIntLE(pos: Int, v: Int) {
                out[pos] = (v and 0xff).toByte()
                out[pos + 1] = ((v shr 8) and 0xff).toByte()
                out[pos + 2] = ((v shr 16) and 0xff).toByte()
                out[pos + 3] = ((v shr 24) and 0xff).toByte()
            }
            fun putShortLE(pos: Int, v: Short) {
                out[pos] = (v.toInt() and 0xff).toByte()
                out[pos + 1] = ((v.toInt() shr 8) and 0xff).toByte()
            }
            putStr(0, "RIFF")
            putIntLE(4, chunkLen)
            putStr(8, "WAVE")
            putStr(12, "fmt ")
            putIntLE(16, 16)
            putShortLE(20, 1)
            putShortLE(22, channels.toShort())
            putIntLE(24, sampleRate)
            putIntLE(28, byteRate)
            putShortLE(32, blockAlign)
            putShortLE(34, bitsPerSample.toShort())
            putStr(36, "data")
            putIntLE(40, dataLen)
            return out
        }

        fun writeWavFile(file: File, pcmData: ByteArray, sampleRate: Int, channels: Int, bitsPerSample: Int) {
            file.outputStream().use { out ->
                out.write(buildWavHeader(pcmData.size, sampleRate, channels, bitsPerSample))
                out.write(pcmData)
            }
        }
    }
}
