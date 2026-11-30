package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import androidx.room.Room
import com.forgemind.app.data.archive.ChatArchiveManager
import com.forgemind.app.data.db.*
import com.forgemind.app.data.knowledge.*
import com.forgemind.app.data.memory.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Synthetic migration/import scenario. Deliberately refuses a physical phone. */
class KnowledgeScenarioRunner : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish")) { "Synthetic data: emulator only" }
            runBlocking(Dispatchers.IO) {
                val name = "qa-knowledge-${UUID.randomUUID()}.db"
                val path = targetContext.getDatabasePath(name).apply { parentFile!!.mkdirs() }
                val root = File(targetContext.cacheDir, "qa-knowledge-${UUID.randomUUID()}").apply { mkdirs() }
                val schema = Json.parseToJsonElement(context.assets.open("forgemind-schema-v14.json").bufferedReader().use { it.readText() })
                    .jsonObject.getValue("database").jsonObject
                SQLiteDatabase.openOrCreateDatabase(path, null).use { old ->
                    schema.getValue("entities").jsonArray.forEach { entity ->
                        val obj = entity.jsonObject
                        old.execSQL(obj.getValue("createSql").jsonPrimitive.content.replace("\u0024{TABLE_NAME}", obj.getValue("tableName").jsonPrimitive.content))
                        obj.getValue("indices").jsonArray.forEach { index -> old.execSQL(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\u0024{TABLE_NAME}", obj.getValue("tableName").jsonPrimitive.content)) }
                    }
                    val chat = schema.getValue("entities").jsonArray.first { it.jsonObject["tableName"]?.jsonPrimitive?.content == "chat_sessions" }.jsonObject
                    val values = ContentValues()
                    chat.getValue("fields").jsonArray.forEach { field ->
                        val item = field.jsonObject; val column = item.getValue("columnName").jsonPrimitive.content
                        if (item["notNull"]?.jsonPrimitive?.boolean == true) {
                            if (item["affinity"]?.jsonPrimitive?.content == "INTEGER") values.put(column, 0) else values.put(column, "")
                        }
                    }
                    values.put("id", "chat"); values.put("title", "Migrated original")
                    values.put("providerId", "p"); values.put("modelId", "m"); values.put("agentTaskJson", "{}")
                    values.put("branchSelectionsJson", "{}"); values.put("customSystemPrompt", "KEEP_INSTRUCTION")
                    old.insertOrThrow("chat_sessions", null, values)
                    old.version = 14
                }
                val db = Room.databaseBuilder(targetContext, ForgeMindDatabase::class.java, name)
                    .addMigrations(ForgeMindDatabase.MIGRATION_14_15, ForgeMindDatabase.MIGRATION_15_16, ForgeMindDatabase.MIGRATION_16_17).addCallback(ForgeMindDatabase.LOSSLESS_STORAGE_CALLBACK).build()
                try {
                    check(db.sessionDao().getById("chat")?.customSystemPrompt == "KEEP_INSTRUCTION")
                    check(db.openHelper.readableDatabase.version == 17)
                    db.sessionDao().upsert(ChatSessionEntity("other", "Other", providerId = "p", modelId = "m"))
                    val sources = KnowledgeSourceStore(File(root, "knowledge_sources"))
                    val repository = KnowledgeRepository(db, sources)
                    val a = repository.context("chat"); val b = repository.context("other")
                    val first = repository.index(a, MemoryScope.CHAT, "A", "a.txt", "test:a", "СЕКРЕТНЫЙ_ТЕРМИН old".toByteArray())
                    repository.index(b, MemoryScope.CHAT, "B", "b.txt", "test:b", "СЕКРЕТНЫЙ_ТЕРМИН hidden".toByteArray())
                    val hits = repository.search(a, "СЕКРЕТНЫЙ_ТЕРМИН", "text")
                    check(hits.hits.size == 1 && hits.hits.single().documentId == first.id)
                    check(runCatching { repository.index(a, MemoryScope.CHAT, "A", "a.txt", "test:a", "new".toByteArray(), first.id, 99) }.isFailure)
                    check(repository.search(a, "old", "text").hits.size == 1)
                    val next = repository.index(a, MemoryScope.CHAT, "A", "a.txt", "test:a", "UPDATED_TERM new".toByteArray(), first.id, first.revision)
                    check(repository.search(a, "old", "text").hits.isEmpty())
                    check(repository.search(a, "UPDATED_TERM", "text").hits.single().revision == next.revision)
                    check(runCatching { repository.read(a, hits.hits.single().citation) }.isFailure)
                    repository.setEnabled(a, next.id, next.revision, false)
                    check(repository.search(a, "UPDATED_TERM", "text").hits.isEmpty())
                    val disabled = repository.list(a, includeDisabled = true).single()
                    repository.setEnabled(a, disabled.id, disabled.revision, true)
                    val manager = ChatArchiveManager(db, File(root, "chat_files"))
                    val output = ByteArrayOutputStream()
                    manager.exportFullZip(output, setOf("chat"))
                    val restore = Room.inMemoryDatabaseBuilder(targetContext, ForgeMindDatabase::class.java)
                        .addCallback(ForgeMindDatabase.LOSSLESS_STORAGE_CALLBACK).build()
                    try {
                        val target = File(root, "restore/chat_files")
                        ChatArchiveManager(restore, target).importFullZip(output.toByteArray().inputStream())
                        val restored = KnowledgeRepository(restore, KnowledgeSourceStore(File(root, "restore/knowledge_sources")))
                        check(restored.search(restored.context("chat"), "UPDATED_TERM", "text").hits.size == 1)
                        check(restore.knowledgeDao().allDocuments().size == 1)
                        val document = restore.knowledgeDao().allDocuments().single()
                        check(restored.sources.verified(document.sourceHash, document.sourceBytes) != null)
                    } finally { restore.close() }
                    val current = repository.list(a).single()
                    repository.remove(a, current.id, current.revision)
                    check(repository.search(a, "UPDATED_TERM", "text").hits.isEmpty())
                    result.putString("result", "PASS: migration14to15, scoped FTS, reindex, stale revision, toggle, selected archive with source, cascade delete")
                } finally { db.close(); targetContext.deleteDatabase(name); root.deleteRecursively() }
            }
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            result.putString("failure", failure.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        }
    }
}
