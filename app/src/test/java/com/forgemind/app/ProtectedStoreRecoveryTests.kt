package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.credentials.*
import com.forgemind.app.data.config.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ProtectedStoreRecoveryTests {
    private fun password()="synthetic-password-123".toCharArray()
    @Test fun keyOnlyFileCanBeReviewedWithoutOpeningTheBrokenStore() {
        val values=ProtectedSecrets(TestSecretBackend(mapOf("api_key_a" to "PRIVATE_END")),TestLegacySecrets())
        val source=ProtectedSecretBackup.export(values,password(),false)
        ProtectedStoreRecovery.preview(source,password()) {error("Keys file cannot validate ordinary settings")}.use{preview->
            assertEquals("keys",preview.review.kind);assertEquals(setOf(ProtectedStoreGenerations.PROVIDERS),preview.values().keys)
            assertEquals("PRIVATE_END",preview.values().getValue(ProtectedStoreGenerations.PROVIDERS)["api_key_a"])
            assertFalse(preview.toString().contains("PRIVATE_END"))
        }
    }
    @Test fun fullSettingsRestoresOnlyItsProtectedPartsAndANewLocalKey() {
        val source=SettingsBackupCipher.encrypt(ConfigurationDocuments.encode(configuration("imported")),password())
        ProtectedStoreRecovery.preview(source,password()){}.use{preview->
            assertEquals("settings",preview.review.kind);assertEquals(4,preview.values().size)
            assertEquals(emptyList<CredentialRecord>(),kotlinx.serialization.json.Json.decodeFromString<List<CredentialRecord>>(preview.values().getValue(ProtectedStoreGenerations.VAULT).getValue("records")))
            assertEquals(32,java.util.Base64.getDecoder().decode(preview.values().getValue(ProtectedStoreGenerations.CONFIGURATION_KEY).getValue("records")).size)
            assertArrayEquals(source,preview.original())
        }
    }
    @Test fun missingOldBackupSectionsDoNotBecomeEmptyCredentialsOrProxyStores() {
        val source=SettingsBackupCipher.encrypt(ConfigurationDocuments.encode(configuration().copy(version=1,credentials=null,
            settings=configuration().settings.copy(proxySecrets=null))),password())
        ProtectedStoreRecovery.preview(source,password()){}.use{preview->
            assertEquals(setOf(ProtectedStoreGenerations.PROVIDERS),preview.values().keys);assertNull(preview.review.credentials);assertFalse(preview.review.localRecoveryKey)
        }
    }
    @Test fun wrongPasswordAndCiphertextChangesAreRejectedBeforeReview() {
        val source=SettingsBackupCipher.encrypt(ConfigurationDocuments.encode(configuration()),password())
        assertThrows(javax.crypto.AEADBadTagException::class.java){ProtectedStoreRecovery.preview(source,"wrong-password".toCharArray()) {}}
        source[source.lastIndex]=(source.last().toInt() xor 1).toByte()
        assertThrows(javax.crypto.AEADBadTagException::class.java){ProtectedStoreRecovery.preview(source,password()) {}}
    }
    @Test fun invalidProtectedHistoryNeverEscapesInErrorText() {
        val document=configuration().copy(settings=configuration().settings.copy(secrets=mapOf(ProtectedSecrets.HISTORY to "PRIVATE_BAD_HISTORY")))
        val source=SettingsBackupCipher.encrypt(ConfigurationDocuments.encode(document),password())
        val failure=assertThrows(IllegalArgumentException::class.java){ProtectedStoreRecovery.preview(source,password()) {}}
        assertFalse(failure.toString().contains("PRIVATE_BAD_HISTORY"))
    }
    @Test fun ordinarySettingsValidationStillRunsForFullBackups() {
        val source=SettingsBackupCipher.encrypt(ConfigurationDocuments.encode(configuration()),password())
        assertThrows(IllegalArgumentException::class.java){ProtectedStoreRecovery.preview(source,password()){throw IllegalArgumentException("PRIVATE_BAD_VALUE")}}
    }
    @Test fun dismissedPreviewCannotSupplyItsValuesOrCiphertextLater() {
        val source=SettingsBackupCipher.encrypt(ConfigurationDocuments.encode(configuration()),password())
        val preview=ProtectedStoreRecovery.preview(source,password()){};preview.close()
        assertThrows(IllegalStateException::class.java){preview.values()};assertThrows(IllegalStateException::class.java){preview.original()}
    }
    @Test fun gateHandoffKeepsUnownedWritesBlockedAndRevokesOldOwner()=runBlocking {
        val gate=ConfigurationWriteGate();gate.freeze("old");gate.handoff("old","new")
        assertTrue(gate.frozen);assertThrows(ConfigurationWriteBlocked::class.java){gate.writeNow{}}
        try{gate.owned("old"){};fail()}catch(_:IllegalStateException){}
        gate.owned("new"){gate.writeNow{}};gate.release("new")
    }
    @Test fun readableWorkingLocalKeyKeepsExistingEncryptedSnapshotsDecryptable() {
        val old=ByteArray(32){it.toByte()};val nonce=ByteArray(12){(it+1).toByte()}
        val cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,javax.crypto.spec.SecretKeySpec(old,"AES"),javax.crypto.spec.GCMParameterSpec(128,nonce))
        val encrypted=cipher.doFinal("EXISTING_SNAPSHOT_END".toByteArray())
        val seeds=mapOf(ProtectedStoreGenerations.CONFIGURATION_KEY to mapOf("records" to java.util.Base64.getEncoder().encodeToString(ByteArray(32){99})))
        val retained=ProtectedStoreRecovery.retainWorkingLocalKey(seeds){java.util.Base64.getEncoder().encodeToString(old)}
        val restored=java.util.Base64.getDecoder().decode(retained.getValue(ProtectedStoreGenerations.CONFIGURATION_KEY).getValue("records"))
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE,javax.crypto.spec.SecretKeySpec(restored,"AES"),javax.crypto.spec.GCMParameterSpec(128,nonce))
        assertEquals("EXISTING_SNAPSHOT_END",cipher.doFinal(encrypted).toString(Charsets.UTF_8))
    }
    @Test fun unavailableOrMalformedLocalKeyUsesTheReviewedNewKeyWithoutInventingAnEmptyValue() {
        val seeds=mapOf(ProtectedStoreGenerations.CONFIGURATION_KEY to mapOf("records" to java.util.Base64.getEncoder().encodeToString(ByteArray(32){7})))
        for(existing in listOf(null,"malformed",java.util.Base64.getEncoder().encodeToString(ByteArray(31))))assertEquals(seeds,ProtectedStoreRecovery.retainWorkingLocalKey(seeds){existing})
        assertEquals(seeds,ProtectedStoreRecovery.retainWorkingLocalKey(seeds){error("synthetic unavailable storage")})
        assertEquals(emptyMap<String,Map<String,String>>(),ProtectedStoreRecovery.retainWorkingLocalKey(emptyMap()){error("Keys-only file must not read unrelated storage")})
    }
    @Test fun normalRecoveryCannotBorrowTheLeaseOfAConcurrentSettingsExport()=runBlocking {
        val gate=ConfigurationWriteGate();gate.freeze("settings-export")
        val requested=ProtectedStoreRecovery.leaseId("new-recovery",null,false,gate.currentOwner)
        try{gate.freeze(requested);fail("Recovery borrowed another operation's lease")}catch(_:IllegalStateException){}
        gate.owned("settings-export"){gate.writeNow{}}
        assertTrue(gate.frozen);gate.release("settings-export")
        gate.freeze(requested);gate.owned("new-recovery"){gate.writeNow{}};gate.release("new-recovery")
    }
}
