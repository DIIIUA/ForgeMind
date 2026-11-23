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
    fun creditOutputLimitParsesAffordableAndInFlightSteps() {
        assertEquals(
            1984,
            ContextBudgetRecovery.creditOutputLimit(
                "This request requires more credits, or fewer max_tokens. You requested up to 16384 tokens, but can only afford 2048.",
                16384
            )
        )
        assertEquals(2048, ContextBudgetRecovery.creditOutputLimit(exact402InFlight, 0))
        assertEquals(2048, ContextBudgetRecovery.creditOutputLimit(exact402InFlight, 16384))
        assertEquals(2048, ContextBudgetRecovery.creditOutputLimit(exact402InFlight, 8192))
        assertEquals(1024, ContextBudgetRecovery.creditOutputLimit(exact402InFlight, 4096))
        assertEquals(512, ContextBudgetRecovery.creditOutputLimit(exact402InFlight, 2048))
        assertEquals(256, ContextBudgetRecovery.creditOutputLimit(exact402InFlight, 1024))
        assertEquals(256, ContextBudgetRecovery.creditOutputLimit(exact402InFlight, 512))
        assertTrue(ContextBudgetRecovery.isInFlightBudgetError(402, exact402InFlight))
        assertEquals(120, ContextBudgetRecovery.parseRetryAfterSeconds(null, exact402InFlight))
        assertEquals(45, ContextBudgetRecovery.parseRetryAfterSeconds("45", exact402InFlight))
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
    fun http402CanOnlyAffordRecoversAutomatically() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setResponseCode(402).setBody(
                    """{"error":{"message":"This request requires more credits, or fewer max_tokens. You requested up to 32768 tokens, but can only afford 2048.","code":402}}"""
                )
            )
            server.enqueue(
                MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Recovered\"}}]}\n\ndata: [DONE]\n\n")
            )
            server.start()

            val cfg = ProviderConfig(
                providerId = "custom_openrouter_tosha",
                customDisplayName = "OpenRouter Tosha",
                baseUrl = server.url("/v1").toString(),
                modelId = "nsfw",
                maxTokens = 32768,
                enableThinking = false,
                isUserCreated = true
            )
            val events = OpenAiCompatibleClient().streamChat(
                cfg,
                listOf(LlmWireMessage(LlmRole.USER, "Hello")),
                emptyList()
            ).toList()

            assertFalse(events.any { it is LlmStreamEvent.Error })
            assertEquals("Recovered", events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text })
            val firstReq = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            val secondReq = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals(32768, firstReq["max_tokens"]!!.jsonPrimitive.int)
            assertEquals(1984, secondReq["max_tokens"]!!.jsonPrimitive.int)
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun http402InFlightWithAutoMaxTokensRecoversAndCapsOutput() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(402).setBody(exact402InFlight))
            server.enqueue(
                MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Settled OK\"}}]}\n\ndata: [DONE]\n\n")
            )
            server.start()

            val cfg = ProviderConfig(
                providerId = "custom_openrouter_tosha",
                customDisplayName = "OpenRouter Tosha",
                baseUrl = server.url("/v1").toString(),
                modelId = "nsfw",
                maxTokens = 0,
                enableThinking = false,
                isUserCreated = true
            )
            val events = OpenAiCompatibleClient(
                inFlightWaitCapMs = 200L,
                inFlightProbeIntervalMs = 50L,
                quickRetryBaseMs = 10L
            ).streamChat(
                cfg,
                listOf(LlmWireMessage(LlmRole.USER, "Hello")),
                emptyList()
            ).toList()

            assertFalse(events.any { it is LlmStreamEvent.Error })
            assertEquals("Settled OK", events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text })
            val firstReq = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            val secondReq = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertFalse("max_tokens" in firstReq)
            assertEquals(2048, secondReq["max_tokens"]!!.jsonPrimitive.int)
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun http402InFlightShrinksOutputTrimsHeavyToolsAndWaitsForRetryAfterUntilSettled() = runBlocking {
        MockWebServer().use { server ->
            // 5 consecutive 402 in_flight_budget_exhausted responses -> shrinks 8192->2048->1024->512(no tools)->256 -> waits Retry-After probe -> 6th succeeds
            repeat(5) {
                server.enqueue(MockResponse().setResponseCode(402).setBody(exact402InFlight))
            }
            server.enqueue(
                MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Finally settled\"}}]}\n\ndata: [DONE]\n\n")
            )
            server.start()

            val manyTools = (1..10).map { i -> dummyTool.copy(name = "tool_$i") }
            val cfg = ProviderConfig(
                providerId = "custom_openrouter_tosha",
                customDisplayName = "OpenRouter Tosha",
                baseUrl = server.url("/v1").toString(),
                modelId = "nsfw",
                maxTokens = 8192,
                enableThinking = false,
                isUserCreated = true
            )
            val events = OpenAiCompatibleClient(
                inFlightWaitCapMs = 300L,
                inFlightProbeIntervalMs = 60L,
                quickRetryBaseMs = 5L
            ).streamChat(
                cfg,
                listOf(LlmWireMessage(LlmRole.USER, "Hello")),
                manyTools
            ).toList()

            assertFalse(events.any { it is LlmStreamEvent.Error })
            assertEquals("Finally settled", events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text })
            assertEquals(6, server.requestCount)
            val bodies = List(6) { Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject }
            assertEquals(8192, bodies[0]["max_tokens"]!!.jsonPrimitive.int)
            assertEquals(2048, bodies[1]["max_tokens"]!!.jsonPrimitive.int)
            assertEquals(512, bodies[2]["max_tokens"]!!.jsonPrimitive.int)
            assertFalse("tools" in bodies[2])
            assertEquals(256, bodies[3]["max_tokens"]!!.jsonPrimitive.int)
            assertEquals(256, bodies[4]["max_tokens"]!!.jsonPrimitive.int)
            assertEquals(256, bodies[5]["max_tokens"]!!.jsonPrimitive.int)
        }
    }

    @Test
    fun http402WeightExceedsBudgetShrinksOutputTrimsToolsAndKeepsOnlyLatestImage() = runBlocking {
        withTempImage { img1 ->
            val img2 = img1.copy(id = "img-2", name = "latest.png")
            val weight402 = """{"error":{"message":"Add credits, or reduce max_tokens or prompt size.","code":402,"metadata":{"reason":"weight_exceeds_budget","limit_source":"openrouter_credits"}}}"""
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(402).setBody(weight402))
                server.enqueue(MockResponse().setResponseCode(402).setBody(weight402))
                server.enqueue(
                    MockResponse().setHeader("Content-Type", "text/event-stream")
                        .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Weight OK\"}}]}\n\ndata: [DONE]\n\n")
                )
                server.start()

                val manyTools = (1..10).map { i -> dummyTool.copy(name = "tool_$i") }
                val cfg = ProviderConfig(
                    providerId = "custom_openrouter_tosha",
                    baseUrl = server.url("/v1").toString(),
                    modelId = "nsfw",
                    maxTokens = 8192,
                    enableThinking = false,
                    isUserCreated = true
                )
                val events = OpenAiCompatibleClient(
                    inFlightWaitCapMs = 200L,
                    inFlightProbeIntervalMs = 50L,
                    quickRetryBaseMs = 5L
                ).streamChat(
                    cfg,
                    listOf(
                        LlmWireMessage(LlmRole.USER, "First", attachments = listOf(img1)),
                        LlmWireMessage(LlmRole.ASSISTANT, "Ok"),
                        LlmWireMessage(LlmRole.USER, "Second", attachments = listOf(img2))
                    ),
                    manyTools
                ).toList()

                assertFalse(events.any { it is LlmStreamEvent.Error })
                assertEquals("Weight OK", events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text })
                assertEquals(3, server.requestCount)
                val req1 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                val req2 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                val req3 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                assertEquals(8192, req1["max_tokens"]!!.jsonPrimitive.int)
                assertEquals(2048, req2["max_tokens"]!!.jsonPrimitive.int)
                assertEquals(512, req3["max_tokens"]!!.jsonPrimitive.int)
                assertFalse("tools" in req3)
                // Only 1 latest image kept on compact budget pass (req1 had 2 data:image URIs, req3 has 1)
                assertEquals(2, Regex("\"data:image/").findAll(req1.toString()).count())
                assertEquals(1, Regex("\"data:image/").findAll(req3.toString()).count())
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
