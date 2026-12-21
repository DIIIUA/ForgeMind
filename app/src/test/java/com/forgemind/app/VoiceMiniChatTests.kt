package com.forgemind.app

import com.forgemind.app.agent.ChatHistoryReadPolicy
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.model.*
import com.forgemind.app.voice.realtime.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class VoiceMiniChatTests {
    @get:Rule val temp = TemporaryFolder()
    private fun plainFile(file: File) = object : VoiceTranscriptJournalFile {
        override fun read() = file.readBytes()
        override fun write(data: ByteArray) { file.parentFile?.mkdirs(); file.writeBytes(data) }
        override fun delete() { file.delete() }
    }
    private fun store(root: File = temp.newFolder()) = VoiceConversationStore(root, ::plainFile)
    private fun record(id: String = "call1", chat: String = "chat-a") = VoiceConversationRecord(id, chat, "provider", "voice-model", 100)
    private fun message(id: String = "voice-m1", role: String = "USER", text: String = "Words", time: Long = 101) =
        ChatMessageEntity(id, "chat-a", 0, role, text, createdAt = time, isStreaming = false)

    @Test fun `completed utterances stay private until the entire voice session closes`() {
        val s = store(); val r = record(); s.begin(r)
        s.put(r.id, message())
        s.put(r.id, message("voice-m2", "ASSISTANT", "Reply", 102))
        assertTrue(s.pending().isEmpty()) // Main agent idle, turn ended, or pause cannot publish anything.
        s.recoverInterrupted(r.id)
        assertTrue(s.pending().isEmpty())
        s.close(r.id, "stopped", 200)
        val imported = s.importMessage(s.pending().single())!!
        assertEquals("ASSISTANT", imported.role)
        assertEquals("chat-a", imported.sessionId)
        assertTrue(imported.content.indexOf("Words") < imported.content.indexOf("Reply"))
        assertTrue(VoiceMessagePolicy.contextContent(imported).contains("Context only"))
        assertTrue(VoiceMessagePolicy.contextContent(imported).contains("not a new user request"))
    }
    @Test fun `a new visible chat cannot rebind or receive another conversation`() {
        val s = store(); s.begin(record()); s.begin(record("call2", "chat-b"))
        s.put("call1", message())
        assertThrows(IllegalArgumentException::class.java) { s.put("call2", message()) }
        s.close("call1", "stopped")
        assertEquals("chat-a", s.importMessage(s.pending().single())!!.sessionId)
        assertTrue(s.messages("call2").isEmpty())
    }
    @Test fun `process death recovers open calls but never closes the current live owner`() {
        val root = temp.newFolder(); val first = store(root)
        first.begin(record()); first.put("call1", message(text = "unfinished", role = "ASSISTANT").copy(isStreaming = true))
        val next = store(root); next.begin(record("new-call", "chat-b")); next.recoverInterrupted("new-call", 300)
        val recovered = next.pending().single()
        assertEquals("call1", recovered.id); assertEquals("interrupted", recovered.endReason)
        assertTrue(next.importMessage(recovered)!!.content.contains("unfinished"))
        assertEquals(1, next.pending().size)
    }
    @Test fun `a busy main chat or failed import leaves the closed journal retryable with the identical DB ID`() {
        val s = store(); s.begin(record()); s.put("call1", message()); s.close("call1", "stopped")
        val r = s.pending().single()
        val before = s.importMessage(r)!!
        assertEquals(before, s.importMessage(s.pending().single())) // Crash after DB commit, before journal ACK.
        s.imported(r)
        assertTrue(s.pending().isEmpty())
    }
    @Test fun `late updates cannot mutate an acknowledged closed transcript`() {
        val s = store(); s.begin(record()); s.put("call1", message()); s.close("call1", "stopped")
        assertThrows(IllegalStateException::class.java) { s.put("call1", message(text = "late")) }
        assertTrue(s.importMessage(s.pending().single())!!.content.contains("Words"))
    }
    @Test fun `empty connection checks produce no synthetic chat message`() {
        val s = store(); s.begin(record()); s.close("call1", "interrupted")
        val r = s.pending().single(); assertNull(s.importMessage(r)); s.imported(r)
        assertTrue(s.pending().isEmpty())
    }
    @Test fun `full Unicode transcripts survive restart and paginate without replacing originals`() {
        val root = temp.newFolder(); val s = store(root); s.begin(record())
        val original = "🙂 Длинная мысль\n".repeat(20000)
        s.put("call1", message(text = original)); s.close("call1", "stopped")
        val reopened = store(root); val archived = reopened.importMessage(reopened.pending().single())!!
        assertTrue(archived.content.contains(original))
        var offset = 0; val rebuilt = StringBuilder()
        do {
            val part = ChatHistoryReadPolicy.read(ChatSessionEntity("chat-a", "A"), listOf(archived), "chat-a",
                messageId = archived.id, offsetChar = offset, limitChars = 1001)
            rebuilt.append(part["messages"]!!.jsonArray.single().jsonObject["content"]!!.jsonPrimitive.content)
            val cursor = part["next_cursor"] as? JsonObject
            offset = cursor?.get("offset_char")?.jsonPrimitive?.int ?: -1
        } while (offset >= 0)
        assertEquals(archived.content, rebuilt.toString())
    }
    @Test fun `corrupt caption never produces an incomplete successful import`() {
        val root = temp.newFolder(); val s = store(root); s.begin(record()); s.put("call1", message()); s.close("call1", "stopped")
        File(root, "call1/messages/voice-m1.json").writeText("broken")
        assertThrows(Exception::class.java) { s.importMessage(s.pending().single()) }
        assertEquals(1, s.pending().size)
    }
    @Test fun `read capabilities reject other chats folders and global search`() {
        for (name in VoiceAgentEnvironment.readTools) {
            assertEquals("chat-a", VoiceAgentEnvironment.scopedArguments("chat-a", name, buildJsonObject {})["session_id"]!!.jsonPrimitive.content)
            for (args in listOf("""{"session_id":"chat-b"}""", """{"scope":"all"}""", """{"folder_id":"folder"}""")) {
                assertThrows(IllegalArgumentException::class.java) { VoiceAgentEnvironment.scopedArguments("chat-a", name, Json.parseToJsonElement(args).jsonObject) }
            }
        }
        assertThrows(IllegalArgumentException::class.java) { VoiceAgentEnvironment.scopedArguments("chat-a", "settings_set", buildJsonObject {}) }
    }
    @Test fun `quiet app notifications never generate a spoken response on any protocol`() {
        for (protocol in RealtimeVoiceProtocol.entries) {
            val events = RealtimeWire(RealtimeVoiceProfile(protocol = protocol)).context("quoted result reference", requestResponse = false)
            assertEquals(1, events.size)
            assertFalse(events.toString().contains("response.create"))
            if (protocol == RealtimeVoiceProtocol.GEMINI_LIVE) assertEquals(false, events.single()["clientContent"]!!.jsonObject["turnComplete"]!!.jsonPrimitive.boolean)
            else assertEquals("system", events.single()["item"]!!.jsonObject["role"]!!.jsonPrimitive.content)
        }
    }
    @Test fun `correlated tool outputs do not individually resume a parallel response`() {
        for (protocol in RealtimeVoiceProtocol.entries) {
            val output = RealtimeWire(RealtimeVoiceProfile(protocol = protocol)).toolResult("call-123", "chat_read_session", buildJsonObject { put("content", "read") }, requestResponse = false)
            assertEquals(1, output.size)
            assertFalse(output.toString().contains("response.create"))
            assertTrue(output.toString().contains("call-123"))
        }
    }
    @Test fun `malformed model function arguments return an error without breaking the voice socket`() {
        val event = RealtimeWire(RealtimeVoiceProfile()).decode("""{"type":"response.function_call_arguments.done","call_id":"bad","name":"chat_read_session","arguments":"{"}""").single() as VoiceEvent.Tool
        assertTrue(event.invalidArguments); assertEquals("bad", event.id)
    }
    @Test fun `cancelled and replayed calls cannot execute twice or acknowledge another call`() {
        val exchange = VoiceToolExchange()
        assertTrue(exchange.register("a")); assertTrue(exchange.register("b")); assertFalse(exchange.register("a"))
        assertTrue(exchange.complete("a")); assertTrue(exchange.hasPending); assertFalse(exchange.complete("a"))
        exchange.cancel(listOf("b")); assertFalse(exchange.hasPending)
        assertFalse(exchange.complete("b")); assertFalse(exchange.register("b"))
    }
    @Test fun `owner can disable tools on every provider and Azure preview retains its dialect`() {
        for (protocol in RealtimeVoiceProtocol.entries) {
            val setup = RealtimeWire(RealtimeVoiceProfile(protocol = protocol), toolsEnabled = false).setup("voice")
            assertFalse(setup.toString().contains("chat_agent_dispatch"))
        }
        val session = RealtimeWire(RealtimeVoiceProfile(protocol = RealtimeVoiceProtocol.AZURE_REALTIME,
            endpoint = "wss://azure.example/openai/realtime?api-version=2025-04-01-preview&deployment=test")).setup("voice")["session"]!!.jsonObject
        assertEquals("pcm16", session["input_audio_format"]!!.jsonPrimitive.content)
    }
    @Test fun `normal main model completion supplies a result reference without spoofing success or user input`() {
        val run = VoiceChatRun("chat-a", "run-1", "failed", "answer-1")
        assertEquals("failed", run.notification()["status"]!!.jsonPrimitive.content)
        assertEquals("answer-1", run.notification()["result_message_id"]!!.jsonPrimitive.content)
        assertFalse(run.notification().containsKey("task"))
    }
    @Test fun `parallel websocket tools resume once only after all outputs and response end`() = runBlocking {
        val server = MockWebServer(); val incoming = LinkedBlockingQueue<String>()
        val connection = CompletableDeferred<WebSocket>()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { connection.complete(webSocket) }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason) }
            override fun onMessage(webSocket: WebSocket, text: String) {
                incoming.add(text)
                if (text.contains("session.update")) webSocket.send("""{"type":"session.updated"}""")
            }
        })); server.start()
        val client = RealtimeVoiceClient(RealtimeWire(RealtimeVoiceProfile(endpoint = server.url("/realtime").toString(), auth = RealtimeVoiceAuth.NONE)), ProviderConfig("custom"), "voice")
        try {
            client.connect(); client.awaitReady(); incoming.poll(2, TimeUnit.SECONDS)
            val peer = withTimeout(2000) { connection.await() }
            peer.send("""{"type":"response.created"}""")
            for (id in listOf("a", "b")) peer.send("""{"type":"response.function_call_arguments.done","call_id":"$id","name":"chat_agent_status","arguments":"{}"}""")
            withTimeout(2000) { var calls = 0; while (calls < 2) if (client.events.receive() is VoiceEvent.Tool) calls++ }
            client.replyTool("b", "chat_agent_status", buildJsonObject { put("status", "idle") })
            assertEquals("function_call_output", Json.parseToJsonElement(incoming.poll(2, TimeUnit.SECONDS)).jsonObject["item"]!!.jsonObject["type"]!!.jsonPrimitive.content)
            assertNull(incoming.poll(100, TimeUnit.MILLISECONDS))
            peer.send("""{"type":"response.done","response":{"status":"completed","output":[]}}""")
            withTimeout(2000) { while (client.events.receive() !is VoiceEvent.TurnEnded) Unit }
            assertNull(incoming.poll(100, TimeUnit.MILLISECONDS))
            client.replyTool("a", "chat_agent_status", buildJsonObject { put("status", "idle") })
            assertTrue(incoming.poll(2, TimeUnit.SECONDS).contains("function_call_output"))
            assertEquals("response.create", Json.parseToJsonElement(incoming.poll(2, TimeUnit.SECONDS)).jsonObject["type"]!!.jsonPrimitive.content)
            client.replyTool("a", "chat_agent_status", buildJsonObject {})
            assertNull(incoming.poll(100, TimeUnit.MILLISECONDS))
        } finally { client.close(); server.shutdown() }
    }
}
