package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.usage.UsageAttemptRecord
import com.forgemind.app.data.usage.TokenUsage
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLClassLoader
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.zip.*

class ArchiveStreamInspectionTests {
    @get:Rule val temp=TemporaryFolder()
    private fun sample()=ChatArchiveBundle(exportedAt=0,
        sessions=listOf(ChatSessionEntity("s","Chat",createdAt=0,updatedAt=0)),
        messages=listOf(ChatMessageEntity("m","s",0,"ASSISTANT","Answer","Reason",createdAt=0)))
    private fun zip(bundle:ChatArchiveBundle=sample(),files:Map<String,ByteArray> = emptyMap()):ByteArray =
        ByteArrayOutputStream().also { out->ZipOutputStream(out).use { zip->ArchiveZipCodec.Writer(zip).apply {
            manifest(bundle);files.forEach { (path,data)->entry(path){it.write(data)} };finish()
        } } }.toByteArray()
    private fun entries(bytes:ByteArray)=linkedMapOf<String,ByteArray>().also { result ->
        ZipInputStream(bytes.inputStream()).use { stream->while(true) {
            val entry=stream.nextEntry?:break;result[entry.name]=stream.readBytes();stream.closeEntry()
        } }
    }
    private fun pack(entries:Map<String,ByteArray>)=ByteArrayOutputStream().also { out->ZipOutputStream(out).use { stream->
        entries.forEach { (name,data)->stream.putNextEntry(ZipEntry(name));stream.write(data);stream.closeEntry() }
    } }.toByteArray()
    private fun raw(manifest:String):ByteArray=ByteArrayOutputStream().also { out->ZipOutputStream(out).use { stream->
        ArchiveZipCodec.Writer(stream).apply { entry("manifest.json"){it.write(manifest.toByteArray())};finish() }
    } }.toByteArray()
    private fun rejectBoth(bytes:ByteArray) {
        assertTrue("Collected inspector accepted invalid archive",runCatching { ArchivePreviewReader.inspectDetailed(bytes.inputStream()) }.isFailure)
        assertTrue("Streamed inspector accepted invalid archive",runCatching { ArchivePreviewReader.inspectSummary(bytes.inputStream()) }.isFailure)
    }

    @Test fun allTenVersionsKeepTheirVerificationAndCounts() {
        for(version in 1..10) {
            val original=sample().copy(formatVersion=version)
            val bytes=if(version<6)pack(mapOf("manifest.json" to Json.encodeToString(original).toByteArray())) else zip(original)
            val old=ArchivePreviewReader.inspectDetailed(bytes.inputStream());val next=ArchivePreviewReader.inspectSummary(bytes.inputStream())
            assertEquals(version,next.formatVersion);assertEquals(old.bundle.sessions.size,next.sessions)
            assertEquals(old.bundle.messages.size,next.messages);assertEquals(old.integrityVerified,next.integrityVerified)
            assertEquals(old.verifiedEntries,next.verifiedEntries);assertTrue(next.hasUserData)
        }
    }
    @Test fun fieldOrderAndIntegrityEntryOrderDoNotAffectReferences() {
        val root=Json.parseToJsonElement(Json.encodeToString(sample())).jsonObject
        val reordered=JsonObject(root.entries.reversed().associate{it.toPair()})
        val content=entries(raw(reordered.toString()))
        val next=ArchivePreviewReader.inspectSummary(pack(content.entries.reversed().associate{it.toPair()}).inputStream())
        assertEquals(1,next.sessions);assertEquals(1,next.messages);assertTrue(next.integrityVerified)
    }
    @Test fun fullUnicodeThinkingAndToolMetadataReachVisitorUnchanged() {
        val original=sample().messages.single().copy(content="Привет🚀\u0000{}[]\n".repeat(25_000)+"ANSWER_END",
            thinking="Мысль🧠".repeat(25_000)+"THINKING_END",toolCallsJson="[{\"original\":\"{}[]\\n\"}]",toolCardsJson="[{\"result\":\"TAIL\"}]")
        var delivered=0
        val result=ArchiveStreamInspector.inspect(zip(sample().copy(messages=listOf(original))).inputStream(),object:ArchiveRecordVisitor {
            override fun message(value:ChatMessageEntity) {assertEquals(original,value);delivered++}
        })
        assertEquals(1,delivered);assertEquals(1,result.messages)
    }
    @Test fun digestFailureAfterVisitorCallbacksStillRejectsWholeArchive() {
        val content=entries(zip());content["manifest.json"]=content.getValue("manifest.json").decodeToString().replace("Answer","Changed").toByteArray()
        var provisional=0;var accepted=false
        assertThrows(IllegalArgumentException::class.java) {
            ArchiveStreamInspector.inspect(pack(content).inputStream(),object:ArchiveRecordVisitor {
                override fun message(value:ChatMessageEntity) {provisional++}
            });accepted=true
        }
        assertEquals(1,provisional);assertFalse(accepted)
    }
    @Test fun missingUnexpectedAndAliasedZipEntriesAreRejected() {
        val content=entries(zip(files=mapOf("attachments/a" to byteArrayOf(1))))
        rejectBoth(pack(content.filterKeys{it!="attachments/a"}))
        rejectBoth(pack(content+mapOf("extra" to byteArrayOf(2))))
        rejectBoth(pack(content+mapOf("attachments\\a" to byteArrayOf(2))))
    }
    @Test fun newerVersionsNeedIntegrityAndManifestMustExist() {
        rejectBoth(pack(mapOf("manifest.json" to Json.encodeToString(sample()).toByteArray())))
        rejectBoth(pack(mapOf("integrity.json" to "{\"entries\":[]}".toByteArray())))
    }
    @Test fun danglingSessionsAndDuplicateRecordsFailBeforeImport() {
        rejectBoth(zip(sample().copy(sessions=emptyList())))
        rejectBoth(zip(sample().copy(messages=sample().messages+sample().messages)))
        rejectBoth(zip(sample().copy(sessions=listOf(sample().sessions.single().copy(id=" ")))))
    }
    @Test fun invalidFolderHierarchyAndTaskStateAreRejected() {
        rejectBoth(zip(sample().copy(folders=listOf(ChatFolderEntity("f","Folder",parentId="f")))))
        rejectBoth(zip(sample().copy(folders=listOf(ChatFolderEntity("f","Folder",colorHex="red")))))
        rejectBoth(zip(sample().copy(sessions=listOf(sample().sessions.single().copy(agentTaskJson="broken")))))
    }
    @Test fun attachmentMetadataFilesAndMissingWarningsKeepSameContract() {
        val attachment="[{\"id\":\"a\",\"name\":\"Photo\",\"localPath\":\"old/photo\",\"mimeType\":\"image/png\"}]"
        val bundle=sample().copy(messages=listOf(sample().messages.single().copy(attachmentsJson=attachment)))
        rejectBoth(zip(bundle))
        val missing=bundle.copy(missingAttachments=listOf(MissingArchiveAttachment("m","a","Photo")))
        assertEquals(1,ArchivePreviewReader.inspectSummary(zip(missing).inputStream()).missingAttachments)
        val found=bundle.copy(attachmentPaths=mapOf("old/photo" to "a.png"))
        assertEquals(1,ArchivePreviewReader.inspectSummary(zip(found,mapOf("attachments/a.png" to byteArrayOf(1))).inputStream()).attachments)
        rejectBoth(zip(found))
    }
    @Test fun legacyAttachmentMetadataRemainsCompatibleEvenWhenVersionIsLast() {
        val bundle=sample().copy(formatVersion=5,messages=listOf(sample().messages.single().copy(attachmentsJson="legacy malformed")))
        val json=Json.parseToJsonElement(Json.encodeToString(bundle)).jsonObject
        val reordered=JsonObject(json.filterKeys{it!="formatVersion"}+mapOf("formatVersion" to JsonPrimitive(5)))
        val bytes=raw(reordered.toString())
        assertEquals(1,ArchivePreviewReader.inspectDetailed(bytes.inputStream()).bundle.messages.size)
        assertEquals(1,ArchivePreviewReader.inspectSummary(bytes.inputStream()).messages)
        rejectBoth(zip(bundle.copy(formatVersion=10)))
    }
    @Test fun knowledgeOriginalsScopeHashesAndWarningsAreValidated() {
        val document=KnowledgeFixtures.snapshot();val source=document.chunks.joinToString(""){it.text}.toByteArray()
        val bundle=sample().copy(sessions=listOf(ChatSessionEntity("chat","Chat")),messages=emptyList(),knowledgeDocuments=listOf(document))
        val path="knowledge_sources/${document.document.sourceHash}"
        assertEquals(1,ArchivePreviewReader.inspectSummary(zip(bundle,mapOf(path to source)).inputStream()).recordCounts["knowledgeDocuments"])
        rejectBoth(zip(bundle,mapOf(path to "altered".toByteArray())))
        rejectBoth(zip(bundle.copy(sessions=emptyList()),mapOf(path to source)))
        rejectBoth(zip(bundle))
        assertEquals(1,ArchivePreviewReader.inspectSummary(zip(bundle.copy(missingKnowledgeSources=listOf(document.document.sourceHash))).inputStream()).missingKnowledgeSources)
        rejectBoth(zip(bundle.copy(formatVersion=7),mapOf(path to source)))
        rejectBoth(zip(bundle,mapOf(path to source,"knowledge_sources/${"0".repeat(64)}" to byteArrayOf(1))))
    }
    @Test fun usageValidationAndVersionRulesAreShared() {
        val row=UsageAttemptRecord("attempt",startedAt=0,outcome="SUCCEEDED")
        val bundle=sample().copy(usageAttempts=listOf(row))
        assertEquals(1,ArchivePreviewReader.inspectSummary(zip(bundle).inputStream()).recordCounts["usageAttempts"])
        rejectBoth(zip(bundle.copy(formatVersion=9)))
        rejectBoth(zip(bundle.copy(usageAttempts=listOf(row.copy(outcome="UNKNOWN")))))
        rejectBoth(zip(bundle.copy(usageAttempts=listOf(row.copy(usage=TokenUsage(providerCost="-1"))))))
        rejectBoth(zip(bundle.copy(usageAttempts=listOf(row,row))))
    }
    @Test fun unknownFuturePayloadIsNotRetainedOrMiscountedAsUserData() {
        val next=ArchivePreviewReader.inspectSummary(raw("{\"formatVersion\":10,\"future\":\"${"x".repeat(1_000_000)}\"}").inputStream())
        assertFalse(next.hasUserData);assertEquals(0,next.messages);assertTrue(next.maxCapturedRecordChars<10)
    }
    @Test fun cancellationIsPropagatedBeforeFooterAndNoSummaryIsReturned() {
        val bytes=zip(sample().copy(messages=List(100){sample().messages.single().copy(id="m$it",content="x".repeat(10_000))}))
        var count=0;var committed=false
        assertThrows(CancellationException::class.java) {
            ArchiveStreamInspector.inspect(bytes.inputStream(),checkCancelled={if(++count==20)throw CancellationException("stop")});committed=true
        }
        assertFalse(committed)
    }
    @Test fun constrainedHeapReadsHistoryLargerThanHeapAndCollectedControlCannot() {
        val paths=linkedSetOf<String>()
        System.getProperty("java.class.path").split(File.pathSeparator).filter{it.isNotBlank()}.forEach(paths::add)
        var loader:ClassLoader?=javaClass.classLoader
        while(loader!=null) { (loader as? URLClassLoader)?.urLs?.filter{it.protocol=="file"}?.forEach{paths+=File(it.toURI()).absolutePath};loader=loader.parent }
        listOf(javaClass,ArchiveStreamingHeapProbe::class.java,ArchivePreviewReader::class.java,Json::class.java,kotlin.Unit::class.java).forEach {
            it.protectionDomain?.codeSource?.location?.let{url->if(url.protocol=="file")paths+=File(url.toURI()).absolutePath}
        }
        val java=File(System.getProperty("java.home"),"bin/java.exe").let{if(it.isFile)it else File(System.getProperty("java.home"),"bin/java")}
        val work=temp.newFolder("heap")
        for(mode in listOf("stream","collected-control")) {
            val args=File(work,"$mode.args");val log=File(work,"$mode.log")
            fun quote(value:String)="\""+value.replace('\\','/').replace("\"","\\\"")+"\""
            args.writeText(listOf("-Xmx64m","-cp",quote(paths.joinToString(File.pathSeparator)),ArchiveStreamingHeapProbe::class.java.name,mode,quote(work.absolutePath)).joinToString("\n"))
            val process=ProcessBuilder(java.absolutePath,"@${args.absolutePath}").redirectErrorStream(true).redirectOutput(log).start()
            val finished=process.waitFor(55,TimeUnit.SECONDS)
            if(!finished)process.destroyForcibly().waitFor(5,TimeUnit.SECONDS)
            val output=log.readText();println(output)
            assertTrue("Heap probe timed out: $output",finished);assertEquals(output,0,process.exitValue())
            assertTrue(output,output.contains(if(mode=="stream")"STREAM_OK" else "COLLECTED_EXPECTED_OOM"))
        }
    }
}
