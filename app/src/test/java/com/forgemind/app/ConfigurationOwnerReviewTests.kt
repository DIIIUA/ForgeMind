package com.forgemind.app

import com.forgemind.app.data.archive.SettingsBackupCipher
import com.forgemind.app.data.config.*
import com.forgemind.app.data.credentials.*
import com.forgemind.app.data.skills.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.UUID

/** Real portable/local crypto and file routing; Android manager/UI/Keystore acceptance is separate. */
class ConfigurationOwnerReviewTests {
    @get:Rule val temporary=TemporaryFolder()
    private inner class Fixture(val before:ConfigurationDocument=configuration(),val after:ConfigurationDocument=configuration("after")) {
        val root=temporary.newFolder();val cfg=File(root,"cfg").also{check(it.mkdir())}
        val keyRoot=File(root,"keys").also{check(it.mkdir())}
        val gate=ConfigurationWriteGate();val legacy=TestConfigurationCipher();val protectedCipher=TestProtectedGenerationCipher()
        val generations=ProtectedStoreGenerations(File(keyRoot,"generations"),keyRoot,protectedCipher,{"b".repeat(64)})
        private fun <T> selected(action:(ConfigurationCipher)->T):T {
            val encoded=generations.read(ProtectedStoreGenerations.CONFIGURATION_KEY)?.get("records")?:return action(legacy)
            val key=Base64.getDecoder().decode(encoded)
            return try{ConfigurationLocalKeyCipher(key).use{action(it)}}finally{key.fill(0)}
        }
        private val dynamic=object:ConfigurationCipher {
            override fun encrypt(plain:ByteArray,aad:ByteArray)=selected{it.encrypt(plain,aad)}
            override fun decrypt(encrypted:ByteArray,aad:ByteArray)=selected{it.decrypt(encrypted,aad)}
        }
        fun files(cipherOverride:ConfigurationCipher=dynamic)=ConfigurationJournalFiles(File(cfg,"stages"),File(cfg,"route.json"),cipherOverride)
        val source=SettingsBackupCipher.encrypt(ConfigurationDocuments.encode(after),ownerPassword())
        val original:ConfigurationJournal
        init {
            val id=UUID.randomUUID().toString()
            original=ownerCopies(id,before,after).use{files().prepare(id,configurationBinding(),before,after,source,it)}
            legacy.unavailable=true
        }
        fun bytes(role:ConfigurationOwnerRole):ByteArray {
            val entry=files().ownerFiles.list().single{it.token.id==original.id && it.token.role==role}
            return ByteArrayOutputStream().use{output->files().ownerFiles.export(entry.token,output);output.toByteArray()}
        }
        fun review(rollback:Boolean=false,password:CharArray=ownerPassword())=ConfigurationOwnerReview.create(
            original,bytes(ConfigurationOwnerRole.BEFORE),bytes(ConfigurationOwnerRole.AFTER),source,password,rollback){ }
        fun ownerFiles()=ConfigurationOwnerRestoreFiles(File(root,"owner-records"),File(root,"owner-route.json"))
        val parts=ConfigurationPart.entries.associateWith{if(it.ordinal%2==0)before else after}.toMutableMap()
        fun restorer():ConfigurationOwnerRestorer {
            val target=object:ConfigurationTarget {
                override suspend fun snapshot()=before
                override fun validate(document:ConfigurationDocument)=ConfigurationDocuments.validate(document)
                override suspend fun matches(part:ConfigurationPart,document:ConfigurationDocument)=parts.getValue(part)==document
                override suspend fun apply(part:ConfigurationPart,document:ConfigurationDocument)=gate.write{parts[part]=document}
            }
            val coordinator=ConfigurationCoordinator(gate,files(),::configurationBinding,target)
            return ConfigurationOwnerRestorer(ownerFiles(),files(),generations,::configurationBinding){coordinator.resume(it)}
        }
        suspend fun recover(review:ConfigurationOwnerReview):ConfigurationOwnerRestoreIntent {
            gate.freeze(original.id)
            val intent=gate.owned(original.id){review.prepare(::files,generations).also{restorer().commit(it)}}
            gate.claimOwnerRecovery(intent)
            gate.owned(intent.id){restorer().finish()}
            return intent
        }
    }
    private fun snapshot(encrypted:ByteArray):ConfigurationOwnerSnapshot {
        val plain=SettingsBackupCipher.decrypt(encrypted,ownerPassword())
        return try{ConfigurationDocuments.json.decodeFromString<ConfigurationOwnerSnapshot>(plain.toString(Charsets.UTF_8))}finally{plain.fill(0)}
    }
    private fun encrypted(snapshot:ConfigurationOwnerSnapshot)=SettingsBackupCipher.encrypt(
        ConfigurationDocuments.utf8(ConfigurationDocuments.json.encodeToString(snapshot)),ownerPassword())

    @Test fun freshProtectedKeyReallyDecryptsBothLocalSnapshotsInBothOwnerDirections()=runBlocking {
        for(rollback in listOf(false,true)) {
            val f=Fixture()
            assertThrows(IllegalStateException::class.java){f.files().snapshots(f.original)}
            val intent=f.review(rollback).use{f.recover(it)}
            assertEquals(f.before to f.after,f.files().snapshots(f.files().current()!!))
            assertTrue(f.parts.values.all{it==if(rollback)f.before else f.after})
            assertEquals((if(rollback)f.before else f.after).settings.secrets,f.generations.read(ProtectedStoreGenerations.PROVIDERS))
            assertFalse(f.ownerFiles().current()!!.pending);assertEquals(intent.id,f.gate.currentOwner)
            val retained=f.bytes(ConfigurationOwnerRole.BEFORE)
            assertEquals(f.before,snapshot(retained).document)
        }
    }
    @Test fun wipingTheCallerPasswordDoesNotBreakTheOneUsePreparedCapability() {
        val f=Fixture();val password=ownerPassword();val review=f.review(password=password);password.fill('\u0000')
        review.use {
            val intent=it.prepare(f::files,f.generations)
            assertEquals(f.original,intent.original);assertEquals(f.original,f.files().current());assertNull(f.generations.operation())
            assertThrows(IllegalStateException::class.java){it.prepare(f::files,f.generations)}
        }
        assertEquals(f.original.source,ConfigurationJournalFiles.hash(f.source))
    }
    @Test fun wrongPasswordNeverStagesOrPublishesAndReportsNoPrivateValues() {
        val f=Fixture();val before=File(f.cfg,"stages").list()!!.toSet()
        val error=assertThrows(IllegalArgumentException::class.java){f.review(password="wrong-synthetic-password".toCharArray())}
        assertEquals("Owner snapshots unavailable or authentication failed",error.message)
        assertEquals(before,File(f.cfg,"stages").list()!!.toSet());assertNull(f.generations.operation())
        assertEquals(f.original,f.files().current())
    }
    @Test fun wrongRoleIdBindingAndPairTimestampAreRejectedEvenWithMatchingFileHashes() {
        val f=Fixture();val raw=f.bytes(ConfigurationOwnerRole.BEFORE);val before=snapshot(raw)
        val invalid=listOf(before.copy(role=ConfigurationOwnerRole.AFTER),before.copy(id=UUID.randomUUID().toString()),
            before.copy(binding=before.binding.copy(revision=before.binding.revision+1)),before.copy(createdAt=before.createdAt+1))
        for(value in invalid) {
            val replacement=encrypted(value);val original=f.original.copy(ownerBefore=ConfigurationJournalFiles.hash(replacement))
            assertThrows(IllegalArgumentException::class.java){ConfigurationOwnerReview.create(original,replacement,f.bytes(ConfigurationOwnerRole.AFTER),f.source,ownerPassword(),false){}}
        }
        assertEquals(f.original,f.files().current());assertNull(f.generations.operation())
    }
    @Test fun missingFullBeforeSectionsCannotBecomeEmptyRecoveredStores() {
        val f=Fixture();val before=snapshot(f.bytes(ConfigurationOwnerRole.BEFORE))
        for(doc in listOf(before.document.copy(credentials=null),before.document.copy(skills=null),
            before.document.copy(settings=before.document.settings.copy(proxySecrets=null)))) {
            val replacement=encrypted(before.copy(document=doc));val original=f.original.copy(ownerBefore=ConfigurationJournalFiles.hash(replacement))
            assertThrows(IllegalArgumentException::class.java){ConfigurationOwnerReview.create(original,replacement,f.bytes(ConfigurationOwnerRole.AFTER),f.source,ownerPassword(),false){}}
        }
        assertNull(f.generations.operation())
    }
    @Test fun tamperedFilesAreRejectedBeforeAnyOwnerPreparation() {
        val f=Fixture();val before=f.bytes(ConfigurationOwnerRole.BEFORE);val after=f.bytes(ConfigurationOwnerRole.AFTER)
        for(part in 0..2) {
            val b=if(part==0)before+byteArrayOf(1)else before
            val a=if(part==1)after+byteArrayOf(1)else after
            val source=if(part==2)f.source+byteArrayOf(1)else f.source
            assertThrows(IllegalArgumentException::class.java){ConfigurationOwnerReview.create(f.original,b,a,source,ownerPassword(),false){}}
        }
        assertEquals(1,File(f.cfg,"stages").list()!!.size);assertNull(f.generations.operation())
    }
    @Test fun originalSourceMustAuthenticateEvenWhenItsMetadataDigestMatches() {
        val f=Fixture();val invalid="not-an-authenticated-settings-file".toByteArray()
        val original=f.original.copy(source=ConfigurationJournalFiles.hash(invalid))
        assertThrows(IllegalArgumentException::class.java){ConfigurationOwnerReview.create(original,f.bytes(ConfigurationOwnerRole.BEFORE),f.bytes(ConfigurationOwnerRole.AFTER),invalid,ownerPassword(),false){}}
        assertEquals(f.original,f.files().current());assertNull(f.generations.operation())
    }
    @Test fun settingsValidationErrorsAreSanitizedAndDoNotPublishAnything() {
        val f=Fixture()
        val error=assertThrows(IllegalArgumentException::class.java){ConfigurationOwnerReview.create(f.original,
            f.bytes(ConfigurationOwnerRole.BEFORE),f.bytes(ConfigurationOwnerRole.AFTER),f.source,ownerPassword(),false){throw IllegalStateException("PRIVATE_VALIDATION_END")}}
        assertFalse(error.toString().contains("PRIVATE_VALIDATION_END"));assertNull(f.generations.operation())
    }
    @Test fun closingReviewDropsItsPreparationCapability() {
        val f=Fixture();val review=f.review();assertFalse(review.toString().contains("PRIVATE_END"));review.close()
        assertThrows(IllegalStateException::class.java){review.prepare(f::files,f.generations)}
        assertNull(f.generations.operation())
    }
    @Test fun alreadyNormalizedSkillRevisionRawMirrorAndLongUnicodeArePreservedExactly()=runBlocking {
        val bundle=SkillBundle(name="Synthetic",instructions="Read a local note")
        val skill=SkillRecord("one",bundle,SkillPolicy.digest(bundle),"test",revision=4,enabled=false)
        val text="世界🙂".repeat(5000)+"LONG_END"
        val before=configuration().copy(edgeMirror="RAW_BEFORE",skills=listOf(skill.copy(revision=3)),
            settings=configuration().settings.copy(strings=mapOf("long" to text,"active_session_id" to "old-session")))
        val after=configuration("after").copy(edgeMirror="RAW_AFTER",skills=listOf(skill))
        val f=Fixture(before,after);f.review().use{f.recover(it)}
        val restored=f.files().snapshots(f.files().current()!!)
        assertEquals(before to after,restored);assertEquals(4L,restored.second.skills!!.single().revision)
        assertTrue(restored.first.settings.strings.getValue("long").endsWith("LONG_END"))
    }
    @Test fun protectedStagingFailureKeepsTheOriginalOperationAndAllPortableCopies() {
        val f=Fixture();f.protectedCipher.unavailable=true
        f.review().use{review->assertThrows(IllegalStateException::class.java){review.prepare(f::files,f.generations)}}
        assertEquals(f.original,f.files().current());assertNull(f.generations.operation())
        assertEquals(f.before,snapshot(f.bytes(ConfigurationOwnerRole.BEFORE)).document)
        assertEquals(f.after,snapshot(f.bytes(ConfigurationOwnerRole.AFTER)).document)
    }
    @Test fun staleReviewCannotPrepareOverNewerPendingProgress() {
        val f=Fixture();f.review().use{review->
            val advanced=f.original.copy(step=1);f.files().advance(f.original,advanced)
            assertThrows(IllegalStateException::class.java){review.prepare(f::files,f.generations)}
            assertEquals(advanced,f.files().current());assertEquals(1,File(f.cfg,"stages").list()!!.size)
        }
    }
    @Test fun ownerLeaseTransfersExactlyAndRemainsFrozenUntilRestart()=runBlocking {
        val f=Fixture();f.gate.freeze(f.original.id)
        val intent=f.gate.owned(f.original.id){f.review().use{it.prepare(f::files,f.generations)}}
        f.gate.claimOwnerRecovery(intent);assertEquals(intent.id,f.gate.currentOwner)
        f.gate.claimOwnerRecovery(intent)
        f.gate.owned(intent.id){f.gate.writeNow{assertTrue(f.gate.frozen)}}
        assertThrows(ConfigurationWriteBlocked::class.java){f.gate.writeNow{}}
        val startup=ConfigurationWriteGate();startup.claimOwnerRecovery(intent);assertEquals(intent.id,startup.currentOwner)
        startup.release(intent.id)
    }
    @Test fun ownerLeaseCannotTakeOverUnrelatedConfigurationWork()=runBlocking {
        val f=Fixture();val intent=f.review().use{it.prepare(f::files,f.generations)}
        f.gate.freeze("unrelated-owner")
        try{f.gate.claimOwnerRecovery(intent);fail()}catch(_:IllegalStateException){}
        assertEquals("unrelated-owner",f.gate.currentOwner);f.gate.release("unrelated-owner")
    }
}
