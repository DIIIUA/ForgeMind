package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.edge.EdgeExternalReturn
import com.forgemind.app.voice.*
import com.forgemind.app.voice.realtime.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

class SpeechTransportAndControlTests {
    private fun xtts(auth: SpeechHttpAuth) = VoiceSettings(ttsProvider = TtsProviderType.XTTS_EXTERNAL,
        xttsExternalUrl = "https://tts.example", xttsExternalBearerToken = "TEST_BEARER",
        xttsCfClientId = "TEST_ID", xttsCfClientSecret = "TEST_SECRET", ttsHttp = SpeechHttpOptions(auth = auth))

    @Test fun nativeXttsAuthChoiceControlsActualHeadersWithoutErasingStoredValues() {
        val bearer = xtts(SpeechHttpAuth.BEARER).copy(xttsCfClientId = "", xttsCfClientSecret = "")
        assertEquals("Bearer TEST_BEARER", TtsManager.buildXttsRequestBuilder("https://tts.example/tts_stream", bearer).build().header("Authorization"))
        val cf = TtsManager.buildXttsRequestBuilder("https://tts.example/tts_stream", xtts(SpeechHttpAuth.CLOUDFLARE_ACCESS)).build()
        assertEquals("TEST_ID", cf.header("CF-Access-Client-Id"))
        assertEquals("TEST_SECRET", cf.header("CF-Access-Client-Secret"))
        assertNull(cf.header("Authorization"))
        val none = TtsManager.buildXttsRequestBuilder("https://tts.example/tts_stream", xtts(SpeechHttpAuth.NONE)).build()
        assertNull(none.header("Authorization")); assertNull(none.header("CF-Access-Client-Secret"))
        assertEquals("TEST_SECRET", xtts(SpeechHttpAuth.NONE).xttsCfClientSecret)
    }

    @Test fun customTtsAccessPairLivesInCredentialsAndIsNotBorrowedByAnotherProfile() {
        val voice = xtts(SpeechHttpAuth.CLOUDFLARE_ACCESS).copy(ttsProvider = TtsProviderType.CUSTOM_HTTP,
            openAiTtsUrl = "https://tts.example/tts_stream", openAiTtsKey = "TEST_BEARER")
        val connection = SpeechConnections.capture("a", "A", SpeechConnectionKind.TTS, voice)
        val credentials = SpeechConnections.credentials(voice, SpeechConnectionKind.TTS)
        val restored = SpeechConnections.apply(VoiceSettings(), connection, credentials)
        assertEquals("TEST_ID", restored.xttsCfClientId)
        assertEquals("TEST_SECRET", restored.xttsCfClientSecret)
        assertFalse(Json.encodeToString(SpeechConnection.serializer(), connection).contains("TEST_SECRET"))
        val second = SpeechConnections.apply(restored, connection.copy(id = "b"), SpeechConnectionCredentials("OTHER"))
        assertTrue(second.xttsCfClientId.isEmpty()); assertTrue(second.xttsCfClientSecret.isEmpty())
        val fresh = SpeechEndpointTemplate.JSON.applyTo(restored, SpeechEndpointRole.TTS)
        assertTrue(fresh.xttsCfClientId.isEmpty()); assertTrue(fresh.xttsCfClientSecret.isEmpty())
    }

    @Test fun accessPairIsRequiredAndCannotFollowAChangedOrigin() {
        val endpoint = SpeechHttpRequest.endpoint(xtts(SpeechHttpAuth.CLOUDFLARE_ACCESS), SpeechEndpointRole.TTS)
        assertThrows(IllegalArgumentException::class.java) {
            SpeechHttpRequest.auth(Request.Builder(), endpoint.copy(extraHeaders = emptyMap()))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SpeechHttpRequest.auth(Request.Builder(), endpoint, SpeechHttpRequest.validateAddress("https://other.example/models"))
        }
    }

    @Test fun websocketCatalogsAreHttpGetsAtCosyVoicePaths() {
        val endpoint = SpeechHttpRequest.endpoint(xtts(SpeechHttpAuth.BEARER).copy(
            xttsExternalUrl = "wss://tts.example/ws", ttsHttp = SpeechHttpOptions(transport = SpeechTransport.WEBSOCKET, webSocketPath = "/ws")), SpeechEndpointRole.TTS)
        assertEquals("https://tts.example/get_models_list", SpeechHttpCatalog.urls(endpoint, false).single().toString())
        assertEquals("https://tts.example/speakers_list", SpeechHttpCatalog.urls(endpoint, true).single().toString())
        assertTrue(SpeechHttpCatalog.canSelectModel(endpoint))
    }

    @Test fun cosyWebsocketHandshakeUsesBearerAndJoinsOddPcmFramesIntoValidWav() = runBlocking {
        val server = MockWebServer()
        var received: JsonObject? = null
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("{\"type\":\"ready\",\"sample_rate\":24000,\"voices\":[\"voice-a\"]}")
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                received = Json.parseToJsonElement(text).jsonObject
                webSocket.send("{\"type\":\"start\",\"sample_rate\":24000}")
                webSocket.send(byteArrayOf(1, 2, 3).toByteString())
                webSocket.send(byteArrayOf(4).toByteString())
                webSocket.send("{\"type\":\"done\",\"samples\":2,\"sample_rate\":24000}")
            }
        }))
        server.start()
        val output = File.createTempFile("cosy-ws", ".wav")
        try {
            val endpoint = SpeechHttpRequest.endpoint(VoiceSettings(ttsProvider = TtsProviderType.XTTS_EXTERNAL,
                xttsExternalUrl = server.url("/").toString(), xttsExternalVoice = "voice-a", xttsExternalBearerToken = "TEST_KEY",
                xttsLanguage = "ru", ttsSpeed = 1.5f,
                ttsHttp = SpeechHttpOptions(transport = SpeechTransport.WEBSOCKET, webSocketPath = "/ws", auth = SpeechHttpAuth.BEARER)), SpeechEndpointRole.TTS)
            withTimeout(5000) { SpeechWebSocketTransport().synthesize(endpoint, "Тест", output) }
            val request = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("/ws", request.path); assertEquals("Bearer TEST_KEY", request.getHeader("Authorization"))
            assertEquals("voice-a", received!!["voice"]!!.jsonPrimitive.content)
            assertEquals(1.5f, received!!["speed"]!!.jsonPrimitive.float, .0001f)
            val wav = output.readBytes()
            assertEquals("RIFF", wav.copyOfRange(0, 4).toString(Charsets.US_ASCII))
            assertEquals(24000, ByteBuffer.wrap(wav, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int)
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), wav.copyOfRange(44, wav.size))
        } finally { output.delete(); server.shutdown() }
    }

    @Test fun cancellingWebsocketClosesPendingAudioWithoutPartialOutput() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("{\"type\":\"ready\",\"sample_rate\":24000}")
            }
        }))
        server.start(); val output = File.createTempFile("cosy-cancel", ".wav")
        try {
            val endpoint = SpeechHttpEndpoint(SpeechEndpointRole.TTS, server.url("/").toString(), "", "", "ru", "", SpeechHttpOptions())
            val job = launch { SpeechWebSocketTransport().synthesize(endpoint, "Тест", output) }
            withContext(Dispatchers.IO) { assertNotNull(server.takeRequest(2, TimeUnit.SECONDS)) }
            withTimeout(3000) { job.cancelAndJoin() }
            assertFalse(output.exists())
        } finally { output.delete(); server.shutdown() }
    }

    @Test fun onlyExternalAppReturnRestoresWorkspaceAndIntentionalHomeIsRespected() {
        val tracker = EdgeExternalReturn()
        assertFalse(tracker.observe(true, true, "forge", "forge", "home"))
        assertFalse(tracker.observe(false, true, "forge", "forge", "home"))
        assertFalse(tracker.observe(false, true, "browser", "forge", "home"))
        assertTrue(tracker.observe(false, true, "home", "forge", "home"))
        assertFalse(tracker.observe(false, true, "home", "forge", "home"))
        assertFalse(tracker.observe(true, true, "forge", "forge", "home"))
        assertFalse(tracker.observe(false, true, "home", "forge", "home"))
        tracker.observe(true, true, "forge", "forge", "home")
        tracker.observe(false, true, "browser", "forge", "home")
        tracker.observe(false, false, "browser", "forge", "home")
        assertFalse(tracker.observe(false, false, "home", "forge", "home"))
    }

    @Test fun voiceClarificationKeepsAssistantOriginAndOwnChat() {
        val source = VoiceParticipant("owner", "chat-a", "gemini", "live")
        val item = com.forgemind.app.agent.QueuedUserInput(sessionId = "chat-a", text = "Уточнение",
            mode = com.forgemind.app.agent.QueuedInputMode.NEXT_STEP, voiceSource = source, voiceRunId = "run-a")
        val message = VoiceMessagePolicy.delegation(item.voiceSource!!, item.id, item.text)
        assertEquals("ASSISTANT", message.role); assertEquals("chat-a", message.sessionId)
        assertTrue(VoiceMessagePolicy.contextContent(message).contains("voice_participant"))
        assertTrue("chat_agent_message" in VoiceAgentEnvironment.tools)
        val run = VoiceChatRun("chat-a", "run-a", "cancelled", undeliveredMessages = listOf(message.id))
        assertEquals(message.id, run.notification()["undelivered_clarification_ids"]!!.jsonArray.single().jsonPrimitive.content)
    }
}
