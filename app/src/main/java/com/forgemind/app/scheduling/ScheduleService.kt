package com.forgemind.app.scheduling

import android.content.Context
import androidx.work.*
import com.forgemind.app.data.prefs.ConversationFeatureStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ScheduleService(
    private val context: Context,
    private val store: ConversationFeatureStore,
    private val db: com.forgemind.app.data.db.ForgeMindDatabase,
    private val isAgentRunningProvider: () -> Boolean = { false },
    private val executeQueuedRun: (suspend (PendingScheduledRun) -> Unit)? = null
) {
    private val drainScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val draining = AtomicBoolean(false)
    fun preflight(args: kotlinx.serialization.json.JsonObject): ScheduleToolProblem? =
        ScheduleToolPolicy.validate(args, store.schedules.value)
    suspend fun manage(sessionId: String, args: kotlinx.serialization.json.JsonObject): String {
        fun text(key: String) = (args[key] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
        val action = text("action").lowercase().ifBlank { "list" }
        if (action == "list") {
            val filterId = text("id").takeIf { it.isNotBlank() }
            val nowMs = System.currentTimeMillis()
            val agentBusy = runCatching { isAgentRunningProvider() }.getOrDefault(false)
            val rows = store.schedules.value.let { list ->
                if (filterId != null) list.filter { it.id == filterId } else list
            }
            val queuedCount = store.pendingScheduleQueueSnapshot().size
            return kotlinx.serialization.json.buildJsonArray {
                rows.forEach { task ->
                    val recentRuns = store.runsForTask(task.id, limit = 5)
                    val queuePos = store.queuePositionForTask(task.id)
                    val effectiveBlocked = SchedulePolicy.computeBlockedReason(
                        task = task,
                        agentRunning = agentBusy,
                        nowMs = nowMs,
                        queuePosition = queuePos
                    )
                    add(kotlinx.serialization.json.buildJsonObject {
                        put("id", kotlinx.serialization.json.JsonPrimitive(task.id))
                        put("sessionId", kotlinx.serialization.json.JsonPrimitive(task.sessionId))
                        put("name", kotlinx.serialization.json.JsonPrimitive(task.name))
                        put("prompt", kotlinx.serialization.json.JsonPrimitive(task.prompt))
                        put("kind", kotlinx.serialization.json.JsonPrimitive(task.kind))
                        put("dateTime", kotlinx.serialization.json.JsonPrimitive(task.dateTime))
                        put("timeZone", kotlinx.serialization.json.JsonPrimitive(task.timeZone))
                        put("enabled", kotlinx.serialization.json.JsonPrimitive(task.enabled))
                        put("revision", kotlinx.serialization.json.JsonPrimitive(task.revision))
                        put("nextRunAt", kotlinx.serialization.json.JsonPrimitive(task.nextRunAt))
                        put("lastStatus", kotlinx.serialization.json.JsonPrimitive(if (queuePos > 0) SchedulePolicy.STATUS_QUEUED else task.lastStatus))
                        put("lastError", kotlinx.serialization.json.JsonPrimitive(task.lastError))
                        put("lastRunAt", kotlinx.serialization.json.JsonPrimitive(task.lastRunAt))
                        put("lastRunId", kotlinx.serialization.json.JsonPrimitive(task.lastRunId))
                        put("blockedReason", kotlinx.serialization.json.JsonPrimitive(effectiveBlocked))
                        put("queuePosition", kotlinx.serialization.json.JsonPrimitive(queuePos))
                        put("queuedCount", kotlinx.serialization.json.JsonPrimitive(queuedCount))
                        put("lastResultSessionId", kotlinx.serialization.json.JsonPrimitive(task.lastResultSessionId))
                        put("lastResultMessageId", kotlinx.serialization.json.JsonPrimitive(task.lastResultMessageId))
                        put("recentRuns", kotlinx.serialization.json.buildJsonArray {
                            recentRuns.forEach { r ->
                                add(kotlinx.serialization.json.buildJsonObject {
                                    put("run_id", kotlinx.serialization.json.JsonPrimitive(r.id))
                                    put("status", kotlinx.serialization.json.JsonPrimitive(r.status))
                                    put("is_run_now", kotlinx.serialization.json.JsonPrimitive(r.isRunNow))
                                    put("created_at", kotlinx.serialization.json.JsonPrimitive(r.createdAt))
                                    if (r.finishedAt > 0) put("finished_at", kotlinx.serialization.json.JsonPrimitive(r.finishedAt))
                                    if (r.blockedReason.isNotBlank()) put("blocked_reason", kotlinx.serialization.json.JsonPrimitive(r.blockedReason))
                                    if (r.error.isNotBlank()) put("error", kotlinx.serialization.json.JsonPrimitive(r.error))
                                    if (r.resultSessionId.isNotBlank()) put("result_session_id", kotlinx.serialization.json.JsonPrimitive(r.resultSessionId))
                                    if (r.resultMessageId.isNotBlank()) put("result_message_id", kotlinx.serialization.json.JsonPrimitive(r.resultMessageId))
                                })
                            }
                        })
                    })
                }
            }.toString()
        }
        val reviewed = store.schedules.value
        ScheduleToolPolicy.validate(args, reviewed)?.let { throw ScheduleToolException(it) }
        val old = if (action == "create") null else reviewed.firstOrNull { it.id == text("id") }
        if (action != "create") require(old != null) { "Расписание не найдено" }
        when (action) {
            "delete" -> {
                if (!store.removeScheduleIfRevision(old!!.id, old.revision)) throw ScheduleToolException(
                    ScheduleToolPolicy.conflict(old.revision, store.schedules.value.firstOrNull {it.id==old.id}?.revision))
                WorkManager.getInstance(context).cancelAllWorkByTag(tag(old.id))
            }
            "pause" -> save(old!!.copy(enabled = false), expectedRevision=old.revision)
            "enable" -> {
                require(db.sessionDao().getById(old!!.sessionId) != null) { "Укажите существующий чат" }
                save(old.copy(enabled = true), expectedRevision=old.revision)
            }
            "run_now" -> {
                require(db.sessionDao().getById(old!!.sessionId) != null) { "Укажите существующий чат" }
                val runId = enqueueRunNow(old)
                val agentBusy = runCatching { isAgentRunningProvider() }.getOrDefault(false)
                val queuePos = store.queuePositionForOccurrence(runId)
                val blockedReason = if (agentBusy) SchedulePolicy.REASON_QUEUED_AFTER_ACTIVE_RUN else "queued_waiting_workmanager"
                return kotlinx.serialization.json.buildJsonObject {
                    put("ok", kotlinx.serialization.json.JsonPrimitive(true))
                    put("action", kotlinx.serialization.json.JsonPrimitive("run_now"))
                    put("id", kotlinx.serialization.json.JsonPrimitive(old.id))
                    put("run_id", kotlinx.serialization.json.JsonPrimitive(runId))
                    put("session_id", kotlinx.serialization.json.JsonPrimitive(old.sessionId))
                    put("status", kotlinx.serialization.json.JsonPrimitive(SchedulePolicy.STATUS_QUEUED))
                    put("blocked_reason", kotlinx.serialization.json.JsonPrimitive(blockedReason))
                    put("queue_position", kotlinx.serialization.json.JsonPrimitive(queuePos))
                    put(
                        "note",
                        kotlinx.serialization.json.JsonPrimitive(
                            if (agentBusy) {
                                "run_now queued as $runId (position #$queuePos); it will start automatically in FIFO order immediately after the current active run finishes."
                            } else {
                                "run_now enqueued as $runId; starting immediately (with WorkManager backup)."
                            }
                        )
                    )
                }.toString()
            }
            "create", "update" -> {
                val target = text("session_id").ifBlank { old?.sessionId ?: sessionId }
                require(db.sessionDao().getById(target) != null) { "Укажите существующий чат" }
                save(ScheduleToolPolicy.proposal(sessionId, args, old).copy(sessionId=target),
                    expectedRevision=old?.revision, createOnly=action=="create")
            }
            else -> error("action: list/create/update/pause/enable/delete/run_now")
        }
        return "Расписание изменено: $action. Android может отложить запуск из-за сети или энергосбережения."
    }

    fun save(task: ScheduledPrompt, expectedRevision: Long? = null, createOnly: Boolean = false) {
        val clean = SchedulePolicy.normalize(task)
        SchedulePolicy.validate(clean)
        val current = store.schedules.value.firstOrNull { it.id == clean.id }
        if ((expectedRevision != null && current?.revision != expectedRevision) ||
            (createOnly && current != null) || (current != null && current.revision != clean.revision))
            throw ScheduleToolException(ScheduleToolPolicy.conflict(expectedRevision ?: clean.revision,current?.revision))
        val next = clean.copy(
            revision = Math.addExact(current?.revision ?: 0, 1),
            nextRunAt = if (clean.enabled) SchedulePolicy.next(clean, System.currentTimeMillis()) else 0,
            lastStatus = if (clean.enabled) SchedulePolicy.STATUS_WAITING else SchedulePolicy.STATUS_DISABLED,
            lastError = ""
        )
        val saved = if (current == null) store.createScheduleIfAbsent(next) else store.replaceSchedule(next, clean.revision)
        if (!saved) throw ScheduleToolException(ScheduleToolPolicy.conflict(clean.revision,
            store.schedules.value.firstOrNull {it.id==clean.id}?.revision))
        store.removePendingScheduleRunsForTask(clean.id)
        WorkManager.getInstance(context).cancelAllWorkByTag(tag(clean.id))
        if (next.enabled) enqueue(next)
    }

    fun delete(id: String) {
        store.removePendingScheduleRunsForTask(id)
        WorkManager.getInstance(context).cancelAllWorkByTag(tag(id))
        store.removeSchedule(id)
    }

    fun deleteForSessions(sessionIds: Set<String>) {
        if (sessionIds.isEmpty()) return
        val matching = store.schedules.value.filter { it.sessionId in sessionIds }
        matching.forEach { delete(it.id) }
    }

    fun restore() {
        val wm = WorkManager.getInstance(context)
        val all = store.schedules.value
        val activeIds = all.filter { it.enabled && it.nextRunAt > 0 }.map { it.id }.toSet()
        // Cancel stale WorkManager jobs for disabled or deleted tasks (e.g. after History Sync).
        all.filter { it.id !in activeIds }.forEach { wm.cancelAllWorkByTag(tag(it.id)) }
        wm.cancelAllWorkByTag(TAG_ALL)
        all.filter { it.enabled && it.nextRunAt > 0 }.forEach(::enqueue)
        // Re-trigger any persisted overlapping scheduled runs that survived a process restart.
        if (store.pendingScheduleQueueSnapshot().isNotEmpty()) {
            onAgentIdle()
        }
    }

    fun enqueue(task: ScheduledPrompt) {
        if (!store.canRunSchedule(task.id)) return
        val request = OneTimeWorkRequestBuilder<ScheduledPromptWorker>()
            .setInputData(
                workDataOf(
                    "task_id" to task.id,
                    "task_name" to task.name,
                    "revision" to task.revision,
                    "due" to task.nextRunAt
                )
            )
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay((task.nextRunAt - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
            .addTag(tag(task.id))
            .addTag(TAG_ALL)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(SchedulePolicy.occurrence(task), ExistingWorkPolicy.KEEP, request)
    }

    /** Enqueues an immediate ephemeral run for an existing task without polluting the schedule list or Demo quota. */
    fun enqueueRunNow(task: ScheduledPrompt): String {
        val nonce = java.util.UUID.randomUUID().toString()
        val runId = "${task.id}:now:$nonce"
        val agentBusy = runCatching { isAgentRunningProvider() }.getOrDefault(false)
        val reason = if (agentBusy) SchedulePolicy.REASON_QUEUED_AFTER_ACTIVE_RUN else "queued_waiting_workmanager"
        val queued = store.enqueueReviewedScheduleRun(
            PendingScheduledRun(runId,task.id,task.revision,task.nextRunAt,isRunNow=true),
            ScheduledRun(id=runId,taskId=task.id,status=SchedulePolicy.STATUS_QUEUED,
                blockedReason=reason,resultSessionId=task.sessionId,isRunNow=true))
        if (queued == null) throw ScheduleToolException(ScheduleToolPolicy.conflict(task.revision,
            store.schedules.value.firstOrNull {it.id==task.id}?.revision))
        val request = OneTimeWorkRequestBuilder<ScheduledPromptWorker>()
            .setInputData(
                workDataOf(
                    "task_id" to task.id,
                    "task_name" to task.name,
                    "revision" to task.revision,
                    "due" to task.nextRunAt,
                    "run_now_nonce" to nonce
                )
            )
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
            .addTag(tag(task.id))
            .addTag(TAG_ALL)
            .build()
        runCatching {
            WorkManager.getInstance(context).enqueueUniqueWork(runId, ExistingWorkPolicy.KEEP, request)
        }
        if (!agentBusy) {
            onAgentIdle()
        }
        return runId
    }

    /**
     * Records an overlapping scheduled occurrence into the durable FIFO queue so it runs automatically
     * right after the currently running task finishes instead of being cancelled or dropped.
     */
    fun enqueueDeferredOnBusy(
        task: ScheduledPrompt,
        occurrenceId: String,
        dueAt: Long = task.nextRunAt,
        isRunNow: Boolean = false
    ): Int {
        val pos = store.enqueuePendingScheduleRun(
            PendingScheduledRun(
                occurrenceId = occurrenceId,
                taskId = task.id,
                revision = task.revision,
                dueAt = dueAt,
                isRunNow = isRunNow
            )
        )
        store.upsertRunMeta(
            ScheduledRun(
                id = occurrenceId,
                taskId = task.id,
                status = SchedulePolicy.STATUS_QUEUED,
                blockedReason = SchedulePolicy.REASON_QUEUED_AFTER_ACTIVE_RUN,
                resultSessionId = task.sessionId,
                isRunNow = isRunNow
            )
        )
        store.updateScheduleObservability(
            taskId = task.id,
            expectedRevision = task.revision,
            lastRunId = occurrenceId,
            blockedReason = SchedulePolicy.REASON_QUEUED_AFTER_ACTIVE_RUN,
            lastStatus = SchedulePolicy.STATUS_QUEUED
        )
        return pos
    }

    fun recordDeferredReason(task: ScheduledPrompt, runId: String, reason: String, isRunNow: Boolean) {
        if (reason == SchedulePolicy.REASON_QUEUED_AFTER_ACTIVE_RUN || reason == "agent_busy_waiting_retry") {
            enqueueDeferredOnBusy(task, runId, task.nextRunAt, isRunNow)
            return
        }
        store.upsertRunMeta(
            ScheduledRun(
                id = runId,
                taskId = task.id,
                status = SchedulePolicy.STATUS_QUEUED,
                blockedReason = reason,
                resultSessionId = task.sessionId,
                isRunNow = isRunNow
            )
        )
        store.updateScheduleObservability(
            taskId = task.id,
            expectedRevision = task.revision,
            lastRunId = runId,
            blockedReason = reason,
            lastStatus = SchedulePolicy.STATUS_QUEUED
        )
    }

    /**
     * Non-blocking hook invoked when [com.forgemind.app.agent.AgentEngine] becomes idle.
     * Drains valid queued scheduled occurrences sequentially in strict FIFO order until the queue is
     * empty or the agent becomes busy again.
     */
    fun onAgentIdle() {
        if (store.pendingScheduleQueueSnapshot().isEmpty()) return
        drainScope.launch {
            while (!runCatching { isAgentRunningProvider() }.getOrDefault(false) &&
                store.pendingScheduleQueueSnapshot().isNotEmpty()
            ) {
                val ran = drainNextQueuedIfIdle() ?: break
                // Guard against tight-looping if the runner deferred the same head item back onto the queue.
                if (store.pendingScheduleQueueSnapshot().firstOrNull()?.occurrenceId == ran.occurrenceId) {
                    break
                }
            }
        }
    }

    /**
     * Synchronously drains at most one valid queued scheduled occurrence when the agent is idle.
     * Exposed as `internal suspend` for deterministic JVM unit testing.
     */
    internal suspend fun drainNextQueuedIfIdle(): PendingScheduledRun? {
        if (!draining.compareAndSet(false, true)) return null
        try {
            val snapshot = store.pendingScheduleQueueSnapshot()
            for (item in snapshot) {
                if (runCatching { isAgentRunningProvider() }.getOrDefault(false)) {
                    return null
                }
                val task = store.schedules.value.firstOrNull { it.id == item.taskId }
                if (task == null || task.revision != item.revision) {
                    store.removePendingScheduleRun(item.occurrenceId)
                    continue
                }
                if (!item.isRunNow && (!task.enabled || task.nextRunAt != item.dueAt)) {
                    store.removePendingScheduleRun(item.occurrenceId)
                    continue
                }
                val existingRunStatus = store.runStatus(item.occurrenceId)
                if (existingRunStatus != null && existingRunStatus != SchedulePolicy.STATUS_QUEUED) {
                    store.removePendingScheduleRun(item.occurrenceId)
                    continue
                }
                val runner = executeQueuedRun
                if (runner != null) {
                    try {
                        runner(item)
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Worker handles failure recording cleanly
                    }
                    return item
                } else {
                    // Fallback when no in-process runner is attached: enqueue immediate WorkManager run.
                    val req = OneTimeWorkRequestBuilder<ScheduledPromptWorker>()
                        .setInputData(
                            workDataOf(
                                "task_id" to task.id,
                                "task_name" to task.name,
                                "revision" to task.revision,
                                "due" to item.dueAt,
                                "run_now_nonce" to if (item.isRunNow) item.occurrenceId.substringAfter(":now:", "") else ""
                            )
                        )
                        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                        .addTag(tag(task.id))
                        .addTag(TAG_ALL)
                        .build()
                    runCatching {
                        WorkManager.getInstance(context).enqueueUniqueWork(item.occurrenceId, ExistingWorkPolicy.REPLACE, req)
                    }
                    return item
                }
            }
            return null
        } finally {
            draining.set(false)
        }
    }

    fun disableOrphaned(task: ScheduledPrompt, error: String) {
        val current = store.schedules.value.firstOrNull { it.id == task.id } ?: return
        if (current.revision != task.revision) return
        val next = current.copy(
            enabled = false,
            nextRunAt = 0,
            revision = current.revision + 1,
            lastStatus = SchedulePolicy.STATUS_DISABLED,
            lastError = error,
            lastRunAt = System.currentTimeMillis()
        )
        store.replaceSchedule(next, current.revision)
        WorkManager.getInstance(context).cancelAllWorkByTag(tag(task.id))
    }

    fun markBlockedByEdition(task: ScheduledPrompt, error: String) {
        val current = store.schedules.value.firstOrNull { it.id == task.id } ?: return
        if (current.revision != task.revision) return
        val next = current.copy(
            revision = current.revision + 1,
            lastStatus = SchedulePolicy.STATUS_FAILED,
            lastError = error
        )
        store.replaceSchedule(next, current.revision)
    }

    fun recordRunNowResult(
        task: ScheduledPrompt,
        success: Boolean,
        error: String = "",
        runId: String = "",
        resultSessionId: String = "",
        resultMessageId: String = ""
    ) {
        val current = store.schedules.value.firstOrNull { it.id == task.id } ?: return
        if (current.revision != task.revision) return
        val next = current.copy(
            lastStatus = if (success) SchedulePolicy.STATUS_DONE else SchedulePolicy.STATUS_FAILED,
            lastError = error,
            lastRunAt = System.currentTimeMillis(),
            lastRunId = runId.ifBlank { current.lastRunId },
            blockedReason = "",
            lastResultSessionId = resultSessionId.ifBlank { current.lastResultSessionId },
            lastResultMessageId = resultMessageId.ifBlank { current.lastResultMessageId }
        )
        store.replaceSchedule(next, current.revision)
    }

    fun advance(
        task: ScheduledPrompt,
        success: Boolean,
        error: String = "",
        nowMs: Long = System.currentTimeMillis(),
        runId: String = "",
        resultSessionId: String = "",
        resultMessageId: String = ""
    ) {
        val current = store.schedules.value.firstOrNull { it.id == task.id } ?: return
        if (current.revision != task.revision || !current.enabled) return
        val next = computeAdvancedSchedule(
            current = current,
            success = success,
            error = error,
            nowMs = nowMs,
            runId = runId,
            resultSessionId = resultSessionId,
            resultMessageId = resultMessageId
        )
        if (store.replaceSchedule(next, current.revision) && next.enabled) enqueue(next)
    }

    companion object {
        const val TAG_ALL = "forgemind-schedule-all"
        fun tag(id: String) = "forgemind-schedule-$id"

        internal fun computeAdvancedSchedule(
            current: ScheduledPrompt,
            success: Boolean,
            error: String = "",
            nowMs: Long = System.currentTimeMillis(),
            runId: String = "",
            resultSessionId: String = "",
            resultMessageId: String = ""
        ): ScheduledPrompt {
            val status = if (success) SchedulePolicy.STATUS_DONE else SchedulePolicy.STATUS_FAILED
            return if (current.kind == "daily") {
                val anchorNow = maxOf(nowMs, current.nextRunAt)
                current.copy(
                    revision = current.revision + 1,
                    nextRunAt = SchedulePolicy.next(current, anchorNow),
                    lastStatus = status,
                    lastError = error,
                    lastRunAt = nowMs,
                    lastRunId = runId.ifBlank { current.lastRunId },
                    blockedReason = "",
                    lastResultSessionId = resultSessionId.ifBlank { current.lastResultSessionId },
                    lastResultMessageId = resultMessageId.ifBlank { current.lastResultMessageId }
                )
            } else {
                current.copy(
                    enabled = false,
                    nextRunAt = 0,
                    revision = current.revision + 1,
                    lastStatus = status,
                    lastError = error,
                    lastRunAt = nowMs,
                    lastRunId = runId.ifBlank { current.lastRunId },
                    blockedReason = "",
                    lastResultSessionId = resultSessionId.ifBlank { current.lastResultSessionId },
                    lastResultMessageId = resultMessageId.ifBlank { current.lastResultMessageId }
                )
            }
        }
    }
}
