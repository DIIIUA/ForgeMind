package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.voice.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceInputOriginTests {
    private class Capture : DictationCapture {
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun recognize(ticket: DictationTicket, transcribing: () -> Unit): String {
            ticket.awaitStop(); transcribing(); gate?.await(); return "Мой текст"
        }
        override fun requestStop() = Unit
        override fun cancel() = Unit
    }

    @Test fun `a mic inside either chat layout cannot interrupt with saved windowed only`() = runTest {
        for (layout in listOf(false,true)) for (mode in DictationMode.entries) {
            val capture=Capture(); val core=ChatDictationController(VoiceCaptureCoordinator(),capture,this)
            val out=mutableListOf<ChatDictationState>()
            core.start("chat",mode,layout,{owner,_->out+=owner},{fail(it)})
            runCurrent();core.finish();runCurrent()
            assertEquals(VoiceInputOrigin.chat(layout),out.single().origin)
            assertFalse(VoiceInterruptMode.WINDOWED_ONLY.shouldInterrupt(out.single().origin))
        }
    }
    @Test fun `stopping a windowed chat recording with the edge button preserves chat origin`() = runTest {
        val core=ChatDictationController(VoiceCaptureCoordinator(),Capture(),this);var owner:ChatDictationState?=null
        core.start("chat",DictationMode.TAP_TO_RECORD,true,{state,_->owner=state},{fail(it)})
        val edge=EdgeDictationBridge(core,this,{"other"},{VoiceSettings()},{_,_->fail("Wrong delivery owner")},{fail(it)})
        runCurrent();edge.toggle();runCurrent()
        assertEquals(VoiceInputOrigin.WINDOWED_CHAT,owner!!.origin)
        assertFalse(VoiceInterruptMode.WINDOWED_ONLY.shouldInterrupt(owner!!.origin))
    }
    @Test fun `stopping an edge recording inside chat preserves the edge interruption choice`() = runTest {
        val core=ChatDictationController(VoiceCaptureCoordinator(),Capture(),this);var owner:ChatDictationState?=null
        val edge=EdgeDictationBridge(core,this,{"original"},{VoiceSettings()},{state,_->owner=state},{fail(it)})
        edge.toggle();runCurrent();core.finish();runCurrent()
        assertEquals("original",owner!!.sessionId)
        assertEquals(VoiceInputOrigin.EDGE_MICROPHONE,owner!!.origin)
        assertTrue(VoiceInterruptMode.WINDOWED_ONLY.shouldInterrupt(owner!!.origin))
    }
    @Test fun `origin survives stop draft send override and late transcription`() = runTest {
        val capture=Capture().apply{gate=CompletableDeferred()};val core=ChatDictationController(VoiceCaptureCoordinator(),capture,this)
        var owner:ChatDictationState?=null
        val id=core.start("chat",DictationMode.HOLD_TO_RECORD,true,{state,_->owner=state},{fail(it)},origin=VoiceInputOrigin.EDGE_MICROPHONE)!!
        runCurrent();core.finish(id,DictationDelivery.DRAFT);runCurrent()
        assertEquals(VoiceInputOrigin.EDGE_MICROPHONE,core.state.value!!.origin)
        core.send(id);capture.gate!!.complete(Unit);runCurrent()
        assertEquals(DictationDelivery.SEND,owner!!.delivery);assertEquals(VoiceInputOrigin.EDGE_MICROPHONE,owner!!.origin)
    }
    @Test fun `draft delivery retains its source without requesting any generation`() = runTest {
        val core=ChatDictationController(VoiceCaptureCoordinator(),Capture(),this);var owner:ChatDictationState?=null
        val edge=EdgeDictationBridge(core,this,{"chat"},{VoiceSettings(dictationHoldAutoSend=false)},{state,_->owner=state},{fail(it)})
        val token=edge.pressHold()!!;runCurrent();edge.releaseHold(token,false);runCurrent()
        assertEquals(DictationDelivery.DRAFT,owner!!.delivery);assertEquals(VoiceInputOrigin.EDGE_MICROPHONE,owner!!.origin)
    }
    @Test fun `existing saved mode identifiers and unrelated voice settings are unchanged`() {
        val json=Json {ignoreUnknownKeys=true}
        for(mode in VoiceInterruptMode.entries) {
            val settings=json.decodeFromString<VoiceSettings>("""{"voiceInterruptMode":"${mode.name}","dictationTapAutoSend":false,"dictationHoldAutoSend":true,"sttLanguage":"ru"}""")
            assertEquals(mode,settings.voiceInterruptMode)
            assertFalse(settings.shouldAutoSendDictation(DictationMode.TAP_TO_RECORD))
            assertTrue(settings.shouldAutoSendDictation(DictationMode.HOLD_TO_RECORD));assertEquals("ru",settings.sttLanguage)
        }
    }
}
