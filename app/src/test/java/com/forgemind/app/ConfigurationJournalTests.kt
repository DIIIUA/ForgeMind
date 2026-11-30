package com.forgemind.app

import com.forgemind.app.data.config.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal class TestConfigurationCipher:ConfigurationCipher {
    private val key=ByteArray(32).also{SecureRandom().nextBytes(it)}
    var unavailable=false
    override fun encrypt(plain:ByteArray,aad:ByteArray):ByteArray {
        check(!unavailable);val nonce=ByteArray(12).also{SecureRandom().nextBytes(it)}
        val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,nonce));cipher.updateAAD(aad)
        return nonce+cipher.doFinal(plain)
    }
    override fun decrypt(encrypted:ByteArray,aad:ByteArray):ByteArray {
        check(!unavailable);val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,encrypted.copyOfRange(0,12)));cipher.updateAAD(aad)
        return cipher.doFinal(encrypted,12,encrypted.size-12)
    }
}
internal fun configurationBinding()=ConfigurationBinding("forgemind.db",4,"a".repeat(64))
class ConfigurationJournalTests {
    @get:Rule val temporary=TemporaryFolder()
    private fun files(root:File,cipher:ConfigurationCipher=TestConfigurationCipher())=ConfigurationJournalFiles(File(root,"stages"),File(root,"route.json"),cipher)
    private fun prepare(files:ConfigurationJournalFiles)=files.prepare(UUID.randomUUID().toString(),configurationBinding(),configuration(),configuration("after"),"encrypted-owner-input".toByteArray())
    @Test fun snapshotsAreEncryptedAuthenticatedAndSourceRetainedByteForByte() {
        val root=temporary.newFolder();val cipher=TestConfigurationCipher();val files=files(root,cipher);val journal=prepare(files)
        root.walkTopDown().filter{it.isFile}.forEach{assertFalse(it.readText(Charsets.ISO_8859_1).contains("PRIVATE_END"))}
        assertEquals(configuration() to configuration("after"),files(root,cipher).snapshots(journal))
        assertArrayEquals("encrypted-owner-input".toByteArray(),files.original())
    }
    @Test fun cipherIsBoundToOperationDatabaseAndSnapshotSide() {
        val cipher=TestConfigurationCipher();val encrypted=cipher.encrypt("private".toByteArray(),"before".toByteArray())
        assertThrows(javax.crypto.AEADBadTagException::class.java){cipher.decrypt(encrypted,"after".toByteArray())}
    }
    @Test fun changedSourceOrSnapshotFailsBeforeAnyUse() {
        for(name in listOf("source.fms","before.bin","after.bin")) {
            val root=temporary.newFolder();val files=files(root);val state=prepare(files);File(root,"stages/${state.id}/$name").appendText("tampered")
            assertThrows(IllegalStateException::class.java){files.snapshots(state)}
        }
    }
    @Test fun missingLocalKeyStillAllowsOwnerToSaveOriginalEncryptedFile() {
        val root=temporary.newFolder();val cipher=TestConfigurationCipher();val files=files(root,cipher);val state=prepare(files);cipher.unavailable=true
        assertThrows(IllegalStateException::class.java){files.snapshots(state)}
        assertArrayEquals("encrypted-owner-input".toByteArray(),files.original())
    }
    @Test fun copiedRouteWithoutItsStageNeverLooksLikeANewInstall() {
        val root=temporary.newFolder();val files=files(root);prepare(files)
        val copied=temporary.newFolder();File(root,"route.json").copyTo(File(copied,"route.json"))
        assertThrows(IllegalArgumentException::class.java){files(copied).current()}
    }
    @Test fun staleAdvanceCannotOverwriteNewerProgress() {
        val root=temporary.newFolder();val files=files(root);val state=prepare(files)
        val advanced=state.copy(step=1);files.advance(state,advanced)
        assertThrows(IllegalStateException::class.java){files.advance(state,state.copy(step=2))}
        assertEquals(advanced,files.current())
    }
    @Test fun completedOperationsRemainRetainedWhenANewOneIsPrepared() {
        val root=temporary.newFolder();val files=files(root);val first=prepare(files)
        files.advance(first,first.copy(phase=ConfigurationPhase.COMPLETE,step=ConfigurationPart.entries.size))
        val second=prepare(files);assertNotEquals(first.id,second.id)
        assertTrue(File(root,"stages/${first.id}/before.bin").isFile);assertTrue(File(root,"stages/${first.id}/source.fms").isFile)
    }
    @Test fun invalidBindingsAndPathTraversalAreRejected() {
        val files=files(temporary.newFolder())
        assertThrows(IllegalArgumentException::class.java){files.prepare("../../elsewhere",configurationBinding(),configuration(),configuration(),byteArrayOf())}
        assertThrows(IllegalArgumentException::class.java){configurationBinding().copy(database="../forgemind.db").validate()}
    }
    @Test fun stageRootParentIsSyncedBeforePublishingTheRecoveryMarker() {
        val root=temporary.newFolder();val synced=mutableListOf<File>();val files=ConfigurationJournalFiles(File(root,"stages"),File(root,"route.json"),TestConfigurationCipher()){synced+=it}
        prepare(files);assertEquals(root,synced.first());assertEquals(File(root,"stages"),synced[1])
        assertEquals(root,synced.last())
    }
    @Test fun legacyJournalsWithoutIndependentSnapshotFieldsStillDecodeAndRetainLocalCopies() {
        val root=temporary.newFolder();val files=files(root);val state=prepare(files)
        val json=kotlinx.serialization.json.Json
        for(file in listOf(File(root,"route.json"),File(root,"stages/${state.id}/journal.json"))) {
            val outer=json.parseToJsonElement(file.readText()) as kotlinx.serialization.json.JsonObject
            val payload=(outer.getValue("payload") as kotlinx.serialization.json.JsonPrimitive).content
            val old=kotlinx.serialization.json.JsonObject((json.parseToJsonElement(payload) as kotlinx.serialization.json.JsonObject)-setOf("ownerBefore","ownerAfter")).toString()
            val wrapper=kotlinx.serialization.json.JsonObject(mapOf("payload" to kotlinx.serialization.json.JsonPrimitive(old),
                "sha256" to kotlinx.serialization.json.JsonPrimitive(ConfigurationJournalFiles.hash(old.toByteArray()))))
            file.writeText(wrapper.toString())
        }
        assertEquals(state,files.current());assertNull(files.current()!!.ownerBefore)
        assertEquals(configuration() to configuration("after"),files.snapshots(state))
    }

    @Test fun unselectedCandidateRetainsThePendingOriginalAndItsCiphertext() {
        val root=temporary.newFolder();val oldCipher=TestConfigurationCipher();val old=files(root,oldCipher);val state=prepare(old)
        val original=File(root,"stages/${state.id}/before.bin").readBytes();oldCipher.unavailable=true
        val fresh=files(root,TestConfigurationCipher())
        val candidate=fresh.stageCandidate(UUID.randomUUID().toString(),configurationBinding(),configuration(),configuration("after"),"encrypted-owner-input".toByteArray(),state)
        assertEquals(state,old.current());assertArrayEquals(original,File(root,"stages/${state.id}/before.bin").readBytes())
        assertEquals(candidate,files(root,TestConfigurationCipher()).candidate(candidate.journal.id))
        fresh.activate(candidate)
        assertEquals(configuration() to configuration("after"),fresh.snapshots(candidate.journal))
        assertArrayEquals(original,File(root,"stages/${state.id}/before.bin").readBytes())
    }
    @Test fun candidateCannotReplaceUnacknowledgedProgressOfThePendingOperation() {
        val root=temporary.newFolder();val files=files(root);val state=prepare(files)
        val candidate=files.stageCandidate(UUID.randomUUID().toString(),configurationBinding(),configuration(),configuration("after"),byteArrayOf(1),state)
        files.advance(state,state.copy(step=1))
        assertThrows(IllegalStateException::class.java){files.activate(candidate)}
        assertEquals(state.copy(step=1),files.current())
    }
    @Test fun repeatedCandidateActivationKeepsProgressAndTerminalPhase() {
        val files=files(temporary.newFolder());val state=prepare(files)
        val candidate=files.stageCandidate(UUID.randomUUID().toString(),configurationBinding(),configuration(),configuration("after"),byteArrayOf(1),state)
        val selected=files.activate(candidate);val advanced=selected.copy(step=2);files.advance(selected,advanced)
        assertEquals(advanced,files.activate(candidate))
        val complete=advanced.copy(phase=ConfigurationPhase.COMPLETE,step=ConfigurationPart.entries.size);files.advance(advanced,complete)
        assertEquals(complete,files.activate(candidate))
    }
    @Test fun corruptedCandidatePayloadNeverChangesTheSelectedOperation() {
        for(name in listOf("before.bin","after.bin","source.fms")) {
            val root=temporary.newFolder();val files=files(root);val state=prepare(files)
            val candidate=files.stageCandidate(UUID.randomUUID().toString(),configurationBinding(),configuration(),configuration("after"),byteArrayOf(1),state)
            File(root,"stages/${candidate.journal.id}/$name").appendText("changed")
            assertThrows(IllegalStateException::class.java){files.activate(candidate)};assertEquals(state,files.current())
        }
    }
    @Test fun anotherDatabaseBindingCannotBeStagedOverTheCurrentPendingOperation() {
        val files=files(temporary.newFolder());val state=prepare(files)
        assertThrows(IllegalArgumentException::class.java){files.stageCandidate(UUID.randomUUID().toString(),configurationBinding().copy(revision=5),configuration(),configuration(),byteArrayOf(1),state)}
        assertEquals(state,files.current())
    }
    @Test fun failedCandidateDecryptionReadbackPreservesTheSelectedOperation() {
        val root=temporary.newFolder();val old=files(root);val state=prepare(old);val cipher=TestConfigurationCipher()
        val broken=files(root,object:ConfigurationCipher {
            override fun encrypt(plain:ByteArray,aad:ByteArray)=cipher.encrypt(plain,aad)
            override fun decrypt(encrypted:ByteArray,aad:ByteArray):ByteArray=error("synthetic readback failure")
        })
        assertThrows(IllegalStateException::class.java){broken.stageCandidate(UUID.randomUUID().toString(),configurationBinding(),configuration(),configuration(),byteArrayOf(1),state)}
        assertEquals(state,old.current())
    }

    @Test fun completedHistoryDoesNotBindLaterImportsToThePreviousDatabase() {
        for(phase in listOf(ConfigurationPhase.COMPLETE,ConfigurationPhase.ROLLED_BACK)) {
            val root=temporary.newFolder();val files=files(root);val old=prepare(files)
            files.advance(old,old.copy(phase=phase,step=ConfigurationPart.entries.size))
            val retained=File(root,"stages/${old.id}/before.bin").readBytes()
            val selected=configurationBinding().copy(database="forgemind-recovered-${UUID.randomUUID()}.db",revision=5,selection="b".repeat(64))
            val before=configuration("new-before");val after=configuration("new-after")
            val current=files.prepare(UUID.randomUUID().toString(),selected,before,after,"new-encrypted-owner-input".toByteArray())
            assertEquals(selected,current.binding);assertEquals(current,files.current())
            assertEquals(before to after,files.snapshots(current))
            assertArrayEquals(retained,File(root,"stages/${old.id}/before.bin").readBytes())
        }
    }

    @Test fun candidateSnapshotsCanBeAuthenticatedBeforeSelectionWithoutChangingTheRoute() {
        val files=files(temporary.newFolder());val old=prepare(files)
        val candidate=files.stageCandidate(UUID.randomUUID().toString(),configurationBinding(),configuration(),configuration("candidate"),byteArrayOf(1),old)
        val fingerprint=files.candidateFingerprint(candidate.journal.id)
        assertEquals(candidate,files.checkedCandidate(candidate.journal.id,fingerprint))
        assertEquals(configuration() to configuration("candidate"),files.candidateSnapshots(candidate));assertEquals(old,files.current())
    }
    @Test fun changedCandidateReceiptCannotReuseAnOldFingerprintEvenWithValidJson() {
        val root=temporary.newFolder();val files=files(root);val old=prepare(files)
        val candidate=files.stageCandidate(UUID.randomUUID().toString(),configurationBinding(),configuration(),configuration("candidate"),byteArrayOf(1),old)
        val fingerprint=files.candidateFingerprint(candidate.journal.id)
        val receipt=File(root,"stages/${candidate.journal.id}/candidate.json");receipt.writeText(" "+receipt.readText())
        assertThrows(IllegalStateException::class.java){files.checkedCandidate(candidate.journal.id,fingerprint)};assertEquals(old,files.current())
    }
}
