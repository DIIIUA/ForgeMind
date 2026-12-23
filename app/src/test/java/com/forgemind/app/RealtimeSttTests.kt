package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.voice.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class RealtimeSttTests {
    private fun endpoint(url: String) = SpeechHttpEndpoint(SpeechEndpointRole.STT, url,
        "inworld/inworld-stt-1.5-realtime:free", "", "ru", "", SpeechHttpOptions(
            transport = SpeechTransport.WEBSOCKET, auth = SpeechHttpAuth.NONE))
    private fun recording(): File = File.createTempFile("stt-socket-", ".wav").also {
        AudioRecorder.writeWavFile(it, ByteArray(6400) { 3 }, 16000, 1, 16)
    }
    private val realtimeCatalog = """{"data":[
        {"id":"inworld/inworld-stt-1.5-realtime:free","name":"Realtime STT-1.5 (free)","endpoints":[{"event_schema":"inworld_stt"}]},
        {"id":"other/conversation","endpoints":[{"event_schema":"openai_realtime"}]},
        {"id":"other/transcriber","endpoints":[{"event_schema":"assemblyai_streaming"}]}
    ]}"""

    @Test fun routerRequestKeepsTheExactFreeModelAndUsesNativeFrames() {
        val endpoint = endpoint("https://openrouter.ai/api/v1/audio/transcriptions")
        val request = SpeechSttWebSocketTransport.request(endpoint)
        assertEquals("/api/alpha/realtime", request.url.encodedPath)
        assertEquals(endpoint.model, request.url.queryParameter("model"))
        val frame = Json.parseToJsonElement(SpeechSttWebSocketTransport.config(endpoint, 16000)).jsonObject
        assertEquals("BINARY", frame["audioProtocol"]!!.jsonPrimitive.content)
        val config = frame["transcribeConfig"]!!.jsonObject
        assertFalse(config.containsKey("modelId"))
        assertEquals(16000, config["sampleRateHertz"]!!.jsonPrimitive.int)
        assertEquals("ru", config["language"]!!.jsonPrimitive.content)
    }

    @Test fun realtimeCatalogKeepsFreeSuffixAndFiltersBySupportedWireSchema() {
        val result = SpeechHttpCatalog.parseRealtimeStt(Json.parseToJsonElement(realtimeCatalog))
        assertEquals(listOf("inworld/inworld-stt-1.5-realtime:free"), result.map { it.id })
        assertEquals(SpeechTransport.WEBSOCKET, result.single().sttTransport)
        assertTrue(result.single().matches("free"))
    }

    @Test fun catalogMergesHttpFreeVariantsAndRealtimeInsteadOfStoppingAtFirstSuccess() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"data":[{"id":"paid/http-model"}]}"""))
            server.enqueue(MockResponse().setBody("""{"data":[{"id":"paid/http-model"},{"id":"fish-audio/transcribe-2-pro:free"}]}"""))
            server.enqueue(MockResponse().setBody(realtimeCatalog))
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val source = chain.request().url
                val url = server.url(source.encodedPath + (source.encodedQuery?.let { "?$it" } ?: ""))
                chain.proceed(chain.request().newBuilder().url(url).build())
            }.build()
            val result = SpeechHttpCatalog(SpeechCatalogTrace()) { client }
                .load(endpoint("https://openrouter.ai/api/v1"), false)
            assertNull(result.issue)
            assertEquals(3, result.options.size)
            assertEquals(2, result.options.count { it.id.endsWith(":free") })
            assertEquals(SpeechTransport.HTTP, result.options.first { it.id.startsWith("fish-audio/") }.sttTransport)
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun deniedRealtimeCatalogPreservesHttpModelsButExposesTheFailure() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"data":[{"id":"http-model"}]}"""))
            server.enqueue(MockResponse().setBody("""{"data":[]}"""))
            server.enqueue(MockResponse().setResponseCode(403).setBody("private upstream content must not escape"))
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().url(server.url(chain.request().url.encodedPath)).build())
            }.build()
            val result = SpeechHttpCatalog(SpeechCatalogTrace()) { client }.load(endpoint("https://openrouter.ai/api/v1"), false)
            assertEquals("http-model", result.options.single().id)
            assertEquals("catalog_http_403", result.issue)
            assertFalse(result.complete)
        }
    }

    @Test fun nativeSocketReceivesEveryFinalAfterCloseStreamAndSendsPcmWithoutWavHeader() = runBlocking {
        MockWebServer().use { server ->
            var configured = false
            var bytes = 0
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val message = Json.parseToJsonElement(text).jsonObject
                    if (message.containsKey("transcribeConfig")) configured = true
                    if (message.containsKey("closeStream")) {
                        webSocket.send("""{"result":{"transcription":{"transcript":"interim should not be appended","isFinal":false}}}""")
                        webSocket.send("""{"result":{"transcription":{"transcript":"Первое.","isFinal":true}}}""")
                        webSocket.send("""{"result":{"transcription":{"transcript":"Второе.","isFinal":true}}}""")
                        webSocket.send("""{"result":{"usage":{"transcribedAudioMs":200}}}""")
                        webSocket.close(1000, "")
                    }
                }
                override fun onMessage(webSocket: WebSocket, data: ByteString) {
                    assertTrue(configured); bytes += data.size
                }
            }))
            val file = recording()
            try {
                val text = withTimeout(5000) { SpeechSttWebSocketTransport().transcribe(endpoint(server.url("/stt").toString()), file) }
                assertEquals("Первое. Второе.", text)
                assertEquals(6400, bytes)
            } finally { file.delete() }
        }
    }

    @Test fun partialTranscriptAndAbnormalCloseAreNotReportedAsSuccess() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text.contains("closeStream")) {
                        webSocket.send("""{"result":{"transcription":{"transcript":"partial","isFinal":false}}}""")
                        webSocket.close(1011, "private server detail")
                    }
                }
            }))
            val file = recording()
            try {
                val failure = runCatching { withTimeout(5000) { SpeechSttWebSocketTransport().transcribe(endpoint(server.url("/stt").toString()), file) } }.exceptionOrNull()
                assertTrue(failure is IOException)
                assertEquals("STT_WEBSOCKET_INCOMPLETE", failure!!.message)
            } finally { file.delete() }
        }
    }

    @Test fun cancellationClosesTheSocketWithoutRetryingTheRecording() = runBlocking {
        MockWebServer().use { server ->
            val connected = CompletableDeferred<Unit>()
            val closed = CompletableDeferred<Unit>()
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { connected.complete(Unit) }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { closed.complete(Unit) }
            }))
            val file = recording()
            try {
                val job = launch { SpeechSttWebSocketTransport().transcribe(endpoint(server.url("/stt").toString()), file) }
                withTimeout(5000) { connected.await() }
                withTimeout(5000) { job.cancelAndJoin(); closed.await() }
                assertTrue(job.isCancelled); assertEquals(1, server.requestCount)
            } finally { file.delete() }
        }
    }

    @Test fun malformedOrUnsupportedAudioFailsBeforeConnecting() {
        val file = recording()
        try {
            assertEquals(6400L, SpeechSttWebSocketTransport.pcmWave(file).size)
            file.writeBytes(file.readBytes().copyOf(100))
            assertThrows(IOException::class.java) { SpeechSttWebSocketTransport.pcmWave(file) }
        } finally { file.delete() }
    }
}
