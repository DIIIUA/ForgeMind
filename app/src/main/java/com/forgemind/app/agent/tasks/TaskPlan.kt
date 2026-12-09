package com.forgemind.app.agent.tasks

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.intOrNull

@Serializable enum class PlanStepStatus { PENDING, RUNNING, DONE, BLOCKED, SKIPPED }
@Serializable enum class TaskRunStatus { IDLE, RUNNING, PAUSED, INTERRUPTED, WAITING_CONTINUATION, COMPLETED, FAILED, STOPPED, CORRUPT }
@Serializable enum class TaskPhase { READY, MODEL, TOOLS, APPROVAL }

/** UI ownership only; this is not part of persisted task JSON or model memory. */
data class OwnedTaskPlan(val sessionId:String,val state:TaskPlanState?) {
    fun forSession(id:String):TaskPlanState?=state.takeIf { sessionId==id }
}

@Serializable
data class PlanStep(
    val id: String,
    val title: String,
    val dependsOn: List<String> = emptyList(),
    val status: PlanStepStatus = PlanStepStatus.PENDING,
    val note: String = ""
)

@Serializable
data class PlanDefinition(val goal: String = "", val steps: List<PlanStep> = emptyList())

/** Only plan edits advance revision; runtime checkpoints cannot invalidate a model's plan revision. */
@Serializable
data class TaskPlanState(
    val version: Int = 2,
    val revision: Long = 0,
    val plan: PlanDefinition = PlanDefinition(),
    val runId: String = "",
    val processId: String = "",
    val status: TaskRunStatus = TaskRunStatus.IDLE,
    val phase: TaskPhase = TaskPhase.READY,
    val checkpointMessageId: String? = null,
    val checkpointSequence: Long = 0,
    val updatedAt: Long = 0,
    val recoveryGuard: Boolean = false,
    val planningEnabled: Boolean = false
) {
    val unfinished: Boolean get() = plan.steps.any { it.status !in setOf(PlanStepStatus.DONE, PlanStepStatus.SKIPPED) }
    val hasPlan: Boolean get() = plan.steps.isNotEmpty() || plan.goal.isNotBlank()
    fun forProcess(currentProcess: String, liveRun: Boolean = true): TaskPlanState =
        if (processId.isNotBlank() && (processId != currentProcess || !liveRun) && status in setOf(TaskRunStatus.RUNNING, TaskRunStatus.PAUSED))
            copy(status = TaskRunStatus.INTERRUPTED, recoveryGuard = recoveryGuard || phase in setOf(TaskPhase.TOOLS, TaskPhase.APPROVAL))
        else this
}

object TaskPlanCodec {
    val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    fun encode(state: TaskPlanState): String = json.encodeToString(state)
    fun decode(raw: String): TaskPlanState {
        val savedVersion = json.parseToJsonElement(raw).jsonObject["version"]?.jsonPrimitive?.intOrNull ?: 1
        val decoded = json.decodeFromString<TaskPlanState>(raw)
        require(savedVersion in 1..2) { "Unsupported task plan version; original data retained" }
        // v1 did not record owner opt-in. Keep its plan, but never infer consent from run status.
        val state = if (savedVersion == 1) decoded.copy(version = 2, planningEnabled = false) else decoded
        return state.also {
        require(it.revision >= 0 && it.checkpointSequence >= 0) { "Invalid task revision/checkpoint" }
        if (it.status in setOf(TaskRunStatus.RUNNING, TaskRunStatus.PAUSED)) require(it.runId.isNotBlank() && it.processId.isNotBlank()) {
            "An active task must identify its owning run/process"
        }
        TaskPlanPolicy.validate(it.plan)
        }
    }
    fun view(raw: String, processId: String): TaskPlanState = runCatching {
        decode(raw).let { it.forProcess(processId, TaskProcessIdentity.isLive(it.runId, processId)) }
    }
        .getOrElse { TaskPlanState(status = TaskRunStatus.CORRUPT) }
}

object TaskPlanPolicy {
    fun validate(plan: PlanDefinition) {
        val byId = plan.steps.associateBy { it.id }
        require(byId.size == plan.steps.size) { "Step IDs must be unique" }
        val incoming = mutableMapOf<String, Int>()
        val children = mutableMapOf<String, MutableList<String>>()
        for (step in plan.steps) {
            require(step.id.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "Invalid step ID" }
            require(step.title.isNotBlank()) { "Step title is empty" }
            if (step.status == PlanStepStatus.DONE) require(step.note.isNotBlank()) { "Completed steps need evidence in note" }
            require(step.dependsOn.distinct().size == step.dependsOn.size) { "Duplicate dependency" }
            require(step.dependsOn.all { it in byId && it != step.id }) { "Missing or self dependency" }
            incoming[step.id] = step.dependsOn.size
            step.dependsOn.forEach { children.getOrPut(it) { mutableListOf() }.add(step.id) }
            if (step.status in setOf(PlanStepStatus.RUNNING, PlanStepStatus.DONE)) require(step.dependsOn.all {
                byId.getValue(it).status == PlanStepStatus.DONE
            }) { "Complete prerequisites before running/completing a dependent step" }
        }
        val ready = ArrayDeque(incoming.filterValues { it == 0 }.keys)
        var visited = 0
        while (ready.isNotEmpty()) {
            val id = ready.removeFirst(); visited++
            children[id].orEmpty().forEach { child ->
                val left = incoming.getValue(child) - 1
                incoming[child] = left
                if (left == 0) ready.addLast(child)
            }
        }
        require(visited == plan.steps.size) { "Plan dependencies contain a cycle" }
    }

    private fun revisionMismatchMessage(state: TaskPlanState, expectedRevision: Long): String {
        val doneCount = state.plan.steps.count { it.status == PlanStepStatus.DONE }
        return "Plan changed (expected_revision=$expectedRevision, current_revision=${state.revision}, " +
            "planning_enabled=${state.planningEnabled}, run_status=${state.status.name}, " +
            "completed_steps=$doneCount/${state.plan.steps.size}); retry with expected_revision=${state.revision} or read plan_get"
    }

    fun replace(state: TaskPlanState, plan: PlanDefinition, expectedRevision: Long): TaskPlanState {
        require(state.revision == expectedRevision) { revisionMismatchMessage(state, expectedRevision) }
        validate(plan)
        // Completed work stays recorded even when the remaining plan is revised.
        val next = plan.steps.associateBy { it.id }
        require(state.plan.steps.filter { it.status == PlanStepStatus.DONE }.all {
            next[it.id]?.status == PlanStepStatus.DONE
        }) { "Retain completed steps and their IDs when revising the plan" }
        return state.copy(plan = plan, revision = state.revision + 1, updatedAt = System.currentTimeMillis())
    }

    /**
     * Starts a fresh plan (or clears an inactive completed plan) inside the same chat,
     * only after explicit owner confirmation and never while a live run is active.
     */
    fun resetForNewPlan(
        state: TaskPlanState,
        goal: String,
        expectedRevision: Long? = null,
        enablePlanning: Boolean = goal.isNotBlank()
    ): TaskPlanState {
        check(state.status !in setOf(TaskRunStatus.RUNNING, TaskRunStatus.PAUSED)) {
            "Stop the live run before resetting the task plan"
        }
        if (expectedRevision != null) {
            require(state.revision == expectedRevision) { revisionMismatchMessage(state, expectedRevision) }
        }
        val cleanGoal = goal.trim()
        val freshPlan = PlanDefinition(goal = cleanGoal, steps = emptyList())
        if (cleanGoal.isNotEmpty()) validate(freshPlan)
        return state.copy(
            plan = freshPlan,
            planningEnabled = enablePlanning,
            status = TaskRunStatus.IDLE,
            phase = TaskPhase.READY,
            recoveryGuard = false,
            revision = state.revision + 1,
            updatedAt = System.currentTimeMillis()
        )
    }

    fun updateStep(state: TaskPlanState, id: String, status: PlanStepStatus, note: String?, expectedRevision: Long): TaskPlanState {
        require(state.plan.steps.any { it.id == id }) { "Step not found" }
        return replace(state, state.plan.copy(steps = state.plan.steps.map {
            if (it.id == id) it.copy(status = status, note = note ?: it.note) else it
        }), expectedRevision)
    }

    fun prompt(state: TaskPlanState): String {
        if ((!state.planningEnabled || !state.hasPlan) && !state.recoveryGuard) return ""
        return buildString {
            appendLine(if (state.planningEnabled) "\n=== USER-ENABLED TASK PLAN (revision ${state.revision}) ===" else "\n=== EXECUTION RECOVERY NOTICE ===")
            if (state.planningEnabled) appendLine("Goal preview: ${state.plan.goal.take(1200)}")
            appendLine("Run=${state.status}; checkpoint=${state.checkpointSequence}; phase=${state.phase}.")
            if (state.recoveryGuard) appendLine("Previous external actions may have completed before interruption. Current user permissions remain in force; this notice never requires a new approval. Check actual state before repeating a possibly completed action; never infer failure from interruption.")
            if (!state.planningEnabled) return@buildString
            val done = state.plan.steps.filter { it.status == PlanStepStatus.DONE }.mapTo(hashSetOf()) { it.id }
            val selected = state.plan.steps.filter { it.status == PlanStepStatus.RUNNING } +
                state.plan.steps.filter { it.status == PlanStepStatus.PENDING && it.dependsOn.all(done::contains) }.take(6)
            for (step in selected.distinctBy { it.id }.take(8)) appendLine("${step.id} [${step.status}]: ${step.title.take(400)}")
            appendLine("This is a bounded preview, not deleted data. Use chat_manage(action=plan_get, offset?, limit?) to read the full plan; plan_step with expected_revision records progress and evidence. Never label unfinished work completed.")
        }
    }
}

/** Prevents a model that ignores plan progress from being billed in an endless continuation loop. */
class TaskContinuationBudget(private val startingRevision: Long) {
    private var lastRevision = startingRevision
    private var withoutProgress = 0
    fun shouldContinue(state: TaskPlanState): Boolean {
        if (!state.planningEnabled || state.revision <= startingRevision || !state.unfinished) return false
        val done = state.plan.steps.filter { it.status == PlanStepStatus.DONE }.mapTo(hashSetOf()) { it.id }
        if (state.plan.steps.none { it.status == PlanStepStatus.RUNNING ||
                (it.status == PlanStepStatus.PENDING && it.dependsOn.all(done::contains)) }) return false
        if (state.revision != lastRevision) { lastRevision = state.revision; withoutProgress = 0 }
        if (withoutProgress >= 2) return false
        withoutProgress++
        return true
    }
}
