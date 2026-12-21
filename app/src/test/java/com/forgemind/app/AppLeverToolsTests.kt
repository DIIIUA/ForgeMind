package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.web.AgentBrowserController
import com.forgemind.app.web.WebScraperEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class AppLeverToolsTests {

    private class EmptyMcpServerDao : McpServerDao {
        private val flow = MutableStateFlow<List<McpServerEntity>>(emptyList())
        override fun observeAll(): Flow<List<McpServerEntity>> = flow
        override suspend fun getAll(): List<McpServerEntity> = emptyList()
        override suspend fun getEnabled(): List<McpServerEntity> = emptyList()
        override suspend fun getById(id: String): McpServerEntity? = null
        override suspend fun upsert(server: McpServerEntity) = Unit
        override suspend fun deleteById(id: String) = Unit
    }

    private class EmptySnapshotDao : FileSnapshotDao {
        private val flow = MutableStateFlow<List<FileSnapshotEntity>>(emptyList())
        override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> = flow
        override suspend fun getById(id: String): FileSnapshotEntity? = null
        override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> = emptyList()
        override suspend fun upsert(snapshot: FileSnapshotEntity) = Unit
        override suspend fun markRestored(id: String) = Unit
    }

    @Test
    fun `agent browser normalizeUrl handles URLs domains and queries`() {
        assertEquals("", AgentBrowserController.normalizeUrl("   "))
        assertEquals("https://example.com/test", AgentBrowserController.normalizeUrl("https://example.com/test"))
        assertEquals("http://127.0.0.1:8765/", AgentBrowserController.normalizeUrl("http://127.0.0.1:8765/"))
        assertEquals("about:blank", AgentBrowserController.normalizeUrl("about:blank"))
        assertEquals("https://example.org", AgentBrowserController.normalizeUrl("example.org"))
        assertEquals(
            "https://duckduckgo.com/?q=kotlin+compose+webview",
            AgentBrowserController.normalizeUrl("kotlin compose webview")
        )
    }

    @Test
    fun `agent browser decodeJsResultString unescapes JSON-encoded strings cleanly`() {
        assertEquals("null", AgentBrowserController.decodeJsResultString("null"))
        assertEquals("123", AgentBrowserController.decodeJsResultString("123"))
        assertEquals(
            "hello\n\"world\"\t\\A",
            AgentBrowserController.decodeJsResultString("\"hello\\n\\\"world\\\"\\t\\\\\\u0041\"")
        )
    }

    @Test
    fun `tool registry exposes 85 unique built-in tools including local AI batch, clipboard, schedules, browser cookies, and workspace tools`() = runTest {
        val tempDir = Files.createTempDirectory("forgemind_tools_spec_test").toFile()
        try {
            val bridge = TermuxBridge(ContextWrapper(null))
            val mcpManager = McpClientManager(EmptyMcpServerDao(), bridge, tempDir)
            val wm = WorkspaceManager(ContextWrapper(null), bridge, EmptySnapshotDao())
            val registry = AgentToolRegistry(
                workspaceManager = wm,
                termuxBridge = bridge,
                mcpManager = mcpManager,
                webScraper = WebScraperEngine(ContextWrapper(null))
            )

            val specs = registry.buildToolSpecs(AgentSettings(enableTools = true))
            val names = specs.map { it.name }

            assertTrue("chat_read_instructions" in names)
            assertTrue("knowledge_search" in names && "knowledge_manage" in names)
            val autopilot = AgentSettings(autoApproveAll = true, allowedTools = listOf("knowledge_manage"))
            assertTrue(registry.requiresApproval("knowledge_manage", "{}", autopilot))
            assertTrue(registry.requiresUnrememberedApproval("knowledge_manage", "{}", autopilot, com.forgemind.app.data.model.WorkspaceEnvType.INTERNAL))
            val safeHost = registry.buildHostServerToolSpecs(exposeShellAndWrite = false).map { it.name }
            assertTrue("knowledge_search" in safeHost)
            assertFalse("knowledge_manage" in safeHost)
            assertEquals(85, names.size)
            assertEquals(85, names.toSet().size)
            assertTrue("file_inspect_image" in names)
            assertTrue("local_ai_status" in names)
            assertTrue("local_analyze_image" in names)
            assertTrue("local_analyze_images" in names)
            assertTrue("local_analyze_text" in names)
            assertTrue("device_clipboard" in names)
            assertTrue("agent_workspace_status" in names)
            assertTrue("session_audit_log" in names)
            assertTrue("schedule_manage" in names)
            assertEquals("codemode", com.forgemind.app.agent.AppLeverTools.classifyAuditTool("codemode_execute"))
            assertEquals("codemode", com.forgemind.app.agent.AppLeverTools.classifyAuditTool("codemode_search"))
            assertEquals("local_ai", com.forgemind.app.agent.AppLeverTools.classifyAuditTool("local_analyze_images"))
            val snippet = com.forgemind.app.agent.AppLeverTools.formatAuditSnippet(
                "codemode_execute",
                "{\"ok\":true}\n\n--- trace (2 calls, 2 ok, 140ms) ---\n#1 [OK 10ms] tool:local_ai_status\n#2 [OK 30ms] tool:list_files"
            )
            assertTrue("Expected inner calls in audit snippet: $snippet", snippet.contains("calls=[tool:local_ai_status, tool:list_files]"))
            val unassignedAreas = names.filter { AgentToolRegistry.toolArea(it) !in AgentToolRegistry.AREA_TITLES }
            assertTrue("All built-in tools must belong to a named area, unassigned=$unassignedAreas", unassignedAreas.isEmpty())
            val fullOverview = com.forgemind.app.agent.ToolCatalog.render(specs, emptyMap())
            assertTrue("Catalog overview exceeded budget: ${fullOverview.length}", fullOverview.length <= com.forgemind.app.agent.ToolCatalog.OVERVIEW_BUDGET)
            for (areaKey in AgentToolRegistry.AREA_TITLES.keys) {
                val areaRendered = com.forgemind.app.agent.ToolCatalog.render(specs, emptyMap(), area = areaKey)
                assertFalse("Area '$areaKey' should not error: $areaRendered", areaRendered.contains("\"error\""))
                assertFalse("Area '$areaKey' overflowed into names_only: $areaRendered", areaRendered.contains("\"names_only\""))
            }
            assertNotEquals(registry.approvalFingerprint("file_read","""{"target_env":"internal"}"""),
                registry.approvalFingerprint("file_read","""{"target_env":"termux_ssh","server":"different"}"""))
            assertTrue(names.containsAll(listOf("list_command_tasks", "wait_command_tasks")))
            for (name in listOf("check_command_status", "kill_command")) {
                val schema = specs.single { it.name == name }.parametersSchema
                assertTrue(schema["properties"].toString().contains("\"task_id\""))
                assertFalse(schema["required"].toString().contains("\"pid\""))
            }

            val expectedLevers = listOf(
                "file_info", "file_move", "snapshot_list", "snapshot_restore",
                "editor_open_file", "editor_list_tabs", "preview_server_control",
                "browser_agent_tabs", "browser_agent_cookies", "browser_agent_navigate", "browser_agent_inspect", "browser_agent_markdown",
                "browser_agent_act", "browser_agent_batch",
                "browser_agent_eval_js", "browser_agent_screenshot", "browser_agent_mode",
                "terminal_list_tabs", "terminal_open_tab", "terminal_send",
                "chat_list_sessions", "chat_search_history", "chat_read_session",
                "chat_manage", "chat_export_markdown", "context_compact",
                "app_navigate", "voice_speak", "screen_read_windows", "screen_act_tag",
                "screen_act_batch", "screen_capture", "web_scrape_site"
            )
            for (lever in expectedLevers) {
                assertTrue("Missing expected lever tool: $lever", lever in names)
            }

            val forbiddenProfileTools = listOf(
                "ssh_profile_create", "ssh_profile_update", "ssh_add", "provider_configure",
                "api_key_set", "mcp_add_server", "mcp_remove_server"
            )
            for (forbidden in forbiddenProfileTools) {
                assertFalse("Profile setup tool should not exist: $forbidden", forbidden in names)
            }

            val strictSettings = com.forgemind.app.agent.ToolPermissionPolicy.preset(AgentSettings(), "ASK")
            val safeApprovedSettings = AgentSettings(autoApproveSafe = true, autoApproveAll = false)

            assertTrue(registry.requiresApproval("file_move", "{}", strictSettings))
            assertTrue(registry.requiresApproval("snapshot_restore", "{}", strictSettings))
            assertFalse(registry.requiresApproval("file_move", "{}", safeApprovedSettings))
            assertFalse(registry.requiresApproval("snapshot_restore", "{}", safeApprovedSettings))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
