package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.voice.*
import com.forgemind.app.voice.realtime.*
import com.forgemind.app.ui.components.InstructionFileText
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class RealtimeVoiceTests {
    @Test fun `Gemini startup history echoes are internal while human speech remains a human turn`() {
        val wire=RealtimeWire(RealtimeVoiceProfile(protocol=RealtimeVoiceProtocol.GEMINI_LIVE))
        val history="[FORGEMIND_CHAT_CONTEXT: quoted history]\n[role=ASSISTANT] Saved answer."
        wire.initialHistory(history)
        fun caption(text:String,final:Boolean)=wire.decode(buildJsonObject {
            put("serverContent",buildJsonObject {put("inputTranscription",buildJsonObject {
                put("text",text);put("finished",final)
            })})
        }.toString()).filterIsInstance<VoiceEvent.Transcript>()
        assertTrue(caption(history.take(25),false).isEmpty())
        assertTrue(caption(history.drop(25),true).isEmpty())
        val human=caption("Saved answer. I want to discuss it.",true).single()
        assertTrue(human.user);assertEquals("Saved answer. I want to discuss it.",human.text)
    }

    @Test fun `Gemini object and JSON string arguments keep the same tool payload`() {
        val wire=RealtimeWire(RealtimeVoiceProfile(protocol=RealtimeVoiceProtocol.GEMINI_LIVE))
        val arguments=buildJsonObject {put("name","file_write");put("arguments_json","{\"path\":\"sample.txt\",\"content\":\"sample\"}")}
        for(raw in listOf(arguments,JsonPrimitive(arguments.toString()))) {
            val event=wire.decode(buildJsonObject {put("toolCall",buildJsonObject {
                put("functionCalls",buildJsonArray {add(buildJsonObject {put("id","a");put("name","app_tool_start");put("args",raw)})})
            })}.toString()).filterIsInstance<VoiceEvent.Tool>().single()
            assertEquals(arguments,event.arguments);assertFalse(event.invalidArguments)
        }
    }
    @Test fun `Gemini malformed arguments are not silently converted into a valid empty call`() {
        val wire=RealtimeWire(RealtimeVoiceProfile(protocol=RealtimeVoiceProtocol.GEMINI_LIVE))
        for(raw in listOf<JsonElement>(JsonPrimitive("{"),JsonPrimitive(12),JsonArray(emptyList()),JsonNull)) {
            val text=buildJsonObject {put("toolCall",buildJsonObject {put("functionCalls",buildJsonArray {
                add(buildJsonObject {put("id","bad");put("name","app_tool_start");put("args",raw)})
            })})}.toString()
            assertTrue(wire.decode(text).filterIsInstance<VoiceEvent.Tool>().single().invalidArguments)
        }
        val valid=wire.decode("""{"toolCall":{"functionCalls":[{"id":"empty","name":"chat_agent_status","args":{}}]}}""")
            .filterIsInstance<VoiceEvent.Tool>().single()
        assertFalse(valid.invalidArguments)
    }
    @Test fun `Spark context uses its live counter without borrowing another chat or an old estimate`() {
        val live=RealtimeCallState(active=true,sessionId="spark",contextTokens=19000,contextEstimated=false)
        assertEquals(19000,VoiceContextPolicy.displayedTokens("spark",128000,live))
        assertEquals(0,VoiceContextPolicy.displayedTokens("spark",128000,live.copy(contextTokens=0)))
        assertEquals(7000,VoiceContextPolicy.displayedTokens("other",7000,live))
        assertEquals(19000,VoiceContextPolicy.displayedTokens("spark",8000,live.copy(active=false)))
    }

    @Test fun `legacy function name can arrive in completed item rather than argument event`() {
        val wire = RealtimeWire(RealtimeVoiceProfile(protocol = RealtimeVoiceProtocol.OPENAI_LEGACY))
        assertTrue(wire.decode("""{"type":"response.function_call_arguments.done","call_id":"legacy1","arguments":"{}"}""").isEmpty())
        val completed = wire.decode("""{"type":"response.done","response":{"status":"completed","output":[{"type":"function_call","status":"completed","call_id":"legacy1","name":"chat_agent_status","arguments":"{}"}]}}""")
        assertEquals("chat_agent_status", (completed.first() as VoiceEvent.Tool).name)
        assertEquals(VoiceEvent.TurnEnded, completed.last())
        assertTrue(wire.decode("""{"type":"response.output_item.done","item":{"type":"function_call","status":"incomplete","call_id":"unfinished","name":"chat_agent_dispatch","arguments":"{"}}""").isEmpty())
    }
    @Test fun `old notification cannot stop the replacement voice owner`() {
        val capture = VoiceCaptureCoordinator()
        var stops = 0
        assertTrue(capture.claimHandsFree("old", stop = { stops++ }) {})
        capture.releaseHandsFree("old")
        assertTrue(capture.claimHandsFree("new", stop = { stops += 10 }) {})
        capture.stopHandsFree("old"); assertEquals(0, stops)
        capture.stopHandsFree("new"); assertEquals(10, stops)
        capture.resetBusy(); assertTrue(capture.captureBusy.get())
    }
    @Test fun `ephemeral Google tokens use constrained endpoint and Vertex model names stay intact`() {
        val profile = VoiceSettings().realtimeGemini.copy(auth = RealtimeVoiceAuth.GOOGLE_EPHEMERAL)
        assertTrue(RealtimeWire(profile).request("unit-ephemeral").url.encodedPath.endsWith("BidiGenerateContentConstrained"))
        val vertex = profile.copy(model = "projects/test/locations/global/publishers/google/models/voice")
        assertEquals(vertex.model, RealtimeWire(vertex).setup("voice")["setup"]!!.jsonObject["model"]!!.jsonPrimitive.content)
    }
    @Test fun `audio truncation is sent only to protocols that support it`() {
        val openAi = RealtimeWire(RealtimeVoiceProfile()).truncate("item1", 0, 320).single()
        assertEquals(320, openAi["audio_end_ms"]!!.jsonPrimitive.int)
        assertTrue(RealtimeWire(VoiceSettings().realtimeGrok).truncate("item1", 0, 320).isEmpty())
        assertTrue(RealtimeWire(VoiceSettings().realtimeGemini).truncate("item1", 0, 320).isEmpty())
    }
    @Test fun `all four voice profiles retain independent settings without credentials`() {
        val settings = VoiceSettings().copy(realtimeProvider = RealtimeVoiceProvider.CUSTOM)
            .withRealtimeProfile(RealtimeVoiceProfile(model = "local-voice", endpoint = "ws://localhost:8080/realtime"))
        val decoded = Json.decodeFromString<VoiceSettings>(Json.encodeToString(settings))
        assertEquals("local-voice", decoded.realtimeProfile().model)
        assertEquals("gpt-realtime-2.1-mini", decoded.realtimeOpenAi.model)
        assertEquals(RealtimeVoiceProtocol.GEMINI_LIVE, decoded.realtimeGemini.protocol)
        assertEquals(RealtimeVoiceProtocol.GROK_VOICE, decoded.realtimeGrok.protocol)
        assertFalse(Json.encodeToString(decoded.realtimeCustom).contains("apiKey"))
    }
    @Test fun `Google query credentials never enter the stored profile`() {
        val profile = VoiceSettings().realtimeGemini
        val request = RealtimeWire(profile).request("unit-voice-key")
        assertEquals("unit-voice-key", request.url.queryParameter("key"))
        assertFalse(Json.encodeToString(profile).contains("unit-voice-key"))
        assertEquals(16000, RealtimeWire(profile).inputRate)
    }
    @Test fun `credentials in endpoint userinfo and query are rejected`() {
        for (url in listOf("wss://user:password@example.com/realtime", "wss://example.com/realtime?key=secret", "wss://example.com/realtime?access_token=secret")) {
            assertThrows(IllegalArgumentException::class.java) { RealtimeVoiceProfile(endpoint = url).validateAddress() }
            assertThrows(IllegalArgumentException::class.java) { RealtimeWire(RealtimeVoiceProfile(endpoint = url)).request("test") }
        }
    }
    @Test fun `custom auth and Azure deployment query preserve explicit settings`() {
        val wire = RealtimeWire(RealtimeVoiceProfile(protocol = RealtimeVoiceProtocol.AZURE_REALTIME,
            endpoint = "wss://resource.example/openai/realtime?api-version=2025-04-01-preview&deployment=voice",
            auth = RealtimeVoiceAuth.API_KEY_HEADER))
        val request = wire.request("test-key")
        assertEquals("test-key", request.header("api-key"))
        assertEquals("voice", request.url.queryParameter("deployment"))
        assertEquals("2025-04-01-preview", request.url.queryParameter("api-version"))
        assertNull(request.header("OpenAI-Beta"))
    }
    @Test fun `GA legacy and Grok use their own audio schemas`() {
        fun session(protocol: RealtimeVoiceProtocol) = RealtimeWire(RealtimeVoiceProfile(protocol = protocol)).setup("voice")["session"]!!.jsonObject
        val ga = session(RealtimeVoiceProtocol.OPENAI_REALTIME)
        assertEquals("audio/pcm", ga["audio"]!!.jsonObject["input"]!!.jsonObject["format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertNull(ga["input_audio_format"])
        assertEquals("pcm16", session(RealtimeVoiceProtocol.OPENAI_LEGACY)["input_audio_format"]!!.jsonPrimitive.content)
        val grok = session(RealtimeVoiceProtocol.GROK_VOICE)
        assertNotNull(grok["audio"]); assertNull(grok["input_audio_format"])
        assertNull(grok["input_audio_transcription"])
    }
    @Test fun `every provider exposes the same chat bound voice ecosystem`() {
        for (protocol in RealtimeVoiceProtocol.entries) {
            val setup = RealtimeWire(RealtimeVoiceProfile(protocol = protocol)).setup("voice")
            val tools = if (protocol == RealtimeVoiceProtocol.GEMINI_LIVE)
                setup["setup"]!!.jsonObject["tools"]!!.jsonArray.single().jsonObject["functionDeclarations"]!!.jsonArray
                else setup["session"]!!.jsonObject["tools"]!!.jsonArray
            assertEquals(VoiceAgentEnvironment.tools, tools.map { it.jsonObject["name"]!!.jsonPrimitive.content }.toSet())
            assertTrue(tools.toString().contains("session_id"))
            val own=tools.single {it.jsonObject["name"]!!.jsonPrimitive.content=="voice_read_conversation"}.jsonObject
            assertFalse(own.toString().contains("session_id"));assertFalse(own.toString().contains("chat_id"))
        }
    }
    @Test fun `audio and transcript protocols normalize both current and old realtime events`() {
        val wire = RealtimeWire(RealtimeVoiceProfile())
        for (type in listOf("response.output_audio.delta", "response.audio.delta")) {
            assertEquals(VoiceEvent.Audio("AQI="), wire.decode("""{"type":"$type","delta":"AQI="}""").single())
        }
        assertEquals(VoiceEvent.Transcript("u1", true, "Привет", true, snapshot = true), wire.decode("""{"type":"conversation.item.input_audio_transcription.completed","item_id":"u1","transcript":"Привет"}""").single())
        val tool = wire.decode("""{"type":"response.function_call_arguments.done","call_id":"c1","name":"chat_agent_status","arguments":"{}"}""").single() as VoiceEvent.Tool
        assertEquals("c1", tool.id)
    }
    @Test fun `Gemini interleaved audio captions tools and cancellations are retained`() {
        val wire = RealtimeWire(VoiceSettings().realtimeGemini)
        val events = wire.decode("""{"serverContent":{"interrupted":true,"inputTranscription":{"text":"Привет","finished":true},"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AQI="}}]},"turnComplete":true},"toolCall":{"functionCalls":[{"id":"g1","name":"chat_agent_status","args":{}}]},"toolCallCancellation":{"ids":["old"]}}""")
        assertTrue(events.any { it is VoiceEvent.Audio }); assertTrue(events.any { it is VoiceEvent.Transcript })
        assertTrue(events.any { it is VoiceEvent.Tool }); assertTrue(events.any { it is VoiceEvent.CancelTools })
        assertTrue(events.contains(VoiceEvent.Interrupted)); assertTrue(events.contains(VoiceEvent.TurnEnded))
    }
    @Test fun `voice ownership cannot be released by a different window`() {
        val coordinator = VoiceCaptureCoordinator()
        var taps = 0
        assertTrue(coordinator.claimHandsFree("window1") { taps++ })
        assertFalse(coordinator.claimHandsFree("window2") {})
        coordinator.releaseHandsFree("window2")
        assertTrue(coordinator.routeHandsFreeAction()); assertEquals(1, taps)
        coordinator.releaseHandsFree("window1")
        assertFalse(coordinator.routeHandsFreeAction()); assertFalse(coordinator.captureBusy.get())
    }
    @Test fun `first spoken phrase has no coalescing wait and every provider has a bounded followup`() {
        for (provider in TtsProviderType.entries) {
            val policy = SpeechBatchPolicy.forProvider(provider)
            assertEquals(0L, policy.coalesceWaitMs(true, true))
            assertEquals(0L, policy.coalesceWaitMs(false, false))
            assertEquals(policy.nextChars, policy.firstChars)
            assertEquals(0L, policy.coalesceWaitMs(false, true))
        }
    }
    @Test fun `partial speech flushing retains all words and hides split tool markup`() {
        val text = StreamingSpeechText(96, 480, minimumPartialChars = 16)
        val output = mutableListOf<String>()
        output += text.append("Here is a short phrase without a stop", flushPartial = true)
        output += text.append(" and more words <tool_")
        output += text.append("call>{\"secret\":\"not spoken\"}</tool_call> done.", finish = true)
        assertEquals("Here is a short phrase without a stop and more words done.", output.joinToString(" "))
    }
    @Test fun `file import preserves long UTF8 and BOM UTF16 text without trimming`() {
        val expected = "  Заголовок\r\n" + "Очень длинная инструкция 🤖\n".repeat(10000)
        assertEquals(expected, InstructionFileText.read(ByteArrayInputStream(expected.toByteArray(Charsets.UTF_8))))
        for (charset in listOf(Charsets.UTF_16LE, Charsets.UTF_16BE)) {
            val bom = if (charset == Charsets.UTF_16LE) byteArrayOf(-1, -2) else byteArrayOf(-2, -1)
            assertEquals(expected, InstructionFileText.decode(bom + expected.toByteArray(charset)))
        }
    }
    @Test fun `binary malformed oversized and empty instructions are rejected without partial text`() {
        for (bytes in listOf(byteArrayOf(0, 1, 2), byteArrayOf(-61), ByteArray(0), ByteArray(InstructionFileText.MAX_BYTES + 1))) {
            assertThrows(Exception::class.java) { InstructionFileText.decode(bytes) }
        }
    }
    @Test fun `WebSocket waits for acknowledged configuration and sends audio in chosen protocol`() = runBlocking {
        val server = MockWebServer()
        val received = LinkedBlockingQueue<String>()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason) }
            override fun onMessage(webSocket: WebSocket, text: String) {
                received.add(text)
                if (text.contains("session.update")) webSocket.send("""{"type":"session.updated"}""")
            }
        }))
        server.start()
        val client = RealtimeVoiceClient(RealtimeWire(RealtimeVoiceProfile(endpoint = server.url("/realtime").toString(), auth = RealtimeVoiceAuth.NONE)), ProviderConfig("custom"), "voice")
        try {
            client.connect(); client.awaitReady(); client.audio("AQI=")
            assertEquals("session.update", Json.parseToJsonElement(received.poll(2, TimeUnit.SECONDS)).jsonObject["type"]!!.jsonPrimitive.content)
            assertEquals("input_audio_buffer.append", Json.parseToJsonElement(received.poll(2, TimeUnit.SECONDS)).jsonObject["type"]!!.jsonPrimitive.content)
        } finally { client.close(); server.shutdown() }
    }
}
