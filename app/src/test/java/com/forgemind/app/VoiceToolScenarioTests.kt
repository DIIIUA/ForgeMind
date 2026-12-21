package com.forgemind.app

import com.forgemind.app.llm.LlmToolSpec
import com.forgemind.app.voice.realtime.VoiceToolGuide
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class VoiceToolScenarioTests {
    private fun spec(name: String) = LlmToolSpec(name, "", Json.parseToJsonElement("""{"type":"object","properties":{}}""").jsonObject)

    @Test fun `basic recipes are bounded and distinguish delivery scope and file publication`() {
        val names = listOf("check_environment_status", "send_file_to_chat", "file_write", "file_read", "list_files", "search_files", "chat_manage", "mcp_list_servers")
        val guide = VoiceToolGuide.build(names.map(::spec), true, true, 12000)
        assertTrue(guide.isNotBlank())
        assertTrue(guide.length <= 12000)
        assertTrue(guide.contains("queued_next_step"))
        assertTrue(guide.contains("not delivered or interrupted"))
        assertTrue(guide.contains("Reading field=content alone never proves"))
        assertTrue(guide.contains("not automatically relative to an internal project"))
        assertTrue(guide.contains("SEND AN EXISTING FILE"))
        assertTrue(guide.contains("target_env:its actual environment"))
        assertTrue(guide.contains("NEW TASK CHAT"))
        assertTrue(guide.contains("examples never grant permission"))
        assertTrue(guide.contains("tools.send_file_to_chat("))
    }

    @Test fun `tight context budgets never overflow or cut a recipe`() {
        val specs = listOf(spec("send_file_to_chat"), spec("check_environment_status"), spec("chat_manage"))
        for (codeMode in listOf(false, true)) for (budget in 1200..12000 step 37) {
            val guide = VoiceToolGuide.build(specs, true, codeMode, budget)
            assertTrue("budget=$budget codeMode=$codeMode actual=${guide.length}", guide.length <= budget)
            assertTrue(guide.isEmpty() || guide.endsWith("\n"))
        }
    }

    @Test fun `recipes never advertise registry dependent actions that are missing`() {
        val guide = VoiceToolGuide.build(emptyList(), true, false, 12000)
        assertTrue(guide.isNotBlank())
        assertFalse(guide.contains("SEND AN EXISTING FILE"))
        assertFalse(guide.contains("FIND A FILE"))
        assertFalse(guide.contains("WRITE/VERIFY"))
        assertFalse(guide.contains("NEW TASK CHAT"))
        assertFalse(guide.contains("MCP: list servers"))
        assertTrue(guide.contains("chat_read_session")) // Existing native Live read wrapper.
        assertEquals("", VoiceToolGuide.build(listOf(spec("file_write")), false, true, 12000))
    }
}
