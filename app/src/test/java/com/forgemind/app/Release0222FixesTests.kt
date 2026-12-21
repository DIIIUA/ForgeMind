package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.agent.AppLeverTools
import com.forgemind.app.bridge.EmbeddedAiShell
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.knowledge.KnowledgeDocumentEntity
import com.forgemind.app.data.knowledge.KnowledgePolicy
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.McpHostSettings
import com.forgemind.app.data.model.SearchSettings
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.mcp.ForgeMcpHostServer
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.web.AgentBrowserController
import com.forgemind.app.web.WebScraperEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class Release0222FixesTests {

    @get:Rule
    val temp = TemporaryFolder()

    private fun testRegistry(
        folderName: String,
        onOpenBrowserUrl: (String) -> Unit = {}
    ): Pair<AgentToolRegistry, File> {
        val dir = temp.newFolder(folderName)
        val fakeCtx = object : ContextWrapper(null) {
            override fun getFilesDir(): File = dir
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
        val ws = WorkspaceManager(fakeCtx, bridge, snapDao)
        val registry = AgentToolRegistry(
            workspaceManager = ws,
            termuxBridge = bridge,
            mcpManager = McpClientManager(mcpDao, bridge, File(dir, "chat_files").apply { mkdirs() }),
            webScraper = WebScraperEngine(fakeCtx),
            onOpenBrowserUrl = onOpenBrowserUrl
        )
        return registry to dir
    }

    // -------------------------------------------------------------------------
    // 1. Recents swipe-away shutdown policy (Classic, Edge-only, Both)
    // -------------------------------------------------------------------------

    @Test
    fun `AppShutdownCoordinator shuts down on primary or null task but skips storage recovery activities`() {
        assertTrue(AppShutdownCoordinator.shouldShutdownOnTaskRemoved(null))
        assertTrue(AppShutdownCoordinator.shouldShutdownForClassName(null))
        assertTrue(AppShutdownCoordinator.shouldShutdownForClassName(""))
        assertTrue(AppShutdownCoordinator.shouldShutdownForClassName("com.forgemind.app.MainActivity"))
        assertFalse(AppShutdownCoordinator.shouldShutdownForClassName("com.forgemind.app.edge.EdgeWorkspaceActivity"))
        assertFalse(AppShutdownCoordinator.shouldShutdownForClassName("com.forgemind.app.ui.recovery.StorageRestartActivity"))
        assertFalse(AppShutdownCoordinator.shouldShutdownForClassName("com.forgemind.app.ui.recovery.StorageRecoveryActivity"))
    }

    // -------------------------------------------------------------------------
    // 2. MCP Host safe defaults & structured MCP_SESSION_CONTEXT_REQUIRED
    // -------------------------------------------------------------------------

    @Test
    fun `McpHostSettings defaults to fail-closed Bearer auth and read-only tools`() {
        val defaults = McpHostSettings()
        assertFalse("MCP Host must remain disabled by default", defaults.enabled)
        assertTrue("MCP Host must require Bearer auth by default", defaults.requireAuth)
        assertFalse("MCP Host must NOT expose shell/write tools by default", defaults.exposeShellAndWriteTools)
    }

    @Test
    fun `chat-scoped tools over MCP Host without explicit session_id return MCP_SESSION_CONTEXT_REQUIRED`() = runTest {
        val (registry, _) = testRegistry("mcp_session_ctx")
        val settings = AgentSettings(knowledgeEnabled = true, memoryEnabled = true, autoApproveAll = true)

        val cases = listOf(
            "chat_read_session" to "{}",
            "chat_export_markdown" to "{}",
            "session_audit_log" to "{}",
            "chat_manage" to """{"action":"plan_get"}""",
            "knowledge_search" to """{"action":"list"}""",
            "memory_search" to """{"query":"test"}"""
        )
        for ((tool, args) in cases) {
            val out = registry.execute(
                toolName = tool,
                argsJson = args,
                defaultEnv = WorkspaceEnvType.INTERNAL,
                internalProject = "default",
                sessionId = ForgeMcpHostServer.MCP_HOST_SESSION_ID,
                messageId = "mcp_call_1",
                agentSettings = settings,
                searchSettings = SearchSettings()
            )
            assertTrue("$tool must fail when called over MCP without session_id", out.isError)
            assertEquals(ForgeMcpHostServer.ERROR_MCP_SESSION_CONTEXT_REQUIRED, out.errorCode)
            assertTrue(out.text.contains("chat_list_sessions"))
            assertEquals(true, out.structuredData?.get("requires_session_id")?.jsonPrimitive?.booleanOrNull)
        }

        val searchOut = registry.execute(
            toolName = "chat_search_history",
            argsJson = """{"query":"hello"}""",
            defaultEnv = WorkspaceEnvType.INTERNAL,
            internalProject = "default",
            sessionId = ForgeMcpHostServer.MCP_HOST_SESSION_ID,
            messageId = "mcp_call_2",
            agentSettings = settings,
            searchSettings = SearchSettings()
        )
        assertTrue(searchOut.isError)
        assertEquals(ForgeMcpHostServer.ERROR_MCP_SESSION_CONTEXT_REQUIRED, searchOut.errorCode)
        assertEquals(true, searchOut.structuredData?.get("allow_all_scope")?.jsonPrimitive?.booleanOrNull)
        assertTrue(searchOut.text.contains("scope=\"all\""))
    }

    @Test
    fun `knowledge and memory tool schemas expose session_id while total built-in count stays 85`() {
        val (registry, _) = testRegistry("mcp_schemas")
        assertEquals(85, registry.builtInToolCount())
        val specs = registry.permissionToolSpecs().associateBy { it.name }
        for (toolName in listOf("knowledge_search", "knowledge_manage", "memory_search", "memory_propose")) {
            val props = specs.getValue(toolName).parametersSchema.jsonObject.getValue("properties").jsonObject
            assertTrue("$toolName schema must include session_id", "session_id" in props)
        }
        val killProps = specs.getValue("kill_command").parametersSchema.jsonObject.getValue("properties").jsonObject
        assertTrue("kill_command schema must include operation_id", "operation_id" in killProps)
        assertTrue(specs.getValue("kill_command").description.contains("operation_ok"))
        assertTrue(specs.getValue("check_command_status").description.contains("command_succeeded"))
    }

    // -------------------------------------------------------------------------
    // 3. Browser URL scheme rejection & multi-tab close schema
    // -------------------------------------------------------------------------

    @Test
    fun `unsupported browser URL schemes are rejected explicitly instead of rewritten to https`() = runTest {
        val rejected = listOf(
            "data:text/html,<h1>Hi</h1>",
            "data:text/html;charset=utf-8,<h1>test.html</h1>",
            "DATA:text/plain,hello world",
            "javascript:alert(1)",
            "file:///sdcard/test.html",
            "content://com.example/doc/1",
            "blob:https://example.com/abc",
            "ftp://example.com/file.txt",
            "intent://scan/#Intent;end",
            "vbscript:msgbox(1)"
        )
        for (url in rejected) {
            val reason = AgentBrowserController.unsupportedSchemeReason(url)
            assertNotNull("Expected rejection for $url", reason)
            assertTrue(reason!!.contains(AgentBrowserController.ERROR_UNSUPPORTED_URL_SCHEME))
        }
        assertTrue(
            AgentBrowserController.unsupportedSchemeReason("data:text/html,<h1>x</h1>")!!
                .contains("preview_server_control")
        )

        val allowed = listOf(
            "https://example.com/page",
            "http://127.0.0.1:8080/index.html",
            "about:blank",
            "localhost:8080/test",
            "127.0.0.1:3000/api",
            "example.com:8443/v1",
            "example.com/foo:bar",
            "example.com",
            "Kotlin: null safety guide"
        )
        for (url in allowed) {
            assertNull("Expected valid URL/query for $url", AgentBrowserController.unsupportedSchemeReason(url))
        }
        assertEquals("http://localhost:8080/test", AgentBrowserController.normalizeUrl("localhost:8080/test"))
        assertEquals("https://example.com", AgentBrowserController.normalizeUrl("example.com"))

        val opened = AtomicBoolean(false)
        val (registry, _) = testRegistry("browser_scheme") { opened.set(true) }
        val out = registry.execute(
            toolName = "browser_open",
            argsJson = """{"url":"data:text/html,<h1>hi</h1>"}""",
            defaultEnv = WorkspaceEnvType.INTERNAL,
            internalProject = "default",
            sessionId = "s1",
            messageId = "m1",
            agentSettings = AgentSettings(autoApproveAll = true),
            searchSettings = SearchSettings()
        )
        assertTrue(out.isError)
        assertEquals(AgentBrowserController.ERROR_UNSUPPORTED_URL_SCHEME, out.errorCode)
        assertFalse("browser_open must not forward unsupported schemes", opened.get())
    }

    @Test
    fun `browser_agent_tabs schema documents multi-tab close via tab_ids`() {
        val (registry, _) = testRegistry("browser_tabs_schema")
        val tabsSpec = registry.permissionToolSpecs().first { it.name == "browser_agent_tabs" }
        val tabIdsDesc = tabsSpec.parametersSchema.jsonObject
            .getValue("properties").jsonObject
            .getValue("tab_ids").jsonObject
            .getValue("description").jsonPrimitive.content
        assertTrue("tab_ids schema must document action='close'", tabIdsDesc.contains("close"))
        val parsed = AppLeverTools.parseBrowserStringArray(
            JsonArray(listOf(JsonPrimitive("tab_1"), JsonPrimitive("tab_2"))),
            "tab_ids"
        )
        assertEquals(listOf("tab_1", "tab_2"), parsed)
    }

    // -------------------------------------------------------------------------
    // 4. EmbeddedAiShell OS exit-code preservation on direct exit N
    // -------------------------------------------------------------------------

    @Test
    fun `EmbeddedAiShell resolveExitedProcessCode returns actual exit code instead of minus one`() {
        fun fakeProcess(exitsImmediately: Boolean, code: Int) = object : Process() {
            override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
            override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
            override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
            override fun waitFor(): Int = code
            override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = exitsImmediately
            override fun exitValue(): Int = if (exitsImmediately) code else throw IllegalThreadStateException("alive")
            override fun destroy() = Unit
        }

        assertEquals(7, EmbeddedAiShell.resolveExitedProcessCode(fakeProcess(true, 7), waitMs = 100L))
        assertEquals(0, EmbeddedAiShell.resolveExitedProcessCode(fakeProcess(true, 0), waitMs = 100L))
        assertEquals(-1, EmbeddedAiShell.resolveExitedProcessCode(fakeProcess(false, 7), waitMs = 50L))
    }

    // -------------------------------------------------------------------------
    // 5. Knowledge Base local-file staleness detection
    // -------------------------------------------------------------------------

    @Test
    fun `checkKnowledgeDocumentStaleness distinguishes fresh, stale, source_missing and external documents`() = runTest {
        val (registry, filesDir) = testRegistry("kb_staleness")
        val projDir = File(filesDir, "workspaces/default").apply { mkdirs() }
        val docFile = File(projDir, "notes.md")
        val v1Bytes = "Original spec v1".toByteArray(Charsets.UTF_8)
        docFile.writeBytes(v1Bytes)

        val sourceRef = Json.encodeToString(listOf(WorkspaceEnvType.INTERNAL.id, "default", "", "notes.md"))
        val v1Hash = KnowledgePolicy.sha(v1Bytes)
        val doc = KnowledgeDocumentEntity(
            id = "doc-1",
            scopeType = "CHAT",
            scopeKey = "chat-1",
            chatId = "chat-1",
            title = "Notes",
            sourceName = "notes.md",
            sourceRef = sourceRef,
            sourceHash = v1Hash,
            textHash = v1Hash,
            sourceBytes = v1Bytes.size,
            textChars = v1Bytes.size,
            chunkCount = 1,
            revision = 1L
        )

        val fresh = registry.checkKnowledgeDocumentStaleness(doc)
        assertEquals("fresh", fresh["source_status"]?.jsonPrimitive?.contentOrNull)
        assertEquals(false, fresh["source_stale"]?.jsonPrimitive?.booleanOrNull)

        // Modify source file on disk without re-indexing -> stale
        val v2Bytes = "Modified spec v2 with new facts".toByteArray(Charsets.UTF_8)
        docFile.writeBytes(v2Bytes)
        val stale = registry.checkKnowledgeDocumentStaleness(doc)
        assertEquals("stale", stale["source_status"]?.jsonPrimitive?.contentOrNull)
        assertEquals(true, stale["source_stale"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(KnowledgePolicy.sha(v2Bytes), stale["current_source_hash"]?.jsonPrimitive?.contentOrNull)
        assertNotNull(stale["reindex_hint"]?.jsonPrimitive?.contentOrNull)

        // Delete source file -> source_missing
        assertTrue(docFile.delete())
        val missing = registry.checkKnowledgeDocumentStaleness(doc)
        assertEquals("source_missing", missing["source_status"]?.jsonPrimitive?.contentOrNull)
        assertEquals(true, missing["source_stale"]?.jsonPrimitive?.booleanOrNull)

        // Remote SSH source -> external (no network read during list/search)
        val externalDoc = doc.copy(
            sourceRef = Json.encodeToString(listOf(WorkspaceEnvType.TERMUX_SSH.id, "default", "srv1", "notes.md"))
        )
        val external = registry.checkKnowledgeDocumentStaleness(externalDoc)
        assertEquals("external", external["source_status"]?.jsonPrimitive?.contentOrNull)
    }
}
