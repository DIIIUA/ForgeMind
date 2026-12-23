package com.forgemind.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.forgemind.app.R
import com.forgemind.app.data.model.TtsProviderType
import com.forgemind.app.data.model.VoiceSettings
import com.forgemind.app.llm.LlmHttpFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import java.io.BufferedReader
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.Reader
import java.net.ProtocolException
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

data class XttsHealthStatus(
    val ok: Boolean,
    val message: String,
    val voices: List<String> = emptyList(),
    val defaultVoice: String? = null
)

data class XttsSpeakerDirectory(
    val voices: List<String>,
    val defaultVoice: String?
)

data class LoadedSpeakerLatents(
    val voiceName: String,
    val speakerEmbedding: JsonArray,
    val gptCondLatent: JsonArray
)

internal data class XttsPcmChunk(
    val pcm: ByteArray,
    val serverAppliedSpeed: Boolean,
    val synthesizedSpeed: Float
)

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class TtsManager(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val focusController = VoiceAudioFocusController(context)

    init {
        scope.launch {
            runCatching { VoiceTempFileCleaner.sweepOrphanedTempFiles(context.cacheDir) }
        }
    }

    private val client = LlmHttpFactory.baseClientBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()
    private val _firstAudioLatencyMs = MutableStateFlow<Long?>(null)
    val firstAudioLatencyMs: StateFlow<Long?> = _firstAudioLatencyMs.asStateFlow()
    private val _playbackProgress = MutableStateFlow(SpeechPlaybackProgress())
    val playbackProgress: StateFlow<SpeechPlaybackProgress> = _playbackProgress.asStateFlow()
    private var timedSpeechToken = -1L
    private var speechStartedNanos = 0L

    private fun beginLatencyMeasurement(token: Long) = synchronized(playbackLock) {
        if (activeSpeakToken.get() != token) return@synchronized
        timedSpeechToken = token
        speechStartedNanos = System.nanoTime()
        _firstAudioLatencyMs.value = null
        _playbackProgress.value = SpeechPlaybackProgress(phase=SpeechPlaybackPhase.PREPARING)
    }

    private fun recordMediaPlaybackStarted(token: Long) = synchronized(playbackLock) {
        if(activeSpeakToken.get()==token && !_isPaused.value) _playbackProgress.value=_playbackProgress.value.copy(phase=SpeechPlaybackPhase.PLAYING)
        if (activeSpeakToken.get() == token && timedSpeechToken == token && _firstAudioLatencyMs.value == null) {
            val latency = (System.nanoTime() - speechStartedNanos) / 1_000_000L
            _firstAudioLatencyMs.value = latency
            android.util.Log.i("ForgeMindTts", "event=first_audio latency_ms=$latency")
        }
    }

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _speakingMessageId = MutableStateFlow<String?>(null)
    val speakingMessageId: StateFlow<String?> = _speakingMessageId.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private var speakJob: Job? = null
    @Volatile private var activeSpeechPlayer: SpeechStreamingPlayer? = null
    @Volatile private var activeSpeechSynthSpeed: Float = 1f
    @Volatile
    private var androidTts: TextToSpeech? = null
    @Volatile
    private var androidTtsReady = false
    @Volatile
    private var androidTtsListenerBound = false
    private val activeSpeakToken = AtomicLong(0L)
    private val activeStreamingToken = AtomicLong(0L)
    @Volatile
    private var lastStreamedFinishedAtMs: Long = 0L
    private val liveSpeed = AtomicReference(1.0f)
    private val activeCalls: MutableSet<Call> = Collections.synchronizedSet(mutableSetOf())
    private val activeWebSockets: MutableSet<WebSocket> = Collections.synchronizedSet(mutableSetOf())
    private val utteranceWaiters = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    private val legacySpeakerCacheFile: File by lazy {
        File(context.filesDir, "xtts_speakers_cache.json")
    }

    private val singleSpeakerCacheFile: File by lazy {
        File(context.filesDir, "xtts_speaker_v2.json")
    }

    fun clearError() {
        _lastError.value = null
    }

    fun shutdown() {
        stop()
        val oldTts = synchronized(playbackLock) {
            val t = androidTts
            androidTts = null
            androidTtsReady = false
            androidTtsListenerBound = false
            t
        }
        runCatching { oldTts?.stop() }
        runCatching { oldTts?.shutdown() }
        focusController.abandonPlaybackFocus()
    }

    fun updateLiveSpeed(speed: Float) {
        val clamped = clampTtsSpeed(speed)
        liveSpeed.set(clamped)
        synchronized(playbackLock) {
            activeSpeechPlayer?.speed((clamped / activeSpeechSynthSpeed).coerceIn(.25f,4f))
        }
    }

    private data class SpeechTextChunk(
        val messageId: String?,
        val text: String
    )

    private val playbackLock = Any()
    private val streamInputLock = Any()
    private var streamJob: Job? = null
    private var streamWake: Channel<Unit>? = null
    private val streamCompletedSnapshots = ArrayDeque<Pair<String, String>>()
    private var streamCurrentMessageId: String? = null
    private var streamCurrentText = ""
    private var streamClosed = false
    private val micSuppressionCount = AtomicInteger(0)
    private val ownedMicrophones = ConcurrentHashMap.newKeySet<String>()
    private val voiceInputActive: Boolean get() = micSuppressionCount.get() > 0 || ownedMicrophones.isNotEmpty()
    private val autoSpeechPolicy = AutoReplySpeechPolicy()
    private val autoReplyOwner = ThreadLocal<AutoReplySpeechPolicy.Ticket?>()
    @Volatile private var activeAutoReply: Pair<Long, AutoReplySpeechPolicy.Ticket>? = null

    fun setFocusedSession(sessionId: String?) {
        val staleToken = synchronized(playbackLock) {
            autoSpeechPolicy.select(sessionId)
            activeAutoReply?.takeUnless { autoSpeechPolicy.allows(it.second) }?.first
        }
        staleToken?.let(::stopIfToken)
    }

    fun captureAutoReply(sessionId: String): AutoReplySpeechPolicy.Ticket? = autoSpeechPolicy.capture(sessionId)

    /** Synchronous completion callbacks keep their request owner, never the current UI selection. */
    fun <T> withAutoReplyOwner(owner: AutoReplySpeechPolicy.Ticket?, block: () -> T): T {
        val previous = autoReplyOwner.get()
        autoReplyOwner.set(owner)
        try { return block() } finally { autoReplyOwner.set(previous) }
    }

    private fun isPlaybackCurrent(token: Long): Boolean = activeSpeakToken.get() == token &&
        (activeAutoReply?.takeIf { it.first == token }?.let { autoSpeechPolicy.allows(it.second) && !voiceInputActive } != false)

    /**
     * Barge-in: immediately silences any active TTS (regular or streaming) when the user taps the mic
     * and suppresses automatic TTS playback until voice capture ends.
     */
    fun onUserMicStarted(owner: String? = null) {
        if (owner == null) micSuppressionCount.incrementAndGet() else ownedMicrophones.add(owner)
        autoSpeechPolicy.invalidate()
        stop()
    }

    fun onUserMicFinished(owner: String? = null) {
        if (owner == null) micSuppressionCount.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
        else ownedMicrophones.remove(owner)
    }

    fun isVoiceInputSuppressingAutoSpeak(): Boolean = voiceInputActive

    fun speakAutoReply(messageId: String?, rawText: String, settings: VoiceSettings) {
        val owner = autoReplyOwner.get() ?: return
        if (!autoSpeechPolicy.allows(owner)) return
        if (voiceInputActive || !settings.autoSpeakReplies || settings.streamSpeakReplies || rawText.isBlank()) return
        // Avoid double-speaking if the user switched STREAMING -> AFTER_REPLY mid-run.
        if (System.currentTimeMillis() - lastStreamedFinishedAtMs < 3_000L) return
        speakWithOwner(messageId, rawText, settings, owner)
    }

    fun stopIfToken(token: Long) {
        if (token <= 0L) return
        synchronized(playbackLock) {
            if (activeSpeakToken.get() == token || activeStreamingToken.get() == token) stop()
        }
    }

    fun startStreaming(settings: VoiceSettings, owner: AutoReplySpeechPolicy.Ticket?): Long {
        if (owner == null || !autoSpeechPolicy.allows(owner) || voiceInputActive) return 0L
        stop()
        if (voiceInputActive) return 0L
        val wake = Channel<Unit>(Channel.CONFLATED)
        synchronized(streamInputLock) {
            streamCompletedSnapshots.clear()
            streamCurrentMessageId = null
            streamCurrentText = ""
            streamClosed = false
            streamWake = wake
        }

        val token = synchronized(playbackLock) {
            if (!autoSpeechPolicy.allows(owner) || voiceInputActive) return 0L
            cancelPlayback(resetState = false).also { activeAutoReply = it to owner }
        }
        activeStreamingToken.set(token)
        beginLatencyMeasurement(token)
        liveSpeed.set(clampTtsSpeed(settings.ttsSpeed))
        _lastError.value = null

        val policy = SpeechBatchPolicy.forSettings(settings)
        val firstTarget = minOf(policy.firstChars,streamingFirstBatchLimitFor(settings.ttsProvider))
        val nextTarget = minOf(policy.nextChars,streamingBatchLimitFor(settings.ttsProvider))
        val minNextChars = nextTarget / 2

        val launched = scope.launch {
            val rawQueue = Channel<Pair<String, String>>(STREAM_RAW_QUEUE_CAPACITY)
            val chunkChannel = Channel<SpeechTextChunk>(Channel.UNLIMITED)
            try {
                coroutineScope {
                    // Decoupled from AgentEngine.stream.collect: coalesces live text snapshots off the
                    // LLM SSE thread so streaming TTS never blocks token generation or SQLite flushes.
                    val extractorJob = launch(Dispatchers.Default) {
                        var activeMsgId: String? = null
                        var consumedText = ""
                        var sentenceBuffer = StreamingSpeechText(
                            firstChunkChars = firstTarget,
                            nextChunkChars = nextTarget,
                            skipCodeBlocks = settings.skipCodeInTts, minimumPartialChars = policy.partialMinChars
                        )

                        var lastEmissionNanos = System.nanoTime()

                        suspend fun processSnapshot(msgId: String, fullText: String) {
                            if (activeMsgId != null && activeMsgId != msgId) {
                                val prevId = activeMsgId!!
                                sentenceBuffer.appendReady("",finish=true).takeIf {it.isNotBlank()}?.let {rawQueue.send(prevId to it)}
                                consumedText = ""
                                sentenceBuffer = StreamingSpeechText(
                                    firstChunkChars = firstTarget,
                                    nextChunkChars = nextTarget,
                                    skipCodeBlocks = settings.skipCodeInTts, minimumPartialChars = policy.partialMinChars
                                )
                            }
                            activeMsgId = msgId
                            val (delta, nextConsumed) = computeStreamingDelta(consumedText, fullText)
                            consumedText = nextConsumed
                            if (delta.isNotEmpty()) {
                                val sentence = sentenceBuffer.appendReady(delta)
                                if(sentence.isNotBlank()) {
                                    lastEmissionNanos = System.nanoTime()
                                    rawQueue.send(msgId to sentence)
                                }
                            }
                        }

                        suspend fun drainSnapshots(): Boolean {
                            val completed = ArrayList<Pair<String, String>>()
                            val curId: String?
                            val curText: String
                            val closed: Boolean
                            synchronized(streamInputLock) {
                                if (streamWake !== wake) return true
                                while (streamCompletedSnapshots.isNotEmpty()) {
                                    completed += streamCompletedSnapshots.removeFirst()
                                }
                                curId = streamCurrentMessageId
                                curText = streamCurrentText
                                closed = streamClosed
                            }
                            for ((id, txt) in completed) {
                                if (!isActive || activeSpeakToken.get() != token || voiceInputActive) return true
                                processSnapshot(id, txt)
                            }
                            if (curId != null && isActive && activeSpeakToken.get() == token && !voiceInputActive) {
                                processSnapshot(curId, curText)
                            }
                            return closed
                        }

                        try {
                            while (isActive && activeSpeakToken.get() == token && !voiceInputActive) {
                                val sig = withTimeoutOrNull(policy.partialWaitMs) { wake.receiveCatching() }
                                val closed = if (sig != null) drainSnapshots() else false
                                if ((System.nanoTime() - lastEmissionNanos) / 1_000_000 >= policy.partialWaitMs) {
                                    activeMsgId?.let { id ->
                                        val ready = sentenceBuffer.appendReady("",flushPartial=true)
                                        if(ready.isNotBlank()) {rawQueue.send(id to ready);lastEmissionNanos=System.nanoTime()}
                                    }
                                }
                                if (closed || sig?.isClosed == true) break
                            }
                            if (isActive && activeSpeakToken.get() == token && !voiceInputActive) {
                                drainSnapshots()
                                val finalId = activeMsgId
                                if (finalId != null) {
                                    sentenceBuffer.appendReady("",finish=true).takeIf {it.isNotBlank()}?.let {rawQueue.send(finalId to it)}
                                }
                            }
                        } finally {
                            rawQueue.close()
                        }
                    }

                    val batcherJob = launch(Dispatchers.Default) {
                        try {
                            var pendingCarry: Pair<String, String>? = null
                            var isFirstBatch = true
                            while (isActive && activeSpeakToken.get() == token && !voiceInputActive) {
                                val first = pendingCarry ?: rawQueue.receiveCatching().getOrNull() ?: break
                                pendingCarry = null
                                val msgId = first.first
                                val batch = StringBuilder(first.second.trim())
                                val targetLen = if (isFirstBatch) firstTarget else nextTarget
                                val minDesiredChars = if (isFirstBatch) 0 else minNextChars
                                val maxWaitMs = policy.coalesceWaitMs(isFirstBatch, _firstAudioLatencyMs.value != null)
                                val stepWaitMs = maxWaitMs
                                val waitDeadline = System.currentTimeMillis() + maxWaitMs

                                // Drain everything already queued for this message up to targetLen.
                                while (pendingCarry == null && batch.length < targetLen) {
                                    val next = rawQueue.tryReceive().getOrNull() ?: break
                                    val cleanedNext = next.second.trim()
                                    if (cleanedNext.isEmpty()) continue
                                    if (next.first == msgId && (batch.isEmpty() || batch.length + 1 + cleanedNext.length <= targetLen)) {
                                        if (batch.isNotEmpty()) batch.append(' ')
                                        batch.append(cleanedNext)
                                    } else {
                                        pendingCarry = next
                                    }
                                }

                                // Coalesce short sentences so streaming TTS fetches larger, smooth segments
                                // instead of stuttering on half-sentence fragments.
                                while (pendingCarry == null && batch.length < minDesiredChars && isActive && activeSpeakToken.get() == token) {
                                    val remaining = waitDeadline - System.currentTimeMillis()
                                    if (remaining <= 0L) break
                                    val extra = withTimeoutOrNull(minOf(stepWaitMs, remaining)) {
                                        rawQueue.receiveCatching()
                                    } ?: break // timeout — speak what we have now
                                    if (extra.isClosed) break // stream finished
                                    val pair = extra.getOrNull() ?: break
                                    val cleanedExtra = pair.second.trim()
                                    if (cleanedExtra.isEmpty()) continue
                                    if (pair.first == msgId && (batch.isEmpty() || batch.length + 1 + cleanedExtra.length <= targetLen)) {
                                        if (batch.isNotEmpty()) batch.append(' ')
                                        batch.append(cleanedExtra)
                                        // Also drain any additional buffered items that arrived together.
                                        while (pendingCarry == null && batch.length < targetLen) {
                                            val more = rawQueue.tryReceive().getOrNull() ?: break
                                            val cleanedMore = more.second.trim()
                                            if (cleanedMore.isEmpty()) continue
                                            if (more.first == msgId && (batch.isEmpty() || batch.length + 1 + cleanedMore.length <= targetLen)) {
                                                if (batch.isNotEmpty()) batch.append(' ')
                                                batch.append(cleanedMore)
                                            } else {
                                                pendingCarry = more
                                            }
                                        }
                                    } else {
                                        pendingCarry = pair
                                    }
                                }

                                // Sentences emitted by StreamingSpeechText are already cleaned via cleanSpeechMarkdown.
                                val cleaned = batch.toString().trim()
                                if (cleaned.isNotEmpty()) {
                                    if (activeSpeakToken.get() == token && !_isSpeaking.value) {
                                        _isSpeaking.value = true
                                        _speakingMessageId.value = msgId
                                    }
                                    val parts = splitIntoChunks(cleaned, targetLen)
                                    for (part in parts) {
                                        chunkChannel.send(SpeechTextChunk(msgId, part))
                                    }
                                    isFirstBatch = false
                                }
                            }
                        } finally {
                            chunkChannel.close()
                        }
                    }

                    playChunkStream(chunkChannel, settings, token)
                    batcherJob.join()
                    extractorJob.join()
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (activeSpeakToken.get() == token && isActive) {
                    _lastError.value = formatTtsError(t, settings)
                }
            } finally {
                rawQueue.close()
                chunkChannel.close()
                synchronized(streamInputLock) {
                    if (streamWake === wake) {
                        streamWake = null
                        streamCompletedSnapshots.clear()
                        streamCurrentMessageId = null
                        streamCurrentText = ""
                        streamClosed = false
                    }
                }
                if (activeStreamingToken.get() == token) {
                    activeStreamingToken.set(0L)
                }
                if (activeSpeakToken.get() == token) {
                    _playbackProgress.value=_playbackProgress.value.copy(phase=if(_lastError.value==null) SpeechPlaybackPhase.FINISHED else SpeechPlaybackPhase.FAILED, currentWord="", word=null)
                    _isSpeaking.value = false
                    _isPaused.value = false
                    _speakingMessageId.value = null
                    focusController.abandonPlaybackFocus()
                }
            }
        }
        synchronized(playbackLock) {
            if (isPlaybackCurrent(token)) streamJob = launched else launched.cancel()
        }
        return token
    }

    fun isBusyForToken(token: Long): Boolean = token > 0L && activeSpeakToken.get() == token &&
        (speakJob?.isActive == true || streamJob?.isActive == true || _isSpeaking.value)
    fun isTokenCurrent(token: Long): Boolean = token > 0L && activeSpeakToken.get() == token

    fun pause() {
        synchronized(playbackLock) {
            if (!_isSpeaking.value || _isPaused.value) return
            _isPaused.value = true
            _playbackProgress.value=_playbackProgress.value.copy(phase=SpeechPlaybackPhase.PAUSED)
            activeSpeechPlayer?.pause()
            runCatching { androidTts?.stop() }
            utteranceWaiters.values.forEach { it.cancel() }
            utteranceWaiters.clear()
        }
    }

    fun resume() {
        synchronized(playbackLock) {
            if (!_isSpeaking.value || !_isPaused.value) return
            _isPaused.value = false
            _playbackProgress.value=_playbackProgress.value.copy(phase=SpeechPlaybackPhase.BUFFERING)
            activeSpeechPlayer?.resume()

        }
    }

    fun togglePause() {
        if (_isPaused.value) resume() else pause()
    }

    private suspend fun awaitIfPaused(token: Long) {
        while (_isPaused.value && activeSpeakToken.get() == token && currentCoroutineContext().isActive) {
            delay(50)
        }
    }

    fun updateStreaming(messageId: String, visibleText: String, token: Long) {
        val wake: Channel<Unit>
        synchronized(streamInputLock) {
            if (token <= 0L || activeStreamingToken.get() != token || !isPlaybackCurrent(token)) return
            val ch = streamWake ?: return
            if (streamClosed) return
            val prevId = streamCurrentMessageId
            if (prevId != null && prevId != messageId && streamCurrentText.isNotEmpty()) {
                if (streamCompletedSnapshots.size < 64) {
                    streamCompletedSnapshots.addLast(prevId to streamCurrentText)
                }
            }
            streamCurrentMessageId = messageId
            streamCurrentText = visibleText
            wake = ch
        }
        wake.trySend(Unit)
    }

    fun finishStreaming(token: Long) {
        val wake: Channel<Unit>
        synchronized(streamInputLock) {
            if (token <= 0L || activeStreamingToken.get() != token || !isPlaybackCurrent(token)) return
            val ch = streamWake ?: return
            streamClosed = true
            wake = ch
        }
        lastStreamedFinishedAtMs = System.currentTimeMillis()
        wake.trySend(Unit)
        wake.close()
    }

    fun speak(messageId: String?, rawText: String, settings: VoiceSettings) {
        speakWithOwner(messageId, rawText, settings, null)
    }

    private fun speakWithOwner(messageId: String?, rawText: String, settings: VoiceSettings,
        owner: AutoReplySpeechPolicy.Ticket?) {
        if (owner != null && (!autoSpeechPolicy.allows(owner) || voiceInputActive)) return
        clearStreamSession()
        val clean = sanitizeForSpeech(rawText, settings.skipCodeInTts)
        if (clean.isBlank()) {
            stop()
            return
        }
        val token = synchronized(playbackLock) {
            if (owner != null && (!autoSpeechPolicy.allows(owner) || voiceInputActive)) return
            cancelPlayback(resetState = false).also { activeAutoReply = owner?.let { ticket -> it to ticket } }
        }
        beginLatencyMeasurement(token)
        liveSpeed.set(clampTtsSpeed(settings.ttsSpeed))

        val chunks = splitIntoProgressiveChunks(
            text = clean,
            firstMaxLen = SpeechBatchPolicy.forSettings(settings).firstChars,
            nextMaxLen = SpeechBatchPolicy.forSettings(settings).nextChars
        )
        if (chunks.isEmpty()) {
            stop()
            return
        }

        synchronized(playbackLock) {
            if (!isPlaybackCurrent(token)) return
            _isSpeaking.value = true
            _speakingMessageId.value = messageId
            _lastError.value = null
        }

        val chunkChannel = Channel<SpeechTextChunk>(chunks.size.coerceAtLeast(1))
        for (chunk in chunks) {
            chunkChannel.trySend(SpeechTextChunk(messageId, chunk))
        }
        chunkChannel.close()

        val launched = scope.launch {
            try {
                playChunkStream(chunkChannel, settings, token)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (activeSpeakToken.get() == token && isActive) {
                    _lastError.value = formatTtsError(t, settings)
                }
            } finally {
                if (activeSpeakToken.get() == token) {
                    _playbackProgress.value=_playbackProgress.value.copy(phase=if(_lastError.value==null) SpeechPlaybackPhase.FINISHED else SpeechPlaybackPhase.FAILED, currentWord="", word=null)
                    _isSpeaking.value = false
                    _isPaused.value = false
                    _speakingMessageId.value = null
                    focusController.abandonPlaybackFocus()
                }
            }
        }
        synchronized(playbackLock) {
            if (isPlaybackCurrent(token)) speakJob = launched else launched.cancel()
        }
    }

    private suspend fun playChunkStream(
        chunkChannel: ReceiveChannel<SpeechTextChunk>,
        settings: VoiceSettings,
        token: Long
    ) {
        if (!isPlaybackCurrent(token)) return
        focusController.requestPlaybackFocus(
            onTransientLoss = { pause() },
            onPermanentLoss = { stop() },
            onBecomingNoisy = { pause() }
        )
        when (settings.ttsProvider) {
            TtsProviderType.MICROSOFT_EDGE -> playNetworkSpeechStream(chunkChannel, settings, token)
            TtsProviderType.XTTS_V2, TtsProviderType.XTTS_EXTERNAL ->
                if (settings.ttsHttp.transport == com.forgemind.app.data.model.SpeechTransport.WEBSOCKET)
                    playNetworkSpeechStream(chunkChannel, settings, token) else playNetworkSpeechStream(chunkChannel, settings, token, nativeXtts = true)
            TtsProviderType.OPENAI_TTS, TtsProviderType.CUSTOM_HTTP -> playNetworkSpeechStream(chunkChannel, settings, token)
            TtsProviderType.ANDROID_TTS -> playAndroidStream(
                chunkChannel,
                settings.xttsLanguage.ifBlank { settings.sttLanguage },
                token
            )
        }
    }

    private fun clearStreamSession() {
        val oldWake: Channel<Unit>?
        synchronized(streamInputLock) {
            oldWake = streamWake
            streamWake = null
            streamCompletedSnapshots.clear()
            streamCurrentMessageId = null
            streamCurrentText = ""
            streamClosed = false
        }
        oldWake?.cancel()
        val oldJob: Job?
        synchronized(playbackLock) {
            oldJob = streamJob
            streamJob = null
        }
        oldJob?.cancel()
    }

    fun stop() {
        clearStreamSession()
        cancelPlayback(resetState = true)
    }

    private fun cancelActiveHttpCalls() {
        val snapshot = synchronized(activeCalls) { activeCalls.toList() }
        snapshot.forEach { call -> runCatching { call.cancel() } }
        synchronized(activeCalls) { activeCalls.clear() }
        val wsSnapshot = synchronized(activeWebSockets) { activeWebSockets.toList() }
        wsSnapshot.forEach { ws -> runCatching { ws.cancel() } }
        synchronized(activeWebSockets) { activeWebSockets.clear() }
    }

    private fun cancelPlayback(resetState: Boolean): Long {
        val nextToken = activeSpeakToken.incrementAndGet()
        val oldSpeakJob: Job?
        val oldAndroidTts: TextToSpeech?
        synchronized(playbackLock) {
            activeAutoReply = null
            activeSpeechPlayer?.stop(); activeSpeechPlayer = null; activeSpeechSynthSpeed = 1f
            oldSpeakJob = speakJob
            speakJob = null
            oldAndroidTts = androidTts
        }
        oldSpeakJob?.cancel()
        cancelActiveHttpCalls()
        utteranceWaiters.values.forEach { it.cancel() }
        utteranceWaiters.clear()
        _isPaused.value = false
        if (resetState) {
            _playbackProgress.value=SpeechPlaybackProgress(phase=SpeechPlaybackPhase.CANCELLED)
            _isSpeaking.value = false
            _speakingMessageId.value = null
            focusController.abandonPlaybackFocus()
        }
        if (oldAndroidTts != null) scope.launch(Dispatchers.IO) { runCatching {oldAndroidTts.stop()} }
        return nextToken
    }

    private fun voiceSecrets(settings: VoiceSettings?): List<String> = if (settings == null) {
        emptyList()
    } else {
        listOf(
            settings.openAiTtsKey,
            settings.xttsBearerToken,
            settings.xttsExternalBearerToken,
            settings.xttsCfClientSecret,
            settings.sttApiKey
        )
    }

    private fun formatTtsError(t: Throwable, settings: VoiceSettings? = null): String {
        SpeechFailure.localized(context,t.message)?.let {return it}
        val cls = t::class.java.simpleName
        val rawMsg = t.message?.trim().orEmpty()
        val msg = VoiceTempFileCleaner.redactSecrets(rawMsg, voiceSecrets(settings))
        val isEof = t is EOFException || t is ProtocolException ||
            msg.contains("EOF", ignoreCase = true) ||
            msg.contains("unexpected end of stream", ignoreCase = true)
        return if (isEof) {
            val engineHint = when (settings?.ttsProvider) {
                TtsProviderType.MICROSOFT_EDGE -> "Microsoft Edge TTS"
                TtsProviderType.OPENAI_TTS -> "OpenAI TTS"
                TtsProviderType.ANDROID_TTS -> "Android TTS"
                else -> "XTTS"
            }
            "TTS stream error ($cls): server closed the audio stream early. Check $engineHint or retry."
        } else {
            "TTS error: ${msg.ifBlank { cls }}"
        }
    }

    suspend fun testAndLoadXttsVoices(settings: VoiceSettings): XttsHealthStatus =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = settings.activeXttsBaseUrl().trim().trimEnd('/')
                if (base.isBlank()) {
                    error(
                        if (settings.ttsProvider == TtsProviderType.XTTS_EXTERNAL) {
                            "Specify external XTTS URL (e.g. https://....trycloudflare.com)"
                        } else {
                            "Specify local XTTS-v2 server URL (e.g. http://192.168.1.100:8020)"
                        }
                    )
                }
                cleanupLegacySpeakerCache()

                val hReq = buildXttsRequestBuilder("$base/health", settings).get().build()
                var healthDefaultVoice: String? = null
                val healthSummary = client.newCall(hReq).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    val ct = resp.header("Content-Type").orEmpty().lowercase()
                    if (ct.contains("text/html") || body.trimStart().startsWith("<!DOCTYPE html", ignoreCase = true) || body.contains("cloudflareaccess", ignoreCase = true)) {
                        error("Server returned an HTML login page (Cloudflare Access). Provide CF-Access-Client-Id and CF-Access-Client-Secret.")
                    }
                    if (!resp.isSuccessful) error("Health HTTP ${resp.code} ($base/health): ${body.take(250)}")
                    val obj = LlmHttpFactory.json.parseToJsonElement(body).jsonObject
                    val dev = (obj["device"] as? JsonPrimitive)?.contentOrNull ?: "?"
                    val pitch = obj["pitch"]?.toString() ?: "0"
                    healthDefaultVoice = sanitizeVoiceName((obj["default_voice"] as? JsonPrimitive)?.contentOrNull)
                    "device=$dev, pitch=$pitch"
                }

                val dir = fetchSpeakerDirectory(base, settings, healthDefaultVoice)
                val voices = dir.voices
                val defVoice = dir.defaultVoice
                val defNote = defVoice?.let { ", default: $it" } ?: ""
                val modeTag = if (settings.ttsProvider == TtsProviderType.XTTS_EXTERNAL) "XTTS External" else "XTTS"
                XttsHealthStatus(
                    ok = true,
                    message = "$modeTag ready ($healthSummary$defNote, voices: ${voices.size})",
                    voices = voices,
                    defaultVoice = defVoice
                )
            }.getOrElse { e ->
                if (e is CancellationException) throw e
                val safeMsg = VoiceTempFileCleaner.redactSecrets(
                    e.message ?: "Failed to connect to XTTS",
                    voiceSecrets(settings)
                )
                XttsHealthStatus(ok = false, message = safeMsg)
            }
        }

    suspend fun loadMicrosoftEdgeVoices(forceRefresh: Boolean = false): Result<List<EdgeNeuralVoice>> =
        withContext(Dispatchers.IO) {
            try {
                Result.success(MicrosoftEdgeTtsClient.fetchVoiceList(client, forceRefresh = forceRefresh))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }


    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    private suspend fun playNetworkSpeechStream(
        chunkChannel: ReceiveChannel<SpeechTextChunk>, settings: VoiceSettings, token: Long,
        nativeXtts: Boolean = false
    ) = coroutineScope {
        data class Prepared(val item: SpeechTextChunk, val audio: SpeechAudioPipe, val index: Int)
        val trace = SpeechPlaybackTrace(emit = { e ->
            android.util.Log.i("ForgeMindVoice", "id=${e.operationId} chunk=${e.chunk} event=${e.event} elapsed_ms=${e.elapsedMs} chars=${e.chars} bytes=${e.bytes} buffered_bytes=${e.bufferedBytes}")
            if(activeSpeakToken.get()==token && activeSpeechPlayer==null && !_isPaused.value) {
                val phase=when(e.event) {"request_start"->SpeechPlaybackPhase.REQUESTING;"first_byte"->SpeechPlaybackPhase.RECEIVING;else->null}
                if(phase!=null) _playbackProgress.value=_playbackProgress.value.copy(phase=phase,operationId=e.operationId,chunk=e.chunk)
            }
        })
        val audioChannel = Channel<Prepared>(2)
        val allPipes = java.util.Collections.synchronizedSet(mutableSetOf<SpeechAudioPipe>())
        val producerJob = launch(Dispatchers.IO) {
            val carry = java.util.ArrayDeque<SpeechTextChunk>()
            var index = 0
            var latents: LoadedSpeakerLatents? = null
            var edgeUnavailable = false
            var lastEdgeRequestAt = 0L
            try {
                while (activeSpeakToken.get() == token && isActive) {
                    val first = if(carry.isNotEmpty()) carry.removeFirst() else chunkChannel.receiveCatching().getOrNull() ?: break
                    val batch = StringBuilder(first.text.trim())
                    // Drain text already available at dispatch; never wait to make a larger request.
                    while(carry.isEmpty()) {
                        val next = chunkChannel.tryReceive().getOrNull() ?: break
                        if(next.messageId != first.messageId) {carry.addLast(next);break}
                        if(next.text.isNotBlank()) {if(batch.isNotEmpty()) batch.append(' ');batch.append(next.text.trim())}
                    }
                    val rawParts = splitIntoChunks(batch.toString(),SpeechBatchPolicy.forSettings(settings).nextChars)
                    val parts = if(settings.ttsProvider==TtsProviderType.MICROSOFT_EDGE) rawParts.flatMap {part ->
                        val voice=MicrosoftEdgeTtsClient.resolveVoiceForText(settings.edgeTtsVoice,part,settings.sttLanguage.ifBlank {settings.xttsLanguage})
                        MicrosoftEdgeTtsClient.splitForRequest(part,voice,liveSpeed.get(),settings.edgeTtsPitchHz)
                    } else rawParts
                    if(parts.isEmpty()) continue
                    parts.drop(1).asReversed().forEach {carry.addFirst(SpeechTextChunk(first.messageId,it))}
                    val text = parts.first()
                    if(settings.ttsProvider==TtsProviderType.MICROSOFT_EDGE && !MicrosoftEdgeTtsClient.hasSpeakableContent(text)) continue
                    val item = SpeechTextChunk(first.messageId,text)
                    val pipe = SpeechAudioPipe(); allPipes.add(pipe)
                    val partIndex = index++
                    audioChannel.send(Prepared(item,pipe,partIndex))
                    val endpoint = SpeechHttpRequest.endpoint(settings,com.forgemind.app.data.model.SpeechEndpointRole.TTS)
                        .copy(speed=when {
                            nativeXtts -> liveSpeed.get().coerceIn(.5f,2f)
                            settings.ttsProvider==TtsProviderType.MICROSOFT_EDGE -> liveSpeed.get().coerceIn(.6f,2f)
                            else -> liveSpeed.get().coerceIn(.25f,4f)
                        })
                    if(settings.ttsProvider==TtsProviderType.MICROSOFT_EDGE) {
                        if(edgeUnavailable) {pipe.begin(SpeechAudioFormat(androidFallback=true));pipe.finish();continue}
                        trace.event(partIndex,"request_start",text.length)
                        val since=System.currentTimeMillis()-lastEdgeRequestAt
                        if(lastEdgeRequestAt>0 && since<EDGE_MIN_REQUEST_GAP_MS) delay(EDGE_MIN_REQUEST_GAP_MS-since)
                        lastEdgeRequestAt=System.currentTimeMillis()
                        try {
                            val voice=MicrosoftEdgeTtsClient.resolveVoiceForText(settings.edgeTtsVoice,text,settings.sttLanguage.ifBlank {settings.xttsLanguage})
                            MicrosoftEdgeTtsClient.synthesizeMp3(client,text,voice,endpoint.speed,settings.edgeTtsPitchHz,
                                onWebSocketOpened={activeWebSockets.add(it)},onWebSocketClosed={activeWebSockets.remove(it)},
                                isStillActive={activeSpeakToken.get()==token && isActive},onAudioChunk={bytes ->
                                    if(!pipe.format.isCompleted) {
                                        pipe.begin(SpeechAudioFormat(com.forgemind.app.data.model.SpeechSocketAudio.MP3,24000,1,endpoint.speed))
                                        trace.event(partIndex,"first_byte",text.length)
                                    }
                                    val first=pipe.receivedBytes()==0L;pipe.writeAudio(bytes)
                                    if(first) trace.event(partIndex,"audio_ready",text.length,pipe.receivedBytes(),pipe.bufferedBytes())
                                })
                            pipe.finish();trace.event(partIndex,"request_end",text.length,pipe.receivedBytes())
                        } catch(cancelled:CancellationException) {pipe.close();throw cancelled}
                        catch(failure:Exception) {
                            if(!pipe.format.isCompleted && pipe.receivedBytes()==0L && activeSpeakToken.get()==token && isActive) {
                                edgeUnavailable=true;pipe.begin(SpeechAudioFormat(androidFallback=true));pipe.finish()
                            } else {pipe.fail(IOException("Speech stream failed after partial audio"));throw failure}
                        }
                    } else if(nativeXtts) {
                        val base=settings.activeXttsBaseUrl().trim().trimEnd('/')
                        val spk=latents ?: getCachedOrFetchSingleSpeaker(base,settings).also {latents=it}
                        val payload=buildXttsStreamPayload(text,settings.xttsLanguage.ifBlank {Locale.getDefault().language},
                            spk.speakerEmbedding,spk.gptCondLatent,settings.xttsPitch,settings.xttsKeepTempo,endpoint.speed)
                        val request=buildXttsRequestBuilder("$base/tts_stream",settings)
                            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
                        SpeechHttpTransport().stream(endpoint,text,pipe,trace,partIndex,requestOverride=request,nativePcm=true) {call,active ->
                            if(active) activeCalls.add(call) else activeCalls.remove(call)
                        }
                    } else SpeechHttpTransport().stream(endpoint,text,pipe,trace,partIndex) {call,active ->
                        if(active) activeCalls.add(call) else activeCalls.remove(call)
                    }
                }
            } finally {audioChannel.close()}
        }
        try {
            for(prepared in audioChannel) {
                if(!isPlaybackCurrent(token) || !isActive) break
                _playbackProgress.value=SpeechPlaybackProgress(
                    phase=if(_isPaused.value) SpeechPlaybackPhase.PAUSED else SpeechPlaybackPhase.REQUESTING,
                    spokenText=prepared.item.text,operationId=trace.operationId,chunk=prepared.index)
                val format=prepared.audio.format.await()
                if(format.androidFallback) {
                    try {
                        val fallback=Channel<SpeechTextChunk>(Channel.UNLIMITED)
                        splitIntoChunks(prepared.item.text,4000).forEach {fallback.trySend(SpeechTextChunk(prepared.item.messageId,it))}
                        fallback.close();playAndroidStream(fallback,settings.xttsLanguage.ifBlank {settings.sttLanguage},token)
                    } finally {prepared.audio.close();allPipes.remove(prepared.audio)}
                    continue
                }
                val decoder=SpeechStreamingPlayer(context)
                val registered=synchronized(playbackLock) {
                    if(!isPlaybackCurrent(token) || !isActive) false else {
                        activeSpeechPlayer=decoder; activeSpeechSynthSpeed=format.synthesizedSpeed
                        _playbackProgress.value=SpeechPlaybackProgress(
                            phase=if(_isPaused.value) SpeechPlaybackPhase.PAUSED else SpeechPlaybackPhase.BUFFERING,
                            spokenText=prepared.item.text,operationId=trace.operationId,chunk=prepared.index)
                        if(prepared.item.messageId!=null) _speakingMessageId.value=prepared.item.messageId
                        true
                    }
                }
                if(!registered) {prepared.audio.close();break}
                try {
                    decoder.play(prepared.audio,(liveSpeed.get()/format.synthesizedSpeed).coerceIn(.25f,4f),_isPaused.value,
                        current={isPlaybackCurrent(token)},
                        onPlaying={
                            if(activeSpeakToken.get()==token && !_isPaused.value) _playbackProgress.value=_playbackProgress.value.copy(phase=SpeechPlaybackPhase.PLAYING)
                            trace.event(prepared.index,"player_playing",prepared.item.text.length)
                        },
                        onBuffering={
                            if(activeSpeakToken.get()==token && !_isPaused.value) _playbackProgress.value=_playbackProgress.value.copy(phase=SpeechPlaybackPhase.BUFFERING)
                            trace.event(prepared.index,"buffering",prepared.item.text.length,prepared.audio.receivedBytes(),prepared.audio.bufferedBytes())
                        },onPositionUs={position ->
                            if(activeSpeakToken.get()==token) {
                                val word=SpeechTimings.current(prepared.audio.timings,position)
                                val value=_playbackProgress.value
                                if(value.word!=word) _playbackProgress.value=value.copy(word=word,
                                    currentWord=word?.let {prepared.item.text.substring(it.textStart,it.textEnd)}.orEmpty())
                            }
                        },onAudioStarted={recordMediaPlaybackStarted(token);trace.event(prepared.index,"audio_playout_start",prepared.item.text.length)},
                        onUnderrun={trace.event(prepared.index,"audio_underrun",prepared.item.text.length,bufferedBytes=prepared.audio.bufferedBytes())})
                    trace.event(prepared.index,"playback_end",prepared.item.text.length,prepared.audio.receivedBytes())
                    if(activeSpeakToken.get()==token) _playbackProgress.value=_playbackProgress.value.copy(phase=SpeechPlaybackPhase.BUFFERING,currentWord="",word=null)
                } finally {
                    synchronized(playbackLock) {if(activeSpeechPlayer===decoder) {activeSpeechPlayer=null;activeSpeechSynthSpeed=1f}}
                    allPipes.remove(prepared.audio)
                }
            }
            producerJob.join()
        } finally {
            producerJob.cancel()
            synchronized(allPipes) {allPipes.forEach {it.close()};allPipes.clear()}
            audioChannel.cancel()
        }
    }

    private suspend fun playAndroidStream(
        chunkChannel: ReceiveChannel<SpeechTextChunk>,
        language: String,
        token: Long
    ) {
        var initializedTts: TextToSpeech? = null
        var idx = 0

        for (item in chunkChannel) {
            if (!isPlaybackCurrent(token) || !currentCoroutineContext().isActive) break
            val chunk = item.text.trim()
            if (chunk.isEmpty()) continue

            val tts = initializedTts ?: run {
                val ready = CompletableDeferred<Boolean>()
                withContext(Dispatchers.Main) {
                    val existingReady = synchronized(playbackLock) { androidTts != null && androidTtsReady }
                    if (existingReady) {
                        ready.complete(true)
                    } else {
                        val stale = synchronized(playbackLock) {
                            val old = androidTts
                            androidTts = null
                            androidTtsReady = false
                            androidTtsListenerBound = false
                            old
                        }
                        runCatching { stale?.shutdown() }
                        val created = TextToSpeech(context.applicationContext) { status ->
                            val ok = (status == TextToSpeech.SUCCESS)
                            synchronized(playbackLock) {
                                androidTtsReady = ok
                            }
                            ready.complete(ok)
                        }
                        synchronized(playbackLock) {
                            androidTts = created
                        }
                    }
                }
                if (!ready.await()) error("Android system TTS failed to initialize")
                val engine = synchronized(playbackLock) { androidTts } ?: return
                val shouldBind = synchronized(playbackLock) {
                    if (!androidTtsListenerBound) {
                        androidTtsListenerBound = true
                        true
                    } else {
                        false
                    }
                }
                if (shouldBind) {
                    runCatching {
                        engine.setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                    }
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            recordMediaPlaybackStarted(activeSpeakToken.get())
                        }
                        override fun onDone(utteranceId: String?) {
                            utteranceId?.let { utteranceWaiters.remove(it)?.complete(Unit) }
                        }
                        @Suppress("OVERRIDE_DEPRECATION")
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            utteranceId?.let {
                                val waiter = utteranceWaiters.remove(it)
                                if (_isPaused.value) waiter?.cancel()
                                else waiter?.completeExceptionally(IllegalStateException("Android system TTS error"))
                            }
                        }
                        override fun onError(utteranceId: String?, errorCode: Int) {
                            utteranceId?.let {
                                val waiter = utteranceWaiters.remove(it)
                                if (_isPaused.value) waiter?.cancel()
                                else waiter?.completeExceptionally(IllegalStateException("Android system TTS error (code $errorCode)"))
                            }
                        }
                        override fun onStop(utteranceId: String?, interrupted: Boolean) {
                            utteranceId?.let { utteranceWaiters.remove(it)?.cancel() }
                        }
                    })
                }
                val cleanLang = language.trim().lowercase()
                val locale = when {
                    cleanLang.startsWith("en") -> Locale.US
                    cleanLang.isNotBlank() -> Locale.forLanguageTag(cleanLang)
                    else -> Locale.getDefault()
                }
                engine.language = locale
                initializedTts = engine
                engine
            }

            if (item.messageId != null && activeSpeakToken.get() == token) {
                _speakingMessageId.value = item.messageId
            }

            while (activeSpeakToken.get() == token && currentCoroutineContext().isActive) {
                awaitIfPaused(token)
                if (activeSpeakToken.get() != token || !currentCoroutineContext().isActive) break
                tts.setSpeechRate(liveSpeed.get().coerceIn(0.5f, 2.5f))
                val uttId = "fm_${token}_${idx}_${System.nanoTime()}"
                val waiter = CompletableDeferred<Unit>()
                utteranceWaiters[uttId] = waiter
                val res = synchronized(playbackLock) {
                    if (!isPlaybackCurrent(token)) {
                        utteranceWaiters.remove(uttId)
                        return
                    }
                    tts.speak(chunk, TextToSpeech.QUEUE_FLUSH, null, uttId)
                }
                if (res != TextToSpeech.SUCCESS) {
                    utteranceWaiters.remove(uttId)
                    error("Android TTS failed to enqueue utterance (code $res)")
                }
                var pausedInterrupt = false
                try {
                    val timeoutMs = maxOf(45_000L, chunk.length * 120L)
                    withTimeoutOrNull(timeoutMs) {
                        waiter.await()
                    }
                } catch (cancel: CancellationException) {
                    if (_isPaused.value && activeSpeakToken.get() == token && currentCoroutineContext().isActive) {
                        pausedInterrupt = true
                    } else {
                        throw cancel
                    }
                } finally {
                    utteranceWaiters.remove(uttId)
                }
                if (pausedInterrupt) {
                    awaitIfPaused(token)
                    // Re-speak the paused chunk cleanly on resume without losing position in the message.
                    continue
                }
                break
            }
            idx++
        }
    }

    private fun cleanupLegacySpeakerCache() {
        if (legacySpeakerCacheFile.exists()) {
            runCatching { legacySpeakerCacheFile.delete() }
        }
    }

    private fun fetchSpeakerDirectory(
        baseUrl: String,
        settings: VoiceSettings,
        fallbackDefault: String? = null
    ): XttsSpeakerDirectory {
        // 1) Fast lightweight endpoint (~1.5 KB instead of ~28 MB)
        val fastReq = buildXttsRequestBuilder("$baseUrl/speakers", settings).get().build()
        val fastResult = runCatching {
            client.newCall(fastReq).execute().use { resp ->
                if (resp.code == 404 || resp.code == 405) return@use null
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("/speakers HTTP ${resp.code}: ${raw.take(300)}")
                val obj = LlmHttpFactory.json.parseToJsonElement(raw).jsonObject
                val defVoice = sanitizeVoiceName((obj["default_voice"] as? JsonPrimitive)?.contentOrNull)
                    ?: fallbackDefault
                val rawNames = (obj["voices"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    .orEmpty()
                buildSpeakerDirectory(rawNames, defVoice)
            }
        }
        fastResult.getOrNull()?.let { dir ->
            if (dir.voices.isNotEmpty()) return dir
        }

        // 2) Streaming O(1)-memory fallback for legacy /studio_speakers servers
        val legacyReq = buildXttsRequestBuilder("$baseUrl/studio_speakers", settings).get().build()
        return client.newCall(legacyReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                val err = resp.body?.string().orEmpty().take(300)
                error("/studio_speakers HTTP ${resp.code}: $err")
            }
            val stream = resp.body?.byteStream() ?: error("Empty /studio_speakers response")
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8), 64 * 1024).use { reader ->
                val rawNames = extractSpeakerNamesFromStream(reader)
                buildSpeakerDirectory(rawNames, fallbackDefault)
            }
        }
    }

    private fun getCachedOrFetchSingleSpeaker(
        baseUrl: String,
        settings: VoiceSettings
    ): LoadedSpeakerLatents {
        val requested = sanitizeVoiceName(settings.activeXttsVoice())

        val cached = readSingleSpeakerCache(baseUrl)
        if (cached != null) {
            if (requested == null && cached.second) {
                return cached.first
            }
            if (requested != null && cached.first.voiceName.equals(requested, ignoreCase = true)) {
                return cached.first
            }
        }

        var isDefaultTarget = false
        val targetVoice = if (requested != null) {
            requested
        } else {
            val dir = fetchSpeakerDirectory(baseUrl, settings)
            isDefaultTarget = true
            dir.defaultVoice ?: dir.voices.firstOrNull()
                ?: error("No voice profiles found on XTTS-v2 server")
        }

        // 1) Fast single-speaker endpoint (~450 KB)
        val fastUrl = "$baseUrl/speaker/${Uri.encode(targetVoice)}"
        val fastReq = buildXttsRequestBuilder(fastUrl, settings).get().build()
        val fastLatents = runCatching {
            client.newCall(fastReq).execute().use { resp ->
                if (resp.code == 404 || resp.code == 405) return@use null
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("/speaker HTTP ${resp.code}: ${raw.take(300)}")
                val obj = LlmHttpFactory.json.parseToJsonElement(raw).jsonObject
                parseLatentsObject(targetVoice, obj)
            }
        }.getOrNull()

        val loaded = fastLatents ?: fetchSingleSpeakerFromLegacyStream(baseUrl, settings, targetVoice)

        writeSingleSpeakerCache(baseUrl, loaded, isDefault = isDefaultTarget || loaded.voiceName == targetVoice)
        return loaded
    }

    private fun fetchSingleSpeakerFromLegacyStream(
        baseUrl: String,
        settings: VoiceSettings,
        targetVoice: String
    ): LoadedSpeakerLatents {
        val req = buildXttsRequestBuilder("$baseUrl/studio_speakers", settings).get().build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val err = resp.body?.string().orEmpty().take(300)
                error("/studio_speakers HTTP ${resp.code}: $err")
            }
            val stream = resp.body?.byteStream() ?: error("Empty /studio_speakers response")
            val match = BufferedReader(InputStreamReader(stream, Charsets.UTF_8), 64 * 1024).use { reader ->
                extractSingleSpeakerJsonFromStream(reader, targetVoice)
            } ?: error("Voice \"$targetVoice\" not found on XTTS-v2 server")
            val obj = LlmHttpFactory.json.parseToJsonElement(match.second).jsonObject
            parseLatentsObject(match.first, obj)
        }
    }

    private fun parseLatentsObject(voiceName: String, obj: JsonObject): LoadedSpeakerLatents {
        val spkEmb = obj["speaker_embedding"]?.jsonArray
            ?: error("Missing speaker_embedding for voice $voiceName")
        val gptLat = obj["gpt_cond_latent"]?.jsonArray
            ?: error("Missing gpt_cond_latent for voice $voiceName")
        return LoadedSpeakerLatents(
            voiceName = voiceName,
            speakerEmbedding = spkEmb,
            gptCondLatent = gptLat
        )
    }

    private fun readSingleSpeakerCache(baseUrl: String): Pair<LoadedSpeakerLatents, Boolean>? {
        if (!singleSpeakerCacheFile.exists()) return null
        return runCatching {
            val root = LlmHttpFactory.json.parseToJsonElement(singleSpeakerCacheFile.readText()).jsonObject
            if ((root["baseUrl"] as? JsonPrimitive)?.contentOrNull != baseUrl) return null
            val voice = sanitizeVoiceName((root["voice"] as? JsonPrimitive)?.contentOrNull) ?: return null
            val isDefault = (root["isDefault"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false
            val spk = root["speaker_embedding"]?.jsonArray ?: return null
            val gpt = root["gpt_cond_latent"]?.jsonArray ?: return null
            LoadedSpeakerLatents(voice, spk, gpt) to isDefault
        }.getOrNull()
    }

    private fun writeSingleSpeakerCache(baseUrl: String, latents: LoadedSpeakerLatents, isDefault: Boolean) {
        runCatching {
            val payload = buildJsonObject {
                put("baseUrl", JsonPrimitive(baseUrl))
                put("voice", JsonPrimitive(latents.voiceName))
                put("isDefault", JsonPrimitive(isDefault))
                put("speaker_embedding", latents.speakerEmbedding)
                put("gpt_cond_latent", latents.gptCondLatent)
            }
            singleSpeakerCacheFile.writeText(payload.toString())
        }
    }

    companion object {
        private const val RESERVED_META_SPEAKER = "__default__"

        fun sanitizeVoiceName(name: String?): String? =
            name?.trim()?.takeIf { it.isNotBlank() && !it.equals(RESERVED_META_SPEAKER, ignoreCase = true) }

        fun buildSpeakerDirectory(
            rawVoices: List<String>,
            preferredDefault: String? = null
        ): XttsSpeakerDirectory {
            val filtered = rawVoices
                .mapNotNull(::sanitizeVoiceName)
                .distinct()
            val cleanPreferred = sanitizeVoiceName(preferredDefault)
            val resolvedDefault = cleanPreferred
                ?.let { pref -> filtered.firstOrNull { it.equals(pref, ignoreCase = true) } ?: pref }
                ?: filtered.firstOrNull()
            val ordered = if (resolvedDefault != null) {
                filtered.sortedWith(
                    compareByDescending<String> { it.equals(resolvedDefault, ignoreCase = true) }
                        .thenBy { it }
                )
            } else {
                filtered.sorted()
            }
            return XttsSpeakerDirectory(voices = ordered, defaultVoice = resolvedDefault)
        }

        private class JsonCharCursor(private val r: Reader) {
            private var buf: Int = -2

            fun peek(): Int {
                if (buf == -2) buf = r.read()
                return buf
            }

            fun next(): Int {
                val c = peek()
                buf = -2
                return c
            }

            fun skipWhitespace() {
                while (true) {
                    val c = peek()
                    if (c == ' '.code || c == '\t'.code || c == '\r'.code || c == '\n'.code) {
                        next()
                    } else {
                        break
                    }
                }
            }
        }

        private fun malformedSpeakerCatalog(code: String): Nothing =
            throw IOException("Invalid XTTS speaker catalog ($code)")

        private fun readJsonString(cur: JsonCharCursor): String {
            cur.skipWhitespace()
            if (cur.next() != '"'.code) malformedSpeakerCatalog("EXPECTED_STRING")
            val sb = StringBuilder(32)
            while (true) {
                val c = cur.next()
                if (c < 0) malformedSpeakerCatalog("UNEXPECTED_EOF")
                if (c < 0x20) malformedSpeakerCatalog("UNESCAPED_CONTROL_CHARACTER")
                when (c) {
                    '"'.code -> return sb.toString()
                    '\\'.code -> {
                        val esc = cur.next()
                        if (esc < 0) malformedSpeakerCatalog("UNTERMINATED_ESCAPE")
                        when (esc) {
                            '"'.code -> sb.append('"')
                            '\\'.code -> sb.append('\\')
                            '/'.code -> sb.append('/')
                            'b'.code -> sb.append('\b')
                            'f'.code -> sb.append('\u000C')
                            'n'.code -> sb.append('\n')
                            'r'.code -> sb.append('\r')
                            't'.code -> sb.append('\t')
                            'u'.code -> {
                                var value = 0
                                repeat(4) {
                                    val h = cur.next()
                                    if (h < 0) malformedSpeakerCatalog("UNTERMINATED_UNICODE_ESCAPE")
                                    val digit = when (h) {
                                        in '0'.code..'9'.code -> h - '0'.code
                                        in 'a'.code..'f'.code -> h - 'a'.code + 10
                                        in 'A'.code..'F'.code -> h - 'A'.code + 10
                                        else -> -1
                                    }
                                    if (digit < 0) malformedSpeakerCatalog("INVALID_UNICODE_ESCAPE")
                                    value = value * 16 + digit
                                }
                                sb.append(value.toChar())
                            }
                            else -> malformedSpeakerCatalog("INVALID_ESCAPE")
                        }
                    }
                    else -> sb.append(c.toChar())
                }
            }
        }

        private fun consumeJsonValue(cur: JsonCharCursor, out: StringBuilder? = null) {
            cur.skipWhitespace()
            val first = cur.peek()
            if (first < 0) malformedSpeakerCatalog("UNEXPECTED_EOF")
            if (first == ','.code || first == '}'.code || first == ']'.code) malformedSpeakerCatalog("EXPECTED_VALUE")
            if (first == '{'.code || first == '['.code) {
                var depth = 0
                var inString = false
                var escaped = false
                while (true) {
                    val c = cur.next()
                    if (c < 0) malformedSpeakerCatalog("UNEXPECTED_EOF")
                    if (out != null) {
                        if (out.length >= 8 * 1024 * 1024) malformedSpeakerCatalog("SPEAKER_OBJECT_TOO_LARGE")
                        out.append(c.toChar())
                    }
                    if (inString) {
                        if (escaped) {
                            escaped = false
                        } else if (c == '\\'.code) {
                            escaped = true
                        } else if (c == '"'.code) {
                            inString = false
                        }
                    } else {
                        when (c) {
                            '"'.code -> inString = true
                            '{'.code, '['.code -> depth++
                            '}'.code, ']'.code -> {
                                depth--
                                if (depth == 0) return
                            }
                        }
                    }
                }
            } else if (first == '"'.code) {
                cur.next()
                out?.append('"')
                var escaped = false
                while (true) {
                    val c = cur.next()
                    if (c < 0) malformedSpeakerCatalog("UNEXPECTED_EOF")
                    out?.append(c.toChar())
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\'.code) {
                        escaped = true
                    } else if (c == '"'.code) {
                        return
                    }
                }
            } else {
                while (true) {
                    val c = cur.peek()
                    if (c < 0 || c == ','.code || c == '}'.code || c == ']'.code ||
                        c == ' '.code || c == '\t'.code || c == '\r'.code || c == '\n'.code
                    ) {
                        return
                    }
                    cur.next()
                    out?.append(c.toChar())
                }
            }
        }

        /**
         * Reads only top-level speaker names from a potentially 30MB /studio_speakers JSON stream
         * using O(1) memory (never allocates arrays/tensors).
         */
        fun extractSpeakerNamesFromStream(reader: Reader): List<String> {
            val cur = JsonCharCursor(reader)
            cur.skipWhitespace()
            if (cur.next() != '{'.code) malformedSpeakerCatalog("EXPECTED_OBJECT")
            val names = mutableListOf<String>()
            cur.skipWhitespace()
            if (cur.peek() == '}'.code) {
                cur.next()
                return names
            }
            while (true) {
                val key = readJsonString(cur)
                cur.skipWhitespace()
                if (cur.next() != ':'.code) malformedSpeakerCatalog("EXPECTED_COLON")
                names += key
                consumeJsonValue(cur, out = null)
                cur.skipWhitespace()
                val sep = cur.next()
                if (sep == ','.code) continue
                if (sep == '}'.code) break
                malformedSpeakerCatalog(if (sep < 0) "UNEXPECTED_EOF" else "EXPECTED_SEPARATOR")
            }
            return names
        }

        /**
         * Streams /studio_speakers JSON and extracts ONLY the raw JSON object for the requested voice
         * (skipping reserved meta entries and all unrelated speakers in O(1) memory).
         */
        fun extractSingleSpeakerJsonFromStream(
            reader: Reader,
            targetVoice: String?
        ): Pair<String, String>? {
            val cur = JsonCharCursor(reader)
            cur.skipWhitespace()
            if (cur.next() != '{'.code) malformedSpeakerCatalog("EXPECTED_OBJECT")
            cur.skipWhitespace()
            if (cur.peek() == '}'.code) {
                cur.next()
                return null
            }
            val cleanTarget = sanitizeVoiceName(targetVoice)
            var fallbackMatch: Pair<String, String>? = null
            while (true) {
                val key = readJsonString(cur)
                cur.skipWhitespace()
                if (cur.next() != ':'.code) malformedSpeakerCatalog("EXPECTED_COLON")
                val allowed = sanitizeVoiceName(key) != null
                val exactMatch = allowed && cleanTarget != null && key.equals(cleanTarget, ignoreCase = true)
                val takeAsFallback = allowed && fallbackMatch == null
                if (exactMatch || takeAsFallback) {
                    val sb = StringBuilder(64 * 1024)
                    consumeJsonValue(cur, out = sb)
                    val pair = key to sb.toString()
                    if (exactMatch || cleanTarget == null) {
                        return pair
                    }
                    fallbackMatch = pair
                } else {
                    consumeJsonValue(cur, out = null)
                }
                cur.skipWhitespace()
                val sep = cur.next()
                if (sep == ','.code) continue
                if (sep == '}'.code) break
                malformedSpeakerCatalog(if (sep < 0) "UNEXPECTED_EOF" else "EXPECTED_SEPARATOR")
            }
            return fallbackMatch
        }
        fun buildXttsRequestBuilder(url: String, settings: VoiceSettings): Request.Builder {
            val endpoint = SpeechHttpRequest.endpoint(settings, com.forgemind.app.data.model.SpeechEndpointRole.TTS)
            return SpeechHttpRequest.auth(Request.Builder().url(url), endpoint, SpeechHttpRequest.validateAddress(url))
        }

        const val XTTS_CHUNK_MAX_LEN = 220
        const val EDGE_FIRST_CHUNK_MAX_LEN = 96
        const val EDGE_CHUNK_MAX_LEN = 480
        fun edgeRequestLimit(first: Boolean): Int = if (first) EDGE_FIRST_CHUNK_MAX_LEN else EDGE_CHUNK_MAX_LEN
        const val OPENAI_FIRST_CHUNK_MAX_LEN = 128
        const val OPENAI_CHUNK_MAX_LEN = 1200
        const val ANDROID_TTS_CHUNK_MAX_LEN = 1000
        private const val XTTS_PREFETCH_CAPACITY = 3
        private const val EDGE_PREFETCH_CAPACITY = 3
        private const val OPENAI_PREFETCH_CAPACITY = 2
        private const val STREAM_RAW_QUEUE_CAPACITY = 1024
        private const val STREAM_FIRST_MIN_CHARS = 32
        private const val STREAM_NEXT_MIN_CHARS = 420
        private const val EDGE_STREAM_NEXT_MIN_CHARS = 180
        private const val STREAM_FIRST_WAIT_MS = 100L
        private const val STREAM_TEXT_IDLE_FLUSH_MS = 700L
        private const val STREAM_NEXT_WAIT_MS = 650L
        private const val STREAM_NEXT_MAX_WAIT_MS = 1400L
        private const val EDGE_STREAM_NEXT_WAIT_MS = 500L
        private const val EDGE_STREAM_NEXT_MAX_WAIT_MS = 1100L
        private const val EDGE_COALESCE_MIN_CHARS = 200
        private const val EDGE_COALESCE_WAIT_MS = 160L
        private const val EDGE_MIN_REQUEST_GAP_MS = 220L

        /**
         * Computes the incremental delta between previously consumed streaming text and the latest
         * visible text snapshot. Resyncs via longest common prefix if AgentEngine retroactively
         * stripped a partial `<think>` / `<tool_call>` tag across ticks so speech never stalls.
         */
        internal fun computeStreamingDelta(consumedText: String, fullText: String): Pair<String, String> {
            if (fullText == consumedText) return "" to consumedText
            if (fullText.startsWith(consumedText)) {
                return fullText.substring(consumedText.length) to fullText
            }
            val minLen = minOf(consumedText.length, fullText.length)
            var lcp = 0
            while (lcp < minLen && consumedText[lcp] == fullText[lcp]) {
                lcp++
            }
            val delta = if (fullText.length > lcp) fullText.substring(lcp) else ""
            return delta to fullText
        }

        fun firstChunkLimitFor(provider: TtsProviderType): Int = SpeechBatchPolicy.forProvider(provider).firstChars
        fun fullChunkLimitFor(provider: TtsProviderType): Int = SpeechBatchPolicy.forProvider(provider).nextChars
        fun streamingFirstBatchLimitFor(provider: TtsProviderType): Int = firstChunkLimitFor(provider)
        fun streamingBatchLimitFor(provider: TtsProviderType): Int = fullChunkLimitFor(provider)

        fun clampTtsSpeed(speed: Float): Float = speed.coerceIn(0.5f, 2.5f)

        /**
         * Trims excessive leading/trailing digital silence from 16-bit LE mono PCM chunks
         * so adjacent XTTS sentences don't accumulate multi-second artificial pauses.
         */
        fun trimPcm16Silence(
            pcm: ByteArray,
            sampleRate: Int = 24_000,
            keepLeadMs: Int = 25,
            keepTailMs: Int = 85,
            threshold: Int = 320
        ): ByteArray {
            val sampleCount = pcm.size / 2
            if (sampleCount == 0) return ByteArray(0)
            var firstActive = -1
            for (i in 0 until sampleCount) {
                val lo = pcm[i * 2].toInt() and 0xFF
                val hi = pcm[i * 2 + 1].toInt()
                val sample = (hi shl 8) or lo
                if (abs(sample) >= threshold) {
                    firstActive = i
                    break
                }
            }
            if (firstActive < 0) return ByteArray(0)
            var lastActive = firstActive
            for (i in (sampleCount - 1) downTo firstActive) {
                val lo = pcm[i * 2].toInt() and 0xFF
                val hi = pcm[i * 2 + 1].toInt()
                val sample = (hi shl 8) or lo
                if (abs(sample) >= threshold) {
                    lastActive = i
                    break
                }
            }
            val keepLeadSamples = (sampleRate.toLong() * keepLeadMs.coerceAtLeast(0) / 1000L).toInt()
            val keepTailSamples = (sampleRate.toLong() * keepTailMs.coerceAtLeast(0) / 1000L).toInt()
            val startSample = (firstActive - keepLeadSamples).coerceAtLeast(0)
            val endSampleExclusive = (lastActive + 1 + keepTailSamples).coerceAtMost(sampleCount)
            if (startSample == 0 && endSampleExclusive == sampleCount) return pcm
            return pcm.copyOfRange(startSample * 2, endSampleExclusive * 2)
        }

        fun computeTrackPlaybackSpeed(
            liveSpeed: Float,
            synthesizedSpeed: Float,
            serverAppliedSpeed: Boolean
        ): Float {
            val target = clampTtsSpeed(liveSpeed)
            return if (serverAppliedSpeed) {
                val base = clampTtsSpeed(synthesizedSpeed).coerceAtLeast(0.25f)
                (target / base).coerceIn(0.5f, 2.0f)
            } else {
                target.coerceIn(0.5f, 2.0f)
            }
        }

        fun buildXttsStreamPayload(
            text: String,
            language: String,
            speakerEmbedding: JsonArray,
            gptCondLatent: JsonArray,
            pitch: Float,
            keepTempo: Boolean,
            speed: Float = 1.0f
        ): JsonObject = buildJsonObject {
            put("text", JsonPrimitive(text))
            put("language", JsonPrimitive(language))
            put("speaker_embedding", speakerEmbedding)
            put("gpt_cond_latent", gptCondLatent)
            put("add_wav_header", JsonPrimitive(false))
            put("stream_chunk_size", JsonPrimitive(20))
            put("keep_tempo", JsonPrimitive(keepTempo))
            put("pitch", JsonPrimitive(pitch))
            put("speed", JsonPrimitive(clampTtsSpeed(speed)))
        }

        fun buildOpenAiSpeechPayload(
            model: String,
            input: String,
            voice: String,
            speed: Float = 1.0f
        ): JsonObject = buildJsonObject {
            put("model", JsonPrimitive(model))
            put("input", JsonPrimitive(input))
            put("voice", JsonPrimitive(voice))
            put("response_format", JsonPrimitive("mp3"))
            put("speed", JsonPrimitive(speed.coerceIn(0.25f, 4.0f)))
        }

        internal fun requestXttsChunk(
            httpClient: OkHttpClient,
            url: String,
            reqJson: JsonObject,
            settings: VoiceSettings,
            synthesizedSpeed: Float,
            maxAttempts: Int = 2,
            onCallStarted: (Call) -> Unit = {},
            onCallEnded: (Call) -> Unit = {},
            isStillActive: () -> Boolean = { true }
        ): XttsPcmChunk {
            val bodyBytes = reqJson.toString().toByteArray(Charsets.UTF_8)
            val mediaType = "application/json; charset=utf-8".toMediaType()
            var lastErr: IOException? = null
            for (attempt in 1..maxAttempts.coerceAtLeast(1)) {
                if (!isStillActive()) throw CancellationException("TTS playback cancelled")
                val req = buildXttsRequestBuilder(url, settings)
                    .header("Content-Type", "application/json")
                    .apply {
                        if (attempt > 1) header("Connection", "close")
                    }
                    .post(bodyBytes.toRequestBody(mediaType))
                    .build()
                val call = httpClient.newCall(req)
                onCallStarted(call)
                try {
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) {
                            val err = resp.body?.string().orEmpty().take(300)
                            error("XTTS HTTP ${resp.code}: $err")
                        }
                        val serverAppliedSpeed = resp.header("X-XTTS-Speed-Applied") == "1"
                        val raw = resp.body?.bytes() ?: ByteArray(0)
                        val evenLen = raw.size and 1.inv()
                        val pcm = if (evenLen == raw.size) raw else raw.copyOf(evenLen)
                        return XttsPcmChunk(
                            pcm = pcm,
                            serverAppliedSpeed = serverAppliedSpeed,
                            synthesizedSpeed = synthesizedSpeed
                        )
                    }
                } catch (e: IOException) {
                    if (call.isCanceled() || !isStillActive()) {
                        throw CancellationException("TTS request cancelled", e)
                    }
                    lastErr = e
                    if (attempt >= maxAttempts) throw e
                    // Poll cancellation even during the retry delay. Default policy retries once.
                    val steps = 5 shl (attempt - 1).coerceIn(0, 3)
                    repeat(steps) {
                        if (call.isCanceled() || !isStillActive()) throw CancellationException("TTS request cancelled")
                        Thread.sleep(50L)
                    }
                } finally {
                    onCallEnded(call)
                }
            }
            throw (lastErr ?: EOFException("XTTS stream terminated unexpectedly"))
        }

        private val SPLIT_WHITESPACE_REGEX = Regex("\\s+")
        private val SPLIT_SENTENCE_REGEX = Regex("(?<=[.!?。！？\\n])\\s+|(?<=[。！？])(?=\\S)")
        private val SPLIT_CLAUSE_REGEX = Regex("(?<=[,;:\u2014\u2013-])\\s+")

        internal fun splitCodePointSafe(word: String, maxChars: Int): List<String> {
            val limit = maxChars.coerceAtLeast(2)
            if (word.length <= limit) return listOf(word)
            val result = mutableListOf<String>()
            var start = 0
            while (start < word.length) {
                var end = (start + limit).coerceAtMost(word.length)
                if (end < word.length && word[end - 1].isHighSurrogate() && word[end].isLowSurrogate()) {
                    end--
                    if (end <= start) end = (start + 2).coerceAtMost(word.length)
                }
                result += word.substring(start, end)
                start = end
            }
            return result
        }

        fun sanitizeForSpeech(raw: String, skipCodeBlocks: Boolean): String =
            cleanSpeechMarkdown(if (skipCodeBlocks) raw else raw.replace("```", "").replace("~~~", ""))

        fun splitIntoProgressiveChunks(text: String, firstMaxLen: Int, nextMaxLen: Int): List<String> {
            val firstLimit = firstMaxLen.coerceAtLeast(24)
            val nextLimit = nextMaxLen.coerceAtLeast(24)
            if (firstLimit >= nextLimit) return splitIntoChunks(text, nextLimit)
            val normalized = text.replace(SPLIT_WHITESPACE_REGEX, " ").trim()
            if (normalized.isEmpty()) return emptyList()
            if (normalized.length <= firstLimit) return listOf(normalized)

            val sentences = text.split(SPLIT_SENTENCE_REGEX)
                .map { it.replace(SPLIT_WHITESPACE_REGEX, " ").trim() }
                .filter { it.isNotEmpty() }
            if (sentences.isEmpty()) return emptyList()

            val result = mutableListOf<String>()
            val firstBuf = StringBuilder()
            var idx = 0
            while (idx < sentences.size) {
                val s = sentences[idx]
                if (firstBuf.isEmpty()) {
                    if (s.length <= firstLimit) {
                        firstBuf.append(s)
                        idx++
                    } else {
                        val splitFirst = splitIntoChunks(s, firstLimit)
                        if (splitFirst.isNotEmpty()) {
                            result += splitFirst.first()
                            val remainder = splitFirst.drop(1).joinToString(" ")
                            val tail = buildList {
                                if (remainder.isNotBlank()) add(remainder)
                                for (j in (idx + 1) until sentences.size) add(sentences[j])
                            }.joinToString(" ")
                            if (tail.isNotBlank()) result += splitIntoChunks(tail, nextLimit)
                            return result
                        }
                        idx++
                    }
                } else if (firstBuf.length + 1 + s.length <= firstLimit) {
                    firstBuf.append(' ').append(s)
                    idx++
                } else {
                    break
                }
            }
            if (firstBuf.isNotEmpty()) {
                result += firstBuf.toString().trim()
            }
            if (idx < sentences.size) {
                val rest = sentences.subList(idx, sentences.size).joinToString(" ")
                result += splitIntoChunks(rest, nextLimit)
            }
            return result
        }

        fun splitIntoChunks(text: String, maxLen: Int): List<String> {
            val limit = maxLen.coerceAtLeast(1)
            val normalized = text.replace(SPLIT_WHITESPACE_REGEX, " ").trim()
            if (normalized.isEmpty()) return emptyList()

            val sentences = text.split(SPLIT_SENTENCE_REGEX)
                .map { it.replace(SPLIT_WHITESPACE_REGEX, " ").trim() }
                .filter { it.isNotEmpty() }

            val pieces = mutableListOf<String>()
            fun splitOversize(segment: String) {
                if (segment.length <= limit) {
                    pieces += segment
                    return
                }
                val clauses = segment.split(SPLIT_CLAUSE_REGEX)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                for (clause in clauses) {
                    if (clause.length <= limit) {
                        pieces += clause
                    } else {
                        val words = clause.split(' ').filter { it.isNotEmpty() }
                        val wordBuf = StringBuilder()
                        for (w in words) {
                            if (w.length > limit) {
                                if (wordBuf.isNotEmpty()) {
                                    pieces += wordBuf.toString().trim()
                                    wordBuf.clear()
                                }
                                splitCodePointSafe(w, limit).forEach { pieces += it }
                            } else if (wordBuf.isNotEmpty() && wordBuf.length + 1 + w.length > limit) {
                                pieces += wordBuf.toString().trim()
                                wordBuf.clear()
                                wordBuf.append(w)
                            } else {
                                if (wordBuf.isNotEmpty()) wordBuf.append(' ')
                                wordBuf.append(w)
                            }
                        }
                        if (wordBuf.isNotEmpty()) pieces += wordBuf.toString().trim()
                    }
                }
            }

            sentences.forEach { splitOversize(it) }

            val result = mutableListOf<String>()
            val cur = StringBuilder()
            for (p in pieces) {
                if (cur.isNotEmpty() && cur.length + 1 + p.length > limit) {
                    result += cur.toString().trim()
                    cur.clear()
                }
                if (cur.isNotEmpty()) cur.append(' ')
                cur.append(p)
            }
            if (cur.isNotEmpty()) result += cur.toString().trim()
            return result
        }
    }
}
