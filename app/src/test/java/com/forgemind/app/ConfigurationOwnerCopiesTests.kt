package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.config.*
import com.forgemind.app.data.credentials.*
import com.forgemind.app.data.skills.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

internal fun ownerPassword()="synthetic-owner-password-123".toCharArray()
internal fun ownerCopies(id:String,before:ConfigurationDocument=configuration(),after:ConfigurationDocument=configuration("after"))=
    SettingsBackupCipher.writer(ownerPassword()).use{ConfigurationOwnerCopies.seal(id,configurationBinding(),before,after,it)}

class ConfigurationOwnerCopiesTests {
    @Test fun writerDoesNotRetainCallerPasswordAndCreatesDistinctAuthenticatedFiles() {
        val password=ownerPassword();val writer=SettingsBackupCipher.writer(password);password.fill('\u0000')
        writer.use {
            val first=it.encrypt("SYNTHETIC_BEFORE_END".toByteArray());val second=it.encrypt("SYNTHETIC_AFTER_END".toByteArray())
            assertFalse(first.contentEquals(second));assertTrue(SettingsBackupCipher.isEnvelope(first));assertTrue(SettingsBackupCipher.isEnvelope(second))
            val nonceOffset="FORGEMIND-SETTINGS-1\n".toByteArray(Charsets.US_ASCII).size+16
            assertFalse(first.copyOfRange(nonceOffset,nonceOffset+12).contentEquals(second.copyOfRange(nonceOffset,nonceOffset+12)))
            assertEquals("SYNTHETIC_BEFORE_END",SettingsBackupCipher.decrypt(first,ownerPassword()).toString(Charsets.UTF_8))
            assertEquals("SYNTHETIC_AFTER_END",SettingsBackupCipher.decrypt(second,ownerPassword()).toString(Charsets.UTF_8))
            assertFalse(it.toString().contains("password-123"))
        }
    }
    @Test fun closedWriterCannotEncryptMoreData() {
        val writer=SettingsBackupCipher.writer(ownerPassword());writer.close()
        assertThrows(IllegalStateException::class.java){writer.encrypt(byteArrayOf(1))}
    }
    @Test fun snapshotsPreserveCompleteDocumentsIncludingLongUnicodeTypedSettingsAndRawMirror() {
        val text="世界🙂".repeat(25000)+"LONG_END"
        val before=configuration().copy(edgeMirror="RAW_MIRROR_END",settings=configuration().settings.copy(strings=mapOf("long" to text),
            booleans=mapOf("b" to true),ints=mapOf("i" to 123),longs=mapOf("l" to Long.MAX_VALUE),floats=mapOf("f" to 1.5f),
            doubles=mapOf("d" to 1.25),stringSets=mapOf("set" to setOf("one","世界"))))
        ownerCopies(UUID.randomUUID().toString(),before).use{copies->
            val plain=SettingsBackupCipher.decrypt(copies.before,ownerPassword())
            try{assertEquals(before,ConfigurationDocuments.decode(plain))}finally{plain.fill(0)}
            assertEquals(configuration("after"),ConfigurationDocuments.decode(SettingsBackupCipher.decrypt(copies.after,ownerPassword())))
            assertFalse(copies.before.toString(Charsets.ISO_8859_1).contains("RAW_MIRROR_END"))
        }
    }
    @Test fun encryptedEnvelopeBindsRoleOperationAndDatabaseSelection() {
        val id=UUID.randomUUID().toString()
        ownerCopies(id).use{copies->
            for((role,data) in listOf(ConfigurationOwnerRole.BEFORE to copies.before,ConfigurationOwnerRole.AFTER to copies.after)) {
                val value=ConfigurationDocuments.json.decodeFromString<ConfigurationOwnerSnapshot>(SettingsBackupCipher.decrypt(data,ownerPassword()).toString(Charsets.UTF_8))
                assertEquals(id,value.id);assertEquals(configurationBinding(),value.binding);assertEquals(role,value.role);assertTrue(value.createdAt>0)
            }
        }
    }
    @Test fun legacySettingsVersionsStillDecodeWithoutAnOwnerEnvelope() {
        for(version in 1..4){val value=configuration().copy(version=version);assertEquals(value,ConfigurationDocuments.decode(ConfigurationDocuments.encode(value)))}
    }
    @Test fun normalImportStillRevokesImportedSkillTrustEvenForABeforeSnapshot() {
        val bundle=SkillBundle(name="Synthetic",instructions="Read a note")
        val skill=SkillRecord("one",bundle,SkillPolicy.digest(bundle),"local",approvedDigest=SkillPolicy.digest(bundle),enabled=true)
        val before=configuration().copy(skills=listOf(skill))
        ownerCopies(UUID.randomUUID().toString(),before).use{copies->
            val restored=ConfigurationDocuments.decode(SettingsBackupCipher.decrypt(copies.before,ownerPassword()))
            assertTrue(restored.skills!!.single().approved)
            val imported=ConfigurationDocuments.desired(restored,configuration());assertFalse(imported.skills!!.single().enabled)
        }
    }
    @Test fun protectedStorageRecoveryAcceptsTheIndependentSnapshotWithoutLocalKeys() {
        ownerCopies(UUID.randomUUID().toString()).use{copies->
            ProtectedStoreRecovery.preview(copies.before,ownerPassword()){}.use{preview->
                assertEquals("settings",preview.review.kind)
                assertEquals(configuration().settings.secrets,preview.values().getValue(ProtectedStoreGenerations.PROVIDERS))
            }
        }
    }
    @Test fun wrongPasswordAndModifiedCiphertextNeverProduceASettingsDocument() {
        ownerCopies(UUID.randomUUID().toString()).use{copies->
            assertThrows(javax.crypto.AEADBadTagException::class.java){SettingsBackupCipher.decrypt(copies.before,"wrong-password".toCharArray())}
            val changed=copies.before.copyOf();changed[changed.lastIndex]=(changed.last().toInt() xor 1).toByte()
            assertThrows(javax.crypto.AEADBadTagException::class.java){SettingsBackupCipher.decrypt(changed,ownerPassword())}
        }
    }
    @Test fun invalidOwnerMetadataIsRejectedWithoutEchoingDocumentValues() {
        val record=ConfigurationOwnerSnapshot(id=UUID.randomUUID().toString(),binding=configurationBinding(),role=ConfigurationOwnerRole.SOURCE,createdAt=0,document=configuration("PRIVATE_END"))
        val bytes=ConfigurationDocuments.utf8(ConfigurationDocuments.json.encodeToString(ConfigurationOwnerSnapshot.serializer(),record))
        val failure=assertThrows(IllegalArgumentException::class.java){ConfigurationDocuments.decode(bytes)}
        assertFalse(failure.toString().contains("PRIVATE_END"))
    }
    @Test fun closingCopiesAndReviewInvalidatesTheirSensitiveCapabilities() {
        val copies=ownerCopies(UUID.randomUUID().toString());copies.close()
        assertThrows(IllegalStateException::class.java){copies.before}
        val source=SettingsBackupCipher.encrypt(ConfigurationDocuments.encode(configuration()),ownerPassword())
        val preview=ConfigurationDocuments.preview(source,ownerPassword()){};preview.close()
        assertThrows(IllegalStateException::class.java){preview.ownerCopies(UUID.randomUUID().toString(),configurationBinding(),configuration(),configuration())}
    }
    @Test fun unauthenticatedManualPreviewCannotSilentlySkipIndependentSnapshots() {
        val preview=ConfigurationPreview(configuration(),byteArrayOf(1))
        assertThrows(IllegalStateException::class.java){preview.ownerCopies(UUID.randomUUID().toString(),configurationBinding(),configuration(),configuration())}
    }
    @Test fun invalidUtf16IsRejectedInsteadOfReplacingSavedCharacters() {
        assertThrows(java.nio.charset.CharacterCodingException::class.java){ConfigurationDocuments.utf8("broken\uD800")}
    }
}
