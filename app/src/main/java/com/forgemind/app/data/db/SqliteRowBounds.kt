package com.forgemind.app.data.db

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Compatibility entry points for existing callers. Persistent data is never clipped or rewritten
 * into an empty JSON list. ForgeMindDatabase's public DAO facades store large fields in transactional
 * chunks and restore them on every read; this object only detects old CursorWindow failures.
 */
object SqliteRowBounds {
    fun utf8ByteCount(text: String): Int = text.toByteArray(Charsets.UTF_8).size

    fun sanitizeMessage(message: ChatMessageEntity): ChatMessageEntity = message
    fun sanitizeSnapshot(snapshot: FileSnapshotEntity): FileSnapshotEntity = snapshot
    fun sanitizeToolCardsJson(raw: String): String = raw
    fun sanitizeToolCallsJson(raw: String): String = raw
    fun sanitizeAttachmentsJson(raw: String): String = raw

    @Suppress("UNUSED_PARAMETER")
    fun compactArgumentsJson(raw: String, maxBytes: Int, toolName: String? = null): String = raw

    /** The historical name is retained; the repair is now a lossless relocation in one transaction. */
    fun repairOversizedRows(db: SupportSQLiteDatabase): Int = LargeTextSqlite.spillOversizedRows(db)

    fun isCursorWindowOverflow(throwable: Throwable?): Boolean {
        var current = throwable
        var depth = 0
        while (current != null && depth++ < 12) {
            val message = current.message.orEmpty()
            if (current.javaClass.name.contains("SQLiteBlobTooBigException", ignoreCase = true) ||
                message.contains("CursorWindow", ignoreCase = true) ||
                message.contains("Row too big", ignoreCase = true)) return true
            current = current.cause
        }
        return false
    }
}
