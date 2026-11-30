package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.system.Os
import android.system.OsConstants
import androidx.room.Room
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.backup.*
import com.forgemind.app.data.db.*
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

/** Real isolated Room/files/preferences only. WorkManager/UI/process-death acceptance is separate. */
class LocalResilienceScenarioRunner : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish")) { "Synthetic data: emulator only" }
            runBlocking(Dispatchers.IO) {
                val prefix = "qa-local-resilience-${UUID.randomUUID()}"
                val names = listOf("$prefix-source.db", "$prefix-restore.db")
                val root = File(targetContext.noBackupFilesDir, prefix).apply { check(mkdirs()) }
                fun open(name: String) = Room.databaseBuilder(targetContext, ForgeMindDatabase::class.java, name)
                    .addCallback(ForgeMindDatabase.LOSSLESS_STORAGE_CALLBACK).build()
                var source = open(names[0]); val restored = open(names[1])
                val preferenceNames = mutableSetOf<String>()
                val isolated = object : ContextWrapper(targetContext) {
                    override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                        val own = "$prefix-$name"; preferenceNames += own
                        return targetContext.getSharedPreferences(own, mode)
                    }
                }
                try {
                    val text = "Ответ🚀世界".repeat(180_000) + "ANSWER_END"
                    val thinking = "Мысль🧠".repeat(180_000) + "THINKING_END"
                    val cards = "[{\"id\":\"draft\",\"arguments\":\"" + "原始".repeat(70_000) + "ARGS_END\"}]"
                    source.sessionDao().upsert(ChatSessionEntity("s", "Synthetic resilience", compactedSummary = "SUMMARY_END"))
                    source.messageDao().upsert(ChatMessageEntity("m", "s", 0, "ASSISTANT", text, thinking,
                        toolCardsJson = cards, toolCallsJson = "[{\"id\":\"original\"}]"))
                    source.close(); source = open(names[0])
                    check(source.messageDao().getMessage("s", "m")!!.thinking == thinking)
                    val archives = ChatArchiveManager(source, File(root, "source-files"))
                    val repo = LocalBackupRepository(File(root, "copies"), "synthetic", { archives.exportFullZip(it) }, { directory ->
                        check(directory.isDirectory)
                        val fd = Os.open(directory.absolutePath, OsConstants.O_RDONLY, 0)
                        try { Os.fsync(fd) } finally { Os.close(fd) }
                    })
                    val copy = repo.create()
                    check(copy.file.canonicalPath.startsWith(targetContext.noBackupFilesDir.canonicalPath + File.separator))
                    val staged = repo.stage(copy.file.name, File(root, "restore-stage"))
                    staged.inputStream().use { ChatArchiveManager(restored, File(root, "restored-files")).importFullZip(it) }
                    val actual = restored.messageDao().getMessage("s", "m")!!
                    check(actual.content == text && actual.thinking == thinking && actual.toolCardsJson == cards)
                    staged.delete(); check(copy.file.isFile)
                    val store = LocalBackupStore(isolated)
                    check(store.config.value.enabled)
                    val generation = store.generation(); store.changed(); store.acknowledge(generation)
                    check(store.isDirty())
                    store.acknowledge(store.generation()); check(!store.isDirty())
                    check(!LocalBackupStore(isolated).isDirty())
                    store.changed(); check(LocalBackupStore(isolated).isDirty())
                    store.configure(LocalBackupConfig(enabled = false, intervalHours = 12))
                    check(!LocalBackupStore(isolated).config.value.enabled)
                    val prefs = isolated.getSharedPreferences("forgemind_local_backup", Context.MODE_PRIVATE)
                    check(prefs.edit().putString("config", "{broken").commit())
                    val unreadable = LocalBackupStore(isolated)
                    check(!unreadable.config.value.enabled && unreadable.status.value.phase == BackupPhase.FAILED)
                    check(prefs.getString("config", null) == "{broken")
                    result.putString("checks", "Room reopen; full long content/thinking/drafts; verified disk ZIP; native file/directory sync; independent staged restore; persistent generation/settings; corrupt settings fail closed")
                } finally {
                    source.close(); restored.close()
                    names.forEach { targetContext.deleteDatabase(it) }
                    preferenceNames.forEach { targetContext.deleteSharedPreferences(it) }
                    check(root.canonicalFile.parentFile == targetContext.noBackupFilesDir.canonicalFile)
                    root.deleteRecursively()
                }
            }
            result.putString("status", "passed"); finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            result.putString("status", "failed"); result.putString("failure", failure.stackTraceToString()); finish(Activity.RESULT_CANCELED, result)
        }
    }
}
