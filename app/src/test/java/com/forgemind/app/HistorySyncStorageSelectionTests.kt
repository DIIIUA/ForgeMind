package com.forgemind.app

import com.forgemind.app.data.sync.*
import com.forgemind.app.data.archive.ArchiveKind
import com.forgemind.app.data.db.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Real file/cursor/crypto/selection protocol; synthetic wrapping provider, no Room/Keystore claim. */
class HistorySyncStorageSelectionTests {
    @get:Rule val temp=TemporaryFolder()
    private val workspace=UUID.randomUUID().toString()
    private val binding="b".repeat(64)
    private val remote=HistorySyncRemoteConfig("https://sync.example.test/history",workspace=workspace)
    private val keys=object:HistorySyncJobCipher {
        private val keys=mutableMapOf<String,ByteArray>()
        override fun create(generation:String){check(generation !in keys);keys[generation]=ByteArray(32){7}}
        override fun encrypt(generation:String,plain:ByteArray,aad:ByteArray):ByteArray {
            val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,SecretKeySpec(keys.getValue(generation),"AES"));c.updateAAD(aad)
            return c.iv+c.doFinal(plain)
        }
        override fun decrypt(generation:String,encrypted:ByteArray,aad:ByteArray):ByteArray {
            val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,SecretKeySpec(keys.getValue(generation),"AES"),GCMParameterSpec(128,encrypted.copyOfRange(0,12)))
            c.updateAAD(aad);return c.doFinal(encrypted,12,encrypted.size-12)
        }
    }
    private val meta by lazy{temp.newFolder("meta")}
    private val data by lazy{temp.newFolder("data")}
    private val scratch by lazy{temp.newFolder("scratch")}
    private fun selector(sync:(File)->Unit={})=HistorySyncStorageSelection(meta,data,sync)
    private data class Prepared(val draft:HistorySyncReconnectDraft,val receipt:HistorySyncReconnectReceipt,val before:File)
    private fun store(paths:HistorySyncStoragePaths)=HistorySyncJobStore(paths.jobs,paths.jobRoute,keys,{},paths.epoch)
    private fun prepare(selection:HistorySyncStorageSelection=selector()):Prepared=runBlocking {
        val draft=selection.begin();HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()}).use{key->
            val profile=store(draft.paths).configure(remote,key,"SYNTHETIC_HTTP",null,background=false)
            val clients=HistorySyncClients(draft.paths.clients,draft.paths.clientRoute,{})
            val root=clients.register(HistorySyncClient(profile.slot,workspace,binding))
            val cursor=HistorySyncFileCursor(File(root,"cursor"),scratch,workspace,binding,key,{})
            assertNull(cursor.load());val zip=File(scratch,UUID.randomUUID().toString()+".zip")
            var fingerprint=""
            HistorySyncSnapshot.capture(workspace,scratch){it.session(ChatSessionEntity("s","Original",createdAt=1,updatedAt=1))
                it.message(ChatMessageEntity("m","s",0,"ASSISTANT","LOCAL_BODY_END","LOCAL_THINKING_END",createdAt=1))}.use{
                fingerprint=it.fingerprint();it.write(zip)}
            cursor.retainLocalSnapshot(zip);zip.delete()
            val before=File(root,"cursor").listFiles()!!.single{it.extension=="before"}
            val token=HistorySyncOwnerToken(profile.slot,binding,before.nameWithoutExtension,HistorySyncOwnerRole.BEFORE,
                HistorySyncHashes.file(before),before.length(),before.lastModified(),workspace,draft.paths.epoch)
            val receipt=HistorySyncReconnectReceipt(epoch=checkNotNull(draft.paths.epoch),profile=profile,binding=binding,
                nativeFingerprint="a".repeat(64),snapshotFingerprint=fingerprint,preimage=token,
                jobRouteSha256=HistorySyncHashes.file(draft.paths.jobRoute),clientRouteSha256=HistorySyncHashes.file(draft.paths.clientRoute),remoteHead=null,remoteEtag=null)
            selection.seal(draft,receipt);Prepared(draft,receipt,before)
        }
    }
    @Test fun preparingASeparateNamespaceNeverChangesTheLegacySelectionOrOriginalFiles() {
        val old=File(meta,"job-route.json").also{it.writeText("ORIGINAL_METADATA")};val key=File(data,"old.job").also{it.writeText("ORIGINAL_KEY")}
        val prepared=prepare();assertNull(selector().current().epoch)
        assertEquals("ORIGINAL_METADATA",old.readText());assertEquals("ORIGINAL_KEY",key.readText());assertTrue(prepared.before.isFile)
    }
    @Test fun activatedNamespaceReopensItsRealWrappedKeyAndCompleteEncryptedPreimage() {
        val prepared=prepare();selector().activate(prepared.draft);val current=selector().current()
        assertEquals(prepared.draft.paths,current);assertFalse(prepared.receipt.profile.background)
        store(current).credentials(prepared.receipt.profile).use{lease->
            assertEquals("SYNTHETIC_HTTP",lease.transportPassword)
            HistorySyncFileCursor(prepared.before.parentFile!!,scratch,workspace,binding,lease.key,{})
                .retainedBefore(prepared.receipt.preimage.id,prepared.receipt.preimage.sha256).use{
                    assertEquals(prepared.receipt.snapshotFingerprint,it.fingerprint());assertEquals("LOCAL_BODY_END",it.get(ArchiveKind.Messages,"m")!!.content)
                    assertEquals("LOCAL_THINKING_END",it.get(ArchiveKind.Messages,"m")!!.thinking)}
        }
        assertFalse(prepared.before.readBytes().toString(Charsets.ISO_8859_1).contains("LOCAL_BODY_END"))
    }
    @Test fun crashAfterDurableIntentBeforePointerResumesExactPreparedNamespace() {
        val prepared=prepare();val selection=selector{if(File(meta,"connection-activation.json").exists() && !File(meta,"connection-selection.json").exists())throw IOException("Synthetic intent barrier")}
        try{selection.activate(prepared.draft);fail()}catch(_:IOException){}
        try{selector().current();fail()}catch(_:HistorySyncSelectionPending){}
        selector().resume();assertEquals(prepared.draft.paths,selector().current());assertTrue(prepared.before.isFile)
    }
    @Test fun uncertainPointerPublicationResumesWithoutAllocatingAnotherKeyOrNamespace() {
        val prepared=prepare();val selection=selector{if(File(meta,"connection-selection.json").exists())throw IOException("Synthetic pointer barrier")}
        try{selection.activate(prepared.draft);fail()}catch(_:IOException){}
        selector().resume();assertEquals(prepared.draft.paths,selector().current())
        assertEquals(1,File(meta,"reconnects").listFiles()!!.size)
        assertEquals(prepared.receipt.profile,store(prepared.draft.paths).active())
    }
    @Test fun changingLegacyMetadataAfterReviewRefusesActivationBeforeAnyPointerWrite() {
        val old=File(meta,"job-route.json").also{it.writeText("BEFORE")};val prepared=prepare();old.writeText("AFTER")
        try{selector().activate(prepared.draft);fail()}catch(_:IllegalStateException){}
        assertFalse(File(meta,"connection-selection.json").exists());assertNull(selector().current().epoch)
        assertEquals("AFTER",old.readText());assertTrue(prepared.before.isFile)
    }
    @Test fun changedCandidateCipherOrMetadataCannotBecomeSelected() {
        val prepared=prepare();prepared.before.appendText("DAMAGED")
        try{selector().activate(prepared.draft);fail()}catch(_:IllegalStateException){}
        assertNull(selector().current().epoch);assertTrue(prepared.before.readText(Charsets.ISO_8859_1).endsWith("DAMAGED"))
    }
    @Test fun forgedDraftCannotWriteActivationFilesOutsideItsOwnedNamespace() {
        val prepared=prepare();val outside=temp.newFolder("outside")
        val forged=prepared.draft.copy(paths=prepared.draft.paths.copy(metadata=outside))
        try{selector().activate(forged);fail()}catch(_:IllegalStateException){}
        assertTrue(outside.listFiles()!!.isEmpty());assertNull(selector().current().epoch);assertTrue(prepared.before.isFile)
    }
    @Test fun lostPrivateWitnessDoesNotSelectLegacyOrAnEmptyReplacement() {
        val prepared=prepare();selector().activate(prepared.draft)
        check(File(prepared.draft.paths.privateRoot,"reconnect-receipt.json").delete())
        try{selector().current();fail()}catch(_:IllegalStateException){}
        try{selector().resume();fail()}catch(_:IllegalStateException){}
        assertTrue(prepared.before.isFile);assertTrue(prepared.draft.paths.jobRoute.isFile)
    }
    @Test fun missingBothGlobalPointersRequiresOwnerRecoveryButRetainsEveryPreviousEpoch() {
        val first=prepare();selector().activate(first.draft)
        check(File(meta,"connection-selection.json").delete());check(File(meta,"connection-activation.json").delete())
        try{selector().current();fail()}catch(_:IllegalStateException){}
        val next=prepare();selector().activate(next.draft);assertEquals(next.draft.paths,selector().current())
        assertTrue(first.before.isFile);assertTrue(first.draft.paths.jobRoute.isFile)
        assertEquals(setOf(first.draft.paths.epoch,next.draft.paths.epoch),selector().ownerRoots().keys)
    }
    @Test fun malformedOldPointerCanBePreservedAndReplacedOnlyByAnExplicitPreparedRecovery() {
        for(original in listOf("DAMAGED_ORIGINAL_POINTER","")) {
            val pointer=File(meta,"connection-selection.json").also{it.writeText(original)}
            val prepared=prepare();selector().activate(prepared.draft)
            assertEquals(prepared.draft.paths,selector().current())
            assertEquals(original,File(prepared.draft.paths.metadata,"previous-selection.json").readText())
            assertNotEquals(original,pointer.readText())
        }
    }
    @Test fun normalCredentialMetadataChangesDoNotInvalidateAnAlreadySelectedNamespace() {
        val prepared=prepare();selector().activate(prepared.draft)
        store(prepared.draft.paths).scheduling(prepared.receipt.profile,true,true,true,60)
        assertEquals(prepared.draft.paths,selector().current());selector().resume()
        assertTrue(store(prepared.draft.paths).active()!!.background)
    }
    @Test fun oldWorkersCannotMatchANewEpochEvenWhenSlotAndRevisionAreIdentical() {
        val a=prepare();selector().activate(a.draft);val b=prepare();selector().activate(b.draft)
        assertEquals(a.receipt.profile.slot,b.receipt.profile.slot);assertEquals(a.receipt.profile.revision,b.receipt.profile.revision)
        val old=HistorySyncWorkTicket(a.receipt.profile.slot,a.receipt.profile.revision,true,a.receipt.profile.generation,a.receipt.profile.clientEpoch)
        assertEquals(HistorySyncWorkDecision.OBSOLETE,HistorySyncWorkPolicy.decide(old,b.receipt.profile))
        assertEquals(HistorySyncWorkDecision.OBSOLETE,HistorySyncWorkPolicy.decide(old.copy(generation=null,clientEpoch=null),b.receipt.profile))
        val current=HistorySyncWorkTicket(b.receipt.profile.slot,b.receipt.profile.revision,true,b.receipt.profile.generation,b.receipt.profile.clientEpoch)
        assertEquals(HistorySyncWorkDecision.RUN,HistorySyncWorkPolicy.decide(current,b.receipt.profile));assertTrue(a.before.isFile)
    }
    @Test fun replayOfThePreviousPointerCannotSelectAnOlderClientOverTheLatestActivationIntent() {
        val first=prepare();selector().activate(first.draft);val pointer=File(meta,"connection-selection.json");val old=pointer.readBytes()
        val second=prepare();selector().activate(second.draft);pointer.writeBytes(old)
        try{selector().current();fail()}catch(_:HistorySyncSelectionPending){}
        selector().resume();assertEquals(second.draft.paths,selector().current());assertTrue(first.before.isFile)
    }
    @Test fun ownerInventoryFindsBothLegacyAndAllPreparedOrSelectedEpochs() {
        val a=prepare();selector().activate(a.draft);val b=prepare()
        val legacy=File(data,"clients/${a.receipt.profile.slot}/$binding/cursor/${a.before.name}")
        check(legacy.parentFile!!.mkdirs());a.before.copyTo(legacy)
        val files=HistorySyncOwnerFiles(File(data,"clients"),selector().ownerRoots());val entries=files.list(mapOf(a.receipt.profile.slot to workspace))
        assertEquals(setOf(null,a.draft.paths.epoch,b.draft.paths.epoch),entries.map{it.namespace}.toSet())
        assertEquals(3,entries.size);entries.forEach{assertTrue(files.pin(it).file.isFile)}
    }
}
