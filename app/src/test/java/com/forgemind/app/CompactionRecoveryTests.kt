package com.forgemind.app

import com.forgemind.app.agent.AgentEngine
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.model.*
import com.forgemind.app.llm.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class CompactionRecoveryTests {
    private fun message(id: String, index: Int, role: String, text: String) = ChatMessageEntity(id,"chat",index,role,content=text)
    @Test fun `two large messages can trigger auto compaction without waiting for eight`() {
        val compactor=ContextCompactor(LlmRouter())
        assertTrue(compactor.shouldAutoCompact(8000,8192,78,2))
        assertFalse(compactor.shouldAutoCompact(100,8192,78,2))
        assertFalse(compactor.shouldAutoCompact(8000,8192,78,0))
    }
    @Test fun `keep tail cannot make explicit compaction of a short long-text chat a no-op`() {
        val messages=listOf(message("q",0,"USER","Question"),message("a",1,"ASSISTANT","X".repeat(30000)))
        assertEquals(0,AgentEngine.safeCompactionSplitIndex(messages,6))
        assertEquals(2,AgentEngine.usableCompactionSplitIndex(messages,6))
        assertEquals(0,AgentEngine.usableCompactionSplitIndex(emptyList(),6))
    }
    @Test fun `large memory from prior model is repacked including its end`() = runBlocking {
        val inputs=mutableListOf<String>()
        val compactor=ContextCompactor(LlmRouter()) { _,_,input -> inputs+=input;Result.success("Preserved summary") }
        val old="MEMORY_START"+"А".repeat(24000)+"MEMORY_END"
        val result=compactor.compactMessages(ProviderConfig("custom_test",contextWindow=8192),old,
            listOf(message("q",1,"USER","TRANSCRIPT_END")))
        assertTrue(result.usedLlm && inputs.size>1)
        assertTrue(inputs.joinToString().contains("MEMORY_END"))
        assertTrue(inputs.joinToString().contains("TRANSCRIPT_END"))
    }
    @Test fun `upstream 502 is retried on a later step after cooldown rather than disabling the run`() {
        val gate=AutoCompactionGate();val error=AuxiliaryCompletionException("upstream invalid response",502,false)
        assertTrue(gate.canAttempt("ernie",0))
        gate.failed("ernie",0,error)
        assertFalse(gate.canAttempt("ernie",29999))
        assertTrue(gate.canAttempt("ernie",30000))
        gate.success("ernie")
        assertTrue(gate.canAttempt("ernie",30001))
    }
    @Test fun `retry cycles stay bounded and a new configured model can be tried immediately`() {
        val gate=AutoCompactionGate();val error=AuxiliaryCompletionException("502",502,false)
        for (i in 0..2) { assertTrue(gate.canAttempt("a",i*100000L));gate.failed("a",i*100000L,error) }
        assertFalse(gate.canAttempt("a",9999999))
        assertTrue(gate.canAttempt("b",1))
    }
    @Test fun `authentication and malformed request errors do not cause retry storms`() {
        val gate=AutoCompactionGate()
        gate.failed("a",0,AuxiliaryCompletionException("401",401,false))
        assertFalse(gate.canAttempt("a",999999))
        assertFalse(AutoCompactionGate.transient(IllegalStateException("summary did not reduce")))
        assertTrue(AutoCompactionGate.transient(IllegalStateException("compaction failed",AuxiliaryCompletionException("502",502,false))))
    }
    @Test fun `real HTTP client auxiliary path retains 502 code after its existing retries`() = runBlocking {
        MockWebServer().use { server ->
            repeat(3) { server.enqueue(MockResponse().setResponseCode(502).setBody("""{"error":{"code":502,"message":"upstream returned an invalid response"}}""")) }
            val config=ProviderConfig("custom_ernie",baseUrl=server.url("/").toString(),modelId="baidu/ernie-5.5-flash-preview",
                authMode=ProviderAuthMode.NONE,wireProtocolOverride=WireProtocol.OPENAI_COMPAT)
            val failure=LlmRouter().completeOnce(config,"Summarize","A transcript",allowPartial=false).exceptionOrNull()
            assertTrue(failure is AuxiliaryCompletionException)
            assertEquals(502,(failure as AuxiliaryCompletionException).httpCode)
            assertTrue(AutoCompactionGate.transient(failure))
            assertEquals(3,server.requestCount)
        }
    }
    @Test fun `embedded SSE 502 retains its status and retries are bounded`() = runBlocking {
        MockWebServer().use { server ->
            repeat(3) { server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"error\":{\"code\":502,\"message\":\"upstream returned an invalid response\"}}\n\n")) }
            val config=ProviderConfig("custom_ernie",baseUrl=server.url("/").toString(),modelId="baidu/ernie-5.5-flash-preview",
                authMode=ProviderAuthMode.NONE,wireProtocolOverride=WireProtocol.OPENAI_COMPAT)
            val failure=LlmRouter().completeOnce(config,"Summarize","A transcript",allowPartial=false).exceptionOrNull()
            assertTrue(failure is AuxiliaryCompletionException)
            assertEquals(502,(failure as AuxiliaryCompletionException).httpCode)
            assertTrue(AutoCompactionGate.transient(failure))
            assertEquals(3,server.requestCount)
        }
    }
    @Test fun `provider failure cannot turn a partial summary into a saved success`() = runBlocking {
        val original=message("q",0,"USER","ORIGINAL".repeat(5000))
        var calls=0
        val compactor=ContextCompactor(LlmRouter()) { _,_,_ ->
            if (++calls==1) Result.success("partial memory") else Result.failure(AuxiliaryCompletionException("502",502,false))
        }
        val result=runCatching { compactor.compactMessages(ProviderConfig("custom_test",contextWindow=8192),"old memory",listOf(original)) }
        assertTrue(result.isFailure)
        assertEquals("ORIGINAL".repeat(5000),original.content)
        assertTrue(AutoCompactionGate.transient(result.exceptionOrNull()!!))
    }
}
