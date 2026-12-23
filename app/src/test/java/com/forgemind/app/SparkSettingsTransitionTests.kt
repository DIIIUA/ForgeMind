package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.voice.*
import com.forgemind.app.voice.realtime.RealtimeCallState
import org.junit.Assert.*
import org.junit.Test

class SparkSettingsTransitionTests {
    private val connection = SpeechConnection("live", "QA", SpeechConnectionKind.REALTIME,
        realtimeProvider = RealtimeVoiceProvider.GEMINI, realtime = RealtimeVoiceProfile(
            protocol = RealtimeVoiceProtocol.GEMINI_LIVE, endpoint = "wss://voice.example/live",
            model = "base-model", voice = "base-voice", credentialSource = RealtimeCredentialSource.INDEPENDENT))
    private fun global() = VoiceSettings(handsFreeBackend = HandsFreeBackend.STANDARD, speechConnections = listOf(connection))
    private fun projected(global: VoiceSettings = global(), model: String = "spark-model") =
        SparkChatConfig("live", "spark-voice").resolve(global, model)!!
    @Test fun sparkAcceptsItsOwnProjectionWhileGlobalBackendStaysStandard() {
        val global = global(); val expected = projected(global)
        assertThrows(IllegalStateException::class.java) { global.requireRealtimeSessionUnchanged(expected) }
        projected(global).requireRealtimeSessionUnchanged(expected)
        assertEquals(HandsFreeBackend.STANDARD, global.handsFreeBackend)
        assertEquals("base-model", global.speechConnections.single().realtime!!.model)
        assertEquals("spark-model", expected.realtimeProfile().model)
    }
    @Test fun anotherChatsGlobalBackendDoesNotInvalidateTheSameSpark() {
        val expected = projected()
        projected(global().copy(handsFreeBackend = HandsFreeBackend.REALTIME)).requireRealtimeSessionUnchanged(expected)
    }
    @Test fun changedSparkModelOrVoiceIsStillRejectedBeforeCredentials() {
        val expected=projected()
        assertThrows(IllegalStateException::class.java) { projected(model="changed").requireRealtimeSessionUnchanged(expected) }
        assertThrows(IllegalStateException::class.java) {
            expected.withRealtimeProfile(expected.realtimeProfile().copy(voice="changed")).requireRealtimeSessionUnchanged(expected)
        }
    }
    @Test fun changedOrDeletedConnectionCannotFallBackToGlobalAccount() {
        val expected=projected()
        val changed=global().copy(speechConnections=listOf(connection.copy(realtime=connection.realtime!!.copy(endpoint="wss://changed.example/live"))))
        assertThrows(IllegalStateException::class.java) { projected(changed).requireRealtimeSessionUnchanged(expected) }
        assertNull(SparkChatConfig("live").resolve(global().copy(speechConnections=emptyList()),"spark-model"))
    }
    @Test fun ordinaryRealtimeSessionRetainsItsStaleSettingsGuard() {
        val current=global();current.requireRealtimeSessionUnchanged(current)
        assertThrows(IllegalStateException::class.java) { current.copy(handsFreeBackend=HandsFreeBackend.REALTIME).requireRealtimeSessionUnchanged(current) }
    }
    @Test fun explicitStopCannotResurrectThePreviousConnectionErrorDuringCleanup() {
        val state=RealtimeCallState(active=false,sessionId="synthetic",error=null,connecting=true)
        val finished=state.finished("voice_settings_changed",stoppedByOwner=true)
        assertNull(finished.error);assertFalse(finished.active);assertFalse(finished.connecting)
        assertEquals("voice_settings_changed",state.finished("voice_settings_changed",stoppedByOwner=false).error)
    }
    @Test fun dictationTraceContainsOnlyTypedMetadataAndMonotonicDurations() {
        var clock=100L;val events=mutableListOf<DictationTraceEvent>()
        val trace=DictationTrace(DictationChatKind.SPARK,events::add,{clock})
        clock+=2_000_000;trace.event(DictationTraceStage.AUDIO_READY,bytes=96044,silent=false)
        clock+=3_000_000;trace.event(DictationTraceStage.FAILED,failure=DictationTraceFailure.NO_SPEECH)
        assertEquals(listOf(2L,5L),events.map {it.elapsedMs});assertEquals(events[0].operation,events[1].operation)
        assertEquals(96044L,events[0].bytes);assertEquals(DictationTraceFailure.NO_SPEECH,events[1].failure)
        assertFalse(DictationTraceEvent::class.java.declaredFields.any {it.type==String::class.java})
    }
}
