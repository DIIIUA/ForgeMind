package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.accessibility.ForgeAccessibilityService
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.agent.EditorTabSnapshot
import com.forgemind.app.agent.EditorTabSyncPolicy
import com.forgemind.app.agent.ToolRunOutput
import com.forgemind.app.agent.codemode.CodeModeAuditStore
import com.forgemind.app.agent.codemode.CodeModeCallTrace
import com.forgemind.app.agent.codemode.CodeModeDispatchResult
import com.forgemind.app.agent.codemode.CodeModeHostDispatcher
import com.forgemind.app.agent.codemode.CodeModeJsRuntime
import com.forgemind.app.agent.codemode.CodeModeRunResult
import com.forgemind.app.bridge.CommandTaskBackend
import com.forgemind.app.bridge.CommandTaskController
import com.forgemind.app.bridge.CommandTaskProcess
import com.forgemind.app.bridge.CommandTaskRecord
import com.forgemind.app.bridge.CommandTaskSnapshot
import com.forgemind.app.bridge.CommandTaskState
import com.forgemind.app.bridge.CommandTaskStore
import com.forgemind.app.bridge.RemoteTermuxClient
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.SearchSettings
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.llm.LlmHttpFactory
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.ui.OpenEditorTab
import com.forgemind.app.web.WebScraperEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class ReportAuditImprovementsTests {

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

    private class Harness(
        val rootDir: File,
        jsRuntime: CodeModeJsRuntime? = null
    ) {
        val ctx = object : ContextWrapper(null) {
            override fun getFilesDir(): File = rootDir
            override fun getCacheDir(): File = File(rootDir, "cache").apply { mkdirs() }
        }
        val snapshotDao = InMemorySnapshotDao()
        val termuxBridge = TermuxBridge(ctx)
        val workspaceManager = WorkspaceManager(ctx, termuxBridge, snapshotDao)
        val mcpManager = McpClientManager(InMemoryMcpDao(), termuxBridge, workspaceManager.chatFilesDir)
        val auditStore = CodeModeAuditStore(File(rootDir, "codemode-audit"))

        var tabs: List<OpenEditorTab> = emptyList()
        var activeTabId: String? = null

        val registry = AgentToolRegistry(
            workspaceManager = workspaceManager,
            termuxBridge = termuxBridge,
            mcpManager = mcpManager,
            webScraper = WebScraperEngine(ctx),
            codeModeJsRuntime = jsRuntime,
            codeModeAuditStore = auditStore,
            onOpenEditorTab = { env, path, content, sshId ->
                val sha = workspaceManager.sha256Hex(content.toByteArray(Charsets.UTF_8))
                val res = EditorTabSyncPolicy.openOrReload(tabs, env, path, content, sha, sshId, forceReload = false)
                tabs = res.tabs
                if (activeTabId == null) activeTabId = res.tab?.id
                res.tab?.title ?: path.substringAfterLast('/')
            },
            onListEditorTabs = {
                tabs.map { t ->
                    EditorTabSnapshot(
                        id = t.id,
                        title = t.title,
                        path = t.path,
                        env = t.env,
                        isDirty = t.isDirty,
                        isActive = t.id == activeTabId,
                        content = t.content,
                        sshServerId = t.sshServerId,
                        diskSha256 = t.diskSha256,
                        bufferRevision = t.bufferRevision,
                        diskRevision = t.diskRevision,
                        externalChanged = t.externalChanged
                    )
                }
            },
            onSyncEditorTabFromDisk = { env, path, diskContent, diskSha256, sshId, deleted, forceReload ->
                val res = EditorTabSyncPolicy.syncFromDisk(tabs, env, path, diskContent, diskSha256, sshId, deleted, forceReload)
                tabs = res.tabs
                if (res.outcome == EditorTabSyncPolicy.SyncOutcome.NOT_OPEN) null else res.outcome.name.lowercase()
            },
            onCloseEditorTab = { tabId, env, path, sshId ->
                val res = EditorTabSyncPolicy.close(tabs, activeTabId, tabId, env, path, sshId)
                if (res.closedTab != null) {
                    tabs = res.tabs
                    activeTabId = res.nextActiveTabId
                    true
                } else false
            }
        )

        suspend fun runTool(name: String, argsJson: String, sessionId: String = "sess-1", messageId: String = "msg-1"): ToolRunOutput =
            registry.execute(
                toolName = name,
                argsJson = argsJson,
                defaultEnv = WorkspaceEnvType.INTERNAL,
                internalProject = "default",
                sessionId = sessionId,
                messageId = messageId,
                agentSettings = AgentSettings(autoSnapshotBeforeEdit = true),
                searchSettings = SearchSettings(),
                userConfirmed = true
            )
    }

    // -------------------------------------------------------------------------
    // 1. Editor-to-disk synchronization, conflict handling, and tab close/reload
    // -------------------------------------------------------------------------

    @Test
    fun cleanEditorTabAutoRefreshesImmediatelyAfterFileEdit() = runTest {
        val h = Harness(tempFolder.newFolder("editor-clean"))
        val w = h.runTool("file_write", """{"path":"sync.txt","content":"value=1\n"}""")
        assertFalse(w.isError)

        val opened = h.runTool("editor_open_file", """{"path":"sync.txt"}""")
        assertFalse(opened.isError)
        assertEquals(1, h.tabs.size)
        assertEquals("value=1\n", h.tabs.single().content)
        val revBefore = h.tabs.single().bufferRevision
        val shaBefore = h.tabs.single().diskSha256

        // Mutate via file_edit (exact REPORT.md repro scenario!)
        val edited = h.runTool("file_edit", """{"path":"sync.txt","old_string":"value=1","new_string":"value=3"}""")
        assertFalse(edited.isError)
        assertEquals("updated", edited.structuredData?.get("editor_sync")?.jsonPrimitive?.content)

        // Clean buffer must already show value=3 without reopening!
        assertEquals("value=3\n", h.tabs.single().content)
        assertFalse(h.tabs.single().isDirty)
        assertFalse(h.tabs.single().externalChanged)
        assertFalse(h.tabs.single().hasConflict)
        assertTrue(h.tabs.single().bufferRevision > revBefore)
        assertNotEquals(shaBefore, h.tabs.single().diskSha256)

        val listOut = h.runTool("editor_list_tabs", """{"include_content":true}""")
        assertFalse(listOut.isError)
        assertTrue(listOut.text.contains("value=3"))
        val firstTab = listOut.structuredData!!.getValue("tabs").jsonArray[0].jsonObject
        assertEquals("value=3\n", firstTab.getValue("content").jsonPrimitive.content)
        assertFalse(firstTab.getValue("has_conflict").jsonPrimitive.boolean)
    }

    @Test
    fun dirtyEditorTabIsNotOverwrittenAndMarksConflictUntilForceReload() = runTest {
        val h = Harness(tempFolder.newFolder("editor-dirty"))
        h.runTool("file_write", """{"path":"draft.txt","content":"value=1\n"}""")
        h.runTool("editor_open_file", """{"path":"draft.txt"}""")

        // User edits open buffer without saving
        h.tabs = h.tabs.map { it.copy(content = "user unsaved edit\n", isDirty = true, bufferRevision = it.bufferRevision + 1) }

        // Agent modifies file on disk
        val w = h.runTool("file_write", """{"path":"draft.txt","content":"value=3\n"}""")
        assertFalse(w.isError)
        assertEquals("conflict", w.structuredData?.get("editor_sync")?.jsonPrimitive?.content)
        assertTrue(w.warnings.isNotEmpty())

        // Unsaved user edits MUST be preserved and conflict flagged
        val tab = h.tabs.single()
        assertEquals("user unsaved edit\n", tab.content)
        assertTrue(tab.isDirty)
        assertTrue(tab.externalChanged)
        assertTrue(tab.hasConflict)

        val listed = h.runTool("editor_list_tabs", """{"include_content":false}""")
        assertTrue(listed.text.contains("CONFLICT"))
        assertTrue(listed.text.contains("EXTERNAL_CHANGED"))
        assertTrue(listed.structuredData!!.getValue("tabs").jsonArray[0].jsonObject.getValue("has_conflict").jsonPrimitive.boolean)

        // Explicit force_reload adopts disk version and clears conflict
        val reloaded = h.runTool("editor_open_file", """{"action":"reload","path":"draft.txt","force_reload":true}""")
        assertFalse(reloaded.isError)
        assertEquals("reloaded", reloaded.structuredData?.get("outcome")?.jsonPrimitive?.content)
        assertEquals("value=3\n", h.tabs.single().content)
        assertFalse(h.tabs.single().isDirty)
        assertFalse(h.tabs.single().externalChanged)
        assertFalse(h.tabs.single().hasConflict)
    }

    @Test
    fun editorOpenFileActionCloseRemovesTabByIdAndPath() = runTest {
        val h = Harness(tempFolder.newFolder("editor-close"))
        h.runTool("file_write", """{"path":"a.txt","content":"A"}""")
        h.runTool("file_write", """{"path":"b.txt","content":"B"}""")
        h.runTool("editor_open_file", """{"path":"a.txt"}""")
        h.runTool("editor_open_file", """{"path":"b.txt"}""")
        assertEquals(2, h.tabs.size)

        val firstId = h.tabs[0].id
        val closeById = h.runTool("editor_open_file", """{"action":"close","tab_id":"$firstId"}""")
        assertFalse(closeById.isError)
        assertTrue(closeById.structuredData!!.getValue("closed").jsonPrimitive.boolean)
        assertEquals(1, closeById.structuredData!!.getValue("remaining_tabs").jsonPrimitive.int)

        val closeByPath = h.runTool("editor_open_file", """{"action":"close","path":"b.txt"}""")
        assertFalse(closeByPath.isError)
        assertEquals(0, h.tabs.size)
        assertNull(h.activeTabId)
    }

    @Test
    fun fileDeleteMarksOpenEditorTabAsExternallyDeleted() = runTest {
        val h = Harness(tempFolder.newFolder("editor-delete"))
        h.runTool("file_write", """{"path":"gone.txt","content":"bye"}""")
        h.runTool("editor_open_file", """{"path":"gone.txt"}""")
        assertNotNull(h.tabs.single().diskSha256)

        val del = h.runTool("file_delete", """{"path":"gone.txt"}""")
        assertFalse(del.isError)
        assertEquals("deleted", del.structuredData?.get("editor_sync")?.jsonPrimitive?.content)
        assertTrue(h.tabs.single().externalChanged)
        assertNull(h.tabs.single().diskSha256)
    }

    // -------------------------------------------------------------------------
    // 2. Live background task incremental offsets & canonical task-<UUID> IDs
    // -------------------------------------------------------------------------

    @Test
    fun remoteTermuxCanonicalTaskIdAlwaysProducesValidTaskStoreId() {
        val uuid = UUID.randomUUID().toString()
        val fromBare = RemoteTermuxClient.canonicalTaskId(uuid)
        val fromBridge = RemoteTermuxClient.canonicalTaskId("bridge:$uuid")
        val fromCanonical = RemoteTermuxClient.canonicalTaskId("task-$uuid")

        assertEquals("task-$uuid", fromBare)
        assertEquals("task-$uuid", fromBridge)
        assertEquals("task-$uuid", fromCanonical)
        assertTrue(CommandTaskStore.validId(fromBare))
    }

    @Test
    fun embeddedLocalSnapshotSupportsIncrementalOffsetsWithoutGapsOrDuplicates() {
        val dir = tempFolder.newFolder("cmd-inc")
        val log = File(dir, "task.log")
        log.writeText("PORT=8765\n")
        val record = CommandTaskRecord(
            id = "task-${UUID.randomUUID()}",
            backend = CommandTaskBackend.EMBEDDED,
            pid = "999999999",
            logFile = log.absolutePath,
            workDir = dir.absolutePath,
            createdAt = System.currentTimeMillis()
        )

        val s1 = CommandTaskProcess.localSnapshot(record, lines = 60, sinceOffset = 0L)
        assertEquals("PORT=8765\n", s1.output)
        assertEquals(10L, s1.stdoutOffset)
        assertNotNull(s1.lastOutputAtMs)
        assertEquals("local", s1.transportState)

        log.appendText("READY\n")
        val s2 = CommandTaskProcess.localSnapshot(record, lines = 60, sinceOffset = s1.stdoutOffset)
        assertEquals("READY\n", s2.output)
        assertEquals(16L, s2.stdoutOffset)

        val s3 = CommandTaskProcess.localSnapshot(record, lines = 60, sinceOffset = s2.stdoutOffset)
        assertEquals("", s3.output)
        assertEquals(16L, s3.stdoutOffset)
    }

    @Test
    fun commandTaskControllerSeparatesExecutionAndTransportState() = runTest {
        val store = CommandTaskStore(tempFolder.newFolder("task-store"))
        val rec = store.create(CommandTaskBackend.EMBEDDED, "1234", "/tmp/log", "/tmp")
        val controller = CommandTaskController(
            store = store,
            inspect = { _, _ -> error("daemon unreachable") },
            stop = { error("no stop") }
        )
        val snap = controller.status(rec.id)
        assertEquals(CommandTaskState.UNKNOWN, snap.state)
        assertEquals("UNKNOWN", snap.executionState)
        assertEquals("unavailable", snap.transportState)
    }

    // -------------------------------------------------------------------------
    // 3. Code Mode inner-call audit indexing & unified structured results
    // -------------------------------------------------------------------------

    @Test
    fun codeModeInnerCallsAreIndexedByCategoryWithHandledErrorsAndRedaction() = runTest {
        val runtime = object : CodeModeJsRuntime {
            override suspend fun execute(
                code: String,
                serverSlugs: Map<String, String>,
                timeoutMs: Long,
                maxCalls: Int,
                dispatcher: CodeModeHostDispatcher
            ): CodeModeRunResult {
                val r1 = dispatcher.dispatch("tool:file_write", """{"path":"cm.txt","content":"alpha\n"}""")
                // Trigger a handled error inside Code Mode (secret-looking snippet must be redacted in preview)
                val r2 = dispatcher.dispatch("tool:file_edit", """{"path":"cm.txt","old_string":"MISSING_sk-1234567890abcdef1234","new_string":"x"}""")
                val r3 = dispatcher.dispatch("tool:file_info", """{"path":"cm.txt"}""")
                // Verify bridge JSON carries structured data & errorCode for tools.raw.*
                val r3Bridge = LlmHttpFactory.json.parseToJsonElement(r3.toBridgeResponseJson()).jsonObject
                assertTrue(r3Bridge.getValue("ok").jsonPrimitive.boolean)
                assertNotNull(r3Bridge["data"]?.jsonObject?.get("sha256"))
                val r2Bridge = LlmHttpFactory.json.parseToJsonElement(r2.toBridgeResponseJson()).jsonObject
                assertEquals("FILE_EDIT_FAILED", r2Bridge.getValue("errorCode").jsonPrimitive.content)

                return CodeModeRunResult(
                    ok = true,
                    valueJson = """{"wrote":${r1.ok},"editErr":${r2.isError},"infoOk":${r3.ok}}""",
                    trace = listOf(
                        CodeModeCallTrace(1, "tool:file_write", r1.ok, 2),
                        CodeModeCallTrace(2, "tool:file_edit", r2.ok, 2),
                        CodeModeCallTrace(3, "tool:file_info", r3.ok, 2)
                    ),
                    durationMs = 6
                )
            }
        }
        val h = Harness(tempFolder.newFolder("cm-audit"), jsRuntime = runtime)
        val out = h.runTool(
            name = "codemode_execute",
            argsJson = """{"code":"return true;"}""",
            sessionId = "audit-sess",
            messageId = "parent-msg-42"
        )
        assertFalse(out.isError)
        assertEquals("parent-msg-42", out.structuredData?.get("parent_execution_id")?.jsonPrimitive?.content)
        assertEquals(3, out.structuredData?.get("calls_count")?.jsonPrimitive?.int)
        assertEquals(1, out.structuredData?.get("failed_calls_count")?.jsonPrimitive?.int)

        val fileEvents = h.auditStore.query("audit-sess", category = "files")
        assertEquals(3, fileEvents.size)
        assertEquals(listOf("file_write", "file_edit", "file_info"), fileEvents.map { it.toolName })
        assertTrue(fileEvents.all { it.parentExecutionId == "parent-msg-42" })
        assertNotNull("file_write audit event must retain snapshot link", fileEvents[0].snapshotId)

        val onlyErrors = h.auditStore.query("audit-sess", category = "files", onlyErrors = true)
        assertEquals(1, onlyErrors.size)
        assertEquals("file_edit", onlyErrors.single().toolName)
        assertFalse("Secrets must be redacted in audit preview", onlyErrors.single().preview.contains("sk-1234567890abcdef1234"))

        // Other categories do not leak file events
        assertTrue(h.auditStore.query("audit-sess", category = "browser").isEmpty())
    }

    // -------------------------------------------------------------------------
    // 4. Line count parity, file_edit expected_sha256, screen batch header, 81-tool invariant
    // -------------------------------------------------------------------------

    @Test
    fun fileInfoAndFileReadAlwaysAgreeOnLineCounts() = runTest {
        val h = Harness(tempFolder.newFolder("line-parity"))
        val samples = mapOf(
            "trailing_lf.txt" to ("a\nb\nc\n" to 3),
            "no_trailing_lf.txt" to ("a\nb\nc" to 3),
            "crlf.txt" to ("one\r\ntwo\r\n" to 2),
            "single_lf.txt" to ("only\n" to 1),
            "empty.txt" to ("" to 0)
        )
        for ((fileName, pair) in samples) {
            val (content, expectedLines) = pair
            assertEquals(expectedLines, WorkspaceManager.splitLogicalLines(content).size)
            val w = h.runTool("file_write", LlmHttpFactory.json.encodeToString(
                kotlinx.serialization.json.JsonObject.serializer(),
                kotlinx.serialization.json.buildJsonObject {
                    put("path", kotlinx.serialization.json.JsonPrimitive(fileName))
                    put("content", kotlinx.serialization.json.JsonPrimitive(content))
                }
            ))
            assertFalse(w.isError)
            val info = h.runTool("file_info", """{"path":"$fileName"}""")
            val read = h.runTool("file_read", """{"path":"$fileName"}""")
            assertFalse(info.isError)
            assertFalse(read.isError)
            assertEquals("Lines mismatch in file_info structuredData for $fileName", expectedLines, info.structuredData?.get("lines")?.jsonPrimitive?.int)
            assertTrue("Expected 'Lines: $expectedLines' in file_info for $fileName, got:\n${info.text}", info.text.contains("Lines: $expectedLines"))
            assertTrue("Expected 'of $expectedLines)' in file_read for $fileName, got:\n${read.text}", read.text.contains("of $expectedLines)"))
        }
    }

    @Test
    fun fileEditEnforcesExpectedSha256OptimisticLock() = runTest {
        val h = Harness(tempFolder.newFolder("edit-sha"))
        h.runTool("file_write", """{"path":"lock.txt","content":"v=1\n"}""")
        val info = h.runTool("file_info", """{"path":"lock.txt"}""")
        val realSha = info.structuredData!!.getValue("sha256").jsonPrimitive.content

        val stale = h.runTool(
            "file_edit",
            """{"path":"lock.txt","old_string":"v=1","new_string":"v=2","expected_sha256":"0000000000000000000000000000000000000000000000000000000000000000"}"""
        )
        assertTrue(stale.isError)
        assertEquals("SHA256_MISMATCH", stale.errorCode)
        assertTrue(h.runTool("file_read", """{"path":"lock.txt"}""").text.contains("v=1"))

        val fresh = h.runTool(
            "file_edit",
            """{"path":"lock.txt","old_string":"v=1","new_string":"v=2","expected_sha256":"$realSha"}"""
        )
        assertFalse(fresh.isError)
        assertNotNull(fresh.structuredData?.get("sha256")?.jsonPrimitive?.content)
        assertNotEquals(realSha, fresh.structuredData?.get("sha256")?.jsonPrimitive?.content)
    }

    @Test
    fun screenBatchHeaderReportsAccurateExecutedAndSkippedCounts() {
        val halted = ForgeAccessibilityService.formatBatchHeader(
            totalMs = 120L,
            requested = 3,
            executed = 2,
            succeeded = 1,
            failed = 1,
            skipped = 1,
            stoppedAt = 2
        )
        assertTrue(halted.contains("ОСТАНОВЛЕН НА ШАГЕ 2"))
        assertTrue(halted.contains("выполнено: 2/3"))
        assertTrue(halted.contains("пропущено: 1"))

        val clean = ForgeAccessibilityService.formatBatchHeader(
            totalMs = 80L,
            requested = 3,
            executed = 3,
            succeeded = 3,
            failed = 0,
            skipped = 0,
            stoppedAt = null
        )
        assertTrue(clean.contains("ВЫПОЛНЕН"))
        assertTrue(clean.contains("выполнено: 3/3"))
    }

    @Test
    fun builtInToolCountInvariantRemainsUnchanged() {
        val h = Harness(tempFolder.newFolder("tool-count"))
        // 84 built-in tools + 2 Code Mode meta-tools = 86
        assertEquals(86, h.registry.permissionToolSpecs().size)
    }
}
