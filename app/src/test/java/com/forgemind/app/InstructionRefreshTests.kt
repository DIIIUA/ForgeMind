package com.forgemind.app

import com.forgemind.app.agent.*
import com.forgemind.app.data.model.RealtimeVoiceProfile
import com.forgemind.app.data.model.RealtimeVoiceProtocol
import com.forgemind.app.voice.realtime.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class InstructionRefreshTests {
    @Test fun `new owner instructions replace the old editable section while preserving application rules`() {
        val before = EditableInstructionLayers("model", "old global", "profile", "old chat").compose("application")
        val after = EditableInstructionLayers("model", "new global", "profile", "new chat").compose("application")
        assertTrue(after.contains("application")); assertTrue(after.contains("new global")); assertTrue(after.contains("new chat"))
        assertFalse(after.contains("old global")); assertFalse(after.contains("old chat"))
        assertNotEquals(InstructionSnapshot("chat", before).revision, InstructionSnapshot("chat", after).revision)
    }
    @Test fun `clearing instructions really removes their old text rather than keeping an earlier snapshot`() {
        val old = EditableInstructionLayers("provider words", "global words", "profile words", "chat words")
        val cleared = old.copy(global = "", chat = "").compose("application")
        assertFalse(cleared.contains("global words")); assertFalse(cleared.contains("chat words"))
        assertTrue(cleared.contains("provider words")); assertTrue(cleared.contains("profile words"))
    }
    @Test fun `all Unicode instruction pages reassemble exactly without mixing revisions`() {
        val text = "🙂 Полная инструкция\n".repeat(10000)
        val snapshot = InstructionSnapshot("origin-chat", text)
        var args = buildJsonObject { put("limit_chars", 1003) }
        val result = StringBuilder()
        do {
            val page = snapshot.read(args); result.append(page["content"]!!.jsonPrimitive.content)
            assertTrue(page["content"]!!.jsonPrimitive.content.length <= 1003)
            val cursor = page["next_cursor"] as? JsonObject
            args = cursor ?: buildJsonObject {}
        } while (cursor != null)
        assertEquals(text, result.toString())
    }
    @Test fun `pagination detects an instruction edit before returning a stale mixed page`() {
        val first = InstructionSnapshot("chat", "before".repeat(100))
        val cursor = first.read(buildJsonObject { put("limit_chars", 30) })["next_cursor"]!!.jsonObject
        val changed = InstructionSnapshot("chat", "after".repeat(100)).read(cursor)
        assertEquals("revision_changed", changed["status"]!!.jsonPrimitive.content)
        assertNull(changed["content"])
    }
    @Test fun `OpenAI Azure legacy and Grok update only instructions without resetting tools audio or model`() {
        for (protocol in RealtimeVoiceProtocol.entries.filter { it != RealtimeVoiceProtocol.GEMINI_LIVE }) {
            val event = RealtimeWire(RealtimeVoiceProfile(protocol = protocol)).instructionUpdate("new instruction")!!
            assertEquals("session.update", event["type"]!!.jsonPrimitive.content)
            assertEquals("new instruction", event["session"]!!.jsonObject["instructions"]!!.jsonPrimitive.content)
            for (forbidden in listOf("tools", "voice", "audio", "model", "turn_detection")) assertNull(event["session"]!!.jsonObject[forbidden])
            assertFalse(event.toString().contains("response.create"))
        }
    }
    @Test fun `Gemini 4 uses contextUpdate whereas legacy models require an explicit compatibility path`() {
        val wire = RealtimeWire(RealtimeVoiceProfile(protocol = RealtimeVoiceProtocol.GEMINI_LIVE, model = "gemini-4-live"))
        val update = wire.instructionUpdate("fresh")!!["contextUpdate"]!!.jsonObject
        assertEquals("fresh", update["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content)
        assertNull(update["tools"])
        assertNull(RealtimeWire(wire.profile.copy(model = "gemini-3.8-live")).instructionUpdate("fresh"))
    }
    @Test fun `rereading instructions is a scoped read capability in both tool runtimes`() {
        assertTrue("chat_read_instructions" in VoiceAgentEnvironment.readTools)
        assertEquals(setOf(ToolPermissionGroup.READ, ToolPermissionGroup.CHAT), ToolPermissionPolicy.groups("chat_read_instructions"))
        assertThrows(IllegalArgumentException::class.java) { VoiceAgentEnvironment.scopedArguments("chat-a", "chat_read_instructions",
            buildJsonObject { put("session_id", "chat-b") }) }
    }
}
