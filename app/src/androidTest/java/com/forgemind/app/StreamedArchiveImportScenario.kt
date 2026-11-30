package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import androidx.room.Room
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

/** Compiled now; actual native Room/files/rollback execution requires the integrated emulator APK. */
class StreamedArchiveImportScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart() {
        val result=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")) {"Emulator only"}
            runBlocking(Dispatchers.IO) {
                val prefix="qa-stream-import-${UUID.randomUUID()}";val names=listOf("$prefix-source.db","$prefix-target.db")
                val root=File(targetContext.noBackupFilesDir,prefix).apply{check(mkdirs())}
                fun open(name:String)=Room.databaseBuilder(targetContext,ForgeMindDatabase::class.java,name).addCallback(ForgeMindDatabase.LOSSLESS_STORAGE_CALLBACK).build()
                val source=open(names[0]);val target=open(names[1])
                try {
                    val text="Ответ🚀世界".repeat(100_000)+"ANSWER_END";val thinking="Мысль🧠".repeat(100_000)+"THINKING_END"
                    source.sessionDao().upsert(ChatSessionEntity("s","Source",compactedSummary=text))
                    repeat(130){source.messageDao().upsert(ChatMessageEntity("m${it.toString().padStart(3,'0')}","s",it,"ASSISTANT",if(it==129)text else "Answer $it",if(it==129)thinking else "Reason $it"))}
                    val checkpoint=CompactionCheckpointEntity("checkpoint","s",text,0,0,thinking,100)
                    source.sessionDao().insertCompactionCheckpoint(checkpoint)
                    val snapshot=FileSnapshotEntity("snapshot","s","m129","internal","/synthetic",true,text,thinking,"diff")
                    source.snapshotDao().upsert(snapshot)
                    val archive=File(root,"archive.zip");archive.outputStream().use{ChatArchiveManager(source,File(root,"source-files")).exportFullZip(it)}
                    val manager=ChatArchiveManager(target,File(root,"target-files"));val preview=manager.previewImport(archive)
                    val restored=manager.applyPreview(preview);check(restored.messagesImported==130 && restored.integrityVerified)
                    check(target.messageDao().getMessage("s","m129")!!.content==text && target.messageDao().getMessage("s","m129")!!.thinking==thinking)
                    check(target.archiveCheckpoint("checkpoint")==checkpoint && target.snapshotDao().getById("snapshot")==snapshot)
                    val copyPreview=manager.previewImport(archive,ArchiveImportMode.COPY)
                    val copied=manager.applyPreview(copyPreview);check(copied.messagesImported==130)
                    val sessions=target.sessionDao().getAll();check(sessions.size==2)
                    val copiedSession=sessions.single{it.id!="s"};check(copiedSession.compactedSummary==text)
                    val copiedMessage=target.messageDao().getForSession(copiedSession.id).single{it.orderIndex==129}
                    check(copiedMessage.content==text && copiedMessage.thinking==thinking)
                    check(runCatching{manager.applyPreview(copyPreview)}.isFailure)
                    val before=target.messageDao().getMessage("s","m129")!!
                    target.openHelper.writableDatabase.execSQL("CREATE TRIGGER qa_reject_stream BEFORE INSERT ON chat_messages WHEN NEW.id='m129' BEGIN SELECT RAISE(ABORT,'synthetic late failure'); END")
                    check(runCatching{archive.inputStream().use{manager.importFullZip(it)}}.isFailure)
                    check(target.messageDao().getMessage("s","m129")==before)
                    target.openHelper.writableDatabase.execSQL("DROP TRIGGER qa_reject_stream")
                    check(File(root,"archive_import_staging").listFiles().orEmpty().isEmpty())
                    result.putString("summary","native Room/chunked text RESTORE/COPY/preview/baseline/late-rollback checks passed")
                } finally {source.close();target.close();names.forEach{targetContext.deleteDatabase(it)};root.deleteRecursively()}
            }
            finish(Activity.RESULT_OK,result)
        } catch(error:Throwable){result.putString("error",error.stackTraceToString());finish(Activity.RESULT_CANCELED,result)}
    }
}
