package com.forgemind.app

import com.forgemind.app.data.archive.PortableSettings
import com.forgemind.app.data.db.*
import com.forgemind.app.data.model.*
import com.forgemind.app.data.sync.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ConfigurationSyncNativeProjectionTests {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val all=ConfigurationSyncScope.entries.toSet()
    private val ordinary=all-ConfigurationSyncScope.SECRETS
    private fun provider()=ProviderConfig("custom_one",apiKeysRaw="INLINE_LOCAL",baseUrl="https://first.example.test/v1",
        customHeadersJson="{\"Authorization\":\"LOCAL_HEADER\"}",allowInsecureSsl=true)
    private fun native(scopes:Set<ConfigurationSyncScope> = all,p:ProviderConfig=provider(),
        agent:AgentSettings=AgentSettings(autoApproveAll=true,allowedTools=listOf("screen_act"),blockedTools=listOf("delete"),globalSystemPrompt="LOCAL_PROMPT"))=
        ConfigurationSyncNativeValues(scopes,PortableSettings(strings=mapOf("provider_configs_json" to json.encodeToString(mapOf(p.providerId to p)),
            "agent_settings_json" to json.encodeToString(agent),"active_provider" to p.providerId,"active_session_id" to "LOCAL_CHAT",
            "saf_tree_uri" to "content://local/grant","mcp_host_settings_json" to json.encodeToString(McpHostSettings(enabled=true,authToken="LOCAL_HOST_AUTH")),
            "future_setting" to "UNKNOWN_LOCAL_VALUE"),booleans=mapOf("future_bool" to true),ints=mapOf("future_int" to 123),
            longs=mapOf("future_long" to Long.MAX_VALUE),floats=mapOf("future_float" to 1.25f),doubles=mapOf("future_double" to 3.25),
            stringSets=mapOf("future_set" to setOf("世界🙂","tail")),
            secrets=if(ConfigurationSyncScope.SECRETS in scopes)mapOf("api_key_custom_one" to "ACTIVE_LOCAL") else emptyMap(),
            proxySecrets=if(ConfigurationSyncScope.SECRETS in scopes)emptyMap() else null),
            listOf(McpServerEntity("mcp","Local",endpoint="https://mcp.example.test/rpc",headersJson="{\"Authorization\":\"LOCAL_MCP\"}",
                enabled=true,cachedToolsJson="[\"LOCAL_CACHE\"]",lastConnectedAt=123,lastError="LOCAL_ERROR")),
            listOf(SshProfileEntity("ssh","Local",host="ssh.example.test",username="local",password="LOCAL_SSH",isDefault=true,enabled=true)),"ru")
    private fun withProvider(n:ConfigurationSyncNativeValues,p:ProviderConfig)=n.copy(settings=n.settings.copy(strings=n.settings.strings+
        ("provider_configs_json" to json.encodeToString(mapOf(p.providerId to p)))))
    private fun readProvider(n:ConfigurationSyncNativeValues)=json.decodeFromString<Map<String,ProviderConfig>>(n.settings.strings.getValue("provider_configs_json")).getValue("custom_one")
    private fun readAgent(n:ConfigurationSyncNativeValues)=json.decodeFromString<AgentSettings>(n.settings.strings.getValue("agent_settings_json"))
    private suspend fun rejected(reason:ConfigurationSyncProjectionReason,action:suspend()->Unit) {
        try{action();fail("Expected projection conflict")}catch(error:ConfigurationSyncProjectionConflict){assertEquals(reason,error.reason)}
    }
    @Test fun settingsOnlyPreserveApprovalsLocalAuthorityOtherTypesAndConnections()=runBlocking {
        val before=native(setOf(ConfigurationSyncScope.SETTINGS));val remote=native(agent=AgentSettings(autoApproveAll=false,allowedTools=listOf("other"),globalSystemPrompt="REMOTE_PROMPT"))
        val result=ConfigurationSyncNativeProjection.project(before,remote.wireState()).desired
        assertTrue(readAgent(result).autoApproveAll);assertEquals(listOf("screen_act"),readAgent(result).allowedTools)
        assertEquals(listOf("delete"),readAgent(result).blockedTools);assertEquals("REMOTE_PROMPT",readAgent(result).globalSystemPrompt)
        for(name in listOf("active_session_id","saf_tree_uri","mcp_host_settings_json","future_setting"))assertEquals(before.settings.strings[name],result.settings.strings[name])
        assertEquals(before.settings.ints,result.settings.ints);assertEquals(before.settings.longs,result.settings.longs)
        assertEquals(before.settings.floats,result.settings.floats);assertEquals(before.settings.doubles,result.settings.doubles);assertEquals(before.settings.stringSets,result.settings.stringSets)
        assertEquals(before.mcp,result.mcp);assertEquals(before.ssh,result.ssh)
    }
    @Test fun modelParameterChangesPreserveUnselectedKeysHeadersAndLocalTlsPolicy()=runBlocking {
        val before=native(ordinary);val remote=native(p=provider().copy(modelId="new-model",temperature=0.2f,apiKeysRaw="REMOTE_INLINE",allowInsecureSsl=false,
            customHeadersJson="{\"Authorization\":\"REMOTE_HEADER\"}"))
        val result=ConfigurationSyncNativeProjection.project(before,remote.wireState()).desired;val p=readProvider(result)
        assertEquals("new-model",p.modelId);assertEquals("INLINE_LOCAL",p.apiKeysRaw);assertTrue(p.allowInsecureSsl)
        assertEquals(provider().customHeadersJson,p.customHeadersJson);assertTrue(result.settings.secrets.isEmpty());assertNull(result.settings.proxySecrets)
    }
    @Test fun sameServiceKeepsLocalUriQueryCredentialsWhenSecretsWereNotSelected()=runBlocking {
        val before=native(ordinary,p=provider().copy(baseUrl="https://first.example.test/v1?token=LOCAL_QUERY"))
        val remote=native(p=provider().copy(baseUrl="https://first.example.test/v1?token=REMOTE_QUERY",modelId="new-model"))
        val after=ConfigurationSyncNativeProjection.project(before,remote.wireState()).desired
        assertEquals("https://first.example.test/v1?token=LOCAL_QUERY",readProvider(after).baseUrl)
    }
    @Test fun changingServiceCannotForwardLocalInlineCredentialsWithoutSecretSelection()=runBlocking {
        val before=native(ordinary);val original=before.fingerprint();val remote=native(p=provider().copy(baseUrl="https://different.example.test/v1"))
        rejected(ConfigurationSyncProjectionReason.LOCAL_CREDENTIALS){ConfigurationSyncNativeProjection.project(before,remote.wireState())}
        assertEquals(original,before.fingerprint())
    }
    @Test fun cachedCredentialPresenceGuardsProtectedKeysWithoutReadingTheirValues()=runBlocking {
        val p=provider().copy(apiKeysRaw="",customHeadersJson="{}");val before=native(ordinary,p).copy(credentialTargets=setOf(ConfigurationSyncKey(ConfigurationSyncKind.PROVIDER,p.providerId)))
        val remote=native(p=p.copy(baseUrl="https://different.example.test/v1"))
        rejected(ConfigurationSyncProjectionReason.LOCAL_CREDENTIALS){ConfigurationSyncNativeProjection.project(before,remote.wireState())}
    }
    @Test fun keylessLocalModelMayChangeItsEndpointWithoutInventingASecretPermissionRequest()=runBlocking {
        val p=provider().copy(apiKeysRaw="",customHeadersJson="{}");val before=native(ordinary,p)
        val remote=native(p=p.copy(baseUrl="http://127.0.0.1:9000/v1"))
        val result=ConfigurationSyncNativeProjection.project(before,remote.wireState()).desired
        assertEquals("http://127.0.0.1:9000/v1",readProvider(result).baseUrl)
    }
    @Test fun fullOptInUsesBoundIncomingCredentialsAndMigratesInlineProviderKeyOutOfPreferences()=runBlocking {
        val before=native();val changed=withProvider(native(),provider().copy(baseUrl="https://different.example.test/v1",apiKeysRaw="INLINE_REMOTE"))
        val remote=changed.copy(settings=changed.settings.copy(secrets=mapOf("api_key_custom_one" to "ACTIVE_REMOTE")))
        val result=ConfigurationSyncNativeProjection.project(before,remote.wireState())
        assertEquals(before.fingerprint(),result.expectedFingerprint);assertEquals("ACTIVE_REMOTE",result.desired.settings.secrets["api_key_custom_one"])
        assertEquals("",readProvider(result.desired).apiKeysRaw);assertEquals("https://different.example.test/v1",readProvider(result.desired).baseUrl)
        assertEquals("ACTIVE_LOCAL",before.settings.secrets["api_key_custom_one"])
    }
    @Test fun mixedMetadataAndCredentialsFromDifferentServicesAreRejectedBeforeAnyNativeWrite()=runBlocking {
        val before=native();val local=before.wireState();val remote=native(p=provider().copy(baseUrl="https://different.example.test/v1")).wireState()
        val localKey=local.rows.single{it.key.kind==ConfigurationSyncKind.SECRET && it.key.id=="api_key_custom_one"}
        val mixed=remote.copy(rows=remote.rows.map{if(it.key==localKey.key)localKey else it})
        rejected(ConfigurationSyncProjectionReason.DIFFERENT_SERVICE){ConfigurationSyncNativeProjection.project(before,mixed)}
    }
    @Test fun legacyUnboundSecretsStayReadableButCannotBeAppliedAsAuthorizedCredentials()=runBlocking {
        val before=native();val legacy=before.wireState().copy(rows=before.wireState().rows.map{it.copy(targetBinding=null)})
        val decoded=ConfigurationSyncCodec.decode(ConfigurationSyncCodec.encode(legacy))
        rejected(ConfigurationSyncProjectionReason.MISSING_BINDING){ConfigurationSyncNativeProjection.project(before,decoded)}
    }
    @Test fun privateUrlCannotRedirectCredentialsEvenWithTheCorrectPublicTargetProof()=runBlocking {
        val before=native();val state=before.wireState();val publicTarget=ConfigurationSyncBindings.index(state.rows).getValue(ConfigurationSyncKey(ConfigurationSyncKind.PROVIDER,"custom_one"))
        val forged=state.copy(rows=state.rows.map{if(it.key.kind==ConfigurationSyncKind.PROVIDER_PRIVATE)it.copy(value=JsonObject(it.value.jsonObject+
            ("baseUrl" to JsonPrimitive("https://wrong.example.test/v1?token=synthetic"))),targetBinding=publicTarget) else it})
        rejected(ConfigurationSyncProjectionReason.DIFFERENT_SERVICE){ConfigurationSyncNativeProjection.project(before,forged)}
    }
    @Test fun secretsOnlyPreserveOrdinarySettingsAndApplyOnlyToMatchingLocalService()=runBlocking {
        val before=native(setOf(ConfigurationSyncScope.SECRETS));val changed=native(p=provider().copy(modelId="REMOTE_MODEL"))
        val remote=changed.copy(settings=changed.settings.copy(secrets=mapOf("api_key_custom_one" to "REMOTE_ACTIVE")))
        val result=ConfigurationSyncNativeProjection.project(before,remote.wireState()).desired
        assertEquals(provider().modelId,readProvider(result).modelId);assertEquals("REMOTE_ACTIVE",result.settings.secrets["api_key_custom_one"])
    }
    @Test fun secretsOnlyCannotChangeUnselectedServiceMetadata()=runBlocking {
        val before=native(setOf(ConfigurationSyncScope.SECRETS));val remote=native(p=provider().copy(baseUrl="https://wrong.example.test/v1"))
        rejected(ConfigurationSyncProjectionReason.DIFFERENT_SERVICE){ConfigurationSyncNativeProjection.project(before,remote.wireState())}
    }
    @Test fun unknownCredentialTargetNeedsAnExplicitMatchingProfileInsteadOfSilentDropping()=runBlocking {
        val before=native();val state=before.wireState();val extra=ConfigurationSyncRow(ConfigurationSyncKey(ConfigurationSyncKind.SECRET,"api_key_absent"),JsonPrimitive("synthetic"),"a".repeat(64))
        rejected(ConfigurationSyncProjectionReason.MISSING_TARGET){ConfigurationSyncNativeProjection.project(before,state.copy(rows=state.rows+extra))}
    }
    @Test fun unselectedSecretRowsDoNotBecomeLocalApprovalEvenIfRemoteStateContainsThem()=runBlocking {
        val before=native(ordinary);val remote=before.copy(scopes=all,settings=before.settings.copy(secrets=mapOf("api_key_custom_one" to "REMOTE_ACTIVE"),proxySecrets=emptyMap()))
        val state=remote.wireState().let{it.copy(rows=it.rows.map{row->row.copy(targetBinding=null)})}
        val after=ConfigurationSyncNativeProjection.project(before,state).desired
        assertTrue(after.settings.secrets.isEmpty());assertEquals("INLINE_LOCAL",readProvider(after).apiKeysRaw)
    }
    @Test fun observedEmptySecretsClearManagedValuesWithoutMutatingTheirRetainedPreimage()=runBlocking {
        val before=native();val remote=native(p=provider().copy(apiKeysRaw="",customHeadersJson="{}")).copy(
            settings=withProvider(native(),provider().copy(apiKeysRaw="",customHeadersJson="{}")).settings.copy(secrets=emptyMap()),
            mcp=listOf(before.mcp.single().copy(headersJson="{}")),ssh=listOf(before.ssh.single().copy(password="")))
        val wire=remote.wireState();assertTrue(wire.rows.none{it.key.kind.scope==ConfigurationSyncScope.SECRETS})
        val after=ConfigurationSyncNativeProjection.project(before,wire).desired
        assertTrue(after.settings.secrets.isEmpty());assertEquals("",after.ssh.single().password);assertEquals("{}",after.mcp.single().headersJson)
        assertEquals("ACTIVE_LOCAL",before.settings.secrets["api_key_custom_one"]);assertEquals("LOCAL_SSH",before.ssh.single().password)
    }
    @Test fun newlyImportedConnectionsAreDisabledAndNeverBecomeTheLocalDefault()=runBlocking {
        val before=native().copy(mcp=emptyList(),ssh=emptyList());val remote=native()
        val after=ConfigurationSyncNativeProjection.project(before,remote.wireState()).desired
        assertFalse(after.mcp.single().enabled);assertFalse(after.ssh.single().enabled);assertFalse(after.ssh.single().isDefault)
    }
    @Test fun changedMcpCredentialsInvalidateCachedToolsWhileOrdinaryRenamePreservesThem()=runBlocking {
        val before=native();val renamed=before.copy(mcp=listOf(before.mcp.single().copy(name="Renamed")))
        assertEquals(before.mcp.single().cachedToolsJson,ConfigurationSyncNativeProjection.project(before,renamed.wireState()).desired.mcp.single().cachedToolsJson)
        val rotated=before.copy(mcp=listOf(before.mcp.single().copy(headersJson="{\"Authorization\":\"ROTATED\"}")))
        val after=ConfigurationSyncNativeProjection.project(before,rotated.wireState()).desired.mcp.single()
        assertEquals("[]",after.cachedToolsJson);assertNull(after.lastConnectedAt);assertNull(after.lastError)
    }
    @Test fun removingConnectionRetainsTheCompleteOriginalInTheBeforeImage()=runBlocking {
        val before=native();val state=before.copy(mcp=emptyList()).wireState();val after=ConfigurationSyncNativeProjection.project(before,state).desired
        assertTrue(after.mcp.isEmpty());assertEquals("[\"LOCAL_CACHE\"]",before.mcp.single().cachedToolsJson)
    }
    @Test fun providerDeletionCannotLeaveAnUnselectedActiveCustomProviderDangling()=runBlocking {
        val before=native(setOf(ConfigurationSyncScope.PROVIDERS));val remote=native().copy(settings=native().settings.copy(strings=native().settings.strings+("provider_configs_json" to "{}"),secrets=emptyMap()))
        rejected(ConfigurationSyncProjectionReason.MISSING_TARGET){ConfigurationSyncNativeProjection.project(before,remote.wireState())}
    }
    @Test fun fullUnicodeInstructionAndUnknownNumericPreferencesSurviveSelectiveProjection()=runBlocking {
        val text="Сохранить🙂世界".repeat(100000)+"FULL_INSTRUCTION_TAIL";val before=native(setOf(ConfigurationSyncScope.SETTINGS))
        val remote=native(agent=AgentSettings(globalSystemPrompt=text));val after=ConfigurationSyncNativeProjection.project(before,remote.wireState()).desired
        assertEquals(text,readAgent(after).globalSystemPrompt);assertEquals(before.settings.stringSets,after.settings.stringSets)
    }
    @Test fun nativeFingerprintDetectsAuthorityChangesAndNeverPrintsLocalValues() {
        val before=native();assertFalse(before.toString().contains("ACTIVE_LOCAL"));assertFalse(before.toString().contains("LOCAL_HOST_AUTH"))
        val changed=before.copy(settings=before.settings.copy(strings=before.settings.strings+("saf_tree_uri" to "content://different")))
        assertNotEquals(before.fingerprint(),changed.fingerprint())
        val reversed=before.copy(settings=before.settings.copy(strings=before.settings.strings.toList().reversed().toMap()))
        assertEquals(before.fingerprint(),reversed.fingerprint())
    }
}
