package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.voice.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.*
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

class SpeechWebSocketTests {
    private fun endpoint(server: MockWebServer, wire: SpeechWebSocketOptions) = SpeechHttpEndpoint(
        SpeechEndpointRole.TTS, server.url("/socket").toString(), "model-a", "voice-a", "ru", "PRIVATE_TEST_KEY",
        SpeechHttpOptions(transport = SpeechTransport.WEBSOCKET, webSocket = wire, auth = SpeechHttpAuth.BEARER))

    @Test fun templatesEscapeTextPreserveNumbersAndUseProtectedKey() {
        val e = SpeechHttpEndpoint(SpeechEndpointRole.TTS, "https://speech.example/socket", "model-a", "voice-a", "ru", "PRIVATE_TEST_KEY", SpeechHttpOptions())
        val vars = SpeechWebSocketTransport.variables(e, "quote\"\nline", "id-1")
        val rendered = SpeechWebSocketTransport.render("""{"input":"{{text}}","rate":"{{speed}}","authorization":"Token {{api_key}}"}""", vars)!!
        val json = Json.parseToJsonElement(rendered).jsonObject
        assertEquals("quote\"\nline", json["input"]!!.jsonPrimitive.content)
        assertFalse(json["rate"]!!.jsonPrimitive.isString)
        assertEquals("Token PRIVATE_TEST_KEY", json["authorization"]!!.jsonPrimitive.content)
        assertFalse(e.toString().contains("PRIVATE_TEST_KEY"))
        assertThrows(IllegalArgumentException::class.java) { SpeechWebSocketTransport.render("""{"text":"{{missing}}"}""", vars) }
    }

    @Test fun genericJsonAudioSupportsDifferentFieldsCompressedBytesAndFinalBoolean() = runBlocking {
        MockWebServer().use { server ->
            val audio = byteArrayOf(73,68,51,1,2,3)
            val received = mutableListOf<JsonObject>()
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(ws: WebSocket, text: String) {
                    val frame = Json.parseToJsonElement(text).jsonObject
                    received += frame
                    if (frame["end"]?.jsonPrimitive?.booleanOrNull == true) {
                        ws.send("""{"result":{"sound":"${Base64.getEncoder().encodeToString(audio)}"},"complete":true}""")
                    }
                }
            }))
            server.start()
            val wire = SpeechWebSocketOptions(initJson="""{"authorize":"{{api_key}}"}""",
                requestJson="""{"speak":"{{text}}"}""", finishJson="""{"end":true}""",
                audioBase64Path="result.sound", donePath="complete", doneValue="true",
                audioFormat=SpeechSocketAudio.MP3, sendKeyInHeader=false)
            val file = File.createTempFile("generic-speech", ".audio")
            try {
                withTimeout(5000) { SpeechWebSocketTransport().synthesize(endpoint(server, wire), "Hello", file) }
                assertArrayEquals(audio, file.readBytes())
                assertEquals(3, received.size)
                assertEquals("PRIVATE_TEST_KEY", received.first()["authorize"]!!.jsonPrimitive.content)
                assertNull(server.takeRequest().getHeader("Authorization"))
            } finally { file.delete() }
        }
    }

    @Test fun waitsForConfiguredReadyEventAndAcceptsBinaryStereoPcm() = runBlocking {
        MockWebServer().use { server ->
            var beforeReady = false
            var readySent = false
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(ws: WebSocket, text: String) {
                    val frame=Json.parseToJsonElement(text).jsonObject
                    if (frame["hello"] != null) { ws.send("""{"status":"available","rate":16000}""");readySent=true }
                    else {
                        beforeReady = !readySent
                        ws.send(byteArrayOf(1,2,3).toByteString());ws.send(byteArrayOf(4,5,6,7,8).toByteString())
                        ws.send("""{"finished":true}""")
                    }
                }
            }))
            server.start()
            val wire=SpeechWebSocketOptions(initJson="""{"hello":true}""",readyPath="status",readyValue="available",
                donePath="finished",doneValue="true",sampleRatePath="rate",channels=2)
            val file=File.createTempFile("stereo-speech", ".wav")
            try {
                withTimeout(5000) { SpeechWebSocketTransport().synthesize(endpoint(server,wire),"Test",file) }
                assertFalse(beforeReady)
                val header=ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
                assertEquals(2,header.getShort(22).toInt());assertEquals(16000,header.getInt(24));assertEquals(8,header.getInt(40))
            } finally { file.delete() }
        }
    }

    @Test fun successfulCloseCanCompleteAStreamWithoutDoneEvent() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(ws: WebSocket,text:String) { ws.send(byteArrayOf(1,2).toByteString());ws.close(1000,"complete") }
            }))
            server.start();val file=File.createTempFile("close-speech", ".wav")
            try {
                withTimeout(5000) { SpeechWebSocketTransport().synthesize(endpoint(server,SpeechWebSocketOptions(closeCompletes=true)),"Test",file) }
                assertEquals(46L,file.length())
            } finally { file.delete() }
        }
    }

    @Test fun prematureCloseDoesNotLeavePartialAudio() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(ws:WebSocket,text:String) { ws.send(byteArrayOf(1,2).toByteString());ws.close(1000,"incomplete") }
            }))
            server.start();val file=File.createTempFile("incomplete-speech", ".wav")
            try {
                val failure=runCatching { withTimeout(5000) { SpeechWebSocketTransport().synthesize(endpoint(server,SpeechWebSocketOptions()),"Test",file) } }
                assertTrue(failure.isFailure);assertFalse(file.exists())
            } finally { file.delete() }
        }
    }

    @Test fun responseIdKeepsOtherTasksOutOfCurrentAudio() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(ws:WebSocket,text:String) {
                    val id=Json.parseToJsonElement(text).jsonObject.getValue("id").jsonPrimitive.content
                    ws.send("""{"id":"other","audio":"AQI=","type":"done"}""")
                    ws.send("""{"id":"$id","audio":"AwQ=","type":"done"}""")
                }
            }))
            server.start();val file=File.createTempFile("id-speech", ".wav")
            val wire=SpeechWebSocketOptions(requestJson="""{"text":"{{text}}","id":"{{request_id}}"}""",responseIdPath="id")
            try {
                withTimeout(5000) { SpeechWebSocketTransport().synthesize(endpoint(server,wire),"Test",file) }
                assertArrayEquals(byteArrayOf(3,4),file.readBytes().drop(44).toByteArray())
            } finally { file.delete() }
        }
    }

    @Test fun configurableAddressTemplatesStayOnOriginAndKeepQuery() {
        val e=SpeechHttpEndpoint(SpeechEndpointRole.TTS,"https://speech.example", "model &name","voice/a","ru","",
            SpeechHttpOptions(webSocketPath="/v1/{voice}/speak?model={model}"))
        val url=SpeechWebSocketTransport.url(e)
        assertEquals("model &name",url.queryParameter("model"));assertEquals("/v1/voice%2Fa/speak",url.encodedPath)
        assertThrows(IllegalArgumentException::class.java) { SpeechWebSocketTransport.url(e.copy(options=e.options.copy(webSocketPath="https://another.example/ws"))) }
    }

    @Test fun genericWirePersistsInSavedConnectionWithoutEmbeddingTheKey() {
        val wire=SpeechWebSocketOptions(initJson="""{"token":"{{api_key}}"}""",readyPath="result.state",readyValue="ready",timeoutMs=0)
        val settings=VoiceSettings(ttsProvider=TtsProviderType.CUSTOM_HTTP,openAiTtsUrl="https://speech.example/socket",
            openAiTtsKey="PRIVATE_TEST_KEY",ttsHttp=SpeechHttpOptions(transport=SpeechTransport.WEBSOCKET,webSocket=wire))
        val metadata=SpeechConnections.capture("c1","My speech",SpeechConnectionKind.TTS,settings)
        val encoded=Json.encodeToString(metadata)
        assertFalse(encoded.contains("PRIVATE_TEST_KEY"))
        val restored=SpeechConnections.apply(VoiceSettings(),Json.decodeFromString<SpeechConnection>(encoded),SpeechConnections.credentials(settings,SpeechConnectionKind.TTS))
        assertEquals(wire,restored.ttsHttp.webSocket);assertEquals("PRIVATE_TEST_KEY",restored.openAiTtsKey)
    }
}
