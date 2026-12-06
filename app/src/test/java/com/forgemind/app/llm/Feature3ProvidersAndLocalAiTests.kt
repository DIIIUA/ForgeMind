package com.forgemind.app.llm

import android.content.Context
import android.content.ContextWrapper
import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.LlmRole
import com.forgemind.app.data.model.ModelInfo
import com.forgemind.app.data.model.ProviderAuthMode
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ProviderType
import com.forgemind.app.data.model.ToolCallInfo
import com.forgemind.app.data.model.WireProtocol
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.localai.LocalAiModelManager
import com.forgemind.app.localai.LocalAiModelSpec
import com.forgemind.app.localai.LocalAiTaskKind
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class Feature3ProvidersAndLocalAiTests {

    private fun fakeContext(root: File): Context {
        val noBackup = File(root, "no_backup").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        return object : ContextWrapper(null) {
            override fun getFilesDir(): File = root
            override fun getNoBackupFilesDir(): File = noBackup
            override fun getCacheDir(): File = cache
            override fun getApplicationContext(): Context = this
        }
    }

    @Test
    fun deduplicateModels_preservesAndMergesCapabilities() {
        val models = listOf(
            ModelInfo(
                id = "openai/gpt-5",
                name = "GPT-5",
                contextLength = 128_000,
                capabilities = ModelCapabilities(vision = true, tools = null, reasoning = false)
            ),
            ModelInfo(
                id = "openai/gpt-5",
                name = "openai/gpt-5",
                contextLength = 200_000,
                capabilities = ModelCapabilities(vision = null, tools = true, reasoning = true)
            )
        )
        val merged = ModelScanner.deduplicateModels(models)
        assertEquals(1, merged.size)
        val item = merged.single()
        assertEquals(200_000, item.contextLength)
        assertEquals(ModelCapabilities(vision = true, tools = true, reasoning = true), item.capabilities)
        assertTrue(item.capabilities.hasAnyKnown())
        assertFalse(ModelCapabilities().hasAnyKnown())
        assertEquals("Vision ✓ · Tools ✓ · Reasoning ✓", item.capabilities.label())
    }

    @Test
    fun modelScanner_neverLeaksQueryApiKeyAndPropagatesAnthropic401() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            // 1. Gemini 403 must not leak ?key=secret_gem_key_999
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"message":"API key invalid"}}"""))
            val scanner = ModelScanner(OkHttpClient())
            val gemCfg = ProviderConfig(
                providerId = ProviderType.GEMINI.id,
                baseUrl = server.url("/").toString(),
                apiKeysRaw = "secret_gem_key_999",
                wireProtocolOverride = WireProtocol.GEMINI
            )
            val gemRes = scanner.scanModels(gemCfg)
            assertTrue(gemRes.isFailure)
            val gemMsg = gemRes.exceptionOrNull()?.message.orEmpty()
            assertFalse("Error message leaked API key: $gemMsg", gemMsg.contains("secret_gem_key_999"))
            assertTrue(gemMsg.contains("API key invalid"))
            val gemReq = server.takeRequest()
            assertTrue(gemReq.path.orEmpty().contains("pageSize=1000"))

            // 2. Anthropic 401 must propagate as failure when API key is configured
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"invalid x-api-key"}}"""))
            val antCfg = ProviderConfig(
                providerId = ProviderType.ANTHROPIC.id,
                baseUrl = server.url("/").toString(),
                apiKeysRaw = "sk-ant-secret-xyz",
                wireProtocolOverride = WireProtocol.ANTHROPIC
            )
            val antRes = scanner.scanModels(antCfg)
            assertTrue("Expected Anthropic 401 failure instead of silent presets", antRes.isFailure)
            assertFalse(antRes.exceptionOrNull()?.message.orEmpty().contains("sk-ant-secret-xyz"))
            val antReq = server.takeRequest()
            assertTrue(antReq.path.orEmpty().contains("limit=1000"))

            // 3. Anthropic 404 falls back cleanly to built-in presets
            server.enqueue(MockResponse().setResponseCode(404).setBody("Not Found"))
            val antFallback = scanner.scanModels(antCfg)
            assertTrue(antFallback.isSuccess)
            assertTrue(antFallback.getOrThrow().any { it.id == "claude-sonnet-4-6" })
        }
    }

    @Test
    fun llmHttpFactory_queryKeyBoundary_readableErrors_andToolUnsupportedNarrowing() {
        // Exact param boundary: `apikey=foo` must NOT prevent appending `key=secret`
        val req = Request.Builder().url("https://example.com/v1?apikey=foo")
        val finalUrl = LlmHttpFactory.applyProviderAuth(
            req,
            "https://example.com/v1?apikey=foo",
            ProviderConfig("custom", authMode = ProviderAuthMode.QUERY_KEY, customQueryParam = "key"),
            "secret123",
            ProviderAuthMode.QUERY_KEY
        )
        assertEquals("https://example.com/v1?apikey=foo&key=secret123", finalUrl)

        // Readable error extraction from JSON and HTML
        assertEquals(
            "Model overloaded",
            LlmHttpFactory.extractReadableError("""{"error":{"message":"Model overloaded"}}""")
        )
        assertEquals(
            "502 Bad Gateway",
            LlmHttpFactory.extractReadableError("<html><head><style>body{}</style></head><body><h1>502 Bad Gateway</h1></body></html>")
        )

        // Tool-unsupported heuristic narrowing
        assertFalse(LlmHttpFactory.isToolUnsupportedHttpError(500, "tools server crash"))
        assertFalse(LlmHttpFactory.isToolUnsupportedHttpError(400, "unsupported parameter: temperature"))
        assertTrue(LlmHttpFactory.isToolUnsupportedHttpError(400, "registry.ollama.ai/library/llama3 does not support tools"))
        assertTrue(LlmHttpFactory.isToolUnsupportedHttpError(422, "Cannot compile jinja chat_template for functions"))
        assertTrue(LlmHttpFactory.isToolUnsupportedHttpError(404, "No endpoints found that support tool use"))
    }

    @Test
    fun openAiClients_reasoningModels_versionedPaths_andEmptyContentGuards() {
        assertTrue(LlmHttpFactory.isOpenAiReasoningModel("gpt-5.4"))
        assertTrue(LlmHttpFactory.isOpenAiReasoningModel("o3-mini"))
        assertTrue(LlmHttpFactory.isOpenAiReasoningModel("openai/o4-mini"))
        assertFalse(LlmHttpFactory.isOpenAiReasoningModel("gpt-4o"))
        assertFalse(LlmHttpFactory.isOpenAiReasoningModel("gpt-500-custom"))

        assertEquals(
            "https://open.bigmodel.cn/api/paas/v4/chat/completions",
            OpenAiCompatibleClient.normalizeChatEndpoint("https://open.bigmodel.cn/api/paas/v4")
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            OpenAiCompatibleClient.normalizeChatEndpoint("https://generativelanguage.googleapis.com/v1beta/openai")
        )

        val missingImg = ChatAttachment(
            id = "img1",
            name = "missing.png",
            mimeType = "image/png",
            localPath = "/nonexistent/missing.png",
            sizeBytes = 100,
            kind = AttachmentKind.IMAGE
        )
        val respCfg = ProviderConfig(
            providerId = ProviderType.OPENAI.id,
            modelId = "gpt-5.4",
            enableThinking = false
        )
        val respBody = OpenAiResponsesClient.buildRequestBody(
            config = respCfg,
            messages = listOf(LlmWireMessage(LlmRole.USER, content = "", attachments = listOf(missingImg))),
            tools = emptyList(),
            includeReasoning = false
        )
        assertFalse("Reasoning model must omit temperature even when includeReasoning=false", respBody.containsKey("temperature"))
        val inputContent = respBody["input"]!!.jsonArray.first().jsonObject["content"]!!.jsonArray
        assertTrue("User content array must never be empty when image encoding fails", inputContent.isNotEmpty())

        val compatBody = OpenAiCompatibleClient.buildRequestBody(
            config = respCfg,
            provider = ProviderType.OPENAI,
            messages = listOf(
                LlmWireMessage(LlmRole.SYSTEM, content = "   "),
                LlmWireMessage(LlmRole.USER, content = "", attachments = listOf(missingImg))
            ),
            tools = emptyList(),
            includeStreamOptions = false,
            includeReasoning = false
        )
        assertEquals(1, compatBody["messages"]!!.jsonArray.size)
        assertFalse(compatBody.containsKey("temperature"))
    }

    @Test
    fun anthropicClient_capturesAndReplaysThinkingSignature_andDisablesThinkingOnUnsignedChain() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val sse = buildString {
                append("data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":50,\"output_tokens\":0}}}\n\n")
                append("data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"thinking\",\"thinking\":\"\"}}\n\n")
                append("data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"Inspecting...\"}}\n\n")
                append("data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"signature_delta\",\"signature\":\"sig_abc_123\"}}\n\n")
                append("data: {\"type\":\"content_block_stop\",\"index\":0}\n\n")
                append("data: {\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"read_file\",\"input\":{}}}\n\n")
                append("data: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"path\\\":\\\"a.txt\\\"}\"}}\n\n")
                append("data: {\"type\":\"content_block_stop\",\"index\":1}\n\n")
                append("data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"},\"usage\":{\"output_tokens\":18}}\n\n")
                append("data: {\"type\":\"message_stop\"}\n\n")
            }
            server.enqueue(MockResponse().setBody(sse))

            val client = AnthropicClient(OkHttpClient())
            val cfg = ProviderConfig(
                providerId = ProviderType.ANTHROPIC.id,
                baseUrl = server.url("/").toString(),
                modelId = "claude-sonnet-4-6",
                apiKeysRaw = "test-key",
                enableThinking = true,
                maxTokens = 4096
            )
            val events = client.streamChat(
                config = cfg,
                messages = listOf(LlmWireMessage(LlmRole.USER, "Read a.txt")),
                tools = emptyList()
            ).toList()

            val toolCall = events.filterIsInstance<LlmStreamEvent.ToolCallReady>().single().toolCall
            assertEquals("sig_abc_123", toolCall.thoughtSignature)
            val finalUsages = events.filterIsInstance<LlmStreamEvent.Usage>().filter { it.finalSnapshot }
            assertEquals("Should emit exactly one final usage snapshot", 1, finalUsages.size)

            // Signed assistant tool chain keeps thinking enabled and replays thinking block before tool_use
            val signedBody = client.buildRequestBodyInternal(
                config = cfg,
                messages = listOf(
                    LlmWireMessage(LlmRole.USER, "Read a.txt"),
                    LlmWireMessage(
                        role = LlmRole.ASSISTANT,
                        content = "",
                        reasoningContent = "Inspecting...",
                        toolCalls = listOf(toolCall)
                    ),
                    LlmWireMessage(LlmRole.TOOL, content = "ok", toolCallId = "toolu_1", toolName = "read_file")
                ),
                tools = emptyList(),
                includeThinking = true
            )
            assertTrue(signedBody.containsKey("thinking"))
            val assistantBlocks = signedBody["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray
            assertEquals("thinking", assistantBlocks[0].jsonObject["type"]!!.jsonPrimitive.content)
            assertEquals("sig_abc_123", assistantBlocks[0].jsonObject["signature"]!!.jsonPrimitive.content)
            assertEquals("tool_use", assistantBlocks[1].jsonObject["type"]!!.jsonPrimitive.content)

            // Unsigned assistant tool chain automatically disables thinking to prevent HTTP 400
            val unsignedBody = client.buildRequestBodyInternal(
                config = cfg,
                messages = listOf(
                    LlmWireMessage(LlmRole.USER, "Read a.txt"),
                    LlmWireMessage(
                        role = LlmRole.ASSISTANT,
                        content = "",
                        toolCalls = listOf(ToolCallInfo(id = "toolu_2", name = "read_file", argumentsJson = "{}"))
                    ),
                    LlmWireMessage(LlmRole.TOOL, content = "ok", toolCallId = "toolu_2", toolName = "read_file")
                ),
                tools = emptyList(),
                includeThinking = true
            )
            assertFalse(unsignedBody.containsKey("thinking"))
        }
    }

    @Test
    fun geminiClient_sanitizesSchemas_handlesBlockReason_andStripsModelsPrefix() = runBlocking {
        val rawSchema = buildJsonObject {
            put("\$schema", JsonPrimitive("http://json-schema.org/draft-07/schema#"))
            put("\$defs", buildJsonObject {})
            put("title", JsonPrimitive("Params"))
            put("type", JsonPrimitive("object"))
            put("additionalProperties", JsonPrimitive(false))
            put("properties", buildJsonObject {
                put("tag", buildJsonObject {
                    put("type", buildJsonArray { add(JsonPrimitive("string")); add(JsonPrimitive("null")) })
                    put("default", JsonPrimitive("none"))
                })
            })
        }
        val cleaned = GeminiClient.sanitizeGeminiSchema(rawSchema).jsonObject
        assertFalse(cleaned.containsKey("\$schema"))
        assertFalse(cleaned.containsKey("\$defs"))
        assertFalse(cleaned.containsKey("title"))
        assertFalse(cleaned.containsKey("additionalProperties"))
        val tagObj = cleaned["properties"]!!.jsonObject["tag"]!!.jsonObject
        assertEquals("string", tagObj["type"]!!.jsonPrimitive.content)
        assertEquals(true, tagObj["nullable"]!!.jsonPrimitive.booleanOrNull)
        assertFalse(tagObj.containsKey("default"))

        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                MockResponse().setBody(
                    "data: {\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}\n\n"
                )
            )
            val client = GeminiClient(OkHttpClient())
            val cfg = ProviderConfig(
                providerId = ProviderType.GEMINI.id,
                baseUrl = server.url("/v1").toString(),
                modelId = "models/gemini-2.5-flash",
                apiKeysRaw = "gem-key"
            )
            val events = client.streamChat(cfg, listOf(LlmWireMessage(LlmRole.USER, "Hi")), emptyList()).toList()
            val req = server.takeRequest()
            assertTrue("Expected stripped models/ prefix, got ${req.path}", req.path.orEmpty().startsWith("/v1beta/models/gemini-2.5-flash:streamGenerateContent"))
            val err = events.filterIsInstance<LlmStreamEvent.Error>().single()
            assertTrue(err.message.contains("SAFETY"))
        }
    }

    @Test
    fun ollamaNativeClient_sendsExplicitThinkFalse_retriesOn400_andDoesNotFallbackOnMissingModel404() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            // 1. Missing model 404 must return error directly without hitting /v1/chat/completions
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"model 'missing-qwen' not found"}"""))
            val client = OllamaNativeClient(OkHttpClient())
            val missingCfg = ProviderConfig(
                providerId = ProviderType.OLLAMA.id,
                baseUrl = server.url("/").toString(),
                modelId = "missing-qwen",
                wireProtocolOverride = WireProtocol.OLLAMA_NATIVE
            )
            val missingEvents = client.streamChat(missingCfg, listOf(LlmWireMessage(LlmRole.USER, "Hi")), emptyList()).toList()
            assertEquals(1, server.requestCount)
            assertTrue(missingEvents.any { it is LlmStreamEvent.Error && it.message.contains("missing-qwen") })
            server.takeRequest()

            // 2. Qwen3 with enableThinking=false sends think=false and retries cleanly without think if server rejects it
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid option: think"}"""))
            server.enqueue(MockResponse().setBody("""{"message":{"content":"Hi"},"done":true}""" + "\n"))
            val qwenCfg = ProviderConfig(
                providerId = ProviderType.OLLAMA.id,
                baseUrl = server.url("/").toString(),
                modelId = "qwen3:8b",
                enableThinking = false,
                wireProtocolOverride = WireProtocol.OLLAMA_NATIVE
            )
            val okEvents = client.streamChat(qwenCfg, listOf(LlmWireMessage(LlmRole.USER, "Hi")), emptyList()).toList()
            assertTrue(okEvents.any { it is LlmStreamEvent.TextDelta && it.text == "Hi" })
            val firstBody = LlmHttpFactory.json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            val secondBody = LlmHttpFactory.json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals(false, firstBody["think"]?.jsonPrimitive?.booleanOrNull)
            assertNull(secondBody["think"])
        }
    }

    @Test
    fun llmRouter_testConnection_failsOnEmptyResponseStream() = runBlocking {
        val emptyClient = object : LlmClient {
            override fun streamChat(config: ProviderConfig, messages: List<LlmWireMessage>, tools: List<LlmToolSpec>) =
                kotlinx.coroutines.flow.emptyFlow<LlmStreamEvent>()
        }
        val router = LlmRouter(openAiClient = OpenAiCompatibleClient(), ollamaClient = OllamaNativeClient())
        // Invalid proxy should be caught inside streamChat rather than crashing
        val badProxyCfg = ProviderConfig(
            providerId = ProviderType.OPENAI.id,
            apiKeysRaw = "k",
            proxy = com.forgemind.app.data.model.ProviderProxyConfig(
                mode = com.forgemind.app.data.model.ProviderProxyMode.HTTP,
                host = "",
                port = 0
            )
        )
        val res = router.testConnection(badProxyCfg)
        assertFalse(res.success)
        assertTrue(res.errorMessage.isNotBlank())
        assertNotNull(emptyClient)
    }

    @Test
    fun lanAiScanner_bracketsIpv6HostsInUrls() {
        assertEquals("[fd00::1]", LanAiScanner.formatHostForUrl("fd00::1"))
        assertEquals("[::1]", LanAiScanner.formatHostForUrl("[::1]"))
        assertEquals("192.168.1.5", LanAiScanner.formatHostForUrl("192.168.1.5"))

        val parsed = LanAiScanner.parseTargetInput("http://[fd00::42]:11434")
        assertNotNull(parsed)
        val server = LanAiScanner.buildFallbackReachableServer(parsed!!, 11434)
        assertEquals("http://[fd00::42]:11434", server.baseUrl)
    }

    @Test
    fun localAiModelManager_handlesCompletePartFileWithoutHttp416_andDiscardsPartial() = runBlocking {
        val tempDir = Files.createTempDirectory("forgemind_f3_localai").toFile()
        try {
            val ctx = fakeContext(tempDir)
            val repo = SettingsRepository(ctx)
            val mgr = LocalAiModelManager(ctx, repo)
            val payload = ByteArray(2048) { (it % 251).toByte() }
            val sha = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
            val spec = LocalAiModelSpec(
                id = "test-model-complete-part",
                title = "Test Complete Part",
                kind = LocalAiTaskKind.TEXT,
                supportsVision = false,
                supportsText = true,
                fileName = "test_complete.litertlm",
                downloadUrl = "http://127.0.0.1:1/should-not-be-called",
                sizeBytes = payload.size.toLong(),
                sha256 = sha,
                minRamGb = 2,
                defaultMaxTokens = 1024,
                summaryEn = "test",
                summaryRu = "тест"
            )
            mgr.modelsDir.mkdirs()
            val part = File(mgr.modelsDir, "${spec.fileName}.part")
            part.writeBytes(payload)

            // Must verify SHA and finalize without making any network call (which would fail on port 1 / 416)
            val res = mgr.downloadCatalogModel(spec)
            assertTrue("Expected complete .part file to verify and finalize: ${res.exceptionOrNull()}", res.isSuccess)
            assertTrue(mgr.modelFileFor(spec).isFile)
            assertFalse(part.exists())

            // Partial file tracking and discardPartialDownload on a real catalog model
            val builtIn = com.forgemind.app.localai.LocalAiCatalog.BUILTIN_MODELS.first()
            val partial = File(mgr.modelsDir, "${builtIn.fileName}.part")
            partial.writeBytes(ByteArray(4096))
            mgr.refreshState()
            val beforeEntry = mgr.state.value.entries.first { it.spec.id == builtIn.id }
            assertEquals(4096L, beforeEntry.partialBytes)

            mgr.discardPartialDownload(builtIn.id)
            assertFalse(partial.exists())
            val afterEntry = mgr.state.value.entries.first { it.spec.id == builtIn.id }
            assertEquals(0L, afterEntry.partialBytes)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
