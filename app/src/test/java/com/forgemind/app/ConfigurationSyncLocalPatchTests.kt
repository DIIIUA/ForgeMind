package com.forgemind.app

import com.forgemind.app.data.archive.PortableSettings
import com.forgemind.app.data.config.ConfigurationWriteGate
import com.forgemind.app.data.credentials.*
import com.forgemind.app.data.sync.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ConfigurationSyncLocalPatchTests {
    private fun reject(action:()->Unit){try{action();fail()}catch(_:Exception){}}
    @Test fun ordinaryPatchPreservesAllTypesAndUnknownUnselectedValues() {
        val before=PortableSettings(strings=mapOf("dark_mode" to "dark"),ints=mapOf("int" to 1),longs=mapOf("long" to Long.MAX_VALUE),
            floats=mapOf("float" to 1.25f),doubles=mapOf("double" to 2.5),booleans=mapOf("flag" to true),stringSets=mapOf("set" to setOf("🙂","世界")))
        val after=before.copy(strings=mapOf("dark_mode" to "light"))
        val current=before.copy(strings=before.strings+("new_local" to "KEEP"))
        val actual=ConfigurationSyncPreferences.apply(current,before,after)
        assertEquals("light",actual.strings["dark_mode"]);assertEquals("KEEP",actual.strings["new_local"])
        assertEquals(before.copy(strings=actual.strings),actual)
    }
    @Test fun typedReplacementDeletionAndRepeatedApplyAreExact() {
        val before=PortableSettings(strings=mapOf("x" to "1","delete" to "keep-before"))
        val after=PortableSettings(ints=mapOf("x" to 2))
        assertEquals(after,ConfigurationSyncPreferences.apply(before,before,after))
        assertEquals(after,ConfigurationSyncPreferences.apply(after,before,after))
    }
    @Test fun thirdChangedValueAndUnsupportedOrDuplicateTypesAreRejected() {
        reject{ConfigurationSyncMapPatch.apply(mapOf("x" to "third"),mapOf("x" to "before"),mapOf("x" to "after"))}
        reject{ConfigurationSyncPreferences.entries(PortableSettings(strings=mapOf("x" to "a"),ints=mapOf("x" to 1)))}
        reject{ConfigurationSyncPreferences.fromEntries(mapOf("x" to setOf(1)))}
        reject{ConfigurationSyncPreferences.entries(PortableSettings(floats=mapOf("x" to Float.NaN)))}
    }
    private fun store(initial:Map<String,String>):ProtectedSecrets {
        var state=initial
        return ProtectedSecrets(object:ProtectedSecretBackend{override fun snapshot()=state;override fun replace(values:Map<String,String>){state=values.toMap()}},
            object:LegacySecretSource{override fun snapshot()=emptyMap<String,String>();override fun clearIfUnchanged(expected:Map<String,String>)=true})
    }
    @Test fun realProtectedEditorKeepsLicenseHostAuthAndHistoricalOldKey() {
        val store=store(mapOf("api_key_probe" to "OLD_SYNTHETIC","license_token_sf1" to "LOCAL_LICENSE","mcp_host_token" to "LOCAL_HOST"))
        ConfigurationSyncSecretPatch.apply(store,mapOf("api_key_probe" to "OLD_SYNTHETIC"),mapOf("api_key_probe" to "NEW_SYNTHETIC"))
        assertEquals("LOCAL_LICENSE",store.getString("license_token_sf1"));assertEquals("LOCAL_HOST",store.getString("mcp_host_token"))
        val version=store.inspect().versions.single{it.key=="api_key_probe" && it.origin==SecretVersionOrigin.PREVIOUS}
        store.select(version.id,store.inspect().revision);assertEquals("OLD_SYNTHETIC",store.getString("api_key_probe"))
    }
    @Test fun secretDeletionRetainsRecoverableOldValueAndIdempotentRetry() {
        val store=store(mapOf("api_key_probe" to "OLD_SYNTHETIC"))
        ConfigurationSyncSecretPatch.apply(store,mapOf("api_key_probe" to "OLD_SYNTHETIC"),emptyMap())
        ConfigurationSyncSecretPatch.apply(store,mapOf("api_key_probe" to "OLD_SYNTHETIC"),emptyMap())
        assertNull(store.getString("api_key_probe"));val old=store.inspect().versions.single{it.key=="api_key_probe"}
        store.select(old.id,store.inspect().revision);assertEquals("OLD_SYNTHETIC",store.getString("api_key_probe"))
    }
    @Test fun secretPatchRejectsLocalAuthorityNamesAndAnUncapturedActiveValue() {
        val store=store(mapOf("api_key_probe" to "THIRD_SYNTHETIC","license_token_sf1" to "LOCAL"))
        reject{ConfigurationSyncSecretPatch.apply(store,mapOf("api_key_probe" to "OLD"),mapOf("api_key_probe" to "NEW"))}
        reject{ConfigurationSyncSecretPatch.apply(store,mapOf("license_token_sf1" to "LOCAL"),emptyMap())}
        assertEquals("THIRD_SYNTHETIC",store.getString("api_key_probe"));assertEquals("LOCAL",store.getString("license_token_sf1"))
    }
    @Test fun ownerGuardRequiresActualCoroutineLeaseAcrossDispatcherChanges()=runBlocking {
        val gate=ConfigurationWriteGate();reject{gate.requireOwnership()};gate.freeze("owner")
        reject{gate.requireOwnership()}
        gate.owned("owner"){withContext(Dispatchers.IO){gate.requireOwnership()}}
        gate.release("owner");assertFalse(gate.frozen)
    }
}
