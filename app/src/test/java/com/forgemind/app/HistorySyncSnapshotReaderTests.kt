package com.forgemind.app

import com.forgemind.app.data.archive.ArchiveKind
import com.forgemind.app.data.db.*
import com.forgemind.app.data.sync.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException

class HistorySyncSnapshotReaderTests {
    @get:Rule val temp=TemporaryFolder()
    private val workspace=UUID.randomUUID().toString()
    private val key=HistorySyncRecordKey("messages","m")
    private val body="Текст🙂世界".repeat(5000)+"ANSWER_END"
    private val thinking="Мысль🧠".repeat(6000)+"THINKING_END"
    private fun reader(count:Int=1)=HistorySyncSnapshotReader(HistorySyncSnapshot.capture(workspace,temp.root){sink->
        sink.session(ChatSessionEntity("s","Имя чата",createdAt=1,updatedAt=2))
        repeat(count){index->sink.message(ChatMessageEntity(if(index==0)"m" else "m-$index","s",index,"ASSISTANT",
            if(index==0)body else "Other",thinking,attachmentsJson="[{\"futureField\":{\"value\":\"ATTACHMENT_END\"}}]",createdAt=12))}
    },temp.root)
    private fun full(reader:HistorySyncSnapshotReader,section:HistorySyncReviewSection):String {
        val result=StringBuilder();var offset=0L;var pages=0
        while(true){val page=reader.page(key,section,offset,113);assertFalse(page.missing);assertEquals(offset,page.offset)
            result.append(page.text);assertTrue(++pages<10000);val next=page.nextOffset?:break;assertTrue(next>offset);offset=next}
        return result.toString()
    }
    @Test fun fullUnicodeBodyThinkingAndUnknownFieldsRemainAccessibleInSeparatePages() {
        reader().use{reader->assertEquals(body,full(reader,HistorySyncReviewSection.TEXT));assertEquals(thinking,full(reader,HistorySyncReviewSection.THINKING))
            val details=full(reader,HistorySyncReviewSection.DETAILS)
            assertTrue(details.contains("ANSWER_END"));assertTrue(details.contains("THINKING_END"));assertTrue(details.contains("ATTACHMENT_END"))
            assertEquals(HistorySyncReviewHeading("Имя чата","ASSISTANT",12),reader.heading(key))}
    }
    @Test fun independentForkSurvivesReaderCloseWithoutSharingTemporaryRecords() {
        val original=File(temp.root,"unrelated.txt").also{it.writeText("KEEP")};val reader=reader()
        val fingerprint=reader.snapshot.fingerprint();val fork=reader.fork(temp.root)
        reader.page(key,HistorySyncReviewSection.DETAILS);reader.close();reader.close()
        fork.use{assertEquals(fingerprint,it.fingerprint());assertEquals(body,it.get(ArchiveKind.Messages,"m")!!.content)}
        assertEquals(listOf(original.name),temp.root.listFiles()!!.map{it.name})
    }
    @Test fun recordPaginationIncludesEveryIdAndDistinguishesMissingFromAnEmptySection() {
        reader(103).use{reader->val keys=(0..2).flatMap{reader.keys("messages",it*50)}
            assertEquals(103,keys.size);assertEquals(103,keys.distinct().size);assertEquals(103,reader.count("messages"))
            assertTrue(reader.page(HistorySyncRecordKey("messages","missing"),HistorySyncReviewSection.TEXT).missing)
            val empty=reader.page(HistorySyncRecordKey("sessions","s"),HistorySyncReviewSection.THINKING)
            assertFalse(empty.missing);assertEquals("",empty.text);assertNull(empty.nextOffset)}
    }
    @Test fun cancelledRenderingAndClosedReaderKeepUnrelatedFilesAndRejectFurtherAccess() {
        val original=File(temp.root,"original.txt").also{it.writeText("KEEP")};val reader=reader()
        try{reader.page(key,HistorySyncReviewSection.TEXT,cancelled={throw CancellationException()});fail()}catch(_:CancellationException){}
        try{reader.keys("messages",-1);fail()}catch(_:IllegalArgumentException){}
        reader.close();assertEquals(listOf(original.name),temp.root.listFiles()!!.map{it.name})
        try{reader.page(key,HistorySyncReviewSection.TEXT);fail()}catch(_:IllegalStateException){}
    }
}
