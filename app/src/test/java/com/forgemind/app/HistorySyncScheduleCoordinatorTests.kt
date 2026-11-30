package com.forgemind.app

import com.forgemind.app.data.config.ConfigurationWriteGate
import com.forgemind.app.data.sync.*
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.UUID

class HistorySyncScheduleCoordinatorTests {
    @get:Rule val temp=TemporaryFolder()
    private inner class Store:HistorySyncScheduleStore {
        override val gate=ConfigurationWriteGate{HistorySyncScheduleWriteBlocked()}
        var tasks=listOf(syncTask());var writes=0;var failAfterWrite=false;var beforeReplace:()->Unit={}
        override fun capture()=HistorySyncSchedulePolicy.capture(tasks)
        override fun replace(before:List<ScheduledPrompt>,after:List<ScheduledPrompt>)=gate.writeNow {
            beforeReplace()
            check(tasks==before || tasks==after);tasks=after;writes++
            if(failAfterWrite){failAfterWrite=false;throw IOException("Synthetic uncertain preference commit")}
        }
    }
    private inner class Fixture {
        val workspace=UUID.randomUUID().toString();val root=temp.newFolder()
        val key=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()})
        val files=HistorySyncScheduleJournal(root,workspace,"b".repeat(64),key,{})
        val store=Store();var db="a".repeat(64);var blocks=0;var reads=0;var binding="b".repeat(64)
        var guard:suspend (suspend ()->Unit)->Unit={action->action()}
        fun coordinator()=HistorySyncScheduleCoordinator(files,store,{reads++;db},{binding},{action->guard(action)},{blocks++})
        val desired=listOf(HistorySyncSchedulePolicy.wire(syncTask(prompt="Changed remotely")))
        val change=HistorySyncDatabaseChange("a".repeat(64),"c".repeat(64),"d".repeat(64))
    }
    @Test fun productionParticipantFreezesDuringDatabaseThenDisablesChangedRemoteSchedule()=runBlocking<Unit> {
        val f=Fixture();try {
            f.coordinator().apply(f.store.capture(),f.desired,f.change) {
                assertTrue(f.store.gate.frozen);assertEquals(0,f.store.writes);f.db=f.change.after
            }
            assertFalse(f.store.gate.frozen);assertEquals(1,f.store.writes);assertFalse(f.store.tasks.single().enabled)
            assertEquals(HistorySyncSchedulePhase.COMPLETE,f.files.status()!!.phase);assertEquals(0,f.blocks)
        }finally{f.key.close()}
    }
    @Test fun failedUncommittedDatabaseAbortsWithoutChangingPreferences()=runBlocking<Unit> {
        val f=Fixture();try {
            val before=f.store.tasks
            try{f.coordinator().apply(f.store.capture(),f.desired,f.change){throw IOException("Native rollback")};fail()}catch(_:IOException){}
            assertEquals(before,f.store.tasks);assertFalse(f.store.gate.frozen)
            assertEquals(HistorySyncSchedulePhase.ABORTED,f.files.status()!!.phase);assertEquals(0,f.blocks)
        }finally{f.key.close()}
    }
    @Test fun uncertainNativeCommitBlocksBeforeReturningThenStartupFinishesWithoutReplayingDb()=runBlocking<Unit> {
        val f=Fixture();try {
            try{f.coordinator().apply(f.store.capture(),f.desired,f.change){f.db=f.change.after;throw IOException("Uncertain native commit")};fail()}catch(_:IOException){}
            assertTrue(f.store.gate.frozen);assertEquals(1,f.blocks);assertEquals(0,f.store.writes)
            f.coordinator().startup()
            assertEquals(HistorySyncSchedulePhase.COMPLETE,f.files.status()!!.phase);assertFalse(f.store.gate.frozen);assertEquals(1,f.store.writes)
        }finally{f.key.close()}
    }
    @Test fun uncertainPreferencesMemoryIsRecommittedBeforeCompletion()=runBlocking<Unit> {
        val f=Fixture();try {
            f.store.failAfterWrite=true
            try{f.coordinator().apply(f.store.capture(),f.desired,f.change){f.db=f.change.after};fail()}catch(_:IOException){}
            assertTrue(f.store.gate.frozen);assertEquals(1,f.blocks);assertEquals(1,f.store.writes)
            f.coordinator().startup()
            assertEquals(2,f.store.writes);assertEquals(HistorySyncSchedulePhase.COMPLETE,f.files.status()!!.phase);assertFalse(f.store.gate.frozen)
        }finally{f.key.close()}
    }
    @Test fun preparedButUntouchedStartupAbortsAndPreservesOriginalActivation()=runBlocking<Unit> {
        val f=Fixture();try {
            f.files.prepare(scheduleIntent(f.workspace));val before=f.store.tasks;f.coordinator().startup()
            assertEquals(before,f.store.tasks);assertEquals(0,f.store.writes);assertFalse(f.store.gate.frozen)
            assertEquals(HistorySyncSchedulePhase.ABORTED,f.files.status()!!.phase)
        }finally{f.key.close()}
    }
    @Test fun concurrentUnknownDatabaseIsBlockedWithoutPreferenceWritesOrReset()=runBlocking<Unit> {
        val f=Fixture();try {
            f.files.prepare(scheduleIntent(f.workspace));f.db="f".repeat(64)
            try{f.coordinator().startup();fail()}catch(_:IllegalStateException){}
            assertEquals(0,f.store.writes);assertTrue(f.store.gate.frozen);assertEquals(1,f.blocks)
            assertEquals(HistorySyncSchedulePhase.PREPARED,f.files.status()!!.phase)
        }finally{f.key.close()}
    }
    @Test fun staleLocalActivationIsRejectedBeforeAnIntentOrDatabaseMutation()=runBlocking<Unit> {
        val f=Fixture();try {
            val before=f.store.capture();f.store.tasks=f.store.tasks.map{it.copy(enabled=false)}
            try{f.coordinator().apply(before,f.desired,f.change){fail("Database must not run")};fail()}catch(_:IllegalStateException){}
            assertNull(f.files.status());assertFalse(f.store.gate.frozen);assertEquals(0,f.blocks)
        }finally{f.key.close()}
    }
    @Test fun completedHistoryDoesNotReplayAgainstANewDbOrRequireOldKey()=runBlocking<Unit> {
        val f=Fixture()
        f.coordinator().apply(f.store.capture(),f.desired,f.change){f.db=f.change.after}
        val writes=f.store.writes;val reads=f.reads;f.binding="e".repeat(64);f.key.close()
        f.coordinator().startup()
        assertEquals(writes,f.store.writes);assertEquals(reads,f.reads)
    }
    @Test fun onlyScheduleChangesCanFinishWhenTheDatabaseAlreadyHasTheExactDesiredState()=runBlocking<Unit> {
        val f=Fixture();try {
            val record=scheduleIntent(f.workspace,beforeDb=f.db,afterDb=f.db);f.files.prepare(record)
            f.coordinator().startup();assertEquals(record.after,f.store.tasks);assertFalse(f.store.gate.frozen)
            assertEquals(HistorySyncSchedulePhase.COMPLETE,f.files.status()!!.phase)
        }finally{f.key.close()}
    }
    @Test fun preferenceCommitAndCompletionAreInsideTheRequiredDatabaseGuard()=runBlocking<Unit> {
        val f=Fixture();try {
            var held=false;var guards=0
            f.store.beforeReplace={assertTrue(held);assertEquals(HistorySyncSchedulePhase.DATABASE_APPLIED,f.files.status()!!.phase)}
            f.guard={action->
                guards++;assertEquals(HistorySyncSchedulePhase.PREPARED,f.files.status()!!.phase);held=true
                try{action();assertEquals(HistorySyncSchedulePhase.COMPLETE,f.files.status()!!.phase)}finally{held=false}
            }
            f.coordinator().apply(f.store.capture(),f.desired,f.change){f.db=f.change.after}
            assertEquals(1,guards);assertFalse(held);assertFalse(f.store.gate.frozen)
        }finally{f.key.close()}
    }
    @Test fun databaseChangedBeforeGuardAcquisitionCannotPublishCompletionOrPreferences()=runBlocking<Unit> {
        val f=Fixture();try {
            f.guard={action->f.db="f".repeat(64);action()}
            try{f.coordinator().apply(f.store.capture(),f.desired,f.change){f.db=f.change.after};fail()}catch(_:IllegalStateException){}
            assertEquals(0,f.store.writes);assertEquals(1,f.blocks);assertTrue(f.store.gate.frozen)
            assertEquals(HistorySyncSchedulePhase.PREPARED,f.files.status()!!.phase)
        }finally{f.key.close()}
    }
    @Test fun missingPointerAtStartupBlocksDispatchWithoutOpeningOrChangingDatabase()=runBlocking<Unit> {
        val f=Fixture();try {
            f.files.prepare(scheduleIntent(f.workspace))
            check(java.io.File(f.root,"schedule-journal.json").delete())
            try{f.coordinator().startup();fail()}catch(_:IllegalStateException){}
            assertEquals(1,f.blocks);assertEquals(0,f.reads);assertEquals(0,f.store.writes)
        }finally{f.key.close()}
    }
}
