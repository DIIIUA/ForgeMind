package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.agent.AgentToolRegistry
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
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.McpHostSettings
import com.forgemind.app.data.model.McpToolInfo
import com.forgemind.app.data.model.McpTransport
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.SearchSettings
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.mcp.ForgeMcpHostServer
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.web.WebScraperEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CodeModeEngineTests {

    private class InMemoryMcpDao : McpServerDao {
        private val map = linkedMapOf<String, McpServerEntity>()
        private val flow = MutableStateFlow<List<McpServerEntity>>(emptyList())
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

    /**
     * Deterministic JVM test runtime that interprets simple scripted actions:
     * lines of `CALL <target> <argsJson>` so tests can verify the real CodeModeEngine
     * dispatch, MCP resolution, approval gating, attachment/diff aggregation, and MCP Host filtering.
     */
    private class ScriptedTestJsRuntime : CodeModeJsRuntime {
        override suspend fun execute(
            code: String,
            serverSlugs: Map<String, String>,
            timeoutMs: Long,
            maxCalls: Int,
            dispatcher: CodeModeHostDispatcher
        ): CodeModeRunResult {
            val t0 = System.currentTimeMillis()
            val logs = mutableListOf<String>()
            val trace = mutableListOf<CodeModeCallTrace>()
            var lastText = ""
            var idx = 0
            for (raw in code.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("//")) continue
                if (line.startsWith("LOG ")) {
                    logs += line.removePrefix("LOG ")
                    continue
                }
                if (line.startsWith("CALL ")) {
                    idx++
                    if (idx > maxCalls) {
                        return CodeModeRunResult(
                            ok = false,
                            errorMessage = "Call limit exceeded ($maxCalls)",
                            logs = logs,
                            trace = trace,
                            durationMs = System.currentTimeMillis() - t0
                        )
                    }
                    val rest = line.removePrefix("CALL ").trim()
                    val sp = rest.indexOf(' ')
                    val target = if (sp > 0) rest.substring(0, sp) else rest
                    val argsJson = if (sp > 0) rest.substring(sp + 1).trim() else "{}"
                    val c0 = System.currentTimeMillis()
                    val res = dispatcher.dispatch(target, argsJson)
                    trace += CodeModeCallTrace(idx, target, res.ok, System.currentTimeMillis() - c0, res.text.take(80))
                    if (!res.ok) {
                        return CodeModeRunResult(
                            ok = false,
                            errorMessage = res.text,
                            logs = logs,
                            trace = trace,
                            durationMs = System.currentTimeMillis() - t0
                        )
                    }
                    lastText = res.text
                }
            }
            return CodeModeRunResult(
                ok = true,
                valueJson = lastText,
                logs = logs,
                trace = trace,
                durationMs = System.currentTimeMillis() - t0
            )
        }
    }

    private fun createEnv(tempDir: File, validateSchedule: (kotlinx.serialization.json.JsonObject) -> com.forgemind.app.scheduling.ScheduleToolProblem? = {null}): Triple<AgentToolRegistry, McpClientManager, InMemoryMcpDao> {
        val fakeCtx = object : ContextWrapper(null) {
            override fun getFilesDir(): File = tempDir
            override fun getApplicationContext() = this
        }
        val bridge = TermuxBridge(fakeCtx)
        val dao = InMemoryMcpDao()
        val chatFilesDir = File(tempDir, "chat_files").apply { mkdirs() }
        val mcpManager = McpClientManager(dao, bridge, chatFilesDir)
        val wm = WorkspaceManager(fakeCtx, bridge, NoopSnapshotDao())
        val registry = AgentToolRegistry(
            workspaceManager = wm,
            termuxBridge = bridge,
            mcpManager = mcpManager,
            webScraper = WebScraperEngine(fakeCtx),
            codeModeJsRuntime = ScriptedTestJsRuntime(),
            onValidateSchedule = validateSchedule
        )
        return Triple(registry, mcpManager, dao)
    }

    @Test fun `Code Mode container does not replace per-command permission choices`() = runTest {
        val dir = Files.createTempDirectory("forgemind_cm_permissions").toFile()
        try {
            val (registry, _, _) = createEnv(dir)
            val strict = AgentSettings(autoApproveSafe = false, autoApproveRead = false, autoApproveShell = false)
            assertFalse(registry.requiresApproval(CodeModeEngine.TOOL_EXECUTE, "{}", strict))
            assertFalse(registry.requiresApproval(CodeModeEngine.TOOL_SEARCH, "{}", strict))
            assertTrue(registry.requiresApproval("run_command", """{"command":"echo synthetic"}""", strict))
            assertFalse(registry.requiresApproval("run_command", """{"command":"echo synthetic"}""",
                strict.copy(allowedTools = listOf("run_command"))))
            assertTrue(registry.requiresApproval(CodeModeEngine.TOOL_EXECUTE, "{}",
                strict.copy(autoApproveAll = true, blockedTools = listOf(CodeModeEngine.TOOL_EXECUTE))))
        } finally { dir.deleteRecursively() }
    }

    @Test fun `configured permissions cover screen commands and Code Mode containers`() {
        val dir = Files.createTempDirectory("forgemind_cm_recovery").toFile()
        try {
            val (registry, _, _) = createEnv(dir)
            val full = AgentSettings(autoApproveAll = true)
            for (name in listOf(CodeModeEngine.TOOL_EXECUTE, CodeModeEngine.TOOL_SEARCH, "screen_act_tag", "screen_act_batch"))
                assertFalse(name, registry.requiresApproval(name, "{}", full))
            assertTrue(registry.requiresApproval("screen_act_tag", "{}", full.copy(blockedTools = listOf("screen_act_tag"))))
            val names = registry.permissionToolSpecs().map { it.name }
            assertEquals(registry.builtInToolCount() + 2, names.size)
            assertEquals(names.size, names.distinct().size)
            assertTrue(names.containsAll(listOf(CodeModeEngine.TOOL_EXECUTE, "run_command", "chat_manage")))
        } finally { dir.deleteRecursively() }
    }

    @Test fun `group and global controls replace stale screen command denials`() {
        val dir = Files.createTempDirectory("forgemind_group_permissions").toFile()
        try {
            val (registry, _, _) = createEnv(dir)
            val old = AgentSettings(blockedTools = listOf("screen_act_tag", CodeModeEngine.TOOL_EXECUTE))
            val group = com.forgemind.app.agent.ToolPermissionPolicy.setGroup(old,
                com.forgemind.app.agent.ToolPermissionGroup.BROWSER, true)
            assertFalse(registry.requiresApproval("screen_act_tag", "{}", group))
            assertTrue(registry.requiresApproval(CodeModeEngine.TOOL_EXECUTE, "{}", group))
            val all = com.forgemind.app.agent.ToolPermissionPolicy.preset(group, "ALL")
            assertFalse(registry.requiresApproval("screen_act_tag", "{}", all))
            assertFalse(registry.requiresApproval(CodeModeEngine.TOOL_EXECUTE, "{}", all))
            assertTrue(registry.requiresApproval("schedule_manage", """{"action":"list"}""",
                all.copy(blockedTools = listOf("schedule_manage"))))
            val readOnly=com.forgemind.app.agent.ToolPermissionPolicy.preset(AgentSettings(),"ASK")
                .copy(autoApproveRead=true)
            assertFalse(registry.requiresApproval("agent_team","""{"action":"profiles"}""",readOnly))
            assertTrue(registry.requiresApproval("agent_team","""{"action":"run"}""",readOnly))
            assertFalse(registry.requiresApproval("agent_team","""{"action":"run"}""",all))
            assertEquals(null,registry.validateArguments("agent_team","{}"))
            assertNotNull(registry.validateArguments("agent_team","""{"action":"run"}"""))
            assertNotNull(registry.validateArguments("agent_team","""{"action":"read"}"""))
        } finally { dir.deleteRecursively() }
    }

    @Test fun `screen schemas accept numeric coordinates duration and legacy batch input`() {
        val dir = Files.createTempDirectory("forgemind_screen_contract").toFile()
        try {
            val (registry, _, _) = createEnv(dir)
            val steps = """[{"action":"swipe","x1":540.5,"y1":1900,"x2":540.5,"y2":400,"duration_ms":250}]"""
            assertEquals(null, registry.validateArguments("screen_act_batch", """{"steps":$steps}"""))
            val legacy = kotlinx.serialization.json.buildJsonObject {
                put("steps_json", kotlinx.serialization.json.JsonPrimitive(steps))
            }.toString()
            assertEquals(null, registry.validateArguments("screen_act_batch", legacy))
            assertNotNull(registry.validateArguments("screen_act_batch", """{"steps":[]}"""))
            assertNotNull(registry.validateArguments("screen_act_batch", """{"steps":[{"action":"swipe","x1":"bad"}]}"""))
            assertEquals(null, registry.validateArguments("web_scrape_site", """{"url":"https://example.org"}"""))
        } finally { dir.deleteRecursively() }
    }

    @Test fun `automatically allowed native calls validate before reaching backend`() = runTest {
        val dir = Files.createTempDirectory("forgemind_native_validation").toFile()
        try {
            val (registry, _, _) = createEnv(dir)
            val result = registry.execute("run_command", """{"command":42}""",
                WorkspaceEnvType.INTERNAL, "synthetic", "owner", "message",
                AgentSettings(autoApproveAll = true), SearchSettings())
            assertTrue(result.isError)
            assertTrue(result.text.contains("No action was executed"))
            assertFalse(result.text.contains("Internal error"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun `current chat reads do not require a separate session discovery call`() {
        val dir = Files.createTempDirectory("forgemind_chat_contract").toFile()
        try {
            val (registry, _, _) = createEnv(dir)
            for (name in listOf("chat_read_session", "session_audit_log", "chat_export_markdown"))
                assertEquals(name, null, registry.validateArguments(name, "{}"))
            for (spec in registry.permissionToolSpecs()) {
                val props = spec.parametersSchema["properties"]!!.jsonObject
                val required = spec.parametersSchema["required"] as? kotlinx.serialization.json.JsonArray
                required?.forEach { assertTrue("${spec.name}: ${it.jsonPrimitive.content}", it.jsonPrimitive.content in props) }
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun `allow lists cannot silently enable task mode or mutate protected knowledge`() = runTest {
        val dir = Files.createTempDirectory("forgemind_cm_owner_consent").toFile()
        try {
            val (registry, _, _) = createEnv(dir)
            val full = AgentSettings(autoApproveAll = true, allowedTools = listOf("chat_manage", "knowledge_manage"))
            val plan = """{"action":"plan_enable","goal":"Synthetic goal","expected_revision":0}"""
            assertTrue(registry.requiresExecutionApproval("chat_manage", plan, full, WorkspaceEnvType.INTERNAL))
            assertTrue(registry.requiresUnrememberedApproval("chat_manage", plan, full, WorkspaceEnvType.INTERNAL))
            assertTrue(registry.requiresExecutionApproval("knowledge_manage", "{}", full, WorkspaceEnvType.INTERNAL))
            assertTrue(registry.requiresExecutionApproval("mcp_connect", """{"transport":"SSH_STDIO"}""", full, WorkspaceEnvType.INTERNAL))
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun `selectToolsForProvider exposes only codemode_search and codemode_execute when codeModeTools is true`() = runTest {
        val dir = Files.createTempDirectory("forgemind_cm_select").toFile()
        try {
            val (registry, _, _) = createEnv(dir)
            val all = registry.buildToolSpecs(AgentSettings(enableTools = true))
            val cfg = ProviderConfig(providerId = "openai", modelId = "gpt-5.4", contextWindow = 128_000)

            val cmTools = registry.selectToolsForProvider(all, cfg, AgentSettings(codeModeTools = true))
            assertEquals(listOf(CodeModeEngine.TOOL_SEARCH, CodeModeEngine.TOOL_EXECUTE), cmTools.map { it.name })

            val classicTools = registry.selectToolsForProvider(all, cfg, AgentSettings(codeModeTools = false))
            assertEquals(85, classicTools.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `codemode_search discovers built-ins and MCP servers with TypeScript declarations`() = runTest {
        val dir = Files.createTempDirectory("forgemind_cm_search").toFile()
        try {
            val (registry, _, dao) = createEnv(dir)
            val json = Json { encodeDefaults = true }
            dao.upsert(
                McpServerEntity(
                    id = "srv_cf",
                    name = "Cloudflare Docs",
                    endpoint = "https://docs.mcp.cloudflare.com/mcp",
                    transport = McpTransport.STREAMABLE_HTTP.name,
                    enabled = true,
                    cachedToolsJson = json.encodeToString(
                        listOf(
                            McpToolInfo(
                                name = "search_docs",
                                description = "Search Cloudflare Workers documentation",
                                inputSchemaJson = """{"type":"object","properties":{"query":{"type":"string"},"limit":{"type":"integer"}},"required":["query"]}"""
                            )
                        )
                    )
                )
            )

            // 1) Overview lists all areas and MCP slug
            val overview = registry.codeModeEngine.search()
            assertTrue(overview.contains("Built-in tools: 85"))
            assertTrue(overview.contains("mcp.cloudflare_docs"))
            assertTrue(overview.contains("files"))
            assertTrue(overview.contains("terminal"))

            // 2) Keyword search finds both built-in and MCP declarations
            val found = registry.codeModeEngine.search(query = "cloudflare")
            assertTrue(found.contains("mcp.cloudflare_docs.search_docs(args: { query: string; limit?: number }): Promise<any>;"))

            // 3) Exact tool lookup returns TS signature and full JSON schema
            val detail = registry.codeModeEngine.search(name = "file_read")
            assertTrue(detail.contains("tools.file_read("))
            assertTrue(detail.contains("\"properties\""))

            val mcpDetail = registry.codeModeEngine.search(name = "mcp.cloudflare_docs.search_docs")
            assertTrue(mcpDetail.contains("mcp.cloudflare_docs.search_docs("))
            assertTrue(mcpDetail.contains("search_docs"))

            // 4) Disabled MCP servers are excluded from default keyword search so built-ins rank cleanly,
            //    yet remain visible in overview, explicit server filter, and include_disabled_mcp=true
            dao.upsert(
                McpServerEntity(
                    id = "srv_disabled",
                    name = "Disabled Phone",
                    endpoint = "http://127.0.0.1:8080/mcp",
                    transport = McpTransport.STREAMABLE_HTTP.name,
                    enabled = false,
                    cachedToolsJson = json.encodeToString(
                        listOf(
                            McpToolInfo(
                                name = "phone_fs_list",
                                description = "List files directory on disabled server",
                                inputSchemaJson = """{"type":"object","properties":{}}"""
                            )
                        )
                    )
                )
            )
            val listSearch = registry.codeModeEngine.search(query = "list files")
            assertFalse("Disabled MCP tool must not appear in default search", listSearch.contains("phone_fs_list"))
            assertTrue("Built-in tools.list_files must appear in default search", listSearch.contains("tools.list_files"))

            val withDisabled = registry.codeModeEngine.search(query = "list files", includeDisabledMcp = true)
            assertTrue(withDisabled.contains("phone_fs_list"))

            val explicitDisabled = registry.codeModeEngine.search(server = "disabled_phone")
            assertTrue(explicitDisabled.contains("phone_fs_list"))
            assertTrue(explicitDisabled.contains("(disabled)"))

            // 5) Timeout constants support long vision/build batches (default 120s, cap 600s)
            assertEquals(120_000L, CodeModeEngine.DEFAULT_TIMEOUT_MS)
            assertEquals(600_000L, CodeModeEngine.MAX_TIMEOUT_MS)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `schedule_manage without action fails fast without prompting approval and device_clipboard round-trips`() = runTest {
        val dir = Files.createTempDirectory("forgemind_cm_clip_sched").toFile()
        try {
            val fakeCtx = object : ContextWrapper(null) {
                override fun getFilesDir(): File = dir
                override fun getApplicationContext() = this
            }
            val bridge = TermuxBridge(fakeCtx)
            val dao = InMemoryMcpDao()
            val mcpManager = McpClientManager(dao, bridge, File(dir, "chat_files").apply { mkdirs() })
            val wm = WorkspaceManager(fakeCtx, bridge, NoopSnapshotDao())
            var clipText = ""
            val registry = AgentToolRegistry(
                workspaceManager = wm,
                termuxBridge = bridge,
                mcpManager = mcpManager,
                webScraper = WebScraperEngine(fakeCtx),
                codeModeJsRuntime = ScriptedTestJsRuntime(),
                clipboardBridge = { action, text, _ ->
                    when (action) {
                        "set" -> {
                            clipText = text.orEmpty()
                            true to "ok"
                        }
                        "get" -> true to clipText
                        else -> false to "bad action"
                    }
                }
            )

            // 1) Empty schedule_manage({}) must NOT trigger approval and must return missing-action error immediately
            assertFalse(registry.requiresApproval("schedule_manage", "{}", AgentSettings()))
            assertFalse(registry.requiresUnrememberedApproval("schedule_manage", "{}", AgentSettings(), WorkspaceEnvType.INTERNAL))
            val emptySched = registry.execute(
                toolName = "schedule_manage",
                argsJson = "{}",
                defaultEnv = WorkspaceEnvType.INTERNAL,
                internalProject = "default",
                sessionId = "s1",
                messageId = "m1",
                agentSettings = AgentSettings(),
                searchSettings = SearchSettings()
            )
            assertTrue(emptySched.isError)
            assertTrue(emptySched.text.contains("action", ignoreCase = true))

            // Mutating schedule_manage still requires mandatory owner confirmation
            assertTrue(registry.requiresApproval("schedule_manage", """{"action":"create","prompt":"ping"}""", AgentSettings(autoApproveAll = true)))
            assertTrue(registry.requiresUnrememberedApproval("schedule_manage", """{"action":"create","prompt":"ping"}""", AgentSettings(autoApproveAll = true), WorkspaceEnvType.INTERNAL))

            // 2) device_clipboard set & get round-trip
            assertEquals("app", AgentToolRegistry.toolArea("device_clipboard"))
            val setRes = registry.execute(
                toolName = "device_clipboard",
                argsJson = """{"action":"set","text":"Hello ForgeMind Clipboard","label":"test"}""",
                defaultEnv = WorkspaceEnvType.INTERNAL,
                internalProject = "default",
                sessionId = "s1",
                messageId = "m2",
                agentSettings = AgentSettings(autoApproveAll = true),
                searchSettings = SearchSettings()
            )
            assertFalse(setRes.isError)
            assertTrue(setRes.text.contains("\"action\":\"set\""))

            val getRes = registry.execute(
                toolName = "device_clipboard",
                argsJson = """{"action":"get"}""",
                defaultEnv = WorkspaceEnvType.INTERNAL,
                internalProject = "default",
                sessionId = "s1",
                messageId = "m3",
                agentSettings = AgentSettings(autoApproveAll = true),
                searchSettings = SearchSettings()
            )
            assertFalse(getRes.isError)
            assertTrue(getRes.text.contains("Hello ForgeMind Clipboard"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `codemode_execute chains tools, aggregates diffs, and honors inner approval denials`() = runTest {
        val dir = Files.createTempDirectory("forgemind_cm_exec").toFile()
        try {
            val (registry, _, _) = createEnv(dir)

            // 1) Write then read inside one Code Mode execution
            val okRes = registry.execute(
                toolName = CodeModeEngine.TOOL_EXECUTE,
                argsJson = """{"code":"LOG step1\nCALL tool:file_write {\"path\":\"cm_note.txt\",\"content\":\"hello codemode\"}\nCALL tool:file_read {\"path\":\"cm_note.txt\"}"}""",
                defaultEnv = WorkspaceEnvType.INTERNAL,
                internalProject = "default",
                sessionId = "s1",
                messageId = "m1",
                agentSettings = AgentSettings(autoApproveAll = true),
                searchSettings = SearchSettings(),
                // Same complete native context used by Spark; the MCP Host read-only test below stays separate.
                codeModeAllowedBuiltIns = registry.permissionToolSpecs().map {it.name}.toSet()
            )
            assertFalse("Unexpected error: ${okRes.text}", okRes.isError)
            assertTrue(okRes.text.contains("hello codemode"))
            assertTrue(okRes.text.contains("step1"))
            assertTrue(okRes.text.contains("trace (2 calls, 2 ok"))
            assertFalse(okRes.diffText.isNullOrBlank())

            // 2) Inner approval gate denial blocks execution cleanly
            val deniedRes = registry.execute(
                toolName = CodeModeEngine.TOOL_EXECUTE,
                argsJson = """{"code":"CALL tool:run_command {\"command\":\"echo hi\"}"}""",
                defaultEnv = WorkspaceEnvType.INTERNAL,
                internalProject = "default",
                sessionId = "s1",
                messageId = "m2",
                agentSettings = AgentSettings(),
                searchSettings = SearchSettings(),
                codeModeInnerInvoker = CodeModeInnerToolInvoker { innerName, _ ->
                    ToolRunOutput("Пользователь отклонил $innerName", isError = true)
                }
            )
            assertTrue(deniedRes.isError)
            assertTrue(deniedRes.text.contains("Пользователь отклонил run_command"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `ForgeMcpHostServer Code Mode exposes 2 meta-tools and enforces shell-write and dangerous command guards inside JS`() = runTest {
        val dir = Files.createTempDirectory("forgemind_cm_host").toFile()
        val (registry, clientManager, _) = createEnv(dir)
        val host = ForgeMcpHostServer(toolRegistryProvider = { registry })
        try {
            val port = host.start(
                port = 0,
                requireAuth = false,
                exposeShellAndWrite = false,
                codeModeOnly = true
            ).getOrThrow()

            // Health reports codeModeOnly=true and toolsCount=2
            val http = OkHttpClient()
            http.newCall(Request.Builder().url("http://127.0.0.1:$port/health").get().build()).execute().use { resp ->
                assertEquals(200, resp.code)
                val obj = Json.parseToJsonElement(resp.body!!.string()).jsonObject
                assertTrue(obj["codeModeOnly"]!!.jsonPrimitive.boolean)
                assertEquals(2, obj["toolsCount"]!!.jsonPrimitive.int)
            }

            // MCP client discovers exactly 2 Cloudflare-style Code Mode tools
            val (srv, tools) = clientManager.connectDynamicServer(
                name = "forgemind-codemode",
                endpoint = "http://127.0.0.1:$port/mcp",
                transport = McpTransport.STREAMABLE_HTTP
            ).getOrThrow()
            assertEquals(listOf(CodeModeEngine.TOOL_SEARCH, CodeModeEngine.TOOL_EXECUTE), tools.map { it.name })

            // codemode_search hides disabled write tools when exposeShellAndWrite=false
            val searchRes = clientManager.callTool(srv.id, CodeModeEngine.TOOL_SEARCH, """{"area":"files"}""")
            assertFalse(searchRes.isError)
            assertTrue(searchRes.text.contains("tools.file_read"))
            assertFalse(searchRes.text.contains("tools.file_write"))

            // codemode_execute blocks file_write inside JS when exposeShellAndWrite=false
            val blockedWrite = clientManager.callTool(
                srv.id,
                CodeModeEngine.TOOL_EXECUTE,
                """{"code":"CALL tool:file_write {\"path\":\"x.txt\",\"content\":\"nope\"}"}"""
            )
            assertTrue(blockedWrite.isError)
            assertTrue(blockedWrite.text.contains("disabled", ignoreCase = true))

            // Read-only tool succeeds inside codemode_execute
            val okList = clientManager.callTool(
                srv.id,
                CodeModeEngine.TOOL_EXECUTE,
                """{"code":"CALL tool:list_files {}"}"""
            )
            assertFalse("list_files failed: ${okList.text}", okList.isError)
            assertTrue(okList.text.contains("README.md"))
        } finally {
            host.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `legacy AgentSettings and McpHostSettings JSON default to Cloudflare Code Mode enabled`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val agent = json.decodeFromString<AgentSettings>("""{"enableTools":true}""")
        assertTrue(agent.codeModeTools)

        val hostCfg = json.decodeFromString<McpHostSettings>("""{"enabled":true,"port":8765}""")
        assertTrue(hostCfg.codeModeOnly)

        assertEquals("cloudflare_docs", CodeModeSandboxJs.toJsSlug("Cloudflare Docs!"))
        assertEquals("s_123_mcp", CodeModeSandboxJs.toJsSlug("123-mcp"))
    }

    @Test fun `syntax adapters use actual file handler and retain canonical allowlist`() = runTest {
        val dir=Files.createTempDirectory("fm-adapter-handler").toFile()
        try {
            val (registry,_,_)=createEnv(dir)
            val code="CALL tool-pos:writeFile [\"alias.txt\",\"unique content\"]\nCALL tool:functions.readFile {\"filePath\":\"alias.txt\"}"
            val args=kotlinx.serialization.json.buildJsonObject {put("code",kotlinx.serialization.json.JsonPrimitive(code))}.toString()
            val output=registry.execute(CodeModeEngine.TOOL_EXECUTE,args,WorkspaceEnvType.INTERNAL,"default","s1","m1",
                AgentSettings(autoApproveAll=true),SearchSettings(),codeModeAllowedBuiltIns=registry.permissionToolSpecs().map {it.name}.toSet())
            assertFalse(output.text,output.isError);assertTrue(output.text.contains("unique content"))
            val denied=registry.execute(CodeModeEngine.TOOL_EXECUTE,args,WorkspaceEnvType.INTERNAL,"default","s1","m2",
                AgentSettings(autoApproveAll=true),SearchSettings(),codeModeAllowedBuiltIns=setOf("file_read"))
            assertTrue(denied.isError);assertTrue(denied.text.contains("file_write"));assertTrue(denied.text.contains("disabled"))
        } finally {dir.deleteRecursively()}
    }
    @Test fun `conflicts and invented tool names never dispatch an inner action`() = runTest {
        val dir=Files.createTempDirectory("fm-adapter-conflict").toFile()
        try {
            val (registry,_,_)=createEnv(dir);var calls=0
            for(code in listOf("CALL tool:writeFile {\"path\":\"a\",\"filePath\":\"b\",\"content\":\"x\"}","CALL tool:write {\"path\":\"a\",\"content\":\"x\"}")) {
                val args=kotlinx.serialization.json.buildJsonObject {put("code",kotlinx.serialization.json.JsonPrimitive(code))}.toString()
                val output=registry.execute(CodeModeEngine.TOOL_EXECUTE,args,WorkspaceEnvType.INTERNAL,"default","s1","m1",
                    AgentSettings(autoApproveAll=true),SearchSettings(),codeModeInnerInvoker=CodeModeInnerToolInvoker {_,_->calls++;ToolRunOutput("unexpected")})
                assertTrue(output.isError)
            }
            assertEquals(0,calls)
        } finally {dir.deleteRecursively()}
    }

    @Test fun `machine search exposes the same canonical schemas and budget without Markdown parsing`() = runTest {
        val dir=Files.createTempDirectory("fm-machine-search").toFile()
        try {
            val (registry,_,_)=createEnv(dir)
            val result=Json.parseToJsonElement(registry.codeModeEngine.search(name="writeFile",structured=true)).jsonObject
            val spec=result["tools"]!!.jsonArray.single().jsonObject
            assertEquals("file_write",spec["name"]!!.jsonPrimitive.content)
            assertTrue(spec["input_schema"]!!.jsonObject.containsKey("properties"))
            val output=registry.execute(CodeModeEngine.TOOL_EXECUTE,"""{"code":"CALL tool:file_read {\"path\":\"missing.txt\"}"}""",WorkspaceEnvType.INTERNAL,"default","s1","m1",AgentSettings(autoApproveAll=true),SearchSettings())
            assertTrue(output.isError);assertEquals(40,output.structuredData!!["max_calls"]!!.jsonPrimitive.int)
            assertEquals(39,output.structuredData!!["remaining_calls"]!!.jsonPrimitive.int)
            assertEquals(1,output.structuredData!!["failure_groups"]!!.jsonArray.size)
        } finally {dir.deleteRecursively()}
    }

    @Test fun `create-only write and outgoing file snapshot preserve user name and source`() = runTest {
        val dir=Files.createTempDirectory("fm-file-contract").toFile()
        try {
            val (registry,_,_)=createEnv(dir)
            suspend fun invoke(name:String,args:String)=registry.execute(name,args,WorkspaceEnvType.INTERNAL,"default","s1","m1",AgentSettings(autoApproveAll=true),SearchSettings())
            assertFalse(invoke("file_write","""{"path":"report.txt","content":"original","overwrite":false}""").isError)
            assertTrue(invoke("file_write","""{"path":"report.txt","content":"lost","overwrite":false}""").isError)
            val conflict=invoke("file_write","""{"path":"report.txt","content":"lost","overwrite":false,"expected_sha256":"observed-hash"}""")
            assertEquals("CONFLICTING_ARGUMENTS",conflict.errorCode)
            val sent=invoke("send_file_to_chat","""{"path":"report.txt"}""")
            assertFalse(sent.text,sent.isError);assertEquals("report.txt",sent.outgoingAttachments.single().name)
            assertEquals("report.txt",sent.structuredData!!["source_path"]!!.jsonPrimitive.content)
            assertEquals("original",File(sent.outgoingAttachments.single().localPath).readText())
            assertTrue(invoke("file_read","""{"path":"report.txt"}""").text.contains("original"))
        } finally {dir.deleteRecursively()}
    }

    @Test fun `ambiguous MCP server prefix never chooses an arbitrary endpoint`() = runTest {
        val dir=Files.createTempDirectory("fm-mcp-ambiguous").toFile();val server=okhttp3.mockwebserver.MockWebServer()
        server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("""{"jsonrpc":"2.0","id":1,"result":{"content":[{"type":"text","text":"should not run"}]}}"""));server.start()
        try {
            val (registry,_,dao)=createEnv(dir)
            dao.upsert(McpServerEntity("a","Allsys One",endpoint=server.url("/one").toString(),enabled=true))
            dao.upsert(McpServerEntity("b","Allsys Two",endpoint=server.url("/two").toString(),enabled=true))
            val output=registry.execute(CodeModeEngine.TOOL_EXECUTE,"""{"code":"CALL mcp_call:Allsys:generate {}"}""",WorkspaceEnvType.INTERNAL,"default","s1","m1",AgentSettings(autoApproveAll=true),SearchSettings())
            assertTrue(output.isError);assertEquals(0,server.requestCount)
        } finally {server.shutdown();dir.deleteRecursively()}
    }

    @Test fun `MCP names containing hyphens receive valid JS bracket expressions and exact schemas`() = runTest {
        val dir=Files.createTempDirectory("fm-mcp-member-syntax").toFile()
        try {
            val (registry,_,dao)=createEnv(dir)
            dao.upsert(McpServerEntity("srv","Test",endpoint="http://127.0.0.1:1/unused",enabled=false,
                cachedToolsJson="""[{"name":"generate-image","inputSchemaJson":"{\"type\":\"object\",\"properties\":{}}"}]"""))
            val detail=Json.parseToJsonElement(registry.codeModeEngine.search(name="mcp.test.generate-image",structured=true)).jsonObject
            val spec=detail["tools"]!!.jsonArray.single().jsonObject
            assertEquals("mcp.test[\"generate-image\"]",spec["call"]!!.jsonPrimitive.content)
            assertEquals("generate-image",spec["name"]!!.jsonPrimitive.content)
            assertTrue(spec["input_schema"]!!.jsonObject.containsKey("properties"))
        } finally {dir.deleteRecursively()}
    }

    @Test fun `delete preview preserves an entire directory and explicit actual delete still works`() = runTest {
        val dir = Files.createTempDirectory("fm-delete-preview").toFile()
        try {
            val (registry, _, _) = createEnv(dir)
            suspend fun call(name: String, args: String) = registry.execute(name, args, WorkspaceEnvType.INTERNAL,
                "default", "s1", "m1", AgentSettings(autoApproveAll = true), SearchSettings())
            assertFalse(call("file_write", """{"path":"_temp/probe/a.txt","content":"original A"}""").isError)
            assertFalse(call("file_write", """{"path":"_temp/probe/nested/b.txt","content":"original B"}""").isError)
            val preview = call("file_delete", """{"path":"_temp/probe","dry_run":true}""")
            assertFalse(preview.text, preview.isError)
            assertTrue(preview.structuredData!!["dry_run"]!!.jsonPrimitive.boolean)
            assertFalse(preview.structuredData!!["deleted"]!!.jsonPrimitive.boolean)
            assertTrue(call("file_read", """{"path":"_temp/probe/a.txt"}""").text.contains("original A"))
            assertTrue(call("file_read", """{"path":"_temp/probe/nested/b.txt"}""").text.contains("original B"))
            val actual = call("file_delete", """{"path":"_temp/probe","dry_run":false}""")
            assertFalse(actual.text, actual.isError)
            assertTrue(actual.structuredData!!["deleted"]!!.jsonPrimitive.boolean)
            assertTrue(call("file_read", """{"path":"_temp/probe/a.txt"}""").isError)
        } finally { dir.deleteRecursively() }
    }

    @Test fun `invalid or misspelled delete safety flags fail before touching the file`() = runTest {
        val dir = Files.createTempDirectory("fm-delete-invalid-flags").toFile()
        try {
            val (registry, _, _) = createEnv(dir)
            suspend fun call(name: String, args: String) = registry.execute(name, args, WorkspaceEnvType.INTERNAL,
                "default", "s1", "m1", AgentSettings(autoApproveAll = true), SearchSettings())
            assertFalse(call("file_write", """{"path":"_temp/keep.txt","content":"keep me"}""").isError)
            for (args in listOf(
                """{"path":"_temp/keep.txt","dry_run":"true"}""",
                """{"path":"_temp/keep.txt","dryRun":true}""",
                """{"path":"_temp/keep.txt","dry_run_only":true}""")) {
                val rejected = call("file_delete", args)
                assertEquals("INVALID_ARGUMENTS", rejected.errorCode)
                assertTrue(call("file_read", """{"path":"_temp/keep.txt"}""").text.contains("keep me"))
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun `Code Mode normalizes camel case preview flags without deleting the target`() = runTest {
        val dir = Files.createTempDirectory("fm-delete-codemode-preview").toFile()
        try {
            val (registry, _, _) = createEnv(dir)
            suspend fun call(name: String, args: String) = registry.execute(name, args, WorkspaceEnvType.INTERNAL,
                "default", "s1", "m1", AgentSettings(autoApproveAll = true), SearchSettings())
            assertFalse(call("file_write", """{"path":"_temp/keep.txt","content":"keep me"}""").isError)
            val output = call(CodeModeEngine.TOOL_EXECUTE,
                """{"code":"CALL tool:fileDelete {\"path\":\"_temp/keep.txt\",\"dryRun\":true}"}""")
            assertFalse(output.text, output.isError)
            assertTrue(call("file_read", """{"path":"_temp/keep.txt"}""").text.contains("keep me"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun `unsupported previews of other mutations and environment root delete are rejected`() = runTest {
        val dir = Files.createTempDirectory("fm-delete-fail-closed").toFile()
        try {
            val (registry, _, _) = createEnv(dir)
            suspend fun call(name: String, args: String) = registry.execute(name, args, WorkspaceEnvType.INTERNAL,
                "default", "s1", "m1", AgentSettings(autoApproveAll = true), SearchSettings())
            assertFalse(call("file_write", """{"path":"_temp/keep.txt","content":"keep me"}""").isError)
            for ((name, args) in listOf(
                "file_append" to """{"path":"_temp/keep.txt","text":"changed","dry_run":true}""",
                "file_move" to """{"source_path":"_temp/keep.txt","target_path":"_temp/moved.txt","dry_run":true}""",
                "archive_extract" to """{"archive_path":"_temp/probe.zip","dry_run":true}""",
                "transfer_file" to """{"source_env":"internal","source_path":"_temp/keep.txt","target_env":"internal","target_path":"_temp/moved.txt","move":true,"dry_run":true}""")) {
                val rejected = call(name, args)
                assertEquals(name, "INVALID_ARGUMENTS", rejected.errorCode)
                assertTrue(rejected.text.contains("dry_run"))
                assertTrue(call("file_read", """{"path":"_temp/keep.txt"}""").text.contains("keep me"))
            }
            for (path in listOf(".", "_temp/..", "../outside")) {
                val args = kotlinx.serialization.json.buildJsonObject {
                    put("path", kotlinx.serialization.json.JsonPrimitive(path))
                    put("dry_run", kotlinx.serialization.json.JsonPrimitive(true))
                }.toString()
                assertTrue(call("file_delete", args).isError)
                assertTrue(call("file_read", """{"path":"_temp/keep.txt"}""").text.contains("keep me"))
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun `invalid memory proposals and empty waits are validation results not internal failures`() = runTest {
        val dir=Files.createTempDirectory("fm-boundary-validation").toFile()
        try {
            val (registry,_,_)=createEnv(dir)
            for ((name,args) in listOf(
                "memory_propose" to """{"content":"note without title"}""",
                "memory_propose" to """{"title":"note without content"}""",
                "memory_propose" to """{"action":"delete"}""",
                "wait_command_tasks" to """{"task_ids":[]}""")) {
                val out=registry.execute(name,args,WorkspaceEnvType.INTERNAL,"default","s","m",AgentSettings(autoApproveAll=true),SearchSettings())
                assertTrue(out.text,out.isError);assertEquals(name,"INVALID_ARGUMENTS",out.errorCode)
                assertFalse(out.text.contains("Внутренняя ошибка"));assertEquals(false,out.retryable)
            }
        } finally {dir.deleteRecursively()}
    }

    @Test fun `missing snapshot returns a stable visible code for preview and actual restore`() = runTest {
        val dir=Files.createTempDirectory("fm-snapshot-missing").toFile()
        try {
            val (registry,_,_)=createEnv(dir)
            for (dry in listOf(true,false)) {
                val out=registry.execute("snapshot_restore","""{"snapshot_id":"missing-id","dry_run":$dry}""",
                    WorkspaceEnvType.INTERNAL,"default","s","m",AgentSettings(autoApproveAll=true),SearchSettings())
                assertTrue(out.text,out.isError);assertEquals("SNAPSHOT_NOT_FOUND",out.errorCode)
                assertTrue(out.text.contains("SNAPSHOT_NOT_FOUND"));assertEquals(false,out.retryable)
                assertEquals("SNAPSHOT_NOT_FOUND",out.structuredData!!["error_code"]!!.jsonPrimitive.content)
            }
        } finally {dir.deleteRecursively()}
    }

    @Test fun `catalog limit is honored through the real native dispatch and all pages remain readable`() = runTest {
        val dir=Files.createTempDirectory("fm-catalog-paging").toFile()
        try {
            val (registry,_,_)=createEnv(dir)
            val names=mutableListOf<String>();var offset=0
            do {
                val out=registry.execute("capabilities_catalog","""{"area":"files","limit":5,"offset":$offset}""",
                    WorkspaceEnvType.INTERNAL,"default","s","m",AgentSettings(autoApproveAll=true),SearchSettings())
                assertFalse(out.text,out.isError);val page=Json.parseToJsonElement(out.text).jsonObject
                val tools=page["tools"]!!.jsonArray;assertTrue(tools.size<=5)
                names+=tools.map {it.jsonObject["name"]!!.jsonPrimitive.content}
                val next=page["next_offset"]?.jsonPrimitive?.int
                if(next==null) break
                assertTrue(next>offset);offset=next
            } while(true)
            val expected=registry.permissionToolSpecs().filter {AgentToolRegistry.toolArea(it.name)=="files"}.map {it.name}
            assertEquals(expected.sorted(),names.sorted());assertEquals(names.size,names.distinct().size)
        } finally {dir.deleteRecursively()}
    }

    @Test fun `an unavailable video tool does not label working image configuration as unavailable media`() = runTest {
        val dir=Files.createTempDirectory("fm-partial-media").toFile()
        try {
            val (registry,mcp,_)=createEnv(dir)
            val engine=CodeModeEngine(builtInSpecsProvider={registry.permissionToolSpecs()},mcpManager=mcp,
                jsRuntimeProvider={ScriptedTestJsRuntime()},capabilityAvailabilityProvider={
                    com.forgemind.app.agent.LiveCapabilityAvailability(readyImageEndpoints=1,readyVideoEndpoints=0)
                })
            val text=engine.search(query="media_generate",mode="text",includeMcp=false)
            assertTrue(text.contains("media_generate_image"))
            assertFalse(text.contains("subsystems: media"))
            val data=Json.parseToJsonElement(engine.search(query="media_generate",mode="text",includeMcp=false,structured=true)).jsonObject
            val names=data["tools"]!!.jsonArray.map {it.jsonObject["name"]!!.jsonPrimitive.content}
            assertTrue("media_generate_image" in names);assertFalse("media_generate_video" in names)
        } finally {dir.deleteRecursively()}
    }


    @Test fun `approval-only workspace projection is live read-only and scoped to the calling chat`() = runTest {
        val dir=Files.createTempDirectory("fm-approval-projection").toFile()
        try {
            val (registry,_,_)=createEnv(dir)
            var pending=listOf(com.forgemind.app.data.model.PendingApproval("one","knowledge_manage","","",sessionId="s1",
                argumentsJson="""{"action":"index","path":"PRIVATE_PATH"}"""),
                com.forgemind.app.data.model.PendingApproval("foreign","knowledge_manage","","",sessionId="other"))
            registry.bindApprovalDiagnostics {pending}
            suspend fun call(args:String)=registry.execute("agent_workspace_status",args,WorkspaceEnvType.INTERNAL,
                "default","s1","m",AgentSettings(autoApproveAll=true),SearchSettings())
            val first=call("""{"sections":["approvals"]}""")
            assertFalse(first.text,first.isError);val rows=first.structuredData!!["pending_approvals"]!!.jsonArray
            assertEquals(1,rows.size);assertEquals("one",rows.single().jsonObject["approval_id"]!!.jsonPrimitive.content)
            assertFalse(first.text.contains("PRIVATE_PATH"));assertFalse(first.text.contains("foreign"))
            pending=emptyList()
            assertTrue(call("""{"sections":["approvals"]}""").structuredData!!["pending_approvals"]!!.jsonArray.isEmpty())
            assertEquals("INVALID_ARGUMENTS",call("""{"sections":["approvals"],"cleanup_scope":"all_temp"}""").errorCode)
        } finally {dir.deleteRecursively()}
    }
    @Test fun `knowledge prerequisites and schedule conflicts fail before an owner wait or mutation`() = runTest {
        val dir=Files.createTempDirectory("fm-approval-preflight").toFile()
        try {
            var task=com.forgemind.app.scheduling.ScheduledPrompt("task","s1","Test","Synthetic",dateTime="2050-01-01T10:00:00Z",enabled=false,revision=4)
            val (registry,_,_)=createEnv(dir) {args->com.forgemind.app.scheduling.ScheduleToolPolicy.validate(args,listOf(task))}
            for(args in listOf("""{"action":"remove","document_id":"doc"}""", """{"action":"index"}""",
                """{"action":"index","path":"x","document_id":"doc"}"""))
                assertEquals("INVALID_ARGUMENTS",registry.validateForExecution("knowledge_manage",args)!!.errorCode)
            val args="""{"action":"update","id":"task","expected_revision":4,"prompt":"approved change"}"""
            assertNull(registry.validateForExecution("schedule_manage",args))
            task=task.copy(revision=5,prompt="new owner change")
            val out=registry.execute("schedule_manage",args,WorkspaceEnvType.INTERNAL,"default","s1","m",
                AgentSettings(autoApproveAll=true),SearchSettings(),userConfirmed=true)
            assertEquals("SCHEDULE_REVISION_CONFLICT",out.errorCode);assertEquals(5L,out.structuredData!!["current_revision"]!!.jsonPrimitive.content.toLong())
            val schema=registry.permissionToolSpecs().single {it.name=="knowledge_manage"}.parametersSchema
            assertTrue(schema.toString().contains("expected_revision"))
            assertTrue(registry.requiresUnrememberedApproval("knowledge_manage","""{"action":"index","path":"x"}""",
                AgentSettings(autoApproveAll=true),WorkspaceEnvType.INTERNAL))
        } finally {dir.deleteRecursively()}
    }

}
