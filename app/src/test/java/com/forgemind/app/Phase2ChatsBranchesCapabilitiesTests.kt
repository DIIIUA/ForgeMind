package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.agent.LiveCapabilityAvailability
import com.forgemind.app.agent.ModelFallbackSequence
import com.forgemind.app.agent.ToolCatalog
import com.forgemind.app.agent.codemode.CodeModeEngine
import com.forgemind.app.agent.codemode.CodeModeHostDispatcher
import com.forgemind.app.agent.codemode.CodeModeJsRuntime
import com.forgemind.app.agent.codemode.CodeModeRunResult
import com.forgemind.app.agent.team.AgentTeamPolicy
import com.forgemind.app.agent.team.AgentTeamRecord
import com.forgemind.app.agent.team.GroupConversationPolicy
import com.forgemind.app.agent.team.GroupConversationState
import com.forgemind.app.agent.team.GroupParticipant
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.archive.ArchiveCopyPlanner
import com.forgemind.app.data.archive.ChatArchiveBundle
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.history.ChatLineagePolicy
import com.forgemind.app.data.history.ChatLineageResolver
import com.forgemind.app.data.history.ChatOriginMeta
import com.forgemind.app.data.history.ChatRelationKind
import com.forgemind.app.data.model.ToolExecutionCard
import com.forgemind.app.data.model.ToolExecutionStatus
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.data.sync.HistorySyncGraph
import com.forgemind.app.data.sync.HistorySyncSnapshot
import com.forgemind.app.llm.LlmToolSpec
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.ui.components.ChatSlashCommandRegistry
import com.forgemind.app.ui.components.ChatWorkMode
import com.forgemind.app.ui.components.ProjectProfileReader
import com.forgemind.app.ui.components.ToolCardPresentationFormatter
import com.forgemind.app.ui.components.ToolQuickJump
import com.forgemind.app.web.WebScraperEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

class Phase2ChatsBranchesCapabilitiesTests {

    @get:Rule
    val temp = TemporaryFolder()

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

    private class StubJsRuntime : CodeModeJsRuntime {
        override suspend fun execute(
            code: String,
            serverSlugs: Map<String, String>,
            timeoutMs: Long,
            maxCalls: Int,
            dispatcher: CodeModeHostDispatcher
        ): CodeModeRunResult = CodeModeRunResult(ok = true, valueJson = "{}", durationMs = 1L)
    }

    private fun session(id: String, title: String = id, updatedAt: Long = 100L) =
        ChatSessionEntity(id = id, title = title, createdAt = updatedAt, updatedAt = updatedAt)

    // -------------------------------------------------------------------------
    // 1. Chat Lineage Graph, Legacy Fallback, Cycle Safety & Prompt Exclusion
    // -------------------------------------------------------------------------

    @Test
    fun lineageResolverConnectsExplicitOriginsGroupsTeamsLegacyFragmentsAndGuardsCycles() {
        val parent = session("parent", "ForgeMind Architecture", updatedAt = 500L)
        val fragChild = session("frag-child", "Auth token flow", updatedAt = 490L)
        val contChild = session("cont-child", "ForgeMind Architecture · next", updatedAt = 480L)
        val groupChild = session("grp-child", "Reviewer", updatedAt = 470L)
        val groupChild2 = session("grp-child-2", "Architect", updatedAt = 465L)
        val teamChild = session("team-child", "Gemini compare", updatedAt = 460L)
        val legacyRu = session("legacy-ru", "Old RU branch", updatedAt = 450L)
        val legacyEn = session("legacy-en", "Old EN branch", updatedAt = 440L)
        val cycleA = session("cyc-a", "Cycle A", updatedAt = 430L)
        val cycleB = session("cyc-b", "Cycle B", updatedAt = 420L)

        val originRows = listOf(
            ChatLineagePolicy.originRow(
                sessionId = fragChild.id,
                meta = ChatOriginMeta(
                    kind = ChatRelationKind.FRAGMENT_BRANCH.name,
                    parentSessionId = parent.id,
                    parentTitleSnapshot = parent.title,
                    sourceMessageId = "msg-42",
                    sourceExcerptPreview = "OAuth refresh token rotation",
                    mergedIntoSessionId = parent.id,
                    mergedAt = 600L
                ),
                now = 490L
            ),
            ChatLineagePolicy.originRow(
                sessionId = contChild.id,
                meta = ChatOriginMeta(
                    kind = ChatRelationKind.PROJECT_CONTINUE.name,
                    parentSessionId = parent.id,
                    parentTitleSnapshot = parent.title
                ),
                now = 480L
            ),
            ChatLineagePolicy.originRow(
                sessionId = cycleA.id,
                meta = ChatOriginMeta(parentSessionId = cycleB.id),
                now = 430L
            ),
            ChatLineagePolicy.originRow(
                sessionId = cycleB.id,
                meta = ChatOriginMeta(parentSessionId = cycleA.id),
                now = 420L
            )
        )

        val groupState = GroupConversationState(
            sessionId = parent.id,
            groupId = "g1",
            enabled = true,
            participants = listOf(
                GroupParticipant(
                    childSessionId = groupChild.id,
                    role = "Reviewer",
                    providerId = "synthetic",
                    modelId = "m1"
                ),
                GroupParticipant(
                    childSessionId = groupChild2.id,
                    role = "Architect",
                    providerId = "synthetic",
                    modelId = "m2"
                )
            )
        )
        val groupRows = listOf(GroupConversationPolicy.row(groupState, createdAt = 470L))

        val teamRec = AgentTeamRecord(
            groupId = "cmp1",
            parentSessionId = parent.id,
            parentMessageId = "pm-1",
            parentRunId = AgentTeamPolicy.runId(parent.id),
            childSessionId = teamChild.id,
            answerMessageId = "ans-1",
            role = "Gemini",
            providerId = "gemini",
            modelId = "gemini-2.5-pro",
            createdAt = 460L,
            status = "done"
        )
        val teamRows = listOf(
            ChatMessageEntity(
                id = AgentTeamPolicy.metadataId(teamChild.id),
                sessionId = teamChild.id,
                orderIndex = -1,
                role = "SYSTEM",
                content = AgentTeamPolicy.json.encodeToString(teamRec),
                toolCallId = parent.id,
                toolName = AgentTeamPolicy.RECORD_TOOL,
                parentMessageId = "team-detached:${teamChild.id}",
                createdAt = 460L
            )
        )

        val legacyFirstUser = mapOf(
            legacyRu.id to "Продолжим обсуждение фрагмента из чата «ForgeMind Architecture» (сообщение msg-ru-1):\n\nРазберём кэш",
            legacyEn.id to "Let's continue discussing a fragment from chat \"ForgeMind Architecture\" (message msg-en-2):\n\nCheck lock"
        )

        val graph = ChatLineageResolver.resolve(
            sessions = listOf(parent, fragChild, contChild, groupChild, groupChild2, teamChild, legacyRu, legacyEn, cycleA, cycleB),
            originRows = originRows,
            groupRows = groupRows,
            teamRows = teamRows,
            internalForkCounts = mapOf(parent.id to 2),
            legacyFirstUserRows = legacyFirstUser
        )

        val parentLineage = graph.lineageOf(parent.id)
        assertNotNull(parentLineage)
        assertEquals(2, parentLineage!!.internalForkCount)
        assertEquals(2, parentLineage.groupParticipantCount)
        assertTrue(parentLineage.groupEnabled)
        assertTrue(graph.hasBranchActivity(parent.id))

        val kids = graph.childrenOf(parent.id)
        assertEquals(
            listOf(fragChild.id, contChild.id, groupChild.id, groupChild2.id, teamChild.id, legacyRu.id, legacyEn.id),
            kids
        )

        assertEquals(ChatRelationKind.FRAGMENT_BRANCH, graph.lineageOf(fragChild.id)?.relationKind)
        assertEquals(parent.id, graph.lineageOf(fragChild.id)?.mergedIntoSessionId)
        assertEquals(ChatRelationKind.PROJECT_CONTINUE, graph.lineageOf(contChild.id)?.relationKind)
        assertEquals(ChatRelationKind.GROUP_PARTICIPANT, graph.lineageOf(groupChild.id)?.relationKind)
        assertEquals("Reviewer", graph.lineageOf(groupChild.id)?.roleLabel)
        assertEquals(ChatRelationKind.TEAM_COMPARISON, graph.lineageOf(teamChild.id)?.relationKind)
        assertEquals(parent.id, graph.lineageOf(legacyRu.id)?.parentSessionId)
        assertEquals("msg-ru-1", graph.lineageOf(legacyRu.id)?.sourceMessageId)
        assertEquals(parent.id, graph.lineageOf(legacyEn.id)?.parentSessionId)
        assertEquals("msg-en-2", graph.lineageOf(legacyEn.id)?.sourceMessageId)

        // Two-node cycle must be broken cleanly when populating childrenByParent
        assertTrue(graph.childrenOf(cycleA.id).isEmpty())
        assertTrue(graph.childrenOf(cycleB.id).isEmpty())
    }

    @Test
    fun branchOriginRowIsExcludedFromPromptEventsAndHandoffCardsRoundTrip() {
        assertTrue(ChatLineagePolicy.ORIGIN_TOOL in ModelFallbackSequence.NON_PROMPT_EVENT_TOOL_NAMES)

        val mergeText = ChatLineagePolicy.formatMergeContext(
            sourceTitle = "API \"v2\" branch",
            sourceSessionId = "branch-9",
            modeTag = "summary",
            body = "Key findings: keep schema v17.",
            userNote = "Integrate into main plan"
        )
        val mergeMsg = ChatMessageEntity(
            id = "m-merge",
            sessionId = "main-1",
            orderIndex = 3,
            role = "USER",
            content = mergeText,
            toolCallId = "branch-9",
            toolName = ChatLineagePolicy.MERGE_CONTEXT_TOOL,
            createdAt = 100L
        )
        val parsedMerge = ChatLineagePolicy.parseHandoffCard(mergeMsg)
        assertNotNull(parsedMerge)
        assertTrue(parsedMerge!!.isMerge)
        assertFalse(parsedMerge.isContinue)
        assertEquals("branch-9", parsedMerge.sourceSessionId)
        assertEquals("API 'v2' branch", parsedMerge.sourceTitle)
        assertEquals("summary", parsedMerge.modeLabel)
        assertTrue(parsedMerge.body.contains("Key findings: keep schema v17."))

        val contText = ChatLineagePolicy.formatContinueContext(
            folderName = "Backend",
            sourceTitle = "Day 1",
            sourceSessionId = "day-1",
            modeTag = "full",
            body = "[USER]\nDesign API",
            projectProfileText = """{"stack":"Kotlin"}""",
            userNote = "Finish tests"
        )
        val contMsg = ChatMessageEntity(
            id = "m-cont",
            sessionId = "day-2",
            orderIndex = 0,
            role = "USER",
            content = contText,
            toolCallId = "day-1",
            toolName = ChatLineagePolicy.CONTINUE_CONTEXT_TOOL,
            createdAt = 200L
        )
        val parsedCont = ChatLineagePolicy.parseHandoffCard(contMsg)
        assertNotNull(parsedCont)
        assertFalse(parsedCont!!.isMerge)
        assertTrue(parsedCont.isContinue)
        assertEquals("day-1", parsedCont.sourceSessionId)
        assertEquals("Day 1", parsedCont.sourceTitle)
        assertEquals("full", parsedCont.modeLabel)
        assertTrue(parsedCont.body.contains("PROJECT PROFILE"))
    }

    @Test
    fun archiveCopyPlannerRemapsBranchOriginAndHandoffLinksAndPassesHistorySyncGraph() {
        val parent = session("parent-s", "Parent")
        val child = session("child-s", "Child")
        val parentMsg = ChatMessageEntity(
            id = "pm-1",
            sessionId = parent.id,
            orderIndex = 0,
            role = "ASSISTANT",
            content = "Original answer",
            createdAt = 10L
        )
        val originRow = ChatLineagePolicy.originRow(
            sessionId = child.id,
            meta = ChatOriginMeta(
                kind = ChatRelationKind.FRAGMENT_BRANCH.name,
                parentSessionId = parent.id,
                parentTitleSnapshot = parent.title,
                sourceMessageId = parentMsg.id,
                sourceExcerptPreview = "Original",
                mergedIntoSessionId = parent.id,
                mergedAt = 30L
            ),
            now = 20L
        )
        val mergeRow = ChatMessageEntity(
            id = "pm-2",
            sessionId = parent.id,
            orderIndex = 1,
            role = "USER",
            content = ChatLineagePolicy.formatMergeContext(child.title, child.id, "full", "Merged body"),
            toolCallId = child.id,
            toolName = ChatLineagePolicy.MERGE_CONTEXT_TOOL,
            parentMessageId = parentMsg.id,
            createdAt = 30L
        )

        val originalBundle = ChatArchiveBundle(
            exportedAt = 100L,
            sessions = listOf(parent, child),
            messages = listOf(parentMsg, originRow, mergeRow)
        )

        val copyPlan = ArchiveCopyPlanner.plan(originalBundle, UUID.randomUUID().toString())
        val copied = copyPlan.bundle

        val newParent = copied.sessions.first { it.title.startsWith("Parent") }
        val newChild = copied.sessions.first { it.title.startsWith("Child") }
        assertNotEquals(parent.id, newParent.id)
        assertNotEquals(child.id, newChild.id)

        val copiedOrigin = copied.messages.single { it.toolName == ChatLineagePolicy.ORIGIN_TOOL }
        assertEquals(ChatLineagePolicy.originRowId(newChild.id), copiedOrigin.id)
        assertEquals(ChatLineagePolicy.originParentKey(newChild.id), copiedOrigin.parentMessageId)
        assertEquals(newParent.id, copiedOrigin.toolCallId)
        val decodedOrigin = ChatLineagePolicy.decodeOrigin(copiedOrigin)
        assertNotNull(decodedOrigin)
        assertEquals(newParent.id, decodedOrigin!!.parentSessionId)
        assertEquals(newParent.id, decodedOrigin.mergedIntoSessionId)
        assertNotEquals(parentMsg.id, decodedOrigin.sourceMessageId)
        assertTrue(copied.messages.any { it.id == decodedOrigin.sourceMessageId && it.sessionId == newParent.id })

        val copiedMerge = copied.messages.single { it.toolName == ChatLineagePolicy.MERGE_CONTEXT_TOOL }
        assertEquals(newChild.id, copiedMerge.toolCallId)

        // Must pass HistorySyncGraph validation cleanly
        HistorySyncSnapshot.capture(UUID.randomUUID().toString(), temp.root) { sink ->
            copied.sessions.forEach(sink::session)
            copied.messages.forEach(sink::message)
        }.use { snap ->
            HistorySyncGraph.capture(snap).requireValid()
        }
    }

    // -------------------------------------------------------------------------
    // 2. Live Capability Availability Lever + ToolCatalog + CodeModeEngine
    // -------------------------------------------------------------------------

    @Test
    fun liveCapabilityAvailabilityGatesDisconnectedSubsystemsWithoutBreakingAvailableOnes() {
        val offline = LiveCapabilityAvailability(
            accessibilityConnected = false,
            termuxBridgeReady = false,
            termuxInstalled = false,
            enabledSshProfiles = 0,
            deviceStorageGranted = false,
            safConnected = false,
            localAiVisionReady = false,
            localAiTextReady = false,
            enabledMcpServers = 0
        )

        val unavailableAreas = offline.unavailableAreas()
        assertTrue("screen" in unavailableAreas)
        assertTrue("local_ai" in unavailableAreas)

        // Screen gated
        assertNotNull(offline.unavailableReasonForTool("screen_read_windows"))
        assertTrue(offline.isToolCurrentlyUnavailable("screen_act_tag"))

        // Local AI execution gated, status tool stays available
        assertNotNull(offline.unavailableReasonForTool("local_analyze_image"))
        assertNotNull(offline.unavailableReasonForTool("local_analyze_text"))
        assertNull(offline.unavailableReasonForTool("local_ai_status"))
        assertFalse(offline.isToolCurrentlyUnavailable("local_ai_status"))

        // MCP call/resource gated when 0 enabled servers, discovery/connect stays available
        assertNotNull(offline.unavailableReasonForTool("mcp_call_tool"))
        assertNotNull(offline.unavailableReasonForTool("mcp_read_resource"))
        assertNull(offline.unavailableReasonForTool("mcp_list_servers"))
        assertNull(offline.unavailableReasonForTool("mcp_connect"))

        // Environment-sensitive tools: internal works, saf / device_storage / termux_ssh fail fast
        assertNull(offline.unavailableReasonForTool("file_read", """{"path":"a.txt","target_env":"internal"}"""))
        assertNotNull(offline.unavailableReasonForTool("file_read", """{"path":"a.txt","target_env":"saf"}"""))
        assertNotNull(offline.unavailableReasonForTool("list_files", """{"path":"/","target_env":"device_storage"}"""))
        assertNotNull(offline.unavailableReasonForTool("run_command", """{"command":"ls","target_env":"termux_ssh"}"""))
        assertNotNull(
            offline.unavailableReasonForTool(
                toolName = "file_read",
                argsJson = """{"path":"a.txt"}""",
                defaultEnv = WorkspaceEnvType.SAF
            )
        )

        val summary = offline.formatPromptSummary()
        assertTrue(summary.contains("ACTIVE NOW:"))
        assertTrue(summary.contains("UNAVAILABLE NOW"))
        assertTrue(summary.contains("screen_*"))
        assertTrue(summary.contains("termux_ssh"))

        // Once connected, gates open
        val online = offline.copy(
            accessibilityConnected = true,
            termuxBridgeReady = true,
            deviceStorageGranted = true,
            safConnected = true,
            localAiVisionReady = true,
            localAiTextReady = true,
            readyImageEndpoints = 1,
            readyVideoEndpoints = 1,
            enabledMcpServers = 2
        )
        assertTrue(online.unavailableAreas().isEmpty())
        assertNull(online.unavailableReasonForTool("screen_read_windows"))
        assertNull(online.unavailableReasonForTool("local_analyze_image"))
        assertNull(online.unavailableReasonForTool("media_generate_image"))
        assertNull(online.unavailableReasonForTool("media_generate_video"))
        assertNull(online.unavailableReasonForTool("mcp_call_tool"))
        assertNull(online.unavailableReasonForTool("run_command", """{"command":"ls","target_env":"termux_ssh"}"""))
    }

    @Test
    fun toolCatalogAndCodeModeEngineRespectLiveCapabilityLever() = runTest {
        val dir = temp.newFolder("cm_lever")
        val fakeCtx = object : ContextWrapper(null) {
            override fun getFilesDir(): File = dir
            override fun getApplicationContext() = this
        }
        val bridge = TermuxBridge(fakeCtx)
        val dao = InMemoryMcpDao()
        val mcpManager = McpClientManager(dao, bridge, File(dir, "chat_files").apply { mkdirs() })
        val wm = WorkspaceManager(fakeCtx, bridge, NoopSnapshotDao())

        val offline = LiveCapabilityAvailability(
            accessibilityConnected = false,
            termuxBridgeReady = false,
            enabledSshProfiles = 0,
            deviceStorageGranted = false,
            safConnected = false,
            localAiVisionReady = false,
            localAiTextReady = false,
            enabledMcpServers = 0
        )

        // Default JVM test registry (appContext == null, no override) keeps availability null for backwards compat
        val defaultRegistry = AgentToolRegistry(
            workspaceManager = wm,
            termuxBridge = bridge,
            mcpManager = mcpManager,
            webScraper = WebScraperEngine(fakeCtx),
            codeModeJsRuntime = StubJsRuntime()
        )
        assertNull(defaultRegistry.liveCapabilityAvailability())

        // With explicit override, availability lever activates cleanly
        val gatedRegistry = AgentToolRegistry(
            workspaceManager = wm,
            termuxBridge = bridge,
            mcpManager = mcpManager,
            webScraper = WebScraperEngine(fakeCtx),
            codeModeJsRuntime = StubJsRuntime(),
            capabilityAvailabilityOverride = { offline }
        )
        assertEquals(offline, gatedRegistry.liveCapabilityAvailability())
        val screenBlock = gatedRegistry.unavailableReasonForCall("screen_read_windows", "{}", WorkspaceEnvType.INTERNAL)
        assertNotNull(screenBlock)
        assertTrue(screenBlock!!.startsWith("UNAVAILABLE_CAPABILITY:"))
        assertNull(gatedRegistry.unavailableReasonForCall("capabilities_catalog", "{}", WorkspaceEnvType.INTERNAL))

        // ToolCatalog overview stays under budget and carries live_availability
        val specs = gatedRegistry.permissionToolSpecs().filterNot { it.name.startsWith("codemode_") }
        val catalogText = ToolCatalog.render(specs, emptyMap(), availability = offline)
        assertTrue("Catalog overview exceeded budget: ${catalogText.length}", catalogText.length <= ToolCatalog.OVERVIEW_BUDGET)
        val catalogObj = Json.parseToJsonElement(catalogText).jsonObject
        assertTrue(catalogObj.containsKey("live_availability"))
        val screenInOverview = catalogObj.getValue("areas").jsonArray
            .map { it.jsonObject }
            .first { it.getValue("area").jsonPrimitive.content == "screen" }
        assertEquals("false", screenInOverview.getValue("available").jsonPrimitive.content)
        assertTrue(screenInOverview.containsKey("unavailable_reason"))

        // ToolCatalog exact area reports unavailable_reason
        val screenAreaObj = Json.parseToJsonElement(
            ToolCatalog.render(specs, emptyMap(), area = "screen", availability = offline)
        ).jsonObject
        assertTrue(screenAreaObj.containsKey("unavailable_reason"))

        // CodeModeEngine overview & broad search filter offline subsystems
        val engine = CodeModeEngine(
            builtInSpecsProvider = { specs },
            mcpManager = mcpManager,
            jsRuntimeProvider = { StubJsRuntime() },
            capabilityAvailabilityProvider = { offline }
        )

        val overview = engine.search()
        assertTrue(overview.contains("UNAVAILABLE"))
        assertTrue(overview.contains("Promise.all"))
        assertTrue(overview.contains("capabilities_catalog"))

        val broadSearch = engine.search(query = "screen tap window")
        assertFalse("Broad search should skip offline screen_* declarations", broadSearch.contains("tools.screen_act_tag("))
        assertTrue(broadSearch.contains("unavailable") || broadSearch.contains("UNAVAILABLE") || broadSearch.contains("Skipped"))

        // Direct explicit inspection by name still explains unavailability instead of pretending the tool doesn't exist
        val exactScreen = engine.search(name = "screen_read_windows")
        assertTrue(exactScreen.contains("UNAVAILABLE_CAPABILITY") || exactScreen.contains("Accessibility"))
    }

    // -------------------------------------------------------------------------
    // 3. Slash Commands, Work Modes, Tool Card Formatter & Project Profile Reader
    // -------------------------------------------------------------------------

    @Test
    fun slashCommandsWorkModesToolCardFormatterAndProjectProfileReaderWorkAsDesigned() {
        // Slash command palette
        val all = ChatSlashCommandRegistry.match("/")
        assertTrue(all.any { it.command == "/status" })
        assertTrue(all.any { it.command == "/continue" })
        assertTrue(all.any { it.command == "/term" })
        assertTrue(all.any { it.command == "/screen" })

        val alias = ChatSlashCommandRegistry.match("/dashboard")
        assertEquals(listOf("/status"), alias.map { it.command })

        // Play build hides /screen when Accessibility is OFF
        val playHidden = ChatSlashCommandRegistry.match("/sc", playStoreBuild = true, accessibilityConnected = false)
        assertTrue(playHidden.none { it.command == "/screen" })

        // Does not trigger on normal messages or after arguments start
        assertTrue(ChatSlashCommandRegistry.match("hello /status").isEmpty())
        assertTrue(ChatSlashCommandRegistry.match("/term ls -la").isEmpty())

        // Work Modes are pure prompt lenses
        assertEquals("", ChatWorkMode.DEFAULT.promptLensInstruction())
        for (mode in listOf(ChatWorkMode.RESEARCH, ChatWorkMode.CODER, ChatWorkMode.AUTOMATION, ChatWorkMode.PURE_CHAT)) {
            assertTrue(mode.name, mode.promptLensInstruction().isNotBlank())
        }

        // ToolCardPresentationFormatter
        val termCard = ToolCardPresentationFormatter.format(
            ToolExecutionCard(
                callId = "t1",
                toolName = "run_command",
                argumentsJson = """{"command":"./gradlew test"}""",
                status = ToolExecutionStatus.SUCCESS,
                resultPreview = "exit_code: 0\n12 passed"
            )
        )
        assertEquals("TERM", termCard.areaLabel)
        assertEquals("./gradlew test", termCard.targetSummary)
        assertEquals("exit 0", termCard.outcomeBadge)
        assertEquals(ToolQuickJump.OPEN_TERMINAL, termCard.quickJump)

        val webCard = ToolCardPresentationFormatter.format(
            ToolExecutionCard(
                callId = "t2",
                toolName = "web_scrape_site",
                argumentsJson = """{"url":"https://docs.example.com/guide"}""",
                status = ToolExecutionStatus.SUCCESS,
                resultPreview = "Scraped 47 pages into internal/docs"
            )
        )
        assertEquals("WEB", webCard.areaLabel)
        assertEquals("docs.example.com/guide", webCard.targetSummary)
        assertEquals("47 pages", webCard.outcomeBadge)
        assertEquals(ToolQuickJump.OPEN_BROWSER, webCard.quickJump)

        val codeCard = ToolCardPresentationFormatter.format(
            ToolExecutionCard(
                callId = "t3",
                toolName = "codemode_execute",
                argumentsJson = """{"code":"const x = await tools.file_read({path:'README.md'});"}""",
                status = ToolExecutionStatus.RUNNING,
                resultPreview = ""
            )
        )
        assertEquals("CODE", codeCard.areaLabel)
        assertEquals("JS → file_read…", codeCard.targetSummary)
        assertEquals("…", codeCard.outcomeBadge)
        assertEquals(ToolQuickJump.NONE, codeCard.quickJump)

        // ProjectProfileReader reads .forgemind/profile.json and enforces 8 KB cap
        val ws = temp.newFolder("ws_profile")
        assertEquals("", ProjectProfileReader.readProfileText(ws))
        val fmDir = File(ws, ".forgemind").apply { mkdirs() }
        val profileFile = File(fmDir, "profile.json")
        profileFile.writeText("""{"name":"ForgeMind","lang":"Kotlin"}""")
        assertEquals("""{"name":"ForgeMind","lang":"Kotlin"}""", ProjectProfileReader.readProfileText(ws))

        profileFile.writeText("a".repeat(20_000))
        val bounded = ProjectProfileReader.readProfileText(ws)
        assertEquals(8 * 1024, bounded.length)
    }
}
