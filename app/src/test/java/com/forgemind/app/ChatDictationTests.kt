package com.forgemind.app

import com.forgemind.app.data.model.DictationMode
import com.forgemind.app.data.model.VoiceSettings
import com.forgemind.app.voice.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatDictationTests {
    private class Capture : DictationCapture {
        var starts = 0; var stops = 0; var cancellations = 0
        var early = false; var failure = false
        var text = "Распознанный текст"
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun recognize(ticket: DictationTicket, transcribing: () -> Unit): String {
            starts++
            if (failure) error("capture_failed")
            if (!early) { ticket.awaitStop(); transcribing(); gate?.await() }
            return text
        }
        override fun requestStop() { stops++ }
        override fun cancel() { cancellations++ }
    }
    private class Fixture(scope: CoroutineScope) {
        val coordinator = VoiceCaptureCoordinator()
        val capture = Capture()
        val results = mutableListOf<Pair<ChatDictationState, String>>()
        val errors = mutableListOf<String>()
        var micStarts = 0; var micFinishes = 0
        val controller = ChatDictationController(coordinator, capture, scope, { micStarts++ }, { micFinishes++ })
        fun start(mode: DictationMode = DictationMode.HOLD_TO_RECORD, windowed: Boolean = false) =
            controller.start("origin-chat", mode, windowed, { state, text -> results += state to text }, errors::add)!!
    }
    @Test fun `hold release waits for the recognizer then sends exactly once`() = runTest {
        val f = Fixture(this); val id = f.start(); runCurrent()
        assertTrue(f.results.isEmpty()); assertTrue(f.coordinator.captureBusy.get())
        f.controller.finish(id, DictationDelivery.SEND); runCurrent()
        assertEquals(1, f.results.size); assertEquals(DictationDelivery.SEND, f.results.single().first.delivery)
        assertEquals(1, f.capture.stops); assertFalse(f.controller.finish(id)); assertNull(f.controller.state.value)
        assertEquals(1, f.micFinishes); assertFalse(f.coordinator.captureBusy.get())
    }
    @Test fun `second tap can finish into a draft without requesting model generation`() = runTest {
        val f = Fixture(this); val id = f.start(DictationMode.TAP_TO_RECORD); runCurrent()
        assertTrue(f.results.isEmpty())
        f.controller.finish(id, DictationDelivery.DRAFT); runCurrent()
        assertEquals(DictationDelivery.DRAFT, f.results.single().first.delivery)
        assertEquals("Распознанный текст", f.results.single().second)
    }
    @Test fun `an early Android utterance result is not delivered before release or second tap`() = runTest {
        val f = Fixture(this); f.capture.early = true
        val id = f.start(); runCurrent(); assertTrue(f.results.isEmpty())
        f.controller.finish(id, DictationDelivery.DRAFT); runCurrent()
        assertEquals(1, f.results.size); assertEquals(DictationDelivery.DRAFT, f.results.single().first.delivery)
    }
    @Test fun `explicit send overrides draft mode even while transcription is pending`() = runTest {
        val f = Fixture(this); f.capture.gate = CompletableDeferred()
        val id = f.start(); runCurrent()
        f.controller.finish(id, DictationDelivery.DRAFT); runCurrent()
        assertTrue(f.controller.state.value!!.transcribing); assertTrue(f.results.isEmpty())
        assertTrue(f.controller.send(id)); f.capture.gate!!.complete(Unit); runCurrent()
        assertEquals(DictationDelivery.SEND, f.results.single().first.delivery)
        assertEquals(1, f.capture.stops)
    }
    @Test fun `later finger release cannot undo a deliberate stop or downgrade explicit send`() = runTest {
        val f = Fixture(this); f.capture.gate = CompletableDeferred()
        val id = f.start(); runCurrent()
        f.controller.finish(id, DictationDelivery.DRAFT)
        f.controller.finish(id, DictationDelivery.SEND); runCurrent()
        f.capture.gate!!.complete(Unit); runCurrent()
        assertEquals(DictationDelivery.DRAFT, f.results.single().first.delivery)
    }
    @Test fun `gesture cancellation sends neither a draft nor a model request`() = runTest {
        val f = Fixture(this); val id = f.start(); runCurrent()
        f.controller.cancel(id); runCurrent()
        assertTrue(f.results.isEmpty()); assertTrue(f.errors.isEmpty())
        assertNull(f.controller.state.value); assertFalse(f.coordinator.captureBusy.get())
        assertEquals(1, f.micFinishes)
    }
    @Test fun `cancel before queued startup cannot leave the microphone permanently busy`() = runTest {
        val f = Fixture(this); val id = f.start(); f.controller.cancel(id); runCurrent()
        assertEquals(0, f.capture.starts); assertEquals(0, f.micStarts); assertEquals(0, f.micFinishes)
        assertFalse(f.coordinator.captureBusy.get()); assertNull(f.controller.state.value)
    }
    @Test fun `release of a previous gesture cannot finish or cancel a newer capture`() = runTest {
        val f = Fixture(this); val old = f.start(); runCurrent(); f.controller.cancel(old); runCurrent()
        val current = f.start(); runCurrent()
        assertFalse(f.controller.finish(old)); assertFalse(f.controller.cancel(old)); assertFalse(f.controller.send(old))
        assertEquals(current, f.controller.state.value!!.id)
        f.controller.finish(current); runCurrent(); assertEquals(1, f.results.size)
    }
    @Test fun `classic and windowed surfaces finish the same process owned session`() = runTest {
        for (windowed in listOf(false, true)) for (mode in DictationMode.entries) {
            val f = Fixture(this); f.start(mode, windowed); runCurrent()
            assertTrue(f.controller.finish()); runCurrent()
            assertEquals("origin-chat", f.results.single().first.sessionId)
            assertEquals(windowed, f.results.single().first.windowed); assertEquals(mode, f.results.single().first.mode)
        }
    }
    @Test fun `busy microphone rejects a second surface and a competing hands free owner`() = runTest {
        val f = Fixture(this); val id = f.start(); runCurrent()
        assertNull(f.controller.start("other-chat", DictationMode.TAP_TO_RECORD, true, { _, _ -> fail() }, { fail() }))
        assertFalse(f.coordinator.claimHandsFree("voice") {})
        f.controller.cancel(id); runCurrent()
        assertTrue(f.coordinator.claimHandsFree("voice") {})
        assertNull(f.controller.start("other-chat", DictationMode.TAP_TO_RECORD, true, { _, _ -> fail() }, { fail() }))
        f.coordinator.releaseHandsFree("voice")
    }
    @Test fun `capture failure releases foreground state and balanced speech suppression`() = runTest {
        val f = Fixture(this); f.capture.failure = true; f.start(); runCurrent()
        assertEquals(listOf("capture_failed"), f.errors); assertTrue(f.results.isEmpty())
        assertEquals(1, f.micStarts); assertEquals(1, f.micFinishes); assertFalse(f.coordinator.captureBusy.get())
    }
    @Test fun `empty audio does not create an empty chat turn`() = runTest {
        val f = Fixture(this); f.capture.text = "   "; val id = f.start(); runCurrent()
        f.controller.send(id); runCurrent(); assertTrue(f.results.isEmpty()); assertEquals(listOf("dictation_empty"), f.errors)
    }
    @Test fun `long unicode dictation is not truncated to a UI preview`() = runTest {
        val f = Fixture(this); val text = "🙂 Слова без потерь\n".repeat(20000); f.capture.text = text
        val id = f.start(); runCurrent(); f.controller.send(id); runCurrent(); assertEquals(text, f.results.single().second)
    }
    @Test fun `old auto send preference is inherited independently by both modes`() {
        for (enabled in listOf(false, true)) {
            val old = Json.decodeFromString<VoiceSettings>("""{"autoSendAfterVoice":$enabled}""")
            assertEquals(DictationMode.TAP_TO_RECORD, old.dictationMode)
            assertEquals(enabled, old.shouldAutoSendDictation(DictationMode.TAP_TO_RECORD))
            assertEquals(enabled, old.shouldAutoSendDictation(DictationMode.HOLD_TO_RECORD))
        }
    }
    @Test fun `tap and hold can have opposite delivery preferences and survive settings serialization`() {
        val original = VoiceSettings(autoSendAfterVoice = false, dictationMode = DictationMode.HOLD_TO_RECORD,
            dictationTapAutoSend = true, dictationHoldAutoSend = false)
        val restored = Json.decodeFromString<VoiceSettings>(Json.encodeToString(original))
        assertTrue(restored.shouldAutoSendDictation(DictationMode.TAP_TO_RECORD))
        assertFalse(restored.shouldAutoSendDictation(DictationMode.HOLD_TO_RECORD))
        assertEquals(DictationMode.HOLD_TO_RECORD, restored.dictationMode)
    }
}
