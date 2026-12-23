package com.forgemind.app.voice.realtime

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import com.forgemind.app.voice.VoiceAudioFocusController
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

/** PCM16 mono. AudioRecord and AudioTrack each have exactly one worker and one owner. */
@OptIn(ExperimentalCoroutinesApi::class)
class RealtimeAudio(context: Context, private val scope: CoroutineScope, private val inputRate: Int,
    private val onAudio: (String) -> Unit, private val enabled: Boolean = true,
    private val captureEnabled: Boolean = true,
    private val onFailure: () -> Unit) : AutoCloseable {
    private val focus = VoiceAudioFocusController(context)
    private data class Packet(val version: Int, val pcm: ByteArray, val id: String, val contentIndex: Int, val sequence: Long)
    data class HeardPosition(val id: String, val contentIndex: Int, val milliseconds: Long)
    private data class PlayingItem(val id: String, val contentIndex: Int, val firstFrame: Long)
    private val writtenFrames = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile private var playingItem: PlayingItem? = null
    private val output = Channel<Packet>(96)
    private val packetSequence = java.util.concurrent.atomic.AtomicLong(0)
    private val pendingPackets = java.util.concurrent.ConcurrentHashMap<Long, Int>()
    private val outputLock = Any()
    private val epoch = AtomicInteger(0)
    private val _amplitude = MutableStateFlow(0f)
    val amplitude = _amplitude.asStateFlow()
    private val _speaking = MutableStateFlow(false)
    val speaking = _speaking.asStateFlow()
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var muted = false
    private val captureReads = VoiceCaptureReadGate()
    private val playbackEcho = VoicePlaybackEchoGuard(inputRate)
    @Volatile private var outputFocusLost = false
    @Volatile private var closed = false
    private var echo: AcousticEchoCanceler? = null
    private var noise: NoiseSuppressor? = null
    private var captureJob: Job? = null
    private var playbackJob: Job? = null
    private var closeJob: Job? = null

    @SuppressLint("MissingPermission")
    fun start() {
        if (!enabled) return
        check(!closed && recorder == null && playbackJob == null)
        requestOutputFocus()
        // Typed Live input still receives native speech. Opening a mic is a separate explicit action.
        if (captureEnabled) {
        val min = AudioRecord.getMinBufferSize(inputRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(min > 0) { "voice_audio_unavailable" }
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, inputRate,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 2, inputRate / 5 * 2))
        recorder = rec
        check(rec.state == AudioRecord.STATE_INITIALIZED) { "voice_audio_unavailable" }
        echo = runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } else null }.getOrNull()
        noise = runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } else null }.getOrNull()
        if (!muted) rec.startRecording()
        captureJob = scope.launch(Dispatchers.IO) {
            val samples = ShortArray(inputRate / 50) // 20 ms, never a whole utterance.
            try {
                while (isActive && !closed) {
                    val captureTicket = captureReads.beginRead()
                    if (captureTicket == null || muted) { _amplitude.value = 0f; delay(25); continue }
                    val count = rec.read(samples, 0, samples.size, AudioRecord.READ_BLOCKING)
                    // stop/start may complete before this native read returns. Its old error/data
                    // must not close the new session or be submitted as fresh microphone input.
                    if (!captureReads.accepts(captureTicket) || muted || closed) continue
                    if (count < 0) error("voice_capture_failed")
                    if (count == 0 || muted) { _amplitude.value = 0f; continue }
                    val isPlaybackEcho = playbackEcho.isPlaybackEcho(samples,count)
                    var squares = 0.0
                    val pcm = ByteArray(count * 2)
                    for (i in 0 until count) {
                        val value = if(isPlaybackEcho) 0 else samples[i].toInt()
                        pcm[i * 2] = value.toByte(); pcm[i * 2 + 1] = (value shr 8).toByte()
                        squares += value.toDouble() * value
                    }
                    _amplitude.value = (sqrt(squares / count) / 7000).toFloat().coerceIn(0f, 1f)
                    onAudio(Base64.encodeToString(pcm, Base64.NO_WRAP))
                }
            } catch (ce: CancellationException) { throw ce }
            catch (_: Exception) { if (!closed) onFailure() }
            finally { _amplitude.value = 0f }
        }
        }
        playbackJob = scope.launch(Dispatchers.IO) {
            try {
                for ((version, pcm, itemId, contentIndex, sequence) in output) {
                    try {
                    if (closed || muted || version != epoch.get()) continue
                    val player = track ?: AudioTrack.Builder()
                        // Match TTS and audio focus: assistant playback uses media volume, never call volume.
                        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        .setAudioFormat(AudioFormat.Builder().setSampleRate(24000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setBufferSizeInBytes(maxOf(4800, AudioTrack.getMinBufferSize(24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)))
                        .setTransferMode(AudioTrack.MODE_STREAM).build().also { track = it; it.play() }
                    _speaking.value = true
                    var offset = 0
                    while (offset < pcm.size && version == epoch.get() && !closed && !muted) {
                        val count = synchronized(outputLock) {
                            if (version != epoch.get() || closed || muted) 0 else {
                                if (playingItem?.id != itemId || playingItem?.contentIndex != contentIndex)
                                    playingItem = PlayingItem(itemId, contentIndex, writtenFrames.get())
                                player.write(pcm, offset, minOf(1920, pcm.size - offset), AudioTrack.WRITE_BLOCKING).also {
                                    if (it > 0) {
                                        writtenFrames.addAndGet(it.toLong() / 2)
                                        playbackEcho.wrotePlayback(pcm,offset,it)
                                    }
                                }
                            }
                        }
                        if (count == 0) break
                        check(count > 0) { "voice_playback_failed" }; offset += count
                    }
                    // Keep the speaking phase until the hardware buffer has drained, not merely the socket.
                    } finally { pendingPackets.remove(sequence) }
                    // A transcript becomes final only after the actual hardware tail, not a fixed delay.
                    while (output.isEmpty && !closed && !muted && version == epoch.get() && hardwarePending()) delay(20)
                    if (output.isEmpty && !hardwarePending()) _speaking.value = false
                }
            } catch (ce: CancellationException) { throw ce }
            catch (_: Exception) { if (!closed) onFailure() }
            finally { _speaking.value = false }
        }
    }
    fun requestOutputFocus() {
        if (!enabled || closed) return
        if(outputFocusLost) focus.abandonPlaybackFocus()
        outputFocusLost=false
        val lost: () -> Unit = if(captureEnabled) onFailure else ({
            outputFocusLost=true; interrupt() // Another chat/app may take sound without cancelling this Live dialogue.
        })
        focus.requestPlaybackFocus(onTransientLoss=lost,onPermanentLoss=lost,onBecomingNoisy=lost)
    }
    fun play(base64: String, rate: Int, itemId: String = "", contentIndex: Int = 0) {
        if (!enabled) return
        if (closed || muted || outputFocusLost) return
        check(rate == 24000) { "voice_audio_format" }
        val pcm = Base64.decode(base64, Base64.DEFAULT)
        check(pcm.size <= 1024 * 1024 && pcm.size % 2 == 0) { "voice_audio_format" }
        val sequence = packetSequence.incrementAndGet()
        val version = epoch.get()
        pendingPackets[sequence] = version
        if (output.trySend(Packet(version, pcm, itemId, contentIndex, sequence)).isFailure) {
            pendingPackets.remove(sequence); onFailure()
        }
    }
    private fun hardwarePending(): Boolean {
        val player = track ?: return false
        val head = runCatching { player.playbackHeadPosition.toLong().and(0xffffffffL) }.getOrDefault(writtenFrames.get())
        return head < writtenFrames.get()
    }
    fun hasPendingOutput(): Boolean {
        val version = epoch.get()
        return _speaking.value || pendingPackets.values.any { it == version } || hardwarePending()
    }
    suspend fun awaitOutputDrained() {
        val version = epoch.get()
        while (!closed && !muted && version == epoch.get()) {
            currentCoroutineContext().ensureActive()
            if (pendingPackets.values.none { it == version } && !hardwarePending()) return
            delay(20)
        }
    }
    fun interrupt() {
        epoch.incrementAndGet()
        pendingPackets.entries.removeIf { it.value != epoch.get() }
        while (output.tryReceive().isSuccess) { /* discard unheard audio on an explicit interruption */ }
        synchronized(outputLock) {
            runCatching { track?.pause(); track?.flush(); if (!muted) track?.play() }
            writtenFrames.set(0L); playingItem = null
        }
        _speaking.value = false
    }
    fun heardPosition(): HeardPosition? {
        val item = playingItem ?: return null
        val head = track?.playbackHeadPosition?.toLong()?.and(0xffffffffL) ?: return null
        val frames = (minOf(head, writtenFrames.get()) - item.firstFrame).coerceAtLeast(0)
        return HeardPosition(item.id, item.contentIndex, frames * 1000 / 24000)
    }
    fun setMuted(value: Boolean) {
        if (closed) return
        if (value) {
            muted = true
            captureReads.pause {
                runCatching { if (recorder?.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder?.stop() }
            }
            interrupt()
        } else {
            runCatching {
                // Keep capture muted until both playback and recording are ready. Unmuting
                // first races the reader against startRecording and yields a fatal native error.
                synchronized(outputLock) { if(!closed && !outputFocusLost) track?.play() }
                val resumed = captureReads.resume {
                    if (!closed && recorder?.state == AudioRecord.STATE_INITIALIZED &&
                        recorder?.recordingState != AudioRecord.RECORDSTATE_RECORDING) recorder?.startRecording()
                }
                if (resumed && !closed) muted = false
            }.onFailure { if (!closed) onFailure() }
        }
    }
    override fun close() {
        if (closed) return
        closed = true; muted = true
        captureReads.close()
        captureJob?.cancel(); playbackJob?.cancel(); output.close()
        runCatching { recorder?.stop() }
        runCatching { track?.pause(); track?.flush() }
        // Stop unblocks native reads/writes; release only after their workers have exited.
        closeJob = scope.launch(NonCancellable + Dispatchers.IO) {
            captureJob?.join(); playbackJob?.join()
            runCatching { echo?.release() }; runCatching { noise?.release() }
            runCatching { recorder?.release() }; runCatching { track?.release() }
            recorder = null; track = null; focus.abandonPlaybackFocus()
        }
    }
    suspend fun awaitClosed() { closeJob?.join() }
}
