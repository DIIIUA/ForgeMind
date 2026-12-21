package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.voice.realtime.*
import kotlinx.coroutines.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test

class RealtimeVoiceCatalogTests {
    private fun json(value: String) = Json.parseToJsonElement(value)
    private val config = ProviderConfig("custom_test", apiKeysRaw = "test-key", customHeadersJson = """{"X-Test-Connection":"catalog"}""")

    @Test fun `Gemini catalog includes every live generation and excludes text only and transcription models`() {
        val page = json("""{"models":[
            {"name":"models/gemini-4-live","supportedGenerationMethods":["bidiGenerateContent"]},
            {"name":"models/gemini-3.8-live"},
            {"name":"models/gemini-3.1-flash-live-preview"},
            {"name":"models/gemini-2.5-flash-native-audio-preview"},
            {"name":"models/new-model-without-live-in-name","supportedGenerationMethods":["bidiGenerateContent"]},
            {"name":"models/gemini-4-hydrogen","supportedGenerationMethods":["generateContent"]},
            {"name":"models/gemini-transcribe-live-1"},
            {"name":"models/gemini-robotics-er-2-streaming-preview"}
        ]}""")
        val models = RealtimeVoiceCatalog.parsePage(page, RealtimeVoiceProtocol.GEMINI_LIVE, false)
        assertEquals(5, models.size)
        assertTrue(models.any { it.id == "gemini-2.5-flash-native-audio-preview" })
        assertTrue(models.any { it.id == "new-model-without-live-in-name" })
    }

    @Test fun `OpenAI selects compatible realtime models rather than unrelated audio protocols`() {
        val models = RealtimeVoiceCatalog.parsePage(json("""{"data":[{"id":"gpt-realtime-2.1"},{"id":"gpt-4o-realtime-preview"},
            {"id":"gpt-live-1"},{"id":"gpt-audio"},{"id":"gpt-realtime-translate"},{"id":"gpt-transcribe"}]}"""), RealtimeVoiceProtocol.OPENAI_REALTIME, false)
        assertEquals(listOf("gpt-realtime-2.1", "gpt-4o-realtime-preview"), models.map { it.id })
    }

    @Test fun `voice formats retain ID gender and pitch and reject unsupported Gemini designed voices`() {
        val options = RealtimeVoiceCatalog.parsePage(json("""{"voices":[
            {"id":"Leda","display_name":"Leda","type":"prebuilt","gender":"female","pitch":"high"},
            {"id":"voice_owned","display_name":"My voice","type":"replicated"},
            {"id":"voice_designed","type":"prompted"}
        ]}"""), RealtimeVoiceProtocol.GEMINI_LIVE, true)
        assertEquals(2, options.size)
        assertEquals("female", options.first().gender)
        assertEquals("high", options.first().pitch)
        assertEquals("My voice", options.last().name)
        val grok = RealtimeVoiceCatalog.parsePage(json("""{"voices":[{"voice_id":"eve","name":"Eve","language":"multilingual"}]}"""), RealtimeVoiceProtocol.GROK_VOICE, true)
        assertEquals("eve", grok.single().id)
        assertEquals("Eve", grok.single().name)
    }

    @Test fun `generic string voice catalog and search keep names with spaces`() {
        val voices = RealtimeVoiceCatalog.parsePage(json("""{"voices":["Voice One","Voice Two","Voice One"]}"""), RealtimeVoiceProtocol.OPENAI_REALTIME, true)
        assertEquals(2, voices.size)
        assertTrue(voices.first().matches("voice one"))
        assertFalse(voices.first().matches("voice two"))
    }

    @Test fun `Gemini API version and proxy path come from the actual WebSocket address`() {
        val p = VoiceSettings().realtimeGemini.copy(endpoint = "wss://gateway.invalid/prefix/ws/google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContent")
        assertEquals("https://gateway.invalid/prefix/v1alpha/models?pageSize=1000", RealtimeVoiceCatalog.catalogUrls(p, config, false).single())
        assertTrue(RealtimeVoiceCatalog.catalogUrls(p, config, true).single().startsWith("https://gateway.invalid/prefix/v1alpha/voices?"))
        assertTrue(RealtimeVoiceCatalog.catalogUrls(p.copy(model = "gemini-3.8-live"), config, true).isEmpty())
        assertEquals(30, RealtimeVoiceCatalog.builtinVoices(RealtimeVoiceProtocol.GEMINI_LIVE).options.size)
        assertEquals("female", RealtimeVoiceCatalog.builtinVoices(RealtimeVoiceProtocol.GEMINI_LIVE).options.first { it.id == "Leda" }.gender)
    }

    @Test fun `do not borrow model address from another API connection host`() {
        val p = RealtimeVoiceProfile(endpoint = "wss://voice.invalid/v1/realtime")
        val another = config.copy(modelsEndpointUrl = "https://text.invalid/models")
        assertEquals("https://voice.invalid/v1/models", RealtimeVoiceCatalog.catalogUrls(p, another, false).single())
        assertEquals("https://chosen.invalid/catalog", RealtimeVoiceCatalog.catalogUrls(p.copy(modelsCatalogUrl = "https://chosen.invalid/catalog"), another, false).single())
    }

    @Test fun `catalog addresses cannot persist keys or fragments`() {
        for (address in listOf("https://catalog.invalid/models?key=unit-secret", "https://unit:secret@catalog.invalid/models", "https://catalog.invalid/#token", "wss://catalog.invalid/models")) {
            assertThrows(Exception::class.java) { RealtimeVoiceProfile(modelsCatalogUrl = address).validateAddress() }
        }
    }

    @Test fun `REST auth is independent of UI masking and uses protected headers without query key`() {
        val p = VoiceSettings().realtimeGemini
        val request = RealtimeVoiceCatalog.request(p, config, "https://catalog.invalid/v1beta/models")
        assertEquals("test-key", request.header("x-goog-api-key"))
        assertEquals("catalog", request.header("X-Test-Connection"))
        assertNull(request.url.queryParameter("key"))
        assertNull(request.header("Authorization"))
        assertThrows(Exception::class.java) { RealtimeVoiceCatalog.request(p.copy(auth = RealtimeVoiceAuth.GOOGLE_EPHEMERAL), config, request.url.toString()) }
    }

    @Test fun `cache identity changes for endpoint protocol key and voice model generation not selected voice`() {
        val p = VoiceSettings().realtimeGemini
        val a = RealtimeVoiceCatalog.target(p, config)
        assertEquals(a, RealtimeVoiceCatalog.target(p.copy(voice = "Leda"), config))
        assertNotEquals(a, RealtimeVoiceCatalog.target(p.copy(model = "gemini-3.8-live"), config))
        assertNotEquals(a, RealtimeVoiceCatalog.target(p.copy(endpoint = p.endpoint.replace("v1beta", "v1alpha")), config))
        assertNotEquals(a, RealtimeVoiceCatalog.target(p, config.copy(apiKeysRaw = "changed-test-key")))
        assertFalse(a.contains("test-key"))
    }

    @Test fun `serialized profile keeps catalog overrides without changing selected voice or model`() {
        val original = VoiceSettings().realtimeGemini.copy(model = "gemini-3.8-live", voice = "Leda", voicesCatalogUrl = "https://catalog.invalid/voices")
        assertEquals(original, Json.decodeFromString<RealtimeVoiceProfile>(Json.encodeToString(original)))
        assertEquals("Puck", VoiceSettings().realtimeGemini.voice)
    }

    @Test fun `replicated Gemini voice ID is sent via the supported voice field`() {
        val setup = RealtimeWire(VoiceSettings().realtimeGemini.copy(voice = "voice_owned")) .setup("test")
        val voice = setup["setup"]!!.jsonObject["generationConfig"]!!.jsonObject["speechConfig"]!!.jsonObject["voiceConfig"]!!.jsonObject
        assertEquals("voice_owned", voice["voice"]!!.jsonPrimitive.content)
        assertNull(voice["prebuiltVoiceConfig"])
    }

    @Test fun `Gemini extended thinking advertises nonblocking voice environment tools`() {
        val profile = VoiceSettings().realtimeGemini.copy(model = "gemini-3.8-live-extended-thinking")
        val declarations = RealtimeWire(profile).setup("test")["setup"]!!.jsonObject["tools"]!!.jsonArray.single()
            .jsonObject["functionDeclarations"]!!.jsonArray
        assertEquals(com.forgemind.app.voice.realtime.VoiceAgentEnvironment.tools.size, declarations.size)
        assertTrue(declarations.all { it.jsonObject["behavior"]!!.jsonPrimitive.content == "NON_BLOCKING" })
        val standard = RealtimeWire(profile.copy(model = "gemini-2.5-flash-native-audio")).setup("test")
        assertFalse(standard.toString().contains("NON_BLOCKING"))
    }

    @Test fun `Gemini background reasoning stays active after partial turn completion until idle`() {
        val wire = RealtimeWire(VoiceSettings().realtimeGemini.copy(model = "gemini-3.8-live-extended-thinking"))
        assertEquals(listOf(VoiceEvent.ResponseStarted), wire.decode("""{"serverContent":{"turnComplete":true,"interactionStatus":"IN_PROGRESS"}}"""))
        assertEquals(listOf(VoiceEvent.TurnEnded), wire.decode("""{"serverContent":{"interactionStatus":"IDLE"}}"""))
        assertEquals(listOf(VoiceEvent.TurnEnded), wire.decode("""{"serverContent":{"turnComplete":true}}"""))
    }

    @Test fun `Gemini pages models and more than two thousand voices using their distinct token conventions`() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    val body = when {
                        url.encodedPath.endsWith("/models") && url.queryParameter("pageToken") == "m2" -> """{"models":[{"name":"models/gemini-2.5-flash-native-audio"}]}"""
                        url.encodedPath.endsWith("/models") -> """{"models":[{"name":"models/gemini-4-live"}],"nextPageToken":"m2"}"""
                        url.queryParameter("page_token") == "v2" -> """{"voices":[{"id":"last-voice","gender":"female","pitch":"high"}]}"""
                        else -> buildJsonObject {
                            put("voices", JsonArray((1..2001).map { buildJsonObject { put("id", "voice-$it"); put("type", "prebuilt") } }))
                            put("next_page_token", "v2")
                        }.toString()
                    }
                    return MockResponse().setBody(body).setHeader("Content-Type", "application/json")
                }
            }
            server.start()
            val p = VoiceSettings().realtimeGemini.copy(endpoint = server.url("/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent").toString())
            val (models, voices) = RealtimeVoiceCatalog().load(p, config)
            assertEquals(listOf("gemini-4-live", "gemini-2.5-flash-native-audio"), models.options.map { it.id })
            assertEquals(2002, voices.options.size)
            assertTrue(voices.complete)
            assertEquals(VoiceCatalogSource.API, voices.source)
            repeat(4) { assertEquals("test-key", server.takeRequest().getHeader("x-goog-api-key")) }
        }
    }

    @Test fun `custom server can provide voices on alternate route`() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = when (request.requestUrl!!.encodedPath) {
                    "/v1/models" -> MockResponse().setBody("""{"data":[{"id":"custom-realtime"}]}""")
                    "/v1/audio/voices" -> MockResponse().setResponseCode(404)
                    else -> MockResponse().setBody("""{"voices":["custom-voice"]}""")
                }
            }
            server.start()
            val p = RealtimeVoiceProfile(endpoint = server.url("/v1/realtime").toString())
            val result = RealtimeVoiceCatalog().load(p, config)
            assertEquals("custom-realtime", result.first.options.single().id)
            assertEquals("custom-voice", result.second.options.single().id)
            assertEquals(VoiceCatalogSource.API, result.second.source)
        }
    }

    @Test fun `failed catalog retains selectable standard voices without returning provider body`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403).setBody("private-echo-test-key"))
            server.enqueue(MockResponse().setResponseCode(403).setBody("private-echo-test-key"))
            server.start()
            val result = RealtimeVoiceCatalog().load(RealtimeVoiceProfile(endpoint = server.url("/v1/realtime").toString()), config)
            assertEquals("http_403", result.first.issue)
            assertEquals(VoiceCatalogSource.BUILTIN, result.second.source)
            assertTrue(result.second.options.isNotEmpty())
            assertFalse(result.toString().contains("private-echo"))
        }
    }

    @Test fun `catalog redirects and foreign pagination cannot leak connection credentials`(): Unit = runBlocking {
        MockWebServer().use { foreign -> MockWebServer().use { origin ->
            foreign.start(); origin.start()
            repeat(2) { origin.enqueue(MockResponse().setResponseCode(302).setHeader("Location", foreign.url("/stolen"))) }
            val p = RealtimeVoiceProfile(endpoint = origin.url("/v1/realtime").toString())
            RealtimeVoiceCatalog().load(p, config)
            assertEquals(0, foreign.requestCount)
            assertThrows(Exception::class.java) {
                RealtimeVoiceCatalog.nextUrl(json("""{"next_url":"${foreign.url("/next")}"}"""), origin.url("/v1/models").toString(), p.protocol, false)
            }
        } }
    }

    @Test fun `paging cycle returns explicitly partial API data instead of looping or claiming complete`() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setBody(if (request.requestUrl!!.encodedPath.endsWith("/models"))
                    """{"data":[{"id":"gpt-realtime-test"}],"next":"/v1/models"}""" else """{"voices":["voice"]}""")
            }
            server.start()
            val result = RealtimeVoiceCatalog().load(RealtimeVoiceProfile(endpoint = server.url("/v1/realtime").toString()), config)
            assertEquals(1, result.first.options.size)
            assertFalse(result.first.complete)
            assertEquals("partial", result.first.issue)
        }
    }

    @Test fun `cancelling catalog job cancels blocked HTTP reads`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.start()
            val job = launch(Dispatchers.IO) { RealtimeVoiceCatalog().load(RealtimeVoiceProfile(endpoint = server.url("/v1/realtime").toString()), config) }
            delay(150)
            withTimeout(3000) { job.cancelAndJoin() }
            assertTrue(job.isCancelled)
        }
    }
}
