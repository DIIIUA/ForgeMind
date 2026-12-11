package com.forgemind.app.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** Internal storage only. Archives continue to contain complete, ordinary entity strings. */
@Entity(tableName = "large_text_fields", primaryKeys = ["ownerTable", "ownerId", "fieldName"])
data class LargeTextFieldEntity(
    val ownerTable: String,
    val ownerId: String,
    val fieldName: String,
    val byteCount: Long,
    val partCount: Int,
    val sha256: String
)

@Entity(
    tableName = "large_text_chunks",
    primaryKeys = ["ownerTable", "ownerId", "fieldName", "partIndex"],
    foreignKeys = [ForeignKey(
        entity = LargeTextFieldEntity::class,
        parentColumns = ["ownerTable", "ownerId", "fieldName"],
        childColumns = ["ownerTable", "ownerId", "fieldName"],
        onDelete = ForeignKey.CASCADE
    )]
)
data class LargeTextChunkEntity(
    val ownerTable: String,
    val ownerId: String,
    val fieldName: String,
    val partIndex: Int,
    val data: ByteArray
)

/** The threshold chooses storage layout; it never limits the length of the original text. */
object LargeTextCodec {
    const val CHUNK_BYTES = 65_536
    const val INLINE_BYTES = 65_536

    fun externalBytes(text: String?): ByteArray? {
        if (text == null) return null
        // Android CursorWindow.getString() truncates inline TEXT at the first NUL byte,
        // which would silently lose text and break message_read_metadata.contentHash.
        if (text.indexOf('\u0000') >= 0) return text.toByteArray(Charsets.UTF_8)
        if (text.length.toLong() * 3 <= INLINE_BYTES) return null
        return text.toByteArray(Charsets.UTF_8).takeIf { it.size > INLINE_BYTES }
    }

    fun hash(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    fun decode(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()
}

/** Native SQLite migration never asks CursorWindow to materialize an oversized original row. */
object LargeTextSqlite {
    val managedFields: Map<String, Map<String, String?>> = linkedMapOf(
        "chat_messages" to linkedMapOf("content" to "", "thinking" to "", "toolCallsJson" to "[]", "toolCardsJson" to "[]", "attachmentsJson" to "[]"),
        "chat_sessions" to linkedMapOf("compactedSummary" to "", "customSystemPrompt" to "", "branchSelectionsJson" to "{}", "agentTaskJson" to "{}"),
        "file_snapshots" to linkedMapOf("previousContent" to null, "newContent" to null, "diffPreview" to ""),
        "compaction_checkpoints" to linkedMapOf("previousSummary" to "", "appliedSummary" to ""),
        "mcp_servers" to linkedMapOf("cachedToolsJson" to "[]", "instructions" to "", "headersJson" to "{}"),
        "memory_notes" to linkedMapOf("content" to "", "searchText" to ""),
        "memory_proposals" to linkedMapOf("previousContent" to "", "content" to ""),
        "assistant_profiles" to linkedMapOf("instructions" to "", "generationConfigJson" to "{}")
    )

    // Kept explicit so migration tests can exercise the exact DDL without compiling Android.
    val createStatements = listOf(
        "CREATE TABLE IF NOT EXISTS large_text_fields (ownerTable TEXT NOT NULL, ownerId TEXT NOT NULL, fieldName TEXT NOT NULL, byteCount INTEGER NOT NULL, partCount INTEGER NOT NULL, sha256 TEXT NOT NULL, PRIMARY KEY(ownerTable, ownerId, fieldName))",
        "CREATE TABLE IF NOT EXISTS large_text_chunks (ownerTable TEXT NOT NULL, ownerId TEXT NOT NULL, fieldName TEXT NOT NULL, partIndex INTEGER NOT NULL, data BLOB NOT NULL, PRIMARY KEY(ownerTable, ownerId, fieldName, partIndex), FOREIGN KEY(ownerTable, ownerId, fieldName) REFERENCES large_text_fields(ownerTable, ownerId, fieldName) ON UPDATE NO ACTION ON DELETE CASCADE)"
    )

    fun createSchema(db: SupportSQLiteDatabase) {
        createStatements.forEach(db::execSQL)
        installCleanupTriggers(db)
    }

    fun installCleanupTriggers(db: SupportSQLiteDatabase) {
        for (table in managedFields.keys) {
            db.execSQL("CREATE TRIGGER IF NOT EXISTS large_text_delete_$table AFTER DELETE ON `$table` BEGIN DELETE FROM large_text_fields WHERE ownerTable = '$table' AND ownerId = OLD.id; END")
        }
    }

    /** Failure rolls everything back. In particular, a full disk must not clear the original. */
    fun spillOversizedRows(db: SupportSQLiteDatabase): Int {
        if (db.isReadOnly) return 0
        val ownsTransaction = !db.inTransaction()
        if (ownsTransaction) db.beginTransaction()
        try {
            var moved = 0
            for ((table, fields) in managedFields) for ((field, placeholder) in fields) {
                // Earlier migration steps run before later managed columns have been added.
                val exists = db.query("PRAGMA table_info(`$table`)").use { cursor ->
                    var found = false
                    while (cursor.moveToNext()) if (cursor.getString(1) == field) found = true
                    found
                }
                if (!exists) continue
                while (true) {
                    val next = db.query("SELECT id, length(CAST(`$field` AS BLOB)) FROM `$table` WHERE length(CAST(`$field` AS BLOB)) > ${LargeTextCodec.INLINE_BYTES} OR instr(CAST(`$field` AS BLOB), X'00') > 0 LIMIT 1").use { c ->
                        if (c.moveToFirst()) c.getString(0) to c.getLong(1) else null
                    } ?: break
                    val (id, size) = next
                    val parts = ((size - 1) / LargeTextCodec.CHUNK_BYTES + 1).toInt()
                    val key = arrayOf<Any>(table, id, field)
                    db.execSQL("DELETE FROM large_text_fields WHERE ownerTable = ? AND ownerId = ? AND fieldName = ?", key)
                    db.execSQL("INSERT INTO large_text_fields(ownerTable,ownerId,fieldName,byteCount,partCount,sha256) VALUES(?,?,?,?,?,?)", arrayOf(table,id,field,size,parts,""))
                    val digest = MessageDigest.getInstance("SHA-256")
                    var read = 0L
                    for (index in 0 until parts) {
                        val offset = index.toLong() * LargeTextCodec.CHUNK_BYTES + 1
                        db.execSQL("INSERT INTO large_text_chunks(ownerTable,ownerId,fieldName,partIndex,data) SELECT ?,?,?,?,substr(CAST(`$field` AS BLOB),?,?) FROM `$table` WHERE id = ?", arrayOf(table,id,field,index,offset,LargeTextCodec.CHUNK_BYTES,id))
                        db.query("SELECT data FROM large_text_chunks WHERE ownerTable = ? AND ownerId = ? AND fieldName = ? AND partIndex = ?", arrayOf(table,id,field,index)).use { c ->
                            check(c.moveToFirst()) { "Large-text migration did not write a chunk" }
                            val bytes = c.getBlob(0)
                            check(bytes.isNotEmpty() && bytes.size <= LargeTextCodec.CHUNK_BYTES)
                            digest.update(bytes); read += bytes.size
                        }
                    }
                    check(read == size) { "Large-text migration size mismatch; original retained by rollback" }
                    db.execSQL("UPDATE large_text_fields SET sha256 = ? WHERE ownerTable = ? AND ownerId = ? AND fieldName = ?", arrayOf(LargeTextCodec.hex(digest.digest()),table,id,field))
                    // Only after all chunks and their integrity metadata exist, inside this transaction.
                    db.execSQL("UPDATE `$table` SET `$field` = ? WHERE id = ?", arrayOf(placeholder,id))
                    moved++
                }
            }
            if (ownsTransaction) db.setTransactionSuccessful()
            return moved
        } finally {
            if (ownsTransaction) db.endTransaction()
        }
    }
}

/** All facade reads/writes run on Room's transaction context, including Flow re-reads. */
class LargeTextStorage(private val room: RoomDatabase) {
    private val sqlite: SupportSQLiteDatabase get() = room.openHelper.writableDatabase

    suspend fun <T> read(block: suspend () -> T): T = room.withTransaction { block() }

    suspend fun <T> write(
        table: String,
        id: String,
        values: Map<String, String?>,
        accepted: (T) -> Boolean = { true },
        storeRow: suspend (Map<String, String?>) -> T
    ): T = room.withTransaction {
        val allowed = LargeTextSqlite.managedFields.getValue(table)
        require(values.keys.all { it in allowed })
        val payloads = values.mapValues { LargeTextCodec.externalBytes(it.value) }
        val storedValues = values.mapValues { (field, value) -> if (payloads[field] == null) value else allowed[field] }
        val result = storeRow(storedValues)
        if (accepted(result)) {
            val exists = sqlite.query("SELECT 1 FROM `$table` WHERE id = ? LIMIT 1", arrayOf(id)).use { it.moveToFirst() }
            if (exists) {
                for ((field, bytes) in payloads) {
                    replace(table,id,field,bytes)
                }
            }
        }
        result
    }

    private fun replace(table: String, id: String, field: String, bytes: ByteArray?) {
        val db = sqlite
        val key = arrayOf<Any>(table,id,field)
        if (bytes == null) {
            db.execSQL("DELETE FROM large_text_fields WHERE ownerTable = ? AND ownerId = ? AND fieldName = ?", key)
            return
        }
        val count = (bytes.size - 1) / LargeTextCodec.CHUNK_BYTES + 1
        val hash = LargeTextCodec.hash(bytes)
        db.execSQL("INSERT OR IGNORE INTO large_text_fields(ownerTable,ownerId,fieldName,byteCount,partCount,sha256) VALUES(?,?,?,?,?,?)", arrayOf(table,id,field,bytes.size.toLong(),count,hash))
        db.execSQL("UPDATE large_text_fields SET byteCount = ?, partCount = ?, sha256 = ? WHERE ownerTable = ? AND ownerId = ? AND fieldName = ?", arrayOf(bytes.size.toLong(),count,hash,table,id,field))
        for (index in 0 until count) {
            val from = index * LargeTextCodec.CHUNK_BYTES
            val chunk = bytes.copyOfRange(from,minOf(from + LargeTextCodec.CHUNK_BYTES,bytes.size))
            val unchanged = db.query("SELECT data FROM large_text_chunks WHERE ownerTable = ? AND ownerId = ? AND fieldName = ? AND partIndex = ?", arrayOf(table,id,field,index)).use { c -> c.moveToFirst() && c.getBlob(0).contentEquals(chunk) }
            if (!unchanged) db.execSQL("INSERT OR REPLACE INTO large_text_chunks(ownerTable,ownerId,fieldName,partIndex,data) VALUES(?,?,?,?,?)", arrayOf(table,id,field,index,chunk))
        }
        db.execSQL("DELETE FROM large_text_chunks WHERE ownerTable = ? AND ownerId = ? AND fieldName = ? AND partIndex >= ?", arrayOf(table,id,field,count))
    }

    /** Preserve SQLite LIKE semantics (including % and _) when searching hydrated text. */
    fun matchesLike(value: String, query: String): Boolean =
        sqlite.query("SELECT ? LIKE '%' || ? || '%'", arrayOf(value,query)).use { c ->
            c.moveToFirst() && c.getInt(0) != 0
        }

    /** Single indexed scan of externalized (ownerId, fieldName) keys for [table] to avoid N+1 lookups. */
    fun externalFieldKeys(table: String): Set<Pair<String, String>> =
        sqlite.query(
            "SELECT ownerId, fieldName FROM large_text_fields WHERE ownerTable = ?",
            arrayOf(table)
        ).use { c ->
            buildSet {
                while (c.moveToNext()) add(c.getString(0) to c.getString(1))
            }
        }

    /** Read-only WAL scan of externalized keys without acquiring Room's exclusive transaction executor. */
    fun externalFieldKeysReadOnly(table: String): Set<Pair<String, String>> =
        room.openHelper.readableDatabase.query(
            "SELECT ownerId, fieldName FROM large_text_fields WHERE ownerTable = ?",
            arrayOf(table)
        ).use { c ->
            buildSet {
                while (c.moveToNext()) add(c.getString(0) to c.getString(1))
            }
        }

    fun textIfExternal(
        table: String,
        id: String,
        field: String,
        inlineValue: String?,
        externalKeys: Set<Pair<String, String>>
    ): String? = if ((id to field) in externalKeys) text(table, id, field, inlineValue) else inlineValue

    /** A missing/corrupt part is an explicit read error, never an empty or truncated replacement. */
    fun text(table: String, id: String, field: String, inlineValue: String?): String? {
        val db = sqlite
        val key = arrayOf<Any>(table,id,field)
        val header = db.query("SELECT byteCount,partCount,sha256 FROM large_text_fields WHERE ownerTable = ? AND ownerId = ? AND fieldName = ?",key).use { c ->
            if (c.moveToFirst()) Triple(c.getLong(0),c.getInt(1),c.getString(2)) else null
        } ?: return inlineValue
        check(header.first in 1..Int.MAX_VALUE.toLong()) { "Large text cannot fit this process; stored data retained" }
        val result = ByteArray(header.first.toInt())
        var offset = 0; var index = 0
        db.query("SELECT partIndex,data FROM large_text_chunks WHERE ownerTable = ? AND ownerId = ? AND fieldName = ? ORDER BY partIndex",key).use { c ->
            while (c.moveToNext()) {
                check(c.getInt(0) == index++) { "Missing large-text chunk; stored data retained" }
                val chunk = c.getBlob(1)
                check(chunk.isNotEmpty() && chunk.size <= LargeTextCodec.CHUNK_BYTES && chunk.size <= result.size - offset) { "Invalid large-text chunk size; stored data retained" }
                chunk.copyInto(result,offset); offset += chunk.size
            }
        }
        check(index == header.second && offset == result.size && LargeTextCodec.hash(result) == header.third) { "Large-text integrity check failed; stored data retained" }
        return LargeTextCodec.decode(result)
    }
}
