package com.forgemind.app.voice

import com.forgemind.app.data.model.DictationMode
import com.forgemind.app.data.model.VoiceSettings
import kotlinx.coroutines.*
import java.util.UUID

/** Main-thread edge adapter to the same app-owned dictation used by both chat layouts. */
internal class EdgeDictationBridge(
    private val controller: ChatDictationController,
    private val scope: CoroutineScope,
    private val resolveChat: suspend () -> String?,
    private val settings: () -> VoiceSettings,
    private val onText: suspend (ChatDictationState, String) -> Unit,
    private val onError: (String) -> Unit
) {
    private class Pending(val token: String) { var job: Job? = null }
    private class Held(val token: String) { var dictationId: String? = null }
    private var pending: Pending? = null
    private var held: Held? = null
    private var ownedId: String? = null

    fun toggle() {
        if (pending != null) { cancelPending(); held = null; return }
        controller.state.value?.let { finish(it); return }
        begin(settings().dictationMode, hold = false)
    }

    fun pressHold(): String? {
        if (pending != null) return null
        controller.state.value?.let { finish(it); return null }
        return begin(DictationMode.HOLD_TO_RECORD, hold = true)
    }

    fun releaseHold(token: String, cancelled: Boolean) {
        val gesture = held?.takeIf { it.token == token } ?: return
        held = null
        if (pending?.token == token) cancelPending()
        val current = controller.state.value?.takeIf { it.id == gesture.dictationId } ?: return
        if (cancelled) controller.cancel(current.id) else finish(current)
    }

    /** Service teardown must never cancel a newer recording owned by a chat window. */
    fun cancelOwned() {
        cancelPending(); held = null
        ownedId?.let { controller.cancel(it) }
        ownedId = null
    }

    private fun finish(state: ChatDictationState) {
        controller.finish(state.id, if (settings().shouldAutoSendDictation(state.mode)) DictationDelivery.SEND else DictationDelivery.DRAFT)
    }

    private fun cancelPending() {
        val old = pending; pending = null; old?.job?.cancel()
    }

    private fun begin(mode: DictationMode, hold: Boolean): String {
        val request = Pending(UUID.randomUUID().toString())
        pending = request
        if (hold) held = Held(request.token)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val chatId = resolveChat()?.takeIf(String::isNotBlank)
                ensureActive()
                if (pending !== request || hold && held?.token != request.token) return@launch
                if (chatId == null) { onError("dictation_no_chat"); return@launch }
                val id = controller.start(chatId, mode, windowed = true,
                    onText = { owner, text ->
                        try { onText(owner, text) } finally { if (ownedId == owner.id) ownedId = null }
                    }, onError = onError, origin = com.forgemind.app.data.model.VoiceInputOrigin.EDGE_MICROPHONE)
                if (id == null) { onError("voice_capture_busy"); return@launch }
                ownedId = id
                if (hold) held?.takeIf { it.token == request.token }?.dictationId = id
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { onError(failure.message ?: "dictation_failed") }
        }
        request.job = job
        job.invokeOnCompletion { if (pending === request) pending = null }
        job.start()
        return request.token
    }
}

internal object EdgeDictationPolicy {
    fun holdGesture(mode: DictationMode, layoutLocked: Boolean, voiceButton: Boolean) =
        voiceButton && layoutLocked && mode == DictationMode.HOLD_TO_RECORD

    fun capturing(state: ChatDictationState?, audioRecording: Boolean, androidListening: Boolean) =
        state?.transcribing == false || audioRecording || androidListening

    fun saveAsDraft(owner: ChatDictationState, selectedChat: String?, commandMode: Boolean) =
        owner.delivery == DictationDelivery.DRAFT || selectedChat != owner.sessionId || commandMode
}
