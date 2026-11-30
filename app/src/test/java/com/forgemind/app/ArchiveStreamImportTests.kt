package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.knowledge.KnowledgeArchiveDocument
import com.forgemind.app.data.memory.MemoryScope
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.net.URLClassLoader
import java.util.UUID
import java.util.concurrent.TimeUnit

internal class TestArchiveImportTarget(private val root:File):ArchiveImportTarget {
    val rows=mutableMapOf<ArchiveKind<*>,LinkedHashMap<String,Any>>()
    var writes=0;var commits=0
    var onPut:((ArchiveKind<*>,Any)->Unit)?=null
    var onRead:((ArchiveKind<*>,String,Any?)->Any?)?=null
    var afterCommit:(()->Unit)?=null
    fun <T:Any> seed(kind:ArchiveKind<T>,row:T){rows.getOrPut(kind){linkedMapOf()}[kind.id(row)]=row}
    override suspend fun <T> transaction(block:suspend ()->T):T {
        val before=rows.mapValues{LinkedHashMap(it.value)}
        val result=try {block()}
        catch(error:Throwable){rows.clear();before.forEach{(key,value)->rows[key]=value};throw error}
        commits++;afterCommit?.invoke();return result
    }
    override suspend fun captureState(sink:ArchiveRecordVisitor) {
        fun <T:Any> emit(kind:ArchiveKind<T>){rows[kind].orEmpty().toSortedMap().forEach{(id,_)->kind.deliver(sink,requireNotNull(getDirect(kind,id)))}}
        ArchiveKind.ALL.forEach{emit(it)}
    }
    @Suppress("UNCHECKED_CAST") fun <T:Any> getDirect(kind:ArchiveKind<T>,id:String)=rows[kind]?.get(id) as T?
    @Suppress("UNCHECKED_CAST") override suspend fun <T:Any> get(kind:ArchiveKind<T>,id:String):T? {
        val original=rows[kind]?.get(id);return (onRead?.invoke(kind,id,original)?:original) as T?
    }
    override suspend fun <T:Any> put(kind:ArchiveKind<T>,value:T){onPut?.invoke(kind,value);writes++;seed(kind,value)}
    fun original(hash:String)=File(root,"originals/$hash")
    override suspend fun installOriginal(hash:String,file:File):Boolean {
        val destination=original(hash);val existed=destination.isFile;requireNotNull(destination.parentFile).mkdirs();file.copyTo(destination,overwrite=true);return !existed
    }
    override suspend fun removeUnreferencedOriginal(hash:String) {
        if(rows[ArchiveKind.Knowledge].orEmpty().values.none{(it as KnowledgeArchiveDocument).document.sourceHash==hash})original(hash).delete()
    }
    override suspend fun importDisabledSchedule(task:ScheduledPrompt){if(getDirect(ArchiveKind.Schedules,task.id)==null)seed(ArchiveKind.Schedules,task.copy(enabled=false,nextRunAt=0,lastStatus="Импортировано: отключено",lastError=""))}
}

class ArchiveStreamImportTests {
    @get:Rule val temp=TemporaryFolder()
    private val staging get()=File(temp.root,"staging")
    private val chat get()=File(temp.root,"chat")
    private fun target()=TestArchiveImportTarget(File(temp.root,"target"))
    private fun importer(target:ArchiveImportTarget,sync:(File)->Unit = {})=ArchiveStreamImport(target,staging,chat,sync)
    private fun clean()=assertTrue(staging.listFiles().orEmpty().isEmpty())
    private fun file(bundle:ChatArchiveBundle=ArchiveImportFixtures.bundle(),files:Map<String,ByteArray> = emptyMap())=ArchiveImportFixtures.zip(temp.root,bundle,files)

    @Test fun previewAndRestorePreserveFullTextThinkingAndBaseline()=runBlocking {
        val row=ArchiveImportFixtures.bundle().messages.single().copy(content="Ответ🚀".repeat(50_000)+"ANSWER_END",thinking="思考🧠".repeat(50_000)+"THINKING_END")
        val source=file(ArchiveImportFixtures.bundle().copy(messages=listOf(row)));val target=target();val importer=importer(target)
        val preview=importer.preview(source,ArchiveImportMode.RESTORE,UUID.randomUUID().toString())
        assertEquals(0,target.writes);assertTrue(preview.changes.any{it.kind=="Сообщение" && it.after.contains("SHA-256")})
        val stats=source.inputStream().use{importer.apply(it,preview.baseline,expectedDigest=preview.digest)}
        assertEquals(row,target.getDirect(ArchiveKind.Messages,"m"));assertEquals(1,stats.messagesImported);assertTrue(stats.integrityVerified);clean()
    }
    @Test fun copyUsesNewIdsKeepsProseAndCannotReuseItsNamespace()=runBlocking {
        val source=file();val target=target();val importer=importer(target);val namespace=UUID.randomUUID().toString()
        val preview=importer.preview(source,ArchiveImportMode.COPY,namespace)
        source.inputStream().use{importer.apply(it,preview.baseline,ArchiveImportMode.COPY,namespace,preview.digest)}
        val session=target.rows[ArchiveKind.Sessions]!!.values.single() as ChatSessionEntity
        val message=target.rows[ArchiveKind.Messages]!!.values.single() as ChatMessageEntity
        assertNotEquals("s",session.id);assertEquals(session.id,message.sessionId);assertEquals("Answer🚀",message.content);assertEquals("Thinking🧠",message.thinking)
        val before=target.rows.mapValues{it.value.toMap()};val repeat=runCatching{source.inputStream().use{importer.apply(it,mode=ArchiveImportMode.COPY,namespace=namespace)}}
        assertTrue(repeat.isFailure);assertEquals(before,target.rows);clean()
    }
    @Test fun corruptOrChangedInputCannotStartCanonicalWrites()=runBlocking {
        val source=file();val target=target();val importer=importer(target)
        assertTrue(runCatching{source.inputStream().use{importer.apply(it,expectedDigest="wrong")}}.isFailure)
        assertEquals(0,target.writes);assertEquals(0,target.commits);clean()
        val invalid=ArchiveImportFixtures.zip(temp.root,ArchiveImportFixtures.bundle(),verified=false)
        assertTrue(runCatching{invalid.inputStream().use{importer.apply(it)}}.isFailure);assertEquals(0,target.writes);clean()
    }
    @Test fun changedCurrentHistoryAndDetachedScheduleInvalidatePreview()=runBlocking {
        val source=file();val target=target();val importer=importer(target)
        val preview=importer.preview(source,ArchiveImportMode.RESTORE,UUID.randomUUID().toString())
        val schedule=ScheduledPrompt("detached","another-chat","Task","prompt",dateTime="2027-01-01T00:00:00Z",timeZone="UTC")
        target.seed(ArchiveKind.Schedules,schedule)
        assertTrue(runCatching{source.inputStream().use{importer.apply(it,preview.baseline)}}.isFailure)
        assertNull(target.getDirect(ArchiveKind.Messages,"m"));assertEquals(schedule,target.getDirect(ArchiveKind.Schedules,"detached"));clean()
    }
    @Test fun lateWriteFailureRollsBackEarlierEntitiesAndNewExtractedFiles()=runBlocking {
        val metadata="[{\"id\":\"a\",\"name\":\"file\",\"mimeType\":\"text/plain\",\"localPath\":\"old/file\"}]"
        val data=ArchiveImportFixtures.bundle().let{it.copy(messages=listOf(it.messages.single().copy(attachmentsJson=metadata)),attachmentPaths=mapOf("old/file" to "file.txt"))}
        val source=file(data,mapOf("attachments/file.txt" to "ATTACHMENT".toByteArray()));val target=target()
        val old=ChatSessionEntity("old","Keep");target.seed(ArchiveKind.Sessions,old)
        target.onPut={kind,_->if(kind==ArchiveKind.Messages)throw IOException("late transaction failure")}
        assertTrue(runCatching{source.inputStream().use{importer(target).apply(it)}}.isFailure)
        assertEquals(mapOf("old" to old),target.rows[ArchiveKind.Sessions]);assertTrue(chat.walkTopDown().none{it.isFile});assertTrue(source.isFile);clean()
    }
    @Test fun failedExactVerificationAbortsTheWholeTransaction()=runBlocking {
        val source=file();val target=target();target.onRead={kind,_,value->if(kind==ArchiveKind.Messages && value is ChatMessageEntity)value.copy(thinking="truncated") else value}
        assertTrue(runCatching{source.inputStream().use{importer(target).apply(it)}}.isFailure)
        assertTrue(target.rows.values.all{it.isEmpty()});clean()
    }
    @Test fun foreignMessageOwnerAndForeignMemoryScopeNeverBecomeNewChatMemory()=runBlocking {
        val source=file();val target=target();val old=ChatMessageEntity("m","other",0,"ASSISTANT","private")
        target.seed(ArchiveKind.Messages,old)
        assertTrue(runCatching{source.inputStream().use{importer(target).apply(it)}}.isFailure);assertEquals(old,target.getDirect(ArchiveKind.Messages,"m"))
        val second=target();val privateNote=MemoryNoteEntity("n","GLOBAL","@user-profile",title="Global",content="keep",searchText="keep")
        second.seed(ArchiveKind.Notes,privateNote)
        val incoming=ArchiveImportFixtures.bundle().copy(memoryNotes=listOf(MemoryNoteEntity("n","CHAT","s",chatId="s",title="Chat",content="new",searchText="new")))
        assertTrue(runCatching{file(incoming).inputStream().use{importer(second).apply(it)}}.isFailure)
        assertEquals(privateNote,second.getDirect(ArchiveKind.Notes,"n"));assertNull(second.getDirect(ArchiveKind.Sessions,"s"));clean()
    }
    @Test fun globalExistingWinsAndNewSchedulesRemainDisabled()=runBlocking {
        val old=MemoryNoteEntity("global","GLOBAL","@user-profile",title="Profile",content="keep",searchText="keep")
        val target=target();target.seed(ArchiveKind.Notes,old)
        val schedule=ScheduledPrompt("task","s","Task","prompt",dateTime="2027-01-01T00:00:00Z",timeZone="UTC",enabled=true)
        val data=ArchiveImportFixtures.bundle().copy(memoryNotes=listOf(old.copy(content="incoming")),schedules=listOf(schedule))
        val stats=file(data).inputStream().use{importer(target).apply(it)}
        assertEquals(old,target.getDirect(ArchiveKind.Notes,"global"));assertFalse(target.getDirect(ArchiveKind.Schedules,"task")!!.enabled)
        assertTrue(stats.warnings.any{it.contains("существующая запись памяти")});clean()
    }
    @Test fun cancellationAtCommitRetainsReferencedAttachmentsAndFinishesDisabledSchedules()=runBlocking {
        val metadata="[{\"id\":\"a\",\"name\":\"file\",\"mimeType\":\"text/plain\",\"localPath\":\"old/file\"}]"
        val schedule=ScheduledPrompt("task","s","Task","prompt",dateTime="2027-01-01T00:00:00Z",timeZone="UTC")
        val data=ArchiveImportFixtures.bundle().let{it.copy(messages=listOf(it.messages.single().copy(attachmentsJson=metadata)),attachmentPaths=mapOf("old/file" to "file.txt"),schedules=listOf(schedule))}
        val source=file(data,mapOf("attachments/file.txt" to "ATTACHMENT".toByteArray()));val target=target()
        lateinit var job:Job;target.afterCommit={job.cancel()}
        job=launch(start=CoroutineStart.LAZY){source.inputStream().use{importer(target).apply(it)}};job.start();job.join()
        assertTrue(job.isCancelled);val saved=target.getDirect(ArchiveKind.Messages,"m")!!
        val path=kotlinx.serialization.json.Json.parseToJsonElement(saved.attachmentsJson).let{(it as kotlinx.serialization.json.JsonArray).single() as kotlinx.serialization.json.JsonObject}["localPath"]!!.let{(it as kotlinx.serialization.json.JsonPrimitive).content}
        assertEquals("ATTACHMENT",File(path).readText());assertFalse(target.getDirect(ArchiveKind.Schedules,"task")!!.enabled);clean()
    }
    @Test fun attachmentsCannotOverwriteKnowledgeOriginalsAndSourcesAreDurableBeforeRows()=runBlocking {
        val doc=KnowledgeFixtures.snapshot(scope=MemoryScope.GLOBAL);val hash=doc.document.sourceHash
        val raw=doc.chunks.joinToString(""){it.text}.toByteArray();val relative="knowledge-$hash"
        val metadata="[{\"id\":\"a\",\"name\":\"file\",\"mimeType\":\"text/plain\",\"localPath\":\"old/file\"}]"
        val data=ArchiveImportFixtures.bundle().let{it.copy(messages=listOf(it.messages.single().copy(attachmentsJson=metadata)),
            attachmentPaths=mapOf("old/file" to relative),knowledgeDocuments=listOf(doc))}
        val source=file(data,mapOf("attachments/$relative" to "ATTACHMENT".toByteArray(),"knowledge_sources/$hash" to raw))
        val target=target();var synced=false;target.onPut={_,_->assertTrue(synced)}
        source.inputStream().use{importer(target){synced=true}.apply(it)}
        assertArrayEquals(raw,target.original(hash).readBytes());assertTrue(chat.walkTopDown().filter{it.isFile}.any{it.readText()=="ATTACHMENT"});clean()
    }
    @Test fun rollbackRemovesOnlyNewUnreferencedSourcesAndPreservesPreexistingOrphans()=runBlocking {
        val doc=KnowledgeFixtures.snapshot(scope=MemoryScope.GLOBAL);val bytes=doc.chunks.joinToString(""){it.text}.toByteArray()
        for(existing in listOf(false,true)) {
            val target=target();if(existing){requireNotNull(target.original(doc.document.sourceHash).parentFile).mkdirs();target.original(doc.document.sourceHash).writeBytes(bytes)}
            target.onPut={kind,_->if(kind==ArchiveKind.Messages)throw IOException("late")}
            val source=file(ArchiveImportFixtures.bundle().copy(knowledgeDocuments=listOf(doc)),mapOf("knowledge_sources/${doc.document.sourceHash}" to bytes))
            assertTrue(runCatching{source.inputStream().use{importer(target).apply(it)}}.isFailure)
            assertEquals(existing,target.original(doc.document.sourceHash).isFile);clean()
        }
    }
    @Test fun sourceAndForeignStagingFilesSurviveSuccessfulAndFailedImports()=runBlocking {
        staging.mkdirs();val foreign=File(staging,"foreign").apply{writeText("retain")};val source=file()
        source.inputStream().use{importer(target()).apply(it)}
        assertTrue(source.isFile);assertEquals("retain",foreign.readText());assertEquals(listOf("foreign"),staging.list()!!.toList())
    }
    @Test fun postCommitErrorPreservesReferencedFilesVerifiedZipAndReceipt()=runBlocking {
        val metadata="[{\"id\":\"a\",\"name\":\"file\",\"mimeType\":\"text/plain\",\"localPath\":\"old/file\"}]"
        val data=ArchiveImportFixtures.bundle().let{it.copy(messages=listOf(it.messages.single().copy(attachmentsJson=metadata)),attachmentPaths=mapOf("old/file" to "file.txt"))}
        val source=file(data,mapOf("attachments/file.txt" to "ATTACHMENT".toByteArray()));val target=target()
        target.afterCommit={throw IOException("synthetic uncertain commit return")}
        assertTrue(runCatching{source.inputStream().use{importer(target).apply(it)}}.isFailure)
        assertNotNull(target.getDirect(ArchiveKind.Messages,"m"));assertTrue(chat.walkTopDown().filter{it.isFile}.any{it.readText()=="ATTACHMENT"})
        val retained=staging.listFiles()!!.single{it.extension=="zip"}
        assertTrue(retained.inputStream().use(ArchivePreviewReader::inspectSummary).integrityVerified)
        assertTrue(staging.listFiles()!!.any{it.name.endsWith(".uncertain.json")})
    }
    @Test fun unreadableRollbackOutcomePreservesInputInsteadOfAssumingNoCommit()=runBlocking {
        val source=file();val target=target();target.onPut={kind,_->if(kind==ArchiveKind.Messages) {
            target.onRead={_,_,_->throw IOException("database unreadable")};throw IOException("late IO error")}}
        assertTrue(runCatching{source.inputStream().use{importer(target).apply(it)}}.isFailure)
        assertTrue(target.rows.values.all{it.isEmpty()})
        assertTrue(staging.listFiles()!!.any{it.extension=="zip"});assertTrue(staging.listFiles()!!.any{it.name.endsWith(".uncertain.json")})
    }
    @Test fun completeRestoreCopyAndCurrentHistoryPreviewFitIntoSixtyFourMiBHeap() {
        val paths=linkedSetOf<String>();requireNotNull(System.getProperty("java.class.path")).split(File.pathSeparator).forEach(paths::add)
        var loader:ClassLoader?=javaClass.classLoader
        while(loader!=null){(loader as? URLClassLoader)?.urLs?.filter{it.protocol=="file"}?.forEach{paths+=File(it.toURI()).absolutePath};loader=loader.parent}
        val home=requireNotNull(System.getProperty("java.home"));val java=File(home,"bin/java.exe").let{if(it.isFile)it else File(home,"bin/java")}
        val work=temp.newFolder("heap");val args=File(work,"run.args");val log=File(work,"run.log")
        fun quote(text:String)="\""+text.replace('\\','/').replace("\"","\\\"")+"\""
        args.writeText(listOf("-Xmx64m","-cp",quote(paths.joinToString(File.pathSeparator)),ArchiveImportHeapProbe::class.java.name,quote(work.path)).joinToString("\n"))
        val process=ProcessBuilder(java.path,"@${args.path}").redirectErrorStream(true).redirectOutput(log).start()
        val done=process.waitFor(110,TimeUnit.SECONDS);if(!done)process.destroyForcibly().waitFor(5,TimeUnit.SECONDS)
        val output=log.readText();println(output);assertTrue(output,done);assertEquals(output,0,process.exitValue());assertTrue(output,output.contains("IMPORT_OK"))
    }
}
