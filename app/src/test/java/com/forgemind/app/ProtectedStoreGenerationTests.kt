package com.forgemind.app

import com.forgemind.app.data.credentials.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.security.SecureRandom

internal class TestProtectedGenerationCipher:ProtectedGenerationCipher {
    private val keys=mutableMapOf<String,ByteArray>()
    var unavailable=false
    fun lose(id:String){keys.remove(id)}
    override fun create(id:String){check(id !in keys);keys[id]=ByteArray(32).also{SecureRandom().nextBytes(it)}}
    override fun encrypt(id:String,plain:ByteArray,aad:ByteArray):ByteArray {
        check(!unavailable)
        val nonce=ByteArray(12).also{SecureRandom().nextBytes(it)};val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(checkNotNull(keys[id]),"AES"),GCMParameterSpec(128,nonce));cipher.updateAAD(aad)
        return nonce+cipher.doFinal(plain)
    }
    override fun decrypt(id:String,encrypted:ByteArray,aad:ByteArray):ByteArray {
        check(!unavailable)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,SecretKeySpec(checkNotNull(keys[id]),"AES"),GCMParameterSpec(128,encrypted.copyOfRange(0,12)));cipher.updateAAD(aad)
        return cipher.doFinal(encrypted,12,encrypted.size-12)
    }
}
class ProtectedStoreGenerationTests {
    @get:Rule val temporary=TemporaryFolder()
    private fun seeds()=mapOf(ProtectedStoreGenerations.PROVIDERS to mapOf("api_key_a" to "PRIVATE_PROVIDER_END"),
        ProtectedStoreGenerations.VAULT to mapOf("records" to "PRIVATE_VAULT_END"))
    private fun files(root:File,cipher:TestProtectedGenerationCipher,legacy:()->String?={"b".repeat(64)},sync:(File)->Unit={})=
        ProtectedStoreGenerations(File(root,"generations"),root,cipher,{legacy()},sync)
    private fun prepare(files:ProtectedStoreGenerations,supersede:String?=null)=files.prepare(UUID.randomUUID().toString(),configurationBinding(),seeds(),"encrypted-owner-file".toByteArray(),"settings",supersede)
    @Test fun preparationNeverPublishesOrWritesLegacyData() {
        val root=temporary.newFolder();val files=files(root,TestProtectedGenerationCipher());val op=prepare(files)
        assertTrue(op.pending);assertNull(files.read(ProtectedStoreGenerations.PROVIDERS));assertEquals(0L,files.route().revision)
        root.walkTopDown().filter{it.isFile}.forEach{assertFalse(it.readText(Charsets.ISO_8859_1).contains("PRIVATE_"))}
    }
    @Test fun allIncludedStoresSwitchTogetherAndReadBackExactly() {
        val root=temporary.newFolder();val files=files(root,TestProtectedGenerationCipher());val op=prepare(files);files.finish(configurationBinding())
        assertEquals(op.desired,files.route());assertEquals(ProtectedGenerationPhase.COMPLETE,files.operation()!!.phase)
        seeds().forEach{(name,value)->assertEquals(value,files.read(name))}
        assertNull(files.read(ProtectedStoreGenerations.PROXY))
    }
    @Test fun laterChangesSurviveStartupAndNeverRewriteTheInitialSnapshot() {
        val root=temporary.newFolder();val cipher=TestProtectedGenerationCipher();val files=files(root,cipher);val op=prepare(files);files.finish(configurationBinding())
        val initial=File(root,"generations/${op.id}/${ProtectedStoreGenerations.PROVIDERS}-initial.bin").readBytes()
        files.replace(ProtectedStoreGenerations.PROVIDERS,mapOf("api_key_a" to "UPDATED_END"))
        val fresh=files(root,cipher);fresh.finish(configurationBinding())
        assertEquals("UPDATED_END",fresh.read(ProtectedStoreGenerations.PROVIDERS)!!["api_key_a"])
        assertArrayEquals(initial,File(root,"generations/${op.id}/${ProtectedStoreGenerations.PROVIDERS}-initial.bin").readBytes())
    }
    @Test fun selectedMissingPayloadDoesNotFallBackToLegacyOrEmptyValues() {
        val root=temporary.newFolder();val files=files(root,TestProtectedGenerationCipher());val op=prepare(files);files.finish(configurationBinding())
        File(root,"generations/${op.id}/${ProtectedStoreGenerations.PROVIDERS}-active.bin").delete()
        assertThrows(IllegalArgumentException::class.java){files.read(ProtectedStoreGenerations.PROVIDERS)}
    }
    @Test fun lostGenerationKeyStillAllowsSavingTheOriginalOwnerFile() {
        val root=temporary.newFolder();val cipher=TestProtectedGenerationCipher();val files=files(root,cipher);val op=prepare(files);cipher.lose(op.id)
        assertThrows(IllegalStateException::class.java){files.finish(configurationBinding())}
        assertArrayEquals("encrypted-owner-file".toByteArray(),files.original());assertTrue(files.operation()!!.pending)
    }
    @Test fun changingDatabaseSelectionBlocksPublication() {
        val files=files(temporary.newFolder(),TestProtectedGenerationCipher());prepare(files)
        assertThrows(IllegalStateException::class.java){files.finish(configurationBinding().copy(revision=100))}
        assertTrue(files.route().stores.isEmpty())
    }
    @Test fun outsideLegacyWriteIsDetectedBeforePublishing() {
        var fingerprint="b".repeat(64);val files=files(temporary.newFolder(),TestProtectedGenerationCipher(),{fingerprint});prepare(files)
        fingerprint="c".repeat(64);assertThrows(IllegalStateException::class.java){files.finish(configurationBinding())}
        assertTrue(files.route().stores.isEmpty())
    }
    @Test fun missingRouteAfterPublicationUsesTheCommittedWitnessInsteadOfLegacy() {
        val root=temporary.newFolder();val files=files(root,TestProtectedGenerationCipher());val op=prepare(files);files.finish(configurationBinding())
        File(root,"protected-store-route.json").delete()
        assertEquals(op.desired,files.route());assertEquals(seeds().getValue(ProtectedStoreGenerations.PROVIDERS),files.read(ProtectedStoreGenerations.PROVIDERS))
    }
    @Test fun anotherRecoveryPreservesEveryEarlierGenerationAndCiphertext() {
        val root=temporary.newFolder();val files=files(root,TestProtectedGenerationCipher());val first=prepare(files);files.finish(configurationBinding())
        val old=File(root,"generations/${first.id}/${ProtectedStoreGenerations.PROVIDERS}-active.bin").readBytes()
        val second=prepare(files);files.finish(configurationBinding())
        assertNotEquals(first.id,second.id);assertArrayEquals(old,File(root,"generations/${first.id}/${ProtectedStoreGenerations.PROVIDERS}-active.bin").readBytes())
        assertTrue(File(root,"generations/${first.id}/source.bin").isFile)
    }
    @Test fun authenticatedFileIsBoundToItsStoreAndSnapshotSide() {
        val root=temporary.newFolder();val files=files(root,TestProtectedGenerationCipher());val op=prepare(files)
        val directory=File(root,"generations/${op.id}")
        File(directory,"${ProtectedStoreGenerations.PROVIDERS}-initial.bin").copyTo(File(directory,"${ProtectedStoreGenerations.PROVIDERS}-active.bin"),overwrite=true)
        assertThrows(javax.crypto.AEADBadTagException::class.java){files.finish(configurationBinding())}
    }
    @Test fun interruptedPointerPublishResumesAsASingleGroup() {
        val root=temporary.newFolder();val cipher=TestProtectedGenerationCipher();var fail=true
        val files=files(root,cipher,sync={dir->
            if(fail && dir==root && File(root,"protected-store-route.json").exists()){fail=false;throw java.io.IOException("synthetic route fsync failure")}
        })
        prepare(files)
        assertThrows(java.io.IOException::class.java){files.finish(configurationBinding())}
        assertEquals(seeds().keys,files.route().stores.keys);assertTrue(files.operation()!!.pending)
        files(root,cipher).finish(configurationBinding());assertEquals(ProtectedGenerationPhase.COMPLETE,files.operation()!!.phase)
    }
    @Test fun noPartialSelectionWhenFailureOccursBeforePointerPublish() {
        val root=temporary.newFolder();var fail=false
        val files=files(root,TestProtectedGenerationCipher(),sync={dir->if(fail && dir.name!=root.name){fail=false;throw java.io.IOException("synthetic intent barrier")}})
        prepare(files);fail=true
        assertThrows(java.io.IOException::class.java){files.finish(configurationBinding())}
        assertFalse(File(root,"protected-store-route.json").exists())
        assertThrows(IllegalStateException::class.java){files.route()}
    }
    @Test fun ownerCanReplaceAPendingOperationWhoseNewKeyWasLost() {
        val root=temporary.newFolder();val cipher=TestProtectedGenerationCipher();val files=files(root,cipher);val first=prepare(files);cipher.lose(first.id)
        val next=prepare(files,supersede=first.id);files.finish(configurationBinding())
        assertEquals(next.desired,files.route());assertTrue(File(root,"generations/${first.id}/source.bin").isFile)
    }
    @Test fun unacknowledgedPendingOperationCannotBeSilentlyReplaced() {
        val files=files(temporary.newFolder(),TestProtectedGenerationCipher());prepare(files)
        assertThrows(IllegalStateException::class.java){prepare(files)}
    }
    @Test fun ownerCanRepairLostOrDamagedRouteFromTheLastCompletedMap() {
        for(damaged in listOf(false,true)) {
            val root=temporary.newFolder();val files=files(root,TestProtectedGenerationCipher());prepare(files);files.finish(configurationBinding())
            val route=File(root,"protected-store-route.json");if(damaged)route.writeBytes(byteArrayOf())else route.delete()
            val next=prepare(files);files.finish(configurationBinding());assertEquals(next.desired,files.route())
        }
    }
    @Test fun dataIsRetainedAfterCompletionAcknowledgementFailure() {
        val root=temporary.newFolder();var fail=true
        val files=files(root,TestProtectedGenerationCipher(),sync={dir->val op=File(root,"protected-store-operation.json")
            if(fail && dir==root && op.isFile && op.readText().contains("COMPLETE")){fail=false;throw java.io.IOException("synthetic completion barrier")}
        });prepare(files)
        assertThrows(java.io.IOException::class.java){files.finish(configurationBinding())}
        files.finish(configurationBinding());assertFalse(files.operation()!!.pending);assertEquals(seeds().getValue(ProtectedStoreGenerations.PROVIDERS),files.read(ProtectedStoreGenerations.PROVIDERS))
    }
    @Test fun corruptOperationPointerUsesOnlyTheExactRouteBoundRecord() {
        val root=temporary.newFolder();val files=files(root,TestProtectedGenerationCipher());val op=prepare(files);files.finish(configurationBinding())
        File(root,"protected-store-operation.json").writeText("damaged")
        assertEquals(op.id,files.operation()!!.id);assertFalse(files.operation()!!.pending)
        assertEquals(seeds().getValue(ProtectedStoreGenerations.PROVIDERS),files.read(ProtectedStoreGenerations.PROVIDERS))
    }
    @Test fun ownerCanReplaceDamagedUnpublishedMetadataWithoutChangingLegacyFiles() {
        for(bytes in listOf(byteArrayOf(),"damaged".toByteArray())) {
        val root=temporary.newFolder();val files=files(root,TestProtectedGenerationCipher());val first=prepare(files)
        File(root,"protected-store-operation.json").writeBytes(bytes)
        assertThrows(Exception::class.java){files.operation()}
        val next=prepare(files,supersede="unavailable");files.finish(configurationBinding())
        assertEquals(next.desired,files.route());assertTrue(File(root,"generations/${first.id}/source.bin").isFile)
        assertTrue(File(root,"generations/${next.id}/previous-operation-pointer.bin").isFile)
        }
    }
    @Test fun ordinaryWriteRestoresRawPreviousValueAfterItsDurabilityBarrierFails() {
        val root=temporary.newFolder();var failure=false;var before:ByteArray?=null;var active:File?=null
        val files=files(root,TestProtectedGenerationCipher(),sync={directory->
            if(failure && directory==active?.parentFile && !active!!.readBytes().contentEquals(before!!)){failure=false;throw java.io.IOException("synthetic active fsync")}
        });val op=prepare(files);files.finish(configurationBinding())
        active=File(root,"generations/${op.id}/${ProtectedStoreGenerations.PROVIDERS}-active.bin");before=active.readBytes();failure=true
        assertThrows(IllegalStateException::class.java){files.replace(ProtectedStoreGenerations.PROVIDERS,mapOf("api_key_a" to "NEW_VALUE"))}
        assertArrayEquals(before,active.readBytes());assertEquals(seeds().getValue(ProtectedStoreGenerations.PROVIDERS),files.read(ProtectedStoreGenerations.PROVIDERS))
    }
    @Test fun ordinaryWriteCanRestoreCiphertextWhenTheKeyBecomesUnavailableDuringReadback() {
        val root=temporary.newFolder();val cipher=TestProtectedGenerationCipher();var interrupt=false;var before:ByteArray?=null;var active:File?=null
        val files=files(root,cipher,sync={directory->
            if(interrupt && directory==active?.parentFile && !active!!.readBytes().contentEquals(before!!)){interrupt=false;cipher.unavailable=true}
        });val op=prepare(files);files.finish(configurationBinding())
        active=File(root,"generations/${op.id}/${ProtectedStoreGenerations.PROVIDERS}-active.bin");before=active.readBytes();interrupt=true
        assertThrows(IllegalStateException::class.java){files.replace(ProtectedStoreGenerations.PROVIDERS,mapOf("api_key_a" to "NEW_VALUE"))}
        assertArrayEquals(before,active.readBytes());cipher.unavailable=false
        assertEquals(seeds().getValue(ProtectedStoreGenerations.PROVIDERS),files.read(ProtectedStoreGenerations.PROVIDERS))
        assertArrayEquals(before,File(active.parentFile,"${ProtectedStoreGenerations.PROVIDERS}-before.bin").readBytes())
    }
    @Test fun restoredRegularWitnessWithoutNoBackupPayloadNeverCreatesEmptyLegacyData() {
        val root=temporary.newFolder();val cipher=TestProtectedGenerationCipher();val original=files(root,cipher);val op=prepare(original);original.finish(configurationBinding())
        val transferred=temporary.newFolder();File(root,"protected-store-operation.json").copyTo(File(transferred,"protected-store-operation.json"))
        val fresh=files(transferred,cipher);assertEquals(op.desired,fresh.route())
        assertThrows(IllegalArgumentException::class.java){fresh.read(ProtectedStoreGenerations.PROVIDERS)}
        assertThrows(IllegalArgumentException::class.java){fresh.replace(ProtectedStoreGenerations.PROVIDERS,emptyMap())}
        File(transferred,"protected-store-operation.json").writeText("damaged")
        assertThrows(Exception::class.java){fresh.route()}
    }
    @Test fun checkedRegularMarkerRetainsACompletedOperationDespitePrivateRecordCorruption() {
        val root=temporary.newFolder();val files=files(root,TestProtectedGenerationCipher());val op=prepare(files);files.finish(configurationBinding())
        File(root,"generations/${op.id}/operation.json").writeText("damaged")
        assertEquals(ProtectedGenerationPhase.COMPLETE,files.operation()!!.phase)
        assertEquals(seeds().getValue(ProtectedStoreGenerations.PROVIDERS),files.read(ProtectedStoreGenerations.PROVIDERS))
    }
    @Test fun publishedWitnessCanRepairItsLostCanonicalRouteBeforeCompletion() {
        val root=temporary.newFolder();var fault=true;val cipher=TestProtectedGenerationCipher()
        val files=files(root,cipher,sync={directory->val record=File(root,"protected-store-operation.json")
            if(fault && directory==root && record.isFile && record.readText().contains("PUBLISHED")){fault=false;throw java.io.IOException("synthetic published barrier")}
        });val op=prepare(files)
        assertThrows(java.io.IOException::class.java){files.finish(configurationBinding())}
        File(root,"protected-store-route.json").delete();files(root,cipher).finish(configurationBinding())
        assertEquals(op.desired,files.route());assertEquals(ProtectedGenerationPhase.COMPLETE,files.operation()!!.phase)
    }

    @Test fun unselectedCandidateDoesNotChangeTheStartupOperationOrLegacyRoute() {
        val root=temporary.newFolder();val cipher=TestProtectedGenerationCipher();val files=files(root,cipher)
        val candidate=files.stageCandidate(UUID.randomUUID().toString(),configurationBinding(),seeds(),byteArrayOf(1),"settings")
        assertNull(files.operation());assertTrue(files.route().stores.isEmpty());assertNull(files.read(ProtectedStoreGenerations.PROVIDERS))
        val fresh=files(root,cipher);assertEquals(candidate,fresh.candidate(candidate.operation.id));assertNull(fresh.operation())
        fresh.activate(candidate);fresh.finish(configurationBinding());assertEquals(seeds().getValue(ProtectedStoreGenerations.PROVIDERS),fresh.read(ProtectedStoreGenerations.PROVIDERS))
    }
    @Test fun repeatedCandidateActivationDoesNotReplayInitialValuesAfterCompletion() {
        val root=temporary.newFolder();val cipher=TestProtectedGenerationCipher();val files=files(root,cipher)
        val candidate=files.stageCandidate(UUID.randomUUID().toString(),configurationBinding(),seeds(),byteArrayOf(1),"settings")
        files.activate(candidate);files.finish(configurationBinding());files.replace(ProtectedStoreGenerations.PROVIDERS,mapOf("api_key_a" to "LATER_END"))
        assertEquals(ProtectedGenerationPhase.COMPLETE,files(root,cipher).activate(candidate).phase)
        files.finish(configurationBinding());assertEquals("LATER_END",files.read(ProtectedStoreGenerations.PROVIDERS)!!["api_key_a"])
    }
    @Test fun candidateCannotSupersedeAnotherPublishedStartupOperation() {
        val files=files(temporary.newFolder(),TestProtectedGenerationCipher())
        val candidate=files.stageCandidate(UUID.randomUUID().toString(),configurationBinding(),seeds(),byteArrayOf(1),"settings")
        val other=prepare(files)
        assertThrows(IllegalStateException::class.java){files.activate(candidate)};assertEquals(other,files.operation())
    }
    @Test fun candidateActivationRejectsAnOutsideLegacyWriteBeforePublishingAPointer() {
        var legacy="b".repeat(64);val files=files(temporary.newFolder(),TestProtectedGenerationCipher(),{legacy})
        val candidate=files.stageCandidate(UUID.randomUUID().toString(),configurationBinding(),seeds(),byteArrayOf(1),"settings")
        legacy="c".repeat(64)
        assertThrows(IllegalStateException::class.java){files.activate(candidate)};assertNull(files.operation())
    }
    @Test fun corruptedUnselectedCandidateCannotPublishItsOperationPointer() {
        for(name in listOf("source.bin","${ProtectedStoreGenerations.PROVIDERS}-initial.bin")) {
            val root=temporary.newFolder();val files=files(root,TestProtectedGenerationCipher())
            val candidate=files.stageCandidate(UUID.randomUUID().toString(),configurationBinding(),seeds(),byteArrayOf(1),"settings")
            File(root,"generations/${candidate.operation.id}/$name").appendText("changed")
            assertThrows(IllegalStateException::class.java){files.activate(candidate)};assertNull(files.operation())
        }
    }
    @Test fun stagingCandidateDoesNotBypassAnExistingPendingProtectedRecovery() {
        val files=files(temporary.newFolder(),TestProtectedGenerationCipher());val current=prepare(files)
        assertThrows(IllegalStateException::class.java){files.stageCandidate(UUID.randomUUID().toString(),configurationBinding(),seeds(),byteArrayOf(1),"settings")}
        assertEquals(current,files.operation())
    }
    @Test fun stagingOverACompletedGenerationRetainsItsSelectionAndBytes() {
        val root=temporary.newFolder();val files=files(root,TestProtectedGenerationCipher());val current=prepare(files);files.finish(configurationBinding())
        val retained=File(root,"generations/${current.id}/${ProtectedStoreGenerations.PROVIDERS}-active.bin").readBytes()
        val candidate=files.stageCandidate(UUID.randomUUID().toString(),configurationBinding(),seeds(),byteArrayOf(1),"settings")
        assertEquals(current.desired,files.route());assertEquals(current.id,files.operation()!!.id)
        assertArrayEquals(retained,File(root,"generations/${current.id}/${ProtectedStoreGenerations.PROVIDERS}-active.bin").readBytes())
        assertNotEquals(current.id,candidate.operation.id)
    }
}
