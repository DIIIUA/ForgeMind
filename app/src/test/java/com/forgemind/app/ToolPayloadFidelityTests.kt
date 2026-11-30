package com.forgemind.app

import com.forgemind.app.agent.*
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.model.*
import com.forgemind.app.llm.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class ToolPayloadFidelityTests {
    @Test fun nonemptyWhitespaceOutputIsCanonicalData() {
        for (raw in listOf(" ", "\t", "\r\n", " \u2003\n")) {
            assertEquals(raw, ToolResultFormatter.forHistory("read", ToolRunOutput(raw)))
            assertTrue(ToolResultFormatter.forModel("read", ToolRunOutput(raw)).contains("вывода нет"))
        }
    }
    @Test fun trulyEmptySuccessStillHasAnAcknowledgement() {
        assertTrue(ToolResultFormatter.forHistory("read", ToolRunOutput("")).contains("вывода нет"))
        assertTrue(ToolResultFormatter.forHistory("read", ToolRunOutput("", isError=true)).contains(ToolResultFormatter.FIX_MARKER))
    }
    @Test fun whitespaceErrorKeepsOriginalPrefixBeforeItsFixHint() {
        val raw=" \t\r\n"
        val stored=ToolResultFormatter.forHistory("read", ToolRunOutput(raw,isError=true))
        assertTrue(stored.startsWith(raw))
        assertTrue(stored.contains(ToolResultFormatter.FIX_MARKER))
    }
    @Test fun nativeTextFallbackAndProtocolDowngradeRetainOriginalPayload() {
        for (raw in listOf(" \t\r\n", "  BEGIN🚀\n"+"x".repeat(20000)+"\r\nEND  \n")) {
            for (fallback in listOf(false,true)) {
                val call=ToolCallInfo("call","read","{}",viaTextFallback=fallback)
                val history=listOf(ChatMessageEntity("u","s",0,"USER","Read"),
                    ChatMessageEntity("a","s",1,"ASSISTANT",toolCallsJson=LlmHttpFactory.json.encodeToString(listOf(call))),
                    ChatMessageEntity("t","s",2,"TOOL",content=raw,toolCallId="call",toolName="read"))
                val wire=AgentEngine.buildWireHistory("system","",history)
                if(!fallback) assertEquals(raw,wire.single { it.role==LlmRole.TOOL }.content)
                else assertTrue(wire.last().content.endsWith(raw))
                val text=LlmHttpFactory.downgradeWireMessagesForTextTools(wire,emptyList())
                assertTrue(text.last().content.endsWith(raw))
                assertEquals(raw,history.last().content)
            }
        }
    }
}
