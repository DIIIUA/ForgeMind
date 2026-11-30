package com.forgemind.app

import com.forgemind.app.data.credentials.*
import org.junit.Assert.*
import org.junit.Test

internal class TestSecretBackend(var data:Map<String,String> = emptyMap()):ProtectedSecretBackend {
    var unavailable=false;var failNextWrite=false;var badReadback=false;var writes=0
    override fun snapshot():Map<String,String> {
        if(unavailable)error("SYNTHETIC_VALUE_MUST_NOT_LEAK")
        return if(badReadback && writes>0)data+mapOf("unexpected" to "readback") else data.toMap()
    }
    override fun replace(values:Map<String,String>) {
        writes++
        if(unavailable)error("SYNTHETIC_VALUE_MUST_NOT_LEAK")
        if(failNextWrite){failNextWrite=false;throw java.io.IOException("SYNTHETIC_VALUE_MUST_NOT_LEAK")}
        data=values.toMap()
    }
}
internal class TestLegacySecrets(var data:Map<String,String> = emptyMap()):LegacySecretSource {
    var clearWorks=true;var clears=0;var beforeClear:(()->Unit)?=null
    override fun snapshot()=data.toMap()
    override fun clearIfUnchanged(expected:Map<String,String>):Boolean {
        clears++;beforeClear?.invoke()
        if(!clearWorks || data!=expected)return false
        data=emptyMap();return true
    }
}

class ProtectedSecretsTests {
    @Test fun migrationCopiesExactUnicodeValuesBeforeClearingLegacyStorage() {
        val body="x".repeat(8191)+"Секрет🧠世界\n".repeat(10_000)+"VALUE_END"
        val backend=TestSecretBackend();val legacy=TestLegacySecrets(mapOf("api_key_local" to body))
        legacy.beforeClear={assertEquals(body,backend.data["api_key_local"]);assertTrue(backend.data.containsKey(ProtectedSecrets.HISTORY))}
        val store=ProtectedSecrets(backend,legacy)
        assertEquals(body,store.getString("api_key_local"));assertTrue(legacy.data.isEmpty())
        assertEquals(body,ProtectedSecrets(backend,legacy).getString("api_key_local"))
    }
    @Test fun conflictingLegacyValueDoesNotReplaceTheCurrentProtectedKey() {
        val backend=TestSecretBackend(mapOf("api_key_a" to "protected-value"));val legacy=TestLegacySecrets(mapOf("api_key_a" to "legacy-value"))
        val store=ProtectedSecrets(backend,legacy);assertEquals("protected-value",store.getString("api_key_a"))
        val info=store.inspect();assertEquals(2,info.versions.size)
        val old=info.versions.single{it.origin==SecretVersionOrigin.LEGACY}
        store.select(old.id,info.revision);assertEquals("legacy-value",store.getString("api_key_a"))
        assertTrue(store.inspect().versions.any{it.origin==SecretVersionOrigin.PREVIOUS && !it.active})
    }
    @Test fun keystoreOutageNeverWritesPlaintextOrClearsTheOldSource() {
        val backend=TestSecretBackend().apply{unavailable=true};val legacy=TestLegacySecrets(mapOf("api_key_a" to "legacy"))
        val store=ProtectedSecrets(backend,legacy)
        val error=assertThrows(SecretStorageUnavailable::class.java){store.getString("api_key_a")}
        assertFalse(error.toString().contains("SYNTHETIC_VALUE_MUST_NOT_LEAK"));assertNull(error.cause)
        assertEquals(0,backend.writes);assertEquals(0,legacy.clears);assertEquals("legacy",legacy.data["api_key_a"])
        assertFalse(store.inspect().available);assertEquals(1,store.inspect().legacyPending)
    }
    @Test fun failedProtectedWriteRetainsAllPriorValuesAndLegacySnapshot() {
        val backend=TestSecretBackend(mapOf("api_key_a" to "original")).apply{failNextWrite=true}
        val legacy=TestLegacySecrets(mapOf("api_key_a" to "legacy"))
        assertThrows(SecretStorageUnavailable::class.java){ProtectedSecrets(backend,legacy).getString("api_key_a")}
        assertEquals(mapOf("api_key_a" to "original"),backend.data);assertEquals("legacy",legacy.data["api_key_a"]);assertEquals(0,legacy.clears)
    }
    @Test fun readbackMismatchCannotEraseLegacyValues() {
        val backend=TestSecretBackend().apply{badReadback=true};val legacy=TestLegacySecrets(mapOf("api_key_a" to "legacy"))
        assertThrows(SecretStorageUnavailable::class.java){ProtectedSecrets(backend,legacy).getString("api_key_a")}
        assertTrue(backend.data.isEmpty());assertEquals(0,legacy.clears);assertEquals("legacy",legacy.data["api_key_a"])
    }
    @Test fun failedCleanupCannotResurrectAnExplicitlyRemovedKey() {
        val backend=TestSecretBackend();val legacy=TestLegacySecrets(mapOf("api_key_a" to "legacy")).apply{clearWorks=false}
        val store=ProtectedSecrets(backend,legacy);assertEquals("legacy",store.getString("api_key_a"))
        store.edit().remove("api_key_a").commit()
        assertNull(ProtectedSecrets(backend,legacy).getString("api_key_a"));assertEquals("legacy",legacy.data["api_key_a"])
        assertTrue(store.inspect().versions.isNotEmpty());legacy.clearWorks=true;store.inspect();assertTrue(legacy.data.isEmpty())
    }
    @Test fun failedCleanupCannotOverwriteANewerKeyOnTheNextRead() {
        val backend=TestSecretBackend();val legacy=TestLegacySecrets(mapOf("api_key_a" to "old")).apply{clearWorks=false}
        val store=ProtectedSecrets(backend,legacy);store.getString("api_key_a");store.edit().putString("api_key_a","new").apply()
        assertEquals("new",ProtectedSecrets(backend,legacy).getString("api_key_a"))
    }
    @Test fun changedLegacySnapshotIsKeptUntilAllNewValuesAreCopied() {
        val backend=TestSecretBackend();val legacy=TestLegacySecrets(mapOf("api_key_a" to "first"))
        legacy.beforeClear={legacy.data=legacy.data+mapOf("api_key_b" to "second")}
        val store=ProtectedSecrets(backend,legacy);store.getString("api_key_a")
        assertEquals(2,legacy.data.size);legacy.beforeClear=null
        store.inspect();assertTrue(legacy.data.isEmpty())
        assertTrue(store.inspect().versions.any{it.key=="api_key_b" && !it.active}) // Later old writes are never silently activated.
    }
    @Test fun normalReplacementAndRemovalKeepPriorVersionsRecoverable() {
        val backend=TestSecretBackend(mapOf("api_key_a" to "one"));val store=ProtectedSecrets(backend,TestLegacySecrets())
        store.edit().putString("api_key_a","two").apply();store.edit().remove("api_key_a").apply()
        val info=store.inspect();assertEquals(2,info.versions.size);assertNull(store.getString("api_key_a"))
        info.versions.forEach{version->store.select(version.id,store.inspect().revision);assertNotNull(store.getString("api_key_a"))}
    }
    @Test fun staleOwnerChoiceCannotOverwriteAConcurrentKeyUpdate() {
        val store=ProtectedSecrets(TestSecretBackend(),TestLegacySecrets(mapOf("api_key_a" to "legacy")))
        val info=store.inspect();store.edit().putString("api_key_a","new").apply()
        assertThrows(SecretStorageUnavailable::class.java){store.select(info.versions.first().id,info.revision)}
        assertEquals("new",store.getString("api_key_a"))
    }
    @Test fun bulkRestorePreservesDisplacedValuesAndIncomingHistoryAcrossRecreation() {
        val source=ProtectedSecrets(TestSecretBackend(mapOf("api_key_a" to "source-old")),TestLegacySecrets())
        source.edit().putString("api_key_a","source-current").apply()
        val backend=TestSecretBackend(mapOf("api_key_a" to "target-old","voice_stt_key" to "voice"));val target=ProtectedSecrets(backend,TestLegacySecrets())
        val editor=target.edit().clear();source.all.forEach{(key,value)->editor.putString(key,value)};editor.commit()
        val reopened=ProtectedSecrets(backend,TestLegacySecrets())
        assertEquals("source-current",reopened.getString("api_key_a"));assertNull(reopened.getString("voice_stt_key"))
        assertEquals(3,reopened.inspect().versions.size)
    }
    @Test fun ownerImportOnlyUpdatesIncludedFieldsAndArchivesTheirPredecessors() {
        val store=ProtectedSecrets(TestSecretBackend(mapOf("api_key_a" to "old","api_key_b" to "kept")),TestLegacySecrets())
        store.ownerImport(mapOf("api_key_a" to "imported"))
        assertEquals("kept",store.getString("api_key_b"));assertEquals("imported",store.getString("api_key_a"))
        assertTrue(store.inspect().versions.any{it.origin==SecretVersionOrigin.IMPORTED && it.active})
        assertTrue(store.inspect().versions.any{it.origin==SecretVersionOrigin.PREVIOUS && !it.active})
    }
    @Test fun malformedHistoryCannotBeAppliedOrDestroyExistingData() {
        val backend=TestSecretBackend(mapOf("api_key_a" to "kept"));val store=ProtectedSecrets(backend,TestLegacySecrets())
        assertThrows(IllegalArgumentException::class.java){store.validateExport(mapOf(ProtectedSecrets.HISTORY to "{SYNTHETIC_SECRET"))}
        assertThrows(SecretStorageUnavailable::class.java){store.edit().clear().putString(ProtectedSecrets.HISTORY,"{SYNTHETIC_SECRET").commit()}
        assertEquals("kept",backend.data["api_key_a"])
    }
    @Test fun invalidUtf16IsRejectedWithoutReplacingTheOriginalValue() {
        val backend=TestSecretBackend(mapOf("api_key_a" to "kept"));val store=ProtectedSecrets(backend,TestLegacySecrets())
        assertThrows(SecretStorageUnavailable::class.java){store.edit().putString("api_key_a","bad\uD800").apply()}
        assertEquals("kept",backend.data["api_key_a"])
    }
    @Test fun metadataAndFailuresNeverContainSecretValues() {
        val protected="PROTECTED_SENSITIVE_VALUE";val legacy="LEGACY_SENSITIVE_VALUE"
        val store=ProtectedSecrets(TestSecretBackend(mapOf("api_key_a" to protected)),TestLegacySecrets(mapOf("api_key_a" to legacy)))
        val text=store.inspect().toString();assertFalse(text.contains(protected));assertFalse(text.contains(legacy))
        val error=assertThrows(SecretStorageUnavailable::class.java){store.select("missing",store.inspect().revision)}
        assertFalse(error.toString().contains(protected));assertFalse(error.toString().contains(legacy));assertNull(error.cause)
    }
}
