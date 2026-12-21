package com.forgemind.app.agent

import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.ContinuationInterceptor

@Serializable
data class TrackedToolCall(
    val callId: String, val toolName: String, val sessionId: String, val messageId: String,
    val startedAt: Long, val state: String = "RUNNING", val finishedAt: Long? = null,
    val background: Boolean = false, val cancelRequested: Boolean = false,
    val operationId: String? = null, val fingerprint: String? = null,
    val resultAvailable: Boolean = false
)

/** Each tool gets a separate cancellable child. Detached MCP calls retain their full result on disk. */
class ToolCallRegistry(private val directory: File? = null) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val calls = ConcurrentHashMap<String, TrackedToolCall>()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val results = ConcurrentHashMap<String, ToolRunOutput>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val controlNames = setOf("kill_command", "check_command_status", "list_command_tasks", "wait_command_tasks", "codemode_search")
    private fun file(id: String, result: Boolean = false): File? {
        require(id.matches(Regex("call_[a-f0-9-]{36}"))) { "Invalid call_id" }
        return directory?.let { File(it, id + if (result) ".result.json" else ".json") }
    }
    private fun write(file: File, text: String) {
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs()) { "Tool call storage unavailable; nothing was launched" }
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.outputStream().use { stream -> stream.write(text.toByteArray(Charsets.UTF_8)); stream.fd.sync() }
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
    @Synchronized private fun save(call: TrackedToolCall) {
        if (call.background) file(call.callId)?.let { write(it, json.encodeToString(call)) }
        calls[call.callId] = call
    }
    @Synchronized private fun finish(id: String, output: ToolRunOutput?, cancelled: Boolean = false) {
        val old = calls[id] ?: return
        if (output != null && old.background) {
            val destination = file(id, result = true)
            if (destination != null) write(destination, json.encodeToString(output))
            else results[id] = output
        }
        save(old.copy(state = if (cancelled) "CANCELLED" else if (output?.isError == true) "FAILED" else "COMPLETED",
            finishedAt = System.currentTimeMillis(), resultAvailable = old.background && output != null))
        calls.values.filter { !it.background && it.finishedAt != null }.sortedByDescending { it.finishedAt }.drop(200).forEach {
            calls.remove(it.callId); results.remove(it.callId)
        }
    }
    @Synchronized private fun loaded(id: String): TrackedToolCall? {
        calls[id]?.let { return it }
        val p = file(id) ?: return null
        if (!p.isFile) return null
        val saved = json.decodeFromString<TrackedToolCall>(p.readText())
        val value = if (saved.state in setOf("RUNNING", "CANCEL_REQUESTED")) {
            // The process may have died after the durable result write, before metadata was updated.
            val resultFile = file(id, result = true)?.takeIf { it.isFile }
            if (resultFile != null) {
                val output = json.decodeFromString<ToolRunOutput>(resultFile.readText())
                saved.copy(state = if (output.isError) "FAILED" else "COMPLETED", resultAvailable = true,
                    finishedAt = saved.finishedAt ?: resultFile.lastModified())
            } else saved.copy(state = "LOST")
        } else saved
        calls[id] = value
        return value
    }
    @Synchronized private fun finishCancelledIfRunning(id: String) {
        if (calls[id]?.state in setOf("RUNNING", "CANCEL_REQUESTED")) finish(id, null, cancelled = true)
        jobs.remove(id)
    }
    private fun owned(id: String, sessionId: String): TrackedToolCall? = loaded(id)?.takeIf { it.sessionId == sessionId }
    fun snapshot(id: String, sessionId: String): JsonObject? = owned(id, sessionId)?.let(::metadata)

    suspend fun track(tool: String, session: String, message: String, block: suspend () -> ToolRunOutput): ToolRunOutput {
        if (tool in controlNames) return block()
        return coroutineScope {
            val id = "call_${UUID.randomUUID()}"
            save(TrackedToolCall(id, tool, session, message, System.currentTimeMillis()))
            val child = async(start = CoroutineStart.LAZY) {
                try { block().also { finish(id, it) } }
                catch (cancelled: CancellationException) { finish(id, null, cancelled = true); throw cancelled }
                catch (error: Throwable) { finish(id, ToolRunOutput(error.message ?: "Tool call failed", true)); throw error }
            }
            jobs[id] = child
            child.invokeOnCompletion { error -> if (error is CancellationException) finishCancelledIfRunning(id) }
            child.start()
            try { child.await() }
            catch (cancelled: CancellationException) {
                if (!currentCoroutineContext().isActive || calls[id]?.cancelRequested != true) throw cancelled
                ToolRunOutput("Tool call cancelled by request. Do not repeat it automatically; a remote operation may already have started.",
                    isError = true, errorCode = "TOOL_CALL_CANCELLED", retryable = false,
                    structuredData = buildJsonObject { put("call_id", id); put("state", "CANCELLED"); put("cancelled", true) })
            } finally { jobs.remove(id) }
        }
    }

    suspend fun startBackground(tool: String, session: String, message: String, operationId: String?, fingerprint: String,
        block: suspend () -> ToolRunOutput): ToolRunOutput {
        val context = currentCoroutineContext().minusKey(Job).minusKey(ContinuationInterceptor)
        val call = synchronized(this) {
            if (!operationId.isNullOrBlank()) {
                loadSavedMetadata()
                calls.values.firstOrNull { it.background && it.sessionId == session && it.operationId == operationId }?.let {
                    require(it.fingerprint == fingerprint) { "OPERATION_ID_CONFLICT: arguments differ; nothing was launched" }
                    return summary(it, reused = true)
                }
            }
            val value = TrackedToolCall("call_${UUID.randomUUID()}", tool, session, message, System.currentTimeMillis(),
                background = true, operationId = operationId, fingerprint = fingerprint)
            // Save the identity BEFORE dispatch; an unwritable journal must not produce an untracked paid request.
            save(value)
            val job = scope.launch(context, start = CoroutineStart.LAZY) {
                try { finish(value.callId, block()) }
                catch (cancelled: CancellationException) { finish(value.callId, null, cancelled = true) }
                catch (error: Throwable) { finish(value.callId, ToolRunOutput(error.message ?: "Background tool failed", true)) }
                finally { jobs.remove(value.callId) }
            }
            jobs[value.callId] = job
            job.invokeOnCompletion { error -> if (error is CancellationException) finishCancelledIfRunning(value.callId) }
            job.start()
            value
        }
        return summary(call, reused = false)
    }

    @Synchronized private fun loadSavedMetadata() {
        directory?.listFiles { p -> p.name.startsWith("call_") && p.name.endsWith(".json") && !p.name.endsWith(".result.json") }
            ?.forEach { p -> loaded(p.name.removeSuffix(".json")) }
    }
    fun list(session: String, limit: Int = 20, offset: Int = 0): List<TrackedToolCall> {
        loadSavedMetadata()
        return calls.values.filter { it.sessionId == session }.sortedByDescending { it.startedAt }.drop(offset).take(limit)
    }
    @Synchronized fun cancel(id: String, session: String): ToolRunOutput {
        val old = owned(id, session) ?: return missing()
        if (old.state !in setOf("RUNNING", "CANCEL_REQUESTED")) return summary(old)
        val job = jobs[id] ?: return summary(old.copy(state = "LOST"))
        val next = old.copy(state = "CANCEL_REQUESTED", cancelRequested = true)
        save(next)
        // Never join here: a Code Mode child may be cancelling its own enclosing script.
        job.cancel(CancellationException("Model requested cancellation of $id"))
        return summary(next)
    }
    @Synchronized fun cancelForSession(session: String?, exceptMessagePrefix: String? = null) {
        calls.values.filter { (session == null || it.sessionId == session) &&
            (exceptMessagePrefix==null || !it.messageId.startsWith(exceptMessagePrefix)) }.forEach { c ->
            jobs[c.callId]?.takeIf { it.isActive && c.state in setOf("RUNNING", "CANCEL_REQUESTED") }
                ?.let { save(c.copy(state = "CANCEL_REQUESTED", cancelRequested = true)); it.cancel() }
        }
    }
    fun status(id: String, session: String): ToolRunOutput {
        val call = owned(id, session) ?: return missing()
        if (!call.resultAvailable) return summary(call)
        val output = results[id] ?: file(id, result = true)?.takeIf { it.isFile }?.let { json.decodeFromString<ToolRunOutput>(it.readText()) }
            ?: return ToolRunOutput("Result is unavailable; do not repeat a possibly completed remote action automatically.", true, errorCode = "CALL_RESULT_UNAVAILABLE", retryable = false)
        val data = buildJsonObject { metadata(call).forEach { (k,v) -> put(k,v) }; put("result", json.encodeToJsonElement(output)) }
        return output.copy(text = data.toString(), structuredData = data, retryable = false)
    }
    fun metadata(call: TrackedToolCall): JsonObject = buildJsonObject {
        json.encodeToJsonElement(call).jsonObject.filterKeys { it != "fingerprint" }.forEach { (k,v) -> put(k,v) }
        put("call_id", call.callId); put("task_id", call.callId); put("tool_name", call.toolName)
    }
    private fun summary(call: TrackedToolCall, reused: Boolean = false): ToolRunOutput {
        val data = buildJsonObject {
            metadata(call).forEach { (k,v) -> put(k,v) }
            put("call_id", call.callId); put("task_id", call.callId); put("operation_ok", call.state != "LOST")
            put("reused", reused)
            put("next", "check_command_status(call_id=...) or kill_command(call_id=...). Cancellation stops local work/waiting; remote cancellation depends on server support.")
        }
        return ToolRunOutput(data.toString(), isError = call.state == "LOST", structuredData = data,
            errorCode = if (call.state == "LOST") "CALL_PROCESS_RESTARTED" else null, retryable = false)
    }
    private fun missing() = ToolRunOutput("Call not found in this chat. Do not repeat a possibly completed remote action automatically.", true,
        errorCode = "CALL_NOT_FOUND", retryable = false)
}
