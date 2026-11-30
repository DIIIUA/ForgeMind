package com.forgemind.app

import com.forgemind.app.data.config.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private class TestConfigurationTarget:ConfigurationTarget {
    val parts=ConfigurationPart.entries.associateWith{configuration()}.toMutableMap()
    var fail:ConfigurationPart?=null;var failAfterWrite=false
    val writes=mutableListOf<ConfigurationPart>()
    override suspend fun snapshot()=configuration()
    override fun validate(document:ConfigurationDocument)=ConfigurationDocuments.validate(document)
    override suspend fun apply(part:ConfigurationPart,document:ConfigurationDocument) {
        writes+=part
        if(fail==part && !failAfterWrite)error("synthetic before write")
        parts[part]=document
        if(fail==part && failAfterWrite)error("synthetic after write")
    }
    override suspend fun matches(part:ConfigurationPart,document:ConfigurationDocument)=parts.getValue(part)==document
}
class ConfigurationCoordinatorTests {
    @get:Rule val temporary=TemporaryFolder()
    private fun preview()=ConfigurationPreview(configuration("after"),"encrypted-owner-input".toByteArray(),com.forgemind.app.data.archive.SettingsBackupCipher.writer("synthetic-password-123".toCharArray()))
    private fun files(root:File,cipher:TestConfigurationCipher)=ConfigurationJournalFiles(File(root,"stages"),File(root,"route.json"),cipher)
    @Test fun everyComponentIsAppliedAndVerifiedBeforeCompletion()=runBlocking {
        val target=TestConfigurationTarget();val files=files(temporary.newFolder(),TestConfigurationCipher());val gate=ConfigurationWriteGate();var completed=false
        val coordinator=ConfigurationCoordinator(gate,files,::configurationBinding,target,completed={completed=true})
        preview().use{coordinator.prepare(it)};assertTrue(target.writes.isEmpty());coordinator.resume()
        assertEquals(ConfigurationPart.entries,target.writes);assertTrue(completed);assertTrue(gate.frozen)
        assertEquals(ConfigurationPhase.COMPLETE,files.current()!!.phase)
    }
    @Test fun processDeathBeforeOrAfterEveryComponentResumesToTheSameOutcome()=runBlocking {
        for(part in ConfigurationPart.entries)for(afterWrite in listOf(false,true)) {
            val root=temporary.newFolder();val cipher=TestConfigurationCipher();val files=files(root,cipher);val target=TestConfigurationTarget()
            val first=ConfigurationCoordinator(ConfigurationWriteGate(),files,::configurationBinding,target)
            preview().use{first.prepare(it)};target.fail=part;target.failAfterWrite=afterWrite
            try{first.resume();fail()}catch(_:IllegalStateException){}
            assertTrue(files.current()!!.pending);target.fail=null
            val second=ConfigurationCoordinator(ConfigurationWriteGate(),files(root,cipher),::configurationBinding,target)
            second.startup();assertEquals(ConfigurationPhase.COMPLETE,files.current()!!.phase)
            val desired=ConfigurationDocuments.desired(configuration("after"),configuration())
            assertTrue(target.parts.values.all{it==desired})
        }
    }
    @Test fun explicitRollbackRestoresAllBeforeValuesWithoutDiscardingSource()=runBlocking {
        val target=TestConfigurationTarget();val files=files(temporary.newFolder(),TestConfigurationCipher())
        val coordinator=ConfigurationCoordinator(ConfigurationWriteGate(),files,::configurationBinding,target)
        preview().use{coordinator.prepare(it)};target.fail=ConfigurationPart.SKILLS;target.failAfterWrite=true
        try{coordinator.resume()}catch(_:IllegalStateException){}
        target.fail=null;coordinator.resume(rollback=true)
        assertEquals(ConfigurationPhase.ROLLED_BACK,files.current()!!.phase);assertTrue(target.parts.values.all{it==configuration()})
        assertArrayEquals("encrypted-owner-input".toByteArray(),files.original())
    }
    @Test fun rollbackInterruptedAfterWriteContinuesRollbackRatherThanReapplyingImport()=runBlocking {
        val root=temporary.newFolder();val cipher=TestConfigurationCipher();val files=files(root,cipher);val target=TestConfigurationTarget()
        val coordinator=ConfigurationCoordinator(ConfigurationWriteGate(),files,::configurationBinding,target)
        preview().use{coordinator.prepare(it)};target.fail=ConfigurationPart.LANGUAGE
        try{coordinator.resume()}catch(_:IllegalStateException){}
        target.fail=ConfigurationPart.SKILLS;target.failAfterWrite=true
        try{coordinator.resume(true)}catch(_:IllegalStateException){}
        assertEquals(ConfigurationPhase.ROLLING_BACK,files.current()!!.phase);target.fail=null
        ConfigurationCoordinator(ConfigurationWriteGate(),files(root,cipher),::configurationBinding,target).startup()
        assertEquals(ConfigurationPhase.ROLLED_BACK,files.current()!!.phase);assertTrue(target.parts.values.all{it==configuration()})
    }
    @Test fun changedDatabaseSelectionPreventsAllWrites()=runBlocking {
        val files=files(temporary.newFolder(),TestConfigurationCipher());val target=TestConfigurationTarget();var binding=configurationBinding()
        val coordinator=ConfigurationCoordinator(ConfigurationWriteGate(),files,{binding},target)
        preview().use{coordinator.prepare(it)};binding=binding.copy(revision=5)
        try{coordinator.resume();fail()}catch(_:IllegalStateException){}
        assertTrue(target.writes.isEmpty());assertTrue(files.current()!!.pending)
    }
    @Test fun unrelatedModificationIsPreservedAndBlocksRecovery()=runBlocking {
        val files=files(temporary.newFolder(),TestConfigurationCipher());val target=TestConfigurationTarget()
        val coordinator=ConfigurationCoordinator(ConfigurationWriteGate(),files,::configurationBinding,target)
        preview().use{coordinator.prepare(it)};target.parts[ConfigurationPart.PROXY]=configuration("unrelated")
        try{coordinator.resume();fail()}catch(_:IllegalStateException){}
        assertEquals(configuration("unrelated"),target.parts[ConfigurationPart.PROXY]);assertTrue(files.current()!!.pending)
    }
    @Test fun completedHistoricalImportNeverReplaysOverLaterUserChanges()=runBlocking {
        val files=files(temporary.newFolder(),TestConfigurationCipher());val target=TestConfigurationTarget()
        val coordinator=ConfigurationCoordinator(ConfigurationWriteGate(),files,::configurationBinding,target)
        preview().use{coordinator.prepare(it)};coordinator.resume();target.writes.clear();target.parts[ConfigurationPart.PROXY]=configuration("later")
        ConfigurationCoordinator(ConfigurationWriteGate(),files,::configurationBinding,target).startup()
        assertTrue(target.writes.isEmpty());assertEquals(configuration("later"),target.parts[ConfigurationPart.PROXY])
    }
    @Test fun reportedFailureAfterDurableCompletionCanFinishWithoutReplayingWrites()=runBlocking {
        val root=temporary.newFolder();val cipher=TestConfigurationCipher();val target=TestConfigurationTarget();var fault=true;var completed=false
        val files=ConfigurationJournalFiles(File(root,"stages"),File(root,"route.json"),cipher){directory->
            val route=File(root,"route.json")
            if(fault && directory==root && route.isFile && route.readText().contains("COMPLETE")){fault=false;throw java.io.IOException("synthetic fsync acknowledgement failure")}
        }
        val coordinator=ConfigurationCoordinator(ConfigurationWriteGate(),files,::configurationBinding,target,completed={completed=true})
        preview().use{coordinator.prepare(it)}
        try{coordinator.resume();fail()}catch(_:java.io.IOException){}
        assertFalse(completed);assertEquals(ConfigurationPhase.COMPLETE,files.current()!!.phase);target.writes.clear()
        coordinator.resume();assertTrue(completed);assertTrue(target.writes.isEmpty())
    }
    @Test fun independentSnapshotsRemainExportableWhenTheLocalStagingKeyIsUnavailable()=runBlocking {
        val root=temporary.newFolder();val target=TestConfigurationTarget();val gate=ConfigurationWriteGate()
        val cipher=object:ConfigurationCipher {
            override fun encrypt(plain:ByteArray,aad:ByteArray):ByteArray=error("synthetic local key unavailable")
            override fun decrypt(encrypted:ByteArray,aad:ByteArray):ByteArray=error("synthetic local key unavailable")
        }
        val files=ConfigurationJournalFiles(File(root,"stages"),File(root,"route.json"),cipher)
        val coordinator=ConfigurationCoordinator(gate,files,::configurationBinding,target)
        preview().use{ready->
            try{coordinator.prepare(ready);fail()}catch(_:IllegalStateException){}
            assertThrows(IllegalStateException::class.java){ready.ownerCopies(java.util.UUID.randomUUID().toString(),configurationBinding(),configuration(),configuration())}
        }
        assertTrue(target.writes.isEmpty());assertFalse(gate.frozen);assertNull(files.current())
        val retained=files.ownerFiles.list().single{it.token.role==ConfigurationOwnerRole.BEFORE}
        assertTrue(retained.recordVerified && retained.encrypted)
        val output=java.io.ByteArrayOutputStream();files.ownerFiles.export(retained.token,output)
        val plain=com.forgemind.app.data.archive.SettingsBackupCipher.decrypt(output.toByteArray(),"synthetic-password-123".toCharArray())
        assertEquals(configuration(),ConfigurationDocuments.decode(plain))
    }
    @Test fun successfulPreparationRetainsPasswordSnapshotsBeforeAnyTargetWrite()=runBlocking {
        val target=TestConfigurationTarget();val files=files(temporary.newFolder(),TestConfigurationCipher())
        val coordinator=ConfigurationCoordinator(ConfigurationWriteGate(),files,::configurationBinding,target)
        val state=preview().use{coordinator.prepare(it)}
        assertTrue(target.writes.isEmpty());assertNotNull(state.ownerBefore);assertNotNull(state.ownerAfter)
        val artifacts=files.ownerFiles.list();assertEquals(3,artifacts.size)
        assertEquals(state.ownerBefore,artifacts.single{it.token.role==ConfigurationOwnerRole.BEFORE}.token.digest)
        assertEquals(state.ownerAfter,artifacts.single{it.token.role==ConfigurationOwnerRole.AFTER}.token.digest)
    }
}
