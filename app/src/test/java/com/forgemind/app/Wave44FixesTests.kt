package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.agent.ToolRunOutput
import com.forgemind.app.agent.codemode.CodeModeApprovalTracker
import com.forgemind.app.agent.codemode.CodeModeBridgeLifecycle
import com.forgemind.app.agent.codemode.CodeModeEngine
import com.forgemind.app.agent.codemode.CodeModeHostDispatcher
import com.forgemind.app.agent.codemode.CodeModeInnerToolInvoker
import com.forgemind.app.agent.codemode.CodeModeJsRuntime
import com.forgemind.app.agent.codemode.CodeModeRunResult
import com.forgemind.app.bridge.CommandTaskBackend
import com.forgemind.app.bridge.CommandTaskProcess
import com.forgemind.app.bridge.CommandTaskState
import com.forgemind.app.bridge.CommandTaskStore
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.web.WebScraperEngine
import com.forgemind.app.data.history.ChatHistoryPaging
import com.forgemind.app.data.history.ChatHistorySnapshot
import com.forgemind.app.data.history.HistoryMessageHeader
import com.forgemind.app.data.history.HistoryPage
import com.forgemind.app.data.history.HistoryWindow
import com.forgemind.app.data.history.LazyChatHistory
import com.forgemind.app.data.history.LazyHistorySource
import com.forgemind.app.data.model.EdgeAnchor
import com.forgemind.app.data.model.EdgeTriggerConfig
import com.forgemind.app.data.model.SttProviderType
import com.forgemind.app.data.model.TriggerShape
import com.forgemind.app.edge.EdgeTriggerLayoutMath
import com.forgemind.app.edge.EdgeWorkspaceService
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.scheduling.SchedulePolicy
import com.forgemind.app.scheduling.ScheduleService
import com.forgemind.app.scheduling.ScheduledPrompt
import com.forgemind.app.voice.VoiceCaptureCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class Wave44FixesTests {

    // -------------------------------------------------------------------------
    // 1. Floating Window & Ticker Exact Drop Round-Trip (Zero Release Jump)
    // -------------------------------------------------------------------------

    @Test
    fun `floating window persist and restore round-trips without jumping on release`() {
        val stageW = 1080
        val stageH = 2147
        val minW = 605f
        val minH = 742f
        val maxH = stageH * 0.98f

        val drops = listOf(
            0f to 0f,
            43f to 18f,
            120f to 250f,
            (stageW - 920f) to (stageH - 1546f),
            85f to 520f
        )
        for ((dropX, dropY) in drops) {
            val snap = EdgeTriggerLayoutMath.computeWindowPersistSnapshot(
                boxW = 920f,
                boxH = 1546f,
                boxX = dropX,
                boxY = dropY,
                stageWidthPx = stageW,
                stageHeightPx = stageH,
                fallbackWidthPercent = 85,
                fallbackHeightPercent = 72,
                sizeChanged = false
            )
            val normTrigger = EdgeTriggerConfig(
                windowWidthPercent = snap.widthPercent,
                windowHeightPercent = snap.heightPercent,
                windowXFraction = snap.xFraction,
                windowYFraction = snap.yFraction
            ).normalized()
            val echoed = EdgeTriggerLayoutMath.WindowGeometrySnapshot(
                widthPercent = normTrigger.windowWidthPercent,
                heightPercent = normTrigger.windowHeightPercent,
                xFraction = normTrigger.windowXFraction,
                yFraction = normTrigger.windowYFraction
            )
            assertTrue("Normalized trigger echo must match pending snapshot for ($dropX,$dropY)", echoed.matches(snap))

            val restored = EdgeTriggerLayoutMath.computeWindowInitialBounds(
                widthPercent = normTrigger.windowWidthPercent,
                heightPercent = normTrigger.windowHeightPercent,
                xFraction = normTrigger.windowXFraction,
                yFraction = normTrigger.windowYFraction,
                stageWidthPx = stageW,
                stageHeightPx = stageH,
                minWPx = minW,
                minHPx = minH,
                maxHPx = maxH
            )
            assertTrue("X jumped on release: expected $dropX got ${restored.x}", abs(restored.x - dropX) <= 1.0f)
            assertTrue("Y jumped on release: expected $dropY got ${restored.y}", abs(restored.y - dropY) <= 1.0f)
        }
    }

    @Test
    fun `ticker drop math is exact inverse with real statusBar and navBar insets`() {
        val screenH = 2392
        val stripH = 158
        val insetTop = 112
        val insetBottom = 133
        val minTop = insetTop
        val maxTop = screenH - insetBottom - stripH

        for (dropY in listOf(minTop, minTop + 20, 232, 650, 1400, maxTop)) {
            val frac = EdgeTriggerLayoutMath.computeTickerFractionForDrop(
                posY = dropY,
                screenH = screenH,
                stripHeightPx = stripH,
                insetTop = insetTop,
                insetBottom = insetBottom
            )
            val placedY = EdgeTriggerLayoutMath.computeTickerYForFraction(
                fraction = frac,
                screenH = screenH,
                stripHeightPx = stripH,
                insetTop = insetTop,
                insetBottom = insetBottom
            )
            assertTrue("Ticker jumped on release at y=$dropY -> frac=$frac -> placedY=$placedY", abs(placedY - dropY) <= 1)
        }
    }

    @Test
    fun `edge button dropped at top safe inset does not spring downward`() {
        val trig = EdgeTriggerConfig(
            id = "chat",
            anchor = EdgeAnchor.RIGHT,
            shape = TriggerShape.EDGE_TAB,
            widthDp = 24,
            heightDp = 56,
            edgeOffsetFraction = 0.40f
        )
        val updated = EdgeWorkspaceService.computeDraggedTriggerUpdate(
            trig = trig,
            posX = 967,
            posY = 112,
            viewW = 107,
            viewH = 158,
            screenW = 1080,
            screenH = 2392,
            edgeSnapBandPx = 90,
            freeResnapBandPx = 56,
            safeTop = 112,
            safeBottom = 133
        )
        assertEquals(EdgeAnchor.RIGHT, updated.anchor)
        assertEquals(0.0f, updated.edgeOffsetFraction, 0.0001f)
    }

    // -------------------------------------------------------------------------
    // 2. Unified Microphone / Voice Capture Sync
    // -------------------------------------------------------------------------

    @Test
    fun `voice coordinator stops active recording from any surface without demanding permission`() {
        assertEquals(
            VoiceCaptureCoordinator.ToggleAction.STOP_AUDIO_AND_TRANSCRIBE,
            VoiceCaptureCoordinator.decideToggleAction(
                isAndroidListening = false,
                isAudioRecording = true,
                isTranscribing = false,
                hasRecordAudioPermission = false,
                sttProvider = SttProviderType.GROQ_WHISPER
            )
        )
        assertEquals(
            VoiceCaptureCoordinator.ToggleAction.STOP_ANDROID_SPEECH,
            VoiceCaptureCoordinator.decideToggleAction(
                isAndroidListening = true,
                isAudioRecording = false,
                isTranscribing = true,
                hasRecordAudioPermission = false,
                sttProvider = SttProviderType.ANDROID_SPEECH
            )
        )
        assertEquals(
            VoiceCaptureCoordinator.ToggleAction.IGNORE_BUSY,
            VoiceCaptureCoordinator.decideToggleAction(
                isAndroidListening = false,
                isAudioRecording = false,
                isTranscribing = true,
                hasRecordAudioPermission = true,
                sttProvider = SttProviderType.OPENAI_WHISPER
            )
        )
        assertEquals(
            VoiceCaptureCoordinator.ToggleAction.REQUIRE_PERMISSION,
            VoiceCaptureCoordinator.decideToggleAction(
                isAndroidListening = false,
                isAudioRecording = false,
                isTranscribing = false,
                hasRecordAudioPermission = false,
                sttProvider = SttProviderType.GROQ_WHISPER
            )
        )
        assertEquals(
            VoiceCaptureCoordinator.ToggleAction.START_AUDIO_RECORDING,
            VoiceCaptureCoordinator.decideToggleAction(
                isAndroidListening = false,
                isAudioRecording = false,
                isTranscribing = false,
                hasRecordAudioPermission = true,
                sttProvider = SttProviderType.GROQ_WHISPER
            )
        )
        assertEquals(
            VoiceCaptureCoordinator.ToggleAction.START_ANDROID_SPEECH,
            VoiceCaptureCoordinator.decideToggleAction(
                isAndroidListening = false,
                isAudioRecording = false,
                isTranscribing = false,
                hasRecordAudioPermission = true,
                sttProvider = SttProviderType.ANDROID_SPEECH
            )
        )
    }

    // -------------------------------------------------------------------------
    // 3. operation_id Persistence on Pre-Registered REMOTE_BRIDGE Tasks
    // -------------------------------------------------------------------------

    @Test
    fun `CommandTaskStore merges operation_id onto pre-registered REMOTE_BRIDGE record`() {
        val dir = Files.createTempDirectory("fm-opid-test").toFile()
        try {
            val store = CommandTaskStore(dir)
            val rawId = UUID.randomUUID().toString()
            val pid = "bridge:$rawId"

            // Step 1: RemoteTermuxClient.start pre-registers record without operationId
            val pre = store.create(
                backend = CommandTaskBackend.REMOTE_BRIDGE,
                pid = pid,
                logFile = pid,
                workDir = "/data/data/com.termux/files/home"
            )
            assertNull(pre.operationId)

            // Step 2: CommandTaskService.track attaches operationId + commandFingerprint
            val fp = CommandTaskStore.computeCommandFingerprint("echo hi", "internal", null, null)
            val tracked = store.create(
                backend = CommandTaskBackend.REMOTE_BRIDGE,
                pid = pid,
                logFile = pid,
                workDir = "/data/data/com.termux/files/home",
                operationId = "audit-op-9001",
                commandFingerprint = fp
            )
            assertEquals(pre.id, tracked.id)
            assertEquals("audit-op-9001", tracked.operationId)
            assertEquals(fp, tracked.commandFingerprint)

            // Step 3: findByOperationId reliably resolves the persisted record
            val found = store.findByOperationId("audit-op-9001")
            assertNotNull(found)
            assertEquals(pre.id, found!!.id)
            assertEquals(fp, found.commandFingerprint)

            // Step 4: conflicting operationId on same taskId is rejected
            val conflict = runCatching {
                store.create(
                    backend = CommandTaskBackend.REMOTE_BRIDGE,
                    pid = pid,
                    logFile = pid,
                    workDir = "/data/data/com.termux/files/home",
                    operationId = "different-op"
                )
            }
            assertTrue(conflict.isFailure)
        } finally {
            dir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 4. Embedded Async Shell __FORGEMIND_EXIT__ Stdout Leak Fix
    // -------------------------------------------------------------------------

    @Test
    fun `stripInternalExitMarkers and localSnapshot hide internal exit sentinel from stdout`() {
        assertEquals(
            "line1\nline2\n",
            CommandTaskProcess.stripInternalExitMarkers("line1\nline2\n\n__FORGEMIND_EXIT__:0\n")
        )
        assertEquals(
            "",
            CommandTaskProcess.stripInternalExitMarkers("\n__FORGEMIND_EXIT__:130\n")
        )

        val dir = Files.createTempDirectory("fm-exit-strip").toFile()
        try {
            val logFile = File(dir, "job.log").apply {
                writeText("hello stdout\n\n__FORGEMIND_EXIT__:0\n", Charsets.UTF_8)
            }
            val statusFile = File(dir, "job.status").apply { writeText("0\n", Charsets.UTF_8) }
            val store = CommandTaskStore(File(dir, "tasks"))
            val record = store.create(
                backend = CommandTaskBackend.EMBEDDED,
                pid = "999999",
                logFile = logFile.absolutePath,
                workDir = dir.absolutePath,
                statusFile = statusFile.absolutePath
            )
            val snap = CommandTaskProcess.localSnapshot(record, lines = 30)
            assertEquals(CommandTaskState.COMPLETED, snap.state)
            assertEquals(0, snap.exitCode)
            assertFalse("stdout must not leak __FORGEMIND_EXIT__: ${snap.stdout}", snap.stdout.orEmpty().contains("__FORGEMIND_EXIT__"))
            assertTrue("stdout must preserve user output: ${snap.stdout}", snap.stdout.orEmpty().contains("hello stdout"))
        } finally {
            dir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 5. Schedule Observability Policy
    // -------------------------------------------------------------------------

    @Test
    fun `SchedulePolicy computes explicit blocked reasons and preserves run result metadata`() {
        val now = 1_800_000_000_000L
        val queuedTask = ScheduledPrompt(
            id = "s1",
            sessionId = "chat-1",
            name = "Audit run",
            prompt = "ping",
            kind = "once",
            dateTime = "2027-01-01T10:00:00Z",
            timeZone = "UTC",
            enabled = true,
            nextRunAt = now + 60_000L,
            lastStatus = SchedulePolicy.STATUS_QUEUED
        )
        assertEquals(SchedulePolicy.REASON_QUEUED_AFTER_ACTIVE_RUN, SchedulePolicy.computeBlockedReason(queuedTask, agentRunning = true, nowMs = now))
        assertEquals("queued_waiting_workmanager", SchedulePolicy.computeBlockedReason(queuedTask, agentRunning = false, nowMs = now))

        val waitingFuture = queuedTask.copy(lastStatus = SchedulePolicy.STATUS_WAITING)
        assertEquals("awaiting_scheduled_time", SchedulePolicy.computeBlockedReason(waitingFuture, agentRunning = false, nowMs = now))

        val advanced = ScheduleService.computeAdvancedSchedule(
            current = waitingFuture,
            success = true,
            nowMs = now,
            runId = "s1:now:abc",
            resultSessionId = "chat-1",
            resultMessageId = "msg-42"
        )
        assertEquals(SchedulePolicy.STATUS_DONE, advanced.lastStatus)
        assertEquals("s1:now:abc", advanced.lastRunId)
        assertEquals("chat-1", advanced.lastResultSessionId)
        assertEquals("msg-42", advanced.lastResultMessageId)
        assertEquals("", advanced.blockedReason)
    }

    // -------------------------------------------------------------------------
    // 6. Code Mode Timeout Atomically Cancels PendingApproval
    // -------------------------------------------------------------------------

    private class EmptyMcpDao : McpServerDao {
        private val flow = MutableStateFlow<List<McpServerEntity>>(emptyList())
        override fun observeAll(): Flow<List<McpServerEntity>> = flow
        override suspend fun getAll(): List<McpServerEntity> = emptyList()
        override suspend fun getEnabled(): List<McpServerEntity> = emptyList()
        override suspend fun getById(id: String): McpServerEntity? = null
        override suspend fun upsert(server: McpServerEntity) = Unit
        override suspend fun deleteById(id: String) = Unit
    }

    private class NoopSnapshotDao : FileSnapshotDao {
        private val flow = MutableStateFlow<List<FileSnapshotEntity>>(emptyList())
        override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> = flow
        override suspend fun getById(id: String): FileSnapshotEntity? = null
        override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> = emptyList()
        override suspend fun upsert(snapshot: FileSnapshotEntity) = Unit
        override suspend fun markRestored(id: String) = Unit
    }

    private fun createTempEnv(tempDir: File): Pair<AgentToolRegistry, McpClientManager> {
        val fakeCtx = object : ContextWrapper(null) {
            override fun getFilesDir(): File = tempDir
            override fun getApplicationContext() = this
        }
        val bridge = TermuxBridge(fakeCtx)
        val chatFilesDir = File(tempDir, "chat_files").apply { mkdirs() }
        val mcp = McpClientManager(EmptyMcpDao(), bridge, chatFilesDir)
        val wm = WorkspaceManager(fakeCtx, bridge, NoopSnapshotDao())
        val registry = AgentToolRegistry(
            workspaceManager = wm,
            termuxBridge = bridge,
            mcpManager = mcp,
            webScraper = WebScraperEngine(fakeCtx)
        )
        return registry to mcp
    }

    @Test
    fun `CodeModeEngine timeout atomically expires pending approval and returns approval timeout diagnostics`() = runTest {
        val tempDir = Files.createTempDirectory("fm-cm-timeout").toFile()
        try {
            val (registry, mcpManager) = createTempEnv(tempDir)
            val approvalCancelled = AtomicBoolean(false)
            val approvalRegistered = CompletableDeferred<Unit>()
            val timeoutRuntime = object : CodeModeJsRuntime {
                override suspend fun execute(
                    code: String,
                    serverSlugs: Map<String, String>,
                    timeoutMs: Long,
                    maxCalls: Int,
                    dispatcher: CodeModeHostDispatcher
                ): CodeModeRunResult {
                    val tracker = currentCoroutineContext()[CodeModeApprovalTracker]
                    val bridgeScope = CodeModeBridgeLifecycle.create(currentCoroutineContext())
                    val innerJob = bridgeScope.launch {
                        dispatcher.dispatch("tool:knowledge_manage", """{"action":"index","path":"_temp/approval-probe.txt"}""")
                    }
                    // Fail immediately if fixture dispatch is rejected before it reaches approval.
                    innerJob.invokeOnCompletion { failure ->
                        if (!approvalRegistered.isCompleted) approvalRegistered.completeExceptionally(
                            failure ?: IllegalStateException("Fixture tool did not register its pending approval"))
                    }
                    approvalRegistered.await()
                    tracker?.expireAllPending("expired_on_timeout")
                    innerJob.cancel()
                    CodeModeBridgeLifecycle.close(bridgeScope)
                    return CodeModeRunResult(
                        ok = false,
                        errorMessage = "Code Mode execution timed out after 5s.",
                        durationMs = 5000L
                    )
                }
            }
            val engine = CodeModeEngine(
                builtInSpecsProvider = { registry.permissionToolSpecs().filter { it.name == "knowledge_manage" } },
                mcpManager = mcpManager,
                jsRuntimeProvider = { timeoutRuntime }
            )

            val out = engine.execute(
                code = "await tools.knowledge_manage({ action: 'index', path: '_temp/approval-probe.txt' });",
                timeoutSeconds = 5,
                innerToolInvoker = CodeModeInnerToolInvoker { toolName, _ ->
                    val tracker = currentCoroutineContext()[CodeModeApprovalTracker]
                    val waiter = CompletableDeferred<Boolean>()
                    tracker?.register("approval-kb-77", toolName) {
                        approvalCancelled.set(true)
                        waiter.cancel()
                    }
                    approvalRegistered.complete(Unit)
                    waiter.await()
                    ToolRunOutput("should never execute after timeout")
                }
            )

            assertTrue("Pending approval must be atomically cancelled on timeout", approvalCancelled.get())
            assertTrue(out.isError)
            assertEquals("CODEMODE_APPROVAL_TIMEOUT", out.errorCode)
            val data = out.structuredData
            assertNotNull(data)
            assertTrue(data!!["timed_out"]!!.jsonPrimitive.boolean)
            assertTrue(data["timed_out_waiting_approval"]!!.jsonPrimitive.boolean)
            val expiredArr = data["expired_approvals"]!!.jsonArray
            assertEquals(1, expiredArr.size)
            val ap = expiredArr[0].jsonObject
            assertEquals("approval-kb-77", ap["approval_id"]!!.jsonPrimitive.content)
            assertEquals("knowledge_manage", ap["tool_name"]!!.jsonPrimitive.content)
            assertEquals("expired_on_timeout", ap["status"]!!.jsonPrimitive.content)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 7. Instant Tail-First Chat Switching & Warm Multi-Session LRU Cache
    // -------------------------------------------------------------------------

    private class MultiSessionHistorySource(initial: Map<String, ChatHistorySnapshot>) : LazyHistorySource {
        val snapshots = initial.toMutableMap()
        val bodies = initial.mapValues { (sid, snap) ->
            snap.headers.associate { it.graph.id to it.graph.copy(content = "$sid:BODY_${it.graph.id}") }
        }.toMutableMap()
        val requested = mutableListOf<Pair<String, List<String>>>()
        val flows = initial.mapValues { (_, snap) -> MutableStateFlow<ChatHistorySnapshot?>(snap) }.toMutableMap()

        override suspend fun snapshot(sessionId: String): ChatHistorySnapshot? = snapshots[sessionId]
        override fun observe(sessionId: String): Flow<ChatHistorySnapshot?> = flows.getValue(sessionId)
        override suspend fun hydrate(headers: List<HistoryMessageHeader>): List<ChatMessageEntity> {
            val sid = headers.firstOrNull()?.graph?.sessionId ?: return emptyList()
            requested += sid to headers.map { it.graph.id }
            val map = bodies.getValue(sid)
            return headers.map { map.getValue(it.graph.id) }
        }
    }

    @Test
    fun `LazyChatHistory hydrates tail immediately then backfills window and serves warm switch in zero reads`() = runBlocking {
        val snapA = HistoryPagingFixtures.snapshot(100, "chatA")
        val snapB = HistoryPagingFixtures.snapshot(100, "chatB")
        val src = MultiSessionHistorySource(mapOf("chatA" to snapA, "chatB" to snapB))
        val loader = LazyChatHistory(src)

        // Cold open of chatA (100 messages): emits [loading(0), tail(12, loading=true), full(60, loading=false)]
        val coldA: List<HistoryPage> = withTimeout(5000) {
            loader.observe(HistoryWindow("chatA"), tailFirstLimit = ChatHistoryPaging.INITIAL_TAIL_STEP)
                .take(3)
                .toList()
        }
        assertTrue(coldA[0].loading)
        assertEquals(0, coldA[0].messages.size)
        assertTrue("Stage 1 tail should still mark backfill loading=true", coldA[1].loading)
        assertEquals(12, coldA[1].messages.size)
        assertEquals("chatA:BODY_m99", coldA[1].messages.last().content)
        assertFalse("Stage 2 full window should mark loading=false", coldA[2].loading)
        assertEquals(60, coldA[2].messages.size)
        assertEquals("chatA:BODY_m40", coldA[2].messages.first().content)
        assertEquals("chatA:BODY_m99", coldA[2].messages.last().content)
        // Verify tail was hydrated first (12), then only the remaining 48 were hydrated (total 60, zero duplicates)
        assertEquals(listOf(12, 48), src.requested.filter { it.first == "chatA" }.map { it.second.size })

        // Switch to chatB (same message IDs m0..m99 — must stay strictly isolated from chatA)
        val coldB: List<HistoryPage> = withTimeout(5000) {
            loader.observe(HistoryWindow("chatB"), tailFirstLimit = ChatHistoryPaging.INITIAL_TAIL_STEP)
                .take(3)
                .toList()
        }
        assertTrue(coldB.last().messages.all { it.sessionId == "chatB" && it.content.startsWith("chatB:") })

        // Switch BACK to warm chatA: frame 0 immediately emits cached 60 messages and revalidation does 0 body reads!
        src.requested.clear()
        val warmA: List<HistoryPage> = withTimeout(5000) {
            loader.observe(HistoryWindow("chatA"), tailFirstLimit = ChatHistoryPaging.INITIAL_TAIL_STEP)
                .take(2)
                .toList()
        }
        assertEquals("Warm switch must serve cached latest context on frame 0", 60, warmA[0].messages.size)
        assertEquals("chatA:BODY_m99", warmA[0].messages.last().content)
        assertFalse(warmA[1].loading)
        assertEquals(60, warmA[1].messages.size)
        assertEquals("Warm switch with unchanged snapshot must require 0 body hydrations", 0, src.requested.size)

        // Eviction clears warm cache
        loader.evictSession("chatA")
        assertNull(loader.peekCachedLatestPage("chatA"))
    }

    @Test
    fun `knowledge_search schema exposes include_disabled for inspecting disabled documents`() {
        val tempDir = Files.createTempDirectory("fm-kb-schema").toFile()
        try {
            val (registry, _) = createTempEnv(tempDir)
            val spec = registry.permissionToolSpecs().first { it.name == "knowledge_search" }
            val props = spec.parametersSchema["properties"]!!.jsonObject
            assertTrue("knowledge_search must expose include_disabled", props.containsKey("include_disabled"))
            assertTrue("knowledge_search must expose document_id", props.containsKey("document_id"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
