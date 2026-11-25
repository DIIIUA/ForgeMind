package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.llm.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.Base64

class OpenRouterBudgetAndVisionTests {
    private val tinyPngB64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aF4sAAAAASUVORK5CYII="

    private val exact402InFlight = """
        {"error":{"message":"This request would exceed your available credits given your current in-flight requests. Retry after in-flight requests settle, or add credits.","code":402,"metadata":{"reason":"in_flight_budget_exhausted","limit_source":"openrouter_in_flight_budget","headers":{"Retry-After":"120"}}}}
    """.trimIndent()

    private val exact404ImageRouting = """
        {"error":{"message":"No endpoints found that support image input","code":404,"metadata":{"routing_funnel":[{"step":"Initial Endpoints","endpoint_count":8}],"failed_routing_step":"Filter by Image Support"}}}
    """.trimIndent()

    private val dummyTool = LlmToolSpec(
        name = "run_command",
        description = "Run shell command",
        parametersSchema = buildJsonObject {
            put("type", JsonPrimitive("object"))
            put("properties", buildJsonObject {
                put("command", buildJsonObject { put("type", JsonPrimitive("string")) })
            })
        }
    )

    private inline fun withTempImage(block: (ChatAttachment) -> Unit) {
        val file = File.createTempFile("forgemind-vision-test-", ".png")
        try {
            file.writeBytes(Base64.getDecoder().decode(tinyPngB64))
            block(
                ChatAttachment(
                    id = "img-1",
                    name = "photo.png",
                    mimeType = "image/png",
                    localPath = file.absolutePath,
                    sizeBytes = file.length(),
                    kind = AttachmentKind.IMAGE
                )
            )
        } finally {
            file.delete()
        }
    }

    @Test
    fun customOpenRouterProviderIsRecognized() {
        val custom = ProviderConfig(
            providerId = "custom_openrouter_tosha",
            customDisplayName = "OpenRouter Tosha",
            baseUrl = "https://openrouter.ai/api/v1",
            isUserCreated = true
        )
        assertTrue(LlmHttpFactory.isOpenRouterConfig(custom))
        assertFalse(LlmHttpFactory.isOpenRouterConfig(ProviderConfig("custom_local", baseUrl = "http://127.0.0.1:8080/v1", isUserCreated = true)))
    }

    @Test
    fun autoMaxTokensZeroOmitsOutputLimitField() {
        val cfg = ProviderConfig("openrouter", modelId = "test/model", maxTokens = 0, enableThinking = false)
        val compatBody = OpenAiCompatibleClient.buildRequestBody(cfg, ProviderType.OPENROUTER, emptyList(), emptyList(), false)
        assertFalse("max_tokens" in compatBody)
        assertFalse("max_completion_tokens" in compatBody)

        val respBody = OpenAiResponsesClient.buildRequestBody(cfg, emptyList(), emptyList(), false)
        assertFalse("max_output_tokens" in respBody)

        // withReasoningEffort must preserve 0 (Auto) instead of forcing a high manual cap
        assertEquals(0, cfg.withReasoningEffort(ReasoningEffort.HIGH).maxTokens)
    }

    @Test
    fun http402NeverAutoShrinksMaxTokensOrDropsTools() = runBlocking {
        val payloads = listOf(
            exact402InFlight,
            """{"error":{"message":"Prompt tokens limit exceeded: 12401 > 8141.","code":402,"metadata":{"limit_source":"openrouter_credits"}}}""",
            """{"error":{"message":"This request requires more credits, or fewer max_tokens. You requested up to 32768 tokens, but can only afford 2048.","code":402}}""",
            """{"error":{"message":"Add credits, or reduce max_tokens or prompt size.","code":402,"metadata":{"reason":"weight_exceeds_budget","limit_source":"openrouter_credits"}}}"""
        )
        val manyTools = (1..10).map { i -> dummyTool.copy(name = "tool_$i") }

        for (body in payloads) {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(402).setBody(body))
                server.start()

                val cfg = ProviderConfig(
                    providerId = "custom_openrouter_tosha",
                    customDisplayName = "OpenRouter Tosha",
                    baseUrl = server.url("/v1").toString(),
                    modelId = "nsfw",
                    maxTokens = 8192,
                    enableThinking = false,
                    isUserCreated = true
                )
                val events = OpenAiCompatibleClient().streamChat(
                    cfg,
                    listOf(LlmWireMessage(LlmRole.USER, "Hello")),
                    manyTools
                ).toList()

                val err = events.filterIsInstance<LlmStreamEvent.Error>().single()
                assertEquals(402, err.httpCode)
                assertFalse(err.message.contains("пробовали max_tokens"))
                assertEquals(1, server.requestCount)
                val req = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                assertEquals(8192, req["max_tokens"]!!.jsonPrimitive.int)
                assertTrue("tools" in req)
            }

            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(402).setBody(body))
                server.start()

                val cfg = ProviderConfig(
                    providerId = "custom_openrouter_tosha",
                    customDisplayName = "OpenRouter Tosha",
                    baseUrl = server.url("/v1").toString(),
                    modelId = "nsfw",
                    maxTokens = 8192,
                    enableThinking = false,
                    isUserCreated = true
                )
                val events = OpenAiResponsesClient().streamChat(
                    cfg,
                    listOf(LlmWireMessage(LlmRole.USER, "Hello")),
                    manyTools
                ).toList()

                val err = events.filterIsInstance<LlmStreamEvent.Error>().single()
                assertEquals(402, err.httpCode)
                assertFalse(err.message.contains("пробовали max_output_tokens"))
                assertEquals(1, server.requestCount)
                val req = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                assertEquals(8192, req["max_output_tokens"]!!.jsonPrimitive.int)
                assertTrue("tools" in req)
            }
        }
    }

    @Test
    fun http404ImageInputRelaxesRestrictiveProviderFirstKeepingImage() = runBlocking {
        withTempImage { img ->
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(404).setBody(exact404ImageRouting))
                server.enqueue(
                    MockResponse().setHeader("Content-Type", "text/event-stream")
                        .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Saw photo\"}}]}\n\ndata: [DONE]\n\n")
                )
                server.start()

                val cfg = ProviderConfig(
                    providerId = "custom_openrouter_tosha",
                    baseUrl = server.url("/v1").toString(),
                    modelId = "vision-model",
                    enableThinking = false,
                    extraBodyJson = """{"provider":{"only":["text-only-host"],"allow_fallbacks":false}}""",
                    isUserCreated = true
                )
                val events = OpenAiCompatibleClient().streamChat(
                    cfg,
                    listOf(LlmWireMessage(LlmRole.USER, "Describe", attachments = listOf(img))),
                    emptyList()
                ).toList()

                assertFalse(events.any { it is LlmStreamEvent.Error })
                assertEquals("Saw photo", events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text })

                val req1 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                val req2 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                assertTrue("only" in req1["provider"]!!.jsonObject)
                assertFalse("only" in req2["provider"]!!.jsonObject)
                assertEquals(true, req2["provider"]!!.jsonObject["allow_fallbacks"]!!.jsonPrimitive.boolean)
                // Image must still be preserved on stage 1 so official vision endpoint sees it
                assertTrue(req2.toString().contains("image_url"))
                assertEquals(2, server.requestCount)
            }
        }
    }

    @Test
    fun http404ImageInputRetriesWithoutToolsKeepingImageThenFallsBackIfModelHasZeroVisionEndpoints() = runBlocking {
        withTempImage { img ->
            // Case A: official vision endpoint accepts image once native tools filter is lifted
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(404).setBody(exact404ImageRouting))
                server.enqueue(
                    MockResponse().setHeader("Content-Type", "text/event-stream")
                        .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Official vision OK\"}}]}\n\ndata: [DONE]\n\n")
                )
                server.start()

                val cfg = ProviderConfig(
                    providerId = "custom_openrouter_tosha",
                    baseUrl = server.url("/v1").toString(),
                    modelId = "official-vision",
                    enableThinking = false,
                    isUserCreated = true
                )
                val events = OpenAiCompatibleClient().streamChat(
                    cfg,
                    listOf(LlmWireMessage(LlmRole.USER, "Inspect", attachments = listOf(img))),
                    listOf(dummyTool)
                ).toList()

                assertFalse(events.any { it is LlmStreamEvent.Error })
                assertEquals("Official vision OK", events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text })
                val req1 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                val req2 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                assertTrue("tools" in req1)
                assertFalse("tools" in req2)
                assertTrue(req2.toString().contains("image_url"))
            }

            // Case B: model truly has zero vision endpoints -> falls back cleanly to text attachment info and restores tools
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(404).setBody(exact404ImageRouting))
                server.enqueue(MockResponse().setResponseCode(404).setBody(exact404ImageRouting))
                server.enqueue(
                    MockResponse().setHeader("Content-Type", "text/event-stream")
                        .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Text fallback OK\"}}]}\n\ndata: [DONE]\n\n")
                )
                server.start()

                val cfg = ProviderConfig(
                    providerId = "custom_openrouter_tosha",
                    baseUrl = server.url("/v1").toString(),
                    modelId = "nsfw",
                    enableThinking = false,
                    isUserCreated = true
                )
                val events = OpenAiCompatibleClient().streamChat(
                    cfg,
                    listOf(LlmWireMessage(LlmRole.USER, "Inspect", attachments = listOf(img))),
                    listOf(dummyTool)
                ).toList()

                assertFalse(events.any { it is LlmStreamEvent.Error })
                assertEquals("Text fallback OK", events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text })
                val req1 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                val req2 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                val req3 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                assertTrue("tools" in req1 && req1.toString().contains("image_url"))
                assertFalse("tools" in req2)
                assertTrue(req2.toString().contains("image_url"))
                assertTrue("tools" in req3)
                assertFalse(req3.toString().contains("image_url"))
                assertTrue(req3.toString().contains("photo.png"))
            }
        }
    }

    @Test
    fun openRouterGeneratedImagesInDeltaImagesAndArrayContentAreEmittedWithoutTruncation() = runBlocking {
        val dataUrl = "data:image/png;base64,$tinyPngB64"
        MockWebServer().use { server ->
            val sse = buildString {
                append("data: {\"choices\":[{\"delta\":{\"content\":\"Here is your image\",\"images\":[{\"type\":\"image_url\",\"image_url\":{\"url\":\"$dataUrl\"}}]}}]}\n\n")
                append("data: [DONE]\n\n")
            }
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(sse))
            server.start()

            val cfg = ProviderConfig(
                providerId = "openrouter",
                apiKeysRaw = "sk-or-test-key",
                baseUrl = server.url("/v1").toString(),
                modelId = "google/gemini-2.5-flash-image",
                enableThinking = false
            )
            val events = OpenAiCompatibleClient().streamChat(
                cfg,
                listOf(LlmWireMessage(LlmRole.USER, "Draw a pixel")),
                emptyList()
            ).toList()

            assertFalse(events.any { it is LlmStreamEvent.Error })
            assertEquals("Here is your image", events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text })
            val imgs = events.filterIsInstance<LlmStreamEvent.ImageGenerated>()
            assertEquals(1, imgs.size)
            assertEquals(dataUrl, imgs.first().dataOrUrl)
            assertEquals("image/png", imgs.first().mimeType)
        }
    }
}
