package com.forgemind.app.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/** The same task API for the shared Termux session, embedded shell, SSH and RUN_COMMAND. */
class CommandTaskService(private val bridge: TermuxBridge) {
    val store = CommandTaskStore(File(bridge.appContext.filesDir, "command-tasks"))
    val controller = CommandTaskController(store, ::inspect, ::stop, ::inspectWithOffsets)

    fun track(
        start: AsyncCommandStart,
        operationId: String? = null,
        commandFingerprint: String? = null
    ): CommandTaskRecord = store.create(
        backend = if (start.pid.startsWith("tmux:")) CommandTaskBackend.SHARED_TERMUX
            else start.backend ?: error("Background task transport was not recorded"),
        pid = start.pid, logFile = start.logFile, workDir = start.workDir,
        statusFile = start.statusFile, processIdentity = start.processIdentity,
        serverId = start.serverId, serverFingerprint = start.serverFingerprint,
        operationId = operationId, commandFingerprint = commandFingerprint
    )

    fun track(
        start: LocalAsyncJob,
        operationId: String? = null,
        commandFingerprint: String? = null
    ): CommandTaskRecord = store.create(
        backend = CommandTaskBackend.EMBEDDED, pid = start.pid.toString(),
        logFile = start.logFile.absolutePath, workDir = start.workDir,
        statusFile = start.statusFile?.absolutePath, processIdentity = start.processIdentity,
        operationId = operationId, commandFingerprint = commandFingerprint
    )

    private suspend fun inspect(task: CommandTaskRecord, lines: Int): CommandTaskSnapshot =
        inspectWithOffsets(task, lines, null, null, null)

    private suspend fun inspectWithOffsets(
        task: CommandTaskRecord,
        lines: Int,
        stdoutOffset: Long?,
        stderrOffset: Long?,
        eventOffset: Int?
    ): CommandTaskSnapshot = withContext(Dispatchers.IO) {
        when (task.backend) {
            CommandTaskBackend.REMOTE_BRIDGE -> {
                val result = bridge.remote.task(
                    task.pid,
                    stdoutOffset = stdoutOffset,
                    stderrOffset = stderrOffset,
                    eventOffset = eventOffset
                )
                val state = runCatching { CommandTaskState.valueOf(result.getString("state").orEmpty()) }.getOrDefault(CommandTaskState.UNKNOWN)
                val stdoutStr = result.getString("stdout").orEmpty()
                val stderrStr = result.getString("stderr").orEmpty()
                val outOff = if (result.containsKey("stdoutOffset")) result.getLong("stdoutOffset") else null
                val errOff = if (result.containsKey("stderrOffset")) result.getLong("stderrOffset") else null
                val lastOut = if (result.containsKey("lastOutputAt")) result.getLong("lastOutputAt") else null
                val execState = result.getString("executionState") ?: state.name
                val transState = result.getString("transportState") ?: "connected"
                val rawEvents = @Suppress("DEPRECATION") result.getParcelableArrayList<android.os.Bundle>("events")
                val parsedEvents = rawEvents?.map { b ->
                    CommandOutputEvent(
                        seq = b.getInt("seq"),
                        stream = b.getString("stream").orEmpty().ifBlank { "stdout" },
                        timeMs = b.getLong("timeMs"),
                        text = b.getString("text").orEmpty()
                    )
                }?.takeIf { it.isNotEmpty() }
                val nextEventOff = if (result.containsKey("eventOffset")) result.getInt("eventOffset") else null
                val rawOrder = result.getString("outputOrder")
                val chronoOut = result.getString("chronologicalOutput")
                val useChrono = rawOrder == "chronological" && chronoOut != null && stdoutOffset == null && stderrOffset == null
                val effectiveOutput = if (useChrono) chronoOut.takeLast(32_768) else (stdoutStr + stderrStr).takeLast(32_768)
                val effectiveOrder = if (useChrono) "chronological" else "stdout_then_stderr"
                val warnings = result.getStringArrayList("offsetWarnings")?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }
                val rawExit = when {
                    result.containsKey("processExitCode") -> result.getInt("processExitCode")
                    result.containsKey("exitCode") -> result.getInt("exitCode")
                    else -> null
                }
                val normalizedExit = if (state == CommandTaskState.CANCELLED && rawExit == 0) null else rawExit
                val termReason = result.getString("terminationReason")
                val termSignal = result.getString("terminationSignal")
                val opOk = if (result.containsKey("operationOk")) result.getBoolean("operationOk") else null
                CommandTaskSnapshot(
                    taskId = task.id,
                    state = state,
                    exitCode = normalizedExit,
                    output = effectiveOutput,
                    detail = result.getString("error"),
                    workDir = task.workDir,
                    backend = task.backend,
                    serverId = task.serverId,
                    outputTruncated = result.getBoolean("outputTruncated"),
                    stdout = stdoutStr,
                    stderr = stderrStr,
                    stdoutOffset = outOff,
                    stderrOffset = errOff,
                    lastOutputAtMs = lastOut,
                    executionState = execState,
                    transportState = transState,
                    outputOrder = effectiveOrder,
                    events = parsedEvents,
                    eventOffset = nextEventOff,
                    offsetWarnings = warnings,
                    cancelled = state == CommandTaskState.CANCELLED,
                    terminationReason = termReason,
                    terminationSignal = termSignal,
                    processExitCode = normalizedExit,
                    operationOk = opOk
                )
            }
            CommandTaskBackend.EMBEDDED -> CommandTaskProcess.localSnapshot(task, lines, sinceOffset = stdoutOffset)
            CommandTaskBackend.SHARED_TERMUX -> {
                val raw = bridge.checkCommandStatus(task.pid, task.logFile, lines)
                val header = raw.lineSequence().firstOrNull().orEmpty()
                val state = when (header) {
                    "__RUNNING__" -> CommandTaskState.RUNNING
                    "__FINISHED__" -> if (task.cancelled) CommandTaskState.CANCELLED else CommandTaskState.COMPLETED
                    "__LOST__" -> if (task.cancelled) CommandTaskState.CANCELLED else CommandTaskState.LOST
                    else -> CommandTaskState.UNKNOWN
                }
                // Only the executor's appended final status is authoritative, not a line in stdout.
                val exit = if (header == "__FINISHED__") raw.lineSequence().lastOrNull()
                    ?.removePrefix("__FORGEMIND_EXIT__:")?.toIntOrNull() else null
                CommandTaskSnapshot(task.id, state, exit,
                    if (state == CommandTaskState.UNKNOWN) "" else CommandTaskProcess.stripInternalExitMarkers(raw.substringAfter('\n', "")).takeLast(32_768),
                    if (state == CommandTaskState.UNKNOWN) raw.take(1000) else null,
                    task.workDir, task.backend, task.serverId)
            }
            CommandTaskBackend.SSH, CommandTaskBackend.TERMUX_SERVICE -> {
                val result = bridge.runTrackedTaskControl(task, CommandTaskProcess.probeScript(task, lines))
                check(result.error == null && !result.timedOut && result.exitCode == 0) {
                    result.error ?: result.stderr.ifBlank { "Task status query did not complete" }
                }
                val marker = "__FORGEMIND_TASK_STATE__:"
                val output = result.stdout.lineSequence().toList()
                val index = output.indexOfFirst { it.startsWith(marker) }
                check(index >= 0) { "Task status reply is missing its metadata" }
                val fields = output[index].removePrefix(marker).split(':', limit = 2)
                var state = CommandTaskState.valueOf(fields[0])
                if (task.cancelled && state in setOf(CommandTaskState.COMPLETED, CommandTaskState.LOST)) state = CommandTaskState.CANCELLED
                CommandTaskSnapshot(task.id, state, fields.getOrNull(1)?.toIntOrNull(),
                    output.drop(index + 1).joinToString("\n").takeLast(32_768),
                    when (state) {
                        CommandTaskState.LOST -> "Original process disappeared without a recorded exit code"
                        CommandTaskState.UNKNOWN -> "Process identity is unavailable; cancellation is disabled"
                        else -> null
                    }, task.workDir, task.backend, task.serverId)
            }
        }
    }

    private suspend fun stop(task: CommandTaskRecord): CommandTaskStopResult = withContext(Dispatchers.IO) {
        if (task.backend == CommandTaskBackend.REMOTE_BRIDGE) {
            val result = bridge.remote.task(task.pid, "cancel")
            return@withContext if (result.getString("state") == "COMPLETED") CommandTaskStopResult.ALREADY_FINISHED else {
                check(result.getString("state") == "CANCELLED") { "Bridge task cancellation is not confirmed" }
                CommandTaskStopResult.STOPPED
            }
        }
        if (task.backend == CommandTaskBackend.SHARED_TERMUX) {
            val result = bridge.killCommand(task.pid)
            check(result.error == null && result.exitCode == 0) { result.error ?: result.stderr }
            return@withContext if (result.stdout == "Already finished") CommandTaskStopResult.ALREADY_FINISHED else CommandTaskStopResult.STOPPED
        }
        val script = CommandTaskProcess.stopScript(task)
        val result = if (task.backend == CommandTaskBackend.EMBEDDED) {
            val capture = File.createTempFile("task-stop-", ".log", bridge.appContext.cacheDir)
            var process: Process? = null
            try {
                process = ProcessBuilder("/system/bin/sh", "-c", script).redirectErrorStream(true).redirectOutput(capture).start()
                check(process.waitFor(8, TimeUnit.SECONDS)) { "Task stop helper timed out; inspect status before retrying" }
                CommandExecResult(capture.readText(), "", process.exitValue())
            } finally {
                process?.takeIf { it.isAlive }?.destroyForcibly()
                capture.delete()
            }
        } else bridge.runTrackedTaskControl(task, script)
        if (result.exitCode == 4) {
            val current = inspect(task, 1)
            if (current.finished) return@withContext CommandTaskStopResult.ALREADY_FINISHED
        }
        check(result.error == null && !result.timedOut && result.exitCode == 0) {
            result.error ?: result.stderr.ifBlank { result.stdout.ifBlank { "Task cancellation could not be confirmed" } }
        }
        CommandTaskStopResult.STOPPED
    }
}
