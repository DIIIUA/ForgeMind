package com.forgemind.app

import com.forgemind.app.agent.*
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.model.LlmRole
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class GenerationRecoveryTests {
    @Test fun `reasoning counts as received progress but empty error does not`() {
        assertTrue(GenerationRecoveryPolicy.hasProgress("","reasoning"))
        assertTrue(GenerationRecoveryPolicy.hasProgress("partial answer",""))
        assertFalse(GenerationRecoveryPolicy.hasProgress(" ","\n"))
    }
    @Test fun `ready tool calls prevent blind request retries`() {
        assertTrue(GenerationRecoveryPolicy.mayRetry(0))
        assertFalse(GenerationRecoveryPolicy.mayRetry(1))
    }
    @Test fun `read pointer is valid JSON even for imported quoted identifiers`() {
        val message=ChatMessageEntity("m\"\\","chat\n\"",0,"ASSISTANT",thinking="private thought")
        val pointer=Json.parseToJsonElement(GenerationRecoveryPolicy.readReference(message,"thinking")).jsonObject
        assertEquals(message.id,pointer.getValue("message_id").jsonPrimitive.content)
        assertEquals(message.sessionId,pointer.getValue("session_id").jsonPrimitive.content)
        assertEquals("thinking",pointer.getValue("field").jsonPrimitive.content)
    }
    @Test fun `continuation declares a new request and does not embed private reasoning`() {
        val message=ChatMessageEntity("m","chat",0,"ASSISTANT","partial",thinking="SECRET_REASONING")
        val prompt=GenerationRecoveryPolicy.continuation(message,true,"user followup")
        assertTrue(prompt.contains("новый запрос"));assertTrue(prompt.contains("user followup"))
        assertTrue(prompt.contains("chat_read_session"));assertFalse(prompt.contains("SECRET_REASONING"))
        assertTrue(prompt.contains("Не воспроизводи прошлые действия"))
    }
    @Test fun `failed attempt preserves a turn boundary without leaking raw provider error`() {
        val messages=listOf(ChatMessageEntity("u1","chat",0,"USER","first"),
            ChatMessageEntity("a1","chat",1,"ASSISTANT","HTTP SECRET_KEY=abc",thinking="PRIVATE_THOUGHT",isError=true),
            ChatMessageEntity("u2","chat",2,"USER","second"))
        val wire=AgentEngine.buildWireHistory("sys","",messages)
        val assistant=wire.single { it.role==LlmRole.ASSISTANT }.content
        assertTrue(assistant.contains("message_id"));assertTrue(assistant.contains("a1"))
        assertFalse(assistant.contains("SECRET_KEY"));assertFalse(assistant.contains("PRIVATE_THOUGHT"))
        assertEquals(listOf("first","second"),wire.filter { it.role==LlmRole.USER }.map { it.content })
        assertEquals("PRIVATE_THOUGHT",messages[1].thinking)
    }
    @Test fun `native tool results keep the complete original beyond the old hidden cutoff`() {
        val longResult="x".repeat(15000)+"TAIL_KEPT"
        val messages=listOf(ChatMessageEntity("u","chat",0,"USER","read"),
            ChatMessageEntity("a","chat",1,"ASSISTANT",toolCallsJson="""[{"id":"t","name":"read_file","argumentsJson":"{}"}]"""),
            ChatMessageEntity("r","chat",2,"TOOL",longResult,toolCallId="t",toolName="read_file"))
        val wire=AgentEngine.buildWireHistory("sys","",messages)
        assertEquals(longResult,wire.single { it.role==LlmRole.TOOL }.content)
    }
}
