package com.forgemind.app

import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.model.*
import com.forgemind.app.voice.realtime.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SparkRetryAndConnectionTests {
    @Test fun simultaneousEntryPointsForOneChatCannotOverlapProviderStartup()=runBlocking {
        val gate=SparkConnectionGate();val opened=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val order=mutableListOf<String>()
        val mic=launch {gate.withSession("a") {order.add("mic-start");opened.complete(Unit);release.await();order.add("mic-ready")}}
        opened.await()
        val typed=launch {gate.withSession("a") {order.add("typed-sees-ready")}}
        yield();assertEquals(listOf("mic-start"),order)
        release.complete(Unit);joinAll(mic,typed)
        assertEquals(listOf("mic-start","mic-ready","typed-sees-ready"),order)
    }
    @Test fun startingOneChatDoesNotBlockAnIndependentChat()=runBlocking {
        val gate=SparkConnectionGate();val opened=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val a=launch {gate.withSession("a") {opened.complete(Unit);release.await()}}
        opened.await()
        assertEquals("b",withTimeout(1000) {gate.withSession("b") {"b"}})
        release.complete(Unit);a.join()
    }
    private fun row(id:String,role:String,parent:String?=null)=ChatMessageEntity(id,"chat",0,role,content=id,parentMessageId=parent)
    @Test fun retryBootstrapEndsAtTheExistingUserRatherThanTheFailedAnswer() {
        val user=row("u","USER");val failed=row("bad","ASSISTANT","u").copy(isError=true)
        val next=row("later","USER","bad")
        assertEquals(listOf(user),SparkRetryPolicy.prefix(listOf(user,failed,next),"u"))
        assertTrue(SparkRetryPolicy.prefix(listOf(user),ConversationBranching.ROOT_KEY).isEmpty())
    }
    @Test fun aMissingRetryAnchorDoesNotSilentlySelectAnotherTurn() {
        try {SparkRetryPolicy.prefix(listOf(row("u","USER")),"missing");fail("Wrong retry target accepted")}
        catch(e:IllegalStateException) {assertEquals("voice_retry_anchor_missing",e.message)}
    }
    private fun buffer():VoiceTranscriptBuffer {
        var n=0
        return VoiceTranscriptBuffer("chat","provider","live",now={1L},newId={"${n++}"},ownDialogue=true)
    }
    @Test fun aRetriedAssistantKeepsTheOriginalBranchParentWithoutAnotherHumanRow() {
        val b=buffer();b.expectAssistantReplyTo("original-user")
        b.accept(VoiceEvent.Transcript("answer",false,"Replacement",true,snapshot=true))
        val finished=b.endTurn();b.complete(finished.assistantIds)
        assertEquals(1,b.snapshot().size)
        assertEquals("ASSISTANT",b.snapshot().single().role)
        assertEquals("original-user",b.snapshot().single().parentMessageId)
        val active=ConversationBranching.resolve(listOf(row("original-user","USER"),row("old","ASSISTANT","original-user").copy(orderIndex=1),
            b.snapshot().single().copy(orderIndex=2)),ConversationBranching.withSelection("{}","original-user",b.snapshot().single().id))
        assertEquals(b.snapshot().single().id,active.activeMessages.last().id)
    }
    @Test fun onlyTheFirstAssistantPartUsesTheRetryAnchor() {
        val b=buffer();b.expectAssistantReplyTo("u")
        val first=b.accept(VoiceEvent.Transcript("a",false,"One",true,snapshot=true))!!
        val second=b.accept(VoiceEvent.Transcript("b",false,"Two",true,snapshot=true))!!
        assertEquals("u",first.parentMessageId);assertNull(second.parentMessageId)
    }
    @Test fun newHumanInputCancelsAnUnansweredRetryAnchorAndRetryFramesAreInternal() {
        val b=buffer();b.expectAssistantReplyTo("old-user")
        b.accept(VoiceEvent.Transcript("new-u",true,"New request",true,snapshot=true))
        assertNull(b.accept(VoiceEvent.Transcript("a",false,"New answer",true,snapshot=true))!!.parentMessageId)
        val frames=RealtimeWire(RealtimeVoiceProfile(protocol=RealtimeVoiceProtocol.GEMINI_LIVE)).context(SparkRetryPolicy.NOTICE)
        assertTrue(frames.all {it.containsKey("clientContent") && !it.containsKey("realtimeInput")})
        assertTrue(frames.toString().contains("FORGEMIND_INTERNAL_NOTIFICATION"))
    }
    @Test fun quotaCloseBecomesAUsefulLimitCodeWithoutExposingTheReason() {
        assertEquals("voice_quota_exceeded",VoiceConnectionDiagnostics.closeFailureCode(1011,"Resource has been exhausted (check quota); private trace"))
        assertEquals(VoiceConnectionDiagnostics.Reason.QUOTA,VoiceConnectionDiagnostics.failureClass("voice_quota_exceeded"))
    }
    @Test fun unrelatedCloseCodesRemainDistinguishable() {
        assertEquals("voice_connection_closed_1007",VoiceConnectionDiagnostics.closeFailureCode(1007,"invalid parameters"))
        assertEquals("voice_connection_closed_1011",VoiceConnectionDiagnostics.closeFailureCode(1011,"Internal error"))
    }
}
