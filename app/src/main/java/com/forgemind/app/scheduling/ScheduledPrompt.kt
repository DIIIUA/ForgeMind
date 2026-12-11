package com.forgemind.app.scheduling

import kotlinx.serialization.Serializable
import java.time.*

@Serializable
data class ScheduledPrompt(val id: String, val sessionId: String, val name: String, val prompt: String,
    val kind: String = "once", val dateTime: String, val timeZone: String = ZoneId.systemDefault().id,
    val enabled: Boolean = true, val revision: Long = 1, val nextRunAt: Long = 0,
    val lastStatus: String = "Ожидает", val lastError: String = "", val lastRunAt: Long = 0,
    val lastRunId: String = "", val blockedReason: String = "",
    val lastResultSessionId: String = "", val lastResultMessageId: String = "")

@Serializable
data class ScheduledRun(val id: String, val taskId: String, val status: String = "STARTED",
    val createdAt: Long = System.currentTimeMillis(), val finishedAt: Long = 0,
    val error: String = "", val blockedReason: String = "",
    val resultSessionId: String = "", val resultMessageId: String = "",
    val isRunNow: Boolean = false)

@Serializable
data class PendingScheduledRun(
    val occurrenceId: String,
    val taskId: String,
    val revision: Long,
    val dueAt: Long,
    val isRunNow: Boolean = false,
    val queuedAt: Long = System.currentTimeMillis()
)

object SchedulePolicy {
    const val STATUS_WAITING = "WAITING"
    const val STATUS_QUEUED = "QUEUED"
    const val STATUS_DISABLED = "DISABLED"
    const val STATUS_RUNNING = "RUNNING"
    const val STATUS_DONE = "DONE"
    const val STATUS_FAILED = "FAILED"
    const val STATUS_NEEDS_REVIEW = "NEEDS_REVIEW"
    const val STATUS_INTERRUPTED = "INTERRUPTED"

    const val REASON_QUEUED_AFTER_ACTIVE_RUN = "queued_after_active_run"

    fun computeBlockedReason(
        task: ScheduledPrompt,
        agentRunning: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        queuePosition: Int = 0
    ): String {
        if (queuePosition > 0) return REASON_QUEUED_AFTER_ACTIVE_RUN
        if (task.blockedReason.isNotBlank()) return task.blockedReason
        return when (task.lastStatus) {
            STATUS_DISABLED -> "schedule_disabled"
            STATUS_QUEUED -> if (agentRunning) REASON_QUEUED_AFTER_ACTIVE_RUN else "queued_waiting_workmanager"
            STATUS_RUNNING -> ""
            STATUS_DONE, STATUS_FAILED, STATUS_NEEDS_REVIEW, STATUS_INTERRUPTED -> ""
            else -> when {
                !task.enabled -> "schedule_disabled"
                task.nextRunAt > nowMs -> "awaiting_scheduled_time"
                agentRunning -> REASON_QUEUED_AFTER_ACTIVE_RUN
                else -> "waiting_workmanager_or_network_constraint"
            }
        }
    }

    private val SINGLE_HOUR_TIME = Regex("^([0-9]):([0-5][0-9])(:[0-5][0-9])?$")

    fun normalizeDailyTime(raw: String): String {
        val t = raw.trim()
        val m = SINGLE_HOUR_TIME.matchEntire(t) ?: return t
        return "0${m.groupValues[1]}:${m.groupValues[2]}${m.groupValues[3]}"
    }

    fun normalize(task: ScheduledPrompt): ScheduledPrompt {
        val cleanKind = task.kind.trim().lowercase()
        val rawDateTime = task.dateTime.trim()
        val cleanDateTime = if (cleanKind == "daily") normalizeDailyTime(rawDateTime) else rawDateTime
        return task.copy(
            id = task.id.trim(),
            sessionId = task.sessionId.trim(),
            name = task.name.trim(),
            prompt = task.prompt.trim(),
            kind = cleanKind,
            dateTime = cleanDateTime,
            timeZone = task.timeZone.trim().ifBlank { ZoneId.systemDefault().id }
        )
    }

    fun validate(task: ScheduledPrompt) {
        val clean = normalize(task)
        require(clean.id.isNotBlank() && clean.id.length <= 200) { "Invalid schedule id" }
        require(clean.name.isNotBlank() && clean.name.length <= 120) { "Имя задачи: 1–120 символов" }
        require(clean.prompt.isNotBlank() && clean.prompt.length <= 32000) { "Текст задачи: 1–32000 символов" }
        require(clean.sessionId.isNotBlank() && clean.kind in setOf("once", "daily")) { "Invalid schedule kind or session" }
        runCatching { ZoneId.of(clean.timeZone) }.getOrElse {
            throw IllegalArgumentException("INVALID_TIME_ZONE:${clean.timeZone}", it)
        }
        if (clean.kind == "daily") {
            runCatching { LocalTime.parse(clean.dateTime) }.getOrElse {
                throw IllegalArgumentException("INVALID_TIME_DAILY:${clean.dateTime}", it)
            }
        } else {
            runCatching { OffsetDateTime.parse(clean.dateTime) }.recoverCatching {
                LocalDateTime.parse(clean.dateTime)
                null
            }.getOrElse {
                throw IllegalArgumentException("INVALID_TIME_ONCE:${clean.dateTime}", it)
            }
        }
    }

    fun next(task: ScheduledPrompt, now: Long): Long {
        val clean = normalize(task)
        validate(clean)
        val zone = ZoneId.of(clean.timeZone)
        val instant = Instant.ofEpochMilli(now)
        val next = if (clean.kind == "daily") {
            val time = LocalTime.parse(clean.dateTime)
            val today = instant.atZone(zone).toLocalDate()
            val candidate = today.atTime(time).atZone(zone).toInstant()
            if (candidate.isAfter(instant)) candidate else today.plusDays(1).atTime(time).atZone(zone).toInstant()
        } else {
            runCatching { OffsetDateTime.parse(clean.dateTime).toInstant() }
                .getOrElse { LocalDateTime.parse(clean.dateTime).atZone(zone).toInstant() }
        }
        require(next.isAfter(instant)) { "PAST_SCHEDULE_TIME" }
        return next.toEpochMilli()
    }

    fun occurrence(task: ScheduledPrompt): String = "${task.id}:${task.revision}:${task.nextRunAt}"
}
