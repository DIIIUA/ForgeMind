package com.forgemind.app

import com.forgemind.app.data.archive.PortableSettings
import com.forgemind.app.data.model.*
import com.forgemind.app.data.sync.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ConfigurationSyncBindingTests {
    private val json=Json{encodeDefaults=true}
    private val all=ConfigurationSyncScope.entries.toSet()
    private suspend fun capture(p:ProviderConfig)=ConfigurationSyncCapture.capture(all,
        {PortableSettings(strings=mapOf("provider_configs_json" to json.encodeToString(mapOf(p.providerId to p))))},
        {emptyList<com.forgemind.app.data.db.McpServerEntity>() to emptyList()},{_,_->PortableSettings()},{"ru"})
    private fun provider()=ProviderConfig("custom_bind",apiKeysRaw="SYNTHETIC_INLINE",baseUrl="https://first.example.test/v1")
    private fun proof(s:ConfigurationSyncState)=s.rows.single{it.key.kind==ConfigurationSyncKind.SECRET}.targetBinding

    @Test fun capturedSecretsHaveServiceProofWhileOrdinaryRowsCarryNoBinding()=runBlocking {
        val state=capture(provider())
        assertNotNull(proof(state));assertTrue(state.rows.filter{it.key.kind.scope!=ConfigurationSyncScope.SECRETS}.all{it.targetBinding==null})
        assertEquals(state.index(),ConfigurationSyncCodec.decode(ConfigurationSyncCodec.encode(state)).index())
    }
    @Test fun modelTemperatureNameAndKeyRotationDoNotChangeServiceIdentity()=runBlocking {
        assertEquals(proof(capture(provider())),proof(capture(provider().copy(apiKeysRaw="ROTATED",modelId="other-model",temperature=0.1f,customDisplayName="New name"))))
    }
    @Test fun endpointProtocolAuthModeAndProxyRouteChangeTheProof()=runBlocking {
        val original=proof(capture(provider()))
        for(changed in listOf(provider().copy(baseUrl="https://second.example.test/v1"),provider().copy(wireProtocolOverride=WireProtocol.ANTHROPIC),
            provider().copy(authMode=ProviderAuthMode.QUERY_KEY),provider().copy(proxy=ProviderProxyConfig(ProviderProxyMode.HTTP,"proxy.example.test",8080))))
            assertNotEquals(original,proof(capture(changed)))
    }
    @Test fun providerIdAndCredentialDomainCannotBorrowAnotherTargetsProof()=runBlocking {
        val p=provider();assertNotEquals(proof(capture(p)),proof(capture(p.copy(providerId="another"))))
        assertEquals(ConfigurationSyncKey(ConfigurationSyncKind.PROVIDER,"custom_bind"),ConfigurationSyncBindings.target(ConfigurationSyncKey(ConfigurationSyncKind.SECRET,"api_key_custom_bind")))
        assertEquals(ConfigurationSyncKey(ConfigurationSyncKind.SSH,"custom_bind"),ConfigurationSyncBindings.target(ConfigurationSyncKey(ConfigurationSyncKind.SECRET,"ssh_key_custom_bind")))
    }
    @Test fun opaqueAuthPrefixIsOnlyInOptedInPrivateRows()=runBlocking {
        val state=capture(provider().copy(customAuthPrefix="OPAQUE_PREFIX_MARKER"))
        val public=state.rows.single{it.key.kind==ConfigurationSyncKind.PROVIDER}
        assertFalse(public.value.toString().contains("OPAQUE_PREFIX_MARKER"))
        assertTrue(state.rows.single{it.key.kind==ConfigurationSyncKind.PROVIDER_PRIVATE}.value.toString().contains("OPAQUE_PREFIX_MARKER"))
    }
    @Test fun concurrentServiceChangeAndKeyEditNeedConflictReviewEvenWhenMetadataAndSecretsAreSeparateRows()=runBlocking {
        val base=capture(provider());val local=capture(provider().copy(apiKeysRaw="LOCAL_ROTATION"));val remote=capture(provider().copy(baseUrl="https://second.example.test/v1"))
        val plan=ConfigurationSyncMerge.plan(base,local,remote)
        assertTrue(plan.conflicts.any{it.key==ConfigurationSyncKey(ConfigurationSyncKind.SECRET,"api_key_custom_bind")})
    }
    @Test fun legacyMissingProofRemainsReadableButCannotMasqueradeAsMalformedProof()=runBlocking {
        val state=capture(provider());val legacy=state.copy(rows=state.rows.map{it.copy(targetBinding=null)})
        assertEquals(legacy,ConfigurationSyncCodec.decode(ConfigurationSyncCodec.encode(legacy)))
        val broken=state.copy(rows=state.rows.map{if(it.key.kind==ConfigurationSyncKind.SECRET)it.copy(targetBinding="not-a-proof") else it})
        try{broken.validate();fail()}catch(_:IllegalArgumentException){}
    }
    @Test fun emptyPrivateDefaultsAreNotRecreatedAfterObservedSecretDeletion()=runBlocking {
        val state=capture(provider().copy(apiKeysRaw=""))
        assertTrue(state.rows.none{it.key.kind.scope==ConfigurationSyncScope.SECRETS})
    }
}
