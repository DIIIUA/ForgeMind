package com.forgemind.app.llm

import com.forgemind.app.data.model.LlmRole
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ProviderType
import com.forgemind.app.data.model.ReasoningEffort
import com.forgemind.app.data.model.ToolCallInfo
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmProtocolsPolishTests {

    private fun simpleMessages(): List<LlmWireMessage> = listOf(
        LlmWireMessage(role = LlmRole.SYSTEM, content = "You are concise."),
        LlmWireMessage(role = LlmRole.USER, content = "Say hi")
    )

    @Test
    fun `direct OpenAI sends max_completion_tokens by default and never sends reasoning_effort off`() {
        val cfg = ProviderConfig(
            providerId = ProviderType.OPENAI.id,
            baseUrl = "https://api.openai.com/v1",
            apiKeysRaw = "sk-test-key",
            modelId = "gpt-5",
            maxTokens = 2048
        ).withReasoningEffort(ReasoningEffort.OFF)
        val body = OpenAiCompatibleClient.buildRequestBody(
            config = cfg,
            provider = ProviderType.OPENAI,
            messages = simpleMessages(),
            tools = emptyList(),
            includeStreamOptions = true
        )
        assertEquals(2048, body["max_completion_tokens"]?.jsonPrimitive?.intOrNull)
        assertNull("Direct OpenAI must not send legacy max_tokens", body["max_tokens"])
        assertNull("ReasoningEffort.OFF must never serialize reasoning_effort='off'", body["reasoning_effort"])
        assertNull("Reasoning OpenAI model must omit temperature", body["temperature"])
    }

    @Test
    fun `OpenAiCompatibleClient self-heals when provider rejects max_tokens in favor of max_completion_tokens`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(400)
                    .setBody(
                        """{"error":{"message":"Unsupported parameter: 'max_tokens' is not supported with this model. Use 'max_completion_tokens' instead.","type":"invalid_request_error","param":"max_tokens"}}"""
                    )
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody(
                        "data: {\"choices\":[{\"delta\":{\"content\":\"Recovered!\"},\"finish_reason\":null}]}\n\n" +
                            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" +
                            "data: [DONE]\n\n"
                    )
            )
            server.start()

            val cfg = ProviderConfig(
                providerId = "custom_openai_proxy",
                baseUrl = server.url("/v1").toString(),
                apiKeysRaw = "sk-proxy",
                modelId = "gpt-4o",
                maxTokens = 1024
            )
            val events = OpenAiCompatibleClient(OkHttpClient()).streamChat(cfg, simpleMessages(), emptyList()).toList()
            val text = events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text }
            assertEquals("Recovered!", text)
            assertEquals(2, server.requestCount)

            val firstReq = LlmHttpFactory.json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            val secondReq = LlmHttpFactory.json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals(1024, firstReq["max_tokens"]?.jsonPrimitive?.intOrNull)
            assertNull(firstReq["max_completion_tokens"])
            assertEquals(1024, secondReq["max_completion_tokens"]?.jsonPrimitive?.intOrNull)
            assertNull(secondReq["max_tokens"])
        }
    }

    @Test
    fun `OpenAiCompatibleClient transparently delegates to Responses API when model is not a chat model`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(400)
                    .setBody(
                        """{"error":{"message":"This model is only supported in v1/responses and not in v1/chat/completions.","type":"invalid_request_error"}}"""
                    )
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody(
                        "event: response.output_text.delta\n" +
                            "data: {\"type\":\"response.output_text.delta\",\"delta\":\"Via Responses!\"}\n\n" +
                            "event: response.completed\n" +
                            "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\"}}\n\n"
                    )
            )
            server.start()

            val cfg = ProviderConfig(
                providerId = ProviderType.OPENAI.id,
                baseUrl = server.url("/v1").toString(),
                apiKeysRaw = "sk-test",
                modelId = "gpt-5-codex",
                maxTokens = 1024
            )
            val events = OpenAiCompatibleClient(OkHttpClient()).streamChat(cfg, simpleMessages(), emptyList()).toList()
            val text = events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text }
            assertEquals("Via Responses!", text)
            assertEquals(2, server.requestCount)
            assertEquals("/v1/chat/completions", server.takeRequest().path)
            assertEquals("/v1/responses", server.takeRequest().path)
        }
    }

    @Test
    fun `Mistral request normalizes tool_call_id to 9-char Base62 and sends non-null assistant content`() {
        val cfg = ProviderConfig(
            providerId = ProviderType.MISTRAL.id,
            baseUrl = "https://api.mistral.ai/v1",
            apiKeysRaw = "mistral-key",
            modelId = "mistral-large-latest"
        )
        val rawCallId = "call_very-long-uuid-with-dashes-12345"
        val messages = listOf(
            LlmWireMessage(role = LlmRole.USER, content = "Run tool"),
            LlmWireMessage(
                role = LlmRole.ASSISTANT,
                content = "",
                toolCalls = listOf(ToolCallInfo(id = rawCallId, name = "file_read", argumentsJson = """{"path":"a.txt"}"""))
            ),
            LlmWireMessage(role = LlmRole.TOOL, content = "ok", toolCallId = rawCallId, toolName = "file_read")
        )
        val body = OpenAiCompatibleClient.buildRequestBody(
            config = cfg,
            provider = ProviderType.MISTRAL,
            messages = messages,
            tools = emptyList(),
            includeStreamOptions = false
        )
        val wireMsgs = body["messages"]!!.jsonArray
        val assistantMsg = wireMsgs[1].jsonObject
        val toolMsg = wireMsgs[2].jsonObject
        val assistantCallId = assistantMsg["tool_calls"]!!.jsonArray[0].jsonObject["id"]!!.jsonPrimitive.content
        val toolCallId = toolMsg["tool_call_id"]!!.jsonPrimitive.content

        assertEquals(assistantCallId, toolCallId)
        assertTrue("Mistral tool_call_id must match ^[a-zA-Z0-9]{9}$ but was $assistantCallId", Regex("^[a-zA-Z0-9]{9}$").matches(assistantCallId))
        assertEquals("", assistantMsg["content"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun `DeepSeek reasoner replays reasoning_content on assistant tool call turns`() {
        val cfg = ProviderConfig(
            providerId = ProviderType.CUSTOM.id,
            baseUrl = "https://api.deepseek.com/v1",
            apiKeysRaw = "ds-key",
            modelId = "deepseek-reasoner"
        )
        val messages = listOf(
            LlmWireMessage(role = LlmRole.USER, content = "Check"),
            LlmWireMessage(
                role = LlmRole.ASSISTANT,
                content = "",
                reasoningContent = "Need to inspect file first",
                toolCalls = listOf(ToolCallInfo(id = "tc1", name = "file_read", argumentsJson = "{}"))
            ),
            LlmWireMessage(role = LlmRole.TOOL, content = "done", toolCallId = "tc1", toolName = "file_read")
        )
        val body = OpenAiCompatibleClient.buildRequestBody(
            config = cfg,
            provider = ProviderType.CUSTOM,
            messages = messages,
            tools = emptyList(),
            includeStreamOptions = false
        )
        val assistantMsg = body["messages"]!!.jsonArray[1].jsonObject
        assertEquals("Need to inspect file first", assistantMsg["reasoning_content"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun `OpenAiResponsesClient omits reasoning for non-reasoning models and normalizes endpoints`() {
        assertEquals("https://api.openai.com/v1/responses", OpenAiResponsesClient.normalizeResponsesEndpoint("https://api.openai.com/v1"))
        assertEquals("https://proxy.example.com/v2/responses", OpenAiResponsesClient.normalizeResponsesEndpoint("https://proxy.example.com/v2"))
        assertEquals("https://x.ai/openai/responses", OpenAiResponsesClient.normalizeResponsesEndpoint("https://x.ai/openai"))

        val nonReasoningCfg = ProviderConfig(
            providerId = ProviderType.OPENAI.id,
            modelId = "gpt-4o"
        ).withReasoningEffort(ReasoningEffort.HIGH)
        val nonReasoningBody = OpenAiResponsesClient.buildRequestBody(
            config = nonReasoningCfg,
            messages = simpleMessages(),
            tools = emptyList(),
            includeReasoning = true
        )
        assertNull("gpt-4o should not receive reasoning object in Responses API", nonReasoningBody["reasoning"])

        val reasoningCfg = nonReasoningCfg.copy(modelId = "o3-mini")
        val reasoningBody = OpenAiResponsesClient.buildRequestBody(
            config = reasoningCfg,
            messages = simpleMessages(),
            tools = emptyList(),
            includeReasoning = true
        )
        assertEquals("high", reasoningBody["reasoning"]?.jsonObject?.get("effort")?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun `AnthropicClient enables thinking for Claude 4_6 models and respects ReasoningEffort OFF`() {
        val client = AnthropicClient(OkHttpClient())
        val claude46On = ProviderConfig(
            providerId = ProviderType.ANTHROPIC.id,
            modelId = "claude-sonnet-4-6",
            maxTokens = 8192
        ).withReasoningEffort(ReasoningEffort.HIGH)
        val bodyOn = client.buildRequestBody(claude46On, simpleMessages(), emptyList())
        assertEquals("enabled", bodyOn["thinking"]?.jsonObject?.get("type")?.jsonPrimitive?.contentOrNull)
        assertNull("Anthropic extended thinking must omit temperature", bodyOn["temperature"])

        val claude46Off = claude46On.withReasoningEffort(ReasoningEffort.OFF)
        val bodyOff = client.buildRequestBody(claude46Off, simpleMessages(), emptyList())
        assertNull("ReasoningEffort.OFF must disable Anthropic thinking block", bodyOff["thinking"])
    }

    @Test
    fun `GeminiClient preserves 3-arg reflection contract, uses Gemini 3 thinkingLevel, and inlines Gemma system prompt`() {
        val client = GeminiClient(OkHttpClient())
        val reflected = GeminiClient::class.java.getDeclaredMethod(
            "buildRequestBody",
            ProviderConfig::class.java,
            List::class.java,
            List::class.java
        )
        assertNotNull("3-arg buildRequestBody reflection contract must remain intact", reflected)

        val gem3Cfg = ProviderConfig(
            providerId = ProviderType.GEMINI.id,
            modelId = "gemini-3-flash-preview"
        ).withReasoningEffort(ReasoningEffort.HIGH)
        val gem3Body = client.buildRequestBodyInternal(gem3Cfg, simpleMessages(), emptyList())
        val thinkingCfg = gem3Body["generationConfig"]?.jsonObject?.get("thinkingConfig")?.jsonObject
        assertEquals("HIGH", thinkingCfg?.get("thinkingLevel")?.jsonPrimitive?.contentOrNull)

        val gemmaCfg = ProviderConfig(
            providerId = ProviderType.GEMINI.id,
            modelId = "gemma-3-27b-it"
        )
        val gemmaBody = client.buildRequestBodyInternal(gemmaCfg, simpleMessages(), emptyList(), inlineSystemIntoUser = true)
        assertNull("Gemma inline mode must not emit systemInstruction", gemmaBody["systemInstruction"])
        val firstUserText = gemmaBody["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(firstUserText.contains("You are concise."))
    }

    @Test
    fun `OllamaNativeClient respects ReasoningEffort OFF and ContextBudgetRecovery parses output token cap`() {
        val cfgOff = ProviderConfig(
            providerId = ProviderType.OLLAMA.id,
            modelId = "qwen3:8b"
        ).withReasoningEffort(ReasoningEffort.OFF)
        val body = OllamaNativeClient.buildRequestBody(
            config = cfgOff,
            messages = simpleMessages(),
            tools = emptyList(),
            includeThinkFlag = true,
            explicitDisableThink = true
        )
        assertEquals(false, body["think"]?.jsonPrimitive?.booleanOrNull)

        val limit = ContextBudgetRecovery.outputLimit(
            error = "max_tokens: 8192 > 4096 (model supports at most 4096 completion tokens)",
            requested = 8192
        )
        assertNotNull(limit)
        assertTrue(limit!! <= 4096)
    }

    @Test
    fun `OpenAiCompatibleClient caches responses-only fallback to skip repeated chat-completions roundtrips`() = runBlocking {
        OpenAiCompatibleClient.clearEndpointCachesForTest()
        OpenAiResponsesClient.clearEndpointCachesForTest()
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(400)
                    .setBody("""{"error":{"message":"This model is only supported in v1/responses and not in v1/chat/completions."}}""")
            )
            val okResponsesBody = "event: response.output_text.delta\n" +
                "data: {\"type\":\"response.output_text.delta\",\"delta\":\"OK\"}\n\n" +
                "event: response.completed\n" +
                "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\"}}\n\n"
            server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "text/event-stream").setBody(okResponsesBody))
            server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "text/event-stream").setBody(okResponsesBody))
            server.start()

            val cfg = ProviderConfig(
                providerId = ProviderType.OPENAI.id,
                baseUrl = server.url("/v1").toString(),
                apiKeysRaw = "sk-test",
                modelId = "gpt-5-pro-cached",
                maxTokens = 1024
            ).withReasoningEffort(ReasoningEffort.OFF)
            val client = OpenAiCompatibleClient(OkHttpClient())
            val first = client.streamChat(cfg, simpleMessages(), emptyList()).toList()
            assertEquals("OK", first.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text })
            assertEquals(2, server.requestCount)
            assertEquals("/v1/chat/completions", server.takeRequest().path)
            assertEquals("/v1/responses", server.takeRequest().path)

            // Second turn goes directly to /v1/responses without re-sending context to /v1/chat/completions
            val second = client.streamChat(cfg, simpleMessages(), emptyList()).toList()
            assertEquals("OK", second.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text })
            assertEquals(3, server.requestCount)
            assertEquals("/v1/responses", server.takeRequest().path)
        }
    }

    @Test
    fun `OpenAiResponsesClient attaches deterministic prompt_cache_key and falls back cleanly if reasoning summary is rejected`() = runBlocking {
        OpenAiResponsesClient.clearEndpointCachesForTest()
        val keyA = LlmHttpFactory.buildOpenAiPromptCacheKey("session-123", "gpt-5")
        val keyB = LlmHttpFactory.buildOpenAiPromptCacheKey("session-123", "gpt-5")
        val keyC = LlmHttpFactory.buildOpenAiPromptCacheKey("session-456", "gpt-5")
        assertNotNull(keyA)
        assertEquals(keyA, keyB)
        assertTrue(keyA != keyC)

        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(400)
                    .setBody("""{"error":{"message":"Your organization must be verified to generate reasoning summaries."}}""")
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody(
                        "event: response.output_text.delta\n" +
                            "data: {\"type\":\"response.output_text.delta\",\"delta\":\"Answer\"}\n\n" +
                            "event: response.completed\n" +
                            "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\"}}\n\n"
                    )
            )
            server.start()

            val cfg = ProviderConfig(
                providerId = ProviderType.OPENAI.id,
                baseUrl = server.url("/v1").toString(),
                apiKeysRaw = "sk-test",
                modelId = "gpt-5",
                maxTokens = 1024
            ).withReasoningEffort(ReasoningEffort.HIGH)
            val events = kotlinx.coroutines.withContext(RequestSessionContext("session-123")) {
                OpenAiResponsesClient(OkHttpClient()).streamChat(cfg, simpleMessages(), emptyList()).toList()
            }
            assertEquals("Answer", events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text })
            assertEquals(2, server.requestCount)

            val req1 = LlmHttpFactory.json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            val req2 = LlmHttpFactory.json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals(keyA, req1["prompt_cache_key"]?.jsonPrimitive?.contentOrNull)
            assertEquals("auto", req1["reasoning"]?.jsonObject?.get("summary")?.jsonPrimitive?.contentOrNull)
            assertEquals("high", req2["reasoning"]?.jsonObject?.get("effort")?.jsonPrimitive?.contentOrNull)
            assertNull("Retry after summary rejection must drop summary while preserving effort", req2["reasoning"]?.jsonObject?.get("summary"))
            assertEquals(keyA, req2["prompt_cache_key"]?.jsonPrimitive?.contentOrNull)
        }
    }
}
