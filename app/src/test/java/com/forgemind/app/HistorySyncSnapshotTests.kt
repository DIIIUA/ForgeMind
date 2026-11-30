package com.forgemind.app

import com.forgemind.app.data.sync.*
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class HistorySyncSnapshotTests {
    @get:Rule val temp=TemporaryFolder()
    private val workspace=UUID.randomUUID().toString()
    @Test fun longTextThinkingAndBlobRoundTripThroughTypedStreamingRecords() {
        val message=ChatMessageEntity("m","s",0,"ASSISTANT",("世界🙂ответ".repeat(100000)+"CONTENT_END"),"Мысли🧠".repeat(100000)+"THINK_END",createdAt=1)
        val blob=temp.newFile().also{it.writeBytes(ByteArray(200000){it.toByte()})};val hash=HistorySyncHashes.file(blob)
        val file=File(temp.root,"snapshot.zip")
        HistorySyncSnapshot.capture(workspace,temp.root,mapOf(hash to blob)){it.session(ChatSessionEntity("s","Title",createdAt=1,updatedAt=1));it.message(message)}.use{source->
            source.write(file)
            HistorySyncSnapshot.read(file,temp.root,workspace).use{copy->assertEquals(source.index(),copy.index());assertEquals(message,copy.get(ArchiveKind.Messages,"m"));assertArrayEquals(blob.readBytes(),copy.blobs.getValue(hash).readBytes())}
        }
    }
    @Test fun snapshotSupportsMoreRowsThanZipEntryLimitWithoutOneZipEntryPerMessage() {
        val file=File(temp.root,"many.zip")
        HistorySyncSnapshot.capture(workspace,temp.root){sink->repeat(20050){sink.session(ChatSessionEntity("s$it","Title",createdAt=1,updatedAt=1))}}.use{source->
            source.write(file);HistorySyncSnapshot.read(file,temp.root,workspace).use{copy->assertEquals(20050,copy.count(ArchiveKind.Sessions));assertEquals(source.index(),copy.index())}
        }
    }
    @Test fun wholeSnapshotIsRejectedWhenFooterOrContentIsMissing() {
        val file=File(temp.root,"complete.zip")
        HistorySyncSnapshot.capture(workspace,temp.root){it.session(ChatSessionEntity("s","Title"))}.use{it.write(file)}
        val broken=temp.newFile().also{it.writeBytes(file.readBytes().copyOf(file.length().toInt()/2))}
        try{HistorySyncSnapshot.read(broken,temp.root,workspace).close();fail()}catch(_:Exception){}
    }
    @Test fun anotherWorkspaceCannotBeOpenedAsTheCurrentHistory() {
        val file=File(temp.root,"workspace.zip");HistorySyncSnapshot.capture(workspace,temp.root){}.use{it.write(file)}
        try{HistorySyncSnapshot.read(file,temp.root,UUID.randomUUID().toString()).close();fail()}catch(_:IllegalStateException){}
    }
    @Test fun changedBlobPreventsSnapshotPublicationAndPreservesTheSource() {
        val blob=temp.newFile().also{it.writeText("original")};val hash=HistorySyncHashes.file(blob);val file=File(temp.root,"failed.zip")
        HistorySyncSnapshot.capture(workspace,temp.root,mapOf(hash to blob)){}.use{snapshot->blob.writeText("CHANGED_END")
            try{snapshot.write(file);fail()}catch(_:IllegalStateException){}
        }
        assertFalse(file.exists());assertEquals("CHANGED_END",blob.readText())
    }
    @Test fun mergeReadsExactSelectedFullRecordsAndNeverCopiesAConflictSilently() {
        val one=ChatSessionEntity("s","Original",createdAt=1,updatedAt=1)
        HistorySyncSnapshot.capture(workspace,temp.root){it.session(one.copy(title="Local"))}.use{local->
            HistorySyncSnapshot.capture(workspace,temp.root){it.session(one.copy(title="Remote"))}.use{remote->
                val key=HistorySyncRecordKey("sessions","s");val plan=HistorySyncMerge.plan(emptyMap(),local.index(),remote.index(),mapOf(key to HistorySyncSide.REMOTE))
                HistorySyncSnapshot.merge(temp.root,local,remote,plan).use{assertEquals("Remote",it.get(ArchiveKind.Sessions,"s")!!.title)}
            }
        }
    }
}
