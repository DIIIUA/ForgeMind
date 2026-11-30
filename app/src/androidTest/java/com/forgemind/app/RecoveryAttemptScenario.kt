package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import com.forgemind.app.data.archive.ChatArchiveManager
import com.forgemind.app.data.db.*
import com.forgemind.app.data.prefs.ConversationFeatureStore
import com.forgemind.app.data.recovery.*
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.coroutines.*
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** Isolated native scenario, compiled only in this checkpoint. No user database or phone fixture. */
class RecoveryAttemptScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")){"Synthetic data: emulator only"}
            runBlocking(Dispatchers.IO){runCase(false);runCase(true)}
            report.putBoolean("explicit_resume",true);report.putBoolean("interrupted_selection_reconciled",true)
            finish(Activity.RESULT_OK,report)
        }catch(error:Throwable){report.putString("failure",error.javaClass.simpleName);finish(Activity.RESULT_CANCELED,report)}
    }
    private suspend fun runCase(explicit:Boolean) {
        val id="qa-recovery-attempt-${UUID.randomUUID()}"
        val root=File(targetContext.noBackupFilesDir,id).apply{check(mkdirs())};val prefs=mutableSetOf<String>()
        val isolated=object:ContextWrapper(targetContext) {
            override fun getApplicationContext():Context=this
            override fun getFilesDir()=File(root,"files").apply{mkdirs()}
            override fun getNoBackupFilesDir()=File(root,"no-backup").apply{mkdirs()}
            override fun getCacheDir()=File(root,"cache").apply{mkdirs()}
            override fun getDatabasePath(name:String):File {require(DatabaseSelectionFiles.validName(name));return File(File(root,"databases").apply{mkdirs()},name)}
            override fun getSharedPreferences(name:String,mode:Int):android.content.SharedPreferences {
                val own="$id-$name";prefs+=own;return targetContext.getSharedPreferences(own,mode)
            }
        }
        var original:ForgeMindDatabase?=null;var reopened:ForgeMindDatabase?=null
        try {
            val features=ConversationFeatureStore(isolated)
            val body="Полный ответ🧠世界".repeat(30_000)+"ANSWER_END"
            val thinking="Размышление🚀".repeat(30_000)+"THINKING_END"
            val seed=ForgeMindDatabase.build(isolated);original=seed
            seed.sessionDao().upsert(ChatSessionEntity("s","Recovery scenario"))
            seed.messageDao().upsert(ChatMessageEntity("m","s",0,"ASSISTANT",body,thinking))
            features.saveSchedule(ScheduledPrompt("schedule","s","Synthetic schedule","Do not run","once",
                java.time.Instant.now().plusSeconds(86_400).toString(),"UTC",enabled=true,nextRunAt=System.currentTimeMillis()+86_400_000))
            val input=File(root,"source.zip")
            input.outputStream().use{ChatArchiveManager(seed,File(isolated.filesDir,"chat_files"),features).exportFullZip(it)}
            seed.close();original=null
            val corrupt="retained damaged original 世界".repeat(200).toByteArray()
            isolated.getDatabasePath("forgemind.db").writeBytes(corrupt)
            lateinit var recovery:DatabaseRecoveryManager
            recovery=DatabaseRecoveryManager(isolated,db={original?:recovery.choiceForOpen().active.let{name->
                ForgeMindDatabase.build(isolated,name,recovery.factory(name)).also{original=it}}},features={features},
                quiesce={"[]"},closeDatabase={original?.close()},onBlocked={})
            check(!recovery.awaitReady())
            val privateRoot=File(isolated.noBackupFilesDir,"storage-recovery")
            val attempts=RecoveryAttemptFiles(File(privateRoot,"attempts"),isolated.getDatabasePath("forgemind.db").parentFile!!,
                DatabaseRecoveryManager::syncDirectory,routingRoot=File(isolated.filesDir,"storage-routing/recovery-attempts"))
            val source=recovery.selection.read()
            val creating=attempts.create(input,attempts.digest(input),source.active,source,recovery.selection.rawFingerprint(),
                "{\"version\":1,\"queued_inputs\":[]}",features.recoveryState())
            val ready=attempts.lease(creating.id).use {
                original?.close();original=null
                val target=ForgeMindDatabase.build(isolated,creating.target,recovery.factory(creating.target,ownRecovery=true))
                try {
                    input.inputStream().use{ChatArchiveManager(target,File(isolated.filesDir,"chat_files")).importFullZip(it)}
                    target.openHelper.writableDatabase.query("PRAGMA quick_check(1)").use{check(it.moveToFirst() && it.getString(0)=="ok")}
                    target.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use{check(!it.moveToFirst())}
                    target.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use{check(it.moveToFirst() && it.getInt(0)==0)}
                }finally{target.close()}
                FileOutputStream(isolated.getDatabasePath(creating.target),true).use{it.fd.sync()}
                DatabaseRecoveryManager.syncDirectory(isolated.getDatabasePath(creating.target).parentFile!!)
                val archives=RecoveryArchiveFiles(isolated.getDatabasePath(source.active).parentFile!!,File(privateRoot,"preserved"),DatabaseRecoveryManager::syncDirectory)
                val receipt=archives.prepare(source.active,creating.target,source.revision,features.recoveryState())
                archives.saveQueuedInputs(receipt.id,"QUEUED_END")
                attempts.prepared(creating,receipt.id,emptyList())
            }
            check(features.schedules.value.single().enabled && features.recoveryBinding()==null)
            if(explicit) {
                val token=recovery.retainedArtifacts().single{it.token.kind==RecoveryArtifactKind.RECOVERY_DATABASE && it.token.id==ready.target}.token
                val preview=recovery.previewAttempt(token);check(preview.sessions==1 && preview.messages==1)
                recovery.resumeAttempt(preview)
            }else {
                // Model process death after atomic pointer publication but before preferences/journal finalization.
                recovery.selection.selectRestored(ready.target,source.revision,ready.sourceFingerprint)
                check(features.schedules.value.single().enabled && attempts.read(ready.id).phase==RecoveryAttemptPhase.PREPARED)
            }
            lateinit var restarted:DatabaseRecoveryManager
            restarted=DatabaseRecoveryManager(isolated,db={reopened?:restarted.choiceForOpen().active.let{name->
                ForgeMindDatabase.build(isolated,name,restarted.factory(name)).also{reopened=it}}},features={features},
                quiesce={"[]"},closeDatabase={reopened?.close()},onBlocked={})
            check(restarted.awaitReady())
            check(attempts.read(ready.id).phase==RecoveryAttemptPhase.COMPLETED && !attempts.pending(ready.target))
            check(features.recoveryBinding()==RecoveryStorageBinding(ready.target,source.revision+1,ready.id))
            check(features.schedules.value.single().let{!it.enabled && it.nextRunAt==0L})
            val message=requireNotNull(reopened!!.messageDao().getMessage("s","m"));check(message.content==body && message.thinking==thinking)
            check(File(privateRoot,"preserved/${ready.forensicId}/${source.active}").readBytes().contentEquals(corrupt))
        }finally {
            original?.close();reopened?.close();prefs.forEach{targetContext.deleteSharedPreferences(it)}
            check(root.canonicalFile.parentFile==targetContext.noBackupFilesDir.canonicalFile);root.deleteRecursively()
        }
    }
}
