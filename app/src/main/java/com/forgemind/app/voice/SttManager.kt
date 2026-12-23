package com.forgemind.app.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Build
import android.media.AudioFormat
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.forgemind.app.data.model.ProviderType
import com.forgemind.app.data.model.SttProviderType
import com.forgemind.app.data.model.VoiceSettings
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.llm.LlmHttpFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Pure decision logic for optional STT fallback ("cloud backup"):
 * when the primary engine fails and the user enabled the toggle, switch to the other engine.
 */
object SttFallbackPolicy {
    /** True when we should retry a failed cloud transcription with the offline Android recognizer. */
    fun shouldTryAndroidFallback(provider: SttProviderType, fallbackEnabled: Boolean): Boolean =
        fallbackEnabled && provider != SttProviderType.ANDROID_SPEECH

    /** True when we should retry a failed offline Android recognition with cloud Whisper providers. */
    fun shouldTryCloudFallback(provider: SttProviderType, fallbackEnabled: Boolean): Boolean =
        fallbackEnabled && provider == SttProviderType.ANDROID_SPEECH

    /** Ordered cloud candidates used when falling back from the offline recognizer. */
    fun cloudFallbackCandidates(primary: SttProviderType): List<SttProviderType> =
        if (primary == SttProviderType.ANDROID_SPEECH) {
            listOf(SttProviderType.GROQ_WHISPER, SttProviderType.OPENAI_WHISPER)
        } else {
            emptyList()
        }
}

class AndroidSpeechFailure(val code: Int, message: String) : IllegalStateException(message)
private class AndroidContinuousSpeechUnavailable : IllegalStateException("Continuous speech input unavailable")

internal data class ResolvedSttTarget(
    val url: String,
    val apiKey: String,
    val model: String
)

class SttManager(
    private val context: Context,
    private val settingsRepo: SettingsRepository
) {
    private val focusController = VoiceAudioFocusController(context)
    private val client = LlmHttpFactory.baseClientBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private val _isAndroidListening = MutableStateFlow(false)
    val isAndroidListening: StateFlow<Boolean> = _isAndroidListening.asStateFlow()

    private val _androidRmsAmplitude = MutableStateFlow(0f)
    val androidRmsAmplitude: StateFlow<Float> = _androidRmsAmplitude.asStateFlow()

    private val recognizerLock = Any()
    private var activeRecognizer: SpeechRecognizer? = null
    private var activeDeferred: CompletableDeferred<Result<String>>? = null
    private var activeSpeechProgress: AndroidSpeechProgress? = null
    private var activeAudioSource: AndroidSpeechAudioSource? = null
    @Volatile private var streamInputUnavailable = false

    fun stopAndroidSpeech() {
        val (sr, source) = synchronized(recognizerLock) {
            activeSpeechProgress?.awaitFinal(userStopped = true)
            activeRecognizer to activeAudioSource
        }
        if (source != null) source.requestStop()
        else if (sr != null) {
            runCatching { sr.stopListening() }
        }
    }

    fun cancelAndroidSpeech() {
        val sr: SpeechRecognizer?
        val def: CompletableDeferred<Result<String>>?
        val source: AndroidSpeechAudioSource?
        synchronized(recognizerLock) {
            sr = activeRecognizer
            def = activeDeferred
            source = activeAudioSource
            activeRecognizer = null
            activeDeferred = null
            activeSpeechProgress = null
            activeAudioSource = null
        }
        source?.close()
        _isAndroidListening.value = false
        _androidRmsAmplitude.value = 0f
        def?.cancel()
        if (sr != null) {
            runCatching { sr.cancel() }
            runCatching { sr.destroy() }
        }
        focusController.abandonCaptureFocus()
    }

    suspend fun transcribeAudioFile(audioFile: File, voice: VoiceSettings): Result<String> =
        transcribeWithProvider(audioFile, voice, voice.sttProvider)

    /**
     * Transcribe via a specific Whisper-compatible cloud provider.
     * Used directly for cloud STT and as a fallback engine when [VoiceSettings.sttAutoFallback] is on.
     */
    suspend fun transcribeWithProvider(
        audioFile: File,
        voice: VoiceSettings,
        provider: SttProviderType
    ): Result<String> = withContext(Dispatchers.IO) {
        val secretsToRedact = mutableListOf(voice.sttApiKey)
        try {
            if (provider == SttProviderType.ANDROID_SPEECH) {
                error("Select Groq / OpenAI / Custom Whisper for cloud STT provider")
            }
            if (!audioFile.exists() || audioFile.length() < 512) {
                error("Recording is too short or empty")
            }
            if (provider == SttProviderType.CUSTOM_HTTP) {
                return@withContext Result.success(SpeechHttpTransport().transcribe(
                    SpeechHttpRequest.endpoint(voice, com.forgemind.app.data.model.SpeechEndpointRole.STT), audioFile))
            }
            val target = resolveEndpointAndKey(voice, provider)
            secretsToRedact += target.apiKey
            if (target.url.isBlank() || (!target.url.startsWith("http://") && !target.url.startsWith("https://"))) {
                error("Configure a valid HTTP(S) STT endpoint URL in Settings -> Voice.")
            }
            if (target.apiKey.isBlank() && provider != SttProviderType.CUSTOM_WHISPER) {
                error("STT API key not configured (${provider.label}). Set it in Settings -> Voice or in Groq/OpenAI.")
            }

            val whisperLang = normalizeWhisperLanguage(voice.sttLanguage)
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    audioFile.name,
                    audioFile.asRequestBody("audio/wav".toMediaType())
                )
                .addFormDataPart("model", target.model)
                .apply {
                    if (whisperLang != null) {
                        addFormDataPart("language", whisperLang)
                    }
                }
                .addFormDataPart("response_format", "json")
                .build()

            val reqBuilder = Request.Builder()
                .url(target.url)
                .post(multipart)
            if (target.apiKey.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${target.apiKey}")
            }

            val call = client.newCall(reqBuilder.build())
            val (code, successful, raw) = executeCancellable(call)
            if (!successful) {
                val safeBody = VoiceTempFileCleaner.redactSecrets(raw.take(400), secretsToRedact)
                error("STT HTTP $code: $safeBody")
            }
            val obj = LlmHttpFactory.json.parseToJsonElement(raw).jsonObject
            val text = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (text.isBlank()) error("Model recognized no speech")
            Result.success(text)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            val safeMsg = VoiceTempFileCleaner.redactSecrets(
                SpeechFailure.localized(context,t.message) ?: t.message ?: t::class.java.simpleName,
                secretsToRedact
            )
            Result.failure(IllegalStateException(safeMsg, t))
        }
    }

    private suspend fun executeCancellable(call: Call): Triple<Int, Boolean, String> =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use { resp ->
                            val raw = resp.body?.string().orEmpty()
                            if (cont.isActive) {
                                cont.resume(Triple(resp.code, resp.isSuccessful, raw))
                            }
                        }
                    } catch (t: Throwable) {
                        if (cont.isActive) cont.resumeWithException(t)
                    }
                }
            })
        }

    /**
     * Cloud fallback chain for cases where the primary engine is the offline Android recognizer:
     * tries Groq Whisper first, then OpenAI Whisper. Returns the last failure if all candidates fail.
     */
    suspend fun transcribeCloudFallback(audioFile: File, voice: VoiceSettings): Result<String> {
        var last = Result.failure<String>(IllegalStateException("Cloud STT fallback is unavailable"))
        for (candidate in SttFallbackPolicy.cloudFallbackCandidates(voice.sttProvider)) {
            val res = transcribeWithProvider(audioFile, voice, candidate)
            if (res.isSuccess) return res
            last = res
        }
        return last
    }

    suspend fun recognizeWithAndroidSpeech(languageTag: String = "en-US", manualDictation: Boolean = false,
        stopRequested: () -> Boolean = { false }): Result<String> {
        val result = recognizeAndroidSpeechAttempt(languageTag, manualDictation, stopRequested)
        // Retry only a rejected streaming setup, after that attempt's microphone/pipe have closed.
        return if (result.exceptionOrNull() is AndroidContinuousSpeechUnavailable && !stopRequested())
            recognizeAndroidSpeechAttempt(languageTag, manualDictation, stopRequested) else result
    }

    private suspend fun recognizeAndroidSpeechAttempt(languageTag: String, manualDictation: Boolean,
        stopRequested: () -> Boolean): Result<String> =
        withContext(Dispatchers.Main) {
            if (manualDictation && stopRequested()) return@withContext Result.success("")
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                return@withContext Result.failure(
                    IllegalStateException("Built-in SpeechRecognizer is unavailable on this device. Use Groq/OpenAI Whisper.")
                )
            }
            if (_isAndroidListening.value) {
                return@withContext Result.failure(
                    IllegalStateException("Speech recognizer is already listening")
                )
            }
            val destroyed = AtomicBoolean(false)
            val deferred = CompletableDeferred<Result<String>>()
            val progress = if (manualDictation) AndroidSpeechProgress() else null
            val attemptId = System.identityHashCode(deferred)
            val startedAt = System.nanoTime()
            var partialSeen = false
            fun trace(event: String) {
                // Event metadata only: never log recognized words, audio, settings or credentials.
                if (manualDictation) android.util.Log.i("ForgeMindSTT",
                    "attempt=$attemptId event=$event elapsed_ms=${(System.nanoTime() - startedAt) / 1_000_000L}")
            }
            var sr: SpeechRecognizer? = null
            var audioSource: AndroidSpeechAudioSource? = null
            val readySeen = AtomicBoolean(false)
            fun cleanupRecognizer() {
                if (destroyed.compareAndSet(false, true)) {
                    val owned = synchronized(recognizerLock) {
                        val ownsCurrent = activeDeferred === deferred || activeDeferred == null
                        if (activeRecognizer === sr) activeRecognizer = null
                        if (activeDeferred === deferred) {
                            activeDeferred = null
                            activeSpeechProgress = null
                            activeAudioSource = null
                        }
                        ownsCurrent
                    }
                    audioSource?.close()
                    if (owned) {
                        _isAndroidListening.value = false
                        _androidRmsAmplitude.value = 0f
                        focusController.abandonCaptureFocus()
                    }
                    runCatching { sr?.cancel() }
                    runCatching { sr?.destroy() }
                }
            }

            try {
                focusController.requestCaptureFocus()
                val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
                sr = recognizer
                synchronized(recognizerLock) {
                    activeRecognizer = recognizer
                    activeDeferred = deferred
                    activeSpeechProgress = progress
                }
                // Only manual dictation opts in. Hands-free's established endpointing stays separate.
                if (manualDictation && Build.VERSION.SDK_INT >= 33 && !streamInputUnavailable) {
                    audioSource = runCatching {
                        AndroidSpeechAudioSource.open(
                            onFrame = { amplitude ->
                                synchronized(recognizerLock) {
                                    if (activeDeferred === deferred && !deferred.isCompleted) {
                                        progress?.activity(); _androidRmsAmplitude.value = amplitude
                                    }
                                }
                            },
                            onFailure = {
                                synchronized(recognizerLock) {
                                    if (activeDeferred === deferred && !deferred.isCompleted) {
                                        trace("stream_input_error")
                                        if (!readySeen.get()) streamInputUnavailable = true
                                        val saved = progress?.result(null).orEmpty()
                                        deferred.complete(if (saved.isNotBlank()) Result.success(saved) else
                                            Result.failure(if (!readySeen.get()) AndroidContinuousSpeechUnavailable() else
                                                AndroidSpeechFailure(SpeechRecognizer.ERROR_AUDIO, "Continuous speech audio input failed")))
                                    }
                                }
                            }
                        )
                    }.onFailure { streamInputUnavailable = true; trace("stream_setup_unavailable") }.getOrNull()
                    synchronized(recognizerLock) { if (activeDeferred === deferred) activeAudioSource = audioSource }
                }
                _isAndroidListening.value = true
                _androidRmsAmplitude.value = 0.08f

                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) { readySeen.set(true); progress?.activity(); trace("ready") }
                    override fun onBeginningOfSpeech() { progress?.activity(); trace("speech_begin") }
                    override fun onRmsChanged(rmsdB: Float) {
                        _androidRmsAmplitude.value = ((rmsdB + 2f) / 12f).coerceIn(0.05f, 1f)
                        progress?.rms(rmsdB)
                    }
                    override fun onBufferReceived(buffer: ByteArray?) {
                        if (buffer != null && buffer.isNotEmpty()) progress?.activity()
                    }
                    override fun onEndOfSpeech() {
                        _androidRmsAmplitude.value = 0f
                        if (audioSource == null) progress?.awaitFinal()
                        trace("speech_end")
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        progress?.partial(text)
                        if (!partialSeen && !text.isNullOrBlank()) { partialSeen = true; trace("partial_seen") }
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                    override fun onError(error: Int) {
                        if (!deferred.isCompleted) {
                            trace("error_$error")
                            val rejectedStream = audioSource != null && !readySeen.get() &&
                                error in setOf(SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_CLIENT)
                            if (rejectedStream) streamInputUnavailable = true
                            // A provider failure must not erase already committed segments or the latest partial.
                            val saved = progress?.result(null).orEmpty()
                            deferred.complete(if (saved.isNotBlank()) Result.success(saved)
                                else Result.failure(if (rejectedStream) AndroidContinuousSpeechUnavailable() else
                                    AndroidSpeechFailure(error, formatAndroidSpeechError(error))))
                        }
                    }
                    override fun onResults(results: Bundle?) {
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val best = progress?.result(matches?.firstOrNull()) ?: matches?.firstOrNull()?.trim().orEmpty()
                        if (!deferred.isCompleted) {
                            trace(if (best.isBlank()) "empty_result" else "result")
                            if (best.isBlank()) {
                                deferred.complete(Result.failure(if (manualDictation)
                                    AndroidSpeechFailure(SpeechRecognizer.ERROR_NO_MATCH, "No speech recognized")
                                    else IllegalStateException("No speech recognized")))
                            } else {
                                deferred.complete(Result.success(best))
                            }
                        }
                    }
                    override fun onSegmentResults(segmentResults: Bundle) {
                        if (deferred.isCompleted) return
                        progress?.segment(segmentResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull())
                        trace("segment")
                    }
                    override fun onEndOfSegmentedSession() {
                        trace("segmented_end")
                        if (!deferred.isCompleted) deferred.complete(Result.success(progress?.result(null).orEmpty()))
                    }
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    normalizeAndroidSpeechLocale(languageTag)?.let { localeTag ->
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, localeTag)
                    }
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, manualDictation)
                    if (Build.VERSION.SDK_INT >= 33) audioSource?.let { source ->
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, source.descriptor)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, AndroidSpeechAudioSource.SAMPLE_RATE)
                        putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                    }
                }
                trace(if (audioSource != null) "mode_continuous_pcm" else "mode_native")
                trace("start")
                recognizer.startListening(intent)
                try { audioSource?.start() } catch (failure: Throwable) {
                    streamInputUnavailable = true; trace("stream_start_unavailable")
                    throw AndroidContinuousSpeechUnavailable()
                }
                val res = if (progress == null) withTimeoutOrNull(25_000L) { deferred.await() }
                else {
                    var ready: Result<String>? = null
                    var stopSent = false
                    while (ready == null) {
                        if (stopRequested() && !stopSent) {
                            trace("stop_requested")
                            if (progress.awaitFinal(userStopped = true)) {
                                val source = audioSource
                                if (source != null) source.requestStop() else runCatching { recognizer.stopListening() }
                            }
                            stopSent = true
                        }
                        if (deferred.isCompleted) { ready = deferred.await(); break }
                        val remaining = progress.remainingMs()
                        if (remaining == 0L) break
                        ready = withTimeoutOrNull(remaining.coerceAtMost(1_000L)) { deferred.await() }
                    }
                    if (ready == null) trace("watchdog_expired")
                    ready ?: progress.result(null).takeIf(String::isNotBlank)?.let { Result.success(it) }
                }
                if (res == null) {
                    Result.failure(AndroidSpeechFailure(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, "Built-in speech recognition timed out"))
                } else {
                    res
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                trace("cleanup")
                cleanupRecognizer()
            }
        }

    private fun resolveEndpointAndKey(voice: VoiceSettings, provider: SttProviderType = voice.sttProvider): ResolvedSttTarget {
        val groqKey = runCatching {
            settingsRepo.getProviderConfig(ProviderType.GROQ.id).parsedKeys().firstOrNull().orEmpty()
        }.getOrDefault("")
        val openAiKey = runCatching {
            settingsRepo.getProviderConfig(ProviderType.OPENAI.id).parsedKeys().firstOrNull().orEmpty()
        }.getOrDefault("")
        return resolveSttTarget(
            voice = voice,
            provider = provider,
            groqProviderKey = groqKey,
            openAiProviderKey = openAiKey
        )
    }

    companion object {
        internal const val DEFAULT_GROQ_STT_URL = "https://api.groq.com/openai/v1"
        internal const val DEFAULT_OPENAI_STT_URL = "https://api.openai.com/v1"
        internal const val DEFAULT_GROQ_STT_MODEL = "whisper-large-v3-turbo"
        internal const val DEFAULT_OPENAI_STT_MODEL = "gpt-4o-mini-transcribe"

        private val ISO639_TO_BCP47 = mapOf(
            "ru" to "ru-RU",
            "en" to "en-US",
            "uk" to "uk-UA",
            "de" to "de-DE",
            "es" to "es-ES",
            "fr" to "fr-FR",
            "pt" to "pt-BR",
            "tr" to "tr-TR",
            "ar" to "ar-SA",
            "hi" to "hi-IN",
            "ja" to "ja-JP",
            "ko" to "ko-KR",
            "zh" to "zh-CN"
        )

        /** Whisper API expects 2-letter ISO-639-1 (e.g. "en", "ru"); returns null for auto/blank. */
        fun normalizeWhisperLanguage(raw: String): String? {
            val clean = raw.trim().lowercase()
            if (clean.isEmpty() || clean == "auto") return null
            val primary = clean.substringBefore('-').substringBefore('_').trim()
            return primary.takeIf { it.length in 2..3 && it.all { ch -> ch in 'a'..'z' } }
        }

        /** Android SpeechRecognizer expects BCP-47 (e.g. "ru-RU"); returns null for auto/blank. */
        fun normalizeAndroidSpeechLocale(raw: String): String? {
            val clean = raw.trim()
            if (clean.isEmpty() || clean.equals("auto", ignoreCase = true)) return null
            val normalized = clean.replace('_', '-')
            if (normalized.contains('-')) {
                val parts = normalized.split('-')
                val lang = parts[0].lowercase()
                val region = parts.getOrNull(1)?.uppercase().orEmpty()
                return if (lang.length in 2..3 && region.length in 2..4) "$lang-$region" else normalized
            }
            val lower = normalized.lowercase()
            return ISO639_TO_BCP47[lower] ?: lower.takeIf { it.length in 2..3 }
        }

        internal fun resolveSttTarget(
            voice: VoiceSettings,
            provider: SttProviderType,
            groqProviderKey: String = "",
            openAiProviderKey: String = ""
        ): ResolvedSttTarget {
            val isPrimary = provider == voice.sttProvider
            val rawBase = voice.sttBaseUrl.trim().trimEnd('/')
            val rawModel = voice.sttModel.trim()
            val directKey = if (isPrimary) voice.sttApiKey.trim() else ""

            return when (provider) {
                SttProviderType.GROQ_WHISPER -> {
                    val base = when {
                        isPrimary && rawBase.isNotEmpty() && !rawBase.contains("api.openai.com", ignoreCase = true) -> rawBase
                        else -> DEFAULT_GROQ_STT_URL
                    }
                    val url = if (base.endsWith("/audio/transcriptions")) base else "$base/audio/transcriptions"
                    val key = directKey.ifBlank { groqProviderKey.trim() }
                    val isOpenAiOnlyModel = rawModel.startsWith("gpt-4o", ignoreCase = true) ||
                        rawModel.equals("whisper-1", ignoreCase = true)
                    val model = if (isPrimary && rawModel.isNotEmpty() && !isOpenAiOnlyModel) {
                        rawModel
                    } else {
                        DEFAULT_GROQ_STT_MODEL
                    }
                    ResolvedSttTarget(url = url, apiKey = key, model = model)
                }

                SttProviderType.OPENAI_WHISPER -> {
                    val base = when {
                        isPrimary && rawBase.isNotEmpty() && !rawBase.contains("api.groq.com", ignoreCase = true) -> rawBase
                        else -> DEFAULT_OPENAI_STT_URL
                    }
                    val url = if (base.endsWith("/audio/transcriptions") || base.endsWith("/transcriptions")) {
                        base
                    } else {
                        "$base/audio/transcriptions"
                    }
                    val key = directKey.ifBlank { openAiProviderKey.trim() }
                    val isGroqOnlyModel = rawModel.contains("whisper-large-v3", ignoreCase = true) ||
                        rawModel.contains("distil-whisper", ignoreCase = true)
                    val model = if (isPrimary && rawModel.isNotEmpty() && !isGroqOnlyModel) {
                        rawModel
                    } else {
                        DEFAULT_OPENAI_STT_MODEL
                    }
                    ResolvedSttTarget(url = url, apiKey = key, model = model)
                }

                SttProviderType.CUSTOM_WHISPER -> {
                    val url = when {
                        rawBase.isEmpty() -> ""
                        rawBase.endsWith("/transcriptions") -> rawBase
                        else -> "$rawBase/audio/transcriptions"
                    }
                    ResolvedSttTarget(
                        url = url,
                        apiKey = voice.sttApiKey.trim(),
                        model = rawModel.ifBlank { "whisper-1" }
                    )
                }

                SttProviderType.CUSTOM_HTTP -> ResolvedSttTarget(rawBase, voice.sttApiKey.trim(), rawModel)
                SttProviderType.ANDROID_SPEECH -> ResolvedSttTarget("", "", "")
            }
        }

        internal fun formatAndroidSpeechError(code: Int): String = when (code) {
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition network timeout"
            SpeechRecognizer.ERROR_NETWORK -> "Speech recognition network error"
            SpeechRecognizer.ERROR_AUDIO -> "Microphone audio error"
            SpeechRecognizer.ERROR_SERVER -> "Speech recognition server error"
            SpeechRecognizer.ERROR_CLIENT -> "Speech recognition cancelled"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected (timeout)"
            SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognized"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required"
            else -> "Android STT error (code $code)"
        }
    }
}
