package com.forgemind.app

import com.forgemind.app.data.archive.PortableSettings
import com.forgemind.app.data.db.*
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.sync.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class ConfigurationSyncNativeStateTests {
    private fun value()=ConfigurationSyncNativeValues(ConfigurationSyncScope.entries.toSet(),
        PortableSettings(strings=mapOf("dark_mode" to "dark"),stringSets=mapOf("set" to linkedSetOf("b","a")),proxySecrets=emptyMap()),
        listOf(McpServerEntity("z","Z",endpoint="https://example.test/z"),McpServerEntity("a","A",endpoint="https://example.test/a")),
        listOf(SshProfileEntity("z","Z"),SshProfileEntity("a","A")),"ru")
    @Test fun persistedFingerprintIgnoresSetAndConnectionOrdering() {
        val a=value();val b=a.copy(scopes=a.scopes.reversed().toSet(),settings=a.settings.copy(stringSets=mapOf("set" to linkedSetOf("a","b"))),mcp=a.mcp.reversed(),ssh=a.ssh.reversed())
        assertEquals(a.fingerprint(),b.fingerprint())
    }
    @Test fun hydratedPresenceIsPlanningEvidenceNotAColdStoreValue() {
        val a=value();val b=a.copy(credentialTargets=setOf(ConfigurationSyncKey(ConfigurationSyncKind.PROVIDER,"openai")))
        assertEquals(a.fingerprint(),b.fingerprint());assertNotEquals(a.planningFingerprint(),b.planningFingerprint())
    }
    @Test fun actualPermissionUriAndSecretChangesStillChangePersistedFingerprint() {
        val a=value()
        assertNotEquals(a.fingerprint(),a.copy(settings=a.settings.copy(strings=a.settings.strings+("saf_tree_uri" to "content://changed"))).fingerprint())
        assertNotEquals(a.fingerprint(),a.copy(settings=a.settings.copy(secrets=mapOf("api_key_probe" to "SYNTHETIC"))).fingerprint())
    }
    @Test fun databaseIdentityIncludesHistoryAndBothNativeConnectionKinds() {
        val a=value();val history="a".repeat(64)
        assertNotEquals(a.databaseFingerprint(history),a.databaseFingerprint("b".repeat(64)))
        assertNotEquals(a.databaseFingerprint(history),a.copy(mcp=a.mcp.map{it.copy(headersJson="{\"a\":\"b\"}")}).databaseFingerprint(history))
        assertNotEquals(a.databaseFingerprint(history),a.copy(ssh=a.ssh.map{it.copy(password="SYNTHETIC")}).databaseFingerprint(history))
    }
    @Test fun implicitBuiltinWithCachedKeyRecognizesItsUnchangedDefaultService()=runBlocking {
        val before=ConfigurationSyncNativeValues(setOf(ConfigurationSyncScope.PROVIDERS),PortableSettings(),emptyList(),emptyList(),"ru",
            setOf(ConfigurationSyncKey(ConfigurationSyncKind.PROVIDER,"openai")))
        val p=ProviderConfig("openai")
        val remote=before.copy(settings=PortableSettings(strings=mapOf("provider_configs_json" to ConfigurationSyncCodec.json.encodeToString(mapOf("openai" to p)))) )
        val result=ConfigurationSyncNativeProjection.project(before,remote.wireState())
        assertTrue(result.desired.settings.strings.getValue("provider_configs_json").contains("openai"))
    }
    @Test fun implicitBuiltinCannotRedirectItsCachedKeyToAnotherHost()=runBlocking {
        val before=ConfigurationSyncNativeValues(setOf(ConfigurationSyncScope.PROVIDERS),PortableSettings(),emptyList(),emptyList(),"ru",
            setOf(ConfigurationSyncKey(ConfigurationSyncKind.PROVIDER,"openai")))
        val p=ProviderConfig("openai",baseUrl="https://different.example.test/v1")
        val remote=before.copy(settings=PortableSettings(strings=mapOf("provider_configs_json" to ConfigurationSyncCodec.json.encodeToString(mapOf("openai" to p)))))
        try{ConfigurationSyncNativeProjection.project(before,remote.wireState());fail()}catch(e:ConfigurationSyncProjectionConflict){assertEquals(ConfigurationSyncProjectionReason.LOCAL_CREDENTIALS,e.reason)}
    }
}
