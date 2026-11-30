package com.forgemind.app

import com.forgemind.app.agent.*
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.model.*
import com.forgemind.app.data.usage.UsageAttemptRecord
import com.forgemind.app.llm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.TimeUnit

class NetworkRecoveryFlowTests {
    private val protocols=WireProtocol.entries
    private fun config(server:MockWebServer,p:WireProtocol)=ProviderConfig("custom_network",baseUrl=server.url("/").toString(),
        modelId="m",authMode=ProviderAuthMode.NONE,wireProtocolOverride=p)
    private val messages=listOf(LlmWireMessage(LlmRole.USER,"Synthetic recovery request"))
    private fun body(p:WireProtocol,complete:Boolean):String=when(p) {
        WireProtocol.OPENAI_COMPAT -> "data: {\"choices\":[{\"delta\":{\"content\":\"PARTIAL_KEEP\",\"reasoning_content\":\"THINK_KEEP\"}"+(if(complete) ",\"finish_reason\":\"stop\"" else "")+"}]}\n\n"+(if(complete) "data: [DONE]\n\n" else "")
        WireProtocol.OPENAI_RESPONSES -> "data: {\"type\":\"response.reasoning_text.delta\",\"delta\":\"THINK_KEEP\"}\n\ndata: {\"type\":\"response.output_text.delta\",\"delta\":\"PARTIAL_KEEP\"}\n\n"+(if(complete) "data: {\"type\":\"response.completed\",\"response\":{}}\n\n" else "")
        WireProtocol.ANTHROPIC -> "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"THINK_KEEP\"}}\n\ndata: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\"PARTIAL_KEEP\"}}\n\n"+(if(complete) "data: {\"type\":\"message_stop\"}\n\n" else "")
        WireProtocol.GEMINI -> "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"THINK_KEEP\",\"thought\":true},{\"text\":\"PARTIAL_KEEP\"}]}"+(if(complete) ",\"finishReason\":\"STOP\"" else "")+"}]}\n\n"
        WireProtocol.OLLAMA_NATIVE -> "{\"message\":{\"content\":\"PARTIAL_KEEP\",\"thinking\":\"THINK_KEEP\"},\"done\":$complete}\n"
    }
    private suspend fun events(server:MockWebServer,p:WireProtocol)=withContext(AgentManagedReconnect()) {
        LlmRouter().streamChat(config(server,p),messages,emptyList()).toList()
    }
    @Test fun incompleteEofInEveryActualProtocolPreservesTextAndThinkingWithoutFakeDone()=runBlocking {
        for(p in protocols) MockWebServer().use {s->s.start();s.enqueue(MockResponse().setBody(body(p,false)))
            val e=events(s,p);assertEquals(p.name,1,s.requestCount)
            assertEquals("PARTIAL_KEEP",e.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") {it.text})
            assertEquals("THINK_KEEP",e.filterIsInstance<LlmStreamEvent.ThinkingDelta>().joinToString("") {it.text})
            assertTrue(p.name,e.none {it is LlmStreamEvent.Done});assertTrue(p.name,e.filterIsInstance<LlmStreamEvent.Error>().single().retryable)
        }
    }
    @Test fun realTerminalMarkersInAllFiveProtocolsCompleteNormally()=runBlocking {
        for(p in protocols) MockWebServer().use {s->s.start();s.enqueue(MockResponse().setBody(body(p,true)))
            val e=events(s,p);assertEquals(p.name,1,e.count {it is LlmStreamEvent.Done});assertTrue(e.none {it is LlmStreamEvent.Error})
        }
    }
    @Test fun allProtocolsKeepHttpPermanenceAndRetryAfterThroughTheRouter()=runBlocking {
        for(p in protocols) for(code in listOf(401,429,503)) MockWebServer().use {s->s.start();s.enqueue(MockResponse().setResponseCode(code).addHeader("Retry-After","9").setBody("synthetic"))
            val error=events(s,p).filterIsInstance<LlmStreamEvent.Error>().single()
            assertEquals(p.name,1,s.requestCount);assertEquals(code,error.httpCode);assertEquals(9000L,error.retryAfterMillis)
            assertEquals(code!=401,error.retryable)
        }
    }
    @Test fun realDisconnectDuringEachProtocolIsARecoverableFailureWithPartialOutput()=runBlocking {
        for(p in protocols) MockWebServer().use {s->s.start();s.enqueue(MockResponse().setBody(body(p,false)+":"+"padding".repeat(20000)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            val e=events(s,p);assertTrue(p.name,e.any {it is LlmStreamEvent.TextDelta && it.text.contains("PARTIAL_KEEP")})
            assertTrue(p.name,e.filterIsInstance<LlmStreamEvent.Error>().single().retryable);assertEquals(1,s.requestCount)
        }
    }
    @Test fun aNewContinuationHasDistinctOwnedAttemptsAndKeepsItsSavedPredecessor()=runBlocking {
        for(p in protocols) MockWebServer().use {s->s.start();s.enqueue(MockResponse().setBody(body(p,false)));s.enqueue(MockResponse().setBody(body(p,true)))
            val records=Collections.synchronizedList(mutableListOf<UsageAttemptRecord>())
            val router=LlmRouter(usageRecorder=UsageRecorder {records+=it});val budget=ReconnectBudget();val saved=mutableListOf<ChatMessageEntity>();var parent="user"
            repeat(2) {i->
                val id="answer-$i";val e=withContext(AgentManagedReconnect()+UsageOwnerContext("root","turn")) {
                    router.streamChat(config(s,p),messages,emptyList(),sessionId="chat",messageId=id).toList()
                }
                val error=e.filterIsInstance<LlmStreamEvent.Error>().lastOrNull()
                saved+=ChatMessageEntity(id,"chat",i,"ASSISTANT",e.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") {it.text},
                    thinking=e.filterIsInstance<LlmStreamEvent.ThinkingDelta>().joinToString("") {it.text},parentMessageId=parent)
                if(error!=null) {
                    assertEquals(RecoveryRetryKind.TRANSPORT,GenerationRecoveryPolicy.retryKind(true,error.httpCode,error.retryable))
                    assertEquals(1000L,budget.failed(error.retryAfterMillis));assertTrue(GenerationRecoveryPolicy.continuation(saved.last(),true,null).contains("новый запрос"));parent=id
                }
            }
            assertEquals("answer-0",saved[1].parentMessageId);assertEquals("THINK_KEEP",saved[0].thinking)
            val final=records.associateBy {it.id}.values;assertEquals(2,final.size);assertEquals(2,s.requestCount)
            assertTrue(final.all {it.sessionId=="chat" && it.rootSessionId=="root" && it.turnId=="turn"})
            assertEquals(setOf("answer-0","answer-1"),final.map {it.messageId}.toSet())
        }
    }
    @Test fun stopCancelsEveryActualProtocolAndDoesNotStartAnotherNetworkAttempt()=runBlocking {
        for(p in protocols) MockWebServer().use {s->s.start();s.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val records=Collections.synchronizedList(mutableListOf<UsageAttemptRecord>())
            val job=launch(AgentManagedReconnect()) {LlmRouter(usageRecorder=UsageRecorder {records+=it}).streamChat(config(s,p),messages,emptyList()).collect()}
            withContext(Dispatchers.IO) {assertNotNull(s.takeRequest(5,TimeUnit.SECONDS))}
            job.cancelAndJoin();assertEquals(p.name,1,s.requestCount);assertEquals("CANCELLED",records.last().outcome)
        }
    }
    @Test fun anIncompleteNativeCallIsSavedAsADraftAndNeverPromotedAtEof()=runBlocking {
        MockWebServer().use {s->s.start();val fragment="{\"path\":\"original"
            val payload=buildJsonObject {putJsonArray("choices") {addJsonObject {putJsonObject("delta") {putJsonArray("tool_calls") {addJsonObject {
                put("index",0);put("id","call-id");putJsonObject("function") {put("name","write_file");put("arguments",fragment)}
            }}}}}}
            s.enqueue(MockResponse().setBody("data: $payload\n\n"));val e=events(s,WireProtocol.OPENAI_COMPAT)
            assertTrue(e.none {it is LlmStreamEvent.ToolCallReady});val drafts=StreamToolDrafts();e.filterIsInstance<LlmStreamEvent.ToolCallDraft>().forEach(drafts::accept)
            assertTrue(drafts.cardsJson().contains("original"));assertTrue(drafts.hasDrafts());assertEquals(1,s.requestCount)
        }
    }
    @Test fun responsesAndAnthropicKeepTheirIncompleteArgumentFragments()=runBlocking {
        val fixtures=mapOf(
            WireProtocol.OPENAI_RESPONSES to "data: {\"type\":\"response.output_item.added\",\"item\":{\"type\":\"function_call\",\"id\":\"item\",\"call_id\":\"id\",\"name\":\"write_file\"}}\n\ndata: {\"type\":\"response.function_call_arguments.delta\",\"item_id\":\"item\",\"delta\":\"ARGUMENT_TAIL\"}\n\n",
            WireProtocol.ANTHROPIC to "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"tool_use\",\"id\":\"id\",\"name\":\"write_file\"}}\n\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"ARGUMENT_TAIL\"}}\n\n")
        for((p,fixture) in fixtures) MockWebServer().use {s->s.start();s.enqueue(MockResponse().setBody(fixture));val e=events(s,p)
            assertTrue(e.none {it is LlmStreamEvent.ToolCallReady});val d=StreamToolDrafts();e.filterIsInstance<LlmStreamEvent.ToolCallDraft>().forEach(d::accept)
            assertTrue(p.name,d.cardsJson().contains("ARGUMENT_TAIL"))
        }
    }
    @Test fun aCompletedToolFollowedByAnInterruptedResponseDoesNotPermitReplay()=runBlocking {
        MockWebServer().use {s->s.start();s.enqueue(MockResponse().setBody("{\"message\":{\"tool_calls\":[{\"id\":\"id\",\"function\":{\"name\":\"write_file\",\"arguments\":{}}}]},\"done\":false}\n"))
            val e=events(s,WireProtocol.OLLAMA_NATIVE);val error=e.filterIsInstance<LlmStreamEvent.Error>().single()
            val ready=e.filterIsInstance<LlmStreamEvent.ToolCallReady>();assertEquals(1,ready.size)
            assertEquals(RecoveryRetryKind.NONE,GenerationRecoveryPolicy.retryKind(true,error.httpCode,error.retryable,readyToolCalls=ready.size))
        }
    }
    @Test fun draftAndReadyUsageAreNotCountedTwice()=runBlocking {
        MockWebServer().use {s->s.start();val args="{\"path\":\"a\"}"
            val delta=buildJsonObject {putJsonArray("choices") {addJsonObject {put("finish_reason","tool_calls");putJsonObject("delta") {putJsonArray("tool_calls") {addJsonObject {
                put("id","id");put("index",0);putJsonObject("function") {put("name","read_file");put("arguments",args)}
            }}}}}}
            s.enqueue(MockResponse().setBody("data: $delta\n\ndata: [DONE]\n\n"));val rows=mutableListOf<UsageAttemptRecord>()
            withContext(AgentManagedReconnect()) {LlmRouter(usageRecorder=UsageRecorder {rows+=it}).streamChat(config(s,WireProtocol.OPENAI_COMPAT),messages,emptyList()).toList()}
            assertEquals((args.length/2.8).toLong(),rows.last().estimatedOutput)
        }
    }
    @Test fun aReceivedImageBeforeEofPreventsASecondModelGeneration()=runBlocking {
        MockWebServer().use {s->s.start();s.enqueue(MockResponse().setBody("data: {\"candidates\":[{\"content\":{\"parts\":[{\"inlineData\":{\"mimeType\":\"image/png\",\"data\":\"IMAGE_BYTES\"}}]}}]}\n\n"))
            val e=events(s,WireProtocol.GEMINI);val error=e.filterIsInstance<LlmStreamEvent.Error>().single()
            assertTrue(e.any {it is LlmStreamEvent.ImageGenerated})
            assertEquals(RecoveryRetryKind.NONE,GenerationRecoveryPolicy.retryKind(true,error.httpCode,error.retryable,hasArtifacts=true))
            assertEquals(1,s.requestCount)
        }
    }
    @Test fun textReviewWorkerPersistsDraftDataWhenItsProtocolFails()=runBlocking {
        val record=com.forgemind.app.agent.team.AgentTeamRecord(groupId="g",parentSessionId="parent",parentMessageId="pm",parentRunId="run",
            childSessionId="child",answerMessageId="answer",role="review",providerId="synthetic",modelId="m",createdAt=1)
        val call=com.forgemind.app.agent.team.AgentTeamCall(record,"Team",ProviderConfig("synthetic"),"sys","task")
        var saved:com.forgemind.app.agent.team.AgentTeamTranscript?=null
        val store=object:com.forgemind.app.agent.team.AgentTeamStore {
            override suspend fun create(call:com.forgemind.app.agent.team.AgentTeamCall)=com.forgemind.app.agent.team.AgentTeamChild(call.record)
            override suspend fun checkpoint(child:com.forgemind.app.agent.team.AgentTeamChild,transcript:com.forgemind.app.agent.team.AgentTeamTranscript) {saved=transcript}
            override suspend fun finish(child:com.forgemind.app.agent.team.AgentTeamChild,status:com.forgemind.app.agent.team.AgentTeamOutcome,transcript:com.forgemind.app.agent.team.AgentTeamTranscript,error:String?) {saved=transcript}
        }
        val runner=com.forgemind.app.agent.team.AgentTeamRunner(store,{flowOf(
            LlmStreamEvent.ToolCallDraft("slot","id","write_file","ORIGINAL_DRAFT_TAIL"),LlmStreamEvent.Error("reset",retryable=true))})
        val result=runner.run(listOf(call),com.forgemind.app.agent.team.AgentTeamRunBudget(),8,{1},{true}).single()
        assertEquals(com.forgemind.app.agent.team.AgentTeamOutcome.FAILED,result.status);assertTrue(result.persisted)
        assertTrue(saved!!.toolCardsJson.contains("ORIGINAL_DRAFT_TAIL"))
    }
}
