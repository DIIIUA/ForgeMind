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
    val preview: String = "",
    val kind: String = "tool",
    @SerialName("approval_id") val approvalId: String? = null,
    @SerialName("approval_status") val approvalStatus: String? = null,
    @SerialName("requested_at_ms") val requestedAtMs: Long? = null,
    @SerialName("expires_at_ms") val expiresAtMs: Long? = null
)

data class CodeModeAuditPage(
    val events: List<CodeModeAuditEvent>,
    val hasMore: Boolean,
    val totalMatched: Int
)

/**
 * Bounded per-session JSONL store for Code Mode calls and redacted approval lifecycle metadata.
 * Keeps Room schema untouched (v17) while allowing `session_audit_log(category=files|browser|...)`
 * to index, filter, and paginate the actual inner tools invoked by Code Mode scripts.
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
    ): List<CodeModeAuditEvent> = queryPage(
        sessionId = sessionId,
        category = category,
        onlyErrors = onlyErrors,
        limit = limit,
        parentExecutionId = parentExecutionId,
        beforeChildId = null
    ).events

    fun queryPage(
        sessionId: String,
        category: String = "all",
        onlyErrors: Boolean = false,
        limit: Int = 40,
        parentExecutionId: String? = null,
        beforeChildId: String? = null,
        includeApprovals: Boolean = true,
        includeToolCalls: Boolean = true
    ): CodeModeAuditPage {
        if (sessionId.isBlank()) return CodeModeAuditPage(emptyList(), hasMore = false, totalMatched = 0)
        val file = sessionFile(sessionId)
        val cleanBefore = beforeChildId?.trim()?.takeIf { it.isNotEmpty() }
        if (!file.isFile) {
            if (cleanBefore != null) {
                throw IllegalArgumentException("Unknown or foreign before_child_id '$cleanBefore' in session '$sessionId'")
            }
            return CodeModeAuditPage(emptyList(), hasMore = false, totalMatched = 0)
        }
        val lock = lockFor(file)
        val rawLines = synchronized(lock) {
            runCatching { file.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
        }
        val normCategory = category.trim().lowercase()
        val bounded = limit.coerceIn(1, 200)
        val allSessionEvents = ArrayList<CodeModeAuditEvent>()
        val matched = ArrayList<CodeModeAuditEvent>()
        for (line in rawLines) {
            if (line.isBlank()) continue
            val ev = runCatching { LlmHttpFactory.json.decodeFromString<CodeModeAuditEvent>(line) }.getOrNull()
                ?: continue
            if (ev.sessionId != sessionId) continue
            allSessionEvents += ev
            if (ev.kind == "approval" && !includeApprovals || ev.kind != "approval" && !includeToolCalls) continue
            if (normCategory != "all" && ev.category != normCategory) continue
            if (onlyErrors && !ev.isError) continue
            if (!parentExecutionId.isNullOrBlank() && ev.parentExecutionId != parentExecutionId) continue
            matched += ev
        }
        val comparator = compareBy<CodeModeAuditEvent> { it.createdAt }.thenBy { it.callIndex }.thenBy { it.id }
        val sorted = matched.sortedWith(comparator)
        val eligible = if (cleanBefore != null) {
            val anchor = allSessionEvents.firstOrNull { it.id == cleanBefore }
                ?: throw IllegalArgumentException("Unknown or foreign before_child_id '$cleanBefore' in session '$sessionId'")
            sorted.filter { comparator.compare(it, anchor) < 0 }
        } else {
            sorted
        }
        val pageEvents = eligible.takeLast(bounded)
        return CodeModeAuditPage(
            events = pageEvents,
            hasMore = eligible.size > pageEvents.size,
            totalMatched = sorted.size
        )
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
