package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.agent.TextToolProtocol
import com.forgemind.app.agent.ToolArgumentValidator
import com.forgemind.app.agent.ToolPermissionPolicy
import com.forgemind.app.agent.ToolRunOutput
import com.forgemind.app.agent.codemode.CodeModeCallTrace
import com.forgemind.app.agent.codemode.CodeModeEngine
import com.forgemind.app.agent.codemode.CodeModeHostDispatcher
import com.forgemind.app.agent.codemode.CodeModeInnerToolInvoker
import com.forgemind.app.agent.codemode.CodeModeJsRuntime
import com.forgemind.app.agent.codemode.CodeModeRunResult
import com.forgemind.app.agent.codemode.CodeModeSandboxJs
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.ApiRequestLogDao
import com.forgemind.app.data.db.ApiRequestLogEntity
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.diagnostics.ApiJournal
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.McpToolInfo
import com.forgemind.app.data.model.McpTransport
import com.forgemind.app.data.model.SearchSettings
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.llm.ActiveApiRequest
import com.forgemind.app.llm.ApiRequestRecord
import com.forgemind.app.llm.LlmToolSpec
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.web.WebScraperEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Feature9AgentAndToolsTests {

    private class InMemoryMcpDao(initial: List<McpServerEntity> = emptyList()) : McpServerDao {
        private val map = linkedMapOf<String, McpServerEntity>().apply {
            initial.forEach { put(it.id, it) }
        }
        private val flow = MutableStateFlow(map.values.toList())
        override fun observeAll(): Flow<List<McpServerEntity>> = flow
        override suspend fun getAll(): List<McpServerEntity> = map.values.toList()
        override suspend fun getEnabled(): List<McpServerEntity> = map.values.filter { it.enabled }
        override suspend fun getById(id: String): McpServerEntity? = map[id]
        override suspend fun upsert(server: McpServerEntity) {
            map[server.id] = server
            flow.value = map.values.toList()
        }
        override suspend fun deleteById(id: String) {
            map.remove(id)
            flow.value = map.values.toList()
        }
    }

    private class NoopSnapshotDao : FileSnapshotDao {
        private val flow = MutableStateFlow<List<FileSnapshotEntity>>(emptyList())
        override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> = flow
        override suspend fun getById(id: String): FileSnapshotEntity? = null
        override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> = emptyList()
        override suspend fun upsert(snapshot: FileSnapshotEntity) = Unit
        override suspend fun markRestored(id: String) = Unit
    }

    private fun createRegistry(
        tempDir: File,
        servers: List<McpServerEntity> = emptyList()
    ): Pair<AgentToolRegistry, McpClientManager> {
        val ctx = object : ContextWrapper(null) {
            override fun getFilesDir(): File = tempDir
        }
        val bridge = TermuxBridge(ctx)
        val dao = InMemoryMcpDao(servers)
        val mcp = McpClientManager(dao, bridge, File(tempDir, "chat_files").apply { mkdirs() })
        val wm = WorkspaceManager(ctx, bridge, NoopSnapshotDao())
        val registry = AgentToolRegistry(
            workspaceManager = wm,
            termuxBridge = bridge,
            mcpManager = mcp,
            webScraper = WebScraperEngine(ctx)
        )
        return registry to mcp
    }

    @Test
    fun `tool count contract and host write gate are preserved`() {
        val tempDir = Files.createTempDirectory("fm_f9_contract").toFile()
        try {
            val (registry, _) = createRegistry(tempDir)
            assertEquals(84, registry.builtInToolCount())
            assertEquals(86, registry.permissionToolSpecs().size)
            assertTrue("mcp_call_tool" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)
            assertTrue("schedule_manage" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)
            assertTrue("chat_export_markdown" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)
            assertTrue("report_tool_issue" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)
            assertTrue("screen_act_tag" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)
            assertTrue("screen_act_batch" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)
            assertTrue("screen_capture" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)
            assertFalse("screen_read_windows" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `permission policy handles mixed case browser tools, batch gating, and chat export gating`() = runTest {
        val tempDir = Files.createTempDirectory("fm_f9_perms").toFile()
        try {
            val (registry, _) = createRegistry(tempDir)
            val jsOnlySettings = AgentSettings(
                autoApproveAll = false,
                autoApproveBrowser = false,
                autoApproveBrowserJs = true
            )
            // browser_agent_batch must NOT be auto-approved when autoApproveBrowser is false
            assertTrue(registry.requiresApproval("browser_agent_batch", """{"steps":[{"action":"click"}]}""", jsOnlySettings))
            assertTrue(registry.requiresApproval("BROWSER_AGENT_BATCH", """{"steps":[{"action":"click"}]}""", jsOnlySettings))
            // Mixed-case browser_agent_eval_js respects BROWSER_JS policy
            val browserNoJs = AgentSettings(autoApproveAll = false, autoApproveBrowser = true, autoApproveBrowserJs = false)
            assertFalse(ToolPermissionPolicy.allowsByGroup(browserNoJs, "BROWSER_AGENT_EVAL_JS"))
            assertTrue(registry.requiresApproval("BROWSER_AGENT_EVAL_JS", """{"script":"1+1"}""", browserNoJs))
            assertTrue(registry.requiresApproval("BROWSER_AGENT_BATCH", """{"steps":[{"action":"eval_js"}]}""", browserNoJs))
            // chat_export_markdown writes a file so needs both chat manage and file write
            val chatOnly = AgentSettings(autoApproveAll = false, autoApproveChatManage = true, autoApproveFileWrite = false)
            assertTrue(registry.requiresApproval("chat_export_markdown", """{"path":"out.md"}""", chatOnly))
            val chatAndWrite = chatOnly.copy(autoApproveFileWrite = true)
            assertFalse(registry.requiresApproval("chat_export_markdown", """{"path":"out.md"}""", chatAndWrite))
            // Case-insensitive unremembered approvals
            assertTrue(registry.requiresUnrememberedApproval("chat_manage", """{"action":"PLAN_ENABLE"}""", AgentSettings(), WorkspaceEnvType.INTERNAL))
            assertTrue(registry.requiresUnrememberedApproval("mcp_connect", """{"transport":"ssh_stdio"}""", AgentSettings(), WorkspaceEnvType.INTERNAL))
            // Read-only status discovery inside Code Mode does not nag under STANDARD or READ-only policy
            val readOnly = ToolPermissionPolicy.preset(AgentSettings(), "ASK").copy(autoApproveRead = true)
            assertFalse(registry.requiresApproval("mcp_list_servers", "{}", readOnly))
            assertFalse(registry.requiresApproval("schedule_manage", """{"action":"list"}""", readOnly))
            assertFalse(registry.requiresApproval("schedule_manage", "{}", readOnly))
            assertTrue(registry.requiresApproval("schedule_manage", """{"action":"create","prompt":"hi"}""", readOnly))
            // Edge agent control defaults and legacy migration do not force-open yellow panel on approval
            val defaultAgentCtrl = com.forgemind.app.data.model.EdgeWorkspaceConfig.defaultTriggers()
                .first { it.id == "edge_agent_control" }
            assertEquals(com.forgemind.app.data.model.TriggerCondition.MANUAL, defaultAgentCtrl.autoShowCondition)
            val legacyCfg = com.forgemind.app.data.model.EdgeWorkspaceConfig(
                approvalAutoOpenMigrated = false,
                triggers = listOf(defaultAgentCtrl.copy(autoShowCondition = com.forgemind.app.data.model.TriggerCondition.ON_APPROVAL))
            ).normalized()
            assertTrue(legacyCfg.approvalAutoOpenMigrated)
            assertEquals(
                com.forgemind.app.data.model.TriggerCondition.MANUAL,
                legacyCfg.triggers.first { it.id == "edge_agent_control" }.autoShowCondition
            )
            // Explicit post-migration ON_APPROVAL choice is preserved
            val explicitCfg = legacyCfg.copy(
                triggers = legacyCfg.triggers.map {
                    if (it.id == "edge_agent_control") it.copy(autoShowCondition = com.forgemind.app.data.model.TriggerCondition.ON_APPROVAL) else it
                }
            ).normalized()
            assertEquals(
                com.forgemind.app.data.model.TriggerCondition.ON_APPROVAL,
                explicitCfg.triggers.first { it.id == "edge_agent_control" }.autoShowCondition
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `tool argument validator uses English messages, lists unknown keys, and normalizes mcp arguments object`() {
        val tempDir = Files.createTempDirectory("fm_f9_val").toFile()
        try {
            val (registry, _) = createRegistry(tempDir)
            val schema = buildJsonObject {
                put("type", "object")
                put("additionalProperties", false)
                put("properties", buildJsonObject {
                    put("path", buildJsonObject { put("type", "string") })
                })
                put("required", kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("path"))))
            }
            val err = ToolArgumentValidator.validate(
                """{"path":"a.txt","bogus_key":123}""",
                schema
            )
            assertTrue("Expected English unknown param error, got: $err", err != null && err.contains("bogus_key"))
            assertFalse("Unexpected Russian text in validator error: $err", err!!.any { it in '\u0400'..'\u04FF' })

            // mcp_call_tool accepts arguments_json passed as a JSON object (normalized to string)
            val mcpValidation = registry.validateArguments(
                "mcp_call_tool",
                """{"server":"demo","tool_name":"ping","arguments_json":{"x":1}}"""
            )
            assertEquals(null, mcpValidation)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `text tool protocol closes unclosed xml tag when fenced code block begins`() {
        val raw = """
            Here is an example:
            <tool_call>
            ```json
            {"name":"file_read","arguments":{"path":"secret.txt"}}
            ```
        """.trimIndent()
        val parsed = TextToolProtocol.parse(raw, knownNames = setOf("file_read"))
        assertTrue("Fenced code block after unclosed <tool_call> must not execute as tool call", parsed.toolCalls.isEmpty())
    }

    @Test
    fun `local_analyze_text cannot read arbitrary host files outside workspace sandbox`() = runTest {
        val tempDir = Files.createTempDirectory("fm_f9_sandbox").toFile()
        val outsideFile = Files.createTempFile("fm_f9_outside_secret", ".txt").toFile()
        outsideFile.writeText("TOP_SECRET_OUTSIDE_SANDBOX_TOKEN_98765")
        try {
            val (registry, _) = createRegistry(tempDir)
            val out = registry.execute(
                toolName = "local_analyze_text",
                argsJson = buildJsonObject {
                    put("path", outsideFile.absolutePath)
                    put("prompt", "summarize")
                }.toString(),
                defaultEnv = WorkspaceEnvType.INTERNAL,
                internalProject = "default",
                sessionId = "s1",
                messageId = "m1",
                agentSettings = AgentSettings(),
                searchSettings = SearchSettings()
            )
            assertTrue("Expected sandbox rejection or error", out.isError)
            assertFalse("Must not leak outside file contents", out.text.contains("TOP_SECRET_OUTSIDE_SANDBOX_TOKEN_98765"))
        } finally {
            outsideFile.delete()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `code mode enforces allowedBuiltInNames, disambiguates colliding server slugs, and exposes schedules area`() = runTest {
        val tempDir = Files.createTempDirectory("fm_f9_cm").toFile()
        try {
            val srv1 = McpServerEntity(
                id = "srv-a",
                name = "Сервер",
                transport = McpTransport.STREAMABLE_HTTP.name,
                endpoint = "http://127.0.0.1:9991/mcp",
                enabled = true,
                cachedToolsJson = Json.encodeToString(listOf(McpToolInfo("ping", "ping A")))
            )
            val srv2 = McpServerEntity(
                id = "srv-b",
                name = "Сервер",
                transport = McpTransport.STREAMABLE_HTTP.name,
                endpoint = "http://127.0.0.1:9992/mcp",
                enabled = true,
                cachedToolsJson = Json.encodeToString(listOf(McpToolInfo("pong", "pong B")))
            )
            val (registry, mcp) = createRegistry(tempDir, listOf(srv1, srv2))
            var observedSlugs: Map<String, String> = emptyMap()
            val runtime = object : CodeModeJsRuntime {
                override suspend fun execute(
                    code: String,
                    serverSlugs: Map<String, String>,
                    timeoutMs: Long,
                    maxCalls: Int,
                    dispatcher: CodeModeHostDispatcher
                ): CodeModeRunResult {
                    observedSlugs = serverSlugs
                    val res = dispatcher.dispatch("tool:run_command", """{"command":"echo hi"}""")
                    return CodeModeRunResult(
                        ok = res.ok,
                        valueJson = null,
                        errorMessage = if (res.ok) null else res.text,
                        trace = listOf(CodeModeCallTrace(1, "tool:run_command", res.ok, 1L, res.text))
                    )
                }
            }
            val engine = CodeModeEngine(
                builtInSpecsProvider = { registry.permissionToolSpecs().filterNot { it.name.startsWith("codemode_") } },
                mcpManager = mcp,
                jsRuntimeProvider = { runtime }
            )

            // Schedules area is listed in codemode_search area description (no duplicate "web")
            val searchSpec = CodeModeEngine.codeModeSpecs().first { it.name == "codemode_search" }
            val areaDesc = searchSpec.parametersSchema["properties"]!!.jsonObject["area"]!!.jsonObject["description"]!!.jsonPrimitive.content
            assertTrue("Expected schedules area in codemode_search description: $areaDesc", areaDesc.contains("schedules"))
            assertFalse("Unexpected stale web area in codemode_search description: $areaDesc", areaDesc.contains(", web,"))

            // Disambiguated slugs in execute + blocked built-in enforcement
            val execOut = engine.execute(
                code = "noop",
                timeoutSeconds = 10,
                innerToolInvoker = CodeModeInnerToolInvoker { _, _ -> ToolRunOutput("SHOULD_NOT_RUN", false) },
                allowedBuiltInNames = setOf("file_read")
            )
            assertTrue("Blocked built-in must fail in CodeModeEngine.execute", execOut.isError)
            assertEquals("Expected 2 distinct slugs for colliding Cyrillic servers: $observedSlugs", 2, observedSlugs.size)
            assertEquals(setOf("srv-a", "srv-b"), observedSlugs.values.toSet())

            // CodeModeSandboxJs strips trailing semicolons and guards BigInt/circular JSON serialization
            val script = CodeModeSandboxJs.buildSandboxHtml()
            assertTrue("Expected trailing semicolon stripping in wrapper", script.contains("replace(/;+\\s*\$/"))
            assertTrue("Expected safeReplacer in wrapper", script.contains("safeReplacer"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `api journal clears storageError flag once a subsequent database write succeeds`() = runTest {
        var failNext = true
        val rowsFlow = MutableStateFlow<List<ApiRequestLogEntity>>(emptyList())
        val fakeDao = object : ApiRequestLogDao {
            override fun observe(): Flow<List<ApiRequestLogEntity>> = rowsFlow
            override suspend fun upsert(row: ApiRequestLogEntity) {
                if (failNext) {
                    failNext = false
                    throw IllegalStateException("disk full")
                }
                rowsFlow.value = listOf(row)
            }
            override suspend fun prune() = Unit
            override suspend fun clear() { rowsFlow.value = emptyList() }
            override suspend fun interruptStale() = Unit
            override suspend fun stopTracking() = Unit
        }
        val journal = ApiJournal(fakeDao, backgroundScope, initiallyEnabled = true)
        val rec1 = ApiRequestRecord(
            id = "req-1",
            groupId = "grp-1",
            sessionId = "s1",
            purpose = "chat",
            provider = "OpenAI",
            model = "gpt",
            origin = "https://api.example.com",
            startedAt = 1000L,
            durationMs = 10L,
            firstByteMs = 5L,
            bytesRead = 10,
            httpCode = 200,
            exchanges = 1,
            outcome = "RUNNING",
            failure = ""
        )
        journal.hub.update(ActiveApiRequest(rec1, 0L, 0L, 60), persist = true)
        // Wait for channel worker to process failing write
        repeat(40) { if (!journal.storageError.value) delay(25) }
        assertTrue("Expected storageError=true after failing upsert", journal.storageError.value)

        // Subsequent clear succeeds -> storageError must reset to false
        journal.clear()
        repeat(40) { if (journal.storageError.value) delay(25) }
        assertFalse("Expected storageError=false after successful DB operation", journal.storageError.value)
    }
}
