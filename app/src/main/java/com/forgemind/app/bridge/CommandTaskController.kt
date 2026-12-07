package com.forgemind.app.bridge

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

@Serializable
enum class CommandTaskState { RUNNING, COMPLETED, CANCELLED, LOST, UNKNOWN }

@Serializable
data class CommandOutputEvent(
    val seq: Int,
    val stream: String,
    @SerialName("time_ms") val timeMs: Long,
    val text: String
)

@Serializable
data class CommandTaskSnapshot(
    @SerialName("task_id") val taskId: String,
    val state: CommandTaskState,
    @SerialName("exit_code") val exitCode: Int? = null,
    val output: String = "",
    val detail: String? = null,
    @SerialName("workdir") val workDir: String = "",
    val backend: CommandTaskBackend,
    @SerialName("server_id") val serverId: String? = null,
    @SerialName("output_truncated") val outputTruncated: Boolean = false,
    val stdout: String? = null,
    val stderr: String? = null,
    @SerialName("stdout_offset") val stdoutOffset: Long? = null,
    @SerialName("stderr_offset") val stderrOffset: Long? = null,
    @SerialName("last_output_at_ms") val lastOutputAtMs: Long? = null,
    @SerialName("execution_state") val executionState: String? = null,
    @SerialName("transport_state") val transportState: String? = null,
    @SerialName("output_order") val outputOrder: String = "stdout_then_stderr",
    val events: List<CommandOutputEvent>? = null,
    @SerialName("event_offset") val eventOffset: Int? = null,
    @SerialName("offset_warnings") val offsetWarnings: List<String>? = null,
    val cancelled: Boolean = false,
    @SerialName("termination_reason") val terminationReason: String? = null,
    @SerialName("termination_signal") val terminationSignal: String? = null,
    @SerialName("process_exit_code") val processExitCode: Int? = null,
    @SerialName("operation_ok") val operationOk: Boolean? = null,
    @SerialName("operation_id") val operationId: String? = null
) {
    val finished: Boolean get() = state in setOf(CommandTaskState.COMPLETED, CommandTaskState.CANCELLED, CommandTaskState.LOST)
}

@Serializable
data class CommandTaskWaitResult(
    val tasks: List<CommandTaskSnapshot>,
    @SerialName("timed_out") val timedOut: Boolean,
    @SerialName("all_finished") val allFinished: Boolean,
    val reason: String
)

enum class CommandTaskStopResult { STOPPED, ALREADY_FINISHED }

/** Waits and reads never cancel commands. The stop adapter must recheck process ownership itself. */
class CommandTaskController(
    val store: CommandTaskStore,
    private val inspect: suspend (CommandTaskRecord, Int) -> CommandTaskSnapshot,
    private val stop: suspend (CommandTaskRecord) -> CommandTaskStopResult,
    private val inspectIncremental: (suspend (CommandTaskRecord, Int, Long?, Long?, Int?) -> CommandTaskSnapshot)? = null
) {
    suspend fun status(
        id: String,
        lines: Int = 60,
        stdoutOffset: Long? = null,
        stderrOffset: Long? = null,
        eventOffset: Int? = null
    ): CommandTaskSnapshot = probe(store.get(id), lines, stdoutOffset, stderrOffset, eventOffset)

    suspend fun cancel(id: String, lines: Int = 60): CommandTaskSnapshot {
        val task = store.get(id)
        val before = probe(task, lines)
        if (before.finished) return before.copy(operationOk = true)
        check(before.state == CommandTaskState.RUNNING) { "Cannot verify this task's process; cancellation was not attempted. ${before.detail.orEmpty()}" }
        if (stop(task) == CommandTaskStopResult.STOPPED) store.markCancelled(id)
        return probe(store.get(id), lines).copy(operationOk = true)
    }

    suspend fun waitFor(ids: List<String>, timeoutMillis: Long, any: Boolean = false, lines: Int = 30): CommandTaskWaitResult {
        require(ids.isNotEmpty() && ids.size <= 8) { "Provide 1 to 8 task_ids" }
        val records = ids.distinct().map(store::get) // Validate every ID before inspecting anything.
        val budget = timeoutMillis.coerceIn(0, 30_000)
        val started = System.nanoTime()
        var latest = records.map { unknown(it, "Status has not been read within the wait budget") }
        fun result(timedOut: Boolean, reason: String) =
            CommandTaskWaitResult(latest, timedOut, latest.all { it.finished }, reason)
        while (true) {
            val remaining = budget - (System.nanoTime() - started) / 1_000_000
            if (budget > 0 && remaining <= 0) return result(true, "timeout")
            // timeout=0 means one status poll, with no extra waiting for command completion.
            val snapshots = withTimeoutOrNull(if (budget == 0L) 10_000 else remaining) {
                coroutineScope { records.map { task -> async { probe(task, lines) } }.awaitAll() }
            } ?: return result(true, "timeout")
            latest = snapshots
            if (if (any) latest.any { it.finished } else latest.all { it.finished }) return result(false, "finished")
            if (latest.any { it.state == CommandTaskState.UNKNOWN }) return result(false, "unavailable")
            if (budget == 0L) return result(false, "snapshot")
            delay(minOf(200L, (budget - (System.nanoTime() - started) / 1_000_000).coerceAtLeast(1)))
        }
    }

    private suspend fun probe(
        task: CommandTaskRecord,
        lines: Int,
        stdoutOffset: Long? = null,
        stderrOffset: Long? = null,
        eventOffset: Int? = null
    ): CommandTaskSnapshot = try {
        val incremental = stdoutOffset != null || stderrOffset != null || eventOffset != null
        val raw = if (incremental && inspectIncremental != null) {
            inspectIncremental.invoke(task, lines.coerceIn(1, 100), stdoutOffset, stderrOffset, eventOffset)
        } else {
            inspect(task, lines.coerceIn(1, 100))
        }
        val boundedOut = if (incremental) raw.output.take(8000) else raw.output.takeLast(8000)
        val isCancelled = raw.state == CommandTaskState.CANCELLED
        // Never report exit code 0 on a cancelled task (0 may reflect signal dispatch or a wrapper).
        val rawEffectiveExit = raw.processExitCode ?: raw.exitCode
        val normalizedExit = if (isCancelled && rawEffectiveExit == 0) null else rawEffectiveExit
        val termReason = raw.terminationReason ?: when (raw.state) {
            CommandTaskState.CANCELLED -> "owner_cancel"
            CommandTaskState.COMPLETED -> "normal_exit"
            CommandTaskState.RUNNING -> "running"
            CommandTaskState.LOST -> "lost"
            CommandTaskState.UNKNOWN -> "unknown"
        }
        raw.copy(
            exitCode = normalizedExit,
            processExitCode = normalizedExit,
            output = boundedOut,
            outputTruncated = raw.outputTruncated || raw.output.length > 8000,
            executionState = raw.executionState ?: raw.state.name,
            transportState = raw.transportState ?: if (raw.state == CommandTaskState.UNKNOWN) "unavailable" else "connected",
            cancelled = isCancelled,
            terminationReason = termReason,
            terminationSignal = raw.terminationSignal,
            operationId = raw.operationId ?: task.operationId
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        unknown(task, failure.message ?: "Task status unavailable")
    }

    private fun unknown(task: CommandTaskRecord, detail: String) = CommandTaskSnapshot(
        task.id, CommandTaskState.UNKNOWN, detail = detail, workDir = task.workDir,
        backend = task.backend, serverId = task.serverId,
        executionState = CommandTaskState.UNKNOWN.name, transportState = "unavailable"
    )
}
