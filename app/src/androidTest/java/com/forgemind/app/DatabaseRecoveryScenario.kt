package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import com.forgemind.app.data.archive.ChatArchiveManager
import com.forgemind.app.data.db.*
import com.forgemind.app.data.prefs.*
import com.forgemind.app.data.recovery.*
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream

/** Actual SQLite corruption/restore in a redirected file and preferences namespace. Never a phone fixture. */
class DatabaseRecoveryScenarioRunner : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val report=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")) { "Synthetic data: emulator only" }
            runBlocking(Dispatchers.IO) {
                val id="qa-database-recovery-${UUID.randomUUID()}"
                val root=File(targetContext.noBackupFilesDir,id).apply{check(mkdirs())}
                val prefs=mutableSetOf<String>()
                val isolated=object:ContextWrapper(targetContext) {
                    override fun getApplicationContext():Context=this
                    override fun getFilesDir()=File(root,"files").apply{mkdirs()}
                    override fun getNoBackupFilesDir()=File(root,"no-backup").apply{mkdirs()}
                    override fun getDatabasePath(name:String):File {
                        require(DatabaseSelectionFiles.validName(name))
                        return File(File(root,"databases").apply{mkdirs()},name)
                    }
                    override fun getSharedPreferences(name:String,mode:Int):android.content.SharedPreferences {
                        val own="$id-$name";prefs+=own;return targetContext.getSharedPreferences(own,mode)
                    }
                }
                var original:ForgeMindDatabase?=null
                var reopened:ForgeMindDatabase?=null
                try {
                    val features=ConversationFeatureStore(isolated)
                    val content="Полный ответ🚀世界".repeat(130_000)+"ANSWER_END"
                    val thinking="Размышление🧠".repeat(130_000)+"THINKING_END"
                    val seed=ForgeMindDatabase.build(isolated);original=seed
                    seed.sessionDao().upsert(ChatSessionEntity("s","Synthetic recovery"))
                    seed.messageDao().upsert(ChatMessageEntity("m","s",0,"ASSISTANT",content,thinking,
                        toolCardsJson="[{\"id\":\"saved-draft\",\"arguments\":\"ARGS_END\"}]"))
                    features.grant(ToolGrant("s","synthetic_tool","synthetic-fingerprint"))
                    features.saveSchedule(ScheduledPrompt("task","s","Synthetic task","Do not run","once",
                        java.time.Instant.now().plusSeconds(86_400).toString(),"UTC",enabled=true,nextRunAt=System.currentTimeMillis()+86_400_000))
                    val backup=File(File(isolated.noBackupFilesDir,"chat-backups").apply{mkdirs()},"forgemind-synthetic-good.zip")
                    backup.outputStream().use{ChatArchiveManager(seed,File(isolated.filesDir,"chat_files"),features).exportFullZip(it)}
                    seed.close();original=null
                    val corrupt="corrupt database bytes preserved 世界".repeat(200).toByteArray()
                    isolated.getDatabasePath("forgemind.db").writeBytes(corrupt)
                    lateinit var recovery:DatabaseRecoveryManager
                    recovery=DatabaseRecoveryManager(isolated,db={
                        original ?: recovery.choiceForOpen().active.let { name->
                            ForgeMindDatabase.build(isolated,name,recovery.factory(name)).also{original=it}
                        }
                    },features={features},quiesce={"{\"queued_inputs\":[{\"text\":\"QUEUE_END\"}]}"},
                        closeDatabase={original?.close()},onBlocked={})
                    check(!recovery.awaitReady() && recovery.state.value.phase==StoragePhase.BLOCKED)
                    check(isolated.getDatabasePath("forgemind.db").readBytes().contentEquals(corrupt))
                    val preview=recovery.localPreview(backup.name)
                    check(preview.sessions==1 && preview.messages==1)
                    recovery.restore(preview)
                    check(recovery.state.value.phase==StoragePhase.SWITCHED)
                    val selected=recovery.selection.read();check(selected.active!="forgemind.db")
                    val raw=ByteArrayOutputStream();recovery.exportOriginal(raw)
                    val rawEntries=mutableMapOf<String,ByteArray>()
                    ZipInputStream(raw.toByteArray().inputStream()).use{zip->while(true){val item=zip.nextEntry?:break;rawEntries[item.name]=zip.readBytes();zip.closeEntry()}}
                    check(rawEntries.getValue("forgemind.db").contentEquals(corrupt))
                    check(rawEntries.getValue("queued-inputs.json").toString(Charsets.UTF_8).contains("QUEUE_END"))
                    check(features.allowed("s","synthetic_tool","synthetic-fingerprint"))
                    check(features.schedules.value.single().let{!it.enabled && it.nextRunAt==0L})
                    lateinit var next:DatabaseRecoveryManager
                    next=DatabaseRecoveryManager(isolated,db={
                        reopened ?: next.choiceForOpen().active.let{name->ForgeMindDatabase.build(isolated,name,next.factory(name)).also{reopened=it}}
                    },features={features},quiesce={"[]"},closeDatabase={reopened?.close()},onBlocked={})
                    check(next.awaitReady())
                    val actual=reopened!!.messageDao().getMessage("s","m")!!
                    check(actual.content==content && actual.thinking==thinking && actual.toolCardsJson.contains("ARGS_END"))
                    report.putString("checks","Native corruption preserves bytes; independent verified ZIP preview; new DB import/checkpoint; atomic selection; exact restored content/reasoning/draft; forensic original/queue; unchanged grants; disabled schedules; fresh manager reopens selected DB")
                } finally {
                    original?.close();reopened?.close()
                    prefs.forEach{targetContext.deleteSharedPreferences(it)}
                    check(root.canonicalFile.parentFile==targetContext.noBackupFilesDir.canonicalFile)
                    root.deleteRecursively()
                }
            }
            report.putString("status","passed");finish(Activity.RESULT_OK,report)
        } catch(failure:Throwable) {
            report.putString("status","failed");report.putString("failure",failure.stackTraceToString());finish(Activity.RESULT_CANCELED,report)
        }
    }
}
