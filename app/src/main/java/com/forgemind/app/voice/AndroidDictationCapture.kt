package com.forgemind.app.voice

import android.content.Context
import android.speech.SpeechRecognizer
import com.forgemind.app.data.model.SttProviderType
import com.forgemind.app.data.prefs.SettingsRepository
import kotlinx.coroutines.*
import java.io.File

/** Platform adapter. Android's natural utterance endings do not end the user's dictation session. */
class AndroidDictationCapture(private val context: Context, private val settings: SettingsRepository,
    private val recorder: AudioRecorder, private val stt: SttManager) : DictationCapture {
    override suspend fun recognize(ticket: DictationTicket, transcribing: () -> Unit): String {
        val voice = settings.voiceSettings.value
        if (ticket.stopRequested) return ""
        if (voice.sttProvider == SttProviderType.ANDROID_SPEECH) {
            val parts = mutableListOf<String>()
            var emptyStreak = 0
            while (!ticket.stopRequested) {
                currentCoroutineContext().ensureActive()
                val started = System.nanoTime()
                val result = stt.recognizeWithAndroidSpeech(voice.sttLanguage, manualDictation = true,
                    stopRequested = { ticket.stopRequested })
                val text = result.getOrNull()?.let(SttHallucinationFilter::clean).orEmpty()
                if (text.isNotBlank()) parts.add(text)
                val error = result.exceptionOrNull()
                if (error != null && !ticket.stopRequested && error !is AndroidSpeechFailure) throw error
                if (error is AndroidSpeechFailure && error.code !in setOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT) && !ticket.stopRequested) throw error
                emptyStreak = if (text.isBlank()) (emptyStreak + 1).coerceAtMost(4) else 0
                if (!ticket.stopRequested) {
                    if (!AndroidDictationRetry.awaitRestart(ticket, emptyStreak, (System.nanoTime() - started) / 1_000_000L)) break
                }
            }
            transcribing()
            return parts.joinToString(" ")
        }
        val file = File(context.cacheDir, "voice_in_${ticket.state.id}.wav")
        val trace = DictationTrace.android(ticket.state.chatKind)
        try {
            recorder.startRecording(file).getOrThrow()
            ticket.awaitStop()
            currentCoroutineContext().ensureActive()
            val recorded = recorder.stopRecording() ?: return ""
            trace.event(DictationTraceStage.AUDIO_READY, bytes = recorded.length(), silent = recorder.lastCaptureWasSilent.value)
            transcribing()
            // A finished recording must not silently open the microphone again as a fallback.
            val text = SttHallucinationFilter.clean(stt.transcribeAudioFile(recorded, voice).getOrThrow())
            trace.event(DictationTraceStage.RESULT, chars = text.length)
            return text
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            trace.event(DictationTraceStage.FAILED, failure = if (failure.message == "STT_NO_SPEECH")
                DictationTraceFailure.NO_SPEECH else DictationTraceFailure.OTHER)
            throw failure
        } finally { recorder.cancelRecording(); file.delete() }
    }
    override fun requestStop() { stt.stopAndroidSpeech() }
    override fun cancel() { stt.cancelAndroidSpeech(); recorder.cancelRecording() }
}
