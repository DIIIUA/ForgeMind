package com.forgemind.app.voice

import com.forgemind.app.data.model.SttProviderType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single process-wide coordinator for microphone capture across Classic chat, Edge windowed chat,
 * Edge floating quick-action buttons, and legacy FloatingChatService.
 *
 * Ensures that starting voice capture on one surface is immediately visible on every other surface,
 * tapping the mic button on ANY surface cleanly stops/transcribes the active recording (never trying
 * to open a second AudioRecord or reporting a false permission error), and Android 14+ foreground
 * microphone promotion stays synchronized across services.
 */
class VoiceCaptureCoordinator {

    enum class ToggleAction {
        STOP_ANDROID_SPEECH,
        STOP_AUDIO_AND_TRANSCRIBE,
        IGNORE_BUSY,
        REQUIRE_PERMISSION,
        START_ANDROID_SPEECH,
        START_AUDIO_RECORDING
    }

    val captureBusy = AtomicBoolean(false)
    private var handsFreeOwner: String? = null
    private var handsFreeAction: (() -> Unit)? = null
    private var handsFreeStop: (() -> Unit)? = null

    @Synchronized fun claimHandsFree(owner: String, stop: (() -> Unit)? = null, action: () -> Unit): Boolean {
        if (handsFreeOwner != null || !captureBusy.compareAndSet(false, true)) return false
        handsFreeOwner = owner; handsFreeAction = action; handsFreeStop = stop
        return true
    }
    @Synchronized fun releaseHandsFree(owner: String) {
        if (handsFreeOwner != owner) return
        handsFreeOwner = null; handsFreeAction = null; handsFreeStop = null; resetBusy()
    }
    fun routeHandsFreeAction(): Boolean {
        val action = synchronized(this) { handsFreeAction } ?: return false
        action(); return true
    }
    fun stopHandsFree(owner: String? = null) {
        val stop = synchronized(this) { if (owner == null || handsFreeOwner == owner) handsFreeStop else null }
        stop?.invoke()
    }

    private val _isTranscribing = MutableStateFlow(false)
    val isTranscribing: StateFlow<Boolean> = _isTranscribing.asStateFlow()

    @Volatile
    private var micForegroundPromoter: ((Boolean) -> Unit)? = null

    fun registerMicrophoneForegroundPromoter(promoter: ((Boolean) -> Unit)?) {
        micForegroundPromoter = promoter
    }

    fun syncMicrophoneForeground(active: Boolean) {
        runCatching { micForegroundPromoter?.invoke(active) }
    }

    fun setTranscribing(transcribing: Boolean) {
        _isTranscribing.value = transcribing
    }

    @Synchronized fun resetBusy() {
        _isTranscribing.value = false
        captureBusy.set(handsFreeOwner != null)
    }

    companion object {
        /**
         * Pure state-machine decision for a mic button tap on ANY UI surface.
         * Active recording/listening ALWAYS takes precedence over permission checks or local flags,
         * so tapping another surface's mic button stops the live capture instead of failing with a
         * false "microphone permission required" toast.
         */
        fun decideToggleAction(
            isAndroidListening: Boolean,
            isAudioRecording: Boolean,
            isTranscribing: Boolean,
            hasRecordAudioPermission: Boolean,
            sttProvider: SttProviderType
        ): ToggleAction {
            if (isAndroidListening) return ToggleAction.STOP_ANDROID_SPEECH
            if (isAudioRecording) return ToggleAction.STOP_AUDIO_AND_TRANSCRIBE
            if (isTranscribing) return ToggleAction.IGNORE_BUSY
            if (!hasRecordAudioPermission) return ToggleAction.REQUIRE_PERMISSION
            return if (sttProvider == SttProviderType.ANDROID_SPEECH) {
                ToggleAction.START_ANDROID_SPEECH
            } else {
                ToggleAction.START_AUDIO_RECORDING
            }
        }
    }
}
