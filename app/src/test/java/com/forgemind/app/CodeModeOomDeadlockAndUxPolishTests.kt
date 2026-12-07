package com.forgemind.app

import com.forgemind.app.agent.AgentEngine
import com.forgemind.app.agent.codemode.CodeModeBridgeLifecycle
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.model.BranchSwitchInfo
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.ContextWindowResolver
import com.forgemind.app.data.model.LlmRole
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ProviderType
import com.forgemind.app.data.model.ToolCallInfo
import com.forgemind.app.data.model.ToolExecutionCard
import com.forgemind.app.data.model.ToolExecutionStatus
import com.forgemind.app.llm.LlmHttpFactory
import com.forgemind.app.llm.ModelScanner
import com.forgemind.app.ui.components.AssistantTurnGrouping
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeModeOomDeadlockAndUxPolishTests {

    @Test
    fun codeModeBridgeClose_boundsHungNativeChildAndUnblocksCaller() = runBlocking {
        val parent = SupervisorJob()
        val bridge = CodeModeBridgeLifecycle.create(Dispatchers.IO + parent)
        val stuckRelease = CompletableDeferred<Unit>()
        try {
            bridge.launch {
                // Simulate a non-cooperative native JNI call that ignores coroutine cancellation.
                withContext(NonCancellable) {
                    stuckRelease.await()
                }
            }
            delay(30L)
            val started = System.currentTimeMillis()
            val drained = CodeModeBridgeLifecycle.close(bridge, graceTimeoutMs = 150L)
            val elapsed = System.currentTimeMillis() - started
            assertFalse("Hung non-cooperative child must not report clean drain", drained)
            assertTrue("Bounded close took too long (${elapsed}ms)", elapsed < 2_000L)
            assertTrue("Caller coroutine must remain active", coroutineContext.isActive)
        } finally {
            stuckRelease.complete(Unit)
            parent.cancel()
        }
    }

    @Test
    fun codeModeBridgeClose_stillAllowsCooperativeChildCheckpointsToFinish() = runBlocking {
        val parent = SupervisorJob()
        val bridge = CodeModeBridgeLifecycle.create(Dispatchers.IO + parent)
        var checkpointFlushed = false
        try {
            val child = bridge.launch {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        delay(25L)
                        checkpointFlushed = true
                    }
                }
            }
            delay(15L)
            val drained = CodeModeBridgeLifecycle.close(bridge, graceTimeoutMs = 1_500L)
            assertTrue("Cooperative child should finish within grace window", drained)
            assertTrue(child.isCompleted)
            assertTrue(checkpointFlushed)
        } finally {
            parent.cancel()
        }
    }

    @Test
    fun assistantTurnGrouping_mergesMultiStepToolRunIntoSingleMessageWithAllCommands() {
        val u1 = ChatMessageEntity(
            id = "u1",
            sessionId = "s1",
            orderIndex = 1,
            role = LlmRole.USER.name,
            content = "Проверь всё окружение"
        )
        val card1 = ToolExecutionCard(
            callId = "c1",
            toolName = "codemode_execute",
            status = ToolExecutionStatus.SUCCESS,
            durationMs = 1200L
        )
        val a1 = ChatMessageEntity(
            id = "a1",
            sessionId = "s1",
            orderIndex = 2,
            role = LlmRole.ASSISTANT.name,
            content = "Проверяю Termux и браузер.",
            thinking = "Step 1 thought",
            toolCallsJson = LlmHttpFactory.json.encodeToString(listOf(ToolCallInfo("c1", "codemode_execute", "{}"))),
            toolCardsJson = LlmHttpFactory.json.encodeToString(listOf(card1)),
            providerId = "openai",
            modelId = "gpt-6.1-terra",
            promptTokens = 5000,
            completionTokens = 120
        )
        val card2 = ToolExecutionCard(
            callId = "c2",
            toolName = "file_read",
            status = ToolExecutionStatus.SUCCESS,
            durationMs = 200L
        )
        val card3 = ToolExecutionCard(
            callId = "c3",
            toolName = "run_command",
            status = ToolExecutionStatus.ERROR,
            resultPreview = "timeout",
            durationMs = 450L
        )
        val att1 = ChatAttachment(
            id = "att1",
            name = "report.txt",
            mimeType = "text/plain",
            localPath = "/tmp/report.txt",
            kind = AttachmentKind.CODE_TEXT
        )
        val a2 = ChatMessageEntity(
            id = "a2",
            sessionId = "s1",
            orderIndex = 4,
            role = LlmRole.ASSISTANT.name,
            content = "",
            thinking = "Step 2 thought",
            toolCallsJson = LlmHttpFactory.json.encodeToString(
                listOf(ToolCallInfo("c2", "file_read", "{}"), ToolCallInfo("c3", "run_command", "{}"))
            ),
            toolCardsJson = LlmHttpFactory.json.encodeToString(listOf(card2, card3)),
            attachmentsJson = LlmHttpFactory.json.encodeToString(listOf(att1)),
            providerId = "openai",
            modelId = "gpt-6.1-terra",
            promptTokens = 7000,
            completionTokens = 80
        )
        val a3 = ChatMessageEntity(
            id = "a3",
            sessionId = "s1",
            orderIndex = 6,
            role = LlmRole.ASSISTANT.name,
            content = "Готово: браузер работает, Termux вернул таймаут.",
            providerId = "openai",
            modelId = "gpt-6.1-terra",
            promptTokens = 9200,
            completionTokens = 210
        )
        val u2 = ChatMessageEntity(
            id = "u2",
            sessionId = "s1",
            orderIndex = 7,
            role = LlmRole.USER.name,
            content = "Спасибо"
        )
        val a4 = ChatMessageEntity(
            id = "a4",
            sessionId = "s1",
            orderIndex = 8,
            role = LlmRole.ASSISTANT.name,
            content = "Пожалуйста!"
        )

        val switches = mapOf(
            "a1" to BranchSwitchInfo(
                parentKey = "u1",
                currentIndex = 1,
                totalCount = 2,
                prevChildId = "a1_alt",
                nextChildId = null
            )
        )

        val turns = AssistantTurnGrouping.group(listOf(u1, a1, a2, a3, u2, a4), switches)
        assertEquals(4, turns.size)
        assertEquals("u1", turns[0].stableKey)
        assertEquals("a1", turns[1].stableKey)
        assertTrue(turns[1].isMergedTurn)
        assertEquals(3, turns[1].messages.size)
        assertTrue(turns[1].containsMessageId("a1"))
        assertTrue(turns[1].containsMessageId("a2"))
        assertTrue(turns[1].containsMessageId("a3"))
        assertEquals("a3", turns[1].tailMessage.id)

        val merged = turns[1].displayMessage
        val mergedCards = LlmHttpFactory.json.decodeFromString<List<ToolExecutionCard>>(merged.toolCardsJson)
        assertEquals(listOf("c1", "c2", "c3"), mergedCards.map { it.callId })
        assertTrue(merged.content.contains("Проверяю Termux и браузер."))
        assertTrue(merged.content.contains("Готово: браузер работает, Termux вернул таймаут."))
        assertTrue(merged.thinking.contains("Step 1 thought"))
        assertTrue(merged.thinking.contains("Step 2 thought"))
        assertEquals(9200, merged.promptTokens)
        assertEquals(410, merged.completionTokens)

        val mergedAtts = LlmHttpFactory.json.decodeFromString<List<ChatAttachment>>(merged.attachmentsJson)
        assertEquals(listOf("att1"), mergedAtts.map { it.id })

        val resolvedSwitch = turns[1].resolveBranchSwitch(switches)
        assertNotNull(resolvedSwitch)
        assertEquals(2, resolvedSwitch!!.totalCount)

        assertEquals("u2", turns[2].stableKey)
        assertEquals("a4", turns[3].stableKey)
        assertFalse(turns[3].isMergedTurn)
    }

    @Test
    fun assistantTurnGrouping_preservesProgressProseInPreambleWhenTerminalStepErrors() {
        val a1 = ChatMessageEntity(
            id = "a1",
            sessionId = "s1",
            orderIndex = 1,
            role = LlmRole.ASSISTANT.name,
            content = "Собрал диагностику, запускаю локальную модель.",
            toolCardsJson = LlmHttpFactory.json.encodeToString(
                listOf(ToolExecutionCard("c1", "codemode_execute", ToolExecutionStatus.ERROR))
            )
        )
        val a2 = ChatMessageEntity(
            id = "a2",
            sessionId = "s1",
            orderIndex = 2,
            role = LlmRole.ASSISTANT.name,
            content = "⚠️ Out of memory",
            isError = true
        )
        val turns = AssistantTurnGrouping.group(listOf(a1, a2))
        assertEquals(1, turns.size)
        assertTrue(turns[0].displayMessage.isError)
        assertEquals("⚠️ Out of memory", turns[0].displayMessage.content)
        assertEquals("Собрал диагностику, запускаю локальную модель.", turns[0].preambleContent)
    }

    @Test
    fun openAiContextWindow_infersModernModelFamiliesAndReadsExtendedServerMetadata() = runBlocking {
        // 1) Updated family inference for OpenAI models (no longer flattened to 200K)
        assertEquals(1_050_000, ContextWindowResolver.inferContextWindow("gpt-6.1-terra", ProviderType.OPENAI))
        assertEquals(1_050_000, ContextWindowResolver.inferContextWindow("gpt-5.4", ProviderType.OPENAI))
        assertEquals(400_000, ContextWindowResolver.inferContextWindow("gpt-5.4-mini", ProviderType.OPENAI))
        assertEquals(400_000, ContextWindowResolver.inferContextWindow("gpt-5", ProviderType.OPENAI))
        assertEquals(400_000, ContextWindowResolver.inferContextWindow("gpt-5-codex", ProviderType.OPENAI))
        assertEquals(1_000_000, ContextWindowResolver.inferContextWindow("gpt-4.1", ProviderType.OPENAI))
        assertEquals(200_000, ContextWindowResolver.inferContextWindow("o3", ProviderType.OPENAI))
        assertEquals(200_000, ContextWindowResolver.inferContextWindow("o4-mini", ProviderType.OPENAI))
        assertEquals(128_000, ContextWindowResolver.inferContextWindow("gpt-4o", ProviderType.OPENAI))
        assertEquals(16_385, ContextWindowResolver.inferContextWindow("gpt-3.5-turbo", ProviderType.OPENAI))

        // 2) Auto mode must not stay stuck on legacy stored 200_000 when resolving cloud models
        val legacyOpenAiCfg = ProviderConfig(
            providerId = ProviderType.OPENAI.id,
            modelId = "gpt-6.1-terra",
            contextWindow = 200_000,
            autoContextWindow = true
        )
        assertEquals(
            1_050_000,
            legacyOpenAiCfg.resolveContextWindowForModel("gpt-6.1-terra", null, preferStoredCurrent = false)
        )
        // Manual override still wins
        val manualCfg = legacyOpenAiCfg.copy(modelContextOverrides = mapOf("gpt-6.1-terra" to 256_000))
        assertEquals(
            256_000,
            manualCfg.resolveContextWindowForModel("gpt-6.1-terra", 1_050_000, preferStoredCurrent = false)
        )

        // 3) Extended metadata parsing from OpenAI-compatible /v1/models payloads
        val payload = """
            {
              "data": [
                { "id": "m-limits", "limits": { "context_window": 512000 } },
                { "id": "m-cap", "capabilities": { "limits": { "max_context_window_tokens": 1050000 } } },
                { "id": "m-input", "max_input_tokens": 400000 },
                { "id": "m-top", "top_provider": { "context_length": 262144 } }
              ]
            }
        """.trimIndent()
        val parsed = ModelScanner.parseOpenAiModelsJson(payload, ProviderType.OPENAI).associateBy { it.id }
        assertEquals(512_000, parsed["m-limits"]?.contextLength)
        assertEquals(1_050_000, parsed["m-cap"]?.contextLength)
        assertEquals(400_000, parsed["m-input"]?.contextLength)
        assertEquals(262_144, parsed["m-top"]?.contextLength)

        // 4) Cloud OpenAI-compatible model detail probe (`GET /v1/models/{id}`)
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"id":"gpt-6.1-terra","context_window":1050000}""")
            )
            server.start()
            val cfg = ProviderConfig(
                providerId = ProviderType.OPENAI.id,
                apiKeysRaw = "sk-test",
                baseUrl = server.url("/v1").toString(),
                modelId = "gpt-6.1-terra"
            )
            val probed = ModelScanner().probeModelContextLength(cfg, "gpt-6.1-terra")
            assertEquals(1_050_000, probed)
            assertEquals("/v1/models/gpt-6.1-terra", server.takeRequest().path)
        }
    }
}
