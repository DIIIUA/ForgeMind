package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.knowledge.*
import com.forgemind.app.data.sync.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class HistorySyncSnapshotArchiveTests {
    @get:Rule val temp=TemporaryFolder()
    private val workspace=UUID.randomUUID().toString()
    private val body="Ответ世界🙂".repeat(15000)+"ANSWER_END"
    private val thinking="Мысли🧠".repeat(17000)+"THINKING_END"
    private fun snapshot(attachments:String="[]",blobs:Map<String,File> = emptyMap(),parent:String?=null,
        extra:(ArchiveRecordSink)->Unit={}):HistorySyncSnapshot=HistorySyncSnapshot.capture(workspace,temp.root,blobs){sink->
        sink.session(ChatSessionEntity("s","History",createdAt=1,updatedAt=1))
        sink.message(ChatMessageEntity("m","s",0,"ASSISTANT",body,thinking,attachmentsJson=attachments,parentMessageId=parent,createdAt=1))
        extra(sink)}
    @Test fun verifiedOrdinaryArchiveContainsFullTextReasoningUnknownMetadataAndAttachmentBytes()=runBlocking<Unit> {
        val blob=temp.newFile().also{it.writeBytes(ByteArray(90000){it.toByte()})};val hash=HistorySyncHashes.file(blob)
        val metadata="[{\"id\":\"a\",\"name\":\"source.bin\",\"mimeType\":\"application/octet-stream\",\"localPath\":\"blob:$hash\",\"future\":{\"text\":\"FUTURE_END\"}}]"
        val output=File(temp.root,"owner.zip")
        snapshot(metadata,mapOf(hash to blob)).use{snapshot->
            val summary=HistorySyncSnapshotArchive.write(snapshot,temp.root,output)
            assertTrue(summary.integrityVerified);assertEquals(1,summary.messages);assertEquals(0,summary.missingAttachments)
            ArchiveRecordStore(temp.root).use{records->val inspected=output.inputStream().use{ArchiveStreamInspector.inspect(it,records)}
                records.seal();val message=records.get(ArchiveKind.Messages,"m")!!
                assertEquals(body,message.content);assertEquals(thinking,message.thinking);assertTrue(message.attachmentsJson.contains("FUTURE_END"))
                assertTrue(inspected.integrityVerified)}
            java.util.zip.ZipFile(output).use{zip->val found=zip.entries().asSequence().filter{it.name.startsWith("attachments/") && !it.isDirectory}.toList()
                assertEquals(1,found.size);assertArrayEquals(blob.readBytes(),zip.getInputStream(found.single()).use{it.readBytes()})}
            assertEquals(body,snapshot.get(ArchiveKind.Messages,"m")!!.content)
        }
    }
    @Test fun knowledgeOriginalFullChunksAndHashesSurviveTheArchiveBridge()=runBlocking<Unit> {
        val text="Знание🙂".repeat(3000)+"KNOWLEDGE_END";val original=temp.newFile().also{it.writeText(text,Charsets.UTF_8)}
        val hash=HistorySyncHashes.file(original)
        val id="c".repeat(32);val chunks=KnowledgePolicy.chunks(id,"Knowledge",text)
        val document=KnowledgeDocumentEntity(id,"CHAT","s",chatId="s",title="Knowledge",sourceName="source.txt",sourceRef="owner-source",
            sourceHash=hash,textHash=hash,sourceBytes=original.length().toInt(),textChars=text.length,chunkCount=chunks.size,createdAt=1,updatedAt=1)
        val item=KnowledgeArchiveDocument(document,chunks)
        val output=File(temp.root,"knowledge.zip")
        snapshot(blobs=mapOf(hash to original),extra={it.knowledge(item)}).use{source->
            val summary=HistorySyncSnapshotArchive.write(source,temp.root,output);assertEquals(0,summary.missingKnowledgeSources)
            ArchiveRecordStore(temp.root).use{records->output.inputStream().use{ArchiveStreamInspector.inspect(it,records)};records.seal()
                val restored=records.get(ArchiveKind.Knowledge,id)!!;assertEquals(text,KnowledgePolicy.validateArchive(restored));assertEquals(hash,restored.document.sourceHash)}
            java.util.zip.ZipFile(output).use{zip->val entry=zip.entries().asSequence().single{it.name.startsWith("knowledge_sources/") && !it.isDirectory}
                assertArrayEquals(original.readBytes(),zip.getInputStream(entry).use{it.readBytes()})}
        }
    }
    @Test fun invalidHierarchyCannotProduceARestorableArchiveAndSourceStaysReadable()=runBlocking<Unit> {
        val output=File(temp.root,"invalid.zip")
        snapshot(parent="m").use{source->try{HistorySyncSnapshotArchive.write(source,temp.root,output);fail()}catch(_:HistorySyncGraphInvalid){}
            assertEquals(body,source.get(ArchiveKind.Messages,"m")!!.content)}
        assertFalse(output.exists())
    }
    @Test fun untrustedNativeAttachmentPathIsRejectedAndOnlyOwnPartialOutputIsRemoved()=runBlocking<Unit> {
        val original=temp.newFile().also{it.writeText("KEEP_ORIGINAL")};val output=File(temp.root,"unsafe.zip")
        val metadata="[{\"localPath\":\"untrusted-native-path\"}]"
        snapshot(metadata).use{source->try{HistorySyncSnapshotArchive.write(source,temp.root,output);fail()}catch(_:IllegalArgumentException){}
            assertTrue(source.get(ArchiveKind.Messages,"m")!!.attachmentsJson.contains("untrusted-native-path"))}
        assertFalse(output.exists());assertEquals("KEEP_ORIGINAL",original.readText())
    }
    @Test fun existingDestinationIsNeverReplacedOrDeletedOnFailure()=runBlocking<Unit> {
        val output=temp.newFile().also{it.writeText("KEEP_DESTINATION")}
        snapshot().use{try{HistorySyncSnapshotArchive.write(it,temp.root,output);fail()}catch(_:IllegalArgumentException){}}
        assertEquals("KEEP_DESTINATION",output.readText())
    }
}
