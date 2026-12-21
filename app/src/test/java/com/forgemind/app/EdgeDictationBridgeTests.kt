package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.voice.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EdgeDictationBridgeTests {
    private class Capture : DictationCapture {
        var starts = 0; var stops = 0; var early = false; var fail = false
        override suspend fun recognize(ticket: DictationTicket, transcribing: () -> Unit): String {
            starts++
            if (fail) error("capture_failed")
            if (!early) { ticket.awaitStop(); transcribing() }
            return "Слова без потерь"
        }
        override fun requestStop() { stops++ }
        override fun cancel() = Unit
    }
    private class Fixture(scope: CoroutineScope) {
        val coordinator = VoiceCaptureCoordinator()
        val capture = Capture()
        val core = ChatDictationController(coordinator, capture, scope)
        var selected = "chat-a"
        var gate: CompletableDeferred<String?>? = null
        var voice = VoiceSettings(dictationMode = DictationMode.TAP_TO_RECORD,
            dictationTapAutoSend = true, dictationHoldAutoSend = false)
        val out = mutableListOf<Pair<ChatDictationState, String>>()
        val errors = mutableListOf<String>()
        val bridge = EdgeDictationBridge(core, scope,
            resolveChat = { gate?.let { it.await() } ?: selected }, settings = { voice },
            onText = { state, text -> out += state to text }, onError = errors::add)
    }

    @Test fun `tap starts an app owned session and the second tap sends once`() = runTest {
        val f = Fixture(this); f.bridge.toggle(); runCurrent()
        assertEquals(1, f.capture.starts); assertTrue(f.out.isEmpty())
        f.bridge.toggle(); runCurrent()
        assertEquals(1, f.out.size); assertEquals(DictationDelivery.SEND, f.out.single().first.delivery)
        assertEquals(VoiceInputOrigin.EDGE_MICROPHONE, f.out.single().first.origin)
        assertEquals("chat-a", f.out.single().first.sessionId); assertNull(f.core.state.value)
    }
    @Test fun `hold releases according to its independent draft preference`() = runTest {
        val f = Fixture(this); val token = f.bridge.pressHold()!!; runCurrent()
        assertEquals(DictationMode.HOLD_TO_RECORD, f.core.state.value!!.mode)
        f.bridge.releaseHold(token, cancelled = false); runCurrent()
        assertEquals(DictationDelivery.DRAFT, f.out.single().first.delivery)
        assertEquals(1, f.capture.stops)
    }
    @Test fun `hold can send while tap remains a draft`() = runTest {
        val f = Fixture(this); f.voice = f.voice.copy(dictationTapAutoSend = false, dictationHoldAutoSend = true)
        val token = f.bridge.pressHold()!!; runCurrent(); f.bridge.releaseHold(token, false); runCurrent()
        assertEquals(DictationDelivery.SEND, f.out.single().first.delivery)
        f.bridge.toggle(); runCurrent(); f.bridge.toggle(); runCurrent()
        assertEquals(DictationDelivery.DRAFT, f.out.last().first.delivery)
    }
    @Test fun `a natural recognizer result does not end the logical hold session`() = runTest {
        val f = Fixture(this); f.capture.early = true
        val token = f.bridge.pressHold()!!; runCurrent()
        assertTrue(EdgeDictationPolicy.capturing(f.core.state.value, false, false))
        assertTrue(f.out.isEmpty())
        f.bridge.releaseHold(token, false); runCurrent(); assertEquals(1, f.out.size)
    }
    @Test fun `cancelled touch discards only its own recording without sending`() = runTest {
        val f = Fixture(this); val token = f.bridge.pressHold()!!; runCurrent()
        f.bridge.releaseHold(token, true); runCurrent()
        assertTrue(f.out.isEmpty()); assertNull(f.core.state.value); assertFalse(f.coordinator.captureBusy.get())
    }
    @Test fun `release before asynchronous chat lookup cannot open a microphone afterward`() = runTest {
        val f = Fixture(this); f.gate = CompletableDeferred()
        val token = f.bridge.pressHold()!!; runCurrent()
        f.bridge.releaseHold(token, false); f.gate!!.complete("chat-a"); runCurrent()
        assertEquals(0, f.capture.starts); assertTrue(f.out.isEmpty()); assertNull(f.core.state.value)
    }
    @Test fun `a second tap during pending lookup cancels the pending start`() = runTest {
        val f = Fixture(this); f.gate = CompletableDeferred()
        f.bridge.toggle(); runCurrent(); f.bridge.toggle(); f.gate!!.complete("chat-a"); runCurrent()
        assertEquals(0, f.capture.starts); assertNull(f.core.state.value)
    }
    @Test fun `stale release cannot finish a later hold gesture`() = runTest {
        val f = Fixture(this); val old = f.bridge.pressHold()!!; runCurrent()
        f.bridge.releaseHold(old, true); runCurrent()
        val latest = f.bridge.pressHold()!!; runCurrent(); val id = f.core.state.value!!.id
        f.bridge.releaseHold(old, false); runCurrent(); assertEquals(id, f.core.state.value!!.id)
        f.bridge.releaseHold(latest, false); runCurrent(); assertEquals(1, f.out.size)
    }
    @Test fun `service teardown cancels its own capture without generation`() = runTest {
        val f = Fixture(this); f.bridge.toggle(); runCurrent(); f.bridge.cancelOwned(); runCurrent()
        assertTrue(f.out.isEmpty()); assertNull(f.core.state.value)
    }
    @Test fun `teardown cannot cancel a later capture started in a chat window`() = runTest {
        val f = Fixture(this); f.capture.fail = true; f.bridge.toggle(); runCurrent()
        f.capture.fail = false
        val id = f.core.start("elsewhere", DictationMode.TAP_TO_RECORD, false, { _, _ -> }, { fail(it) })!!
        runCurrent(); f.bridge.cancelOwned(); runCurrent()
        assertEquals(id, f.core.state.value!!.id); f.core.cancel(id); runCurrent()
    }
    @Test fun `edge tap finishes an existing chat capture through its original callback`() = runTest {
        val f = Fixture(this); val elsewhere = mutableListOf<ChatDictationState>()
        f.core.start("original", DictationMode.TAP_TO_RECORD, false, { state, _ -> elsewhere += state }, { fail(it) })
        runCurrent(); f.bridge.toggle(); runCurrent()
        assertEquals("original", elsewhere.single().sessionId); assertTrue(f.out.isEmpty()); assertEquals(1, f.capture.starts)
    }
    @Test fun `switching chats cannot retarget the recorded words`() = runTest {
        val f = Fixture(this); f.bridge.toggle(); runCurrent(); f.selected = "chat-b"
        f.bridge.toggle(); runCurrent()
        val owner = f.out.single().first
        assertEquals("chat-a", owner.sessionId)
        assertTrue(EdgeDictationPolicy.saveAsDraft(owner, f.selected, commandMode = false))
    }
    @Test fun `a hands free owner rejects edge capture without losing microphone ownership`() = runTest {
        val f = Fixture(this); assertTrue(f.coordinator.claimHandsFree("handsfree") {})
        f.bridge.toggle(); runCurrent()
        assertEquals(listOf("voice_capture_busy"), f.errors); assertEquals(0, f.capture.starts)
        assertTrue(f.coordinator.captureBusy.get()); f.bridge.cancelOwned(); f.coordinator.releaseHandsFree("handsfree")
    }
    @Test fun `hold recording never steals layout editing gestures or unrelated edge buttons`() {
        assertTrue(EdgeDictationPolicy.holdGesture(DictationMode.HOLD_TO_RECORD, true, true))
        assertFalse(EdgeDictationPolicy.holdGesture(DictationMode.HOLD_TO_RECORD, false, true))
        assertFalse(EdgeDictationPolicy.holdGesture(DictationMode.HOLD_TO_RECORD, true, false))
        assertFalse(EdgeDictationPolicy.holdGesture(DictationMode.TAP_TO_RECORD, true, true))
    }
    @Test fun `recording stays lit between utterances but not during final transcription`() {
        val state = ChatDictationState("id", "a", DictationMode.TAP_TO_RECORD, true)
        assertTrue(EdgeDictationPolicy.capturing(state, false, false))
        assertFalse(EdgeDictationPolicy.capturing(state.copy(transcribing = true), false, false))
        assertTrue(EdgeDictationPolicy.capturing(null, true, false))
        assertFalse(EdgeDictationPolicy.capturing(null, false, false))
    }
    @Test fun `draft preference and terminal review cannot be bypassed by edge auto send`() {
        val owner = ChatDictationState("id", "a", DictationMode.TAP_TO_RECORD, true)
        assertFalse(EdgeDictationPolicy.saveAsDraft(owner, "a", false))
        assertTrue(EdgeDictationPolicy.saveAsDraft(owner, "a", true))
        assertTrue(EdgeDictationPolicy.saveAsDraft(owner.copy(delivery = DictationDelivery.DRAFT), "a", false))
    }
}
