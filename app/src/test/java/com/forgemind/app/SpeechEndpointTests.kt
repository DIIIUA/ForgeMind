package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.data.sync.*
import com.forgemind.app.ui.screens.settings.mergeVoiceDraft
import com.forgemind.app.voice.*
import com.forgemind.app.voice.realtime.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

class SpeechEndpointTests {
    @Test fun openRouterSpeechCatalogsUseTheTaskEndpointsAndRespectExplicitPaths() {
        val stt=endpoint(SpeechHttpProtocol.OPENAI,SpeechEndpointRole.STT,"https://openrouter.ai/api/v1/audio/transcriptions")
        val sttUrls=SpeechHttpCatalog.urls(stt,false)
        assertEquals("/api/v1/audio/transcriptions/models",sttUrls.first().encodedPath)
        assertEquals("transcription",sttUrls[1].queryParameter("output_modalities"))
        assertEquals("/api/alpha/realtime/models",sttUrls.last().encodedPath)
        val tts=stt.copy(role=SpeechEndpointRole.TTS,url="https://openrouter.ai/api/v1/audio/speech")
        val ttsUrls=SpeechHttpCatalog.urls(tts,false)
        assertEquals("/api/v1/audio/speech/models",ttsUrls.first().encodedPath)
        assertEquals("speech",ttsUrls[1].queryParameter("output_modalities"))
        assertEquals("/api/alpha/realtime/models",ttsUrls.last().encodedPath)
        val explicit=stt.copy(options=stt.options.copy(modelsPath="/my/catalog"))
        assertEquals(listOf("/my/catalog"),SpeechHttpCatalog.urls(explicit,false).map {it.encodedPath})
        val compatible=stt.copy(url="https://openrouter.ai.example.org/api/v1/audio/transcriptions")
        assertEquals(listOf("/api/v1/models"),SpeechHttpCatalog.urls(compatible,false).map {it.encodedPath})
        assertTrue(SpeechHttpCatalog.urls(stt,false).all {it.host=="openrouter.ai"})
        val oldGeneric=stt.copy(options=stt.options.copy(modelsPath="/api/v1/models",catalogDialect=SpeechCatalogDialect.OPENAI))
        assertEquals(sttUrls,SpeechHttpCatalog.urls(oldGeneric,false))
        assertFalse(SpeechHttpCatalog.isNativeOpenAi(oldGeneric))
        val body=Json.parseToJsonElement("""{"data":[{"id":"nvidia/parakeet-tdt-0.6b-v3","name":"Parakeet"}]}""")
        assertEquals("nvidia/parakeet-tdt-0.6b-v3",SpeechHttpCatalog.parseEndpoint(body,oldGeneric,false).single().id)
    }
    @Test fun openRouterVoiceListUsesOnlyTheSelectedModelsPublishedVoices() {
        val tts=endpoint(SpeechHttpProtocol.OPENAI,url="https://openrouter.ai/api/v1/audio/speech")
            .copy(model="test/speech-model",options=SpeechHttpOptions(protocol=SpeechHttpProtocol.OPENAI,catalogDialect=SpeechCatalogDialect.OPENAI))
        val body=Json.parseToJsonElement("""{"data":[
            {"id":"other/model","output_modalities":[{"type":"speech","supported_parameters":{"voice":{"type":"enum","values":["not-this-voice"]}}}]},
            {"id":"test/speech-model","output_modalities":[{"type":"speech","supported_parameters":{"voice":{"type":"enum","values":["voice-a","voice-b"]}}}],"endpoints":[{"output_modalities":[{"type":"speech","supported_parameters":{"voice":{"type":"enum","values":["voice-b","voice-c"]}}}]}]}
        ]}""")
        assertEquals(listOf("voice-a","voice-b","voice-c"),SpeechHttpCatalog.parseEndpoint(body,tts,true).map {it.id})
        assertEquals("/api/v1/audio/speech/models/test/speech-model",SpeechHttpCatalog.urls(tts,true).single().encodedPath)
        assertEquals(emptyList<VoiceCatalogOption>(),SpeechHttpCatalog.parseEndpoint(body,tts.copy(model="missing"),true))
    }

    private fun endpoint(protocol: SpeechHttpProtocol, role: SpeechEndpointRole = SpeechEndpointRole.TTS,
        url: String = "https://speech.example/v1/audio/speech") = SpeechHttpEndpoint(role, url,
        "chosen-model", "chosen-voice", "ru-RU", "PRIVATE_TEST_KEY", SpeechHttpOptions(protocol = protocol))
    private fun body(request: okhttp3.Request): String = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
    private fun fixture(block: (File) -> Unit) {
        val file = File.createTempFile("speech", ".wav")
        try { file.writeBytes(ByteArray(1024) { 1 }); block(file) } finally { file.delete() }
    }
    @Test fun freshInstallHasNoEmptyAiAccountsAndNoUnconfiguredXttsSelected() {
        assertTrue(SettingsRepository.defaultProviderConfigs().isEmpty())
        assertTrue(SettingsRepository.orderedProviderConfigs(emptyMap()).isEmpty())
        assertEquals(SttProviderType.ANDROID_SPEECH, VoiceSettings().sttProvider)
        assertEquals(TtsProviderType.MICROSOFT_EDGE, VoiceSettings().ttsProvider)
    }
    @Test fun configuredLocalServerWithoutKeySurvivesOrdering() {
        val config = ProviderConfig("local", baseUrl = "http://192.168.1.50:8080/v1", authMode = ProviderAuthMode.NONE)
        assertEquals(listOf(config), SettingsRepository.orderedProviderConfigs(mapOf("local" to config)))
    }
    @Test fun choosingTemplatePreservesOtherEndpointsButDoesNotReuseForeignKey() {
        val previous = VoiceSettings(sttApiKey = "stt-marker", openAiTtsKey = "old-service-marker", realtimeProvider = RealtimeVoiceProvider.GEMINI)
        val next = SpeechEndpointTemplate.ELEVENLABS.applyTo(previous, SpeechEndpointRole.TTS)
        assertEquals("", next.openAiTtsKey)
        assertEquals("stt-marker", next.sttApiKey)
        assertEquals(previous.realtimeGemini, next.realtimeGemini)
        assertEquals(SpeechHttpProtocol.ELEVENLABS, next.ttsHttp.protocol)
    }
    @Test fun templateFactoriesDoNotCreateAnyStoredConnection() {
        val old = VoiceSettings()
        SpeechEndpointTemplate.entries.forEach { template ->
            SpeechEndpointRole.entries.filter(template::supports).forEach { role ->
                val draft = template.applyTo(old, role)
                assertEquals(old.sttApiKey, draft.sttApiKey)
                assertEquals(old.openAiTtsKey, draft.openAiTtsKey)
            }
        }
        assertEquals(VoiceSettings(), old)
    }
    @Test fun openAiRequestHasChosenModelVoiceAndSpeechPath() {
        val request = SpeechHttpRequest.tts(endpoint(SpeechHttpProtocol.OPENAI, url = "https://speech.example/api/v1"), "Привет")
        assertEquals("/api/v1/audio/speech", request.url.encodedPath)
        assertEquals("Bearer PRIVATE_TEST_KEY", request.header("Authorization"))
        val data = Json.parseToJsonElement(body(request)).jsonObject
        assertEquals("chosen-model", data["model"]!!.jsonPrimitive.content)
        assertEquals("chosen-voice", data["voice"]!!.jsonPrimitive.content)
    }
    @Test fun elevenLabsUsesNativePathKeyAndFields() {
        val request = SpeechHttpRequest.tts(endpoint(SpeechHttpProtocol.ELEVENLABS,
            url = "https://speech.example/v1/text-to-speech/{voice}"), "Hello")
        assertEquals("/v1/text-to-speech/chosen-voice", request.url.encodedPath)
        assertEquals("PRIVATE_TEST_KEY", request.header("xi-api-key"))
        assertNull(request.header("Authorization"))
        assertEquals("chosen-model", Json.parseToJsonElement(body(request)).jsonObject["model_id"]!!.jsonPrimitive.content)
    }
    @Test fun azureUsesSsmlAndEscapesUserText() {
        val request = SpeechHttpRequest.tts(endpoint(SpeechHttpProtocol.AZURE), "A < B & C")
        assertEquals("PRIVATE_TEST_KEY", request.header("Ocp-Apim-Subscription-Key"))
        assertTrue(body(request).contains("A &lt; B &amp; C"))
        assertEquals("audio-24khz-48kbitrate-mono-mp3", request.header("X-Microsoft-OutputFormat"))
    }
    @Test fun googleUsesNativeVoiceAndDecodesBase64() {
        val e = endpoint(SpeechHttpProtocol.GOOGLE_CLOUD)
        val request = SpeechHttpRequest.tts(e, "Hello")
        assertEquals("PRIVATE_TEST_KEY", request.header("x-goog-api-key"))
        assertEquals("chosen-voice", Json.parseToJsonElement(body(request)).jsonObject["voice"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertArrayEquals("audio".toByteArray(), SpeechHttpRequest.audio("""{"audioContent":"YXVkaW8="}""".toByteArray(), e))
    }
    @Test fun deepgramUsesTokenAndVoiceQuery() {
        val request = SpeechHttpRequest.tts(endpoint(SpeechHttpProtocol.DEEPGRAM), "Hello")
        assertEquals("Token PRIVATE_TEST_KEY", request.header("Authorization"))
        assertEquals("chosen-voice", request.url.queryParameter("model"))
        assertEquals("mp3", request.url.queryParameter("encoding"))
    }
    @Test fun customJsonFieldsAndResponsePathsWork() {
        val e = endpoint(SpeechHttpProtocol.CUSTOM_JSON).copy(options = SpeechHttpOptions(protocol = SpeechHttpProtocol.CUSTOM_JSON,
            textField = "utterance", voiceField = "speaker", audioResponse = SpeechAudioResponse.JSON_BASE64, responseAudioPath = "result.audio"))
        val data = Json.parseToJsonElement(body(SpeechHttpRequest.tts(e, "Hello"))).jsonObject
        assertEquals("Hello", data["utterance"]!!.jsonPrimitive.content)
        assertEquals("chosen-voice", data["speaker"]!!.jsonPrimitive.content)
        assertArrayEquals("audio".toByteArray(), SpeechHttpRequest.audio("""{"result":{"audio":"YXVkaW8="}}""".toByteArray(), e))
    }
    @Test fun customHeaderAndNoAuthDoNotAddBearer() {
        val e = endpoint(SpeechHttpProtocol.OPENAI).copy(options = SpeechHttpOptions(auth = SpeechHttpAuth.HEADER, authHeader = "X-Custom", authPrefix = "Token "))
        assertEquals("Token PRIVATE_TEST_KEY", SpeechHttpRequest.tts(e, "Hi").header("X-Custom"))
        assertNull(SpeechHttpRequest.tts(e.copy(options = e.options.copy(auth = SpeechHttpAuth.NONE)), "Hi").header("X-Custom"))
    }
    @Test fun allSttProtocolBodiesAreBuiltFromSameFile() = fixture { file ->
        SpeechHttpProtocol.entries.forEach { protocol ->
            val e = endpoint(protocol, SpeechEndpointRole.STT, "https://speech.example/v1/listen")
            val request = SpeechHttpRequest.stt(e, file)
            assertEquals("POST", request.method)
            assertTrue(request.body!!.contentLength() > 0)
            if(protocol == SpeechHttpProtocol.CUSTOM_RAW) assertEquals("chosen-model", request.url.queryParameter("model"))
        }
    }
    @Test fun elevenSttIsMultipartWithModelIdNotModel() = fixture { file ->
        val request = SpeechHttpRequest.stt(endpoint(SpeechHttpProtocol.ELEVENLABS, SpeechEndpointRole.STT), file)
        assertTrue(body(request).contains("name=\"model_id\""))
        assertFalse(body(request).contains("name=\"model\""))
    }
    @Test fun nativeTranscriptsPreserveSequentialSegments() {
        assertEquals("one two", SpeechHttpRequest.transcript("""{"results":[{"alternatives":[{"transcript":"one"}]},{"alternatives":[{"transcript":"two"}]}]}""",
            endpoint(SpeechHttpProtocol.GOOGLE_CLOUD, SpeechEndpointRole.STT)))
        assertEquals("Azure", SpeechHttpRequest.transcript("""{"NBest":[{"Display":"Azure"}]}""", endpoint(SpeechHttpProtocol.AZURE, SpeechEndpointRole.STT)))
        assertEquals("DG", SpeechHttpRequest.transcript("""{"results":{"channels":[{"alternatives":[{"transcript":"DG"}]}]}}""", endpoint(SpeechHttpProtocol.DEEPGRAM, SpeechEndpointRole.STT)))
    }
    @Test fun emptyTranscriptIsAnError() {
        assertThrows(IllegalArgumentException::class.java) { SpeechHttpRequest.transcript("{}", endpoint(SpeechHttpProtocol.OPENAI)) }
    }
    @Test fun credentialsCannotBeStoredInUrlsOrForwardedToForeignCatalogs() {
        listOf("https://key:secret@speech.example/v1", "https://speech.example/v1?api_key=secret", "https://speech.example/v1#secret").forEach { url ->
            assertThrows(IllegalArgumentException::class.java) { SpeechHttpRequest.validateAddress(url) }
        }
        val e = endpoint(SpeechHttpProtocol.OPENAI).copy(options = SpeechHttpOptions(modelsPath = "https://foreign.example/models"))
        assertThrows(IllegalArgumentException::class.java) { SpeechHttpCatalog.urls(e, false) }
    }
    @Test fun catalogParsesAzureElevenAndCustomNestedStructures() {
        val azure = SpeechHttpCatalog.parse(Json.parseToJsonElement("""[{"ShortName":"ru-RU-TestNeural","DisplayName":"Test","Gender":"Female"}]"""), SpeechHttpOptions(), true)
        assertEquals("ru-RU-TestNeural", azure.single().id)
        val custom = SpeechHttpCatalog.parse(Json.parseToJsonElement("""{"result":{"available":[{"code":"my-model","label":"My model"}]}}"""),
            SpeechHttpOptions(modelsListPath = "result.available", modelIdField = "code", labelField = "label"), false)
        assertEquals("my-model", custom.single().id)
        assertEquals("My model", custom.single().name)
        val eleven = SpeechHttpCatalog.parse(Json.parseToJsonElement("""{"voices":[{"voice_id":"custom-voice","name":"Alice"}]}"""), SpeechHttpOptions(), true)
        assertEquals("custom-voice", eleven.single().id)
    }
    @Test fun catalogPaginationUsesGetAndSameCredential() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"voices":[{"voice_id":"one"}],"has_more":true,"next_page_token":"page2"}"""))
            server.enqueue(MockResponse().setBody("""{"voices":[{"voice_id":"two"}],"has_more":false}"""))
            val e = endpoint(SpeechHttpProtocol.ELEVENLABS, url = server.url("/v1/text-to-speech/{voice}").toString())
            val result = SpeechHttpCatalog().load(e, true)
            assertEquals(listOf("one", "two"), result.options.map { it.id }); assertTrue(result.complete)
            repeat(2) { val request = server.takeRequest(2, TimeUnit.SECONDS)!!
                assertEquals("GET", request.method); assertEquals("PRIVATE_TEST_KEY", request.getHeader("xi-api-key")) }
        } finally { server.shutdown() }
    }
    @Test fun catalogErrorsRetainPartialResultsAndExposeNoResponseSecrets() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"data":[{"id":"one"}],"next_page_token":"two"}"""))
            server.enqueue(MockResponse().setResponseCode(500).setBody("PRIVATE_TEST_KEY"))
            val result = SpeechHttpCatalog().load(endpoint(SpeechHttpProtocol.OPENAI, url = server.url("/v1/audio/speech").toString()), false)
            assertEquals("one", result.options.single().id); assertFalse(result.complete)
            assertEquals("catalog_http_500", result.issue)
        } finally { server.shutdown() }
    }
    @Test fun catalogDoesNotFollowRedirectsWithKey() = runBlocking {
        val origin = MockWebServer(); val foreign = MockWebServer(); origin.start(); foreign.start()
        try {
            origin.enqueue(MockResponse().setResponseCode(302).addHeader("Location", foreign.url("/models")))
            val result = SpeechHttpCatalog().load(endpoint(SpeechHttpProtocol.OPENAI, url = origin.url("/v1/audio/speech").toString()), false)
            assertEquals("catalog_http_302", result.issue); assertEquals(0, foreign.requestCount)
        } finally { origin.shutdown(); foreign.shutdown() }
    }
    @Test fun uiDoesNotOfferModelIdsIgnoredByNativeRequests() {
        assertFalse(SpeechHttpCatalog.canSelectModel(endpoint(SpeechHttpProtocol.AZURE)))
        assertFalse(SpeechHttpCatalog.canSelectModel(endpoint(SpeechHttpProtocol.AZURE, SpeechEndpointRole.STT)))
        assertFalse(SpeechHttpCatalog.canSelectModel(endpoint(SpeechHttpProtocol.GOOGLE_CLOUD)))
        assertTrue(SpeechHttpCatalog.canSelectModel(endpoint(SpeechHttpProtocol.GOOGLE_CLOUD, SpeechEndpointRole.STT)))
        assertTrue(SpeechHttpCatalog.canSelectModel(endpoint(SpeechHttpProtocol.CUSTOM_JSON)))
    }
    @Test fun catalogIdentityIncludesKeyAndCloudflareCredentialsButNeverPrintsThem() {
        val e = endpoint(SpeechHttpProtocol.OPENAI)
        assertNotEquals(SpeechHttpCatalog.target(e), SpeechHttpCatalog.target(e.copy(key = "other")))
        assertNotEquals(SpeechHttpCatalog.target(e), SpeechHttpCatalog.target(e.copy(extraHeaders = mapOf("CF-Access-Client-Secret" to "cf"))))
        assertFalse(e.toString().contains("PRIVATE_TEST_KEY"))
        assertFalse(SpeechHttpCatalog.target(e).contains("PRIVATE_TEST_KEY"))
    }
    @Test fun speechTransportReusesConnectionsBetweenParagraphs() = runBlocking {
        val server = MockWebServer(); server.start()
        val file = File.createTempFile("tts", ".mp3")
        try {
            repeat(2) { server.enqueue(MockResponse().setBody("audio")) }
            val e = endpoint(SpeechHttpProtocol.OPENAI, url = server.url("/v1/audio/speech").toString())
            val tracked = mutableListOf<Boolean>()
            repeat(2) { SpeechHttpTransport().synthesize(e, "paragraph", file) { _, active -> tracked.add(active) } }
            assertEquals(listOf(true, false, true, false), tracked)
            assertEquals(0, server.takeRequest().sequenceNumber)
            assertEquals(1, server.takeRequest().sequenceNumber)
            assertEquals("audio", file.readText())
        } finally { file.delete(); server.shutdown() }
    }
    @Test fun speechTransportDoesNotFollowRedirectsOrExposeErrorBody() = runBlocking {
        val origin = MockWebServer(); val foreign = MockWebServer(); origin.start(); foreign.start()
        val file = File.createTempFile("tts", ".mp3")
        try {
            origin.enqueue(MockResponse().setResponseCode(302).addHeader("Location", foreign.url("/audio")).setBody("PRIVATE_TEST_KEY"))
            val failure = runCatching { SpeechHttpTransport().synthesize(endpoint(SpeechHttpProtocol.OPENAI, url = origin.url("/v1/audio/speech").toString()), "Hello", file) { _, _ -> } }.exceptionOrNull()!!
            assertEquals("TTS HTTP 302", failure.message); assertFalse(file.exists()); assertEquals(0, foreign.requestCount)
        } finally { file.delete(); origin.shutdown(); foreign.shutdown() }
    }
    @Test fun cancellingSpeechClosesCallAndDeletesPartialAudio() = runBlocking {
        val server = MockWebServer(); server.start()
        val file = File.createTempFile("tts", ".mp3")
        try {
            server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
            val e = endpoint(SpeechHttpProtocol.OPENAI, url = server.url("/v1/audio/speech").toString())
            val tracked = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
            val job = launch(Dispatchers.IO) { SpeechHttpTransport().synthesize(e, "Hello", file) { _, active -> tracked.add(active) } }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(3, TimeUnit.SECONDS) })
            withTimeout(5000) { job.cancelAndJoin() }
            assertEquals(listOf(true, false), tracked); assertFalse(file.exists())
        } finally { file.delete(); server.shutdown() }
    }
    @Test fun oversizedTranscriptResponseIsRejectedWithoutLoggingItsContents() = runBlocking {
        val server = MockWebServer(); server.start()
        val file = File.createTempFile("stt", ".wav")
        try {
            file.writeBytes(ByteArray(1024))
            server.enqueue(MockResponse().setBody("x".repeat(4*1024*1024+1)))
            val e = endpoint(SpeechHttpProtocol.OPENAI, SpeechEndpointRole.STT, server.url("/v1/audio/transcriptions").toString())
            val failure = runCatching { SpeechHttpTransport().transcribe(e, file) }.exceptionOrNull()!!
            assertTrue(failure is java.io.IOException); assertTrue(failure.message!!.length < 150)
            assertFalse(failure.message!!.contains("PRIVATE_TEST_KEY"))
        } finally { file.delete(); server.shutdown() }
    }
    @Test fun xttsCatalogDoesNotSwitchServerModelAndPreservesLegacyAuth() {
        val old = VoiceSettings(ttsProvider = TtsProviderType.XTTS_EXTERNAL, xttsExternalUrl = "http://localhost:8020",
            xttsExternalVoice = "Alice", xttsExternalBearerToken = "xtts-key", xttsCfClientSecret = "cf-key")
        val e = SpeechHttpRequest.endpoint(old, SpeechEndpointRole.TTS)
        assertEquals(listOf("/get_models_list"), SpeechHttpCatalog.urls(e, false).map { it.encodedPath })
        assertEquals(listOf("/speakers_list"), SpeechHttpCatalog.urls(e, true).map { it.encodedPath })
        assertEquals("cf-key", e.extraHeaders["CF-Access-Client-Secret"])
        assertEquals("xtts-key", e.key); assertEquals("Alice", e.voice)
    }
    @Test fun liveDraftMergeKeepsUneditedRealtimeAndSecretUpdates() {
        val before = VoiceSettings(openAiTtsKey = "old")
        val draft = before.copy(sttLanguage = "ru-RU")
        val current = before.copy(openAiTtsKey = "new", realtimeProvider = RealtimeVoiceProvider.GEMINI, dictationMode = DictationMode.HOLD_TO_RECORD)
        val result = mergeVoiceDraft(before, draft, current)
        assertEquals("new", result.openAiTtsKey); assertEquals("ru-RU", result.sttLanguage)
        assertEquals(RealtimeVoiceProvider.GEMINI, result.realtimeProvider); assertEquals(DictationMode.HOLD_TO_RECORD, result.dictationMode)
    }
    @Test fun freshRealtimeWorksWithoutMainProviderAndDoesNotInheritItsInstructions() {
        val voice = VoiceSettings()
        val resolved = resolveRealtimeConnection(voice, emptyMap(), "voice-key")!!
        assertEquals("voice-key", resolved.apiKeysRaw); assertEquals("realtime_openai", resolved.providerId)
        assertEquals("", resolved.systemPrompt)
    }
    @Test fun legacyRealtimeProfilesRemainLinked() {
        val profile = Json.decodeFromString<RealtimeVoiceProfile>("""{"connectionId":"my-ai"}""")
        assertEquals(RealtimeCredentialSource.LINKED_PROVIDER, profile.credentialSource)
        val voice = VoiceSettings().withRealtimeProfile(profile)
        val main = ProviderConfig("my-ai", apiKeysRaw = "main-key")
        assertEquals(main, resolveRealtimeConnection(voice, mapOf("my-ai" to main), "voice-key"))
        assertNull(resolveRealtimeConnection(voice, emptyMap(), "voice-key"))
    }
    @Test fun independentRealtimeKeysHaveDifferentStableSlotsAndNoJsonSecret() {
        val slots = RealtimeVoiceProvider.entries.map { it.credentialSlot() }
        assertEquals(4, slots.toSet().size)
        assertTrue(slots.all { it in ConfigurationSyncPolicy.realtimeVoiceSecrets })
        assertTrue(Json { encodeDefaults = true }.encodeToString(VoiceSettings()).contains("INDEPENDENT"))
        assertFalse(Json.encodeToString(VoiceSettings()).contains("apiKeysRaw"))
        val binding = ConfigurationSyncBindings.target(ConfigurationSyncKey(ConfigurationSyncKind.SECRET, slots.first()))
        assertEquals(ConfigurationSyncKey(ConfigurationSyncKind.PREFERENCE, "voice_settings_json"), binding)
    }
    @Test fun ordinarySpeechSaveCannotRestoreOldRealtimeEndpointOrCredentialSource() {
        val stale = VoiceSettings(sttLanguage = "ru-RU", realtimeOpenAi = RealtimeVoiceProfile(endpoint = "wss://old.example/voice"))
        val live = VoiceSettings(realtimeOpenAi = RealtimeVoiceProfile(endpoint = "wss://new.example/voice",
            credentialSource = RealtimeCredentialSource.INDEPENDENT), realtimeProvider = RealtimeVoiceProvider.GEMINI)
        val saved = stale.preserveRealtimeFrom(live)
        assertEquals("ru-RU", saved.sttLanguage)
        assertEquals(live.realtimeOpenAi, saved.realtimeOpenAi)
        assertEquals(live.realtimeProvider, saved.realtimeProvider)
    }
    @Test fun independentCustomCanUseNoAuthWithoutAnAiConnection() {
        val voice = VoiceSettings(realtimeProvider = RealtimeVoiceProvider.CUSTOM).withRealtimeProfile(
            RealtimeVoiceProfile(endpoint = "ws://localhost:8080/voice", model = "mine", auth = RealtimeVoiceAuth.NONE,
                credentialSource = RealtimeCredentialSource.INDEPENDENT))
        val config = resolveRealtimeConnection(voice, emptyMap(), "")!!
        assertEquals("realtime_custom", voice.effectiveRealtimeProfile().connectionId)
        assertEquals("mine", config.modelId)
        assertNull(RealtimeWire(voice.effectiveRealtimeProfile()).request("").header("Authorization"))
    }
}
