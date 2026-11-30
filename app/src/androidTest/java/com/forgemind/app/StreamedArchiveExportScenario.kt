package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import androidx.room.Room
import com.forgemind.app.agent.team.*
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.model.ConversationBranching
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.FilterOutputStream
import java.util.UUID

/** Synthetic isolated native Room test; compile now, execute only with the integrated emulator APK later. */
class StreamedArchiveExportScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?) {super.onCreate(arguments);start()}
    override fun onStart() {
        val result=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")) {"Emulator only"}
            runBlocking(Dispatchers.IO) {
                val prefix="qa-stream-export-${UUID.randomUUID()}";val name="$prefix.db"
                val root=File(targetContext.noBackupFilesDir,prefix).apply{check(mkdirs())}
                val db=Room.databaseBuilder(targetContext,ForgeMindDatabase::class.java,name)
                    .addCallback(ForgeMindDatabase.LOSSLESS_STORAGE_CALLBACK).build()
                try {
                    val fullText="Ответ🚀世界".repeat(100_000)+"ANSWER_END"
                    val fullThinking="Мысль🧠".repeat(100_000)+"THINKING_END"
                    db.folderDao().upsert(ChatFolderEntity("f","Parent"))
                    db.assistantDao().insert(AssistantProfileEntity("a","Root profile",instructions="Root instructions"))
                    db.assistantDao().insert(AssistantProfileEntity("b","Child profile",instructions="Child instructions"))
                    for(id in listOf("root","child","outside"))db.sessionDao().upsert(ChatSessionEntity(id,id,folderId="f",
                        assistantId=if(id=="child")"b" else "a",compactedSummary=if(id=="root")fullText else ""))
                    repeat(130){i->db.messageDao().upsert(ChatMessageEntity("m${i.toString().padStart(3,'0')}","root",i,"ASSISTANT",
                        if(i==129)fullText else "Answer $i",if(i==129)fullThinking else "Reason $i"))}
                    db.messageDao().upsert(ChatMessageEntity("outside","outside",0,"USER","PRIVATE_OUTSIDE"))
                    db.messageDao().upsert(ChatMessageEntity("child-answer","child",1,"ASSISTANT","CHILD_END"))
                    val link=AgentTeamRecord(groupId="group",parentSessionId="root",parentMessageId="m000",parentRunId="run",
                        childSessionId="child",answerMessageId="child-answer",role="Review",providerId="p",modelId="m",createdAt=0)
                    db.messageDao().upsert(ChatMessageEntity(AgentTeamPolicy.metadataId("child"),"child",0,"SYSTEM",
                        AgentTeamPolicy.json.encodeToString(link),toolName=AgentTeamPolicy.RECORD_TOOL,toolCallId="root",parentMessageId=ConversationBranching.ROOT_KEY))
                    for(id in listOf("root","child","outside"))db.memoryDao().insert(MemoryNoteEntity("note-$id","CHAT",id,
                        chatId=id,title="Note $id",content="MEMORY_$id",searchText="memory"))
                    db.memoryDao().insert(MemoryNoteEntity("global","GLOBAL","@user-profile",title="Profile",content="GLOBAL_MEMORY",searchText="profile"))
                    val checkpoint=CompactionCheckpointEntity("checkpoint","root",fullText,0,0,fullThinking,100)
                    db.sessionDao().insertCompactionCheckpoint(checkpoint)
                    val snapshot=FileSnapshotEntity("snapshot","root","m129","internal","/synthetic",true,fullText,fullThinking,"diff")
                    db.snapshotDao().upsert(snapshot)
                    val manager=ChatArchiveManager(db,File(root,"chat_files"))
                    val output=File(root,"selected.zip");var concurrentWrite=false
                    output.outputStream().use { raw ->
                        manager.exportFullZip(object:FilterOutputStream(raw) {
                            override fun write(buffer:ByteArray,offset:Int,length:Int) {
                                if(!concurrentWrite) {
                                    concurrentWrite=true;check(!db.inTransaction())
                                    runBlocking(Dispatchers.IO) {withTimeout(5000) {
                                        db.messageDao().upsert(ChatMessageEntity("during-zip","root",999,"USER","AFTER_SNAPSHOT"))
                                    }}
                                }
                                out.write(buffer,offset,length)
                            }
                        },setOf("root"))
                    }
                    check(concurrentWrite)
                    val captured=output.inputStream().use(ArchivePreviewReader::inspectDetailed).bundle
                    check(captured.sessions.map{it.id}.toSet()==setOf("root","child"))
                    check(captured.messages.none{it.id=="outside" || it.id=="during-zip"})
                    check(captured.messages.single{it.id=="m129"}.content==fullText && captured.messages.single{it.id=="m129"}.thinking==fullThinking)
                    check(captured.compactionCheckpoints.single()==checkpoint && captured.snapshots.single()==snapshot)
                    check(captured.memoryNotes.map{it.id}.toSet()==setOf("note-root","note-child"))
                    check(captured.assistants.map{it.id}.toSet()==setOf("a","b"))
                    val child=File(root,"child.zip");child.outputStream().use{manager.exportFullZip(it,setOf("child"))}
                    val childBundle=child.inputStream().use(ArchivePreviewReader::inspectDetailed).bundle
                    check(childBundle.sessions.map{it.id}==listOf("child") && childBundle.memoryNotes.map{it.id}==listOf("note-child"))
                    val full=File(root,"all.zip");full.outputStream().use{manager.exportFullZip(it)}
                    val all=full.inputStream().use(ArchivePreviewReader::inspectDetailed).bundle
                    check(all.memoryNotes.any{it.id=="global"} && all.messages.any{it.id=="outside"} && all.messages.any{it.id=="during-zip"})
                    check(File(root,"archive_export_staging").listFiles().orEmpty().isEmpty())
                    result.putString("summary","native Room pages/chunked fields/selection/descendants/scoped memory/ZIP outside transaction passed")
                } finally {db.close();targetContext.deleteDatabase(name);root.deleteRecursively()}
            }
            finish(Activity.RESULT_OK,result)
        } catch(error:Throwable) {result.putString("error",error.stackTraceToString());finish(Activity.RESULT_CANCELED,result)}
    }
}
