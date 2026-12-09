package com.forgemind.app.agent.tasks

import androidx.room.withTransaction
import com.forgemind.app.data.db.ForgeMindDatabase
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

object TaskProcessIdentity {
    val id: String = UUID.randomUUID().toString()
    private val _liveRuns = MutableStateFlow<Map<String, String>>(emptyMap())
    val liveRuns = _liveRuns.asStateFlow()
    fun isLive(runId: String, processId: String) = _liveRuns.value[runId] == processId
    internal fun activate(runId: String, processId: String) { _liveRuns.update { it + (runId to processId) } }
    internal fun deactivate(runId: String) { _liveRuns.update { it - runId } }
}

interface TaskPlanStorage {
    fun observe(sessionId: String): Flow<String?>
    suspend fun read(sessionId: String): String?
    /** Transform the latest value and commit atomically with the rest of the chat row. */
    suspend fun update(sessionId: String, transform: (String) -> String): String
}

class RoomTaskPlanStorage(private val db: ForgeMindDatabase) : TaskPlanStorage {
    override fun observe(sessionId: String) = db.sessionDao().observeById(sessionId).map { it?.agentTaskJson }
    override suspend fun read(sessionId: String) = db.sessionDao().getById(sessionId)?.agentTaskJson
    override suspend fun update(sessionId: String, transform: (String) -> String): String = db.withTransaction {
        val chat = db.sessionDao().getById(sessionId) ?: error("Chat no longer exists")
        val raw = transform(chat.agentTaskJson)
        db.sessionDao().updateAgentTaskJson(chat.id, raw)
        raw
    }
}

class TaskPlanRepository(private val storage: TaskPlanStorage, val processId: String = TaskProcessIdentity.id) {
    fun observe(sessionId: String) = combine(storage.observe(sessionId), TaskProcessIdentity.liveRuns) { raw, _ -> raw?.let { TaskPlanCodec.view(it, processId) } }
    private fun current(raw: String) = TaskPlanCodec.decode(raw).let { it.forProcess(processId, TaskProcessIdentity.isLive(it.runId, processId)) }
    suspend fun get(sessionId: String): TaskPlanState = current(storage.read(sessionId) ?: error("Chat no longer exists"))
    suspend fun edit(sessionId: String, transform: (TaskPlanState) -> TaskPlanState): TaskPlanState =
        TaskPlanCodec.decode(storage.update(sessionId) { raw ->
            TaskPlanCodec.encode(transform(current(raw)))
        })

    suspend fun beginRun(sessionId: String, runId: String): TaskPlanState {
        TaskProcessIdentity.activate(runId, processId)
        return try { edit(sessionId) { old -> old.copy(runId = runId, processId = processId, status = TaskRunStatus.RUNNING, phase = TaskPhase.READY,
            recoveryGuard = old.status != TaskRunStatus.COMPLETED && (old.recoveryGuard ||
                (old.runId.isNotBlank() && old.runId != runId && old.status in setOf(TaskRunStatus.RUNNING, TaskRunStatus.PAUSED, TaskRunStatus.INTERRUPTED, TaskRunStatus.STOPPED, TaskRunStatus.FAILED) && old.phase in setOf(TaskPhase.TOOLS, TaskPhase.APPROVAL))),
            updatedAt = System.currentTimeMillis()) } }
        catch (failure: Throwable) { TaskProcessIdentity.deactivate(runId); throw failure }
    }
    suspend fun checkpoint(sessionId: String, runId: String, phase: TaskPhase, messageId: String?, paused: Boolean = false) = edit(sessionId) {
        check(it.runId == runId && it.processId == processId) { "Run has been superseded" }
        it.copy(phase = phase, checkpointMessageId = messageId ?: it.checkpointMessageId,
            checkpointSequence = it.checkpointSequence + 1, status = if (paused) TaskRunStatus.PAUSED else TaskRunStatus.RUNNING,
            updatedAt = System.currentTimeMillis())
    }
    suspend fun finish(sessionId: String, runId: String, result: TaskRunStatus): TaskPlanState = try { edit(sessionId) {
        if (it.runId != runId || it.processId != processId) it else it.copy(
            status = if (result == TaskRunStatus.COMPLETED && it.planningEnabled && it.unfinished) TaskRunStatus.WAITING_CONTINUATION else result,
            planningEnabled = it.planningEnabled && (result != TaskRunStatus.COMPLETED || it.unfinished),
            recoveryGuard = result != TaskRunStatus.COMPLETED && (it.recoveryGuard ||
                result in setOf(TaskRunStatus.STOPPED, TaskRunStatus.FAILED) && it.phase in setOf(TaskPhase.TOOLS, TaskPhase.APPROVAL)),
            updatedAt = System.currentTimeMillis())
    } } finally { TaskProcessIdentity.deactivate(runId) }

    /** Owner acknowledgement of past results only: no permission or current execution phase changes. */
    suspend fun confirmExternalActions(sessionId: String) = edit(sessionId) {
        it.copy(recoveryGuard = false, updatedAt = System.currentTimeMillis())
    }

    /** Owner entrypoints; model calls can enable planning only through freshly approved plan_enable. */
    suspend fun enablePlanning(sessionId: String, goal: String? = null, resetCompleted: Boolean = true) = edit(sessionId) {
        val cleanGoal = goal?.trim()?.takeIf(String::isNotBlank) ?: it.plan.goal
        check(cleanGoal.isNotBlank() || it.plan.steps.isNotEmpty()) { "Specify a task goal" }
        val shouldReset = resetCompleted &&
            it.plan.steps.isNotEmpty() &&
            !it.unfinished &&
            it.status !in setOf(TaskRunStatus.RUNNING, TaskRunStatus.PAUSED) &&
            cleanGoal != it.plan.goal
        if (shouldReset) {
            TaskPlanPolicy.resetForNewPlan(it, cleanGoal, expectedRevision = it.revision, enablePlanning = true)
        } else {
            val next = it.plan.copy(goal = cleanGoal)
            TaskPlanPolicy.replace(it, next, it.revision).copy(planningEnabled = true)
        }
    }

    suspend fun disablePlanning(sessionId: String) = edit(sessionId) {
        check(it.status !in setOf(TaskRunStatus.RUNNING, TaskRunStatus.PAUSED)) { "Stop the live run before leaving task mode" }
        it.copy(planningEnabled = false, revision = it.revision + 1, updatedAt = System.currentTimeMillis())
    }

    suspend fun manage(sessionId: String, args: JsonObject, ownerConfirmed: Boolean = false): String {
        fun text(key: String) = (args[key] as? JsonPrimitive)?.contentOrNull
        fun bool(key: String): Boolean? = (args[key] as? JsonPrimitive)?.booleanOrNull
        fun optionalRevision(): Long? = (args["expected_revision"] as? JsonPrimitive)?.longOrNull
        fun revision() = optionalRevision()
            ?: error("Read plan_get first; expected_revision is required for plan changes")
        val state = when (text("action")?.trim()?.lowercase()) {
            "plan_get" -> get(sessionId)
            "plan_enable" -> {
                check(ownerConfirmed) { "Enabling task mode needs fresh owner approval" }
                val goal = text("goal")?.trim() ?: error("goal is required")
                require(goal.isNotBlank()) { "goal must not be empty" }
                val explicitReset = bool("reset_completed")
                val expectedArg = optionalRevision()
                edit(sessionId) {
                    // When task mode is off and no live run is active, fresh owner approval authorizes
                    // starting from the latest revision even if the caller didn't pre-read an old completed plan.
                    val effectiveExpected = when {
                        it.planningEnabled -> expectedArg ?: error("Read plan_get first; expected_revision is required while task mode is active")
                        expectedArg == null -> it.revision
                        expectedArg == 0L && it.status !in setOf(TaskRunStatus.RUNNING, TaskRunStatus.PAUSED) -> it.revision
                        else -> expectedArg
                    }
                    val oldCompletedPlan = it.plan.steps.isNotEmpty() &&
                        !it.unfinished &&
                        it.status !in setOf(TaskRunStatus.RUNNING, TaskRunStatus.PAUSED)
                    val shouldReset = explicitReset ?: (oldCompletedPlan && !it.planningEnabled && goal != it.plan.goal)
                    if (shouldReset) {
                        TaskPlanPolicy.resetForNewPlan(it, goal, expectedRevision = effectiveExpected, enablePlanning = true)
                    } else {
                        TaskPlanPolicy.replace(it, it.plan.copy(goal = goal), effectiveExpected).copy(planningEnabled = true)
                    }
                }
            }
            "plan_reset" -> {
                check(ownerConfirmed) { "Resetting a task plan needs fresh owner approval" }
                val goal = text("goal")?.trim().orEmpty()
                val expectedArg = optionalRevision()
                edit(sessionId) {
                    val effectiveExpected = expectedArg ?: it.revision
                    TaskPlanPolicy.resetForNewPlan(
                        state = it,
                        goal = goal,
                        expectedRevision = effectiveExpected,
                        enablePlanning = goal.isNotEmpty()
                    )
                }
            }
            "plan_set" -> {
                val element = args["plan"] ?: text("plan_json")?.let { TaskPlanCodec.json.parseToJsonElement(it) } ?: error("plan is required")
                val plan = TaskPlanCodec.json.decodeFromJsonElement<PlanDefinition>(element)
                edit(sessionId) {
                    check(it.planningEnabled) { "Task mode is off. Use plan_enable with owner approval, or let the user start a task from the chat menu" }
                    TaskPlanPolicy.replace(it, plan, revision())
                }
            }
            "plan_step" -> {
                val id = text("step_id") ?: error("step_id is required")
                val status = PlanStepStatus.valueOf((text("step_status") ?: error("step_status is required")).uppercase())
                edit(sessionId) {
                    check(it.planningEnabled) { "Task mode is off" }
                    TaskPlanPolicy.updateStep(it, id, status, text("note"), revision())
                }
            }
            else -> error("Unknown plan action")
        }
        val offset = ((args["offset"] as? JsonPrimitive)?.intOrNull ?: 0).coerceIn(0, state.plan.steps.size)
        val limit = ((args["limit"] as? JsonPrimitive)?.intOrNull ?: 30).coerceIn(1, 100)
        val page = state.plan.steps.drop(offset).take(limit)
        return buildJsonObject {
            put("session_id", sessionId)
            put("revision", state.revision); put("goal", state.plan.goal); put("run_status", state.status.name)
            put("planning_enabled", state.planningEnabled)
            put("recovery_guard", state.recoveryGuard); put("total_steps", state.plan.steps.size); put("offset", offset)
            put("steps", TaskPlanCodec.json.encodeToJsonElement(page))
            if (offset + page.size < state.plan.steps.size) put("next_offset", offset + page.size)
        }.toString()
    }
}
