package com.forgemind.app.data.db

import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.ToolCallInfo
import com.forgemind.app.data.model.ToolExecutionCard
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Enforces Android SQLite CursorWindow (2 MB) safety bounds on every persisted row and
 * repairs already-oversized rows natively in SQLite on database open without allocating a CursorWindow.
 */
object SqliteRowBounds {
    private const val TAG = "SqliteRowBounds"

    // Write-time per-column UTF-8 byte caps for ChatMessageEntity.
    // Worst-case sum = 260 + 140 + 180 + 180 + 140 = 900 KB (< 45% of 2 MB CursorWindow).
    const val MAX_CONTENT_BYTES = 260_000
    const val MAX_THINKING_BYTES = 140_000
    const val MAX_TOOL_CARDS_JSON_BYTES = 180_000
    const val MAX_TOOL_CALLS_JSON_BYTES = 180_000
    const val MAX_ATTACHMENTS_JSON_BYTES = 140_000

    // Per-card / per-call write-time caps so individual diffs or base64 payloads never blow up a row.
    const val MAX_CARD_ARGS_BYTES = 4_000
    const val MAX_CARD_PREVIEW_BYTES = 2_000
    const val MAX_CARD_DIFF_BYTES = 16_000
    const val MAX_CARD_SUMMARY_BYTES = 1_000
    const val MAX_TOOL_CALL_ARGS_BYTES = 8_000
    const val MAX_THOUGHT_SIGNATURE_BYTES = 48_000
    const val MAX_ATTACHMENT_PREVIEW_BYTES = 1_000

    // FileSnapshotEntity write-time caps (worst-case sum = 400 + 400 + 32 = 832 KB).
    const val MAX_SNAPSHOT_CONTENT_BYTES = 400_000
    const val MAX_SNAPSHOT_DIFF_BYTES = 32_000

    // Native SQLite onOpen repair thresholds (worst-case chat_messages sum = 1.16 MB < 2 MB).
    private const val REPAIR_CONTENT_BYTES = 320_000
    private const val REPAIR_THINKING_BYTES = 180_000
    private const val REPAIR_JSON_COLUMN_BYTES = 220_000
    private const val REPAIR_SNAPSHOT_CONTENT_BYTES = 450_000
    private const val REPAIR_SNAPSHOT_DIFF_BYTES = 60_000

    const val TRUNCATED_SUFFIX = "\n\n[... trimmed to fit Android SQLite CursorWindow limit ...]"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    fun utf8ByteCount(text: String): Int {
        var bytes = 0
        var i = 0
        val len = text.length
        while (i < len) {
            val cp = Character.codePointAt(text, i)
            bytes += utf8SizeOfCodePoint(cp)
            i += Character.charCount(cp)
        }
        return bytes
    }

    fun truncateUtf8Bytes(
        text: String,
        maxBytes: Int,
        suffix: String = ""
    ): String {
        if (maxBytes <= 0) return ""
        if (text.length * 4 <= maxBytes) return text
        if (utf8ByteCount(text) <= maxBytes) return text

        val suffixBytes = utf8ByteCount(suffix)
        val effectiveSuffix = if (suffixBytes < maxBytes) suffix else ""
        val budget = (maxBytes - if (effectiveSuffix.isEmpty()) 0 else suffixBytes).coerceAtLeast(0)

        var used = 0
        var i = 0
        val len = text.length
        while (i < len) {
            val cp = Character.codePointAt(text, i)
            val cpBytes = utf8SizeOfCodePoint(cp)
            if (used + cpBytes > budget) break
            used += cpBytes
            i += Character.charCount(cp)
        }
        return text.substring(0, i) + effectiveSuffix
    }

    fun sanitizeMessage(message: ChatMessageEntity): ChatMessageEntity {
        val safeContent = truncateUtf8Bytes(message.content, MAX_CONTENT_BYTES, TRUNCATED_SUFFIX)
        val safeThinking = truncateUtf8Bytes(message.thinking, MAX_THINKING_BYTES, TRUNCATED_SUFFIX)
        val safeCards = sanitizeToolCardsJson(message.toolCardsJson)
        val safeCalls = sanitizeToolCallsJson(message.toolCallsJson)
        val safeAttachments = sanitizeAttachmentsJson(message.attachmentsJson)

        if (safeContent === message.content &&
            safeThinking === message.thinking &&
            safeCards === message.toolCardsJson &&
            safeCalls === message.toolCallsJson &&
            safeAttachments === message.attachmentsJson
        ) {
            return message
        }
        return message.copy(
            content = safeContent,
            thinking = safeThinking,
            toolCardsJson = safeCards,
            toolCallsJson = safeCalls,
            attachmentsJson = safeAttachments
        )
    }

    fun sanitizeSnapshot(snapshot: FileSnapshotEntity): FileSnapshotEntity {
        val prevOversized = snapshot.previousContent != null &&
            utf8ByteCount(snapshot.previousContent) > MAX_SNAPSHOT_CONTENT_BYTES
        val newOversized = snapshot.newContent != null &&
            utf8ByteCount(snapshot.newContent) > MAX_SNAPSHOT_CONTENT_BYTES
        val safePrev = if (prevOversized) null else snapshot.previousContent
        val safeNew = if (newOversized) null else snapshot.newContent
        val safeDiff = truncateUtf8Bytes(
            snapshot.diffPreview,
            MAX_SNAPSHOT_DIFF_BYTES,
            "\n[... diff trimmed for SQLite row limit ...]"
        )
        if (!prevOversized && !newOversized && safeDiff === snapshot.diffPreview) {
            return snapshot
        }
        return snapshot.copy(
            previousContent = safePrev,
            newContent = safeNew,
            diffPreview = safeDiff
        )
    }

    fun sanitizeToolCardsJson(raw: String): String {
        if (raw.isBlank() || raw == "[]") return "[]"
        if (utf8ByteCount(raw) <= MAX_TOOL_CARDS_JSON_BYTES) return raw

        val cards = runCatching { json.decodeFromString<List<ToolExecutionCard>>(raw) }
            .getOrNull() ?: return "[]"

        val pass1 = cards.map { card ->
            card.copy(
                summary = truncateUtf8Bytes(card.summary, MAX_CARD_SUMMARY_BYTES),
                argumentsJson = compactArgumentsJson(card.argumentsJson, MAX_CARD_ARGS_BYTES, card.toolName),
                resultPreview = truncateUtf8Bytes(card.resultPreview, MAX_CARD_PREVIEW_BYTES),
                diffText = card.diffText?.let {
                    truncateUtf8Bytes(it, MAX_CARD_DIFF_BYTES, "\n[... diff trimmed ...]")
                }
            )
        }
        val encoded1 = json.encodeToString(pass1)
        if (utf8ByteCount(encoded1) <= MAX_TOOL_CARDS_JSON_BYTES) return encoded1

        val pass2 = pass1.map { card ->
            card.copy(
                summary = truncateUtf8Bytes(card.summary, 200),
                argumentsJson = "{}",
                resultPreview = truncateUtf8Bytes(card.resultPreview, 300),
                diffText = null
            )
        }
        val encoded2 = json.encodeToString(pass2)
        if (utf8ByteCount(encoded2) <= MAX_TOOL_CARDS_JSON_BYTES) return encoded2

        return fitTailJsonList(pass2, MAX_TOOL_CARDS_JSON_BYTES)
    }

    fun sanitizeToolCallsJson(raw: String): String {
        if (raw.isBlank() || raw == "[]") return "[]"
        if (utf8ByteCount(raw) <= MAX_TOOL_CALLS_JSON_BYTES) return raw

        val calls = runCatching { json.decodeFromString<List<ToolCallInfo>>(raw) }
            .getOrNull() ?: return "[]"

        val pass1 = calls.map { call ->
            val safeSig = call.thoughtSignature?.takeIf {
                utf8ByteCount(it) <= MAX_THOUGHT_SIGNATURE_BYTES
            }
            call.copy(
                argumentsJson = compactArgumentsJson(call.argumentsJson, MAX_TOOL_CALL_ARGS_BYTES, call.name),
                thoughtSignature = safeSig
            )
        }
        val encoded1 = json.encodeToString(pass1)
        if (utf8ByteCount(encoded1) <= MAX_TOOL_CALLS_JSON_BYTES) return encoded1

        val pass2 = pass1.map { call ->
            val safeSig = call.thoughtSignature?.takeIf { utf8ByteCount(it) <= 8_000 }
            call.copy(argumentsJson = "{}", thoughtSignature = safeSig)
        }
        val encoded2 = json.encodeToString(pass2)
        if (utf8ByteCount(encoded2) <= MAX_TOOL_CALLS_JSON_BYTES) return encoded2

        return fitTailJsonList(pass2, MAX_TOOL_CALLS_JSON_BYTES)
    }

    fun sanitizeAttachmentsJson(raw: String): String {
        if (raw.isBlank() || raw == "[]") return "[]"
        if (utf8ByteCount(raw) <= MAX_ATTACHMENTS_JSON_BYTES) return raw

        val attachments = runCatching { json.decodeFromString<List<ChatAttachment>>(raw) }
            .getOrNull() ?: return "[]"

        val pass1 = attachments.map { att ->
            att.copy(previewText = att.previewText?.let { truncateUtf8Bytes(it, MAX_ATTACHMENT_PREVIEW_BYTES) })
        }
        val encoded1 = json.encodeToString(pass1)
        if (utf8ByteCount(encoded1) <= MAX_ATTACHMENTS_JSON_BYTES) return encoded1

        val pass2 = pass1.map { it.copy(previewText = null) }
        val encoded2 = json.encodeToString(pass2)
        if (utf8ByteCount(encoded2) <= MAX_ATTACHMENTS_JSON_BYTES) return encoded2

        return fitTailJsonList(pass2, MAX_ATTACHMENTS_JSON_BYTES)
    }

    fun compactArgumentsJson(raw: String, maxBytes: Int, toolName: String? = null): String {
        val originalBytes = utf8ByteCount(raw)
        if (originalBytes <= maxBytes) return raw
        val previewBudget = (maxBytes - 180).coerceAtLeast(128)
        val preview = truncateUtf8Bytes(raw, previewBudget)
        val compact = buildJsonObject {
            put("_truncated", JsonPrimitive(true))
            if (!toolName.isNullOrBlank()) put("tool", JsonPrimitive(toolName))
            put("originalBytes", JsonPrimitive(originalBytes))
            put("preview", JsonPrimitive(preview))
        }.toString()
        return if (utf8ByteCount(compact) <= maxBytes) compact else "{}"
    }

    fun isCursorWindowOverflow(throwable: Throwable?): Boolean {
        var cur = throwable
        var depth = 0
        while (cur != null && depth < 12) {
            val msg = cur.message.orEmpty()
            val cls = cur.javaClass.name
            if (cls.contains("SQLiteBlobTooBigException", ignoreCase = true) ||
                msg.contains("CursorWindow", ignoreCase = true) ||
                msg.contains("Row too big", ignoreCase = true)
            ) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    /**
     * Repairs any oversized rows in-place using pure native SQLite UPDATE statements
     * (no Java CursorWindow is allocated). Safe and idempotent on every open.
     */
    fun repairOversizedRows(db: SupportSQLiteDatabase): Int {
        if (db.isReadOnly) return 0
        var totalRepaired = 0

        // chat_messages (sum of post-repair caps <= 1.16 MB < 2 MB CursorWindow)
        totalRepaired += execRepair(
            db,
            "chat_messages.content",
            """
            UPDATE chat_messages
            SET content = substr(content, 1, 70000) || char(10, 10) || '[... trimmed for SQLite CursorWindow safety ...]'
            WHERE length(CAST(content AS BLOB)) > $REPAIR_CONTENT_BYTES
            """.trimIndent()
        )
        totalRepaired += execRepair(
            db,
            "chat_messages.thinking",
            """
            UPDATE chat_messages
            SET thinking = substr(thinking, 1, 40000) || char(10, 10) || '[... trimmed for SQLite CursorWindow safety ...]'
            WHERE length(CAST(thinking AS BLOB)) > $REPAIR_THINKING_BYTES
            """.trimIndent()
        )
        totalRepaired += execRepair(
            db,
            "chat_messages.toolCardsJson",
            """
            UPDATE chat_messages
            SET toolCardsJson = '[]'
            WHERE length(CAST(toolCardsJson AS BLOB)) > $REPAIR_JSON_COLUMN_BYTES
            """.trimIndent()
        )
        totalRepaired += execRepair(
            db,
            "chat_messages.toolCallsJson",
            """
            UPDATE chat_messages
            SET toolCallsJson = '[]'
            WHERE length(CAST(toolCallsJson AS BLOB)) > $REPAIR_JSON_COLUMN_BYTES
            """.trimIndent()
        )
        totalRepaired += execRepair(
            db,
            "chat_messages.attachmentsJson",
            """
            UPDATE chat_messages
            SET attachmentsJson = '[]'
            WHERE length(CAST(attachmentsJson AS BLOB)) > $REPAIR_JSON_COLUMN_BYTES
            """.trimIndent()
        )

        // file_snapshots (sum of post-repair caps <= 960 KB)
        totalRepaired += execRepair(
            db,
            "file_snapshots.previousContent",
            """
            UPDATE file_snapshots
            SET previousContent = NULL
            WHERE previousContent IS NOT NULL AND length(CAST(previousContent AS BLOB)) > $REPAIR_SNAPSHOT_CONTENT_BYTES
            """.trimIndent()
        )
        totalRepaired += execRepair(
            db,
            "file_snapshots.newContent",
            """
            UPDATE file_snapshots
            SET newContent = NULL
            WHERE newContent IS NOT NULL AND length(CAST(newContent AS BLOB)) > $REPAIR_SNAPSHOT_CONTENT_BYTES
            """.trimIndent()
        )
        totalRepaired += execRepair(
            db,
            "file_snapshots.diffPreview",
            """
            UPDATE file_snapshots
            SET diffPreview = substr(diffPreview, 1, 12000) || char(10) || '[... diff trimmed for SQLite CursorWindow safety ...]'
            WHERE length(CAST(diffPreview AS BLOB)) > $REPAIR_SNAPSHOT_DIFF_BYTES
            """.trimIndent()
        )

        // chat_sessions
        totalRepaired += execRepair(
            db,
            "chat_sessions.compactedSummary",
            """
            UPDATE chat_sessions
            SET compactedSummary = substr(compactedSummary, 1, 55000) || char(10, 10) || '[... trimmed ...]'
            WHERE length(CAST(compactedSummary AS BLOB)) > 250000
            """.trimIndent()
        )
        totalRepaired += execRepair(
            db,
            "chat_sessions.customSystemPrompt",
            """
            UPDATE chat_sessions
            SET customSystemPrompt = substr(customSystemPrompt, 1, 55000) || char(10, 10) || '[... trimmed ...]'
            WHERE length(CAST(customSystemPrompt AS BLOB)) > 250000
            """.trimIndent()
        )
        totalRepaired += execRepair(
            db,
            "chat_sessions.branchSelectionsJson",
            """
            UPDATE chat_sessions
            SET branchSelectionsJson = '{}'
            WHERE length(CAST(branchSelectionsJson AS BLOB)) > 250000
            """.trimIndent()
        )

        // mcp_servers
        totalRepaired += execRepair(
            db,
            "mcp_servers.cachedToolsJson",
            """
            UPDATE mcp_servers
            SET cachedToolsJson = '[]'
            WHERE length(CAST(cachedToolsJson AS BLOB)) > 900000
            """.trimIndent()
        )
        totalRepaired += execRepair(
            db,
            "mcp_servers.instructions",
            """
            UPDATE mcp_servers
            SET instructions = substr(instructions, 1, 55000) || char(10, 10) || '[... trimmed ...]'
            WHERE length(CAST(instructions AS BLOB)) > 250000
            """.trimIndent()
        )

        // compaction_checkpoints / memory_notes / memory_proposals / assistant_profiles
        totalRepaired += execRepair(
            db,
            "compaction_checkpoints.previousSummary",
            """
            UPDATE compaction_checkpoints
            SET previousSummary = substr(previousSummary, 1, 55000) || char(10, 10) || '[... trimmed ...]'
            WHERE length(CAST(previousSummary AS BLOB)) > 250000
            """.trimIndent()
        )
        totalRepaired += execRepair(
            db,
            "compaction_checkpoints.appliedSummary",
            """
            UPDATE compaction_checkpoints
            SET appliedSummary = substr(appliedSummary, 1, 55000) || char(10, 10) || '[... trimmed ...]'
            WHERE length(CAST(appliedSummary AS BLOB)) > 250000
            """.trimIndent()
        )
        totalRepaired += execRepair(
            db,
            "memory_notes.content",
            """
            UPDATE memory_notes
            SET content = substr(content, 1, 65000) || char(10, 10) || '[... trimmed ...]'
            WHERE length(CAST(content AS BLOB)) > 300000
            """.trimIndent()
        )
        totalRepaired += execRepair(
            db,
            "memory_notes.searchText",
            """
            UPDATE memory_notes
            SET searchText = substr(searchText, 1, 65000)
            WHERE length(CAST(searchText AS BLOB)) > 300000
            """.trimIndent()
        )
        totalRepaired += execRepair(
            db,
            "memory_proposals.previousContent",
            """
            UPDATE memory_proposals
            SET previousContent = substr(previousContent, 1, 55000)
            WHERE length(CAST(previousContent AS BLOB)) > 250000
            """.trimIndent()
        )
        totalRepaired += execRepair(
            db,
            "memory_proposals.content",
            """
            UPDATE memory_proposals
            SET content = substr(content, 1, 55000)
            WHERE length(CAST(content AS BLOB)) > 250000
            """.trimIndent()
        )
        totalRepaired += execRepair(
            db,
            "assistant_profiles.instructions",
            """
            UPDATE assistant_profiles
            SET instructions = substr(instructions, 1, 65000) || char(10, 10) || '[... trimmed ...]'
            WHERE length(CAST(instructions AS BLOB)) > 300000
            """.trimIndent()
        )

        return totalRepaired
    }

    private fun execRepair(db: SupportSQLiteDatabase, label: String, sql: String): Int {
        return runCatching {
            db.execSQL(sql)
            val changed = db.query("SELECT changes()").use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else 0
            }
            if (changed > 0) {
                runCatching { Log.w(TAG, "Repaired $changed oversized row(s) in $label") }
            }
            changed
        }.getOrDefault(0)
    }

    private inline fun <reified T> fitTailJsonList(items: List<T>, maxBytes: Int): String {
        val kept = mutableListOf<T>()
        var bytes = 2 // "[]"
        for (i in items.lastIndex downTo 0) {
            val itemBytes = utf8ByteCount(json.encodeToString(items[i])) + if (kept.isEmpty()) 0 else 1
            if (bytes + itemBytes > maxBytes) break
            kept.add(items[i])
            bytes += itemBytes
        }
        if (kept.isEmpty()) return "[]"
        kept.reverse()
        val encoded = json.encodeToString(kept)
        return if (utf8ByteCount(encoded) <= maxBytes) encoded else "[]"
    }

    private fun utf8SizeOfCodePoint(cp: Int): Int = when {
        cp <= 0x7F -> 1
        cp <= 0x7FF -> 2
        cp <= 0xFFFF -> 3
        else -> 4
    }
}
