package com.forgemind.app.agent.codemode

import com.forgemind.app.data.credentials.CredentialPrivacy
import com.forgemind.app.llm.LlmHttpFactory
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class CodeModeAuditEvent(
    val id: String,
    @SerialName("session_id") val sessionId: String,
    @SerialName("parent_execution_id") val parentExecutionId: String,
    @SerialName("call_index") val callIndex: Int,
    @SerialName("tool_name") val toolName: String,
    val category: String,
    val ok: Boolean,
    @SerialName("is_error") val isError: Boolean,
    @SerialName("error_code") val errorCode: String? = null,
    @SerialName("duration_ms") val durationMs: Long = 0L,
    @SerialName("created_at") val createdAt: Long = System.currentTimeMillis(),
    @SerialName("snapshot_id") val snapshotId: String? = null,
    val preview: String = ""
)

/**
 * Lightweight per-session JSONL store for inner tool calls executed inside `codemode_execute`.
 * Keeps Room schema untouched (v17) while allowing `session_audit_log(category=files|browser|...)`
 * to index and filter the actual inner tools invoked by Code Mode scripts.
 */
class CodeModeAuditStore(private val directory: File) {

    fun append(event: CodeModeAuditEvent) {
        if (event.sessionId.isBlank()) return
        val file = sessionFile(event.sessionId)
        val lock = lockFor(file)
        synchronized(lock) {
            runCatching {
                directory.mkdirs()
                val line = LlmHttpFactory.json.encodeToString(event) + "\n"
                file.appendText(line, Charsets.UTF_8)
                compactIfNeeded(file)
            }
        }
    }

    fun query(
        sessionId: String,
        category: String = "all",
        onlyErrors: Boolean = false,
        limit: Int = 40,
        parentExecutionId: String? = null
    ): List<CodeModeAuditEvent> {
        if (sessionId.isBlank()) return emptyList()
        val file = sessionFile(sessionId)
        if (!file.isFile) return emptyList()
        val lock = lockFor(file)
        val rawLines = synchronized(lock) {
            runCatching { file.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
        }
        val normCategory = category.trim().lowercase()
        val bounded = limit.coerceIn(1, 200)
        val matched = ArrayList<CodeModeAuditEvent>()
        for (line in rawLines) {
            if (line.isBlank()) continue
            val ev = runCatching { LlmHttpFactory.json.decodeFromString<CodeModeAuditEvent>(line) }.getOrNull()
                ?: continue
            if (ev.sessionId != sessionId) continue
            if (normCategory != "all" && ev.category != normCategory) continue
            if (onlyErrors && !ev.isError) continue
            if (!parentExecutionId.isNullOrBlank() && ev.parentExecutionId != parentExecutionId) continue
            matched += ev
        }
        return matched
            .sortedWith(compareBy<CodeModeAuditEvent> { it.createdAt }.thenBy { it.callIndex }.thenBy { it.id })
            .takeLast(bounded)
    }

    fun clearSession(sessionId: String) {
        if (sessionId.isBlank()) return
        val file = sessionFile(sessionId)
        val lock = lockFor(file)
        synchronized(lock) {
            runCatching { if (file.exists()) file.delete() }
        }
    }

    private fun compactIfNeeded(file: File) {
        if (!file.isFile || file.length() < COMPACT_TRIGGER_BYTES) return
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return
        if (lines.size <= MAX_EVENTS_PER_SESSION) return
        val kept = lines.takeLast(MAX_EVENTS_PER_SESSION)
        val tmp = File(file.parentFile, ".${file.name}.tmp")
        try {
            tmp.writeText(kept.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(kept.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
            }
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    private fun sessionFile(sessionId: String): File {
        val safe = sessionId.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").take(100).ifBlank { "default" }
        return File(directory, "$safe.jsonl")
    }

    private fun lockFor(file: File): Any = locks.getOrPut(file.absolutePath) { Any() }

    companion object {
        private const val MAX_EVENTS_PER_SESSION = 500
        private const val COMPACT_TRIGGER_BYTES = 180_000L
        private val locks = ConcurrentHashMap<String, Any>()
        private val secretPatterns = listOf(
            Regex("""(?i)\b(Bearer\s+)[A-Za-z0-9._\-+/=]{12,}"""),
            Regex("""\bsk-[A-Za-z0-9_\-]{16,}"""),
            Regex("""\bAIza[0-9A-Za-z_\-]{20,}"""),
            Regex("""(?i)\b(api[_-]?key|token|secret|password)\s*[:=]\s*['"]?[^\s'",;]{6,}""")
        )

        fun redactPreview(rawText: String, maxChars: Int = 160): String {
            var cleaned = CredentialPrivacy.observationEverywhere(rawText)
                .replace('\r', ' ')
                .replace('\n', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
            for (rx in secretPatterns) {
                cleaned = rx.replace(cleaned, "[REDACTED]")
            }
            return cleaned.take(maxChars)
        }
    }
}
