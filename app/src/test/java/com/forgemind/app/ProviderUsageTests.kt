package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.data.usage.*
import com.forgemind.app.llm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.TimeUnit

class ProviderUsageTests {
    @Test fun defaultOpenRouterEndpointStillSuppliesTheCostCurrencyWhenSavedUrlIsBlank() {
        val e=ProviderUsageParser.openAi(obj("""{"prompt_tokens":10,"completion_tokens":2,"cost":0.0001234}"""),
            ProviderConfig(ProviderType.OPENROUTER.id,baseUrl=""))!!
        assertEquals("USD",e.details!!.costCurrency)
        assertEquals("0.0001234",e.details.providerCost)
    }

    @Test fun routerPresetAndOrdinaryFreeModelBothKeepTerminalUsageAfterFinishReason()=runBlocking {
        for((model,cost) in listOf("@preset/synthetic" to "0.0001234","synthetic/model:free" to "0")) {
            MockWebServer().use { server ->
                server.start();server.enqueue(MockResponse().setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"OK\"},\"finish_reason\":\"stop\"}]}\n\n"+
                    "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":20,\"cost\":$cost,\"prompt_tokens_details\":{\"cached_tokens\":10},\"completion_tokens_details\":{\"reasoning_tokens\":5}}}\n\n"+
                    "data: [DONE]\n\n"))
                val client=okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
                    chain.proceed(chain.request().newBuilder().url(server.url("/chat/completions")).build())
                }.build()
                val rows=mutableListOf<UsageAttemptRecord>()
                val router=LlmRouter(openAiClient=OpenAiCompatibleClient(client),usageRecorder=UsageRecorder {rows+=it})
                router.streamChat(ProviderConfig(ProviderType.OPENROUTER.id,modelId=model,apiKeysRaw="synthetic-key"),
                    messages,emptyList(),sessionId="chat",messageId="answer").toList()
                val last=rows.last()
                assertEquals("SUCCEEDED",last.outcome);assertTrue(last.usageFinal)
                assertEquals(100L,last.usage.input);assertEquals(20L,last.usage.output)
                assertEquals(cost,TokenAccounting.money(TokenAccounting.cost(last)!!.knownTotal))
                assertEquals("USD",TokenAccounting.cost(last)!!.currency)
                assertEquals("answer",last.messageId)
            }
        }
    }
    @Test fun anthropicEofAfterMessageStartRetainsPartialUsageWithoutAZeroOutputBill()=runBlocking {
        MockWebServer().use { server ->server.start();server.enqueue(MockResponse().setBody(
            "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":10,\"output_tokens\":0}}}\n\n"))
            val rows=mutableListOf<UsageAttemptRecord>()
            LlmRouter(usageRecorder=UsageRecorder {rows+=it}).streamChat(cfg(server,WireProtocol.ANTHROPIC),messages,emptyList()).toList()
            assertEquals("INCOMPLETE",rows.last().outcome);assertEquals(10L,rows.last().usage.input)
            assertFalse(rows.last().usageFinal);assertFalse(TokenAccounting.cost(rows.last())!!.complete)
        }
    }
    private fun obj(s:String)=Json.parseToJsonElement(s).jsonObject
    private fun cfg(server:MockWebServer,protocol:WireProtocol=WireProtocol.OPENAI_COMPAT)=ProviderConfig("custom_usage",baseUrl=server.url("/").toString(),
        modelId="m",authMode=ProviderAuthMode.NONE,wireProtocolOverride=protocol,
        modelPrices=mapOf("m" to ModelTokenPricing(input="5",cachedInput="1",output="15")))
    private val messages=listOf(LlmWireMessage(LlmRole.USER,"Synthetic request"))
    private val completion="""data: {"choices":[{"delta":{"content":"OK"},"finish_reason":"stop"}],"usage":{"prompt_tokens":100,"completion_tokens":20,"prompt_tokens_details":{"cached_tokens":10},"completion_tokens_details":{"reasoning_tokens":5}}}

data: [DONE]

"""
    @Test fun openAiReasoningRemainsAnOutputSubsetAndCacheAnInputSubset() {
        val e=ProviderUsageParser.openAi(obj("""{"prompt_tokens":100,"completion_tokens":20,"prompt_tokens_details":{"cached_tokens":10},"completion_tokens_details":{"reasoning_tokens":5}}"""),ProviderConfig("p"))!!
        assertEquals(20L,e.details!!.output);assertEquals(5L,e.details.reasoning);assertEquals(10L,e.details.cachedInput)
    }
    @Test fun missingUsageAndExplicitZeroUsageAreDifferent() {
        assertNull(ProviderUsageParser.openAi(obj("{}"),ProviderConfig("p")))
        assertEquals(0L,ProviderUsageParser.openAi(obj("""{"prompt_tokens":0,"completion_tokens":0}"""),ProviderConfig("p"))!!.details!!.input)
    }
    @Test fun anthropicAddsBothCacheKindsToItsNonCachedInput() {
        val u=ProviderUsageParser.anthropic(obj("""{"input_tokens":50,"cache_read_input_tokens":1000,"cache_creation_input_tokens":500,"cache_creation":{"ephemeral_5m_input_tokens":300,"ephemeral_1h_input_tokens":200},"output_tokens":20}"""))!!.details!!
        assertEquals(1550L,u.input);assertEquals(1000L,u.cachedInput);assertEquals(0L,u.cacheWrite);assertEquals(300L,u.cacheWrite5m)
    }
    @Test fun geminiAddsThoughtTokensOnceAndIncludesToolUseInput() {
        val u=ProviderUsageParser.gemini(obj("""{"promptTokenCount":100,"toolUsePromptTokenCount":5,"cachedContentTokenCount":10,"candidatesTokenCount":20,"thoughtsTokenCount":30}"""))!!.details!!
        assertEquals(105L,u.input);assertEquals(50L,u.output);assertEquals(30L,u.reasoning)
    }
    @Test fun ollamaRetainsReportedPromptCacheCounts() {
        assertEquals(4L,ProviderUsageParser.ollama(obj("""{"prompt_eval_count":10,"prompt_eval_cached_count":4,"eval_count":3}"""))!!.details!!.cachedInput)
    }
    @Test fun amountNeedsKnownCurrencyAndRouterHostIsCheckedExactly() {
        val u=obj("""{"prompt_tokens":10,"completion_tokens":2,"cost":0.012}""")
        assertNull(ProviderUsageParser.openAi(u,ProviderConfig("p",baseUrl="https://openrouter.ai.evil.test"))!!.details!!.providerCost)
        val actual=ProviderUsageParser.openAi(u,ProviderConfig("p",baseUrl="https://openrouter.ai/api/v1"))!!.details!!
        assertEquals("USD",actual.costCurrency);assertEquals("0.012",actual.providerCost)
    }
    @Test fun realHttpRetryIsTwoLedgerAttemptsWithOneChargedUsageSnapshot()=runBlocking {
        MockWebServer().use { server ->server.start();server.enqueue(MockResponse().setResponseCode(503).setBody("retry"));server.enqueue(MockResponse().setBody(completion))
            val rows=mutableListOf<UsageAttemptRecord>();val router=LlmRouter(usageRecorder=UsageRecorder {rows+=it})
            router.streamChat(cfg(server),messages,emptyList(),sessionId="chat",messageId="answer",turnId="turn").toList()
            val final=rows.associateBy {it.id}.values
            assertEquals(2,server.requestCount);assertEquals(2,final.size);assertEquals(1,final.count {it.usageFinal})
            assertTrue(final.all {it.sessionId=="chat" && it.messageId=="answer" && it.turnId=="turn"})
            assertEquals(1,TokenAccounting.totals(final.toList()).single().unknownAttempts)
        }
    }
    @Test fun allFiveActualProtocolStreamsPersistNormalizedUsage()=runBlocking {
        val fixtures=mapOf(
            WireProtocol.OPENAI_COMPAT to completion,
            WireProtocol.OPENAI_RESPONSES to "data: {\"type\":\"response.completed\",\"response\":{\"usage\":{\"input_tokens\":100,\"output_tokens\":20,\"input_tokens_details\":{\"cached_tokens\":10}}}}\n\n",
            WireProtocol.ANTHROPIC to "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":90,\"cache_read_input_tokens\":10,\"output_tokens\":0}}}\n\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":20}}\n\n",
            WireProtocol.GEMINI to "data: {\"usageMetadata\":{\"promptTokenCount\":100,\"cachedContentTokenCount\":10,\"candidatesTokenCount\":15,\"thoughtsTokenCount\":5},\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"OK\"}]},\"finishReason\":\"STOP\"}]}\n\n",
            WireProtocol.OLLAMA_NATIVE to "{\"message\":{\"content\":\"OK\"},\"done\":true,\"prompt_eval_count\":100,\"prompt_eval_cached_count\":10,\"eval_count\":20}\n")
        for((protocol,fixture) in fixtures) MockWebServer().use { server ->server.start();server.enqueue(MockResponse().setBody(fixture))
            val rows=mutableListOf<UsageAttemptRecord>();LlmRouter(usageRecorder=UsageRecorder {rows+=it}).streamChat(cfg(server,protocol),messages,emptyList(),sessionId="chat").toList()
            val last=rows.last();assertEquals(protocol.name,100L,last.usage.input);assertEquals(protocol.name,20L,last.usage.output)
            assertEquals(10L,last.usage.cachedInput);assertTrue(protocol.name,last.usageFinal)
        }
    }
    @Test fun auxiliaryCompletionInheritsOwningChatAndTurn()=runBlocking {
        MockWebServer().use { server ->server.start();server.enqueue(MockResponse().setBody(completion));val rows=mutableListOf<UsageAttemptRecord>()
            withContext(RequestSessionContext("chat")+UsageOwnerContext("root","turn")) {
                LlmRouter(usageRecorder=UsageRecorder {rows+=it}).completeOnce(cfg(server),"system","text",purpose="compaction").getOrThrow()
            }
            assertEquals("chat",rows.last().sessionId);assertEquals("root",rows.last().rootSessionId)
            assertEquals("turn",rows.last().turnId);assertEquals("compaction",rows.last().purpose)
        }
    }
    @Test fun stoppedRealStreamWritesACancelledAttemptWithoutClaimingZeroCost()=runBlocking {
        MockWebServer().use { server ->server.start();server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val rows=Collections.synchronizedList(mutableListOf<UsageAttemptRecord>())
            val job=launch {LlmRouter(usageRecorder=UsageRecorder {rows+=it}).streamChat(cfg(server),messages,emptyList()).collect()}
            withContext(Dispatchers.IO) {assertNotNull(server.takeRequest(5,TimeUnit.SECONDS))}
            job.cancelAndJoin();assertEquals("CANCELLED",rows.last().outcome);assertFalse(rows.last().usageFinal)
            assertFalse(TokenAccounting.cost(rows.last())!!.complete)
        }
    }
    @Test fun responseIncompleteKeepsUsageAndDoesNotBecomeSuccessful()=runBlocking {
        MockWebServer().use { server ->server.start();server.enqueue(MockResponse().setBody("data: {\"type\":\"response.incomplete\",\"response\":{\"usage\":{\"input_tokens\":4,\"output_tokens\":8}}}\n\n"))
            val rows=mutableListOf<UsageAttemptRecord>();LlmRouter(usageRecorder=UsageRecorder {rows+=it}).streamChat(cfg(server,WireProtocol.OPENAI_RESPONSES),messages,emptyList()).toList()
            assertEquals("INCOMPLETE",rows.last().outcome);assertEquals(8L,rows.last().usage.output);assertTrue(rows.last().usageFinal)
        }
    }
}
