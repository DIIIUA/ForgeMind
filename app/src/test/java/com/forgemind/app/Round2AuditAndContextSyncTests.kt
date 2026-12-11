package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.agent.ModelCapabilityObservations
import com.forgemind.app.agent.ModelHandoffPolicy
import com.forgemind.app.agent.ToolRunOutput
import com.forgemind.app.agent.codemode.CodeModeAuditEvent
import com.forgemind.app.agent.codemode.CodeModeAuditStore
import com.forgemind.app.bridge.CommandTaskBackend
import com.forgemind.app.bridge.CommandTaskProcess
import com.forgemind.app.bridge.CommandTaskRecord
import com.forgemind.app.bridge.CommandTaskStore
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.ContextWindowResolver
import com.forgemind.app.data.model.ModelInfo
import com.forgemind.app.data.model.ProviderCategory
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.SearchSettings
import com.forgemind.app.data.model.WireProtocol
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.llm.ModelScanner
import com.forgemind.app.web.AgentBrowserController
import com.forgemind.app.web.WebScraperEngine
import com.forgemind.app.mcp.McpClientManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Round2AuditAndContextSyncTests {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemoryMcpDao : McpServerDao {
        private val flow = MutableStateFlow<List<McpServerEntity>>(emptyList())
        override fun observeAll(): Flow<List<McpServerEntity>> = flow
        override suspend fun getAll(): List<McpServerEntity> = emptyList()
        override suspend fun getEnabled(): List<McpServerEntity> = emptyList()
        override suspend fun getById(id: String): McpServerEntity? = null
        override suspend fun upsert(server: McpServerEntity) = Unit
        override suspend fun deleteById(id: String) = Unit
    }

    private class InMemorySnapshotDao : FileSnapshotDao {
        val list = mutableListOf<FileSnapshotEntity>()
        private val flow = MutableStateFlow<List<FileSnapshotEntity>>(emptyList())
        override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> = flow
        override suspend fun getById(id: String): FileSnapshotEntity? = list.firstOrNull { it.id == id }
        override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> =
            list.filter { it.sessionId == sessionId }.takeLast(limit).reversed()
        override suspend fun upsert(snapshot: FileSnapshotEntity) {
            list.removeAll { it.id == snapshot.id }
            list += snapshot
            flow.value = list.toList()
        }
        override suspend fun markRestored(id: String) {
            val idx = list.indexOfFirst { it.id == id }
            if (idx >= 0) list[idx] = list[idx].copy(restored = true)
        }
    }

    private data class RegistryHarness(
        val rootDir: File,
        val wm: WorkspaceManager,
        val snapDao: InMemorySnapshotDao,
        val reg: AgentToolRegistry
    )

    private fun buildRegistryHarness(): RegistryHarness {
        val rootDir = tempFolder.newFolder("wm-${System.nanoTime()}")
        val ctx = object : ContextWrapper(null) {
            override fun getFilesDir(): File = rootDir
            override fun getCacheDir(): File = File(rootDir, "cache").apply { mkdirs() }
        }
        val snapDao = InMemorySnapshotDao()
        val bridge = TermuxBridge(ctx)
        val wm = WorkspaceManager(ctx, bridge, snapDao)
        val mcp = McpClientManager(InMemoryMcpDao(), bridge, wm.chatFilesDir)
        val reg = AgentToolRegistry(
            workspaceManager = wm,
            termuxBridge = bridge,
            mcpManager = mcp,
            webScraper = WebScraperEngine(ctx),
            codeModeAuditStore = CodeModeAuditStore(File(rootDir, "codemode-audit"))
        )
        return RegistryHarness(rootDir, wm, snapDao, reg)
    }

    private suspend fun AgentToolRegistry.runInternal(name: String, argsJson: String, sessionId: String = "s1"): ToolRunOutput =
        execute(
            toolName = name,
            argsJson = argsJson,
            defaultEnv = WorkspaceEnvType.INTERNAL,
            internalProject = "default",
            sessionId = sessionId,
            messageId = "m1",
            agentSettings = AgentSettings(autoSnapshotBeforeEdit = true),
            searchSettings = SearchSettings()
        )

    @Test
    fun emptyChatNeverShowsNearContextLimitEvenWhenMaxTokensEqualsWindow() {
        // E.g. Ollama 8K model with default maxTokens=8192 or 16384 in a brand new empty chat (0 tokens)
        assertEquals(4_096, ContextWindowResolver.effectiveOutputReserve(maxTokens = 8_192, contextWindow = 8_192))
        assertEquals(4_096, ContextWindowResolver.effectiveOutputReserve(maxTokens = 0, contextWindow = 8_192))
        assertFalse(ContextWindowResolver.isNearContextLimit(usedTokens = 0, maxTokens = 8_192, contextWindow = 8_192))
        assertFalse(ContextWindowResolver.isNearContextLimit(usedTokens = 0, maxTokens = 32_768, contextWindow = 8_192))
        assertFalse(ContextWindowResolver.isNearContextLimit(usedTokens = 1_000, maxTokens = 8_192, contextWindow = 8_192))
        assertTrue(ContextWindowResolver.isNearContextLimit(usedTokens = 4_000, maxTokens = 8_192, contextWindow = 8_192))

        // Handoff policy also must not warn about compaction on an empty chat
        val cfg = ProviderConfig(providerId = "ollama", modelId = "dolphin-llama3:latest", contextWindow = 8_192, maxTokens = 8_192)
        val emptySession = ChatSessionEntity(id = "empty", title = "New", providerId = "ollama", modelId = "dolphin-llama3:latest", estimatedContextTokens = 0)
        val packet = ModelHandoffPolicy.create(
            session = emptySession,
            config = cfg,
            from = com.forgemind.app.agent.HandoffModel("openai", "gpt-5"),
            messages = emptyList(),
            task = null,
            tools = listOf("file_read")
        )
        assertFalse("context_may_need_compaction" in packet.concerns)
    }

    @Test
    fun modelCapabilityObservationsRetainPerModelContextLengthForEngineResolution() {
        val obs = ModelCapabilityObservations()
        val cfg = ProviderConfig(
            providerId = "openrouter",
            baseUrl = "https://openrouter.ai/api/v1",
            modelId = "model-a",
            contextWindow = 32_768,
            autoContextWindow = true
        )
        obs.remember(
            cfg,
            listOf(
                ModelInfo("model-a", "Model A", contextLength = 32_768),
                ModelInfo("model-b", "Model B", contextLength = 262_144)
            )
        )
        assertEquals(32_768, obs.contextLength(cfg, "model-a"))
        assertEquals(262_144, obs.contextLength(cfg, "model-b"))
        assertEquals(262_144, cfg.resolveContextWindowForModel("model-b", obs.contextLength(cfg, "model-b"), preferStoredCurrent = false))
    }

    @Test
    fun probeModelContextLengthProbesOllamaEndpointsForCustomCloudflareHost() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/v1/models/dolphin-llama3%3Alatest" -> MockResponse().setResponseCode(404)
                    "/api/tags" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"models":[{"name":"dolphin-llama3:latest"}]}""")
                    "/api/show" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"model_info":{"llama.context_length":8192}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val base = server.url("/v1").toString().trimEnd('/')
            val cfg = ProviderConfig(
                providerId = "custom_cf_ollama",
                baseUrl = base,
                modelId = "dolphin-llama3:latest",
                categoryOverride = ProviderCategory.CUSTOM,
                wireProtocolOverride = WireProtocol.OPENAI_COMPAT,
                contextWindow = 128_000,
                autoContextWindow = true
            )
            val probed = ModelScanner().probeModelContextLength(cfg, "dolphin-llama3:latest")
            assertEquals(8_192, probed)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun snapshotRestoreGuardsDivergedEditsAndCreatesPreRestoreBackup() = runTest {
        val (_, wm, snapDao, reg) = buildRegistryHarness()
        // Version A
        val writeA = reg.runInternal("file_write", """{"path":"demo.txt","content":"version-A"}""")
        assertFalse(writeA.isError)
        // Version A -> B (produces snapshot snapAB)
        val editB = reg.runInternal("file_edit", """{"path":"demo.txt","old_string":"version-A","new_string":"version-B"}""")
        assertFalse(editB.isError)
        val snapAB = editB.structuredData?.get("snapshot_id")?.jsonPrimitive?.content
        assertNotNull(snapAB)

        // Newer Version C written after B
        val writeC = reg.runInternal("file_write", """{"path":"demo.txt","content":"version-C-newer"}""")
        assertFalse(writeC.isError)
        val shaC = writeC.structuredData?.get("sha256")?.jsonPrimitive?.content
        assertNotNull(shaC)

        // Default restore of snapAB MUST reject with RESTORE_CONFLICT and preserve C!
        val conflict = reg.runInternal("snapshot_restore", """{"snapshot_id":"$snapAB"}""")
        assertTrue(conflict.isError)
        assertEquals("RESTORE_CONFLICT", conflict.errorCode)
        assertEquals("RESTORE_CONFLICT", conflict.structuredData?.get("error_code")?.jsonPrimitive?.content)
        val fileOnDisk = File(wm.getInternalProjectDir("default"), "demo.txt")
        assertEquals("version-C-newer", fileOnDisk.readText())

        // Wrong expected_current_sha256 also rejects with RESTORE_CONFLICT
        val badSha = reg.runInternal("snapshot_restore", """{"snapshot_id":"$snapAB","expected_current_sha256":"0000"}""")
        assertTrue(badSha.isError)
        assertEquals("RESTORE_CONFLICT", badSha.errorCode)
        assertEquals("version-C-newer", fileOnDisk.readText())

        // Passing exact expected_current_sha256 acknowledges C, restores A, and creates a pre-restore backup snapshot!
        val countBefore = snapDao.list.size
        val okRestore = reg.runInternal("snapshot_restore", """{"snapshot_id":"$snapAB","expected_current_sha256":"$shaC"}""")
        assertFalse(okRestore.text, okRestore.isError)
        assertEquals("version-A", fileOnDisk.readText())
        val preRestoreId = okRestore.structuredData?.get("pre_restore_snapshot_id")?.jsonPrimitive?.content
        assertNotNull(preRestoreId)
        assertEquals(countBefore + 1, snapDao.list.size)
        val backupSnap = snapDao.getById(preRestoreId!!)
        assertEquals("version-C-newer", backupSnap?.previousContent)
    }

    @Test
    fun fileWriteAndAppendEnforceExpectedSha256AndAbsentGuard() = runTest {
        val (_, _, _, reg) = buildRegistryHarness()
        val created = reg.runInternal("file_write", """{"path":"guard.txt","content":"v1","expected_sha256":"absent"}""")
        assertFalse(created.text, created.isError)
        val sha1 = created.structuredData?.get("sha256")?.jsonPrimitive?.content!!

        // Create-only guard blocks overwriting existing file
        val blockedCreate = reg.runInternal("file_write", """{"path":"guard.txt","content":"v2","expected_sha256":"absent"}""")
        assertTrue(blockedCreate.isError)
        assertEquals("SHA256_MISMATCH", blockedCreate.errorCode)

        // Wrong SHA blocks file_write and file_append
        val badWrite = reg.runInternal("file_write", """{"path":"guard.txt","content":"v2","expected_sha256":"deadbeef"}""")
        assertTrue(badWrite.isError)
        assertEquals("SHA256_MISMATCH", badWrite.errorCode)

        val badAppend = reg.runInternal("file_append", """{"path":"guard.txt","text":"line2","expected_sha256":"deadbeef"}""")
        assertTrue(badAppend.isError)
        assertEquals("SHA256_MISMATCH", badAppend.errorCode)

        // Matching SHA succeeds for file_append
        val goodAppend = reg.runInternal("file_append", """{"path":"guard.txt","text":"line2","expected_sha256":"$sha1"}""")
        assertFalse(goodAppend.text, goodAppend.isError)
    }

    @Test
    fun codeModeAuditStorePaginatesAll18ChildEventsWithLimit2WithoutDuplicatesOrGaps() {
        val store = CodeModeAuditStore(tempFolder.newFolder("cm-audit-paging"))
        val expectedIds = (1..18).map { idx -> "cm-ev-${idx.toString().padStart(2, '0')}" }
        expectedIds.forEachIndexed { i, id ->
            store.append(
                CodeModeAuditEvent(
                    id = id,
                    sessionId = "s-page",
                    parentExecutionId = "exec-1",
                    callIndex = i + 1,
                    toolName = "file_read",
                    category = "files",
                    ok = true,
                    isError = false,
                    createdAt = 1_000L + i * 10L,
                    preview = "read #$i"
                )
            )
        }
        val visited = mutableListOf<String>()
        var cursor: String? = null
        var pages = 0
        do {
            val page = store.queryPage(
                sessionId = "s-page",
                category = "files",
                onlyErrors = false,
                limit = 2,
                beforeChildId = cursor
            )
            pages++
            assertTrue("Expected non-empty page #$pages", page.events.isNotEmpty())
            assertTrue(page.events.size <= 2)
            visited.addAll(0, page.events.map { it.id })
            cursor = if (page.hasMore) page.events.first().id else null
        } while (cursor != null && pages < 20)

        assertEquals(9, pages)
        assertEquals(18, visited.size)
        assertEquals(expectedIds, visited)

        // Foreign / unknown cursor must fail instead of silently restarting from newest
        val bad = runCatching { store.queryPage(sessionId = "s-page", limit = 2, beforeChildId = "non-existent") }
        assertTrue(bad.isFailure)
    }

    @Test
    fun searchCodebaseSupportsPathGlobExcludeAndStableCursorPagination() = runTest {
        val (_, _, _, reg) = buildRegistryHarness()
        reg.runInternal("file_write", """{"path":"projA/a.kt","content":"needle 1\nneedle 2"}""")
        reg.runInternal("file_write", """{"path":"projA/b.kt","content":"needle 3"}""")
        reg.runInternal("file_write", """{"path":"projA/ignore.txt","content":"needle ignored by glob"}""")
        reg.runInternal("file_write", """{"path":"projA/skip/c.kt","content":"needle excluded"}""")
        reg.runInternal("file_write", """{"path":"projB/d.kt","content":"needle outside path"}""")

        val page1 = reg.runInternal(
            "search_codebase",
            """{"query":"needle","path":"projA","glob":"*.kt","exclude":"skip","max_results":2,"cursor":0}"""
        )
        assertFalse(page1.text, page1.isError)
        assertEquals(2, page1.structuredData?.get("count")?.jsonPrimitive?.int)
        assertTrue(page1.structuredData?.get("has_more")?.jsonPrimitive?.boolean == true)
        val nextCur = page1.structuredData?.get("next_cursor")?.jsonPrimitive?.int
        assertEquals(2, nextCur)
        assertFalse(page1.text.contains("projB"))
        assertFalse(page1.text.contains("ignore.txt"))
        assertFalse(page1.text.contains("skip/c.kt"))

        val page2 = reg.runInternal(
            "search_codebase",
            """{"query":"needle","path":"projA","glob":"*.kt","exclude":"skip","max_results":2,"cursor":$nextCur}"""
        )
        assertFalse(page2.text, page2.isError)
        assertEquals(1, page2.structuredData?.get("count")?.jsonPrimitive?.int)
        assertFalse(page2.structuredData?.get("has_more")?.jsonPrimitive?.boolean == true)
        assertTrue(page2.text.contains("projA/b.kt:1"))
    }

    @Test
    fun commandTaskProcessHandlesUtf8BoundariesAndStoreSupportsOperationId() {
        val file = tempFolder.newFile("utf8-live.log")
        val payload = "Привет 🌍\nEND\n".toByteArray(Charsets.UTF_8)
        file.writeBytes(payload)

        // Mid-UTF-8 byte offset=1 warns and aligns without emitting U+FFFD
        val misaligned = CommandTaskProcess.readSinceSafe(file, offset = 1L, maxBytes = 8000, holdIncompleteTail = false)
        assertFalse(misaligned.text.contains('\uFFFD'))
        assertTrue(misaligned.text.startsWith("ривет 🌍"))
        assertNotNull(misaligned.warning)

        // Live split multi-byte UTF-8 write holds back trailing partial bytes until completed
        val liveFile = tempFolder.newFile("utf8-split.log")
        val prefix = "OK ".toByteArray(Charsets.UTF_8)
        val emoji = "🌍".toByteArray(Charsets.UTF_8)
        liveFile.writeBytes(prefix + emoji.copyOfRange(0, 2))
        val part1 = CommandTaskProcess.readSinceSafe(liveFile, offset = 0L, maxBytes = 8000, holdIncompleteTail = true)
        assertEquals("OK ", part1.text)
        assertEquals(prefix.size.toLong(), part1.nextOffset)
        liveFile.appendBytes(emoji.copyOfRange(2, 4) + "\n".toByteArray(Charsets.UTF_8))
        val part2 = CommandTaskProcess.readSinceSafe(liveFile, offset = part1.nextOffset, maxBytes = 8000, holdIncompleteTail = true)
        assertEquals("🌍\n", part2.text)

        // CommandTaskStore operationId lookup + command fingerprint
        val store = CommandTaskStore(tempFolder.newFolder("cmd-tasks-opid"))
        val fp1 = CommandTaskStore.computeCommandFingerprint("echo hi", "internal", "/tmp", null)
        val fp2 = CommandTaskStore.computeCommandFingerprint("echo bye", "internal", "/tmp", null)
        assertTrue(fp1 != fp2)
        val rec = store.create(
            backend = CommandTaskBackend.EMBEDDED,
            pid = "1234",
            logFile = file.absolutePath,
            workDir = "/tmp",
            operationId = "op-deploy-1",
            commandFingerprint = fp1
        )
        val found = store.findByOperationId("op-deploy-1")
        assertNotNull(found)
        assertEquals(rec.id, found?.id)
        assertEquals(fp1, found?.commandFingerprint)
        assertNull(store.findByOperationId("op-unknown"))
    }

    @Test
    fun browserOriginNormalizationAndWorkspaceCleanupScopeWorkSafely() = runTest {
        assertEquals("http://127.0.0.1:8080", AgentBrowserController.normalizeOrigin("http://127.0.0.1:8080/page?a=1"))
        assertEquals("https://example.com", AgentBrowserController.normalizeOrigin("https://EXAMPLE.COM:443/path"))
        assertEquals("about:blank", AgentBrowserController.normalizeOrigin(""))

        val (_, wm, _, reg) = buildRegistryHarness()
        val tempSub = File(wm.getInternalProjectDir("default"), "${WorkspaceManager.TEMP_ROOT_REL}/audit_round2").apply { mkdirs() }
        File(tempSub, "sample.txt").writeText("hello")

        // Path traversal must be rejected
        val badCleanup = reg.runInternal("agent_workspace_status", """{"cleanup_scope":"../secret"}""")
        assertTrue(badCleanup.isError)
        assertEquals("INVALID_CLEANUP_SCOPE", badCleanup.errorCode)
        assertTrue(tempSub.exists())

        // Dry run keeps files intact
        val dryCleanup = reg.runInternal("agent_workspace_status", """{"cleanup_scope":"audit_round2","cleanup_dry_run":true}""")
        assertFalse(dryCleanup.text, dryCleanup.isError)
        assertTrue(tempSub.exists())

        // Real cleanup removes only _temp/audit_round2
        val realCleanup = reg.runInternal("agent_workspace_status", """{"cleanup_scope":"audit_round2"}""")
        assertFalse(realCleanup.text, realCleanup.isError)
        assertFalse(tempSub.exists())
        assertTrue(realCleanup.structuredData?.get("cleanup")?.jsonObject?.get("removed_temp_entries")?.jsonPrimitive?.int!! >= 1)
    }

    @Test
    fun browserBatchPreflightRejects101StepsBeforeExecutionAndSchemaInvariantHolds() = runTest {
        val (_, _, _, reg) = buildRegistryHarness()
        assertEquals(86, reg.permissionToolSpecs().size)
        val specs = reg.buildToolSpecs(AgentSettings())
        val batchSpec = specs.first { it.name == "browser_agent_batch" }
        val props = batchSpec.parametersSchema["properties"]?.jsonObject
        assertNotNull(props?.get("allow_partial"))
        assertNotNull(props?.get("expected_origin"))
        val actSpec = specs.first { it.name == "browser_agent_act" }
        assertNotNull(actSpec.parametersSchema["properties"]?.jsonObject?.get("expected_origin"))
        val screenSpec = specs.first { it.name == "screen_act_tag" }
        assertNotNull(screenSpec.parametersSchema["properties"]?.jsonObject?.get("expected_package"))
        assertNotNull(screenSpec.parametersSchema["properties"]?.jsonObject?.get("expected_window"))

        // 101 steps with default allow_partial=false MUST reject upfront with BATCH_LIMIT_EXCEEDED and executed=0
        val stepsJson = (1..101).joinToString(",") { """{"action":"wait","value":"1"}""" }
        val rejected = reg.runInternal("browser_agent_batch", """{"steps":[$stepsJson]}""")
        assertTrue(rejected.isError)
        assertEquals("BATCH_LIMIT_EXCEEDED", rejected.errorCode)
        assertEquals(101, rejected.structuredData?.get("requested")?.jsonPrimitive?.int)
        assertEquals(100, rejected.structuredData?.get("limit")?.jsonPrimitive?.int)
        assertEquals(0, rejected.structuredData?.get("executed")?.jsonPrimitive?.int)
        assertEquals(101, rejected.structuredData?.get("skipped")?.jsonPrimitive?.int)

        // Verify terminal_open_tab close action & agent_workspace_status close_terminal_tab_ids
        val termSpec = specs.first { it.name == "terminal_open_tab" }
        val termProps = termSpec.parametersSchema["properties"]?.jsonObject
        assertNotNull(termProps?.get("action"))
        assertNotNull(termProps?.get("tab_id"))
        val wsSpec = specs.first { it.name == "agent_workspace_status" }
        assertNotNull(wsSpec.parametersSchema["properties"]?.jsonObject?.get("close_terminal_tab_ids"))
    }

    @Test
    fun cancelledCommandTaskNeverReportsExitCodeZero() = runTest {
        val store = CommandTaskStore(tempFolder.newFolder("cmd-cancel-norm"))
        val rec = store.create(CommandTaskBackend.EMBEDDED, "999", "/tmp/log", "/tmp")
        store.markCancelled(rec.id)
        val controller = com.forgemind.app.bridge.CommandTaskController(
            store = store,
            inspect = { t, _ ->
                com.forgemind.app.bridge.CommandTaskSnapshot(
                    taskId = t.id,
                    state = com.forgemind.app.bridge.CommandTaskState.CANCELLED,
                    exitCode = 0, // raw status=0 despite cancel
                    output = "KeyboardInterrupt",
                    backend = t.backend,
                    workDir = t.workDir
                )
            },
            stop = { com.forgemind.app.bridge.CommandTaskStopResult.STOPPED }
        )
        val snap = controller.status(rec.id)
        assertEquals(com.forgemind.app.bridge.CommandTaskState.CANCELLED, snap.state)
        assertNull("Spurious raw exitCode=0 on CANCELLED must become null", snap.exitCode)
        assertNull("Spurious raw processExitCode=0 on CANCELLED must become null", snap.processExitCode)
        assertTrue(snap.cancelled)
        assertEquals("owner_cancel", snap.terminationReason)

        // Real non-zero signal exit code (e.g. 130/137) is preserved cleanly
        val realSignalController = com.forgemind.app.bridge.CommandTaskController(
            store = store,
            inspect = { t, _ ->
                com.forgemind.app.bridge.CommandTaskSnapshot(
                    taskId = t.id,
                    state = com.forgemind.app.bridge.CommandTaskState.CANCELLED,
                    exitCode = 130,
                    processExitCode = 130,
                    terminationSignal = "SIGINT",
                    terminationReason = "owner_cancel",
                    output = "KeyboardInterrupt",
                    backend = t.backend,
                    workDir = t.workDir
                )
            },
            stop = { com.forgemind.app.bridge.CommandTaskStopResult.STOPPED }
        )
        val signalSnap = realSignalController.status(rec.id)
        assertEquals(130, signalSnap.exitCode)
        assertEquals(130, signalSnap.processExitCode)
        assertEquals("SIGINT", signalSnap.terminationSignal)
        assertEquals("owner_cancel", signalSnap.terminationReason)
    }

    @Test
    fun fileReadPaginatesLargeFilesOnCompleteLineBoundariesWithCursors() = runTest {
        val (_, _, _, reg) = buildRegistryHarness()
        val lines = (1..25).map { i -> "line-${i.toString().padStart(2, '0')}: " + "a".repeat(55) }
        val fullContent = lines.joinToString("\n")
        val written = reg.runInternal("file_write", """{"path":"big.txt","content":"$fullContent"}""")
        assertFalse(written.text, written.isError)
        val expectedSha = written.structuredData?.get("sha256")?.jsonPrimitive?.content!!

        val collectedLines = mutableListOf<String>()
        var nextOffset: Int? = 1
        var pages = 0
        var sawCharCap = false
        while (nextOffset != null && pages < 20) {
            pages++
            val res = reg.runInternal("file_read", """{"path":"big.txt","offset_line":$nextOffset,"limit_lines":100,"max_chars":500}""")
            assertFalse(res.text, res.isError)
            val data = res.structuredData!!
            assertEquals(expectedSha, data["sha256"]?.jsonPrimitive?.content)
            assertEquals(25, data["total_lines"]?.jsonPrimitive?.int)
            if (data["truncated_by_char_budget"]?.jsonPrimitive?.boolean == true) sawCharCap = true
            val bodyLines = res.text.lineSequence()
                .filter { it.matches(Regex("^\\d+\\| .*")) }
                .map { it.substringAfter("| ") }
                .toList()
            assertEquals(data["returned_lines"]?.jsonPrimitive?.int, bodyLines.size)
            collectedLines += bodyLines
            val hasMore = data["has_more"]?.jsonPrimitive?.boolean == true
            nextOffset = if (hasMore) data["next_offset_line"]?.jsonPrimitive?.int else null
        }
        assertTrue("Expected multi-page read under max_chars=500", pages >= 3)
        assertTrue("Expected char budget cap marker", sawCharCap)
        assertEquals(lines, collectedLines)
    }
}
