package com.forgemind.app

import com.forgemind.app.data.archive.SettingsBackupCipher
import com.forgemind.app.data.config.*
import com.forgemind.app.data.recovery.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.UUID

/** Pure file/crypto/configuration protocol; native DB verification and Activity integration are separate. */
class RecoveryCompanionConfigurationTests {
    @get:Rule val temp=TemporaryFolder()
    private inner class Fixture {
        val root=temp.newFolder();val db=File(root,"db").also{check(it.mkdir())}
        val selection=DatabaseSelectionFiles(File(root,"routing"),db,{})
        val attempts=RecoveryAttemptFiles(File(root,"attempts"),db,{})
        val gate=ConfigurationWriteGate();val cipher=TestConfigurationCipher()
        val files=ConfigurationJournalFiles(File(root,"configuration"),File(root,"configuration-route.json"),cipher)
        val before=configuration();val imported=configuration("after")
        val after=ConfigurationDocuments.desired(imported,before)
        val parts=ConfigurationPart.entries.associateWith{before}.toMutableMap()
        val writes=mutableListOf<ConfigurationPart>()
        var fail:ConfigurationPart?=null
        val target=object:ConfigurationTarget {
            override suspend fun snapshot()=before
            override fun validate(document:ConfigurationDocument)=ConfigurationDocuments.validate(document)
            override suspend fun matches(part:ConfigurationPart,document:ConfigurationDocument)=parts.getValue(part)==document
            override suspend fun apply(part:ConfigurationPart,document:ConfigurationDocument)=gate.write {
                writes+=part;parts[part]=document
                if(fail==part){fail=null;throw IOException("synthetic component interruption")}
            }
        }
        val source=SettingsBackupCipher.encrypt(ConfigurationDocuments.encode(imported),ownerPassword())
        val creating:RecoveryAttemptRecord
        val plan:DatabaseSelectionPlan
        fun controller()=RecoveryCompanionConfiguration(selection,files,gate)
        init {
            File(db,"forgemind.db").writeText("ORIGINAL_DB_END");val old=selection.initialize(true)
            val zip=File(root,"input.zip").also{it.writeText("synthetic verified archive")}
            creating=attempts.create(zip,attempts.digest(zip),old.active,old,selection.rawFingerprint(),"QUEUE_END","FEATURE_END")
            File(db,creating.target).writeText("checked native candidate")
            plan=selection.planRestored(creating.target,old.revision,creating.sourceFingerprint)
        }
        suspend fun prepared():RecoveryAttemptRecord {
            val companion=ConfigurationDocuments.preview(source,ownerPassword()){}.use{controller().stage(it,plan,target)}
            return attempts.preparedWithConfiguration(creating,UUID.randomUUID().toString(),emptyList(),companion)
        }
        fun choose(record:RecoveryAttemptRecord):RecoveryAttemptRecord {selection.publishPlan(plan);return attempts.selected(record)}
    }
    @Test fun stageOnlyWritesUnselectedConnectionsAndRetainsGenuineEncryptedSnapshots()=runBlocking {
        val f=Fixture();val record=f.prepared();val companion=record.configuration!!
        assertEquals(f.plan.source,f.selection.read());assertNull(f.files.current());assertEquals(listOf(ConfigurationPart.CONNECTIONS),f.writes)
        assertTrue(f.parts.filterKeys{it!=ConfigurationPart.CONNECTIONS}.values.all{it==f.before})
        val candidate=f.files.checkedCandidate(companion.id,companion.candidateFingerprint)
        assertEquals(f.before to f.after,f.files.candidateSnapshots(candidate));assertEquals(companion.binding,candidate.journal.binding)
        assertTrue(f.gate.frozen)
    }
    @Test fun previewVerificationDoesNotSelectConfigurationOrAcquireANewPersistentLease()=runBlocking {
        val f=Fixture();val record=f.prepared();f.controller().releaseUncommitted(record.configuration!!)
        assertFalse(f.gate.frozen);f.controller().verify(record)
        assertFalse(f.gate.frozen);assertNull(f.files.current());assertEquals(f.plan.source,f.selection.read())
    }
    @Test fun selectedRecoveryAppliesAllGlobalsWithoutRewritingPreparedConnections()=runBlocking {
        val f=Fixture();val ready=f.prepared();val selected=f.choose(ready);f.controller().resume(selected,f.target)
        assertEquals(1,f.writes.count{it==ConfigurationPart.CONNECTIONS});assertTrue(f.parts.values.all{it==f.after})
        assertEquals(ConfigurationPhase.COMPLETE,f.files.current()!!.phase)
        val complete=f.attempts.completed(selected);f.controller().releaseAfterStartup(complete)
        assertFalse(f.gate.frozen);assertEquals("ORIGINAL_DB_END",File(f.db,"forgemind.db").readText())
    }
    @Test fun globalResumeIsRejectedBeforeThePlannedDatabaseHasBeenChosen()=runBlocking {
        val f=Fixture();val ready=f.prepared();val selected=f.attempts.selected(ready)
        try{f.controller().resume(selected,f.target);fail()}catch(_:IllegalStateException){}
        assertNull(f.files.current());assertTrue(f.parts.filterKeys{it!=ConfigurationPart.CONNECTIONS}.values.all{it==f.before})
    }
    @Test fun changedConnectionsAfterSelectionAreNotSilentlyOverwritten()=runBlocking {
        val f=Fixture();val selected=f.choose(f.prepared());f.parts[ConfigurationPart.CONNECTIONS]=configuration("unrelated")
        try{f.controller().resume(selected,f.target);fail()}catch(_:IllegalStateException){}
        assertEquals(configuration("unrelated"),f.parts[ConfigurationPart.CONNECTIONS]);assertEquals(1,f.writes.size)
        assertTrue(f.files.current()!!.pending)
    }
    @Test fun modifiedLocalSnapshotFailsBeforeDatabaseOrConfigurationPublication()=runBlocking {
        val f=Fixture();val ready=f.prepared();val companion=ready.configuration!!
        File(f.root,"configuration/${companion.id}/before.bin").appendText("changed")
        try{f.controller().verify(ready);fail()}catch(_:IllegalStateException){}
        assertEquals(f.plan.source,f.selection.read());assertNull(f.files.current())
    }
    @Test fun failedUnselectedConnectionWriteRetainsSourcesAndReleasesOnlyItsLease()=runBlocking {
        val f=Fixture();f.fail=ConfigurationPart.CONNECTIONS
        try{ConfigurationDocuments.preview(f.source,ownerPassword()){}.use{f.controller().stage(it,f.plan,f.target)};fail()}catch(_:IOException){}
        assertFalse(f.gate.frozen);assertNull(f.files.current());assertEquals(f.plan.source,f.selection.read())
        assertEquals(3,f.files.ownerFiles.list().size);assertTrue(f.attempts.file(f.creating.id,"input.zip").isFile)
    }
    @Test fun interruptedGlobalWriteResumesWithoutRenormalizingOrChangingDbConnections()=runBlocking {
        val f=Fixture();val selected=f.choose(f.prepared());f.fail=ConfigurationPart.PREFERENCES
        try{f.controller().resume(selected,f.target);fail()}catch(_:IOException){}
        assertTrue(f.files.current()!!.pending);f.controller().resume(selected,f.target)
        assertEquals(ConfigurationPhase.COMPLETE,f.files.current()!!.phase);assertTrue(f.parts.values.all{it==f.after})
        assertEquals(1,f.writes.count{it==ConfigurationPart.CONNECTIONS})
    }
    @Test fun historicalCompletionDoesNotReplayOverLaterOwnerChanges()=runBlocking {
        val f=Fixture();val selected=f.choose(f.prepared());f.controller().resume(selected,f.target)
        val complete=f.attempts.completed(selected);f.controller().releaseAfterStartup(complete)
        val writes=f.writes.size;f.parts.keys.forEach{f.parts[it]=configuration("later")}
        f.controller().releaseAfterStartup(complete)
        assertEquals(writes,f.writes.size);assertTrue(f.parts.values.all{it==configuration("later")})
    }
    @Test fun previewCannotTakeAnUnrelatedConfigurationLease()=runBlocking {
        val f=Fixture();val ready=f.prepared();f.controller().releaseUncommitted(ready.configuration!!);f.gate.freeze("another-owner")
        try{f.controller().verify(ready);fail()}catch(_:IllegalStateException){}
        assertEquals("another-owner",f.gate.currentOwner);assertNull(f.files.current())
    }
    @Test fun completedSettingsAreRecheckedWhileTheParentDatabaseAttemptIsStillPending()=runBlocking {
        val f=Fixture();val selected=f.choose(f.prepared());f.controller().resume(selected,f.target)
        f.parts[ConfigurationPart.PREFERENCES]=configuration("unrelated")
        val writes=f.writes.size
        try{f.controller().resume(selected,f.target);fail()}catch(_:IllegalStateException){}
        assertEquals(writes,f.writes.size);assertEquals(RecoveryAttemptPhase.SELECTED,f.attempts.read(selected.id).phase)
        assertTrue(f.gate.frozen)
    }
    @Test fun completedSettingsCanFinishTheSameParentWithoutReplayingComponentWrites()=runBlocking {
        val f=Fixture();val selected=f.choose(f.prepared());f.controller().resume(selected,f.target)
        val writes=f.writes.toList();f.controller().resume(selected,f.target)
        assertEquals(writes,f.writes);assertEquals(ConfigurationPhase.COMPLETE,f.files.current()!!.phase)
        assertTrue(f.gate.frozen)
    }

}
