package com.forgemind.app.data.prefs

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class ToolGrant(val sessionId: String, val toolName: String, val fingerprint: String,
    val createdAt: Long = System.currentTimeMillis())

@Serializable
data class CompactionEvent(val sessionId: String, val before: Int, val after: Int, val automatic: Boolean,
    val restored: Boolean = false, val createdAt: Long = System.currentTimeMillis())

@Serializable
private data class FeatureState(val grants: List<ToolGrant> = emptyList(), val compactions: List<CompactionEvent> = emptyList(),
    val schedules: List<com.forgemind.app.scheduling.ScheduledPrompt> = emptyList(),
    val runs: List<com.forgemind.app.scheduling.ScheduledRun> = emptyList(),
    val pendingScheduleQueue: List<com.forgemind.app.scheduling.PendingScheduledRun> = emptyList(),
    val recoveryBinding:com.forgemind.app.data.recovery.RecoveryStorageBinding?=null)

/** Private feature state. Grants contain no credentials or command arguments; schedules contain the user's own prompts. */
class ConversationFeatureStore(
    context: Context,
    private val editionAccess: com.forgemind.app.license.EditionAccessPolicy = com.forgemind.app.license.EditionAccessPolicy()
) {
    val permissionPolicies = ChatPermissionStore(context)
    val instructionPresets = InstructionPresetStore(context)
    internal val historySyncScheduleGate=com.forgemind.app.data.config.ConfigurationWriteGate {
        com.forgemind.app.data.sync.HistorySyncScheduleWriteBlocked()
    }
    private val prefs = context.getSharedPreferences("conversation_features", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var state = runCatching { json.decodeFromString<FeatureState>(prefs.getString("state", "{}")!!) }.getOrDefault(FeatureState())
    private val _grants = MutableStateFlow(state.grants)
    val grants = _grants.asStateFlow()
    private val _compactions = MutableStateFlow(state.compactions)
    val compactions = _compactions.asStateFlow()
    private val _schedules = MutableStateFlow(state.schedules)
    val schedules = _schedules.asStateFlow()
    private val _pendingScheduleQueue = MutableStateFlow(state.pendingScheduleQueue)
    val pendingScheduleQueue = _pendingScheduleQueue.asStateFlow()
    private val syncJson=Json{ignoreUnknownKeys=false;encodeDefaults=true}
    private fun actualState():FeatureState=syncJson.decodeFromString(prefs.getString("state","{}").orEmpty())
    @Synchronized private fun save(next: FeatureState) {
        fun commit(value:FeatureState) {
            check(prefs.edit().putString("state",json.encodeToString(value)).commit()){"Не удалось сохранить настройки функций"}
            state=value;_grants.value=state.grants;_compactions.value=state.compactions;_schedules.value=state.schedules;_pendingScheduleQueue.value=state.pendingScheduleQueue
        }
        if(next.schedules!=state.schedules)historySyncScheduleGate.writeNow{commit(next)}
        else {
            // Grants/run status may finish while schedule recovery is frozen. An uncertain preferences
            // commit may have updated its memory map: do not write the stale cached schedules over it.
            val schedules=if(historySyncScheduleGate.frozen)actualState().schedules else next.schedules
            commit(next.copy(schedules=schedules))
        }
    }
    @Synchronized internal fun captureSyncSchedules()=
        com.forgemind.app.data.sync.HistorySyncSchedulePolicy.capture(actualState().schedules)
    @Synchronized internal fun replaceSyncSchedules(before:List<com.forgemind.app.scheduling.ScheduledPrompt>,
        after:List<com.forgemind.app.scheduling.ScheduledPrompt>) {
        com.forgemind.app.data.sync.HistorySyncSchedulePolicy.validate(after)
        val actual=actualState()
        check(actual.schedules.sortedBy{it.id}==before.sortedBy{it.id} || actual.schedules.sortedBy{it.id}==after.sortedBy{it.id}) {
            "Schedules changed outside synchronization"
        }
        historySyncScheduleGate.writeNow{save(actual.copy(schedules=after.sortedBy{it.id}))}
        check(actualState().schedules.sortedBy{it.id}==after.sortedBy{it.id})
    }
    @Synchronized fun allowed(sessionId: String, tool: String, fingerprint: String): Boolean =
        state.grants.any { it.sessionId == sessionId && it.toolName == tool && it.fingerprint == fingerprint }
    @Synchronized fun grant(value: ToolGrant) = save(state.copy(grants =
        (state.grants.filterNot { it.sessionId == value.sessionId && it.toolName == value.toolName } + value).takeLast(500)))
    @Synchronized fun revoke(sessionId: String, tool: String) = save(state.copy(grants =
        state.grants.filterNot { it.sessionId == sessionId && it.toolName == tool }))
    @Synchronized fun clearToolGrants(tools: Set<String>? = null) = save(state.copy(grants =
        if (tools == null) emptyList() else state.grants.filterNot { it.toolName in tools }))
    @Synchronized fun clearGrants(sessionId: String) = save(state.copy(grants = state.grants.filterNot { it.sessionId == sessionId }))
    @Synchronized fun record(event: CompactionEvent) = save(state.copy(compactions = (state.compactions + event).takeLast(200)))
    @Synchronized fun markCompactionRestored(sessionId: String) {
        val index=state.compactions.indexOfLast {it.sessionId==sessionId && !it.restored}
        if(index>=0) save(state.copy(compactions=state.compactions.mapIndexed {i,event -> if(i==index)event.copy(restored=true)else event}))
    }
    @Synchronized fun saveSchedule(task: com.forgemind.app.scheduling.ScheduledPrompt) {
        if (task.enabled && state.schedules.none { it.id == task.id && it.enabled }) {
            editionAccess.requireCapacity(com.forgemind.app.license.WorkspaceCapacity.ACTIVE_SCHEDULES, state.schedules.count { it.enabled })
        }
        require(state.schedules.size < 100 || state.schedules.any { it.id == task.id }) { "Не больше 100 расписаний" }
        save(state.copy(schedules = state.schedules.filterNot { it.id == task.id } + task))
    }
    @Synchronized fun removeSchedule(id: String) = save(
        state.copy(
            schedules = state.schedules.filterNot { it.id == id },
            pendingScheduleQueue = state.pendingScheduleQueue.filterNot { it.taskId == id }
        )
    )
    /** Original bytes are retained by recovery before this explicit full-database switch. Grants are unchanged. */
    @Synchronized fun recoveryState(): String = prefs.getString("state", "{}").orEmpty()
    @Synchronized fun recoveryBinding()=state.recoveryBinding
    @Synchronized fun recoverSchedules(tasks: List<com.forgemind.app.scheduling.ScheduledPrompt>, label: String,
        binding:com.forgemind.app.data.recovery.RecoveryStorageBinding?=null) {
        require(tasks.size <= 100 && tasks.distinctBy { it.id }.size == tasks.size)
        tasks.forEach(com.forgemind.app.scheduling.SchedulePolicy::validate)
        save(state.copy(schedules = tasks.map { it.copy(enabled = false, nextRunAt = 0,
            revision = Math.addExact(it.revision, 1), lastStatus = label, lastError = "") },recoveryBinding=binding?:state.recoveryBinding))
    }
    @Synchronized fun canRunSchedule(id:String):Boolean = !historySyncScheduleGate.frozen &&
        state.schedules.filter{it.enabled}.sortedBy{it.id}
            .take(editionAccess.limit(com.forgemind.app.license.WorkspaceCapacity.ACTIVE_SCHEDULES)).any{it.id==id}
    @Synchronized fun createScheduleIfAbsent(task: com.forgemind.app.scheduling.ScheduledPrompt): Boolean {
        if (state.schedules.any { it.id == task.id }) return false
        saveSchedule(task); return true
    }
    @Synchronized fun removeScheduleIfRevision(id: String, expectedRevision: Long): Boolean {
        if (state.schedules.none { it.id == id && it.revision == expectedRevision }) return false
        removeSchedule(id); return true
    }
    /** Queue, run receipt and schedule status are committed together after the final CAS check. */
    @Synchronized fun enqueueReviewedScheduleRun(item: com.forgemind.app.scheduling.PendingScheduledRun,
        run: com.forgemind.app.scheduling.ScheduledRun): Int? {
        val task=state.schedules.firstOrNull {it.id==item.taskId && it.revision==item.revision} ?: return null
        val existing=state.pendingScheduleQueue.indexOfFirst {it.occurrenceId==item.occurrenceId}
        if(existing>=0) return existing+1
        require(state.pendingScheduleQueue.size<200) { "Schedule queue is full" }
        val queue=state.pendingScheduleQueue+item
        val runs=(state.runs.filterNot {it.id==run.id}+run).takeLast(1000)
        val updated=task.copy(lastRunId=run.id,blockedReason=run.blockedReason,lastStatus=run.status)
        save(state.copy(pendingScheduleQueue=queue,runs=runs,
            schedules=state.schedules.map {if(it.id==task.id) updated else it}))
        return queue.size
    }
    @Synchronized fun replaceSchedule(task: com.forgemind.app.scheduling.ScheduledPrompt, expectedRevision: Long): Boolean {
        if (state.schedules.none { it.id == task.id && it.revision == expectedRevision }) return false
        saveSchedule(task)
        return true
    }
    @Synchronized fun claimRun(run:com.forgemind.app.scheduling.ScheduledRun):Boolean {
        if(historySyncScheduleGate.frozen)return false
        return try{historySyncScheduleGate.writeNow {
            if(state.runs.any{it.id==run.id})false
            else {save(state.copy(runs=(state.runs+run).takeLast(1000)));true}
        }}catch(_:com.forgemind.app.data.sync.HistorySyncScheduleWriteBlocked){false}
    }
    @Synchronized fun runStatus(id: String): String? = state.runs.firstOrNull { it.id == id }?.status
    @Synchronized fun runsForTask(taskId: String, limit: Int = 10): List<com.forgemind.app.scheduling.ScheduledRun> =
        state.runs.filter { it.taskId == taskId }.sortedByDescending { it.createdAt }.take(limit.coerceIn(1, 50))
    @Synchronized fun upsertRunMeta(run: com.forgemind.app.scheduling.ScheduledRun) {
        val exists = state.runs.any { it.id == run.id }
        val nextRuns = if (exists) state.runs.map { if (it.id == run.id) run else it } else (state.runs + run).takeLast(1000)
        save(state.copy(runs = nextRuns))
    }
    @Synchronized fun finishRun(
        id: String,
        status: String,
        error: String = "",
        resultSessionId: String = "",
        resultMessageId: String = ""
    ) = save(state.copy(runs = state.runs.map {
        if (it.id == id) it.copy(
            status = status,
            finishedAt = System.currentTimeMillis(),
            error = error,
            blockedReason = "",
            resultSessionId = resultSessionId.ifBlank { it.resultSessionId },
            resultMessageId = resultMessageId.ifBlank { it.resultMessageId }
        ) else it
    }))
    /**
     * Atomically claims an unstarted run OR promotes an existing QUEUED placeholder into STARTED.
     * Prevents TOCTOU races between WorkManager and ScheduleService.onAgentIdle().
     */
    @Synchronized fun claimOrPromoteQueuedRun(run: com.forgemind.app.scheduling.ScheduledRun): Boolean {
        val existing = state.runs.firstOrNull { it.id == run.id }
        if (existing != null && existing.status != com.forgemind.app.scheduling.SchedulePolicy.STATUS_QUEUED) {
            return false
        }
        val nextRuns = if (existing != null) {
            state.runs.map { if (it.id == run.id) run else it }
        } else {
            (state.runs + run).takeLast(1000)
        }
        save(state.copy(runs = nextRuns))
        return true
    }

    @Synchronized fun releaseUnstartedRun(id: String) = save(
        state.copy(
            runs = state.runs.filterNot {
                it.id == id && (it.status == com.forgemind.app.scheduling.SchedulePolicy.STATUS_QUEUED || it.status == "STARTED")
            }
        )
    )

    /** Removes a run placeholder ONLY if it is still QUEUED (never deletes an already STARTED/DONE run). */
    @Synchronized fun releaseQueuedRun(id: String) = save(
        state.copy(
            runs = state.runs.filterNot {
                it.id == id && it.status == com.forgemind.app.scheduling.SchedulePolicy.STATUS_QUEUED
            }
        )
    )
    @Synchronized fun updateScheduleObservability(
        taskId: String,
        expectedRevision: Long,
        lastRunId: String? = null,
        blockedReason: String? = null,
        lastStatus: String? = null
    ) {
        val current = state.schedules.firstOrNull { it.id == taskId && it.revision == expectedRevision } ?: return
        val next = current.copy(
            lastRunId = lastRunId ?: current.lastRunId,
            blockedReason = blockedReason ?: current.blockedReason,
            lastStatus = lastStatus ?: current.lastStatus
        )
        save(state.copy(schedules = state.schedules.map { if (it.id == taskId) next else it }))
    }

    /** Appends an overlapping scheduled run to the persistent FIFO queue (idempotent by occurrenceId). Returns 1-based position. */
    @Synchronized fun enqueuePendingScheduleRun(item: com.forgemind.app.scheduling.PendingScheduledRun): Int {
        val existingIdx = state.pendingScheduleQueue.indexOfFirst { it.occurrenceId == item.occurrenceId }
        if (existingIdx >= 0) return existingIdx + 1
        val nextQueue = (state.pendingScheduleQueue + item).takeLast(200)
        save(state.copy(pendingScheduleQueue = nextQueue))
        return nextQueue.indexOfFirst { it.occurrenceId == item.occurrenceId } + 1
    }

    @Synchronized fun pendingScheduleQueueSnapshot(): List<com.forgemind.app.scheduling.PendingScheduledRun> =
        state.pendingScheduleQueue.toList()

    @Synchronized fun removePendingScheduleRun(occurrenceId: String) {
        if (state.pendingScheduleQueue.none { it.occurrenceId == occurrenceId }) return
        save(state.copy(pendingScheduleQueue = state.pendingScheduleQueue.filterNot { it.occurrenceId == occurrenceId }))
    }

    @Synchronized fun removePendingScheduleRunsForTask(taskId: String) {
        if (state.pendingScheduleQueue.none { it.taskId == taskId }) return
        save(state.copy(pendingScheduleQueue = state.pendingScheduleQueue.filterNot { it.taskId == taskId }))
    }

    @Synchronized fun queuePositionForTask(taskId: String): Int {
        val idx = state.pendingScheduleQueue.indexOfFirst { it.taskId == taskId }
        return if (idx >= 0) idx + 1 else 0
    }

    @Synchronized fun queuePositionForOccurrence(occurrenceId: String): Int {
        val idx = state.pendingScheduleQueue.indexOfFirst { it.occurrenceId == occurrenceId }
        return if (idx >= 0) idx + 1 else 0
    }
}
