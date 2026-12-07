package com.forgemind.app

import com.forgemind.app.data.model.ProviderAuthMode
import com.forgemind.app.data.model.ProviderCategory
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.WireProtocol
import com.forgemind.app.llm.CustomHeadersParser
import com.forgemind.app.llm.LlmHttpFactory
import com.forgemind.app.llm.LlmRouter
import com.forgemind.app.llm.ModelScanner
import com.forgemind.app.llm.ProviderConfigImporter
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomHeadersAndProviderImportTests {

    @Test
    fun parsesMultilineSpacedJsonCustomHeadersWithoutTruncation() {
        val raw = """
            {
              "CF-Access-Client-Id": "demo-client-id.access",
              "CF-Access-Client-Secret": "demo-secret-value-123456"
            }
        """.trimIndent()
        val parsed = CustomHeadersParser.parse(raw)
        assertTrue(parsed.isValid)
        assertEquals(CustomHeadersParser.DetectedFormat.JSON, parsed.format)
        assertEquals(2, parsed.headers.size)
        assertEquals("demo-client-id.access", parsed.headers["CF-Access-Client-Id"])
        assertEquals("demo-secret-value-123456", parsed.headers["CF-Access-Client-Secret"])

        // Verify OkHttp builder actually receives both headers from multiline JSON
        val reqBuilder = Request.Builder().url("https://ollama.example.dev/v1/models")
        LlmHttpFactory.applyCustomHeaders(reqBuilder, raw)
        val built = reqBuilder.build()
        assertEquals("demo-client-id.access", built.header("CF-Access-Client-Id"))
        assertEquals("demo-secret-value-123456", built.header("CF-Access-Client-Secret"))
    }

    @Test
    fun parsesSmartQuotesTrailingCommasAndUnbracedFragments() {
        val smartJson = """
            {
              “CF-Access-Client-Id”: “abc.access”,
              “CF-Access-Client-Secret”: “sec-xyz”,
            }
        """.trimIndent()
        val res1 = CustomHeadersParser.parse(smartJson)
        assertTrue(res1.isValid)
        assertEquals("abc.access", res1.headers["CF-Access-Client-Id"])
        assertEquals("sec-xyz", res1.headers["CF-Access-Client-Secret"])

        val fragment = """
            "customHeaders": {
              "CF-Access-Client-Id": "frag-id.access",
              "CF-Access-Client-Secret": "frag-secret"
            }
        """.trimIndent()
        val res2 = CustomHeadersParser.parse(fragment)
        assertTrue(res2.isValid)
        assertEquals(CustomHeadersParser.DetectedFormat.WRAPPED_JSON, res2.format)
        assertEquals("frag-id.access", res2.headers["CF-Access-Client-Id"])
        assertEquals("frag-secret", res2.headers["CF-Access-Client-Secret"])
    }

    @Test
    fun parsesPlainHeaderLinesAndCurlFlags() {
        val lines = """
            # Cloudflare Access
            CF-Access-Client-Id: line-id.access
            CF-Access-Client-Secret: line-secret-999
        """.trimIndent()
        val rLines = CustomHeadersParser.parse(lines)
        assertTrue(rLines.isValid)
        assertEquals(CustomHeadersParser.DetectedFormat.HEADER_LINES, rLines.format)
        assertEquals("line-id.access", rLines.headers["CF-Access-Client-Id"])
        assertEquals("line-secret-999", rLines.headers["CF-Access-Client-Secret"])

        val curl = """curl https://ollama.example.dev/v1/models -H "CF-Access-Client-Id: curl-id.access" -H 'CF-Access-Client-Secret: curl-secret'"""
        val rCurl = CustomHeadersParser.parse(curl)
        assertTrue(rCurl.isValid)
        assertEquals(CustomHeadersParser.DetectedFormat.CURL_FLAGS, rCurl.format)
        assertEquals("curl-id.access", rCurl.headers["CF-Access-Client-Id"])
        assertEquals("curl-secret", rCurl.headers["CF-Access-Client-Secret"])
    }

    @Test
    fun rejectsMalformedJsonAndInvalidHeaderNamesClearly() {
        val missingBrace = """{"CF-Access-Client-Id": "abc""""
        assertFalse(CustomHeadersParser.parse(missingBrace).isValid)

        val jsonArray = """["CF-Access-Client-Id"]"""
        assertFalse(CustomHeadersParser.parse(jsonArray).isValid)

        val badName = """{"Bad Header Name": "123"}"""
        assertFalse(CustomHeadersParser.parse(badName).isValid)
    }

    @Test
    fun importsNestedCloudflareOllamaSecretsConfigCleanly() {
        val sampleConfig = """
            {
              "hostname": "https://ollama.example.dev",
              "antigravity_add_model": {
                "provider": "ollama",
                "apiFormat": "openai",
                "apiUrl": "https://ollama.example.dev/v1/chat/completions",
                "apiKey": "",
                "customHeaders": {
                  "CF-Access-Client-Id": "test-id.access",
                  "CF-Access-Client-Secret": "test-secret-000000"
                }
              }
            }
        """.trimIndent()

        // Headers parser can also extract customHeaders directly if user pastes whole file into headers box
        val hdrRes = CustomHeadersParser.parse(sampleConfig)
        assertTrue(hdrRes.isValid)
        assertEquals("test-id.access", hdrRes.headers["CF-Access-Client-Id"])
        assertEquals("test-secret-000000", hdrRes.headers["CF-Access-Client-Secret"])

        // Provider importer builds a normalized OpenAI-compatible config with NONE auth & both headers
        val draft = ProviderConfigImporter.parse(sampleConfig).getOrThrow()
        assertEquals("https://ollama.example.dev/v1", draft.baseUrl)
        assertFalse(draft.rawEndpointUrl)
        assertEquals(WireProtocol.OPENAI_COMPAT, draft.wireProtocol)
        assertEquals(ProviderAuthMode.NONE, draft.authMode)
        assertEquals("Ollama · ollama.example.dev", draft.displayName)
        assertEquals(2, draft.customHeaders.size)

        val cfg = ProviderConfigImporter.toProviderConfig(draft)
        assertEquals(ProviderCategory.CUSTOM, cfg.effectiveCategory())
        assertFalse(cfg.requiresApiKey())
        assertTrue(cfg.isReadyForUse())
    }

    @Test
    fun importsCurlCommandWithBearerAndCustomHeaders() {
        val curl = """
            curl -X POST https://api.example.org/v1/chat/completions \
              -H "Authorization: Bearer sk-test-token-123" \
              -H "CF-Access-Client-Id: id-77.access" \
              -d '{"model":"my-model-8b","messages":[]}'
        """.trimIndent()
        val draft = ProviderConfigImporter.parse(curl).getOrThrow()
        assertEquals("https://api.example.org/v1", draft.baseUrl)
        assertEquals("sk-test-token-123", draft.apiKey)
        assertEquals(ProviderAuthMode.BEARER, draft.authMode)
        assertEquals("my-model-8b", draft.modelId)
        assertEquals("id-77.access", draft.customHeaders["CF-Access-Client-Id"])
        assertFalse(draft.customHeaders.containsKey("Authorization"))
    }

    @Test
    fun ollamaTagsParserReadsContextLengthAndHints() {
        val tagsJson = """
            {
              "models": [
                {
                  "name": "dolphin-llama3:latest",
                  "details": {
                    "parameter_size": "8B",
                    "quantization_level": "Q4_0",
                    "context_length": 8192
                  }
                }
              ]
            }
        """.trimIndent()
        val models = ModelScanner.parseOllamaTagsModels(tagsJson)
        assertEquals(1, models.size)
        assertEquals("dolphin-llama3:latest", models[0].id)
        assertEquals(8192, models[0].contextLength)
        assertEquals("8B · Q4_0", models[0].pricingHint)
    }

    @Test
    fun detectsCloudflareAccessHtmlGateAndRedactsHeaderSecrets() {
        val cfHtml = "<!DOCTYPE html><html><head><title>Sign in ・ Cloudflare Access</title></head><body>cloudflareaccess.com</body></html>"
        assertTrue(ModelScanner.isCloudflareAccessHtmlGate(200, "text/html; charset=utf-8", cfHtml))
        assertFalse(ModelScanner.isCloudflareAccessHtmlGate(200, "application/json", """{"data":[]}"""))

        val cfg = ProviderConfig(
            providerId = "custom_cf",
            customHeadersJson = """{"CF-Access-Client-Id":"pub.access","CF-Access-Client-Secret":"super-secret-token-98765"}"""
        )
        val redacted = ModelScanner.redactSecrets(cfg, "Failed with header super-secret-token-98765")
        assertFalse(redacted.contains("super-secret-token-98765"))
        assertTrue(redacted.contains("[redacted]"))
    }

    @Test
    fun routerTestConnectionFailsFastOnMalformedCustomHeadersJson() = runTest {
        val router = LlmRouter()
        val badCfg = ProviderConfig(
            providerId = "custom_bad",
            baseUrl = "https://127.0.0.1:1/v1",
            modelId = "test",
            authMode = ProviderAuthMode.NONE,
            customHeadersJson = """{"CF-Access-Client-Id": "unclosed"""
        )
        val res = router.testConnection(badCfg)
        assertFalse(res.success)
        assertTrue(res.errorMessage.contains("Custom Headers JSON", ignoreCase = true))
    }

    @Test
    fun openAiCompatScannerSendsMultilineCustomHeadersAndEnrichesOllamaContext() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.getHeader("CF-Access-Client-Id") != "mock-id.access" ||
                    request.getHeader("CF-Access-Client-Secret") != "mock-secret-123"
                ) {
                    return MockResponse()
                        .setResponseCode(403)
                        .setHeader("Content-Type", "text/html")
                        .setBody("<html><body>Cloudflare Access</body></html>")
                }
                return when (request.path) {
                    "/v1/models" -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"object":"list","data":[{"id":"dolphin-llama3:latest","object":"model"}]}""")
                    "/api/tags" -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"models":[{"name":"dolphin-llama3:latest","details":{"parameter_size":"8B","quantization_level":"Q4_0","context_length":8192}}]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val base = server.url("/v1").toString().trimEnd('/')
            val cfg = ProviderConfig(
                providerId = "custom_ollama_cf",
                baseUrl = base,
                modelId = "",
                isUserCreated = true,
                categoryOverride = ProviderCategory.CUSTOM,
                wireProtocolOverride = WireProtocol.OPENAI_COMPAT,
                authMode = ProviderAuthMode.NONE,
                customHeadersJson = "{\n  \"CF-Access-Client-Id\": \"mock-id.access\",\n  \"CF-Access-Client-Secret\": \"mock-secret-123\"\n}"
            )
            val scanner = ModelScanner(OkHttpClient())
            val models = scanner.scanModels(cfg).getOrThrow()
            val m = models.firstOrNull { it.id == "dolphin-llama3:latest" }
            assertNotNull("Expected dolphin-llama3:latest in scanned models", m)
            assertEquals(8192, m!!.contextLength)
            assertEquals("8B · Q4_0", m.pricingHint)
        } finally {
            server.shutdown()
        }
    }
}
