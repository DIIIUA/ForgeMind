package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.backup.LocalBackupRepository
import com.forgemind.app.data.db.*
import com.forgemind.app.data.memory.MemoryScope
import com.forgemind.app.data.usage.UsageAttemptRecord
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

class ArchiveStreamExportTests {
    @get:Rule val temp=TemporaryFolder()
    private val staging get()=File(temp.root,"staging")
    private fun bundle()=ChatArchiveBundle(exportedAt=0,sessions=listOf(ChatSessionEntity("s","Chat",createdAt=0,updatedAt=0)),
        messages=listOf(ChatMessageEntity("m","s",0,"ASSISTANT","Answer🚀","Reason🧠",createdAt=0)))
    private fun source(bundle:ChatArchiveBundle)=ArchiveExportSource { sink ->
        bundle.folders.forEach(sink::folder);bundle.sessions.forEach(sink::session);bundle.messages.forEach(sink::message)
        bundle.compactionCheckpoints.forEach(sink::checkpoint);bundle.assistants.forEach(sink::assistant)
        bundle.memoryNotes.forEach(sink::note);bundle.memoryProposals.forEach(sink::proposal);bundle.schedules.forEach(sink::schedule)
        bundle.snapshots.forEach(sink::snapshot);bundle.knowledgeDocuments.forEach(sink::knowledge);bundle.usageAttempts.forEach(sink::usage)
    }
    private suspend fun export(value:ChatArchiveBundle=bundle(),original:(String,Int)->File? = {_,_->null}):Pair<ByteArray,ArchiveImportStats> {
        val bytes=ByteArrayOutputStream();val stats=ArchiveStreamExporter(staging,source(value),original).export(bytes)
        return bytes.toByteArray() to stats
    }
    private fun entries(bytes:ByteArray)=linkedMapOf<String,String>().also { result ->
        ZipInputStream(bytes.inputStream()).use { zip ->while(true) {val entry=zip.nextEntry?:break
            result[entry.name]=zip.readBytes().decodeToString();zip.closeEntry()}}
    }
    private fun clean()=assertTrue(staging.listFiles().orEmpty().isEmpty())

    @Test fun everyArchiveEntityKindAndFullManagedTextSurvives()=runBlocking {
        val knowledge=KnowledgeFixtures.snapshot(scope=MemoryScope.GLOBAL)
        val original=File(temp.root,"original.txt").apply{writeText(knowledge.chunks.joinToString(""){it.text})}
        val base=bundle();val data=base.copy(folders=listOf(ChatFolderEntity("f","Folder")),
            sessions=listOf(base.sessions.single().copy(folderId="f",assistantId="a",compactedSummary="saved summary")),
            assistants=listOf(AssistantProfileEntity("a","Assistant",instructions="profile instructions")),
            memoryNotes=listOf(MemoryNoteEntity("n","CHAT","s",chatId="s",title="Note",content="original memory",searchText="original memory")),
            memoryProposals=listOf(MemoryProposalEntity("p","s","UPDATE","CHAT","s",targetNoteId="n",title="Proposed",content="new memory",previousContent="original memory")),
            compactionCheckpoints=listOf(CompactionCheckpointEntity("c","s","before",0,0,"after",1)),
            snapshots=listOf(FileSnapshotEntity("file","s","m","internal","/synthetic",true,"previous","new","diff")),
            schedules=listOf(ScheduledPrompt("schedule","s","Task","prompt",dateTime="2027-01-01T10:00:00Z",timeZone="UTC")),
            knowledgeDocuments=listOf(knowledge),usageAttempts=listOf(UsageAttemptRecord("usage",sessionId="s",startedAt=0)))
        val (zip,stats)=export(data){hash,_->if(hash==knowledge.document.sourceHash)original else null}
        val restored=ArchivePreviewReader.inspectDetailed(zip.inputStream())
        assertEquals(data,restored.bundle.copy(exportedAt=0));assertTrue(restored.integrityVerified)
        assertEquals(1,stats.sessionsImported);assertEquals(1,stats.messagesImported);assertEquals(1,stats.filesRestored);clean()
    }
    @Test fun sourceMayDeliverMessagesBeforeSessionsWithoutLosingReferences()=runBlocking {
        val bytes=ByteArrayOutputStream()
        ArchiveStreamExporter(staging,ArchiveExportSource {sink->bundle().messages.forEach(sink::message);bundle().sessions.forEach(sink::session)}).export(bytes)
        assertEquals(1,ArchivePreviewReader.inspectSummary(bytes.toByteArray().inputStream()).messages);clean()
    }
    @Test fun manifestPreservesAllBranchesWhileMarkdownContainsOnlySelectedBranch()=runBlocking {
        val base=bundle();val data=base.copy(sessions=listOf(base.sessions.single().copy(branchSelectionsJson="{\"u\":\"a\"}")),messages=listOf(
            ChatMessageEntity("u","s",0,"USER","question",createdAt=0),
            ChatMessageEntity("a","s",1,"ASSISTANT","SELECTED_ANSWER",parentMessageId="u",createdAt=1),
            ChatMessageEntity("b","s",1,"ASSISTANT","OTHER_BRANCH",parentMessageId="u",createdAt=2)))
        val bytes=export(data).first;val md=entries(bytes).filterKeys{it.startsWith("chats_markdown/")}.values.single()
        assertTrue(md.contains("SELECTED_ANSWER"));assertFalse(md.contains("OTHER_BRANCH"))
        assertEquals(data.messages,ArchivePreviewReader.inspectDetailed(bytes.inputStream()).bundle.messages);clean()
    }
    @Test fun markdownIncludesSummaryRolesThinkingAndCompleteAnswer()=runBlocking {
        val data=bundle().let{it.copy(sessions=listOf(it.sessions.single().copy(compactedSummary="SUMMARY_END")),messages=it.messages+ChatMessageEntity("t","s",1,"TOOL","TOOL_END",toolName="tool",createdAt=1))}
        val md=entries(export(data).first).filterKeys{it.startsWith("chats_markdown/")}.values.single()
        assertTrue(md.startsWith("# Chat\n\n- **Провайдер:** openrouter\n"));assertTrue(md.contains("## Сжатая память диалога\nSUMMARY_END\n"))
        assertTrue(md.contains("<details><summary>Ход мыслей</summary>\n\nReason🧠\n</details>\n\nAnswer🚀\n\n"))
        assertTrue(md.contains("🛠 Инструмент (tool)"));assertTrue(md.endsWith("TOOL_END\n\n"));clean()
    }
    @Test fun noZipBytesAreWrittenUntilCaptureReturnsAndRowsAreFrozen()=runBlocking {
        var capturing=false;var text="original";val bytes=ByteArrayOutputStream()
        val output=object:FilterOutputStream(bytes) {
            override fun write(b:ByteArray,off:Int,len:Int){assertFalse(capturing);text="changed after snapshot";out.write(b,off,len)}
        }
        ArchiveStreamExporter(staging,ArchiveExportSource {sink->capturing=true
            bundle().sessions.forEach(sink::session);sink.message(bundle().messages.single().copy(content=text));capturing=false
        }).export(output)
        assertEquals("original",ArchivePreviewReader.inspectDetailed(bytes.toByteArray().inputStream()).bundle.messages.single().content);clean()
    }
    @Test fun longUnicodeThinkingAndFutureToolAttachmentMetadataRemainExact()=runBlocking {
        val message=bundle().messages.single().copy(content="Текст🚀\u0000".repeat(60_000)+"ANSWER_END",thinking="思考🧠".repeat(60_000)+"THINKING_END",
            toolCardsJson="[{\"future\":\"unmodified\"}]",attachmentsJson="[{\"id\":\"missing\",\"name\":\"Photo\",\"mimeType\":\"image/png\",\"localPath\":\"not-present\",\"future\":{\"raw\":\"EXACT\"}}]")
        val (zip,stats)=export(bundle().copy(messages=listOf(message)))
        assertEquals(message,ArchivePreviewReader.inspectDetailed(zip.inputStream()).bundle.messages.single())
        assertEquals(1,stats.warnings.size);clean()
    }
    @Test fun sameNamedAttachmentsFromDifferentDirectoriesRemainDifferent()=runBlocking {
        val one=temp.newFolder("one").resolve("same.txt").apply{writeText("first")}
        val two=temp.newFolder("two").resolve("same.txt").apply{writeText("second")}
        fun metadata(id:String,file:File)="{\"id\":\"$id\",\"name\":\"same.txt\",\"mimeType\":\"text/plain\",\"localPath\":${kotlinx.serialization.json.Json.encodeToString(kotlinx.serialization.serializer<String>(),file.path)}}"
        val data=bundle().copy(messages=listOf(bundle().messages.single().copy(attachmentsJson="[${metadata("one",one)},${metadata("two",two)}]")))
        val bytes=export(data).first;val content=entries(bytes).filterKeys{it.startsWith("attachments/")}
        assertEquals(setOf("first","second"),content.values.toSet());assertEquals(2,ArchivePreviewReader.inspectSummary(bytes.inputStream()).attachments);clean()
    }
    @Test fun missingOriginalHasExplicitWarningAndIndexedTextRemains()=runBlocking {
        val data=bundle().copy(knowledgeDocuments=listOf(KnowledgeFixtures.snapshot(scope=MemoryScope.GLOBAL)))
        val (zip,stats)=export(data);val restored=ArchivePreviewReader.inspectDetailed(zip.inputStream())
        assertEquals(data.knowledgeDocuments,restored.bundle.knowledgeDocuments);assertEquals(1,restored.bundle.missingKnowledgeSources.size)
        assertEquals(1,stats.warnings.size);clean()
    }
    @Test fun changedKnowledgeOriginalAbortsBeforeIntegrityCompletion()=runBlocking {
        val doc=KnowledgeFixtures.snapshot(scope=MemoryScope.GLOBAL);val wrong=File(temp.root,"wrong").apply{writeText("changed")}
        assertTrue(runCatching {export(bundle().copy(knowledgeDocuments=listOf(doc))){_,_->wrong}}.isFailure);clean()
    }
    @Test fun captureCancellationCleansOnlyThisInvocation()=runBlocking {
        staging.mkdirs();val foreign=File(staging,"foreign.txt").apply{writeText("retain")}
        val failure=runCatching {ArchiveStreamExporter(staging,ArchiveExportSource {sink->bundle().sessions.forEach(sink::session);throw CancellationException("stop")}).export(ByteArrayOutputStream())}.exceptionOrNull()
        assertTrue(failure is CancellationException);assertEquals(listOf("foreign.txt"),staging.list()!!.toList());assertEquals("retain",foreign.readText())
    }
    @Test fun zipCancellationAndOutputIoFailurePropagateAndCleanSpools()=runBlocking {
        for(cancel in listOf(true,false)) {
            val failure=runCatching {ArchiveStreamExporter(staging,source(bundle())).export(object:OutputStream(){
                override fun write(value:Int){if(cancel)throw CancellationException("stop") else throw IOException("synthetic disk failure")}
            })}.exceptionOrNull()
            assertTrue(if(cancel)failure is CancellationException else failure is IOException);clean()
        }
    }
    @Test fun invalidAttachmentMetadataCannotProduceAnApparentlyCompleteCopy()=runBlocking {
        val bytes=ByteArrayOutputStream()
        assertTrue(runCatching{ArchiveStreamExporter(staging,source(bundle().copy(messages=listOf(bundle().messages.single().copy(attachmentsJson="broken"))))).export(bytes)}.isFailure)
        assertEquals(0,bytes.size());clean()
    }
    @Test fun duplicateSessionOrMessageIdentifiersAbortCapture()=runBlocking {
        for(data in listOf(bundle().copy(sessions=bundle().sessions+bundle().sessions),bundle().copy(messages=bundle().messages+bundle().messages))) {
            assertTrue(runCatching{export(data)}.isFailure);clean()
        }
    }
    @Test fun failedNewExporterDoesNotRotateExistingLocalBackups()=runBlocking {
        val root=File(temp.root,"backups")
        val repo=LocalBackupRepository(root,"owner",{out->ArchiveStreamExporter(staging,source(bundle())).export(out)},{},
            publish={from,to->Files.move(from.toPath(),to.toPath(),StandardCopyOption.ATOMIC_MOVE);Unit})
        repeat(3){repo.create()};val before=root.listFiles()!!.associate{it.name to ArchivePreviewReader.hash(it)}
        val broken=LocalBackupRepository(root,"owner",{out->ArchiveStreamExporter(staging,ArchiveExportSource{throw IOException("snapshot failed")}).export(out)},{},
            publish={from,to->Files.move(from.toPath(),to.toPath(),StandardCopyOption.ATOMIC_MOVE);Unit})
        assertTrue(runCatching{broken.create()}.isFailure)
        assertEquals(before,root.listFiles()!!.associate{it.name to ArchivePreviewReader.hash(it)});clean()
    }
    @Test fun emptyArchiveRemainsValidWithoutInventingUserData()=runBlocking {
        val zip=export(ChatArchiveBundle()).first;val summary=ArchivePreviewReader.inspectSummary(zip.inputStream())
        assertTrue(summary.integrityVerified);assertFalse(summary.hasUserData);assertEquals(0,summary.messages);clean()
    }
    @Test fun parallelCapturesHaveSeparateOwnedStagingDirectories()=runBlocking {
        val ready=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val first=async {val bytes=ByteArrayOutputStream();ArchiveStreamExporter(staging,ArchiveExportSource{sink->
            bundle().sessions.forEach(sink::session);ready.complete(Unit);release.await();bundle().messages.forEach(sink::message)
        }).export(bytes);bytes.toByteArray()}
        ready.await();val second=export(bundle().copy(messages=listOf(bundle().messages.single().copy(content="second")))).first
        release.complete(Unit)
        assertEquals("Answer🚀",ArchivePreviewReader.inspectDetailed(first.await().inputStream()).bundle.messages.single().content)
        assertEquals("second",ArchivePreviewReader.inspectDetailed(second.inputStream()).bundle.messages.single().content);clean()
    }
    @Test fun idOnlyDescendantClosureHandlesCyclesMissingChildrenAndChildOnlyExports() {
        val sessions=setOf("parent","child","grand","sibling")
        val edges=mapOf("parent" to setOf("child","sibling"),"child" to setOf("grand","missing"),"grand" to setOf("child"))
        assertEquals(setOf("child","grand"),ArchiveSelection.descendantsFromEdges(setOf("child"),sessions,edges))
        assertEquals(sessions,ArchiveSelection.descendantsFromEdges(setOf("parent"),sessions,edges))
    }
    @Test fun productionExportAndInspectionFitSixtyFourMiBForHistoryLargerThanHeap() {
        val paths=linkedSetOf<String>();requireNotNull(System.getProperty("java.class.path")).split(File.pathSeparator).forEach(paths::add)
        var loader:ClassLoader?=javaClass.classLoader
        while(loader!=null){(loader as? URLClassLoader)?.urLs?.filter{it.protocol=="file"}?.forEach{paths+=File(it.toURI()).absolutePath};loader=loader.parent}
        val javaHome=requireNotNull(System.getProperty("java.home"));val java=File(javaHome,"bin/java.exe").let{if(it.isFile)it else File(javaHome,"bin/java")}
        val work=temp.newFolder("heap")
        for(mode in listOf("export","collected-control")) {
            val args=File(work,"$mode.args");val log=File(work,"$mode.log")
            fun quote(value:String)="\""+value.replace('\\','/').replace("\"","\\\"")+"\""
            args.writeText(listOf("-Xmx64m","-cp",quote(paths.joinToString(File.pathSeparator)),ArchiveExportHeapProbe::class.java.name,mode,quote(work.path)).joinToString("\n"))
            val process=ProcessBuilder(java.path,"@${args.path}").redirectErrorStream(true).redirectOutput(log).start()
            val done=process.waitFor(55,TimeUnit.SECONDS);if(!done)process.destroyForcibly().waitFor(5,TimeUnit.SECONDS)
            val output=log.readText();println(output)
            assertTrue(output,done);assertEquals(output,0,process.exitValue())
            assertTrue(output,output.contains(if(mode=="export")"EXPORT_OK" else "COLLECTED_EXPECTED_OOM"))
        }
    }
}
