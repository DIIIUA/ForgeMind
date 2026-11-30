package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalSerializationApi::class)
internal object ArchiveImportFixtures {
    fun bundle()=ChatArchiveBundle(exportedAt=0,sessions=listOf(ChatSessionEntity("s","Source",createdAt=0,updatedAt=0)),
        messages=listOf(ChatMessageEntity("m","s",0,"ASSISTANT","Answer🚀","Thinking🧠",createdAt=0)))
    fun zip(root:File,bundle:ChatArchiveBundle=bundle(),files:Map<String,ByteArray> = emptyMap(),verified:Boolean=true):File =
        File(root,"input-${UUID.randomUUID()}.zip").also {file->ZipOutputStream(file.outputStream()).use{zip->
            if(verified)ArchiveZipCodec.Writer(zip).apply{manifest(bundle);files.forEach{(name,data)->entry(name){it.write(data)}};finish()}
            else {zip.putNextEntry(ZipEntry("manifest.json"));Json{encodeDefaults=true}.encodeToStream(bundle,zip);zip.closeEntry()}
        }}
}

class ArchiveRecordStoreTests {
    @get:Rule val temp=TemporaryFolder()
    private val staging get()=File(temp.root,"staging")
    @Test fun recordsAreNotReadableUntilTheWholeSourceIsAccepted() {
        ArchiveRecordStore(staging).use{store->store.message(ArchiveImportFixtures.bundle().messages.single())
            assertThrows(IllegalStateException::class.java){store.messages.first()};store.seal()
            assertEquals("Answer🚀",store.messages.single().content)}
        assertTrue(staging.listFiles()!!.isEmpty())
    }
    @Test fun fullUnicodeAndSerializedMetadataHaveReplayableIndexedReads() {
        val row=ArchiveImportFixtures.bundle().messages.single().copy(content="Текст🚀\u0000".repeat(50_000)+"ANSWER_END",
            thinking="思考🧠".repeat(50_000)+"THINKING_END",toolCallsJson="[{\"raw\":\"original\"}]",toolCardsJson="[{\"future\":true}]")
        ArchiveRecordStore(staging).use{store->store.message(row);store.seal()
            assertEquals(row,store.get(ArchiveKind.Messages,"m"));assertEquals(listOf(row),store.messages.toList())
            assertEquals(listOf(row),store.messages.toList());assertEquals(setOf("m"),store.ids(ArchiveKind.Messages))}
    }
    @Test fun duplicateBlankAndLateWritesAreRejected() {
        ArchiveRecordStore(staging).use{store->val row=ArchiveImportFixtures.bundle().messages.single();store.message(row)
            assertThrows(IllegalArgumentException::class.java){store.message(row)}
            assertThrows(IllegalArgumentException::class.java){store.message(row.copy(id=" "))}
            store.seal();assertThrows(IllegalStateException::class.java){store.message(row.copy(id="new"))}}
    }
    @Test fun earlyIteratorExitClosesTheFileBeforeReturningTheRecord() {
        ArchiveRecordStore(staging).use{store->repeat(100){store.message(ArchiveImportFixtures.bundle().messages.single().copy(id="m$it"))};store.seal()
            repeat(100){assertNotNull(store.messages.firstOrNull())}}
        assertTrue(staging.listFiles()!!.isEmpty())
    }
    @Test fun closingRejectsFurtherReadsAndKeepsForeignFiles() {
        staging.mkdirs();val foreign=File(staging,"foreign").apply{writeText("retain")}
        val store=ArchiveRecordStore(staging);store.message(ArchiveImportFixtures.bundle().messages.single());store.seal();store.close()
        assertThrows(IllegalStateException::class.java){store.messages.first()}
        assertEquals(listOf("foreign"),staging.list()!!.toList());assertEquals("retain",foreign.readText())
    }
    @Test fun cancellationDuringSerializationCannotExposePartialRows() {
        var active=true
        ArchiveRecordStore(staging){if(!active)throw CancellationException("stop")}.use{store->active=false
            assertThrows(CancellationException::class.java){store.message(ArchiveImportFixtures.bundle().messages.single())}}
        assertTrue(staging.listFiles()!!.isEmpty())
    }
    @Test fun verifiedInputPreservesTimestampPathsAndDuplicateWarningRows() {
        val warning=MissingArchiveAttachment("m","a","name")
        val data=ArchiveImportFixtures.bundle().copy(exportedAt=123,missingAttachments=listOf(warning,warning))
        val file=ArchiveImportFixtures.zip(temp.root,data)
        ArchiveStreamInput.open(file,staging).use{input->assertEquals(123L,input.records.metadata.exportedAt)
            assertEquals(listOf(warning,warning),input.records.metadata.missingAttachments);assertTrue(input.inspection.integrityVerified)}
        assertTrue(file.isFile);assertTrue(staging.listFiles()!!.isEmpty())
    }
    @Test fun allLegacyAndCurrentFormatsCanBePreparedWithoutCollectingHistory() {
        for(version in 1..10){val file=ArchiveImportFixtures.zip(temp.root,ArchiveImportFixtures.bundle().copy(formatVersion=version),verified=version>=6)
            ArchiveStreamInput.open(file,staging).use{assertEquals(version,it.records.metadata.formatVersion);assertEquals(1,it.records.count(ArchiveKind.Messages))}}
    }
    @Test fun copiedRecordsUseTheSameStructuralRulesAsTheCompatibilityApi() {
        val data=ArchiveImportFixtures.bundle().let{it.copy(sessions=listOf(it.sessions.single().copy(compactedSummary="memory")),
            messages=listOf(it.messages.single().copy(toolCardsJson="[{\"status\":\"RUNNING\",\"snapshotId\":\"snap\",\"future\":true}]")),
            snapshots=listOf(FileSnapshotEntity("snap","s","m","internal","/synthetic",false,null,"new","diff")))}
        val namespace=UUID.randomUUID().toString();val expected=ArchiveCopyPlanner.plan(data,namespace)
        ArchiveStreamInput.open(ArchiveImportFixtures.zip(temp.root,data),staging,ArchiveImportMode.COPY,namespace).use{input->
            assertEquals(expected.bundle,input.records.collectBundle());assertEquals(expected.warnings,input.warnings)
            assertEquals(data.messages.single().content,input.records.messages.single().content)
            assertEquals(data.messages.single().thinking,input.records.messages.single().thinking)}
    }
    @Test fun namespaceValidationAndDigestMismatchLeaveNoReadableStaging() {
        val file=ArchiveImportFixtures.zip(temp.root)
        assertThrows(IllegalStateException::class.java){ArchiveStreamInput.open(file,staging,expectedDigest="bad")}
        assertThrows(IllegalArgumentException::class.java){ArchiveStreamInput.open(file,staging,ArchiveImportMode.COPY,"bad")}
        assertTrue(staging.listFiles().orEmpty().isEmpty())
    }
    @Test fun absentArchiveTimestampDoesNotChangeRepeatedCopyPreparation() {
        val json=Json{encodeDefaults=true}
        val raw=JsonObject(Json.parseToJsonElement(json.encodeToString(ArchiveImportFixtures.bundle())).jsonObject.filterKeys{it!="exportedAt"}).toString()
        val file=File(temp.root,"untimed.zip")
        ZipOutputStream(file.outputStream()).use{zip->ArchiveZipCodec.Writer(zip).apply{entry("manifest.json"){it.write(raw.toByteArray())};finish()}}
        val namespace=UUID.randomUUID().toString()
        val first=ArchiveStreamInput.open(file,staging,ArchiveImportMode.COPY,namespace).use{it.records.collectBundle()}
        val second=ArchiveStreamInput.open(file,staging,ArchiveImportMode.COPY,namespace).use{it.records.collectBundle()}
        assertEquals(0L,first.exportedAt);assertEquals(first,second)
    }
    @Test fun missingFooterCleansOnlyOwnedSpools() {
        val file=ArchiveImportFixtures.zip(temp.root,verified=false)
        assertTrue(runCatching{ArchiveStreamInput.open(file,staging)}.isFailure);assertTrue(staging.listFiles().orEmpty().isEmpty())
    }
    @Test fun canonicalDigestIncludesCompleteThinkingSnapshotsAndDetachedSchedules() {
        fun digest(thinking:String):String {val sink=ArchiveStateDigest();sink.session(ArchiveImportFixtures.bundle().sessions.single())
            sink.message(ArchiveImportFixtures.bundle().messages.single().copy(thinking=thinking));return sink.finish()}
        assertNotEquals(digest("first"),digest("last"));assertEquals(digest("same"),digest("same"))
        val first=ArchiveStateDigest();val second=ArchiveStateDigest()
        second.snapshot(FileSnapshotEntity("f","s","m","internal","/path",false,null,"content","diff"))
        assertNotEquals(first.finish(),second.finish())
        val schedule=com.forgemind.app.scheduling.ScheduledPrompt("detached","other-chat","Task","prompt",dateTime="2027-01-01T00:00:00Z",timeZone="UTC")
        val old=ArchiveStateDigest();val changed=ArchiveStateDigest();changed.schedule(schedule)
        assertNotEquals(old.finish(),changed.finish())
    }
}
