package com.forgemind.app.voice

import com.forgemind.app.data.model.DictationMode
import com.forgemind.app.data.model.VoiceInputOrigin
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

enum class DictationDelivery { SEND, DRAFT }
data class ChatDictationState(val id: String, val sessionId: String, val mode: DictationMode,
    val windowed: Boolean, val transcribing: Boolean = false, val delivery: DictationDelivery = DictationDelivery.SEND,
    val origin: VoiceInputOrigin = VoiceInputOrigin.chat(windowed), val chatKind: DictationChatKind = DictationChatKind.UNKNOWN)

class DictationTicket(val state: ChatDictationState) {
    private val stop = CompletableDeferred<Unit>()
    @Volatile var delivery = DictationDelivery.SEND
        private set
    val stopRequested get() = stop.isCompleted
    @Synchronized fun finish(target: DictationDelivery = DictationDelivery.SEND): Boolean {
        if (stop.isCompleted) return false
        delivery = target
        return stop.complete(Unit)
    }
    @Synchronized fun send(): Boolean {
        delivery = DictationDelivery.SEND
        return stop.complete(Unit)
    }
    suspend fun awaitStop() = stop.await()
}

interface DictationCapture {
    suspend fun recognize(ticket: DictationTicket, transcribing: () -> Unit): String
    fun requestStop()
    fun cancel()
}

/** Process-wide capture owner shared by Classic and Edge. Gesture release can finish only its own ID. */
class ChatDictationController(private val coordinator: VoiceCaptureCoordinator, private val backend: DictationCapture,
    private val scope: CoroutineScope, private val onMicStarted: (String) -> Unit = {},
    private val onMicFinished: (String) -> Unit = {}) {
    private val _state = MutableStateFlow<ChatDictationState?>(null)
    val state = _state.asStateFlow()
    private var ticket: DictationTicket? = null
    private var job: Job? = null

    @Synchronized fun start(sessionId: String, mode: DictationMode, windowed: Boolean,
        onText: suspend (ChatDictationState, String) -> Unit, onError: (String) -> Unit,
        origin: VoiceInputOrigin = VoiceInputOrigin.chat(windowed), chatKind: DictationChatKind = DictationChatKind.UNKNOWN): String? {
        if (sessionId.isBlank() || job?.isCompleted == false || !coordinator.captureBusy.compareAndSet(false, true)) return null
        val owned = DictationTicket(ChatDictationState(UUID.randomUUID().toString(), sessionId, mode, windowed, origin = origin, chatKind = chatKind))
        ticket = owned; _state.value = owned.state
        val microphoneStarted = AtomicBoolean(false)
        val microphoneFinished = AtomicBoolean(false)
        val cleaned = AtomicBoolean(false)
        fun finishMicrophone() {
            if (microphoneStarted.get() && microphoneFinished.compareAndSet(false, true)) onMicFinished(owned.state.id)
        }
        fun cleanup() {
            if (!cleaned.compareAndSet(false, true)) return
            runCatching { backend.cancel() }
            runCatching { finishMicrophone() }
            coordinator.syncMicrophoneForeground(false)
            synchronized(this@ChatDictationController) {
                if (ticket === owned) { ticket = null; _state.value = null; coordinator.resetBusy() }
            }
        }
        val launched = scope.launch(start = CoroutineStart.LAZY) {
            try {
                ensureActive()
                microphoneStarted.set(true)
                coordinator.syncMicrophoneForeground(true); onMicStarted(owned.state.id)
                val text = backend.recognize(owned) {
                    _state.value = owned.state.copy(transcribing = true)
                    coordinator.setTranscribing(true); coordinator.syncMicrophoneForeground(false)
                }
                owned.awaitStop() // Even an early recognizer result must wait for release / the second tap.
                ensureActive()
                finishMicrophone()
                if (text.isNotBlank()) onText(owned.state.copy(delivery = owned.delivery), text) else onError("dictation_empty")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { onError(error.message ?: "dictation_failed") }
            finally { cleanup() }
        }
        job = launched
        launched.invokeOnCompletion { cleanup() } // Cancellation before the queued coroutine starts also releases ownership.
        launched.start()
        return owned.state.id
    }
    @Synchronized fun finish(id: String? = null, delivery: DictationDelivery = DictationDelivery.SEND): Boolean {
        val owned = ticket?.takeIf { id == null || it.state.id == id } ?: return false
        if (owned.finish(delivery)) backend.requestStop()
        return true
    }
    @Synchronized fun send(id: String): Boolean {
        val owned = ticket?.takeIf { it.state.id == id } ?: return false
        if (owned.send()) backend.requestStop()
        return true
    }
    @Synchronized fun cancel(id: String? = null): Boolean {
        val owned = ticket?.takeIf { id == null || it.state.id == id } ?: return false
        job?.cancel()
        return true
    }
}
