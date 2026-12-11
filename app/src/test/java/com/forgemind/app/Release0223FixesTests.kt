package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.agent.ContextExclusionPolicy
import com.forgemind.app.agent.HandoffModel
import com.forgemind.app.agent.ModelHandoffPolicy
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.history.ChatHistorySnapshot
import com.forgemind.app.data.history.HistoryMessageHeader
import com.forgemind.app.data.history.HistoryWindow
import com.forgemind.app.data.history.LazyChatHistory
import com.forgemind.app.data.history.LazyHistorySource
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.ContextWindowResolver
import com.forgemind.app.data.model.ProviderAuthMode
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ProviderType
import com.forgemind.app.data.model.SearchSettings
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.llm.AuxiliaryCompletionException
import com.forgemind.app.llm.AuxiliaryCompletionPolicy
import com.forgemind.app.llm.ContextCompactor
import com.forgemind.app.llm.LlmRouter
import com.forgemind.app.llm.OpenAiCompatibleClient
import com.forgemind.app.mcp.ForgeMcpHostServer
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.ui.SessionCreationGuard
import com.forgemind.app.web.WebScraperEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Release0223FixesTests {

    private val openRouterPresetConfig = ProviderConfig(
        providerId = ProviderType.OPENROUTER.id,
        modelId = "@preset/synthetic-compaction",
        maxTokens = 16_000,
        contextWindow = 200_000,
        authMode = ProviderAuthMode.NONE,
        extraBodyJson = "{}"
    )

    private fun sseReply(text: String = "", thinking: String = "", finish: String = "stop"): String =
        "data: " + buildJsonObject {
            put("choices", buildJsonArray {
                add(buildJsonObject {
                    put("delta", buildJsonObject {
                        if (text.isNotEmpty()) put("content", text)
                        if (thinking.isNotEmpty()) put("reasoning", thinking)
                    })
                    put("finish_reason", finish)
                })
            })
        }.toString() + "\n\ndata: [DONE]\n\n"

    private suspend fun withMockRouter(
        replies: List<Pair<Int, String>>,
        block: suspend (LlmRouter, MutableList<JsonObject>) -> Unit
    ) {
        val pending = java.util.ArrayDeque(replies)
        val requests = mutableListOf<JsonObject>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = Buffer()
            checkNotNull(chain.request().body).writeTo(buffer)
            requests += Json.parseToJsonElement(buffer.readUtf8()).jsonObject
            val (code, body) = pending.removeFirst()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("Mock")
                .body(body.toResponseBody("text/event-stream".toMediaType()))
                .build()
        }.build()
        try {
            block(LlmRouter(openAiClient = OpenAiCompatibleClient(client)), requests)
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test
    fun `openrouter compaction retries with provider default when injected reasoning returns HTTP 404`() = runBlocking {
        val err404 = """{"error":{"message":"No endpoints found that can handle the requested parameters.","code":404}}"""
        withMockRouter(listOf(404 to err404, 200 to sseReply("Clean summary after 404 retry"))) { router, requests ->
            val summary = router.completeOnce(
                openRouterPresetConfig,
                "Summarize",
                "Transcript text",
                allowPartial = false,
                purpose = "compaction"
            ).getOrThrow()
            assertEquals("Clean summary after 404 retry", summary)
            assertEquals(2, requests.size)
            assertFalse(requests[0].getValue("reasoning").jsonObject.getValue("enabled").jsonPrimitive.boolean)
            assertFalse(requests[1].containsKey("reasoning"))
        }
    }

    @Test
    fun `openrouter compaction handles blank extraBodyJson and does not loop forever on persistent 404`() = runBlocking {
        val blankExtraCfg = openRouterPresetConfig.copy(extraBodyJson = "")
        val err404 = """{"error":{"message":"No endpoints found for model","code":404}}"""
        withMockRouter(listOf(404 to err404, 404 to err404)) { router, requests ->
            val result = router.completeOnce(
                blankExtraCfg,
                "Summarize",
                "Transcript text",
                allowPartial = false,
                purpose = "compaction"
            )
            assertTrue(result.isFailure)
            assertEquals(2, requests.size)
            assertTrue(requests[0].containsKey("reasoning"))
            assertFalse(requests[1].containsKey("reasoning"))
        }
        assertNull(
            AuxiliaryCompletionPolicy.nextMode(
                "compaction",
                blankExtraCfg,
                AuxiliaryCompletionPolicy.Reasoning.PROVIDER_DEFAULT,
                AuxiliaryCompletionException("Not found", 404, false),
                setOf(AuxiliaryCompletionPolicy.Reasoning.DISABLED, AuxiliaryCompletionPolicy.Reasoning.PROVIDER_DEFAULT)
            )
        )
    }

    @Test
    fun `context compactor scales chunk ceiling on 1M context window and includes provider model on failure`() = runBlocking {
        val largeConfig = ProviderConfig(
            providerId = ProviderType.OPENROUTER.id,
            modelId = "google/gemini-2.5-pro",
            contextWindow = 1_000_000,
            maxTokens = 16_000
        )
        var calls = 0
        val compactor = ContextCompactor(LlmRouter()) { _, _, _ ->
            calls++
            Result.success("Short summary")
        }
        val bigMsg = ChatMessageEntity(
            id = "m1",
            sessionId = "s1",
            orderIndex = 0,
            role = "USER",
            content = "A".repeat(250_000)
        )
        val outcome = compactor.compactMessages(largeConfig, "", listOf(bigMsg))
        assertEquals(1, calls)
        assertEquals("Short summary", outcome.newSummary)

        val failingCompactor = ContextCompactor(LlmRouter()) { _, _, _ ->
            Result.failure(IllegalStateException("HTTP 404"))
        }
        val err = runCatching { failingCompactor.compactMessages(largeConfig, "", listOf(bigMsg)) }.exceptionOrNull()
        assertTrue(err?.message.orEmpty().contains("openrouter/google/gemini-2.5-pro"))
    }

    @Test
    fun `context_compact exposes database mode and keep_messages and guards MCP session context`() = runBlocking {
        val tempDir = Files.createTempDirectory("fm-0223-compact-test").toFile()
        try {
            val fakeCtx = object : ContextWrapper(null) {
                override fun getFilesDir(): File = tempDir
                override fun getApplicationContext() = this
            }
            val bridge = TermuxBridge(fakeCtx)
            val mcpDao = object : McpServerDao {
                private val flow = MutableStateFlow<List<McpServerEntity>>(emptyList())
                override fun observeAll(): Flow<List<McpServerEntity>> = flow
                override suspend fun getAll(): List<McpServerEntity> = emptyList()
                override suspend fun getEnabled(): List<McpServerEntity> = emptyList()
                override suspend fun getById(id: String): McpServerEntity? = null
                override suspend fun upsert(server: McpServerEntity) = Unit
                override suspend fun deleteById(id: String) = Unit
            }
            val snapDao = object : FileSnapshotDao {
                private val flow = MutableStateFlow<List<FileSnapshotEntity>>(emptyList())
                override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> = flow
                override suspend fun getById(id: String): FileSnapshotEntity? = null
                override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> = emptyList()
                override suspend fun upsert(snapshot: FileSnapshotEntity) = Unit
                override suspend fun markRestored(id: String) = Unit
            }
            var captured: Triple<String, String, Int?>? = null
            val registry = AgentToolRegistry(
                workspaceManager = WorkspaceManager(fakeCtx, bridge, snapDao),
                termuxBridge = bridge,
                mcpManager = McpClientManager(mcpDao, bridge, File(tempDir, "chat_files").apply { mkdirs() }),
                webScraper = WebScraperEngine(fakeCtx),
                onCompactContext = { sid, mode, keep ->
                    captured = Triple(sid, mode, keep)
                    Result.success("Compacted $sid in $mode mode (keep=$keep)")
                }
            )
            val settings = AgentSettings(autoApproveAll = true)
            val specs = registry.buildToolSpecs(settings)
            assertEquals(81, specs.size)
            val compactSpec = specs.first { it.name == "context_compact" }
            val props = compactSpec.parametersSchema["properties"]!!.jsonObject
            assertTrue(props.containsKey("mode"))
            assertTrue(props.containsKey("keep_messages"))
            assertTrue(props.containsKey("session_id"))

            val dbResult = registry.execute(
                toolName = "context_compact",
                argsJson = """{"mode":"database","keep_messages":4}""",
                defaultEnv = WorkspaceEnvType.INTERNAL,
                internalProject = "default",
                sessionId = "chat-42",
                messageId = "msg-1",
                agentSettings = settings,
                searchSettings = SearchSettings()
            )
            assertFalse(dbResult.isError)
            assertEquals(Triple("chat-42", "database", 4), captured)

            val mcpNoSession = registry.execute(
                toolName = "context_compact",
                argsJson = """{"mode":"database"}""",
                defaultEnv = WorkspaceEnvType.INTERNAL,
                internalProject = "default",
                sessionId = ForgeMcpHostServer.MCP_HOST_SESSION_ID,
                messageId = "mcp-1",
                agentSettings = settings,
                searchSettings = SearchSettings()
            )
            assertTrue(mcpNoSession.isError)
            assertEquals(ForgeMcpHostServer.ERROR_MCP_SESSION_CONTEXT_REQUIRED, mcpNoSession.errorCode)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `excluded messages never re-enter prompt via ModelHandoff packet and merged assistant bubble excludes tool steps`() {
        val session = ChatSessionEntity("chat", "Task", providerId = "p2", modelId = "m2")
        val cfg = ProviderConfig("p2", modelId = "m2", contextWindow = 32_768)
        val u1 = ChatMessageEntity("u1", "chat", 0, "USER", content = "Keep this user prompt")
        val a1 = ChatMessageEntity(
            "a1", "chat", 1, "ASSISTANT",
            content = "Running tool",
            toolCallsJson = """[{"id":"call_1","name":"run_command","argumentsJson":"{}"}]""",
            providerId = "p1", modelId = "m1"
        )
        val t1 = ChatMessageEntity("t1", "chat", 2, "TOOL", content = "SECRET_TOOL_OUTPUT", toolCallId = "call_1", toolName = "run_command")
        val a2 = ChatMessageEntity("a2", "chat", 3, "ASSISTANT", content = "SECRET_FINAL_ANSWER", providerId = "p1", modelId = "m1")
        val u2 = ChatMessageEntity("u2", "chat", 4, "USER", content = "Next task")

        val all = listOf(u1, a1, t1, a2, u2)
        // Excluding the merged visual assistant bubble (a1 + a2) with wholeTurn=false must also exclude paired tool output t1,
        // while keeping user prompt u1 untouched.
        val bubbleExcluded = ContextExclusionPolicy.affectedGroup(all, setOf("a1", "a2"), "a2", wholeTurn = false)
        assertEquals(setOf("a1", "a2", "t1"), bubbleExcluded)
        assertFalse("u1" in bubbleExcluded)

        // Build a pre-exclusion handoff packet, then exclude a1/t1/a2:
        val preExclusionPacket = ModelHandoffPolicy.create(
            session, cfg, HandoffModel("p1", "m1"), all, null, listOf("run_command"), now = 100
        )
        val handoffEvent = ChatMessageEntity(
            "handoff-1", "chat", 5, "SYSTEM",
            toolName = ModelHandoffPolicy.EVENT_TOOL_NAME,
            content = ModelHandoffPolicy.encode(preExclusionPacket)
        )
        val eligibleAfterExclusion = setOf("u1", "u2")
        assertTrue(ModelHandoffPolicy.isStaleForBranch(preExclusionPacket, eligibleAfterExclusion))
        assertFalse(ModelHandoffPolicy.isStaleForBranch(preExclusionPacket, setOf("u1", "a1", "t1", "a2", "u2")))

        // Even if prompt() is rendered directly with a stale packet, eligibleMessageIds must block excluded refs
        // from being re-injected just because they are missing from includedMessageIds.
        val rendered = ModelHandoffPolicy.prompt(
            event = handoffEvent,
            packet = preExclusionPacket,
            contextTokens = 32_768,
            includeMemoryPreview = false,
            includedMessageIds = setOf("u2"),
            eligibleMessageIds = eligibleAfterExclusion
        )
        assertFalse(rendered.contains("SECRET_TOOL_OUTPUT"))
        assertFalse(rendered.contains("SECRET_FINAL_ANSWER"))
        assertTrue(rendered.contains("Keep this user prompt"))
    }

    @Test
    fun `lazy chat history enforces RAM char cap across sessions and supports trimMemory`() = runBlocking {
        fun makeSnapshot(sid: String, payloadSize: Int): Pair<ChatHistorySnapshot, Map<String, ChatMessageEntity>> {
            val session = ChatSessionEntity(sid, sid)
            val msgs = (0 until 5).map { idx ->
                ChatMessageEntity(
                    id = "$sid-m$idx",
                    sessionId = sid,
                    orderIndex = idx,
                    role = if (idx % 2 == 0) "USER" else "ASSISTANT",
                    content = "X".repeat(payloadSize)
                )
            }
            val headers = msgs.map { m -> HistoryMessageHeader(m, "h-${m.id}", "r1") }
            return ChatHistorySnapshot(session, headers) to msgs.associateBy { it.id }
        }

        val (snapA, bodyA) = makeSnapshot("sA", 10_000)
        val (snapB, bodyB) = makeSnapshot("sB", 10_000)
        val snapshots = mapOf("sA" to snapA, "sB" to snapB)
        val bodies = bodyA + bodyB
        val source = object : LazyHistorySource {
            override fun observe(sessionId: String): Flow<ChatHistorySnapshot?> = flowOf(snapshots[sessionId])
            override suspend fun snapshot(sessionId: String): ChatHistorySnapshot? = snapshots[sessionId]
            override suspend fun hydrate(headers: List<HistoryMessageHeader>): List<ChatMessageEntity> =
                headers.map { bodies.getValue(it.graph.id) }
        }

        val cache = LazyChatHistory(
            source = source,
            maxCachedSessions = 8,
            maxTotalCachedChars = 70_000,
            maxSingleSessionCachedChars = 60_000
        )
        val pageA = cache.observe(HistoryWindow("sA")).first { !it.loading }
        assertEquals(5, pageA.messages.size)
        val charsAfterA = cache.cachedCharCount()
        assertTrue("Expected ~50K cached chars for sA, got $charsAfterA", charsAfterA in 50_000..60_000)
        assertTrue(cache.peekCachedLatestPage("sA") != null)

        // Loading sB (~50K chars) pushes total > 70_000 chars, so sA must be evicted automatically to respect RAM cap.
        val pageB = cache.observe(HistoryWindow("sB")).first { !it.loading }
        assertEquals(5, pageB.messages.size)
        assertTrue("Expected total cached chars <= 70_000 after LRU eviction, got ${cache.cachedCharCount()}", cache.cachedCharCount() <= 70_000)
        assertNull("Older session sA must be evicted when global RAM char budget is exceeded", cache.peekCachedLatestPage("sA"))
        assertTrue("Active session sB must stay warm in cache", cache.peekCachedLatestPage("sB") != null)

        cache.trimMemory(keepSessionId = "sB")
        assertTrue(cache.cachedCharCount() > 0)
        cache.trimMemory(keepSessionId = null)
        assertEquals(0, cache.cachedCharCount())
    }

    @Test
    fun `session creation guard coalesces rapid taps until release`() {
        val guard = SessionCreationGuard()
        assertTrue(guard.tryAcquire())
        assertTrue(guard.isInFlight)
        assertFalse(guard.tryAcquire())
        assertFalse(guard.tryAcquire())
        assertFalse(guard.tryAcquire())
        guard.release()
        assertFalse(guard.isInFlight)
        assertTrue(guard.tryAcquire())
    }

    @Test
    fun `context window resolver includes 2M preset and parses multi-million suffixes up to 16M`() {
        assertTrue(2_000_000 in ContextWindowResolver.PRESET_WINDOWS)
        assertEquals(2_000_000, ContextWindowResolver.inferContextWindow("gemini-exp-2m", ProviderType.OPENROUTER))
        assertEquals(4_000_000, ContextWindowResolver.inferContextWindow("custom-long-4m", ProviderType.CUSTOM))
        assertEquals(16_000_000, ContextWindowResolver.inferContextWindow("lab-model-16m", ProviderType.CUSTOM))
    }
}
