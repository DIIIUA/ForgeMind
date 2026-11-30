package com.forgemind.app

import com.forgemind.app.agent.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.model.*
import com.forgemind.app.llm.*
import kotlinx.coroutines.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import javax.net.ssl.SSLHandshakeException
import java.security.cert.CertificateException

class TransportRecoveryTests {
    @Test fun onlyTransientHttpFailuresGetTransportReconnects() {
        for(code in listOf(408,429,500,502,503,504,520,524,529))
            assertEquals(code.toString(),RecoveryRetryKind.TRANSPORT,GenerationRecoveryPolicy.retryKind(true,code,true))
        for(code in listOf(400,401,402,403,404,407,422,501,505))
            assertEquals(code.toString(),RecoveryRetryKind.NONE,GenerationRecoveryPolicy.retryKind(true,code,true))
    }
    @Test fun nonRetryableProtocolFailuresNeverFallIntoEmptyOutputCorrection() {
        assertEquals(RecoveryRetryKind.NONE,GenerationRecoveryPolicy.retryKind(true,null,false,emptyReply=true))
        assertEquals(RecoveryRetryKind.EMPTY_OUTPUT,GenerationRecoveryPolicy.retryKind(false,null,false,emptyReply=true))
        assertEquals(RecoveryRetryKind.NONE,GenerationRecoveryPolicy.retryKind(false,null,false))
    }
    @Test fun readyToolsArtifactsAndMissingKeysPreventAutomaticReplay() {
        assertEquals(RecoveryRetryKind.NONE,GenerationRecoveryPolicy.retryKind(true,503,true,readyToolCalls=1))
        assertEquals(RecoveryRetryKind.NONE,GenerationRecoveryPolicy.retryKind(true,503,true,hasArtifacts=true))
        assertEquals(RecoveryRetryKind.NONE,GenerationRecoveryPolicy.retryKind(true,503,true,missingKey=true))
    }
    @Test fun transportBudgetIsThreeExponentialReconnectsAndCanReset()=runBlocking {
        val b=ReconnectBudget();assertEquals(1000L,b.failed());assertEquals(2000L,b.failed());assertEquals(4000L,b.failed());assertNull(b.failed())
        b.reset();assertEquals(0,b.failures);assertEquals(1000L,b.failed())
    }
    @Test fun anAgentOwnedRequestDisablesNestedAdapterReconnects()=runBlocking {
        assertTrue(TransportRecoveryPolicy.clientMayRetry(1));assertFalse(TransportRecoveryPolicy.clientMayRetry(3))
        withContext(AgentManagedReconnect()) {assertFalse(TransportRecoveryPolicy.clientMayRetry(1))}
    }
    @Test fun retryAfterDeltaAndServerMinimumAreRespected() {
        assertEquals(12000L,TransportRecoveryPolicy.retryAfterMillis("12",0))
        assertEquals(12000L,TransportRecoveryPolicy.reconnectDelayMillis(1,12000))
        assertEquals(4000L,TransportRecoveryPolicy.reconnectDelayMillis(3,0))
    }
    @Test fun allThreeHttpDateFormsUseTheCorrectFutureDelay() {
        val instant=784111777000L
        for(text in listOf("Sun, 06 Nov 1994 08:49:37 GMT","Sunday, 06-Nov-94 08:49:37 GMT","Sun Nov  6 08:49:37 1994"))
            assertEquals(text,10000L,TransportRecoveryPolicy.retryAfterMillis(text,instant-10000))
    }
    @Test fun invalidPastAndEnormousRetryAfterNeverOverflowOrShortenServerWait() {
        for(text in listOf("-5","+8","not a date","NaN")) assertNull(TransportRecoveryPolicy.retryAfterMillis(text,0))
        assertEquals(0L,TransportRecoveryPolicy.retryAfterMillis("Sun, 06 Nov 1994 08:49:37 GMT",784111778000L))
        assertEquals(Long.MAX_VALUE,TransportRecoveryPolicy.retryAfterMillis("9".repeat(200),0))
        assertNull(TransportRecoveryPolicy.reconnectDelayMillis(1,Long.MAX_VALUE))
        assertNull(TransportRecoveryPolicy.reconnectDelayMillis(1,121000))
    }
    @Test fun certificateConfigurationAndProgrammerErrorsAreNotTransientNetworkErrors() {
        assertTrue(TransportRecoveryPolicy.transientException(IOException("reset")))
        val tls=SSLHandshakeException("certificate").apply {initCause(CertificateException("invalid"))}
        assertFalse(TransportRecoveryPolicy.transientException(tls))
        assertFalse(TransportRecoveryPolicy.transientException(IllegalArgumentException("bad configuration")))
        assertFalse(TransportRecoveryPolicy.transientException(CancellationException("Stop")))
    }
    @Test fun structuredProviderErrorsKeepTheirTemporaryOrPermanentMeaning() {
        assertEquals(529,TransportRecoveryPolicy.providerCode(null,"overloaded_error"))
        assertEquals(429,TransportRecoveryPolicy.providerCode(null,"rate_limit_error"))
        assertEquals(401,TransportRecoveryPolicy.providerCode(null,"authentication_error"))
        assertEquals(400,TransportRecoveryPolicy.providerCode(null,"model_not_found"))
        assertFalse(TransportRecoveryPolicy.failure("bad",ProviderStreamException("bad",400)).retryable)
    }
    @Test fun stopDuringCountdownNeverReachesTheNextRequest()=runBlocking {
        val entered=CompletableDeferred<Unit>();var requests=0
        val job=launch {TransportRecoveryPolicy.awaitRetry(4000) {entered.complete(Unit)};requests++}
        entered.await();job.cancelAndJoin();assertEquals(0,requests)
    }
    @Test fun aCancelledRunDoesNotConsumeANewReconnectBudget()=runBlocking {
        val b=ReconnectBudget();var cancelled=false
        val job=launch {cancel();try {b.failed()} catch(_:CancellationException) {cancelled=true}}
        job.join();assertTrue(cancelled);assertEquals(0,b.failures)
    }
    @Test fun draftArgumentsIdsAndUnicodeTailArePreservedExactlyWithoutAnExecutableCall() {
        val d=StreamToolDrafts();val raw="{\"text\":\""+"данные🚀".repeat(30000)+"TAIL"
        d.accept(LlmStreamEvent.ToolCallDraft("slot","real-id","write_file",raw.take(90000)))
        d.accept(LlmStreamEvent.ToolCallDraft("slot",argumentsDelta=raw.drop(90000)))
        val card=Json.decodeFromString<List<ToolExecutionCard>>(d.cardsJson()).single()
        assertEquals("real-id",card.callId);assertEquals(raw,card.argumentsJson);assertEquals(ToolExecutionStatus.ERROR,card.status)
        assertTrue(card.summary.contains("не выполнялся"))
    }
    @Test fun completedDraftIsRemovedAndAStoppedReadyCallIsStillMarkedNotExecuted() {
        val d=StreamToolDrafts();val call=ToolCallInfo("id","read_file","{}")
        d.accept(LlmStreamEvent.ToolCallDraft("slot",call.id,call.name,"{}"));d.completed(LlmStreamEvent.ToolCallReady(call,"slot"))
        assertFalse(d.hasDrafts());assertEquals("[]",d.cardsJson())
        assertEquals(call.argumentsJson,Json.decodeFromString<List<ToolExecutionCard>>(d.cardsJson(listOf(call))).single().argumentsJson)
    }
    @Test fun receivingArgumentsDoesNotPrematurelyShowAnInterruptedCard() {
        val d=StreamToolDrafts();d.accept(LlmStreamEvent.ToolCallDraft("s",name="read_file",argumentsDelta="{"))
        assertEquals(ToolExecutionStatus.RUNNING,Json.decodeFromString<List<ToolExecutionCard>>(d.cardsJson(interrupted=false)).single().status)
    }
    @Test fun metadataFieldsUseLosslessHistoryPaginationAndKeepTheOwner() {
        val raw="данные🚀".repeat(10000)+"TAIL";val s=ChatSessionEntity("owner","chat")
        val m=ChatMessageEntity("m",s.id,0,"ASSISTANT",toolCardsJson=raw,toolCallsJson=raw,attachmentsJson=raw)
        for(field in listOf("tool_cards","tool_calls","attachments")) {
            var offset=0;val restored=StringBuilder()
            while(true) {
                val page=ChatHistoryReadPolicy.read(s,listOf(m),"caller",messageId=m.id,field=field,offsetChar=offset,limitChars=4097)
                restored.append(page.getValue("messages").jsonArray.single().jsonObject.getValue("content").jsonPrimitive.content)
                if(page["next_cursor"]==JsonNull) break
                val next=page.getValue("next_cursor").jsonObject;assertEquals("owner",next.getValue("session_id").jsonPrimitive.content)
                assertEquals(field,next.getValue("field").jsonPrimitive.content);offset=next.getValue("offset_char").jsonPrimitive.int
            }
            assertEquals(raw,restored.toString())
        }
    }
    @Test fun continuationPointsToDraftDataWithoutEmbeddingOrExecutingIt() {
        val m=ChatMessageEntity("m","s",0,"ASSISTANT",toolCardsJson="PRIVATE_DRAFT_ARGUMENTS")
        val text=GenerationRecoveryPolicy.continuation(m,false,null)
        assertTrue(text.contains("tool_cards"));assertFalse(text.contains("PRIVATE_DRAFT_ARGUMENTS"));assertTrue(text.contains("не исполнялись"))
    }
    @Test fun aReceivedImageKeepsItsOriginalDataUntilLocalSavingIsConfirmed() {
        val source="data:image/png;base64,"+"a".repeat(80000)+"TAIL"
        val d=StreamToolDrafts();d.receivedArtifact("asset",source,"image/png")
        val card=Json.decodeFromString<List<ToolExecutionCard>>(d.cardsJson()).single()
        assertEquals(source,Json.parseToJsonElement(card.argumentsJson).jsonObject.getValue("data_or_url").jsonPrimitive.content)
        d.savedArtifact("asset");assertEquals("[]",d.cardsJson())
    }
}
