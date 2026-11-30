package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.room.withTransaction
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.knowledge.*
import com.forgemind.app.data.memory.MemoryPolicy
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.sync.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

/** Real isolated Room/file/crypto adapters, source compilation only. No production job/keys/services.
 * Uses actual FeatureStore preferences and the production schedule journal/coordinator.
 */
class HistorySyncScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")){"Synthetic sync: emulator only"}
            runBlocking(Dispatchers.IO){runCase()}
            report.putBoolean("real_room_lossless_sync_adapter",true)
            report.putBoolean("scope_transfer_rejected",true)
            report.putBoolean("actual_encrypted_cursor",true)
            finish(Activity.RESULT_OK,report)
        }catch(error:Throwable){report.putString("failure",error.stackTraceToString());finish(Activity.RESULT_CANCELED,report)}
    }
    private suspend fun runCase() {
        val id="qa-history-sync-"+UUID.randomUUID()
        val root=File(targetContext.noBackupFilesDir,id).apply{check(mkdirs())}
        val isolated=object:ContextWrapper(targetContext) {
            override fun getApplicationContext():Context=this
            override fun getApplicationInfo()=ApplicationInfo(super.getApplicationInfo()).apply{dataDir=root.absolutePath}
            override fun getFilesDir()=File(root,"files").apply{mkdirs()}
            override fun getCacheDir()=File(root,"cache").apply{mkdirs()}
            override fun getNoBackupFilesDir()=File(root,"noBackup").apply{mkdirs()}
            override fun getDatabasePath(name:String)=File(root,"databases/"+name).apply{parentFile?.mkdirs()}
            override fun getSharedPreferences(name:String,mode:Int)=targetContext.getSharedPreferences(id+"-"+name,mode)
        }
        val workspace=UUID.randomUUID().toString();val scratch=isolated.cacheDir
        val db=ForgeMindDatabase.build(isolated)
        val scheduleKey=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()})
        try {
            db.sessionDao().upsert(ChatSessionEntity("s","One",createdAt=1,updatedAt=1))
            db.sessionDao().upsert(ChatSessionEntity("other","Two",createdAt=1,updatedAt=1))
            val original=File(isolated.filesDir,"chat_files/synthetic.bin").apply{parentFile!!.mkdirs();writeText("BLOB_END")}
            val fields=Json.encodeToJsonElement(ChatAttachment.serializer(),ChatAttachment("a","same.bin","application/octet-stream",original.path)).jsonObject
            val attachment=JsonArray(listOf(JsonObject(fields+("future_metadata" to JsonPrimitive("KEEP_METADATA_END"))))).toString()
            val content="Ответ世界🙂".repeat(40000)+"CONTENT_END";val thinking="Мысли🧠".repeat(40000)+"THINK_END"
            db.messageDao().upsert(ChatMessageEntity("m","s",0,"ASSISTANT",content,thinking,attachmentsJson=attachment,createdAt=1))
            val note=MemoryNoteEntity("note","CHAT","s",chatId="s",title="Scoped",content="CHAT_ONLY",
                searchText=MemoryPolicy.normalize("Scoped\nCHAT_ONLY"),createdAt=1,updatedAt=1)
            db.memoryDao().insert(note)
            db.memoryDao().insert(MemoryNoteEntity("global","GLOBAL","@user-profile",title="Owner",content="GLOBAL_ONLY",
                searchText=MemoryPolicy.normalize("Owner\nGLOBAL_ONLY"),createdAt=1,updatedAt=1))
            val features=com.forgemind.app.data.prefs.ConversationFeatureStore(isolated)
            val localTask=com.forgemind.app.scheduling.ScheduledPrompt("local","s","Local","OWNER_APPROVED","once","2099-01-01T00:00:00Z","UTC",enabled=true)
            features.saveSchedule(localTask)
            features.grant(com.forgemind.app.data.prefs.ToolGrant("s","safe-read","f"))
            val journal=HistorySyncScheduleJournal(File(isolated.noBackupFilesDir,"schedule-journal"),workspace,"a".repeat(64),scheduleKey,
                com.forgemind.app.data.recovery.DatabaseRecoveryManager::syncDirectory)
            lateinit var target:RoomHistorySyncTarget
            var blocked=false
            val coordinator=HistorySyncScheduleCoordinator(journal,HistorySyncFeatureSchedules(features),
                {target.databaseFingerprint()},{"a".repeat(64)},{action->db.withTransaction{action()}},{blocked=true})
            val external=object:HistorySyncExternalCommit by coordinator {
                override suspend fun apply(expected:HistorySyncScheduleCapture,desired:List<com.forgemind.app.scheduling.ScheduledPrompt>,
                    change:HistorySyncDatabaseChange,database:suspend ()->Unit) {
                    coordinator.apply(expected,desired,change) {
                        check(!features.canRunSchedule("local"))
                        check(!features.claimRun(com.forgemind.app.scheduling.ScheduledRun("blocked","local")))
                        database()
                    }
                }
            }
            target=RoomHistorySyncTarget(isolated,db,KnowledgeRepository(db,KnowledgeSourceStore(File(isolated.filesDir,"knowledge_sources"))),
                workspace,scratch,external,{},maintenance={it()})
            fun copy(source:HistorySyncSnapshot,body:String?=null,moveNote:Boolean=false,addSchedule:Boolean=false)=HistorySyncSnapshot.capture(workspace,scratch,source.blobs){sink->
                fun <T:Any> add(kind:ArchiveKind<T>) {for(row in source.rows(kind)) {
                    @Suppress("UNCHECKED_CAST")
                    val changed=when {
                        kind==ArchiveKind.Messages && body!=null->(row as ChatMessageEntity).copy(content=body) as T
                        kind==ArchiveKind.Notes && moveNote && (row as MemoryNoteEntity).id=="note"->(row as MemoryNoteEntity).copy(scopeKey="other",chatId="other") as T
                        else->row
                    }
                    sink.accept(kind,changed)
                }}
                ArchiveKind.ALL.forEach{add(it)}
                if(addSchedule)sink.schedule(HistorySyncSchedulePolicy.wire(com.forgemind.app.scheduling.ScheduledPrompt(
                    "remote","s","Remote","DO_NOT_RUN","once","2099-01-01T00:00:00Z","UTC")))
            }
            target.capture().use{before->
                copy(before,body=content+"AFTER_END",addSchedule=true).use{desired->
                    target.apply(before.fingerprint(),desired)
                    target.capture().use{check(it.index()==desired.index())}
                    check(features.canRunSchedule("local") && !features.canRunSchedule("remote"))
                    check(features.allowed("s","safe-read","f"))
                    check(!blocked && journal.status()!!.phase==HistorySyncSchedulePhase.COMPLETE)
                    check(!features.historySyncScheduleGate.frozen)
                    val actual=checkNotNull(db.messageDao().getMessage("s","m"))
                    check(actual.content.endsWith("AFTER_END") && actual.thinking==thinking)
                    check(actual.attachmentsJson.contains("KEEP_METADATA_END") && original.readText()=="BLOB_END")
                    val file=File(scratch,"cursor-input.zip");desired.write(file)
                    HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()}).use{key->
                        val cursor=HistorySyncFileCursor(File(isolated.noBackupFilesDir,"sync"),scratch,workspace,"a".repeat(64),key,{})
                        check(cursor.load()==null)
                        val ref=HistorySyncRevisionRef(HistorySyncObjectRef(UUID.randomUUID().toString()+".revision","b".repeat(64),100),0)
                        cursor.retainLocalSnapshot(file);cursor.commit(ref,file)
                        val loaded=checkNotNull(cursor.load());check(loaded.revision==ref);loaded.snapshot.use{check(it.index()==desired.index())}
                    }
                    file.delete()
                }
            }
            target.capture().use{before->copy(before,moveNote=true).use{wrong->
                try{target.apply(before.fingerprint(),wrong);error("Scope transfer accepted")}catch(error:IllegalStateException){check(error.message!="Scope transfer accepted")}
                check(db.memoryDao().note("note")!!.chatId=="s" && db.memoryDao().note("global")!!.content=="GLOBAL_ONLY")
            }}
            target.capture().use{before->copy(before,body="STALE_REMOTE").use{stale->
                db.messageDao().upsert(db.messageDao().getMessage("s","m")!!.copy(content="NEW_LOCAL_END"))
                try{target.apply(before.fingerprint(),stale);error("Stale overwrite accepted")}catch(error:IllegalStateException){check(error.message!="Stale overwrite accepted")}
                check(db.messageDao().getMessage("s","m")!!.content=="NEW_LOCAL_END")
            }}
        }finally{scheduleKey.close();db.close()}
        // Keep only isolated evidence. No actual process-death/Keystore/SAF/phone/server claim.
    }
}
