package com.forgemind.app.scheduling

import android.content.Context
import androidx.work.*
import com.forgemind.app.data.prefs.ConversationFeatureStore
import java.util.concurrent.TimeUnit

class ScheduleService(private val context: Context, private val store: ConversationFeatureStore,
    private val db: com.forgemind.app.data.db.ForgeMindDatabase) {
    suspend fun manage(sessionId: String, args: kotlinx.serialization.json.JsonObject): String {
        fun text(key: String) = (args[key] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
        val action = text("action").lowercase().ifBlank { "list" }
        if (action == "list") return kotlinx.serialization.json.Json.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(ScheduledPrompt.serializer()), store.schedules.value
        )
        val old = store.schedules.value.firstOrNull { it.id == text("id") }
        if (action != "create") require(old != null) { "Расписание не найдено" }
        when (action) {
            "delete" -> delete(old!!.id)
            "pause" -> save(old!!.copy(enabled = false))
            "enable" -> {
                require(db.sessionDao().getById(old!!.sessionId) != null) { "Укажите существующий чат" }
                save(old.copy(enabled = true))
            }
            "run_now" -> {
                require(db.sessionDao().getById(old!!.sessionId) != null) { "Укажите существующий чат" }
                enqueueRunNow(old)
            }
            "create", "update" -> {
                val target = text("session_id").ifBlank { old?.sessionId ?: sessionId }
                require(db.sessionDao().getById(target) != null) { "Укажите существующий чат" }
                val keepEnabled = if (action == "update") (old?.enabled ?: true) else true
                save(
                    ScheduledPrompt(
                        id = old?.id ?: java.util.UUID.randomUUID().toString(),
                        sessionId = target,
                        name = text("name").ifBlank { old?.name.orEmpty() },
                        prompt = text("prompt").ifBlank { old?.prompt.orEmpty() },
                        kind = text("kind").ifBlank { old?.kind ?: "once" },
                        dateTime = text("date_time").ifBlank { old?.dateTime.orEmpty() },
                        timeZone = text("time_zone").ifBlank { old?.timeZone ?: java.time.ZoneId.systemDefault().id },
                        enabled = keepEnabled,
                        revision = old?.revision ?: 1
                    )
                )
            }
            else -> error("action: list/create/update/pause/enable/delete/run_now")
        }
        return "Расписание изменено: $action. Android может отложить запуск из-за сети или энергосбережения."
    }

    fun save(task: ScheduledPrompt) {
        val clean = SchedulePolicy.normalize(task)
        SchedulePolicy.validate(clean)
        val current = store.schedules.value.firstOrNull { it.id == clean.id }
        check(current == null || current.revision == clean.revision) { "Расписание изменилось. Откройте его заново." }
        val next = clean.copy(
            revision = (current?.revision ?: 0) + 1,
            nextRunAt = if (clean.enabled) SchedulePolicy.next(clean, System.currentTimeMillis()) else 0,
            lastStatus = if (clean.enabled) SchedulePolicy.STATUS_WAITING else SchedulePolicy.STATUS_DISABLED,
            lastError = ""
        )
        val saved = if (current == null) { store.saveSchedule(next); true } else store.replaceSchedule(next, current.revision)
        check(saved) { "Расписание изменилось" }
        WorkManager.getInstance(context).cancelAllWorkByTag(tag(clean.id))
        if (next.enabled) enqueue(next)
    }

    fun delete(id: String) {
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
    fun enqueueRunNow(task: ScheduledPrompt) {
        val nonce = java.util.UUID.randomUUID().toString()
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
        WorkManager.getInstance(context).enqueueUniqueWork("${task.id}:now:$nonce", ExistingWorkPolicy.KEEP, request)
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

    fun recordRunNowResult(task: ScheduledPrompt, success: Boolean, error: String = "") {
        val current = store.schedules.value.firstOrNull { it.id == task.id } ?: return
        if (current.revision != task.revision) return
        val next = current.copy(
            lastStatus = if (success) SchedulePolicy.STATUS_DONE else SchedulePolicy.STATUS_FAILED,
            lastError = error,
            lastRunAt = System.currentTimeMillis()
        )
        store.replaceSchedule(next, current.revision)
    }

    fun advance(task: ScheduledPrompt, success: Boolean, error: String = "", nowMs: Long = System.currentTimeMillis()) {
        val current = store.schedules.value.firstOrNull { it.id == task.id } ?: return
        if (current.revision != task.revision || !current.enabled) return
        val next = computeAdvancedSchedule(current, success, error, nowMs)
        if (store.replaceSchedule(next, current.revision) && next.enabled) enqueue(next)
    }

    companion object {
        const val TAG_ALL = "forgemind-schedule-all"
        fun tag(id: String) = "forgemind-schedule-$id"

        internal fun computeAdvancedSchedule(
            current: ScheduledPrompt,
            success: Boolean,
            error: String = "",
            nowMs: Long = System.currentTimeMillis()
        ): ScheduledPrompt {
            val status = if (success) SchedulePolicy.STATUS_DONE else SchedulePolicy.STATUS_FAILED
            return if (current.kind == "daily") {
                val anchorNow = maxOf(nowMs, current.nextRunAt)
                current.copy(
                    revision = current.revision + 1,
                    nextRunAt = SchedulePolicy.next(current, anchorNow),
                    lastStatus = status,
                    lastError = error,
                    lastRunAt = nowMs
                )
            } else {
                current.copy(
                    enabled = false,
                    nextRunAt = 0,
                    revision = current.revision + 1,
                    lastStatus = status,
                    lastError = error,
                    lastRunAt = nowMs
                )
            }
        }
    }
}
