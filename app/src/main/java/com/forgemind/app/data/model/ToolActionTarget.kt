package com.forgemind.app.data.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference

/** UI-only identity. Never stores command contents, credentials, full URLs or file contents. */
@Serializable
data class ToolActionTarget(val key: String, val kind: String, val label: String)

/** Includes pending attempts, so a timed-out/unclassified child cannot make a mixed script look homogeneous. */
internal class ToolActionTargetTrace {
    private val observations = ConcurrentLinkedQueue<AtomicReference<ToolActionTarget?>>()
    fun register(): (ToolActionTarget?) -> Unit {
        val observation = AtomicReference<ToolActionTarget?>(null)
        observations.add(observation)
        return { observation.set(it) }
    }
    fun result(): ToolActionTarget = ToolActionTargets.common(observations.map { it.get() }) ?: ToolActionTargets.UNGROUPED
}

internal object ToolActionTargets {
    /** Non-null sentinel: actual execution was mixed/unknown; do not guess from the source text. */
    val UNGROUPED = ToolActionTarget("", "", "")
    private val json = Json { ignoreUnknownKeys = true }
    private val read = setOf("file_read", "file_info", "file_inspect_image", "read_file", "read_text_file", "readfile")
    private val edit = setOf("file_write", "file_edit", "file_patch", "file_append", "write_file", "edit_file", "append_file", "writefile")

    fun common(targets: List<ToolActionTarget?>): ToolActionTarget? {
        val first = targets.firstOrNull()?.takeIf { it.key.isNotEmpty() } ?: return null
        return first.takeIf { targets.all { target -> target?.key == first.key } }
    }

    fun forTool(name: String, arguments: String, environment: String = "legacy",
                workspace: String = "", sessionId: String? = null): ToolActionTarget? {
        if (name in setOf("codemode_execute", "skill_manage") || name.startsWith("screen_")) return null
        if (arguments.length > 128_000) return null
        val args = runCatching { json.parseToJsonElement(arguments) as? JsonObject }.getOrNull() ?: return null
        var operation = name
        var values = args
        var namespace = "builtin"
        if (name == "mcp_call_tool") {
            val server = args.text("server", "server_id").ifEmpty { return null }
            operation = args.text("tool_name", "name").ifEmpty { return null }
            values = when (val nested = args["arguments_json"] ?: args["arguments"]) {
                is JsonObject -> nested
                is JsonPrimitive -> runCatching { json.parseToJsonElement(nested.content) as? JsonObject }.getOrNull()
                else -> null
            } ?: return null
            namespace = "mcp:$server"
        } else if (name == "mcp_read_resource") {
            namespace = "mcp:" + args.text("server", "server_id").ifEmpty { return null }
        }
        val normalizedName = operation.lowercase(Locale.ROOT)
        val kind = when {
            normalizedName in read || normalizedName.endsWith("_read_file") -> "read"
            normalizedName in edit || normalizedName.startsWith("editor_") && values.text("path", "file_path").isNotEmpty() -> "edit"
            else -> "action:$operation"
        }
        var target = values.text("path", "file_path", "filePath", "source_path", "uri", "resource_uri", "url", "tab_id", "tabId", "task_id", "job_id", "session_id", "chat_id")
        if (target.isEmpty() && operation in setOf("chat_read_session", "chat_read_instructions")) target = sessionId.orEmpty()
        if (target.isEmpty()) return null
        val extra = values.text("dest_path", "destination_path", "destination")
        val env = args.text("target_env").ifEmpty { environment }
        val server = args.text("server", "server_id")
        // Keep execution environments distinct even when the visible filenames happen to match.
        val qualifiers = listOf("target_env", "environment", "device_id", "computer_id", "server", "server_id",
            "workspace", "project", "repository", "bucket", "root", "connection_id", "profile")
            .map { if (it == "target_env" && namespace == "builtin") "" else values.text(it) }
        val scope = listOf(namespace, env, server, workspace) + qualifiers
        val identity = buildJsonArray {
            (scope + listOf(kind, normalizePath(target), normalizePath(extra))).forEach { add(JsonPrimitive(it)) }
        }.toString()
        val key = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
        return ToolActionTarget(key, kind, displayTarget(target))
    }

    private fun JsonObject.text(vararg keys: String): String {
        for (key in keys) (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { return it }
        return ""
    }

    private fun normalizePath(value: String): String = when {
        Regex("^[A-Za-z]:[\\\\/]").containsMatchIn(value) -> value[0].uppercaseChar() + value.substring(1).replace('\\', '/')
        value.startsWith("\\\\") -> value.replace('\\', '/')
        else -> value // Do not resolve '..', symlinks, case or URI escaping without filesystem evidence.
    }

    private fun displayTarget(target: String): String {
        if (Regex("^[A-Za-z][A-Za-z0-9+.-]*://").containsMatchIn(target)) {
            val uri = runCatching { URI(target) }.getOrNull()
            // In particular, never put URL credentials/query strings into a group heading.
            return (uri?.host?.takeIf { it.isNotBlank() } ?: uri?.scheme ?: "URL").take(96)
        }
        return normalizePath(target).split('/').filter(String::isNotEmpty).takeLast(2).joinToString("/")
            .replace(Regex("\\p{Cc}"), " ").takeLast(96).ifEmpty { "…" }
    }
}
