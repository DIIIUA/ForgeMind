package com.forgemind.app

import com.forgemind.app.data.recovery.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.util.UUID
import java.util.zip.ZipInputStream

class RecoveryDatabaseCandidatesTests {
    @get:Rule val temp=TemporaryFolder()
    private val db get()=File(temp.root,"databases").apply{mkdirs()}
    private val attempts get()=RecoveryAttemptFiles(File(temp.root,"attempts"),db,{},routingRoot=File(temp.root,"routing/attempts"))
    private val selection get()=DatabaseSelectionFiles(File(temp.root,"routing"),db,{})
    private fun catalog(blocked:Boolean=false)=RecoveryDatabaseCandidates(attempts,selection){blocked}
    private fun original() {File(db,"forgemind.db").writeText("ACTIVE_ORIGINAL_END");selection.initialize(true)}
    private fun prepared():RecoveryAttemptRecord {
        original();val input=temp.newFile().apply{writeText("ARCHIVE_INPUT_END")}
        val record=attempts.create(input,attempts.digest(input),"forgemind.db",selection.read(),selection.rawFingerprint(),"QUEUED_END","FEATURES_END")
        File(db,record.target).writeText("PREPARED_END");File(db,record.target+"-wal").writeText("WAL_END")
        return attempts.prepared(record,UUID.randomUUID().toString(),emptyList())
    }
    private fun entries(bytes:ByteArray)=linkedMapOf<String,ByteArray>().also{result->
        ZipInputStream(bytes.inputStream()).use{zip->while(true){val e=zip.nextEntry?:break;result[e.name]=zip.readBytes();zip.closeEntry()}}
    }
    @Test fun activeDatabaseIsExcludedAndCannotBeExportedThroughInactivePath() {
        original();assertTrue(catalog().list().isEmpty())
        assertThrows(IllegalStateException::class.java){catalog().export("forgemind.db","any",ByteArrayOutputStream())}
        assertEquals("ACTIVE_ORIGINAL_END",File(db,"forgemind.db").readText())
    }
    @Test fun orphanDatabaseAndSidecarsRemainUnclassifiedAndNeverBecomeResumable() {
        original();val name="forgemind-recovered-${UUID.randomUUID()}.db"
        File(db,name+"-wal").writeText("ONLY_WAL_END")
        val candidate=catalog().list().single();assertEquals(name,candidate.name);assertFalse(candidate.classified);assertFalse(candidate.canResume)
        val out=ByteArrayOutputStream();catalog().export(name,candidate.fingerprint,out)
        assertEquals("ONLY_WAL_END",entries(out.toByteArray()).getValue(name+"-wal").toString(Charsets.UTF_8))
        assertTrue(File(db,name+"-wal").exists())
    }
    @Test fun healthyWorkflowCannotReadAnUnconfirmedSelection() {
        File(db,"forgemind.db").writeText("UNCONFIRMED_END")
        val candidate=catalog().list().single();assertFalse(candidate.canExport)
        assertThrows(IllegalStateException::class.java){catalog().export(candidate.name,candidate.fingerprint,ByteArrayOutputStream(),true)}
        val blocked=catalog(true);val ready=blocked.list().single();assertTrue(ready.canExport)
        assertThrows(IllegalStateException::class.java){blocked.export(ready.name,ready.fingerprint,ByteArrayOutputStream())}
        val out=ByteArrayOutputStream();blocked.export(ready.name,ready.fingerprint,out,true)
        assertEquals("UNCONFIRMED_END",entries(out.toByteArray()).getValue("forgemind.db").toString(Charsets.UTF_8))
    }
    @Test fun liveAttemptAndItsInputsAreHiddenUntilTheOwnedLeaseCloses() {
        val record=prepared()
        val artifacts=RecoveryArtifactCatalog(RecoveryArchiveFiles(db,File(temp.root,"preserved"),{}),VolatileRecoveryFiles(File(temp.root,"volatile"),{}),
            File(temp.root,"legacy.json"),File(temp.root,"imports"),attempts,catalog())
        attempts.lease(record.id).use{assertTrue(catalog().list().isEmpty());assertTrue(artifacts.list().isEmpty())}
        assertTrue(catalog().list().single().canResume);assertTrue(artifacts.list().any{it.canPreviewImport})
    }
    @Test fun resumedCandidateRequiresTheSameSourceSelectionAndCurrentFileToken() {
        val record=prepared();val old=catalog().list().single();assertTrue(old.canResume)
        File(db,record.target).appendText("changed")
        assertThrows(IllegalStateException::class.java){catalog().export(old.name,old.fingerprint,ByteArrayOutputStream())}
        assertThrows(IllegalStateException::class.java){attempts.verifyPrepared(record)}
        val other="forgemind-recovered-${UUID.randomUUID()}.db";File(db,other).writeText("other");selection.selectRestored(other,0)
        assertFalse(catalog().list().single{it.name==record.target}.canResume)
    }
    @Test fun selectedPendingTargetIsVisibleOnlyInsideBlockedRecovery() {
        val record=prepared();selection.selectRestored(record.target,0,record.sourceFingerprint)
        assertFalse(catalog().list().any{it.name==record.target})
        val blocked=catalog(true);val candidate=blocked.list().single{it.name==record.target};assertTrue(candidate.canResume)
        assertThrows(IllegalStateException::class.java){blocked.export(candidate.name,candidate.fingerprint,ByteArrayOutputStream())}
        val out=ByteArrayOutputStream();blocked.export(candidate.name,candidate.fingerprint,out,true)
        assertEquals("PREPARED_END",entries(out.toByteArray()).getValue(record.target).toString(Charsets.UTF_8))
    }
    @Test fun forensicExportContainsExactDatabaseSidecarJournalInputAndCapturedText() {
        val record=prepared();val candidate=catalog().list().single();val out=ByteArrayOutputStream()
        catalog().export(candidate.name,candidate.fingerprint,out)
        val contents=entries(out.toByteArray())
        assertEquals("PREPARED_END",contents.getValue(record.target).toString(Charsets.UTF_8))
        assertEquals("WAL_END",contents.getValue(record.target+"-wal").toString(Charsets.UTF_8))
        assertEquals("QUEUED_END",contents.getValue("recovery/queued-inputs.json").toString(Charsets.UTF_8))
        assertEquals("ARCHIVE_INPUT_END",contents.getValue("recovery/input.zip").toString(Charsets.UTF_8))
        assertTrue(contents.containsKey("recovery/attempt.json"))
        assertTrue(contents.getValue("database-candidate.json").toString(Charsets.UTF_8).contains("\"native_consistency_verified\":false"))
        assertEquals("ACTIVE_ORIGINAL_END",File(db,"forgemind.db").readText())
    }
    @Test fun damagedJournalStillAllowsManualByteExportButNeverContinuation() {
        val record=prepared();attempts.file(record.id,"attempt.json").writeText("{damaged metadata")
        val candidate=catalog().list().single();assertFalse(candidate.classified);assertFalse(candidate.canResume)
        val out=ByteArrayOutputStream();catalog().export(candidate.name,candidate.fingerprint,out)
        assertEquals("{damaged metadata",entries(out.toByteArray()).getValue("recovery/attempt.json").toString(Charsets.UTF_8))
    }
    @Test fun cancellationOrChangedRouteCannotDeleteOrSubstituteAnyCandidate() {
        val record=prepared();val candidate=catalog().list().single()
        assertThrows(IOException::class.java){catalog().export(candidate.name,candidate.fingerprint,ByteArrayOutputStream()){throw IOException("cancel")}}
        selection.selectRestored(record.target,0,record.sourceFingerprint)
        assertThrows(IllegalStateException::class.java){catalog().export(candidate.name,candidate.fingerprint,ByteArrayOutputStream())}
        assertTrue(File(db,record.target).exists());assertTrue(File(db,record.target+"-wal").exists());assertTrue(attempts.file(record.id,"input.zip").exists())
    }
    @Test fun retainedRecoveryInputCanBeExportedButChangedChecksumBlocksImportPreparation() {
        val record=prepared()
        val artifacts=RecoveryArtifactCatalog(RecoveryArchiveFiles(db,File(temp.root,"preserved"),{}),VolatileRecoveryFiles(File(temp.root,"volatile"),{}),
            File(temp.root,"legacy.json"),File(temp.root,"imports"),attempts,catalog())
        attempts.file(record.id,"input.zip").appendText("changed")
        val input=artifacts.list().single{it.token.kind==RecoveryArtifactKind.RECOVERY_INPUT}
        assertTrue(input.canPreviewImport)
        assertThrows(IllegalStateException::class.java){artifacts.export(input.token,ByteArrayOutputStream(),verifyProvenance=true)}
        val out=ByteArrayOutputStream();artifacts.export(input.token,out);assertTrue(out.toString("UTF-8").endsWith("changed"))
    }
}
