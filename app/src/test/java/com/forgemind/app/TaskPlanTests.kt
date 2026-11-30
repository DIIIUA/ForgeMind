package com.forgemind.app

import com.forgemind.app.agent.tasks.*
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TaskPlanTests {
    private val runs = mutableListOf<String>()
    private fun token() = UUID.randomUUID().toString().also { runs += it }
    @After fun cleanup() { runs.forEach(TaskProcessIdentity::deactivate) }
    private fun plan() = PlanDefinition("Build and verify", listOf(PlanStep("a", "Inspect"), PlanStep("b", "Implement", listOf("a"))))
    private fun done(id: String) = PlanStep(id, "Verified", status = PlanStepStatus.DONE, note = "Synthetic check passed")
    private fun rejects(block: () -> Unit) = assertTrue(runCatching(block).isFailure)

    @Test fun fullUnicodePlanAndEvidenceRoundTripWithoutClipping() {
        val text = "План🚀世界\u0000".repeat(100_000) + "PLAN_END"
        val original = TaskPlanState(plan = PlanDefinition(text, listOf(PlanStep("a", "One", note = text))))
        assertEquals(original, TaskPlanCodec.decode(TaskPlanCodec.encode(original)))
        assertTrue(TaskPlanPolicy.prompt(original).length < 8000)
    }
    @Test fun oldEmptyMetadataIsAValidEmptyPlan() {
        assertEquals(TaskPlanState(), TaskPlanCodec.decode("{}"))
    }
    @Test fun unknownOrCorruptMetadataIsExplicitAndNotSilentlyReplaced() = runTest {
        for (raw in listOf("""{"version":99,"unknown":"retained"}""", """{"status":"RUNNING"}""", """{"revision":-1}""")) {
            val store = Store(raw)
            val repo = TaskPlanRepository(store, "p")
            assertEquals(TaskRunStatus.CORRUPT, TaskPlanCodec.view(store.read("c")!!, "p").status)
            assertTrue(runCatching { repo.beginRun("c", token()) }.isFailure)
            assertEquals(raw, store.read("c"))
        }
    }
    @Test fun invalidDependenciesIdsAndCyclesAreRejected() {
        listOf(
            PlanDefinition(steps = listOf(PlanStep("a", "One"), PlanStep("a", "Duplicate"))),
            PlanDefinition(steps = listOf(PlanStep("a", "One", listOf("missing")))),
            PlanDefinition(steps = listOf(PlanStep("a", "One", listOf("a")))),
            PlanDefinition(steps = listOf(PlanStep("a", "One", listOf("b")), PlanStep("b", "Two", listOf("a")))),
            PlanDefinition(steps = listOf(PlanStep("a", ""))),
            PlanDefinition(steps = listOf(PlanStep("not a valid id", "One")))
        ).forEach { bad -> rejects { TaskPlanPolicy.validate(bad) } }
    }
    @Test fun largeDependencyChainsDoNotOverflowTheCallStack() {
        val steps = (0 until 10_000).map { n -> PlanStep("s$n", "Step $n", if (n == 0) emptyList() else listOf("s${n-1}")) }
        TaskPlanPolicy.validate(PlanDefinition(steps = steps))
    }
    @Test fun dependentStepCannotRunBeforeItsPrerequisite() {
        val state = TaskPlanState(plan = plan())
        rejects { TaskPlanPolicy.updateStep(state, "b", PlanStepStatus.RUNNING, null, 0) }
        val first = TaskPlanPolicy.updateStep(state, "a", PlanStepStatus.DONE, "Checked", 0)
        val second = TaskPlanPolicy.updateStep(first, "b", PlanStepStatus.RUNNING, null, 1)
        assertEquals(PlanStepStatus.RUNNING, second.plan.steps[1].status)
    }
    @Test fun completionRequiresEvidenceAndCannotEraseCompletedWork() {
        rejects { TaskPlanPolicy.validate(PlanDefinition(steps = listOf(PlanStep("a", "One", status = PlanStepStatus.DONE)))) }
        val state = TaskPlanState(plan = PlanDefinition(steps = listOf(done("a"))))
        rejects { TaskPlanPolicy.replace(state, PlanDefinition(), 0) }
        rejects { TaskPlanPolicy.updateStep(state, "a", PlanStepStatus.PENDING, null, 0) }
    }
    @Test fun concurrentEditsRequireFreshPlanRevision() = runTest {
        val repo = TaskPlanRepository(Store(), "p")
        val results = List(10) { async { runCatching { repo.edit("c") { TaskPlanPolicy.replace(it, plan(), 0).copy(planningEnabled = true) } } } }.awaitAll()
        assertEquals(1, results.count { it.isSuccess })
        assertEquals(1L, repo.get("c").revision)
    }
    @Test fun checkpointsDoNotInvalidatePlanRevisionAndEditsPreserveRuntime() = runTest {
        val repo = TaskPlanRepository(Store(), "p"); val id = token()
        repo.edit("c") { TaskPlanPolicy.replace(it, plan(), 0).copy(planningEnabled = true) }
        repo.beginRun("c", id); repo.checkpoint("c", id, TaskPhase.MODEL, "message")
        val state = repo.edit("c") { TaskPlanPolicy.updateStep(it, "a", PlanStepStatus.RUNNING, null, 1) }
        assertEquals(id, state.runId); assertEquals(TaskPhase.MODEL, state.phase)
        assertEquals("message", state.checkpointMessageId); assertEquals(2L, state.revision)
    }
    @Test fun finalAnswerDoesNotMarkUnfinishedPlanCompleted() = runTest {
        val repo = TaskPlanRepository(Store(), "p"); val id = token()
        repo.edit("c") { TaskPlanPolicy.replace(it, plan(), 0).copy(planningEnabled = true) }
        repo.beginRun("c", id)
        assertEquals(TaskRunStatus.WAITING_CONTINUATION, repo.finish("c", id, TaskRunStatus.COMPLETED).status)
    }
    @Test fun ordinaryReplyWithoutPlanCanFinishNormally() = runTest {
        val repo = TaskPlanRepository(Store(), "p"); val id = token()
        repo.beginRun("c", id)
        assertEquals(TaskRunStatus.COMPLETED, repo.finish("c", id, TaskRunStatus.COMPLETED).status)
    }
    @Test fun processDeathDuringModelResponseRequiresManualResumeWithoutToolGuard() = runTest {
        val store = Store(); val first = TaskPlanRepository(store, "old"); val id = token()
        first.beginRun("c", id); first.checkpoint("c", id, TaskPhase.MODEL, "m")
        val next = TaskPlanRepository(store, "new").get("c")
        assertEquals(TaskRunStatus.INTERRUPTED, next.status); assertFalse(next.recoveryGuard)
    }
    @Test fun processDeathInsideToolOrPausedToolBoundaryEnablesRecoveryGuard() = runTest {
        for (paused in listOf(false, true)) {
            val store = Store(); val first = TaskPlanRepository(store, "old"); val id = token()
            first.beginRun("c", id); first.checkpoint("c", id, TaskPhase.TOOLS, "assistant", paused)
            val next = TaskPlanRepository(store, "new").get("c")
            assertEquals(TaskRunStatus.INTERRUPTED, next.status); assertTrue(next.recoveryGuard)
        }
    }
    @Test fun sameProcessBackupOfAnOldRunCannotMasqueradeAsLive() = runTest {
        val store = Store(); val repo = TaskPlanRepository(store, "p"); val id = token()
        repo.beginRun("c", id); repo.checkpoint("c", id, TaskPhase.TOOLS, "m")
        val backup = store.read("c")!!
        repo.finish("c", id, TaskRunStatus.STOPPED)
        store.update("c") { backup }
        assertEquals(TaskRunStatus.INTERRUPTED, repo.get("c").status)
        assertTrue(repo.get("c").recoveryGuard)
    }
    @Test fun lateFinishAndCheckpointCannotOverwriteANewerRun() = runTest {
        val repo = TaskPlanRepository(Store(), "p"); val first = token(); val second = token()
        repo.beginRun("c", first); repo.beginRun("c", second)
        repo.finish("c", first, TaskRunStatus.STOPPED)
        assertEquals(second, repo.get("c").runId)
        assertTrue(runCatching { repo.checkpoint("c", first, TaskPhase.MODEL, "old") }.isFailure)
    }
    @Test fun stopInsideToolEnablesGuardEvenBeforeProcessDeath() = runTest {
        val repo = TaskPlanRepository(Store(), "p"); val id = token()
        repo.beginRun("c", id); repo.checkpoint("c", id, TaskPhase.TOOLS, "m")
        assertTrue(repo.finish("c", id, TaskRunStatus.STOPPED).recoveryGuard)
    }
    @Test fun newRunBeforeOldCancellationCleanupCannotBypassGuard() = runTest {
        val repo = TaskPlanRepository(Store(), "p"); val first = token(); val next = token()
        repo.beginRun("c", first); repo.checkpoint("c", first, TaskPhase.TOOLS, "m")
        assertTrue(repo.beginRun("c", next).recoveryGuard)
        repo.finish("c", first, TaskRunStatus.STOPPED)
        assertTrue(repo.get("c").recoveryGuard)
    }
    @Test fun outcomeAcknowledgementNeverChangesLivePhaseOrRunOwnership() = runTest {
        val repo = TaskPlanRepository(Store(), "p"); val id = token()
        try {
            repo.beginRun("c", id); repo.checkpoint("c", id, TaskPhase.TOOLS, "m")
            val reviewed = repo.confirmExternalActions("c")
            assertFalse(reviewed.recoveryGuard)
            assertEquals(TaskPhase.TOOLS, reviewed.phase)
            assertEquals(TaskRunStatus.RUNNING, reviewed.status)
            assertEquals(id, reviewed.runId)
            assertTrue(repo.finish("c", id, TaskRunStatus.STOPPED).recoveryGuard)
            assertFalse(repo.confirmExternalActions("c").recoveryGuard)
        } finally { repo.finish("c", id, TaskRunStatus.COMPLETED) }
    }
    @Test fun losingLiveOwnershipUpdatesObservedStateWithoutChangingSavedData() = runTest {
        val store = Store(); val repo = TaskPlanRepository(store, "p"); val id = token()
        repo.beginRun("c", id)
        val seen = mutableListOf<TaskPlanState?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.observe("c").collect { seen += it } }
        val before = store.read("c")
        TaskProcessIdentity.deactivate(id); runCurrent()
        assertEquals(TaskRunStatus.INTERRUPTED, seen.last()?.status)
        assertEquals(before, store.read("c"))
    }
    @Test fun planProtocolPaginatesWithoutDeletingHiddenSteps() = runTest {
        val repo = TaskPlanRepository(Store(), "p")
        repo.edit("c") { TaskPlanPolicy.replace(it, PlanDefinition(steps = (0..120).map { n -> PlanStep("s$n", "Step $n") }), 0) }
        val page = Json.parseToJsonElement(repo.manage("c", buildJsonObject { put("action", "plan_get"); put("limit", 100) })).jsonObject
        assertEquals(100, page["steps"]!!.jsonArray.size); assertEquals(121, page["total_steps"]!!.jsonPrimitive.int)
        assertEquals(100, page["next_offset"]!!.jsonPrimitive.int); assertEquals(121, repo.get("c").plan.steps.size)
    }
    @Test fun malformedProtocolEditsAndMissingRevisionsLeavePlanIntact() = runTest {
        val store = Store(); val repo = TaskPlanRepository(store, "p")
        for (args in listOf(
            buildJsonObject { put("action", "plan_set"); put("plan_json", "not-json"); put("expected_revision", 0) },
            buildJsonObject { put("action", "plan_set"); put("plan_json", "{\"goal\":\"x\"}") }
        )) assertTrue(runCatching { repo.manage("c", args) }.isFailure)
        assertEquals("{}", store.read("c"))
    }
    @Test fun structuredPlanArgumentsWorkWithoutDoubleEncodedJson() = runTest {
        val repo = TaskPlanRepository(Store(), "p")
        repo.enablePlanning("c", "Requested task")
        repo.manage("c", buildJsonObject {
            put("action", "plan_set"); put("expected_revision", 1)
            put("plan", TaskPlanCodec.json.encodeToJsonElement(plan()))
        })
        assertEquals(plan(), repo.get("c").plan)
        assertEquals(2L, repo.get("c").revision)
    }
    @Test fun boundedContinuationStopsWhenModelIgnoresProgress() {
        val budget = TaskContinuationBudget(0); val state = TaskPlanState(revision = 1, plan = plan(), planningEnabled = true)
        assertTrue(budget.shouldContinue(state)); assertTrue(budget.shouldContinue(state)); assertFalse(budget.shouldContinue(state))
        assertTrue(budget.shouldContinue(state.copy(revision = 2)))
    }
    @Test fun blockedPlansAndUnchangedOldPlansDoNotForceUnrelatedRepliesToContinue() {
        assertFalse(TaskContinuationBudget(1).shouldContinue(TaskPlanState(revision = 1, plan = plan(), planningEnabled = true)))
        assertFalse(TaskContinuationBudget(0).shouldContinue(TaskPlanState(revision = 1,
            plan = PlanDefinition(steps = listOf(PlanStep("a", "Need owner", status = PlanStepStatus.BLOCKED))))))
    }
    @Test fun pauseStopsAtBoundaryAndContinuesExactlyOnce() = runTest {
        val gate = TaskPauseGate("run"); var paused = 0; var resumed = 0; var actions = 0
        gate.request()
        val work = launch { gate.boundary({ paused++ }, { resumed++ }); actions++ }
        runCurrent(); assertEquals(TaskPauseState.PAUSED, gate.state.value); assertEquals(0, actions)
        gate.resume(); work.join(); assertEquals(1, paused); assertEquals(1, resumed); assertEquals(1, actions)
    }
    @Test fun cancellingPausedRunNeverExecutesTheNextAction() = runTest {
        val gate = TaskPauseGate("run"); var actions = 0; gate.request()
        val work = launch { gate.boundary({}, {}); actions++ }
        runCurrent(); work.cancelAndJoin(); gate.resume(); runCurrent()
        assertEquals(0, actions)
    }
    @Test fun cancellingPauseRequestBeforeBoundaryDoesNotSuspend() = runTest {
        val gate = TaskPauseGate("run"); gate.request(); gate.resume()
        gate.boundary({ error("Should not pause") }, { error("Should not resume") })
    }
    @Test fun pauseRequestedAgainDuringResumeIsNotLost() = runTest {
        val gate = TaskPauseGate("run"); var pauses = 0; var resumes = 0; var action = false
        gate.request()
        val work = launch { gate.boundary({ pauses++ }, { resumes++; if (resumes == 1) gate.request() }); action = true }
        runCurrent(); gate.resume(); runCurrent()
        assertEquals(2, pauses); assertFalse(action)
        gate.resume(); work.join(); assertTrue(action)
    }
    @Test fun requestingPauseDoesNotCancelAnInFlightResponse() = runTest {
        val gate = TaskPauseGate("run"); val network = CompletableDeferred<String>(); var saved = ""; var action = false
        val work = launch { saved = network.await(); gate.boundary({}, {}); action = true }
        runCurrent(); gate.request(); assertTrue(network.isActive)
        network.complete("full paid response"); runCurrent()
        assertEquals("full paid response", saved); assertFalse(action)
        gate.resume(); work.join(); assertTrue(action)
    }
    @Test fun pauseAbandonsApprovalWithoutApprovingOrExecutingTheCall() = runTest {
        val gate = TaskPauseGate("run"); val approval = CompletableDeferred<Boolean>(); var answer: Boolean? = null
        val work = launch { answer = gate.awaitDecisionOrPause(approval) { false } }
        runCurrent(); gate.request(); work.join()
        assertEquals(false, answer)
        assertFalse(approval.isCompleted)
        assertEquals(TaskPauseState.REQUESTED, gate.state.value)
    }
    @Test fun sequentialResultsAreCommittedBeforeParkingAndPendingCallsNeverStart() = runTest {
        val gate = TaskPauseGate("run"); val receipts = mutableListOf<String>(); var committed = false; var calls = 0
        val work = launch {
            repeat(3) {
                if (gate.shouldSkipPendingTool()) receipts += "not executed"
                else { calls++; receipts += "full result"; gate.request() }
            }
            committed = true
            gate.boundary({ check(committed); check(receipts.size == 3) }, {})
        }
        runCurrent()
        assertEquals(1, calls); assertEquals(listOf("full result", "not executed", "not executed"), receipts)
        assertTrue(committed); assertEquals(TaskPauseState.PAUSED, gate.state.value)
        gate.resume(); work.join()
    }

    private class Store(initial: String = "{}") : TaskPlanStorage {
        private val mutex = Mutex()
        private val raw = MutableStateFlow<String?>(initial)
        override fun observe(sessionId: String): Flow<String?> = raw
        override suspend fun read(sessionId: String) = raw.value
        override suspend fun update(sessionId: String, transform: (String) -> String): String = mutex.withLock {
            transform(requireNotNull(raw.value)).also { raw.value = it }
        }
    }
}
