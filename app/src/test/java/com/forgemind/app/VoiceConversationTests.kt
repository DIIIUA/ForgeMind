package com.forgemind.app

import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.ui.components.AssistantTurnGrouping
import com.forgemind.app.voice.realtime.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VoiceConversationTests {
    @get:Rule val temp = TemporaryFolder()
    private fun buffer(): VoiceTranscriptBuffer {
        var id = 0
        return VoiceTranscriptBuffer("chat", "gemini", "gemini-4-live", now = { 10L }, newId = { "id${++id}" })
    }
    @Test fun `Gemini final text fragment is appended rather than replacing the earlier spoken words`() {
        val b = buffer()
        b.accept(VoiceEvent.Transcript("", false, "Первый абзац. ", false))
        val partial = b.accept(VoiceEvent.Transcript("", false, "Второй абзац.", true))!!
        assertTrue(partial.isStreaming)
        val end = b.endTurn()
        assertEquals("Первый абзац. Второй абзац.", b.complete(end.assistantIds).single().content)
    }
    @Test fun `OpenAI final snapshot does not duplicate earlier transcript deltas`() {
        val b = buffer()
        b.accept(VoiceEvent.Transcript("a1", false, "Hello ", false))
        b.accept(VoiceEvent.Transcript("a1", false, "Hello world", true, snapshot = true))
        assertEquals("Hello world", b.complete(b.endTurn().assistantIds).single().content)
    }
    @Test fun `provider done alone cannot publish assistant text before playout`() {
        val b = buffer()
        val caption = b.accept(VoiceEvent.Transcript("a1", false, "Complete text", true, snapshot = true))!!
        assertTrue(caption.isStreaming)
        val end = b.endTurn()
        assertEquals(listOf(caption.id), end.assistantIds)
        assertFalse(b.complete(end.assistantIds).single().isStreaming)
        assertTrue(b.complete(end.assistantIds).isEmpty())
    }
    @Test fun `human audio stays USER and can be sealed before delegation`() {
        val b = buffer()
        val first = b.accept(VoiceEvent.Transcript("", true, "Сделай задачу", false))!!
        val ready = b.finishUsers().single()
        assertEquals("USER", ready.role)
        assertEquals(first.id, ready.id)
        assertFalse(ready.isStreaming)
        val late = b.accept(VoiceEvent.Transcript("", true, " сегодня", false))!!
        assertEquals(ready.id, late.id)
        assertEquals("Сделай задачу сегодня", late.content)
        assertFalse(late.isStreaming)
    }
    @Test fun `voice output and user input never share a caption even when provider IDs match`() {
        val b = buffer()
        val user = b.accept(VoiceEvent.Transcript("same", true, "Question", true, snapshot = true))!!
        val assistant = b.accept(VoiceEvent.Transcript("same", false, "Answer", true, snapshot = true))!!
        assertNotEquals(user.id, assistant.id)
        assertEquals("USER", user.role)
        assertEquals("ASSISTANT", assistant.role)
        assertEquals("gemini-4-live", assistant.modelId)
        assertTrue(user.createdAt < assistant.createdAt)
    }
    @Test fun `anonymous Gemini turns keep independent messages and complete text`() {
        val b = buffer()
        b.accept(VoiceEvent.Transcript("", false, "First", false))
        val first = b.complete(b.endTurn().assistantIds).single()
        b.accept(VoiceEvent.Transcript("", false, "Second", false))
        val second = b.complete(b.endTurn().assistantIds).single()
        assertNotEquals(first.id, second.id)
        assertEquals("First", first.content)
        assertEquals("Second", second.content)
        assertTrue(b.finishAll().isEmpty())
    }
    @Test fun `call closure preserves unfinished output and an empty call creates no messages`() {
        val b = buffer()
        assertTrue(b.finishAll().isEmpty())
        b.accept(VoiceEvent.Transcript("", false, "unfinished", false))
        val saved = b.finishAll().single()
        assertFalse(saved.isStreaming)
        assertEquals("unfinished", saved.content)
    }
    @Test fun `long unicode transcription is not trimmed or limited to the preview size`() {
        val b = buffer()
        val part = "🙂 Абзац без потерь.\n".repeat(25_000)
        b.accept(VoiceEvent.Transcript("", false, part, false))
        b.accept(VoiceEvent.Transcript("", false, part, false))
        assertEquals(part + part, b.complete(b.endTurn().assistantIds).single().content)
    }
    @Test fun `empty final provider snapshot does not erase previously received text`() {
        val b = buffer()
        b.accept(VoiceEvent.Transcript("a1", false, "Keep me", false))
        b.accept(VoiceEvent.Transcript("a1", false, "", true, snapshot = true))
        assertEquals("Keep me", b.complete(b.endTurn().assistantIds).single().content)
    }
    @Test fun `voice handoff is owned by voice model on the assistant side in the same chat`() {
        val source = VoiceParticipant("owner", "chat", "gemini", "gemini-3.8-live")
        val task = VoiceMessagePolicy.delegation(source, "run1", "Read the file")
        assertEquals("ASSISTANT", task.role)
        assertEquals("chat", task.sessionId)
        assertEquals("gemini-3.8-live", task.modelId)
        assertTrue(VoiceMessagePolicy.isDelegation(task))
        assertTrue(VoiceMessagePolicy.contextContent(task).contains("task_handoff"))
    }
    @Test fun `normal chat and genuine USER transcripts receive no assistant origin injection`() {
        val ordinary = ChatMessageEntity("normal", "chat", 0, "ASSISTANT", "answer")
        val user = ordinary.copy(id = "voice-user", role = "USER", content = "my words")
        assertEquals("answer", VoiceMessagePolicy.contextContent(ordinary))
        assertEquals("my words", VoiceMessagePolicy.contextContent(user))
    }
    @Test fun `main request context identifies active or paused voice without claiming user speech`() {
        val active = VoiceParticipant("owner", "chat", "provider", "voice-model")
        assertTrue(active.prompt().contains("voice is active"))
        assertTrue(active.copy(paused = true).prompt().contains("voice is paused"))
        assertTrue(active.prompt().contains("separate voice participant"))
        assertTrue(active.prompt().contains("normal instructions and permissions"))
    }
    @Test fun `voice transcripts are never merged with primary assistant output`() {
        val main = ChatMessageEntity("main", "chat", 0, "ASSISTANT", "main", providerId = "same", modelId = "same")
        val voice = main.copy(id = "voice-caption", content = "voice")
        assertEquals(2, AssistantTurnGrouping.group(listOf(main, voice)).size)
        assertEquals(2, AssistantTurnGrouping.group(listOf(voice, main)).size)
    }
    @Test fun `different primary models keep their attribution while tool steps from one model still group`() {
        val a = ChatMessageEntity("a", "chat", 0, "ASSISTANT", "first", providerId = "p", modelId = "one")
        assertEquals(2, AssistantTurnGrouping.group(listOf(a, a.copy(id = "b", modelId = "two"))).size)
        assertEquals(1, AssistantTurnGrouping.group(listOf(a, a.copy(id = "c", content = "next"))).size)
    }
    private fun journal(): VoiceTranscriptJournal = VoiceTranscriptJournal(temp.newFolder()) { file ->
        object : VoiceTranscriptJournalFile {
            override fun read() = file.readBytes()
            override fun write(data: ByteArray) { file.parentFile.mkdirs(); file.writeBytes(data) }
            override fun delete() { file.delete() }
        }
    }
    @Test fun `late transcription update survives acknowledgment of an older imported snapshot`() {
        val journal = journal()
        val first = ChatMessageEntity("voice-ack", "chat", 0, "ASSISTANT", "First", isStreaming = false)
        journal.put(first)
        val importedSnapshot = journal.pending().single()
        val late = first.copy(content = "First and last sentence")
        journal.put(late)
        journal.imported(importedSnapshot)
        assertEquals(late, journal.pending().single())
        journal.imported(late)
        assertTrue(journal.pending().isEmpty())
    }
    @Test fun `durable journal retains roles model and full text across a new reader`() {
        val folder = temp.newFolder()
        fun open() = VoiceTranscriptJournal(folder) { file -> object : VoiceTranscriptJournalFile {
            override fun read() = file.readBytes()
            override fun write(data: ByteArray) { file.writeBytes(data) }
            override fun delete() { file.delete() }
        } }
        val message = ChatMessageEntity("voice-durable", "chat", 0, "ASSISTANT", "Complete ".repeat(15_000), providerId = "p", modelId = "voice")
        open().put(message)
        assertEquals(message, open().pending().single())
    }
    @Test fun `OpenAI internal completion notification is not a synthetic user message`() {
        val events = RealtimeWire(com.forgemind.app.data.model.RealtimeVoiceProfile()).context("app result")
        assertEquals("system", events.first()["item"]!!.let { kotlinx.serialization.json.Json.parseToJsonElement(it.toString()) }.let {
            (it as kotlinx.serialization.json.JsonObject)["role"].toString().trim('"')
        })
    }
}
