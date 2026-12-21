package com.forgemind.app.scheduling

import kotlinx.serialization.json.*

data class ScheduleToolProblem(val code: String, val message: String,
    val expectedRevision: Long? = null, val currentRevision: Long? = null)
class ScheduleToolException(val problem: ScheduleToolProblem) : IllegalStateException(problem.message)

/** Validate the agent's reviewed version, never silently replace it with the latest revision. */
object ScheduleToolPolicy {
    private val writes = setOf("create", "update", "pause", "enable", "delete", "run_now")
    fun validate(args: JsonObject, tasks: List<ScheduledPrompt>): ScheduleToolProblem? {
        fun text(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val action = text("action").lowercase().ifBlank { "list" }
        fun invalid(message: String) = ScheduleToolProblem("INVALID_ARGUMENTS", message)
        if (action == "list") return null
        if (action !in writes) return invalid("action must be list/create/update/pause/enable/delete/run_now")
        val old = if (action == "create") null else tasks.firstOrNull { it.id == text("id") }
        if (action == "create") {
            if (args.containsKey("id") || args.containsKey("expected_revision")) return invalid("create does not accept id or expected_revision")
        } else {
            if (text("id").isBlank()) return invalid("id is required for action=$action")
            val expected = (args["expected_revision"] as? JsonPrimitive)?.takeIf {!it.isString}?.longOrNull
                ?: return invalid("expected_revision from schedule_manage(action=list) is required for action=$action")
            if (expected < 1) return invalid("expected_revision must be positive")
            if (old == null) return ScheduleToolProblem("SCHEDULE_NOT_FOUND", "Schedule not found")
            if (old.revision != expected) return conflict(expected, old.revision)
        }
        if (action in setOf("create", "update", "enable")) {
            try {
                val candidate = if (action == "enable") old!!.copy(enabled=true) else proposal("validation", args, old, "validation")
                val clean = SchedulePolicy.normalize(candidate)
                SchedulePolicy.validate(clean)
                if (clean.enabled) SchedulePolicy.next(clean, System.currentTimeMillis())
            } catch (_: IllegalArgumentException) {
                return invalid("Invalid schedule: name 1..120, prompt 1..32000, once/daily kind, valid future date_time and IANA time_zone are required")
            }
        }
        return null
    }
    fun conflict(expected: Long, current: Long?) = ScheduleToolProblem("SCHEDULE_REVISION_CONFLICT",
        "Schedule changed since review. Read schedule_manage(action=list) and request a fresh approval.", expected, current)
    fun proposal(sessionId: String, args: JsonObject, old: ScheduledPrompt?, newId: String = java.util.UUID.randomUUID().toString()): ScheduledPrompt {
        fun text(k:String)=(args[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val base=old ?: ScheduledPrompt(newId,sessionId,"","",dateTime="")
        return base.copy(sessionId=text("session_id").ifBlank {old?.sessionId ?: sessionId},
            name=text("name").ifBlank {base.name}, prompt=text("prompt").ifBlank {base.prompt},
            kind=text("kind").ifBlank {base.kind}, dateTime=text("date_time").ifBlank {base.dateTime},
            timeZone=text("time_zone").ifBlank {base.timeZone})
    }
}
