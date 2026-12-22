package com.forgemind.app.voice

import android.content.Context
import android.net.Uri
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.extractor.*
import com.forgemind.app.data.model.SpeechSocketAudio
import kotlinx.coroutines.*
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Decoder/player for a single non-replayable POST or WebSocket response. Audio focus has one owner. */
@UnstableApi
class SpeechStreamingPlayer(private val context: Context, private val playbackGain: Float = 1f) {
    init {require(playbackGain.isFinite() && playbackGain in 0f..1f)}
    @Volatile private var player: ExoPlayer? = null
    @Volatile private var pipe: SpeechAudioPipe? = null
    private val stopped = AtomicBoolean(false)
    private val desiredPaused = AtomicReference<Boolean?>(null)
    private val desiredSpeed = AtomicReference<Float?>(null)
    fun pause() {
        desiredPaused.set(true)
        android.os.Handler(android.os.Looper.getMainLooper()).post { player?.pause() }
    }
    fun resume() {
        desiredPaused.set(false)
        android.os.Handler(android.os.Looper.getMainLooper()).post { if (!stopped.get()) player?.play() }
    }
    fun speed(value: Float) {
        val next=value.coerceIn(.25f,4f);desiredSpeed.set(next)
        android.os.Handler(android.os.Looper.getMainLooper()).post { player?.setPlaybackSpeed(next) }
    }
    fun stop() {
        stopped.set(true); pipe?.close()
        android.os.Handler(android.os.Looper.getMainLooper()).post { player?.stop() }
    }
    suspend fun play(input: SpeechAudioPipe, speed: Float, initiallyPaused: Boolean,
        current: () -> Boolean, onPlaying: () -> Unit, onBuffering: () -> Unit,
        onPositionUs: (Long) -> Unit = {}, onAudioStarted: () -> Unit = {}, onUnderrun: (Long) -> Unit = {}) {
        pipe = input
        try {
            val format = input.format.await()
            withContext(Dispatchers.Main.immediate) {
                if (stopped.get() || !current()) throw CancellationException("Speech playback replaced")
                val done = CompletableDeferred<Unit>()
                val opened = AtomicBoolean(false)
                val sourceFactory = androidx.media3.datasource.DataSource.Factory {
                    object : BaseDataSource(false) {
                        private var active = false
                        override fun open(spec: DataSpec): Long {
                            if (spec.position != 0L || !opened.compareAndSet(false, true))
                                throw IOException("Speech response cannot be replayed")
                            transferInitializing(spec); transferStarted(spec); active = true
                            return C.LENGTH_UNSET.toLong()
                        }
                        override fun getUri(): Uri = Uri.parse("forgemind-audio://speech")
                        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = input.read(buffer, offset, length)
                            .also { if (it > 0) bytesTransferred(it) }
                        override fun close() { if (active) { active = false; transferEnded() } }
                    }
                }
                val extractors = if (format.encoding == SpeechSocketAudio.PCM16)
                    ExtractorsFactory { arrayOf(androidx.media3.extractor.wav.WavExtractor(),PcmSpeechExtractor(format.sampleRate, format.channels)) }
                else DefaultExtractorsFactory()
                val source = ProgressiveMediaSource.Factory(sourceFactory, extractors)
                    .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))
                    .createMediaSource(MediaItem.fromUri("forgemind-audio://speech"))
                val p = ExoPlayer.Builder(context).setLoadControl(DefaultLoadControl.Builder()
                    .setBufferDurationsMs(3000, 10000, 150, 400)
                    .setPrioritizeTimeOverSizeThresholds(true).build()).build()
                player = p
                val positionJob = launch { while(isActive && current()) {onPositionUs(p.currentPosition.coerceAtLeast(0)*1000);delay(60)} }
                try {
                    p.volume=playbackGain
                    p.addAnalyticsListener(object:AnalyticsListener {
                        override fun onAudioPositionAdvancing(eventTime:AnalyticsListener.EventTime,playoutStartSystemTimeMs:Long) {
                            if(current()) onAudioStarted()
                        }
                        override fun onAudioUnderrun(eventTime:AnalyticsListener.EventTime,bufferSize:Int,bufferSizeMs:Long,elapsedSinceLastFeedMs:Long) {
                            if(current()) onUnderrun(elapsedSinceLastFeedMs.coerceAtLeast(0))
                        }
                    })
                    p.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), false)
                    p.addListener(object : Player.Listener {
                        override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying && current()) onPlaying() }
                        override fun onPlaybackStateChanged(state: Int) {
                            if (state == Player.STATE_BUFFERING && current()) onBuffering()
                            if (state == Player.STATE_ENDED) done.complete(Unit)
                        }
                        override fun onPlayerError(error: PlaybackException) {
                            done.completeExceptionally(IOException("Speech decoder failed (${error.errorCode})"))
                        }
                    })
                    p.setMediaSource(source); p.setPlaybackSpeed(desiredSpeed.get() ?: speed.coerceIn(.25f, 4f))
                    p.playWhenReady = !(desiredPaused.get() ?: initiallyPaused); p.prepare(); done.await()
                } finally { positionJob.cancel(); player = null; p.release() }
            }
        } finally { input.close(); pipe = null }
    }
}

/** Raw PCM has no container; sample timestamps derive from complete frames, never network packets. */
@UnstableApi
internal class PcmSpeechExtractor(private val rate: Int, private val channels: Int) : Extractor {
    private lateinit var track: TrackOutput
    private var frames = 0L
    private var pending = 0
    override fun sniff(input: ExtractorInput) = true
    override fun init(output: ExtractorOutput) {
        track = output.track(0, C.TRACK_TYPE_AUDIO)
        track.format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setSampleRate(rate)
            .setChannelCount(channels).setPcmEncoding(C.ENCODING_PCM_16BIT).build())
        output.endTracks(); output.seekMap(SeekMap.Unseekable(C.TIME_UNSET))
    }
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val n = track.sampleData(input, 8192, true)
        if (n == C.RESULT_END_OF_INPUT) {
            if (pending != 0) throw EOFException("Incomplete PCM frame")
            return Extractor.RESULT_END_OF_INPUT
        }
        pending += n
        val count = pending / (2 * channels) * (2 * channels)
        if (count > 0) {
            pending -= count
            track.sampleMetadata(frames * 1_000_000 / rate, C.BUFFER_FLAG_KEY_FRAME, count, pending, null)
            frames += count / (2 * channels)
        }
        return Extractor.RESULT_CONTINUE
    }
    override fun seek(position: Long, timeUs: Long) { frames = 0; pending = 0 }
    override fun release() = Unit
}
