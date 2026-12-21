package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.voice.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import okhttp3.*
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.net.*
import java.io.IOException
import java.security.cert.CertificateException
import java.util.Collections
import java.util.concurrent.TimeUnit
import javax.net.ssl.*

class SpeechCatalogDiagnosticsTests {
    private val secret = "CANARY-SECRET-DO-NOT-LOG"
    private val personal = "CANARY-PERSONAL-DO-NOT-LOG"
    private fun endpoint(url: String, options: SpeechHttpOptions = SpeechHttpOptions(protocol = SpeechHttpProtocol.CUSTOM_JSON)) =
        SpeechHttpEndpoint(SpeechEndpointRole.TTS, url, personal, personal, personal, secret, options,
            extraHeaders = mapOf("CF-Access-Client-Id" to "$secret-id", "CF-Access-Client-Secret" to "$secret-secret"))
    private fun events() = Collections.synchronizedList(mutableListOf<CatalogTraceEvent>())
    private fun assertPrivate(events: List<CatalogTraceEvent>) {
        val text = events.joinToString("\n")
        listOf(secret, personal, "Authorization", "CF-Access-Client", "localhost", "127.0.0.1", "private.example").forEach {
            assertFalse("Private data reached diagnostics", text.contains(it, true))
        }
        assertTrue(events.isNotEmpty())
        assertTrue(events.all { it.elapsedMs >= 0 })
    }
    @Test fun traceDtoCannotAcceptArbitraryStringsOrWireObjects() {
        assertTrue(CatalogTraceEvent::class.java.declaredFields.filterNot { it.isSynthetic }.all {
            it.type.isEnum || it.type.isPrimitive || it.type in setOf(java.lang.Integer::class.java, java.lang.Long::class.java, java.lang.Boolean::class.java)
        })
    }
    @Test fun successfulGetCountsEntriesWithoutLoggingRequestOrResponseData() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            for(auth in listOf(SpeechHttpAuth.BEARER, SpeechHttpAuth.CLOUDFLARE_ACCESS)) {
                server.enqueue(MockResponse().setHeader("Content-Type", "application/json; private=$secret")
                    .setHeader("X-Private", secret).setBody("""["$personal"]"""))
                val events = events()
                val e = endpoint(server.url("/speech").toString(), SpeechHttpOptions(protocol = SpeechHttpProtocol.CUSTOM_JSON,
                    auth = auth, voicesPath = "/$personal?note=$secret"))
                val result = SpeechHttpCatalog(SpeechCatalogTrace(events::add)).load(e, true)
                assertEquals(personal, result.options.single().id); assertNull(result.issue)
                val request = server.takeRequest(2, TimeUnit.SECONDS)!!
                assertEquals("GET", request.method)
                if(auth == SpeechHttpAuth.BEARER) assertEquals("Bearer $secret", request.getHeader("Authorization"))
                else assertEquals("$secret-secret", request.getHeader("CF-Access-Client-Secret"))
                assertTrue(events.any { it.stage == CatalogStage.RESPONSE && it.http == 200 && it.mime == CatalogMime.JSON })
                assertTrue(events.any { it.stage == CatalogStage.PARSE && it.count == 1 && it.root == CatalogRoot.ARRAY })
                assertTrue(events.filter { it.route != null }.all { it.route == CatalogRoute.CUSTOM })
                assertPrivate(events)
            }
        } finally { server.shutdown() }
    }
    @Test fun fallbackRoutesAndLastHttpFailureAreVisible() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            repeat(3) { server.enqueue(MockResponse().setResponseCode(404).setBody(secret)) }
            val events = events()
            val result = SpeechHttpCatalog(SpeechCatalogTrace(events::add)).load(endpoint(server.url("/").toString()), true)
            assertEquals("catalog_http_404", result.issue)
            assertEquals(listOf(CatalogRoute.VOICES, CatalogRoute.SPEAKERS_LIST, CatalogRoute.SPEAKERS),
                events.filter { it.stage == CatalogStage.REQUEST }.map { it.route })
            assertEquals(3, events.count { it.stage == CatalogStage.RESPONSE && it.http == 404 })
            assertPrivate(events)
        } finally { server.shutdown() }
    }
    @Test fun authenticationFailureHasStatusButNoBodyOrHeader() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            for(status in listOf(401,403,502)) {
                server.enqueue(MockResponse().setResponseCode(status).setHeader("Content-Type", "text/html")
                    .setBody("$secret $personal"))
                val events = events()
                val result = SpeechHttpCatalog(SpeechCatalogTrace(events::add)).load(endpoint(server.url("/").toString()), false)
                assertEquals("catalog_http_$status", result.issue)
                assertTrue(events.any { it.failure == CatalogFailure.HTTP && it.http == status })
                assertPrivate(events)
            }
        } finally { server.shutdown() }
    }
    @Test fun redirectIsReportedWithoutFollowingOrDisclosingLocation() = runBlocking {
        val server = MockWebServer(); val foreign = MockWebServer(); server.start(); foreign.start()
        try {
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", foreign.url("/$secret/$personal")))
            val events = events()
            val result = SpeechHttpCatalog(SpeechCatalogTrace(events::add)).load(endpoint(server.url("/").toString()), false)
            assertEquals("catalog_http_302", result.issue); assertEquals(0, foreign.requestCount)
            assertPrivate(events)
        } finally { server.shutdown(); foreign.shutdown() }
    }
    @Test fun htmlLoginResponseIsDiagnosedWithoutLoggingItsText() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("<html>$secret $personal</html>"))
            val events = events()
            val result = SpeechHttpCatalog(SpeechCatalogTrace(events::add)).load(endpoint(server.url("/").toString()), true)
            assertEquals("catalog_invalid_json", result.issue)
            assertTrue(events.any { it.mime == CatalogMime.HTML })
            assertTrue(events.any { it.failure == CatalogFailure.INVALID_JSON })
            assertPrivate(events)
        } finally { server.shutdown() }
    }
    @Test fun emptyCatalogAndSchemaMismatchAreNotSilentSuccess() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            for(body in listOf("[]", """{"error":{"message":"$secret"}}""", "true", """{"voices":[]}""")) {
                server.enqueue(MockResponse().setBody(body))
                val events = events()
                val result = SpeechHttpCatalog(SpeechCatalogTrace(events::add)).load(endpoint(server.url("/").toString()), true)
                assertEquals("catalog_empty", result.issue); assertTrue(result.options.isEmpty())
                assertTrue(events.any { it.failure == CatalogFailure.EMPTY }); assertPrivate(events)
            }
        } finally { server.shutdown() }
    }
    @Test fun vendorFilteringCanBeDistinguishedFromEmptyServerResponse() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"data":[{"id":"$personal"}]}"""))
            val events = events()
            val e = endpoint(server.url("/").toString(), SpeechHttpOptions(catalogDialect = SpeechCatalogDialect.OPENAI))
            assertEquals("catalog_empty", SpeechHttpCatalog(SpeechCatalogTrace(events::add)).load(e, false).issue)
            assertTrue(events.any { it.stage == CatalogStage.PARSE && it.count == 0 && it.unfiltered == 1 }); assertPrivate(events)
        } finally { server.shutdown() }
    }
    @Test fun builtInListIsIdentifiedWithoutPretendingThereWasAnHttpCall() = runBlocking {
        val events = events()
        val e = endpoint("https://private.example/$personal", SpeechHttpOptions(catalogDialect = SpeechCatalogDialect.OPENAI))
        val result = SpeechHttpCatalog(SpeechCatalogTrace(events::add), { error("Network should not be used") }).load(e, true)
        assertTrue(result.options.isNotEmpty()); assertTrue(events.any { it.stage == CatalogStage.BUILTIN })
        assertFalse(events.any { it.stage == CatalogStage.REQUEST }); assertPrivate(events)
    }
    @Test fun exceptionClassificationIgnoresMessagesIncludingSpoofedHttpCodes() = runBlocking {
        val cases = listOf(UnknownHostException(secret) to CatalogFailure.DNS,
            ConnectException(secret) to CatalogFailure.CONNECT, SocketTimeoutException(secret) to CatalogFailure.TIMEOUT,
            SSLPeerUnverifiedException(secret) to CatalogFailure.TLS_TRUST,
            SSLHandshakeException(secret) to CatalogFailure.TLS_HANDSHAKE,
            IOException(secret, CertificateException(personal)) to CatalogFailure.TLS_TRUST,
            IOException("catalog_http_401 $secret") to CatalogFailure.NETWORK_IO)
        for((failure, category) in cases) {
            val events = events()
            val result = SpeechHttpCatalog(SpeechCatalogTrace(events::add)) {
                OkHttpClient.Builder().addInterceptor { throw failure }.build()
            }.load(endpoint("https://private.example/"), false)
            assertEquals("catalog_${category.name.lowercase()}", result.issue)
            assertTrue(events.any { it.failure == category }); assertPrivate(events)
        }
    }
    @Test fun invalidConfigCannotExposeAddressOrCredential() = runBlocking {
        val events = events()
        val e = endpoint("https://$secret@private.example/$personal")
        assertEquals("catalog_invalid_config", SpeechHttpCatalog(SpeechCatalogTrace(events::add)).load(e, false).issue)
        assertPrivate(events)
    }
    @Test fun cancellationClosesRequestAndEmitsTerminalMetadataOnly() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val events = events()
            val job = launch(Dispatchers.Default) { SpeechHttpCatalog(SpeechCatalogTrace(events::add)).load(endpoint(server.url("/").toString()), false) }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(3, TimeUnit.SECONDS) })
            job.cancelAndJoin()
            assertTrue(events.any { it.stage == CatalogStage.CANCELLED })
            assertEquals(CatalogStage.FINISH, events.last().stage); assertEquals(false, events.last().complete)
            assertPrivate(events)
        } finally { server.shutdown() }
    }
    @Test fun brokenDiagnosticSinkNeverBreaksCatalogLoading() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setBody("[\"voice\"]"))
            val result = SpeechHttpCatalog(SpeechCatalogTrace { error("broken diagnostic sink") }).load(endpoint(server.url("/").toString()), true)
            assertEquals("voice", result.options.single().id); assertNull(result.issue)
        } finally { server.shutdown() }
    }
    @Test fun pagedPartialResultRetainsEntriesAndLogsOnlyCounts() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"voices":["$personal"],"next_page_token":"$secret"}"""))
            server.enqueue(MockResponse().setResponseCode(500).setBody(secret))
            val events = events()
            val result = SpeechHttpCatalog(SpeechCatalogTrace(events::add)).load(endpoint(server.url("/").toString()), true)
            assertEquals(personal, result.options.single().id); assertFalse(result.complete)
            assertEquals("catalog_http_500", result.issue); assertPrivate(events)
        } finally { server.shutdown() }
    }
    @Test fun selectingDefaultsDoesNotTouchAuthTransportWireOrSynthesisMapping() {
        val old = SpeechHttpOptions(protocol = SpeechHttpProtocol.ELEVENLABS, auth = SpeechHttpAuth.CLOUDFLARE_ACCESS,
            authHeader = secret, authPrefix = secret, transport = SpeechTransport.WEBSOCKET, webSocketPath = personal,
            modelsPath = "/v1/models", voicesPath = "/v2/voices", catalogDialect = SpeechCatalogDialect.OPENAI,
            modelsListPath = "data", voicesListPath = "voices", modelIdField = "custom", voiceIdField = "custom", labelField = "label", textField = "myText")
        assertTrue(SpeechCatalogFormatChange.hasOverrides(old))
        val next = SpeechCatalogFormatChange.apply(old, SpeechHttpProtocol.CUSTOM_JSON, true)
        assertEquals(old, next.copy(protocol = old.protocol, catalogDialect = old.catalogDialect,
            modelsPath = old.modelsPath, voicesPath = old.voicesPath, modelsListPath = old.modelsListPath,
            voicesListPath = old.voicesListPath, modelIdField = old.modelIdField, voiceIdField = old.voiceIdField, labelField = old.labelField))
        assertFalse(SpeechCatalogFormatChange.hasOverrides(next))
        assertEquals(listOf("/models", "/get_models_list"), SpeechHttpCatalog.urls(endpoint("https://private.example/", next), false).map { it.encodedPath })
        assertEquals(listOf("/voices", "/speakers_list", "/speakers"), SpeechHttpCatalog.urls(endpoint("https://private.example/", next), true).map { it.encodedPath })
    }
    @Test fun retainingCustomPathsPreservesAllOtherSettingsExactly() {
        val old = SpeechHttpOptions(modelsPath = "/get_models_list", voicesPath = "/speakers_list", auth = SpeechHttpAuth.BEARER)
        val next = SpeechCatalogFormatChange.apply(old, SpeechHttpProtocol.ELEVENLABS, false)
        assertEquals(old.copy(protocol = SpeechHttpProtocol.ELEVENLABS), next)
        assertEquals("/speakers_list", SpeechHttpCatalog.urls(endpoint("https://private.example/", next), true).single().encodedPath)
    }
    @Test fun unknownRoutesAndMimeTypesAreCollapsedToFixedCategories() {
        assertEquals(CatalogRoute.CUSTOM, SpeechCatalogTrace.route("/$secret/$personal"))
        assertEquals(CatalogMime.OTHER, SpeechCatalogTrace.mime(secret))
        assertEquals(CatalogMime.JSON, SpeechCatalogTrace.mime("application/problem+json; info=$personal"))
    }
    @Test fun customAndOtherWireFormatsIgnoreIncompatibleStoredVendorFiltersWithoutMutatingOptions() {
        val body = Json.parseToJsonElement("[\"$personal\"]")
        for(protocol in SpeechHttpProtocol.entries.filter { it != SpeechHttpProtocol.OPENAI }) {
            for(dialect in listOf(SpeechCatalogDialect.OPENAI, SpeechCatalogDialect.GROQ, SpeechCatalogDialect.VENICE)) {
                val options = SpeechHttpOptions(protocol = protocol, catalogDialect = dialect)
                val e = endpoint("https://private.example/", options)
                assertFalse(SpeechHttpCatalog.isNativeOpenAi(e)); assertFalse(SpeechHttpCatalog.isGroq(e)); assertFalse(SpeechHttpCatalog.isVenice(e))
                assertEquals(personal, SpeechHttpCatalog.parseEndpoint(body, e, false).single().id)
                assertEquals(personal, SpeechHttpCatalog.parseEndpoint(body, e.copy(role = SpeechEndpointRole.STT), false).single().id)
                assertEquals(options, e.options); assertEquals(secret, e.key)
            }
        }
    }
    @Test fun realCustomCatalogWithLegacyOpenAiFlagKeepsOneModelAndAllFifteenVoices() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setBody("[\"$personal\"]"))
            server.enqueue(MockResponse().setBody(kotlinx.serialization.json.JsonArray(List(15) {
                kotlinx.serialization.json.JsonPrimitive("$personal-$it") }).toString()))
            val options = SpeechHttpOptions(protocol = SpeechHttpProtocol.CUSTOM_JSON, catalogDialect = SpeechCatalogDialect.OPENAI,
                auth = SpeechHttpAuth.BEARER, modelsPath = "/get_models_list", voicesPath = "/speakers_list")
            val e = endpoint(server.url("/").toString(), options); val events = events()
            val catalog = SpeechHttpCatalog(SpeechCatalogTrace(events::add))
            val models = catalog.load(e, false); val voices = catalog.load(e, true)
            assertNull(models.issue); assertNull(voices.issue)
            assertEquals(1, models.options.size); assertEquals(15, voices.options.size)
            assertEquals(2, server.requestCount); assertEquals(options, e.options); assertEquals(secret, e.key)
            assertTrue(events.any { it.stage == CatalogStage.PARSE && it.kind == CatalogKind.MODELS && it.count == 1 && it.unfiltered == 1 })
            assertPrivate(events)
        } finally { server.shutdown() }
    }
    @Test fun customVoicesDoNotAccidentallyUseGroqBuiltInListFromOldPreset() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setBody("[\"$personal\"]"))
            val e = endpoint(server.url("/").toString(), SpeechHttpOptions(protocol = SpeechHttpProtocol.CUSTOM_JSON,
                catalogDialect = SpeechCatalogDialect.GROQ, voicesPath = "/speakers_list")).copy(model = "canopylabs/orpheus-v1-english")
            val result = SpeechHttpCatalog().load(e, true)
            assertEquals(personal, result.options.single().id)
            assertEquals(com.forgemind.app.voice.realtime.VoiceCatalogSource.API, result.source)
            assertEquals(1, server.requestCount)
        } finally { server.shutdown() }
    }
    @Test fun compatibleOpenAiVendorFiltersRemainInEffect() {
        val openAi = endpoint("https://private.example/", SpeechHttpOptions(catalogDialect = SpeechCatalogDialect.OPENAI))
        val generic = Json.parseToJsonElement("""{"data":[{"id":"tts-1"},{"id":"text-model"},{"id":"whisper-1"}]}""")
        assertEquals(listOf("tts-1"), SpeechHttpCatalog.parseEndpoint(generic, openAi, false).map { it.id })
        assertEquals(listOf("whisper-1"), SpeechHttpCatalog.parseEndpoint(generic, openAi.copy(role = SpeechEndpointRole.STT), false).map { it.id })
        val groq = openAi.copy(options = openAi.options.copy(catalogDialect = SpeechCatalogDialect.GROQ))
        val groqBody = Json.parseToJsonElement("""{"data":[{"id":"canopylabs/orpheus-v1-english"},{"id":"text-model"}]}""")
        assertEquals(listOf("canopylabs/orpheus-v1-english"), SpeechHttpCatalog.parseEndpoint(groqBody, groq, false).map { it.id })
        val venice = openAi.copy(options = openAi.options.copy(catalogDialect = SpeechCatalogDialect.VENICE))
        val veniceBody = Json.parseToJsonElement("""{"data":[{"id":"speech","type":"tts"},{"id":"text-model","type":"text"}]}""")
        assertEquals(listOf("speech"), SpeechHttpCatalog.parseEndpoint(veniceBody, venice, false).map { it.id })
    }
    @Test fun choosingAnotherFormatPreservesCustomPathsAndCredentialsButClearsStaleVendorFilter() {
        val old = SpeechHttpOptions(protocol = SpeechHttpProtocol.OPENAI, catalogDialect = SpeechCatalogDialect.OPENAI,
            auth = SpeechHttpAuth.CLOUDFLARE_ACCESS, authHeader = secret, authPrefix = secret,
            modelsPath = "/get_models_list", voicesPath = "/speakers_list", modelsListPath = "result", modelIdField = "code",
            transport = SpeechTransport.WEBSOCKET, webSocketPath = "/my-wire")
        val next = SpeechCatalogFormatChange.apply(old, SpeechHttpProtocol.CUSTOM_JSON, false)
        assertEquals(old.copy(protocol = SpeechHttpProtocol.CUSTOM_JSON, catalogDialect = SpeechCatalogDialect.AUTO), next)
    }
    @Test fun keepingSameFormatDoesNotResetIntentionalVendorPreset() {
        val old = SpeechHttpOptions(catalogDialect = SpeechCatalogDialect.GROQ, auth = SpeechHttpAuth.BEARER)
        assertEquals(old, SpeechCatalogFormatChange.apply(old, old.protocol, false))
    }
    @Test fun legacyNativeXttsConnectionReadsCustomCatalogDespitePreviousOpenAiPreset() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setBody("[\"$personal\"]"))
            val settings = VoiceSettings(ttsProvider = TtsProviderType.XTTS_EXTERNAL,
                xttsExternalUrl = server.url("/").toString(), xttsExternalBearerToken = secret,
                ttsHttp = SpeechHttpOptions(catalogDialect = SpeechCatalogDialect.OPENAI, auth = SpeechHttpAuth.BEARER))
            val e = SpeechHttpRequest.endpoint(settings, SpeechEndpointRole.TTS)
            assertEquals(SpeechHttpProtocol.CUSTOM_JSON, e.options.protocol)
            assertEquals(personal, SpeechHttpCatalog().load(e, false).options.single().id)
            assertEquals(SpeechCatalogDialect.OPENAI, settings.ttsHttp.catalogDialect)
            assertEquals(secret, settings.xttsExternalBearerToken)
        } finally { server.shutdown() }
    }
}
