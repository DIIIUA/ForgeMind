package com.forgemind.app

import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.sync.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException

class HistorySyncReviewReaderTests {
    @get:Rule val temp=TemporaryFolder()
    private val workspace=UUID.randomUUID().toString()
    private val key=HistorySyncRecordKey("messages","m")
    private fun reader(localText:String,remoteText:String,deleted:Boolean=false,related:List<HistorySyncRecordKey> = emptyList()):HistorySyncReviewReader {
        fun snapshot(text:String,omit:Boolean)=HistorySyncSnapshot.capture(workspace,temp.root) {
            it.session(ChatSessionEntity("s","Чат для сравнения",createdAt=1,updatedAt=1))
            if(!omit)it.message(ChatMessageEntity("m","s",0,"ASSISTANT",text,"Рассуждения🙂"+text,
                attachmentsJson="[{\"custom\":\"EXTRA_ATTACHMENT_END\"}]",createdAt=12))
        }
        val local=snapshot(localText,deleted);val remote=snapshot(remoteText,false)
        val ref=HistorySyncReviewCipherRef("c".repeat(64),100)
        val review=HistorySyncReview(id=UUID.randomUUID().toString(),scope=HistorySyncReviewScope("a".repeat(64),workspace,"b".repeat(64),1),
            token="d".repeat(64),conflicts=listOf(HistorySyncConflict(key,"0".repeat(64),local.index()[key],remote.index()[key],related=related)),local=ref,remote=ref)
        return HistorySyncReviewReader(review,local,remote,temp.root)
    }
    private fun full(reader:HistorySyncReviewReader,side:HistorySyncSide,section:HistorySyncReviewSection,limit:Int=101):String {
        val result=StringBuilder();var offset=0L;var pages=0
        while(true) {
            val page=reader.page(key,side,section,offset,limit);assertEquals(offset,page.offset)
            assertFalse(page.missing);result.append(page.text);pages++;assertTrue(pages<10000)
            val next=page.nextOffset?:break;assertTrue(next>offset);offset=next
        }
        return result.toString()
    }
    @Test fun utf8PagesPreserveEveryCharacterAcrossReaderLookaheadAndSurrogateBoundaries() {
        val file=temp.newFile();val text="a🙂Я世界\n".repeat(301)+"TAIL_🧠";file.writeText(text,Charsets.UTF_8)
        for(limit in listOf(2,3,7,100,1024)) {
            val joined=StringBuilder();var offset=0L
            while(true){val page=HistorySyncReviewPages.read(file,offset,limit);joined.append(page.text);offset=page.nextOffset?:break}
            assertEquals(text,joined.toString())
        }
    }
    @Test fun emptyAndExactEndOfFileAreReadableButInvalidOffsetsAndBrokenUtf8AreRejected() {
        val file=temp.newFile();assertEquals("",HistorySyncReviewPages.read(file).text);assertNull(HistorySyncReviewPages.read(file).nextOffset)
        file.writeText("🙂",Charsets.UTF_8);assertEquals("",HistorySyncReviewPages.read(file,file.length()).text)
        try{HistorySyncReviewPages.read(file,file.length()+1);fail()}catch(_:IllegalArgumentException){}
        try{HistorySyncReviewPages.read(file,1);fail()}catch(_:java.nio.charset.CharacterCodingException){}
    }
    @Test fun fullBodyAndReasoningAreSeparatelyReadableWithoutTruncatedTails() {
        val text="Полный ответ🙂".repeat(3000)+"ANSWER_END"
        reader(text,"REMOTE_END").use{reader->
            assertEquals(text,full(reader,HistorySyncSide.LOCAL,HistorySyncReviewSection.TEXT))
            assertEquals("Рассуждения🙂"+text,full(reader,HistorySyncSide.LOCAL,HistorySyncReviewSection.THINKING))
            assertEquals("REMOTE_END",full(reader,HistorySyncSide.REMOTE,HistorySyncReviewSection.TEXT))
        }
    }
    @Test fun allFieldsExposeUnknownAttachmentMetadataAndReasoningInFull() {
        reader("BODY_END","REMOTE_END").use{reader->
            val details=full(reader,HistorySyncSide.LOCAL,HistorySyncReviewSection.DETAILS,limit=9)
            assertTrue(details.contains("attachmentsJson:\n[{\"custom\":\"EXTRA_ATTACHMENT_END\"}]"))
            assertTrue(details.contains("thinking:\nРассуждения🙂BODY_END"));assertTrue(details.contains("createdAt:\n12"))
        }
    }
    @Test fun aDeletedVersionIsDifferentFromAnExistingEmptyTextField() {
        reader("","",deleted=true).use{reader->
            assertTrue(reader.page(key,HistorySyncSide.LOCAL,HistorySyncReviewSection.TEXT).missing)
            val remote=reader.page(key,HistorySyncSide.REMOTE,HistorySyncReviewSection.TEXT)
            assertFalse(remote.missing);assertEquals("",remote.text)
        }
    }
    @Test fun headingsUseHumanChatNamesAndMessageIdentityMetadata() {
        reader("LOCAL","REMOTE").use{reader->
            assertEquals(HistorySyncReviewHeading("Чат для сравнения","ASSISTANT",12),reader.heading(key))
        }
    }
    @Test fun cancellationAndCloseRemoveTransientDecodedRecordsAndRenderedPagesOnly() {
        val original=temp.newFile().also{it.writeText("KEEP_ORIGINAL")};val reader=reader("L".repeat(20000),"REMOTE")
        try{reader.page(key,HistorySyncSide.LOCAL,HistorySyncReviewSection.TEXT,cancelled={throw CancellationException()});fail()}
        catch(_:CancellationException){}
        reader.page(key,HistorySyncSide.REMOTE,HistorySyncReviewSection.DETAILS)
        assertTrue(temp.root.listFiles()!!.any{it.name.startsWith("comparison-text-")})
        reader.close();reader.close()
        assertEquals(listOf(original.name),temp.root.listFiles()!!.map{it.name})
        try{reader.page(key,HistorySyncSide.LOCAL,HistorySyncReviewSection.TEXT);fail()}catch(_:IllegalStateException){}
    }
    @Test fun unrelatedRecordsCannotBeReadThroughAConflictReader() {
        reader("LOCAL","REMOTE").use{reader->
            try{reader.page(HistorySyncRecordKey("messages","another"),HistorySyncSide.LOCAL,HistorySyncReviewSection.TEXT);fail()}
            catch(_:IllegalArgumentException){}
        }
    }
    @Test fun unchangedRelatedRecordsCanBeInspectedWithoutBecomingReplacementChoices() {
        val chat=HistorySyncRecordKey("sessions","s")
        reader("LOCAL","REMOTE",related=listOf(chat)).use{reader->
            assertEquals("Чат для сравнения",reader.heading(chat).title)
            assertTrue(reader.page(chat,HistorySyncSide.LOCAL,HistorySyncReviewSection.DETAILS).text.contains("Чат для сравнения"))
            assertEquals(listOf(key),reader.review.conflicts.map{it.key})
        }
    }
}
