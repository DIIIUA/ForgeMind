package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import androidx.room.Room
import androidx.room.withTransaction
import com.forgemind.app.data.archive.ChatArchiveManager
import com.forgemind.app.data.db.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

/** Isolated synthetic databases only; run via BridgeClientScenario -e losslessStorage true. */
object LosslessChatStorageScenario {
    fun run(test: Instrumentation) {
        val checks = mutableListOf<String>()
        var failure: Throwable? = null
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish")) { "Emulator only" }
            runBlocking {
                val context = test.targetContext
                val name = "lossless-" + UUID.randomUUID()
                val root = File(context.cacheDir, name).apply { mkdirs() }
                fun open() = Room.databaseBuilder(context, ForgeMindDatabase::class.java, name)
                    .addCallback(ForgeMindDatabase.LOSSLESS_STORAGE_CALLBACK).build()
                var db = open()
                val imports = Room.inMemoryDatabaseBuilder(context, ForgeMindDatabase::class.java)
                    .addCallback(ForgeMindDatabase.LOSSLESS_STORAGE_CALLBACK).build()
                val legacyName = "$name-v10"
                try {
                    val answer = "x".repeat(LargeTextCodec.CHUNK_BYTES - 5) + "BOUNDARY_NEEDLE" +
                        "Длинный ответ🚀世界\u0000".repeat(130_000) + "ANSWER_END"
                    val thinking = "Полное размышление🧠".repeat(120_000) + "THINKING_END"
                    val summary = "Сводка世界".repeat(40_000) + "SUMMARY_END"
                    val profile = AssistantProfileEntity("assistant", "Synthetic assistant", instructions = "中".repeat(30_000))
                    db.assistantDao().insert(profile)
                    val session = ChatSessionEntity("s", "Synthetic lossless chat", compactedSummary = summary,
                        customSystemPrompt = "Правила".repeat(30_000), assistantId = profile.id,
                        agentTaskJson = com.forgemind.app.agent.tasks.TaskPlanCodec.encode(
                            com.forgemind.app.agent.tasks.TaskPlanState(plan = com.forgemind.app.agent.tasks.PlanDefinition(
                                goal = "Долгая задача🚀".repeat(80_000) + "TASK_END"))))
                    db.sessionDao().upsert(session)
                    val message = ChatMessageEntity("m", session.id, 0, "ASSISTANT", answer, thinking,
                        toolCallsJson = """[{"id":"call","name":"file_write","argumentsJson":"${"A".repeat(300_000)}"}]""",
                        toolCardsJson = """[{"diffText":"${"D".repeat(350_000)}"}]""", isStreaming = true)
                    db.messageDao().upsert(message)
                    check(db.messageDao().getMessage("s", "m") == message)
                    check(db.sessionDao().getById("s") == session)
                    val freshTask = com.forgemind.app.agent.tasks.TaskPlanCodec.encode(
                        com.forgemind.app.agent.tasks.TaskPlanCodec.decode(session.agentTaskJson).copy(revision = 42))
                    db.sessionDao().updateAgentTaskJson("s", freshTask)
                    db.sessionDao().upsert(session.copy(title = "Renamed from stale UI"))
                    check(db.sessionDao().getById("s")!!.agentTaskJson == freshTask)
                    db.sessionDao().upsertFromArchive(session)
                    check(db.sessionDao().getById("s") == session)
                    checks += "task_progress_survives_stale_session_upsert_and_explicit_restore=PASS"
                    check(db.assistantDao().get(profile.id) == profile)
                    val sql = db.openHelper.writableDatabase
                    sql.query("SELECT MAX(length(data)) FROM large_text_chunks").use { c ->
                        check(c.moveToFirst() && c.getInt(0) <= LargeTextCodec.CHUNK_BYTES)
                    }
                    sql.query("SELECT length(CAST(content AS BLOB)),length(CAST(thinking AS BLOB)) FROM chat_messages WHERE id='m'").use { c ->
                        check(c.moveToFirst() && c.getInt(0) <= LargeTextCodec.INLINE_BYTES && c.getInt(1) <= LargeTextCodec.INLINE_BYTES)
                    }
                    checks += "multimegabyte_message_thinking_json_session_and_profile_exact=PASS"

                    var stopped = message
                    repeat(3) { checkpoint ->
                        stopped = message.copy(content = answer + "\ncheckpoint=$checkpoint", thinking = thinking + checkpoint)
                        db.messageDao().upsert(stopped)
                    }
                    stopped = stopped.copy(isStreaming = false, content = stopped.content + "\n*(остановлено)*")
                    db.messageDao().upsert(stopped)
                    db.close(); db = open()
                    check(db.messageDao().getMessage("s", "m") == stopped)
                    checks += "stream_checkpoints_and_stopped_buffers_survive_reopen=PASS"

                    check(db.messageDao().getForSession("s").single() == stopped)
                    check(db.messageDao().getAll().single() == stopped)
                    check(db.messageDao().observeForSession("s").first().single() == stopped)
                    check(db.messageDao().observeLatestAssistant("s").first() == stopped)
                    val indexed = db.messageDao().searchPage("").single()
                    check(indexed.content == stopped.content && indexed.thinking == stopped.thinking)
                    check(db.messageDao().searchMessages("BOUNDARY_NEEDLE").single() == stopped)
                    check(db.sessionDao().search("BOUNDARY_NEEDLE").single() == session)
                    val next = stopped.copy(content = stopped.content + "FLOW_NEW", thinking = stopped.thinking + "FLOW_NEW")
                    val emission = async(start = CoroutineStart.UNDISPATCHED) {
                        withTimeout(10_000) { db.messageDao().observeForSession("s").first { it.singleOrNull()?.content == next.content } }
                    }
                    db.messageDao().upsert(next)
                    check(emission.await().single() == next)
                    stopped = next
                    checks += "all_reads_flows_and_chunk_boundary_search_restore_full_text=PASS"

                    db.openHelper.writableDatabase.execSQL("CREATE TRIGGER injected_full_disk BEFORE INSERT ON large_text_chunks BEGIN SELECT RAISE(ABORT,'injected write failure'); END")
                    try {
                        check(runCatching { db.messageDao().upsert(stopped.copy(content = stopped.content + "FAILED_NEW_TAIL")) }.isFailure)
                    } finally {
                        db.openHelper.writableDatabase.execSQL("DROP TRIGGER injected_full_disk")
                    }
                    check(db.messageDao().getMessage("s", "m") == stopped)
                    checks += "failed_checkpoint_rolls_back_row_and_all_chunks=PASS"

                    val transactionEntered = CompletableDeferred<Unit>()
                    val cancelledSave = launch {
                        db.withTransaction {
                            db.messageDao().upsert(stopped.copy(content = stopped.content + "UNCOMMITTED"))
                            transactionEntered.complete(Unit)
                            awaitCancellation()
                        }
                    }
                    withTimeout(10_000) { transactionEntered.await() }
                    cancelledSave.cancelAndJoin()
                    check(db.messageDao().getMessage("s", "m") == stopped)
                    checks += "cancelled_transaction_preserves_previous_checkpoint=PASS"

                    val checkpoint = CompactionCheckpointEntity("c", "s", summary, 0, 0, summary + "NEW", 1)
                    db.sessionDao().applyCompactionCheckpoint(checkpoint, 500)
                    check(db.sessionDao().getById("s")!!.compactedSummary == checkpoint.appliedSummary)
                    check(db.sessionDao().latestCompactionCheckpoint("s") == checkpoint)
                    check(db.sessionDao().undoLatestCompaction("s"))
                    check(db.sessionDao().getById("s")!!.compactedSummary == summary)
                    db.assistantDao().importProfile(profile.copy(instructions = "discarded import"))
                    check(db.assistantDao().get(profile.id) == profile)
                    val longNote = MemoryNoteEntity("long-note", "CHAT", "s", chatId = "s", title = "Long DAO fixture",
                        content = summary, searchText = summary)
                    db.memoryDao().insert(longNote)
                    check(db.memoryDao().visible("s", null, "", "SUMMARY_END").single() == longNote)
                    check(db.memoryDao().countVisible("s", null, "", "SUMMARY_END") == 1)
                    db.memoryDao().importNote(longNote.copy(content = "ignored", searchText = "ignored"))
                    check(db.memoryDao().note(longNote.id) == longNote)
                    // The public memory editor deliberately validates note length separately from storage.
                    db.memoryDao().delete(longNote.id)
                    checks += "long_compaction_undo_memory_search_and_ignored_imports=PASS"

                    val snapshot = FileSnapshotEntity("f", "s", "m", "internal", "large.txt", true,
                        "BEFORE" + answer, "AFTER" + answer, "+line\n".repeat(70_000))
                    db.snapshotDao().upsert(snapshot)
                    check(db.snapshotDao().getById("f") == snapshot)
                    check(db.snapshotDao().observeForSession("s").first().single() == snapshot)
                    checks += "full_file_snapshot_and_diff_preserved=PASS"

                    val archive = File(root, "roundtrip.zip")
                    val manager = ChatArchiveManager(db, File(root, "attachments"))
                    archive.outputStream().use { manager.exportFullZip(it) }
                    val markdown = manager.exportSessionToMarkdown(db.sessionDao().getById("s")!!, listOf(stopped))
                    check(markdown.contains(stopped.content) && markdown.contains(stopped.thinking))
                    val importStats = archive.inputStream().use { ChatArchiveManager(imports, File(root, "imported")).importFullZip(it) }
                    check(importStats.integrityVerified && importStats.verifiedEntities >= 5)
                    check(imports.messageDao().getMessage("s", "m") == stopped)
                    check(imports.sessionDao().getById("s")!!.compactedSummary == summary)
                    check(imports.assistantDao().get(profile.id) == profile)
                    check(imports.snapshotDao().getById(snapshot.id) == snapshot)
                    checks += "actual_zip_and_markdown_export_import_lossless=PASS"

                    val legacySchema = Json.parseToJsonElement(test.context.assets.open("forgemind-schema-v10.json").bufferedReader().use { it.readText() })
                        .jsonObject.getValue("database").jsonObject
                    context.getDatabasePath(legacyName).parentFile!!.mkdirs()
                    SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(legacyName), null).use { old ->
                        for (entity in legacySchema.getValue("entities").jsonArray.map { it.jsonObject }) {
                            val table = entity.getValue("tableName").jsonPrimitive.content
                            old.execSQL(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                            entity["indices"]?.jsonArray?.forEach { old.execSQL(it.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
                            if (table in setOf("chat_sessions", "chat_messages")) {
                                val values = ContentValues()
                                for (field in entity.getValue("fields").jsonArray.map { it.jsonObject }) {
                                    if (field["notNull"]?.jsonPrimitive?.booleanOrNull != true) continue
                                    val key = field.getValue("columnName").jsonPrimitive.content
                                    if (field.getValue("affinity").jsonPrimitive.content == "TEXT") values.put(key,
                                        when (key) { "id" -> if(table == "chat_sessions") "s" else "m"; "sessionId" -> "s"; "role" -> "ASSISTANT"; "content" -> answer; "thinking" -> thinking; else -> "" })
                                    else values.put(key, 0)
                                }
                                old.insertOrThrow(table, null, values)
                            }
                        }
                        old.version = 10
                    }
                    val migrated = Room.databaseBuilder(context, ForgeMindDatabase::class.java, legacyName)
                        .addMigrations(ForgeMindDatabase.MIGRATION_10_11, ForgeMindDatabase.MIGRATION_11_12, ForgeMindDatabase.MIGRATION_12_13, ForgeMindDatabase.MIGRATION_13_14, ForgeMindDatabase.MIGRATION_14_15, ForgeMindDatabase.MIGRATION_15_16, ForgeMindDatabase.MIGRATION_16_17)
                        .addCallback(ForgeMindDatabase.LOSSLESS_STORAGE_CALLBACK).build()
                    try {
                        val restored = migrated.messageDao().getMessage("s", "m")!!
                        check(restored.content == answer && restored.thinking == thinking)
                    } finally { migrated.close() }
                    checks += "v10_multimegabyte_inline_migration_without_full_row_cursor=PASS"

                    val rootFolder = ChatFolderEntity("folder-root", "Root", parentId = null, colorHex = "#60A5FA")
                    val childFolder = ChatFolderEntity("folder-child", "Child", parentId = rootFolder.id)
                    val leafFolder = ChatFolderEntity("folder-leaf", "Leaf", parentId = childFolder.id, colorHex = "#34D399")
                    db.folderDao().upsert(rootFolder); db.folderDao().upsert(childFolder); db.folderDao().upsert(leafFolder)
                    check(runCatching { db.folderDao().upsert(ChatFolderEntity("folder-fourth", "Too deep", parentId = leafFolder.id)) }.isFailure)
                    check(runCatching { db.folderDao().updateFolder(rootFolder.copy(parentId = leafFolder.id)) }.isFailure)
                    check(db.folderDao().getById(rootFolder.id) == rootFolder && db.folderDao().getById("folder-fourth") == null)
                    db.sessionDao().upsert(ChatSessionEntity("leaf-chat", "Leaf chat", folderId = leafFolder.id))
                    db.sessionDao().upsert(ChatSessionEntity("root-chat", "Root chat", folderId = rootFolder.id))
                    val leafNote = MemoryNoteEntity("leaf-note", "FOLDER", leafFolder.id, folderId = leafFolder.id,
                        title = "Leaf memory", content = "Keep me", searchText = "leaf memory\nkeep me")
                    db.memoryDao().insert(leafNote)
                    archive.outputStream().use { manager.exportFullZip(it) }
                    archive.inputStream().use { ChatArchiveManager(imports, File(root, "imported-tree")).importFullZip(it) }
                    check(imports.folderDao().getById(leafFolder.id) == leafFolder)
                    check(imports.folderDao().getById(rootFolder.id) == rootFolder)
                    check(imports.sessionDao().getById("leaf-chat")!!.folderId == leafFolder.id)
                    db.folderDao().deleteById(childFolder.id)
                    check(db.folderDao().getById(leafFolder.id) == leafFolder.copy(parentId = rootFolder.id))
                    db.folderDao().deleteById(rootFolder.id)
                    check(db.folderDao().getById(leafFolder.id) == leafFolder.copy(parentId = null))
                    check(db.sessionDao().getById("root-chat")!!.folderId == null)
                    check(db.sessionDao().getById("leaf-chat")!!.folderId == leafFolder.id && db.memoryDao().note(leafNote.id) == leafNote)
                    checks += "folder_tree_depth_cycle_color_archive_delete_and_memory_scope=PASS"

                    db.openHelper.writableDatabase.execSQL("DELETE FROM large_text_chunks WHERE ownerTable='chat_messages' AND ownerId='m' AND fieldName='thinking' AND partIndex=1")
                    check(runCatching { db.messageDao().getMessage("s", "m") }.isFailure)
                    db.messageDao().upsert(stopped)
                    check(db.messageDao().getMessage("s", "m") == stopped)
                    checks += "missing_chunk_is_explicit_error_and_can_be_restored=PASS"
                    db.sessionDao().deleteById("s")
                    db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM large_text_fields WHERE ownerTable IN ('chat_sessions','chat_messages','compaction_checkpoints')").use { c ->
                        check(c.moveToFirst() && c.getInt(0) == 0)
                    }
                    checks += "session_cascade_removes_message_and_checkpoint_chunks=PASS"
                } finally {
                    db.close(); imports.close()
                    context.deleteDatabase(name); context.deleteDatabase(legacyName)
                    root.deleteRecursively()
                }
            }
        } catch (error: Throwable) { failure = error }
        val report = checks.joinToString("\n") + (failure?.let { "\nFAIL: " + it.stackTraceToString() } ?: "\nALL_PASS")
        File(test.targetContext.filesDir, "lossless-storage-report.txt").writeText(report)
        test.finish(if(failure == null) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("stream", report) })
    }
}
