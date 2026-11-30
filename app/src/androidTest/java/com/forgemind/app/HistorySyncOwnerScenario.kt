package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.forgemind.app.data.config.*
import com.forgemind.app.data.credentials.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.prefs.*
import com.forgemind.app.data.recovery.*
import com.forgemind.app.data.skills.*
import com.forgemind.app.data.sync.*
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

/** Real isolated Room/selection/journal path. Compiled only; emulator execution requires a later
 * explicit runtime pass. Never opens the production app's database or stops a Termux service.
 */
class HistorySyncOwnerScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")){"Synthetic owner recovery: emulator only"}
            runBlocking(Dispatchers.IO){runCase(false);runCase(true);runCase(false,true);runCase(true,true)}
            report.putBoolean("healthy_history_owner_restore",true)
            report.putBoolean("stale_baseline_refused",true)
            report.putBoolean("failed_candidate_keeps_original",true)
            report.putBoolean("blocked_sync_owner_restore_and_scoped_open",true)
            finish(Activity.RESULT_OK,report)
        }catch(error:Throwable){report.putString("failure",error.stackTraceToString());finish(Activity.RESULT_CANCELED,report)}
    }
    private suspend fun runCase(failCandidate:Boolean,blockedSync:Boolean=false) {
        val id="qa-owner-history-"+UUID.randomUUID();val root=File(targetContext.noBackupFilesDir,id).apply{check(mkdirs())}
        val context=object:ContextWrapper(targetContext) {
            override fun getApplicationContext():Context=this
            override fun getApplicationInfo()=ApplicationInfo(super.getApplicationInfo()).apply{dataDir=root.absolutePath}
            override fun getFilesDir()=File(root,"files").apply{mkdirs()}
            override fun getCacheDir()=File(root,"cache").apply{mkdirs()}
            override fun getNoBackupFilesDir()=File(root,"noBackup").apply{mkdirs()}
            override fun getDatabasePath(name:String)=File(root,"databases/$name").apply{parentFile?.mkdirs()}
            override fun getSharedPreferences(name:String,mode:Int)=targetContext.getSharedPreferences("$id-$name",mode)
        }
        val dataScope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        val dataFile=File(context.filesDir,"datastore/owner.preferences_pb").apply{parentFile!!.mkdirs()}
        check(dataFile.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()))
        val settings=SettingsRepository(context,PreferenceDataStoreFactory.create(scope=dataScope,produceFile={dataFile}))
        try {
        settings.loadAll();val gate=AndroidConfigurationStore.gate(context)
        val vault=CredentialVault(AndroidCredentialBackend(context));val skills=SkillRepository(FileSkillBackend(File(context.filesDir,"skills/library.json"),gate))
        val features=ConversationFeatureStore(context);var opened:ForgeMindDatabase?=null
        lateinit var recovery:DatabaseRecoveryManager
        fun database():ForgeMindDatabase=opened?:recovery.choiceForOpen().active.let{name->
            ForgeMindDatabase.build(context,name,recovery.factory(name)).also{opened=it}}
        val configuration=ConfigurationRecoveryManager(context,::database,{recovery},{settings},{vault},{skills})
        var maintenance=false;var quiesces=0
        fun manager()=DatabaseRecoveryManager(context,::database,{features},{quiesces++;"[]"},{opened?.close();opened=null},{},
            configurationStartup={configuration.startup()},configurationRecovery={configuration},ownerMaintenance={action->
                check(!maintenance);maintenance=true;try{action()}finally{maintenance=false}})
        recovery=manager();check(recovery.awaitReady());var seed=database()
        seed.sessionDao().upsert(ChatSessionEntity("current","Current history",createdAt=1,updatedAt=1))
        seed.messageDao().upsert(ChatMessageEntity("current-m","current",0,"ASSISTANT","CURRENT_BODY_END","CURRENT_THINK_END",createdAt=1))
        val mcp=McpServerEntity("owner-mcp","Current MCP",endpoint="https://example.invalid/mcp",headersJson="{\"X-Owner\":\"LOCAL_ONLY\"}",enabled=false)
        val ssh=SshProfileEntity("owner-ssh","Current SSH",password="LOCAL_ONLY",enabled=false)
        seed.mcpServerDao().upsert(mcp);seed.sshProfileDao().upsert(ssh)
        features.grant(ToolGrant("current","safe-read","owner-approved"))
        features.saveSchedule(ScheduledPrompt("old-task","current","Old","NEVER_EXECUTE","once","2099-01-01T00:00:00Z","UTC",enabled=true))
        val beforeSettings=settings.exportPortableSettings()
        val body="Ответ世界🙂".repeat(50000)+"ANSWER_END";val thinking="Размышления🧠".repeat(50000)+"THINKING_END"
        val workspace=UUID.randomUUID().toString();val blob=File(root,"owner-original.bin").also{it.writeText("BLOB_END")}
        val hash=HistorySyncHashes.file(blob)
        val oldJournalKey=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()})
        val oldJournalRoot=File(root,"retained-synchronization/schedules")
        val oldJournal=HistorySyncScheduleJournal(oldJournalRoot,workspace,"b".repeat(64),oldJournalKey,{})
        val oldIntent=HistorySyncScheduleIntent(id=UUID.randomUUID().toString(),workspace=workspace,binding="b".repeat(64),
            beforeDatabase="a".repeat(64),afterDatabase="c".repeat(64),expectedLocal="d".repeat(64),before=features.schedules.value,after=emptyList())
        oldJournal.prepare(oldIntent)
        val oldIntentBytes=oldJournalRoot.listFiles()!!.associate{it.name to it.readBytes().toList()}
        if(blockedSync) {
            recovery.blockHistorySync()
            // A queued Room invalidation must be denied without killing this recovery process.
            delay(150)
            seed.close();opened=null
            val name=recovery.selection.read().active;val forbidden=ForgeMindDatabase.build(context,name,recovery.factory(name))
            try{try{forbidden.openHelper.writableDatabase;error("Unscoped blocked open accepted")}
                catch(error:IllegalStateException){check(error.message!="Unscoped blocked open accepted")}}
            finally{forbidden.close()}
            recovery.historyOwnerBaseline();seed=database()
        }
        val attachments="[{\"id\":\"a\",\"name\":\"original.bin\",\"mimeType\":\"application/octet-stream\",\"localPath\":\"blob:$hash\",\"future\":\"KEEP_METADATA_END\"}]"
        HistorySyncSnapshot.capture(workspace,context.cacheDir,mapOf(hash to blob)){sink->
            sink.session(ChatSessionEntity("s","Retained history",createdAt=1,updatedAt=1))
            sink.message(ChatMessageEntity("m","s",0,"ASSISTANT",body,thinking,attachmentsJson=attachments,createdAt=1))
            sink.schedule(HistorySyncSchedulePolicy.wire(ScheduledPrompt("imported-task","s","Imported","DO_NOT_RUN","once","2099-01-01T00:00:00Z","UTC")))
        }.use{snapshot->
            val archive=File(root,"history.zip");HistorySyncSnapshotArchive.write(snapshot,context.cacheDir,archive)
            val preview=recovery.ownerArchivePreview(archive);val baseline=recovery.historyOwnerBaseline()
            suspend fun change(){seed.messageDao().upsert(seed.messageDao().getMessage("current","current-m")!!.copy(content="CHANGED_CURRENT_END"))}
            if(blockedSync)recovery.allowHistorySyncOpen{change()}else change()
            val pointer=recovery.selection.rawFingerprint()
            try{recovery.restoreHistoryByOwner(preview,baseline){error("Stale callback executed")};error("Stale overwrite accepted")}
            catch(error:IllegalStateException){check(error.message!="Stale overwrite accepted" && error.message!="Stale callback executed")}
            check(recovery.state.value.phase==(if(blockedSync)StoragePhase.BLOCKED else StoragePhase.READY) && recovery.selection.rawFingerprint()==pointer)
            if(blockedSync)check(recovery.state.value.problem==StorageProblem.HISTORY_SYNC)
            val fresh=recovery.historyOwnerBaseline();val original=recovery.selection.read()
            if(failCandidate) {
                try{recovery.restoreHistoryByOwner(preview,fresh){check(maintenance!=blockedSync);error("Synthetic candidate failure")};error("Failed candidate selected")}
                catch(error:IllegalStateException){check(error.message=="Synthetic candidate failure")}
                check(recovery.selection.read()==original && recovery.state.value.problem==StorageProblem.OWNER_RESTORE)
                check(context.getDatabasePath(original.active).isFile)
                check(!File(context.noBackupFilesDir,"storage-recovery/${original.active}.blocked").exists())
                check(!gate.frozen && !features.historySyncScheduleGate.frozen)
                recovery=manager();check(recovery.awaitReady())
                check(database().messageDao().getMessage("current","current-m")!!.content=="CHANGED_CURRENT_END")
            }else {
                val receipt=recovery.restoreHistoryByOwner(preview,fresh){candidate->check(maintenance!=blockedSync);HistorySyncSnapshotArchive.prepareCandidate(context,candidate,snapshot)}
                check(recovery.state.value.phase==StoragePhase.SWITCHED && recovery.selection.read().active!=original.active)
                check(File(context.noBackupFilesDir,"storage-recovery/preserved/$receipt/${original.active}").isFile)
                check(!gate.frozen && !features.historySyncScheduleGate.frozen)
                recovery=manager();check(recovery.awaitReady());val restored=database()
                val message=checkNotNull(restored.messageDao().getMessage("s","m"))
                check(message.content==body && message.thinking==thinking && message.attachmentsJson.contains("KEEP_METADATA_END"))
                check(restored.sessionDao().getById("current")==null)
                check(restored.mcpServerDao().getById(mcp.id)==mcp && restored.sshProfileDao().getById(ssh.id)==ssh)
                check(settings.exportPortableSettings()==beforeSettings && features.allowed("current","safe-read","owner-approved"))
                check(features.schedules.value.single().id=="imported-task" && !features.schedules.value.single().enabled)
            }
            preview.file.delete();check(archive.isFile && blob.readText()=="BLOB_END")
        }
        check(quiesces>0 && oldJournal.current()==oldIntent)
        check(oldJournalBytes(oldJournalRoot)==oldIntentBytes);oldJournalKey.close()
        opened?.close()
        }finally{dataScope.coroutineContext[Job]?.cancelAndJoin()}
    }
    private fun oldJournalBytes(root:File)=root.listFiles()!!.associate{it.name to it.readBytes().toList()}
}
