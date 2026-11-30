package com.forgemind.app

import com.forgemind.app.data.sync.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.UUID

internal fun scheduleIntent(workspace:String,binding:String="b".repeat(64),beforeDb:String="a".repeat(64),afterDb:String="c".repeat(64)):HistorySyncScheduleIntent {
    val before=listOf(syncTask());val after=HistorySyncSchedulePolicy.after(before,listOf(HistorySyncSchedulePolicy.wire(syncTask(prompt="REMOTE_PROMPT_END"))))
    return HistorySyncScheduleIntent(id=UUID.randomUUID().toString(),workspace=workspace,binding=binding,
        beforeDatabase=beforeDb,afterDatabase=afterDb,expectedLocal="d".repeat(64),before=before,after=after)
}
class HistorySyncScheduleJournalTests {
    @get:Rule val temp=TemporaryFolder()
    private val workspace=UUID.randomUUID().toString()
    private fun key()=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()})
    @Test fun encryptedJournalRoundTripsFullBeforeAfterAndKeepsOldPhases() {
        key().use{key->val root=temp.newFolder();val files=HistorySyncScheduleJournal(root,workspace,"b".repeat(64),key,{})
            val record=scheduleIntent(workspace);files.prepare(record);assertEquals(record,files.current())
            var current=files.advance(record,HistorySyncSchedulePhase.DATABASE_APPLIED)
            current=files.advance(current,HistorySyncSchedulePhase.PREFERENCES_APPLIED);current=files.advance(current,HistorySyncSchedulePhase.COMPLETE)
            assertEquals(current,files.current());assertEquals(4,root.listFiles()!!.count{it.extension=="intent"})
            root.listFiles()!!.forEach{assertFalse(it.readBytes().toString(Charsets.ISO_8859_1).contains("REMOTE_PROMPT_END"))}
            assertFalse(record.toString().contains("Owner prompt"))
        }
    }
    @Test fun unrelatedPendingOperationAndStalePhaseCannotBeOverwritten() {
        key().use{key->val files=HistorySyncScheduleJournal(temp.newFolder(),workspace,"b".repeat(64),key,{})
            val record=scheduleIntent(workspace);files.prepare(record)
            try{files.prepare(scheduleIntent(workspace));fail()}catch(_:IllegalStateException){}
            files.advance(record,HistorySyncSchedulePhase.DATABASE_APPLIED)
            try{files.advance(record,HistorySyncSchedulePhase.ABORTED);fail()}catch(_:IllegalStateException){}
        }
    }
    @Test fun unsupportedPhaseJumpAndExecutableAfterStateAreRejected() {
        key().use{key->val files=HistorySyncScheduleJournal(temp.newFolder(),workspace,"b".repeat(64),key,{})
            val record=scheduleIntent(workspace);files.prepare(record)
            try{files.advance(record,HistorySyncSchedulePhase.COMPLETE);fail()}catch(_:IllegalArgumentException){}
            try{scheduleIntent(workspace).copy(after=listOf(syncTask("new"))).validate();fail()}catch(_:IllegalArgumentException){}
        }
    }
    @Test fun corruptCiphertextAndWrongKeyCannotReturnAFakeEmptyJournal() {
        val root=temp.newFolder();key().use{key->val files=HistorySyncScheduleJournal(root,workspace,"b".repeat(64),key,{})
            files.prepare(scheduleIntent(workspace))
            HistorySyncKey.fromMaterial(ByteArray(32){99}).use{wrong->
                try{HistorySyncScheduleJournal(root,workspace,"b".repeat(64),wrong,{}).current();fail()}catch(_:Exception){}
            }
            root.listFiles()!!.single{it.extension=="intent"}.appendText("changed")
            try{files.current();fail()}catch(_:IllegalStateException){}
            assertTrue(files.status()!!.pending)
        }
    }
    @Test fun uncertainPointerBarrierRetainsThePublishedPreparedOperation() {
        key().use{key->val root=temp.newFolder();var reject=true
            val files=HistorySyncScheduleJournal(root,workspace,"b".repeat(64),key,{if(reject && File(root,"schedule-journal.json").exists())throw IOException("uncertain directory")})
            val record=scheduleIntent(workspace)
            try{files.prepare(record);fail()}catch(_:IOException){}
            reject=false;assertEquals(record,files.current());files.barrier()
        }
    }
    @Test fun completedHistoryDoesNotBindTheNextDatabaseSelection() {
        key().use{key->val root=temp.newFolder();val first=HistorySyncScheduleJournal(root,workspace,"b".repeat(64),key,{})
            var record=scheduleIntent(workspace);first.prepare(record)
            record=first.advance(record,HistorySyncSchedulePhase.DATABASE_APPLIED);record=first.advance(record,HistorySyncSchedulePhase.PREFERENCES_APPLIED)
            first.advance(record,HistorySyncSchedulePhase.COMPLETE)
            val next=HistorySyncScheduleJournal(root,workspace,"e".repeat(64),key,{})
            val prepared=scheduleIntent(workspace,"e".repeat(64));next.prepare(prepared);assertEquals(prepared,next.current())
        }
    }
    @Test fun missingPointerPreservesRetainedRecordsAndCannotBecomeAnEmptyJournal() {
        key().use{key->val root=temp.newFolder();val files=HistorySyncScheduleJournal(root,workspace,"b".repeat(64),key,{})
            files.prepare(scheduleIntent(workspace));val retained=root.listFiles()!!.single{it.extension=="intent"}.readBytes()
            check(File(root,"schedule-journal.json").delete())
            try{files.status();fail()}catch(_:IllegalStateException){}
            try{files.prepare(scheduleIntent(workspace));fail()}catch(_:IllegalStateException){}
            assertArrayEquals(retained,root.listFiles()!!.single{it.extension=="intent"}.readBytes())
        }
    }
    @Test fun unpublishedCiphertextAfterFailedDirectoryBarrierIsRetainedForOwnerRecovery() {
        key().use{key->val root=temp.newFolder()
            val files=HistorySyncScheduleJournal(root,workspace,"b".repeat(64),key,{throw IOException("Uncertain staged intent")})
            try{files.prepare(scheduleIntent(workspace));fail()}catch(_:IOException){}
            assertFalse(File(root,"schedule-journal.json").exists());assertEquals(1,root.listFiles()!!.count{it.extension=="intent"})
            try{files.current();fail()}catch(_:IllegalStateException){}
        }
    }
    @Test fun metadataOnlyStartupInspectionCannotReadOrWriteEncryptedIntentsWithoutAKey() {
        key().use{key->val root=temp.newFolder();val writer=HistorySyncScheduleJournal(root,workspace,"b".repeat(64),key,{})
            val record=scheduleIntent(workspace);writer.prepare(record);val before=root.listFiles()!!.map{it.name}.toSet()
            val reader=HistorySyncScheduleJournal(root,workspace,"b".repeat(64),null,{})
            assertTrue(reader.status()!!.pending)
            try{reader.current();fail()}catch(_:IllegalStateException){}
            try{reader.advance(record,HistorySyncSchedulePhase.DATABASE_APPLIED);fail()}catch(_:IllegalStateException){}
            assertEquals(before,root.listFiles()!!.map{it.name}.toSet());assertEquals(record,writer.current())
        }
    }
}
