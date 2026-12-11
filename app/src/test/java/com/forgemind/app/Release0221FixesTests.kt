package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.agent.AgentEngine
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.agent.ChatContextArchivePolicy
import com.forgemind.app.agent.ChatContextArchiveReference
import com.forgemind.app.agent.HandoffModel
import com.forgemind.app.agent.ModelHandoffPolicy
import com.forgemind.app.agent.tasks.PlanDefinition
import com.forgemind.app.agent.tasks.PlanStep
import com.forgemind.app.agent.tasks.PlanStepStatus
import com.forgemind.app.agent.tasks.TaskPhase
import com.forgemind.app.agent.tasks.TaskPlanCodec
import com.forgemind.app.agent.tasks.TaskPlanPolicy
import com.forgemind.app.agent.tasks.TaskPlanRepository
import com.forgemind.app.agent.tasks.TaskPlanState
import com.forgemind.app.agent.tasks.TaskPlanStorage
import com.forgemind.app.agent.tasks.TaskProcessIdentity
import com.forgemind.app.agent.tasks.TaskRunStatus
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.bridge.CommandTaskBackend
import com.forgemind.app.bridge.CommandTaskStore
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.history.BranchMergeRepository
import com.forgemind.app.data.history.ChatLineagePolicy
import com.forgemind.app.data.history.ChatLineageResolver
import com.forgemind.app.data.history.ChatOriginMeta
import com.forgemind.app.data.history.ChatRelationKind
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.web.WebScraperEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class Release0221FixesTests {

    @get:Rule
    val temp = TemporaryFolder()

    private val activeRuns = mutableListOf<String>()
    private fun runToken() = UUID.randomUUID().toString().also { activeRuns += it }

    @After
    fun cleanupRuns() {
        activeRuns.forEach(TaskProcessIdentity::deactivate)
        activeRuns.clear()
    }

    private class MemoryPlanStore(initial: Map<String, String> = emptyMap()) : TaskPlanStorage {
        private val lock = Mutex()
        private val map = initial.toMutableMap()
        private val flows = mutableMapOf<String, MutableStateFlow<String?>>()
        override fun observe(sessionId: String): Flow<String?> =
            flows.getOrPut(sessionId) { MutableStateFlow(map[sessionId]) }
        override suspend fun read(sessionId: String): String? = lock.withLock { map[sessionId] }
        override suspend fun update(sessionId: String, transform: (String) -> String): String = lock.withLock {
            val next = transform(map[sessionId] ?: "{}")
            map[sessionId] = next
            flows.getOrPut(sessionId) { MutableStateFlow(next) }.value = next
            next
        }
    }

    private fun testRegistry(folderName: String): AgentToolRegistry {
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
        return AgentToolRegistry(
            workspaceManager = WorkspaceManager(fakeCtx, bridge, snapDao),
            termuxBridge = bridge,
            mcpManager = McpClientManager(mcpDao, bridge, File(dir, "chat_files").apply { mkdirs() }),
            webScraper = WebScraperEngine(fakeCtx)
        )
    }

    private fun msg(
        id: String,
        order: Int,
        role: String,
        content: String = "msg-$order",
        sessionId: String = "chat-1",
        isError: Boolean = false
    ) = ChatMessageEntity(
        id = id,
        sessionId = sessionId,
        orderIndex = order,
        role = role,
        content = content,
        isError = isError,
        createdAt = order.toLong()
    )

    // -------------------------------------------------------------------------
    // 1. TaskPlan reset, auto-reset of completed plan & rich revision errors
    // -------------------------------------------------------------------------

    @Test
    fun `plan_enable auto-resets completed plan on new goal and rejects active run reset`() = runTest {
        val completed = TaskPlanState(
            revision = 65L,
            planningEnabled = false,
            status = TaskRunStatus.COMPLETED,
            plan = PlanDefinition(
                goal = "Old 28-step audit",
                steps = listOf(PlanStep("s1", "Old check", status = PlanStepStatus.DONE, note = "passed"))
            )
        )
        val repo = TaskPlanRepository(MemoryPlanStore(mapOf("c1" to TaskPlanCodec.encode(completed))), "proc-1")

        // Unapproved plan_enable and plan_reset must fail
        assertTrue(runCatching {
            repo.manage("c1", buildJsonObject { put("action", "plan_enable"); put("goal", "New audit") }, ownerConfirmed = false)
        }.isFailure)
        assertTrue(runCatching {
            repo.manage("c1", buildJsonObject { put("action", "plan_reset"); put("goal", "Fresh") }, ownerConfirmed = false)
        }.isFailure)

        // With owner confirmation and stale expected_revision=0 while task mode is OFF,
        // plan_enable resets the completed old plan cleanly instead of trapping the agent.
        val enabledJson = Json.parseToJsonElement(
            repo.manage(
                "c1",
                buildJsonObject {
                    put("action", "plan_enable")
                    put("goal", "New 0.2.21 verification")
                    put("expected_revision", 0)
                },
                ownerConfirmed = true
            )
        ).jsonObject
        assertEquals("c1", enabledJson.getValue("session_id").jsonPrimitive.content)
        assertEquals(66L, enabledJson.getValue("revision").jsonPrimitive.long)
        assertEquals("New 0.2.21 verification", enabledJson.getValue("goal").jsonPrimitive.content)
        assertEquals(0, enabledJson.getValue("total_steps").jsonPrimitive.int)
        assertTrue(enabledJson.getValue("planning_enabled").jsonPrimitive.content.toBoolean())

        // While planningEnabled=true, stale expected_revision must fail with actionable diagnostics
        val conflictErr = runCatching {
            repo.manage(
                "c1",
                buildJsonObject {
                    put("action", "plan_enable")
                    put("goal", "Another goal")
                    put("expected_revision", 0)
                },
                ownerConfirmed = true
            )
        }.exceptionOrNull()
        assertNotNull(conflictErr)
        assertTrue(conflictErr!!.message.orEmpty().contains("current_revision=66"))
        assertTrue(conflictErr.message.orEmpty().contains("planning_enabled=true"))

        // plan_reset is forbidden while a run is live
        val liveRun = runToken()
        repo.beginRun("c1", liveRun)
        assertTrue(runCatching {
            repo.manage("c1", buildJsonObject { put("action", "plan_reset"); put("goal", "Should fail") }, ownerConfirmed = true)
        }.isFailure)

        // After stopping the run, plan_reset clears the plan cleanly
        repo.finish("c1", liveRun, TaskRunStatus.STOPPED)
        val resetJson = Json.parseToJsonElement(
            repo.manage("c1", buildJsonObject { put("action", "plan_reset") }, ownerConfirmed = true)
        ).jsonObject
        assertEquals(67L, resetJson.getValue("revision").jsonPrimitive.long)
        assertFalse(resetJson.getValue("planning_enabled").jsonPrimitive.content.toBoolean())
        assertEquals(0, resetJson.getValue("total_steps").jsonPrimitive.int)
        assertEquals("", TaskPlanPolicy.prompt(repo.get("c1")))
    }

    @Test
    fun `plan_enable and plan_reset both require unremembered owner approval`() = runTest {
        val registry = testRegistry("approval_plan")
        val settings = AgentSettings()
        assertTrue(registry.requiresUnrememberedApproval("chat_manage", """{"action":"plan_enable","goal":"G"}""", settings, WorkspaceEnvType.INTERNAL))
        assertTrue(registry.requiresUnrememberedApproval("chat_manage", """{"action":"plan_reset","goal":"G"}""", settings, WorkspaceEnvType.INTERNAL))
        assertFalse(registry.requiresUnrememberedApproval("chat_manage", """{"action":"plan_get"}""", settings, WorkspaceEnvType.INTERNAL))
        assertFalse(registry.requiresUnrememberedApproval("chat_manage", """{"action":"plan_list_family"}""", settings, WorkspaceEnvType.INTERNAL))
    }

    // -------------------------------------------------------------------------
    // 2. ChatLineageGraph family helpers for cross-branch/sibling/child planning
    // -------------------------------------------------------------------------

    @Test
    fun `ChatLineageGraph resolves root descendants family and isolates unrelated trees`() {
        val root = ChatSessionEntity("root", "Main Chat", createdAt = 10, updatedAt = 10)
        val branchA = ChatSessionEntity("branch-a", "Branch A", createdAt = 20, updatedAt = 20)
        val branchB = ChatSessionEntity("branch-b", "Branch B", createdAt = 30, updatedAt = 30)
        val grandChild = ChatSessionEntity("grand-a1", "Grandchild A1", createdAt = 40, updatedAt = 40)
        val otherRoot = ChatSessionEntity("other", "Unrelated", createdAt = 50, updatedAt = 50)

        val origins = listOf(
            ChatLineagePolicy.originRow(branchA.id, ChatOriginMeta(kind = ChatRelationKind.FRAGMENT_BRANCH.name, parentSessionId = root.id, parentTitleSnapshot = root.title), 20),
            ChatLineagePolicy.originRow(branchB.id, ChatOriginMeta(kind = ChatRelationKind.FRAGMENT_BRANCH.name, parentSessionId = root.id, parentTitleSnapshot = root.title), 30),
            ChatLineagePolicy.originRow(grandChild.id, ChatOriginMeta(kind = ChatRelationKind.PROJECT_CONTINUE.name, parentSessionId = branchA.id, parentTitleSnapshot = branchA.title), 40)
        )
        val graph = ChatLineageResolver.resolve(
            sessions = listOf(root, branchA, branchB, grandChild, otherRoot),
            originRows = origins,
            groupRows = emptyList(),
            teamRows = emptyList(),
            internalForkCounts = emptyMap()
        )

        assertEquals(root.id, graph.rootOf(grandChild.id))
        assertEquals(root.id, graph.rootOf(branchB.id))
        assertEquals(setOf(branchA.id, branchB.id, grandChild.id), graph.descendantsOf(root.id))
        assertEquals(setOf(root.id, branchA.id, branchB.id, grandChild.id), graph.familyOf(grandChild.id))
        assertTrue(graph.areInSameFamily(branchB.id, grandChild.id))
        assertTrue(graph.areInSameFamily(grandChild.id, root.id))
        assertFalse(graph.areInSameFamily(branchA.id, otherRoot.id))
    }

    // -------------------------------------------------------------------------
    // 3. Concurrent operation_id idempotency & fingerprint conflict guard
    // -------------------------------------------------------------------------

    @Test
    fun `withOperationIdLock serializes concurrent launches so same operation_id executes exactly once`() = runBlocking {
        val store = CommandTaskStore(temp.newFolder("opid_race"))
        val launches = AtomicInteger(0)
        val opId = "a5-concurrent-73921-unique"
        val fp = CommandTaskStore.computeCommandFingerprint("echo RUN >> count.log", "termux_ssh", "/tmp", null)

        val taskIds = (1..8).map {
            async(Dispatchers.Default) {
                AgentToolRegistry.withOperationIdLock(opId) {
                    val existing = store.findByOperationId(opId)
                    if (existing != null) {
                        assertEquals(fp, existing.commandFingerprint)
                        existing.id
                    } else {
                        // Simulate real IPC launch latency to maximize race window without the lock
                        delay(35L)
                        val bridgeId = UUID.randomUUID().toString()
                        launches.incrementAndGet()
                        val created = store.create(
                            backend = CommandTaskBackend.REMOTE_BRIDGE,
                            pid = "bridge:$bridgeId",
                            logFile = "bridge:$bridgeId",
                            workDir = "/tmp",
                            operationId = opId,
                            commandFingerprint = fp
                        )
                        created.id
                    }
                }
            }
        }.awaitAll()

        assertEquals("Concurrent calls with identical operation_id must launch strictly once", 1, launches.get())
        assertEquals("All 8 callers must resolve to the exact same task_id", 1, taskIds.toSet().size)

        // A different command reusing the same operation_id must have a distinct fingerprint
        val differentFp = CommandTaskStore.computeCommandFingerprint("echo OTHER >> count.log", "termux_ssh", "/tmp", null)
        val stored = store.findByOperationId(opId)
        assertNotNull(stored)
        assertTrue(stored!!.commandFingerprint != differentFp)
    }

    // -------------------------------------------------------------------------
    // 4. Context compaction, deduplication & lossless fallback invariants
    // -------------------------------------------------------------------------

    @Test
    fun `ChatContextArchivePolicy never hides initial context on blank summary or double-sends summary with full history`() {
        val branch = listOf(msg("u0", 0, "USER", "Initial prompt"), msg("a1", 1, "ASSISTANT", "Reply"))

        // Case A: lost/blank summary with stale compactedUpToOrder > 0 must fall back to full preserved history (upToOrder = 0)
        val lostSummarySession = ChatSessionEntity("chat-1", "T", compactedSummary = "   ", compactedUpToOrder = 2)
        val lostCtx = ChatContextArchivePolicy.context(lostSummarySession, null, branch)
        assertEquals("", lostCtx.summary)
        assertEquals(0, lostCtx.upToOrder)
        assertFalse(lostCtx.databaseMode)
        val lostSource = ChatContextArchivePolicy.summarySource(lostSummarySession, branch)
        assertEquals("", lostSource.previousSummary)
        assertEquals(branch, lostSource.messages)

        // Case B: non-blank summary with compactedUpToOrder <= 0 must NOT send both full history (from 0) and summary
        val overlappingSession = ChatSessionEntity("chat-1", "T", compactedSummary = "Stale summary", compactedUpToOrder = 0)
        val overlapCtx = ChatContextArchivePolicy.context(overlappingSession, null, branch)
        assertEquals("", overlapCtx.summary)
        assertEquals(0, overlapCtx.upToOrder)
        val overlapSource = ChatContextArchivePolicy.summarySource(overlappingSession, branch)
        assertEquals("", overlapSource.previousSummary)
        assertEquals(branch, overlapSource.messages)

        // Case C: summary-only synthetic session with empty branch retains summary so no context is lost
        val emptyBranchCtx = ChatContextArchivePolicy.context(overlappingSession, null, emptyList())
        assertEquals("Stale summary", emptyBranchCtx.summary)
        assertEquals(0, emptyBranchCtx.upToOrder)

        // Case D: valid summary + positive cutoff strictly separates summary (< 1) from tail (>= 1)
        val validSession = ChatSessionEntity("chat-1", "T", compactedSummary = "Valid summary", compactedUpToOrder = 1)
        val validCtx = ChatContextArchivePolicy.context(validSession, null, branch)
        assertEquals("Valid summary", validCtx.summary)
        assertEquals(1, validCtx.upToOrder)
        assertEquals(listOf(branch[1]), branch.filter { it.orderIndex >= validCtx.upToOrder })
    }

    @Test
    fun `autoCompactionSplitIndex never swallows the active turn into an empty window`() {
        val singleUser = listOf(msg("u0", 0, "USER", "Very long first prompt"))
        assertEquals(0, AgentEngine.autoCompactionSplitIndex(singleUser, keepTail = 0))
        assertEquals(0, AgentEngine.autoCompactionSplitIndex(singleUser, keepTail = 6))

        // Short chat with keepTail=6 must still keep the latest live user prompt outside the split
        val twoTurns = listOf(
            msg("u0", 0, "USER", "Old prompt"),
            msg("a1", 1, "ASSISTANT", "Old reply"),
            msg("u2", 2, "USER", "Live unanswered prompt")
        )
        assertEquals(2, AgentEngine.autoCompactionSplitIndex(twoTurns, keepTail = 6))
        assertEquals(2, AgentEngine.autoCompactionSplitIndex(twoTurns, keepTail = 0))

        // Active tool chain must never split between ASSISTANT tool call and TOOL response or leave empty tail
        val toolChain = listOf(
            msg("u0", 0, "USER", "Run checks"),
            msg("a1", 1, "ASSISTANT", "").copy(toolCallsJson = """[{"id":"c1","name":"run_command"}]"""),
            msg("t2", 2, "TOOL", "out1").copy(toolCallId = "c1", toolName = "run_command"),
            msg("a3", 3, "ASSISTANT", "").copy(toolCallsJson = """[{"id":"c2","name":"run_command"}]"""),
            msg("t4", 4, "TOOL", "out2").copy(toolCallId = "c2", toolName = "run_command")
        )
        val split = AgentEngine.autoCompactionSplitIndex(toolChain, keepTail = 0)
        assertTrue("Split must stay inside 1 until size: $split", split in 1 until toolChain.size)
        assertFalse("Remaining window must never start with an orphaned TOOL row", toolChain[split].role == "TOOL")
    }

    @Test
    fun `BranchMergeRepository renderLosslessTranscript does not duplicate compactedSummary over preserved originals`() {
        val originals = listOf(
            msg("u0", 0, "USER", "Original opening requirement"),
            msg("a1", 1, "ASSISTANT", "Original opening answer"),
            msg("u2", 2, "USER", "Follow-up after compaction")
        )
        val compactedSession = ChatSessionEntity(
            id = "chat-1",
            title = "Main",
            compactedSummary = "SUMMARY_TEXT_SHOULD_NOT_DUPLICATE",
            compactedUpToOrder = 2
        )

        val fullWithOriginals = BranchMergeRepository.renderLosslessTranscript(compactedSession, originals)
        assertTrue(fullWithOriginals.contains("Original opening requirement"))
        assertTrue(fullWithOriginals.contains("Follow-up after compaction"))
        assertFalse(
            "When originals < compactedUpToOrder exist, compactedSummary must not be duplicated above them",
            fullWithOriginals.contains("SUMMARY_TEXT_SHOULD_NOT_DUPLICATE")
        )

        // When originals before compactedUpToOrder are genuinely missing, fall back to compactedSummary
        val tailOnly = listOf(originals[2])
        val missingOriginals = BranchMergeRepository.renderLosslessTranscript(compactedSession, tailOnly)
        assertTrue(missingOriginals.contains("SUMMARY_TEXT_SHOULD_NOT_DUPLICATE"))
        assertTrue(missingOriginals.contains("Follow-up after compaction"))

        // Database archive reference must never leak into merged transcripts even when messages are tail-only
        val dbRef = ChatContextArchivePolicy.encode(ChatContextArchiveReference("cp1", "a1", 2))
        val dbSession = compactedSession.copy(compactedSummary = dbRef)
        val dbRendered = BranchMergeRepository.renderLosslessTranscript(dbSession, tailOnly)
        assertFalse(dbRendered.contains("FORGEMIND_CHAT_DATABASE_V1"))
    }

    @Test
    fun `ModelHandoffPolicy suppresses duplicate memory preview and already-included references`() {
        val dbRef = ChatContextArchivePolicy.encode(ChatContextArchiveReference("cp1", "a1", 2))
        val cfg = ProviderConfig("new", modelId = "b", contextWindow = 16000)
        val from = HandoffModel("old", "a")
        val msgs = listOf(
            msg("u0", 0, "USER", "Initial request"),
            msg("a1", 1, "ASSISTANT", "Included answer"),
            msg("a2", 2, "ASSISTANT", "Failed step", isError = true)
        )

        // Database marker must not be copied into packet.summary
        val dbPacket = ModelHandoffPolicy.create(
            ChatSessionEntity("chat-1", "T", compactedSummary = dbRef, compactedUpToOrder = 2),
            cfg, from, msgs, null, emptyList()
        )
        assertEquals("", dbPacket.summary)

        // Normal summary packet: prompt with includeMemoryPreview=false must not re-inject old summary
        // (e.g. after undoCompaction or alongside active compactedSummary) and must skip non-error included refs
        val normalPacket = ModelHandoffPolicy.create(
            ChatSessionEntity("chat-1", "T", compactedSummary = "OLD_HANDOFF_SUMMARY", compactedUpToOrder = 1),
            cfg, from, msgs, null, emptyList()
        )
        val event = msg("handoff-ev", 3, "SYSTEM", ModelHandoffPolicy.encode(normalPacket))
            .copy(toolName = ModelHandoffPolicy.EVENT_TOOL_NAME)
        val deduplicated = ModelHandoffPolicy.prompt(
            event = event,
            packet = normalPacket,
            contextTokens = 16000,
            includeMemoryPreview = false,
            includedMessageIds = setOf("u0", "a1", "a2")
        )
        assertFalse(deduplicated.contains("OLD_HANDOFF_SUMMARY"))
        assertFalse(deduplicated.contains("Included answer"))
        assertTrue("Error references stay visible as warnings", deduplicated.contains("Failed step"))
    }

    // -------------------------------------------------------------------------
    // 5. Compact workspace status schema & 81 built-in tool count invariant
    // -------------------------------------------------------------------------

    @Test
    fun `agent_workspace_status exposes compact projection parameters while keeping 81 built-in tools`() {
        val registry = testRegistry("ws_schema")
        assertEquals(84, registry.builtInToolCount())
        val statusSpec = registry.permissionToolSpecs().first { it.name == "agent_workspace_status" }
        val props = statusSpec.parametersSchema.jsonObject.getValue("properties").jsonObject
        assertTrue("compact" in props)
        assertTrue("sections" in props)
        assertTrue("max_tasks" in props)
        assertTrue("max_snapshots" in props)
    }
}
