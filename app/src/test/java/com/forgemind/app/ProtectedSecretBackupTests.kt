package com.forgemind.app

import com.forgemind.app.data.archive.SettingsBackupCipher
import com.forgemind.app.data.credentials.*
import org.junit.Assert.*
import org.junit.Test

class ProtectedSecretBackupTests {
    private fun password()="synthetic-password-123".toCharArray()
    @Test fun exportIsEncryptedAndPreviewDoesNotApplyAnything() {
        val source=ProtectedSecrets(TestSecretBackend(mapOf("api_key_a" to "PRIVATE_VALUE_END")),TestLegacySecrets())
        val data=ProtectedSecretBackup.export(source,password(),false)
        assertFalse(data.toString(Charsets.ISO_8859_1).contains("PRIVATE_VALUE_END"))
        val backend=TestSecretBackend(mapOf("api_key_a" to "target"));val target=ProtectedSecrets(backend,TestLegacySecrets())
        ProtectedSecretBackup.preview(data,password(),target).use{preview->
            assertEquals(listOf("api_key_a"),preview.keys);assertEquals("target",backend.data["api_key_a"])
            assertFalse(preview.toString().contains("PRIVATE_VALUE_END"));preview.apply(target)
        }
        assertEquals("PRIVATE_VALUE_END",target.getString("api_key_a"))
    }
    @Test fun legacyRescueWorksDuringKeystoreOutageWithoutTouchingEitherStore() {
        val backend=TestSecretBackend().apply{unavailable=true};val legacy=TestLegacySecrets(mapOf("api_key_a" to "LEGACY_RESCUE_END"))
        val source=ProtectedSecrets(backend,legacy);val data=ProtectedSecretBackup.export(source,password(),true)
        assertEquals(0,backend.writes);assertEquals(0,legacy.clears)
        val target=ProtectedSecrets(TestSecretBackend(),TestLegacySecrets())
        ProtectedSecretBackup.preview(data,password(),target).use{assertTrue(it.legacyOnly);it.apply(target)}
        assertEquals("LEGACY_RESCUE_END",target.getString("api_key_a"))
    }
    @Test fun historyAndDisplacedKeysSurviveProtectedRoundTrip() {
        val source=ProtectedSecrets(TestSecretBackend(mapOf("api_key_a" to "OLD_END")),TestLegacySecrets())
        source.edit().putString("api_key_a","CURRENT_END").apply()
        val target=ProtectedSecrets(TestSecretBackend(mapOf("api_key_a" to "TARGET_END","api_key_b" to "KEEP_END")),TestLegacySecrets())
        val data=ProtectedSecretBackup.export(source,password(),false)
        ProtectedSecretBackup.preview(data,password(),target).use{it.apply(target)}
        assertEquals("CURRENT_END",target.getString("api_key_a"));assertEquals("KEEP_END",target.getString("api_key_b"))
        assertTrue(target.inspect().versions.count{it.key=="api_key_a"}>=3)
    }
    @Test fun wrongPasswordAndTamperedCiphertextNeverChangeTheTarget() {
        val source=ProtectedSecrets(TestSecretBackend(mapOf("api_key_a" to "source")),TestLegacySecrets())
        val data=ProtectedSecretBackup.export(source,password(),false)
        val backend=TestSecretBackend(mapOf("api_key_a" to "kept"));val target=ProtectedSecrets(backend,TestLegacySecrets())
        assertThrows(javax.crypto.AEADBadTagException::class.java){ProtectedSecretBackup.preview(data,"incorrect-password".toCharArray(),target)}
        data[data.lastIndex]=(data.last().toInt() xor 1).toByte()
        assertThrows(javax.crypto.AEADBadTagException::class.java){ProtectedSecretBackup.preview(data,password(),target)}
        assertEquals(mapOf("api_key_a" to "kept"),backend.data)
    }
    @Test fun incompatibleSettingsFileAndMalformedMetadataAreRejectedWithSanitizedErrors() {
        val target=ProtectedSecrets(TestSecretBackend(mapOf("api_key_a" to "kept")),TestLegacySecrets())
        for(raw in listOf("{\"version\":4,\"settings\":{}}",
            "{\"kind\":\"provider-secrets\",\"legacyOnly\":false,\"values\":{\"${ProtectedSecrets.HISTORY}\":\"SYNTHETIC_SECRET\"}}")) {
            val data=SettingsBackupCipher.encrypt(raw.toByteArray(),password())
            val error=assertThrows(IllegalArgumentException::class.java){ProtectedSecretBackup.preview(data,password(),target)}
            assertFalse(error.toString().contains("SYNTHETIC_SECRET"));assertEquals("kept",target.getString("api_key_a"))
        }
    }
    @Test fun dismissedPreviewCannotLaterApplyItsPlaintextPayload() {
        val source=ProtectedSecrets(TestSecretBackend(mapOf("api_key_a" to "new")),TestLegacySecrets())
        val target=ProtectedSecrets(TestSecretBackend(mapOf("api_key_a" to "old")),TestLegacySecrets())
        val preview=ProtectedSecretBackup.preview(ProtectedSecretBackup.export(source,password(),false),password(),target)
        preview.close();assertThrows(IllegalStateException::class.java){preview.apply(target)};assertEquals("old",target.getString("api_key_a"))
    }
}
