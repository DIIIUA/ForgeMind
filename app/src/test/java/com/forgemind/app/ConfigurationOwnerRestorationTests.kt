package com.forgemind.app

import com.forgemind.app.data.config.*
import com.forgemind.app.data.credentials.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.UUID

private class OwnerRestoreTarget:ConfigurationTarget {
    val parts=ConfigurationPart.entries.associateWith{if(it.ordinal%2==0)configuration() else configuration("after")}.toMutableMap()
    var failAfterWrite=false
    var writes=0
    override suspend fun snapshot()=configuration()
    override fun validate(document:ConfigurationDocument)=ConfigurationDocuments.validate(document)
    override suspend fun matches(part:ConfigurationPart,document:ConfigurationDocument)=parts.getValue(part)==document
    override suspend fun apply(part:ConfigurationPart,document:ConfigurationDocument) {
        parts[part]=document;writes++
        if(failAfterWrite && part==ConfigurationPart.PREFERENCES){failAfterWrite=false;throw IOException("synthetic component interruption")}
    }
}

/** Injected JVM files/ciphers: these do not claim Android Keystore, Room, process-death or UI acceptance. */
class ConfigurationOwnerRestorationTests {
    @get:Rule val temporary=TemporaryFolder()
    private inner class Fixture(val root:File,rollback:Boolean=false) {
        val cfgRoot=File(root,"config").also{check(it.mkdir())}
        val protectedRoot=File(root,"protected").also{check(it.mkdir())}
        val ownerRoot=File(root,"owner").also{check(it.mkdir())}
        val oldCipher=TestConfigurationCipher();val newCipher=TestConfigurationCipher();val protectedCipher=TestProtectedGenerationCipher()
        val target=OwnerRestoreTarget()
        var bound=configurationBinding()
        var fault:String?=null
        lateinit var intent:ConfigurationOwnerRestoreIntent
        private fun interrupt(point:String){if(fault==point){fault=null;throw IOException("synthetic $point interruption")}}
        fun configurationFiles(cipher:ConfigurationCipher=newCipher)=ConfigurationJournalFiles(File(cfgRoot,"stages"),File(cfgRoot,"route.json"),cipher){dir->
            if(dir==cfgRoot && this::intent.isInitialized && configurationFilesNoSync().current()?.id==intent.id)interrupt("configuration-route")
        }
        private fun configurationFilesNoSync()=ConfigurationJournalFiles(File(cfgRoot,"stages"),File(cfgRoot,"route.json"),newCipher)
        fun generations()=ProtectedStoreGenerations(File(protectedRoot,"generations"),protectedRoot,protectedCipher,{"b".repeat(64)},{dir->
            if(dir==protectedRoot){
                if(File(protectedRoot,"protected-store-route.json").exists())interrupt("protected-route")
                else if(File(protectedRoot,"protected-store-operation.json").exists())interrupt("protected-pointer")
            }
        })
        fun ownerFiles()=ConfigurationOwnerRestoreFiles(File(ownerRoot,"records"),File(ownerRoot,"route.json")){dir->
            if(dir==ownerRoot && File(ownerRoot,"route.json").exists())interrupt("owner-intent")
        }
        fun restorer():ConfigurationOwnerRestorer {
            val cfg=configurationFiles()
            val coordinator=ConfigurationCoordinator(ConfigurationWriteGate(),cfg,{bound},target)
            return ConfigurationOwnerRestorer(ownerFiles(),cfg,generations(),{bound}){back->coordinator.resume(back)}
        }
        init {
            val source="synthetic-encrypted-source".toByteArray()
            val oldId=UUID.randomUUID().toString()
            val old=ownerCopies(oldId).use{configurationFiles(oldCipher).prepare(oldId,bound,configuration(),configuration("after"),source,it)}
            val id=UUID.randomUUID().toString()
            val candidate=ownerCopies(id).use{configurationFiles().stageCandidate(id,bound,configuration(),configuration("after"),source,old,it,
                if(rollback)ConfigurationPhase.ROLLING_BACK else ConfigurationPhase.APPLYING)}
            val seeds=ProtectedStoreGenerations.STORES.associateWith{mapOf("records" to "SYNTHETIC_$it")}
            val keys=generations().stageCandidate(UUID.randomUUID().toString(),bound,seeds,source,"settings")
            intent=ConfigurationOwnerRestoreIntent(old,candidate,keys,rollback)
            oldCipher.unavailable=true
        }
        fun assertOriginalSelected(){assertEquals(intent.original,configurationFiles().current())}
    }
    private fun fixture(rollback:Boolean=false)=Fixture(temporary.newFolder(),rollback)

    @Test fun uncommittedCandidatesAreNeverSelectedByRecoveryStartup()=runBlocking {
        val f=fixture();f.restorer().finish()
        f.assertOriginalSelected();assertNull(f.generations().operation());assertNull(f.ownerFiles().current());assertEquals(0,f.target.writes)
    }
    @Test fun bothOwnerDirectionsUseTheOriginalDocumentsEvenWhenTheOldLocalKeyIsLost()=runBlocking {
        for(rollback in listOf(false,true)) {
            val f=fixture(rollback);val oldBytes=File(f.cfgRoot,"stages/${f.intent.original.id}/before.bin").readBytes()
            f.restorer().commit(f.intent);f.assertOriginalSelected();assertNull(f.generations().operation())
            f.restorer().finish()
            assertEquals(if(rollback)ConfigurationPhase.ROLLED_BACK else ConfigurationPhase.COMPLETE,f.configurationFiles().current()!!.phase)
            assertTrue(f.target.parts.values.all{it==if(rollback)configuration() else configuration("after")})
            assertFalse(f.ownerFiles().current()!!.pending)
            assertArrayEquals(oldBytes,File(f.cfgRoot,"stages/${f.intent.original.id}/before.bin").readBytes())
            assertTrue(File(f.cfgRoot,"stages/${f.intent.original.id}/owner-before.fms").isFile)
        }
    }
    @Test fun interruptionAtEitherPointerOrProtectedRouteResumesFromFreshObjects()=runBlocking {
        for(point in listOf("protected-pointer","protected-route","configuration-route")) {
            val f=fixture();f.restorer().commit(f.intent);f.fault=point
            try{f.restorer().finish();fail("expected interruption at $point")}catch(_:IOException){}
            assertTrue(f.ownerFiles().current()!!.pending)
            f.restorer().finish();assertFalse(f.ownerFiles().current()!!.pending)
            assertTrue(f.target.parts.values.all{it==configuration("after")})
            assertEquals(ProtectedGenerationPhase.COMPLETE,f.generations().operation()!!.phase)
        }
    }
    @Test fun committedIntentSurvivesAnUncertainDirectorySyncWithoutPrematurePublication()=runBlocking {
        val f=fixture();f.fault="owner-intent"
        assertThrows(IOException::class.java){f.restorer().commit(f.intent)}
        assertEquals(f.intent,f.ownerFiles().current());f.assertOriginalSelected();assertNull(f.generations().operation())
        f.restorer().finish();assertFalse(f.ownerFiles().current()!!.pending)
    }
    @Test fun interruptedComponentWriteKeepsItsDirectionAndResumesWithoutRegeneratingStores()=runBlocking {
        for(rollback in listOf(false,true)) {
            val f=fixture(rollback);f.restorer().commit(f.intent);f.target.failAfterWrite=true
            try{f.restorer().finish();fail()}catch(_:IOException){}
            assertTrue(f.ownerFiles().current()!!.pending)
            val selected=f.generations().route()
            f.restorer().finish();assertEquals(selected,f.generations().route())
            assertTrue(f.target.parts.values.all{it==if(rollback)configuration() else configuration("after")})
        }
    }
    @Test fun changedDatabaseSelectionRejectsCommittedRecoveryBeforeAnyPublication()=runBlocking {
        val f=fixture();f.restorer().commit(f.intent);f.bound=f.bound.copy(revision=f.bound.revision+1)
        try{f.restorer().finish();fail()}catch(_:IllegalStateException){}
        f.assertOriginalSelected();assertNull(f.generations().operation());assertEquals(0,f.target.writes)
    }
    @Test fun corruptCandidateIsRejectedBeforeCommittingTheOwnerDecision() {
        for(config in listOf(false,true)) {
            val f=fixture()
            val file=if(config)File(f.cfgRoot,"stages/${f.intent.id}/source.fms")else File(f.protectedRoot,"generations/${f.intent.protectedCandidate.operation.id}/source.bin")
            file.appendText("changed")
            assertThrows(IllegalStateException::class.java){f.restorer().commit(f.intent)}
            f.assertOriginalSelected();assertNull(f.ownerFiles().current());assertNull(f.generations().operation())
        }
    }
    @Test fun changedConfigurationAfterCommitIsNotOverwrittenAndDoesNotPublishNewKeys()=runBlocking {
        val f=fixture();f.restorer().commit(f.intent)
        val advanced=f.intent.original.copy(step=1);f.configurationFiles().advance(f.intent.original,advanced)
        try{f.restorer().finish();fail()}catch(_:IllegalStateException){}
        assertEquals(advanced,f.configurationFiles().current());assertNull(f.generations().operation());assertTrue(f.ownerFiles().current()!!.pending)
    }
    @Test fun terminalIntentDoesNotReplayOverLaterUserChangesOrADifferentDatabaseBinding()=runBlocking {
        val f=fixture();f.restorer().commit(f.intent);f.restorer().finish();val writes=f.target.writes
        val later=configuration("later");f.target.parts.keys.forEach{f.target.parts[it]=later}
        f.generations().replace(ProtectedStoreGenerations.PROVIDERS,mapOf("records" to "LATER_END"));f.bound=f.bound.copy(revision=99)
        f.restorer().finish()
        assertEquals(writes,f.target.writes);assertTrue(f.target.parts.values.all{it==later})
        assertEquals("LATER_END",f.generations().read(ProtectedStoreGenerations.PROVIDERS)!!["records"])
    }
    @Test fun pendingIntentWithoutItsPrivateRecordFailsClosedAndRetainsTheOriginal()=runBlocking {
        val f=fixture();f.restorer().commit(f.intent)
        check(File(f.ownerRoot,"records/${f.intent.id}/intent.json").delete())
        try{f.restorer().finish();fail()}catch(_:IllegalArgumentException){}
        f.assertOriginalSelected();assertNull(f.generations().operation())
    }
    @Test fun intentAndItsRoutingContainOnlyMetadataRatherThanSavedPlaintext() {
        val f=fixture();f.restorer().commit(f.intent)
        f.ownerRoot.walkTopDown().filter{it.isFile}.forEach{assertFalse(it.readText(Charsets.ISO_8859_1).contains("PRIVATE_END"))}
        assertThrows(IllegalArgumentException::class.java){f.intent.copy(configuration=f.intent.configuration.copy(journal=f.intent.configuration.journal.copy(ownerBefore=null,ownerAfter=null))).validate()}
    }
}
