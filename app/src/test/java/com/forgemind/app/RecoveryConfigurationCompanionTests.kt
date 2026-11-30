package com.forgemind.app

import com.forgemind.app.data.recovery.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.UUID

/** Metadata/file protocol only; applying owner settings and Android lifecycle integration follow separately. */
class RecoveryConfigurationCompanionTests {
    @get:Rule val temporary=TemporaryFolder()
    private inner class Fixture(initialized:Boolean=true,damagedRoute:Boolean=false) {
        val root=temporary.newFolder();val db=File(root,"databases").also{check(it.mkdir())}
        val state=File(root,"routing");val attempts=RecoveryAttemptFiles(File(root,"attempts"),db,{})
        var hook:((File)->Unit)?=null
        val route=DatabaseSelectionFiles(state,db,{hook?.invoke(it)})
        val plan:DatabaseSelectionPlan
        val record:RecoveryAttemptRecord
        init {
            if(initialized)File(db,"forgemind.db").writeText("ORIGINAL_END")
            val source=route.initialize(false)
            if(!initialized)File(db,"forgemind.db").writeText("ORIGINAL_END")
            if(damagedRoute)File(state,"database-choice.json").writeText("DAMAGED_SELECTION_END")
            val input=File(root,"input.zip").also{it.writeText("synthetic verified ZIP bytes")}
            val creating=attempts.create(input,attempts.digest(input),"forgemind.db",if(damagedRoute)null else source,
                route.rawFingerprint(),"QUEUED_END","FEATURE_END")
            File(db,creating.target).writeText("checked candidate DB")
            plan=if(damagedRoute)route.planRepairRestored(creating.target,creating.sourceFingerprint)
                else route.planRestored(creating.target,source.revision,creating.sourceFingerprint)
            val companion=RecoveryConfigurationCompanion(UUID.randomUUID().toString(),"c".repeat(64),plan)
            record=attempts.preparedWithConfiguration(creating,UUID.randomUUID().toString(),emptyList(),companion)
        }
    }
    @Test fun linkedPlanRunsVerificationBeforeSelectionAndFinishAfterTheExactBinding()=runBlocking {
        val f=Fixture();val events=mutableListOf<String>()
        val selected=RecoveryAttemptCommit(f.route).publish(f.record,verify={
            assertEquals(f.plan.source,f.route.read());f.attempts.verifyPrepared(f.record);events+="verify"
        },onSelected={value->assertEquals(f.plan.selected,value);events+="selected"},finish={value->
            assertEquals(f.record.configuration!!.binding.selection,f.route.rawFingerprint())
            assertEquals(value.active,checkNotNull(f.record.configuration).binding.database);events+="finish"
        })
        assertEquals(listOf("verify","selected","finish"),events);assertEquals(f.plan.selected,selected)
        assertEquals("ORIGINAL_END",File(f.db,"forgemind.db").readText());assertTrue(f.attempts.file(f.record.id,"input.zip").isFile)
    }
    @Test fun uncertainSelectionSyncDoesNotRecomputeTheLinkedBinding()=runBlocking {
        val f=Fixture();var fail=true
        f.hook={if(fail && runCatching{f.route.read()==f.plan.selected}.getOrDefault(false)){fail=false;throw IOException("synthetic selection sync failure")}}
        var finished=false
        RecoveryAttemptCommit(f.route).publish(f.record,verify={f.attempts.verifyPrepared(f.record)},onSelected={},finish={
            f.route.publishPlan(f.plan);assertEquals(f.plan.selectedFingerprint,f.route.rawFingerprint());finished=true
        })
        assertTrue(finished);assertEquals(1L,f.route.read().revision)
    }
    @Test fun postSelectionFailureResumesTheSamePlanWithoutAnotherRevision()=runBlocking {
        val f=Fixture()
        try{RecoveryAttemptCommit(f.route).publish(f.record,verify={f.attempts.verifyPrepared(f.record)},onSelected={},finish={
            f.attempts.selected(f.record);throw IOException("synthetic post-selection interruption")
        });fail()}catch(_:IOException){}
        val selected=f.attempts.read(f.record.id);assertEquals(RecoveryAttemptPhase.SELECTED,selected.phase)
        val chosen=RecoveryAttemptCommit(f.route).publish(selected,verify={f.attempts.verifyPrepared(selected)},onSelected={},finish={
            f.attempts.completed(selected)
        })
        assertEquals(f.plan.selected,chosen);assertEquals(1L,chosen.revision);assertFalse(f.attempts.pending(f.record.target))
    }
    @Test fun mismatchedSourceDescriptorFailsBeforeVerificationOrAnyCallback()=runBlocking {
        val f=Fixture();val companion=f.record.configuration!!
        val wrong=f.record.copy(configuration=companion.copy(selection=f.plan.copy(sourceFingerprint="d".repeat(64))))
        var calls=0
        try{RecoveryAttemptCommit(f.route).publish(wrong,verify={calls++},onSelected={calls++},finish={calls++});fail()}catch(_:IllegalArgumentException){}
        assertEquals(0,calls);assertEquals(f.plan.source,f.route.read())
    }
    @Test fun unsupportedVersionCannotBypassTheCompanionSchemaCheck()=runBlocking {
        val f=Fixture();var calls=0
        try{RecoveryAttemptCommit(f.route).publish(f.record.copy(version=3),verify={calls++},onSelected={calls++},finish={calls++});fail()}catch(_:IllegalArgumentException){}
        assertEquals(0,calls);assertEquals(f.plan.source,f.route.read())
    }
    @Test fun sameRevisionInitializationChangeDoesNotPublishTheCompanionSelection()=runBlocking {
        val f=Fixture(initialized=false);f.route.markInitialized(f.plan.source!!);var finished=false
        try{RecoveryAttemptCommit(f.route).publish(f.record,verify={f.attempts.verifyPrepared(f.record)},onSelected={},finish={finished=true});fail()}catch(_:IllegalStateException){}
        assertFalse(finished);assertEquals(0L,f.route.read().revision);assertEquals("forgemind.db",f.route.read().active)
    }
    @Test fun alreadySelectedLogicalValuesWithAnotherFingerprintDoNotRunGlobals()=runBlocking {
        val f=Fixture();f.route.publishPlan(f.plan)
        val file=File(f.state,"database-choice.json");file.writeText(" "+file.readText())
        assertEquals(f.plan.selected,f.route.read());var calls=0
        try{RecoveryAttemptCommit(f.route).publish(f.record,verify={f.attempts.verifyPrepared(f.record)},onSelected={calls++},finish={calls++});fail()}catch(_:IllegalStateException){}
        assertEquals(0,calls);assertNotEquals(f.plan.selectedFingerprint,f.route.rawFingerprint())
    }
    @Test fun changedPreparedDatabaseStillFailsBeforeChoosingTheTarget()=runBlocking {
        val f=Fixture();File(f.db,f.record.target).appendText("CHANGED");var selected=false
        try{RecoveryAttemptCommit(f.route).publish(f.record,verify={f.attempts.verifyPrepared(f.record)},onSelected={selected=true},finish={});fail()}catch(_:IllegalStateException){}
        assertFalse(selected);assertEquals(f.plan.source,f.route.read());assertTrue(f.attempts.file(f.record.id,"input.zip").isFile)
    }
    @Test fun companionCanBindAnExplicitRepairOfADamagedSelection()=runBlocking {
        val f=Fixture(damagedRoute=true);assertNull(f.record.source)
        RecoveryAttemptCommit(f.route).publish(f.record,verify={f.attempts.verifyPrepared(f.record)},onSelected={},finish={
            assertEquals(f.plan.selectedFingerprint,f.route.rawFingerprint())
        })
        assertEquals(0L,f.route.read().revision);assertEquals(f.record.target,f.route.read().active)
        assertEquals("DAMAGED_SELECTION_END",File(f.state,"database-choice.previous.json").readText())
    }

    @Test fun selectedCompanionAllowsVolatileShmAndEmptyWalWithoutLosingPersistentDbVerification() {
        val f=Fixture();val selected=f.attempts.selected(f.record)
        File(f.db,selected.target+"-shm").writeText("volatile SQLite index")
        File(f.db,selected.target+"-wal").writeBytes(byteArrayOf())
        f.attempts.verifyPrepared(selected)
        assertEquals("checked candidate DB",File(f.db,selected.target).readText())
    }
    @Test fun unselectedCompanionStillRequiresTheExactPreparedFileSet() {
        val f=Fixture();File(f.db,f.record.target+"-shm").writeText("new index before selection")
        assertThrows(IllegalStateException::class.java){f.attempts.verifyPrepared(f.record)}
        assertTrue(File(f.db,f.record.target+"-shm").isFile)
    }
    @Test fun selectedCompanionRejectsNonemptyWalAndHotJournalInsteadOfIgnoringThem() {
        for(suffix in listOf("-wal","-journal")) {
            val f=Fixture();val selected=f.attempts.selected(f.record)
            File(f.db,selected.target+suffix).writeText("UNEXPECTED_NATIVE_TRANSACTION")
            assertThrows(IllegalStateException::class.java){f.attempts.verifyPrepared(selected)}
            assertEquals("UNEXPECTED_NATIVE_TRANSACTION",File(f.db,selected.target+suffix).readText())
        }
    }
    @Test fun selectedCompanionNeverAcceptsChangedMainDatabaseContent() {
        val f=Fixture();val selected=f.attempts.selected(f.record)
        File(f.db,selected.target).appendText("CHANGED");File(f.db,selected.target+"-wal").writeBytes(byteArrayOf())
        File(f.db,selected.target+"-shm").writeText("volatile index")
        assertThrows(IllegalStateException::class.java){f.attempts.verifyPrepared(selected)}
    }
}
