package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.llm.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class CompactionCompletionTests {
    private val config=ProviderConfig(ProviderType.OPENROUTER.id,modelId="@preset/synthetic",maxTokens=16000,
        contextWindow=128000,customDisplayName="Synthetic",authMode=ProviderAuthMode.NONE,
        extraBodyJson="""{"preset":"synthetic","reasoning":{"effort":"high"}}""")
    @Test fun compactionKeepsTheConfiguredOutputBudgetRatherThanTheUtility4096Cap() {
        assertEquals(16000,AuxiliaryCompletionPolicy.compactionOutputLimit(config))
        assertEquals(16000,AuxiliaryCompletionPolicy.request(config,"compaction",AuxiliaryCompletionPolicy.Reasoning.DISABLED).maxTokens)
        assertEquals(4096,AuxiliaryCompletionPolicy.request(config,"title",AuxiliaryCompletionPolicy.Reasoning.DISABLED).maxTokens)
    }
    @Test fun theOutputReserveFitsASmallContextAndRespectsASmallerExplicitBudget() {
        assertEquals(2048,AuxiliaryCompletionPolicy.compactionOutputLimit(config.copy(contextWindow=8192)))
        assertEquals(512,AuxiliaryCompletionPolicy.compactionOutputLimit(config.copy(maxTokens=512)))
        assertEquals(8192,AuxiliaryCompletionPolicy.compactionOutputLimit(config.copy(maxTokens=0)))
    }
    @Test fun explicitReasoningControlDoesNotRewriteTheSavedPresetOrOtherRequestFields() {
        val original=config.extraBodyJson
        val changed=AuxiliaryCompletionPolicy.request(config,"compaction",AuxiliaryCompletionPolicy.Reasoning.DISABLED)
        val json=Json.parseToJsonElement(changed.extraBodyJson).jsonObject
        assertFalse(json.getValue("reasoning").jsonObject.getValue("enabled").jsonPrimitive.boolean)
        assertEquals("synthetic",json.getValue("preset").jsonPrimitive.content)
        assertEquals(original,config.extraBodyJson);assertEquals(config.modelId,changed.modelId)
    }
    @Test fun thinkingWithoutAFinalAnswerIsNeverAcceptedAsSummaryText() {
        val result=AuxiliaryCompletionPolicy.result("","length",true,null,false)
        assertTrue(result.isFailure);assertNull(result.getOrNull())
        val error=result.exceptionOrNull() as AuxiliaryOutputException
        assertTrue(error.hadReasoning);assertEquals("length",error.finishReason)
    }
    @Test fun aTruncatedSummaryIsRejectedEvenIfItContainsSomeText() {
        assertTrue(AuxiliaryCompletionPolicy.result("Unfinished memory","length",false,null,false).isFailure)
        assertEquals("Partial utility reply",AuxiliaryCompletionPolicy.result("Partial utility reply","length",false,null,true).getOrThrow())
    }
    @Test fun authenticationAndBillingErrorsAreNotRetriedAsReasoningProblems() {
        for(code in listOf(401,402,403,502)) assertNull(AuxiliaryCompletionPolicy.nextMode("compaction",config,
            AuxiliaryCompletionPolicy.Reasoning.DISABLED,AuxiliaryCompletionException("reasoning unavailable",code,false),
            setOf(AuxiliaryCompletionPolicy.Reasoning.DISABLED)))
    }
    @Test fun retryModesAreBoundedAndOnlyApplyToCompactionOnTheSameProvider() {
        val first=AuxiliaryCompletionPolicy.Reasoning.DISABLED;val low=AuxiliaryCompletionPolicy.Reasoning.LOW
        val error=AuxiliaryOutputException("No final text","length",true)
        assertEquals(low,AuxiliaryCompletionPolicy.nextMode("compaction",config,first,error,setOf(first)))
        assertNull(AuxiliaryCompletionPolicy.nextMode("compaction",config,low,error,setOf(first,low)))
        assertNull(AuxiliaryCompletionPolicy.nextMode("title",config,first,error,setOf(first)))
    }
    private fun response(text:String="",thinking:String="",finish:String="stop")="data: "+buildJsonObject {
        put("choices",buildJsonArray {add(buildJsonObject {
            put("delta",buildJsonObject {if(text.isNotEmpty())put("content",text);if(thinking.isNotEmpty())put("reasoning",thinking)})
            put("finish_reason",finish)
        })})
    }.toString()+"\n\ndata: [DONE]\n\n"
    private suspend fun withRouter(replies:List<Pair<Int,String>>,block:suspend (LlmRouter,MutableList<JsonObject>)->Unit) {
        val pending=java.util.ArrayDeque(replies);val requests=mutableListOf<JsonObject>()
        val client=OkHttpClient.Builder().addInterceptor {chain ->
            val buffer=Buffer();checkNotNull(chain.request().body).writeTo(buffer)
            requests+=Json.parseToJsonElement(buffer.readUtf8()).jsonObject
            val (code,body)=pending.removeFirst()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("Synthetic")
                .body(body.toResponseBody("text/event-stream".toMediaType())).build()
        }.build()
        try {block(LlmRouter(openAiClient=OpenAiCompatibleClient(client)),requests)}
        finally {client.connectionPool.evictAll();client.dispatcher.executorService.shutdown()}
    }
    @Test fun realStreamRetriesAReasoningOnlyBudgetExhaustionThenKeepsTheFinalSummary()=runBlocking {
        withRouter(listOf(200 to response(thinking="Synthetic reasoning only",finish="length"),200 to response("Useful summary"))) {router,requests ->
            assertEquals("Useful summary",router.completeOnce(config,"Summarize","Synthetic input",false,"compaction").getOrThrow())
            assertEquals(2,requests.size)
            assertEquals(16000,requests.first().getValue("max_tokens").jsonPrimitive.int)
            assertFalse(requests.first().getValue("reasoning").jsonObject.getValue("enabled").jsonPrimitive.boolean)
            assertEquals("low",requests.last().getValue("reasoning").jsonObject.getValue("effort").jsonPrimitive.content)
            assertTrue(requests.all {it.getValue("model").jsonPrimitive.content==config.modelId})
        }
    }
    @Test fun aProviderRejectingReasoningParametersCanUseItsOwnDefaults()=runBlocking {
        withRouter(listOf(400 to """{"error":{"message":"reasoning parameter is not supported"}}""",200 to response("Summary"))) {router,requests ->
            assertEquals("Summary",router.completeOnce(config,"Summarize","Synthetic input",false,"compaction").getOrThrow())
            assertEquals(2,requests.size);assertFalse(requests.last().containsKey("reasoning"))
        }
    }
    @Test fun twoReasoningOnlyResponsesFailWithoutPromotingThoughtsToMemory()=runBlocking {
        withRouter(listOf(200 to response(thinking="FIRST_PRIVATE_THINKING",finish="length"),
            200 to response(thinking="SECOND_PRIVATE_THINKING",finish="length"))) {router,requests ->
            val result=router.completeOnce(config,"Summarize","Synthetic input",false,"compaction")
            assertTrue(result.isFailure);assertNull(result.getOrNull());assertEquals(2,requests.size)
        }
    }
}
