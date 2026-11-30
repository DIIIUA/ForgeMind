package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.model.*
import com.forgemind.app.data.prefs.ProviderProxyCredential
import com.forgemind.app.data.sync.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ConfigurationSyncStateTests {
    @get:Rule val temp=TemporaryFolder()
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val all=ConfigurationSyncScope.entries.toSet()
    private val workspace=UUID.randomUUID().toString()
    private fun rejected(action:()->Unit){try{action();fail("Expected rejection")}catch(_:Exception){}}
    private fun row(kind:ConfigurationSyncKind,id:String,value:JsonElement)=ConfigurationSyncRow(ConfigurationSyncKey(kind,id),value)
    private fun settings(value:String="dark")=ConfigurationSyncState(scopes=setOf(ConfigurationSyncScope.SETTINGS),
        rows=listOf(row(ConfigurationSyncKind.PREFERENCE,"dark_mode",JsonPrimitive(value))))
    private fun provider()=ProviderConfig("custom_probe",apiKeysRaw="INLINE_PROVIDER_MARKER",
        baseUrl="https://account:URL_PASSWORD_MARKER@example.test/v1?token=URL_QUERY_MARKER#URL_FRAGMENT_MARKER",
        customHeadersJson="{\"Authorization\":\"HEADER_MARKER\"}",extraBodyJson="{\"opaque\":\"BODY_MARKER\"}",
        proxy=ProviderProxyConfig(ProviderProxyMode.HTTP,"proxy.example.test",8080,true,"proxyuser","PROXY_MARKER"))
    private fun ordinary():PortableSettings=PortableSettings(strings=mapOf(
        "provider_configs_json" to json.encodeToString(mapOf("custom_probe" to provider())),
        "voice_settings_json" to json.encodeToString(VoiceSettings(sttApiKey="VOICE_MARKER",xttsBearerToken="VOICE_BEARER_MARKER")),
        "search_settings_json" to json.encodeToString(SearchSettings(tavilyApiKey="SEARCH_MARKER")),
        "agent_settings_json" to json.encodeToString(AgentSettings(autoApproveAll=true,allowedTools=listOf("screen_act"),globalSystemPrompt="USER_INSTRUCTION_TAIL")),
        "saf_tree_uri" to "content://LOCAL_URI_MARKER", "active_session_id" to "LOCAL_CHAT_MARKER",
        "mcp_host_settings_json" to json.encodeToString(McpHostSettings(enabled=true,authToken="HOST_TOKEN_MARKER")),
        "local_ai_settings_json" to "{\"local\":\"DEVICE_PATH_MARKER\"}","future_setting" to "UNKNOWN_SETTING_MARKER"))
    private fun connections()=listOf(McpServerEntity("mcp","Remote",endpoint="https://example.test/mcp?token=MCP_QUERY_MARKER",
        headersJson="{\"Authorization\":\"MCP_HEADER_MARKER\"}",cachedToolsJson="CACHE_MARKER",lastError="ERROR_MARKER"),
        McpServerEntity("stdio","Stdio",transport="SSH_STDIO",endpoint="TOKEN=STDIO_MARKER npx server --stdio")) to
        listOf(SshProfileEntity("ssh","Server",password="SSH_PASSWORD_MARKER",privateKeyPem="SSH_PRIVATE_MARKER",keyPassphrase="SSH_PASSPHRASE_MARKER",
            cfAccessClientId="SSH_CF_ID_MARKER",cfAccessClientSecret="SSH_CF_SECRET_MARKER",enabled=true,isDefault=true))

    @Test fun ordinaryCaptureNeverInvokesSecretSupplierAndContainsNoKnownCredentialsOrLocalAuthority()=runBlocking {
        val state=ConfigurationSyncCapture.capture(all-ConfigurationSyncScope.SECRETS,{ordinary()},{connections()},
            {_,_->error("Vault must not be read")},{"ru"})
        val encoded=ConfigurationSyncCodec.encode(state).toString(Charsets.UTF_8)
        for(marker in listOf("INLINE_PROVIDER","URL_PASSWORD","URL_QUERY","URL_FRAGMENT","HEADER_MARKER","BODY_MARKER",
            "PROXY_MARKER","VOICE_MARKER","VOICE_BEARER","SEARCH_MARKER","LOCAL_URI","LOCAL_CHAT","HOST_TOKEN",
            "DEVICE_PATH","UNKNOWN_SETTING","MCP_QUERY","MCP_HEADER","CACHE_MARKER","ERROR_MARKER","STDIO_MARKER",
            "SSH_PASSWORD","SSH_PRIVATE","SSH_PASSPHRASE","SSH_CF_ID","SSH_CF_SECRET","autoApproveAll","allowedTools"))assertFalse(marker,encoded.contains(marker))
        assertTrue(encoded.contains("USER_INSTRUCTION_TAIL"));assertFalse(state.scopes.contains(ConfigurationSyncScope.SECRETS))
        assertFalse(encoded.contains("\"enabled\""));assertFalse(encoded.contains("\"isDefault\""))
    }
    @Test fun explicitSecretsCapturePreservesOpaqueHeadersBodiesUrlsAndProtectedEmptyOverride()=runBlocking {
        var calls=0
        val state=ConfigurationSyncCapture.capture(all,{ordinary()},{connections()},{providers,ssh->
            calls++;assertEquals(setOf("custom_probe"),providers);assertEquals(setOf("ssh"),ssh)
            PortableSettings(secrets=mapOf("api_key_custom_probe" to "", "voice_stt_key" to "PROTECTED_VOICE_MARKER"),
                proxySecrets=mapOf("custom_probe" to ProviderProxyCredential("protected-user","PROTECTED_PROXY_MARKER")))},{"ru"})
        val rows=state.rows.associate{it.key to it.value}
        assertEquals(JsonPrimitive(""),rows[ConfigurationSyncKey(ConfigurationSyncKind.SECRET,"api_key_custom_probe")])
        assertEquals(JsonPrimitive("PROTECTED_VOICE_MARKER"),rows[ConfigurationSyncKey(ConfigurationSyncKind.SECRET,"voice_stt_key")])
        val privateValues=rows.getValue(ConfigurationSyncKey(ConfigurationSyncKind.PROVIDER_PRIVATE,"custom_probe")).jsonObject
        assertEquals(provider().baseUrl,privateValues.getValue("baseUrl").jsonPrimitive.content)
        assertEquals(provider().customHeadersJson,privateValues.getValue("customHeadersJson").jsonPrimitive.content)
        assertEquals(provider().extraBodyJson,privateValues.getValue("extraBodyJson").jsonPrimitive.content)
        assertEquals(1,calls);val bytes=ConfigurationSyncCodec.encode(state)
        try{assertEquals(state.index(),ConfigurationSyncCodec.decode(bytes).index())}finally{bytes.fill(0)}
    }
    @Test fun settingsOnlyCaptureDoesNotReadConnectionsSecretsOrUnknownDeviceSettings()=runBlocking {
        val state=ConfigurationSyncCapture.capture(setOf(ConfigurationSyncScope.SETTINGS),{ordinary()},
            {error("Connections not requested")},{_,_->error("Secrets not requested")},{"ru"})
        assertTrue(state.rows.all{it.key.kind==ConfigurationSyncKind.PREFERENCE})
        assertTrue(state.rows.any{it.key.id=="language"})
    }
    @Test fun connectionOnlyCaptureDoesNotReadSettingsLanguageOrVault()=runBlocking {
        val state=ConfigurationSyncCapture.capture(setOf(ConfigurationSyncScope.CONNECTIONS),{error("No settings")},
            {connections()},{_,_->error("No vault")},{error("No language")})
        assertEquals(3,state.rows.size);assertTrue(state.rows.all{it.key.kind in setOf(ConfigurationSyncKind.MCP,ConfigurationSyncKind.SSH)})
    }
    @Test fun secretsOnlyCaptureDoesNotPretendToObserveOrdinaryScopes()=runBlocking {
        val state=ConfigurationSyncCapture.capture(setOf(ConfigurationSyncScope.SECRETS),{ordinary()},{connections()},
            {_,_->PortableSettings()},{error("No language")})
        assertTrue(state.rows.isNotEmpty());assertTrue(state.rows.all{it.key.kind.scope==ConfigurationSyncScope.SECRETS})
    }
    @Test fun secretSupplierCannotSmuggleLicenseHostTokenUnrelatedProviderOrOrdinaryValues()=runBlocking {
        for(value in listOf(PortableSettings(secrets=mapOf("license_token_sf1" to "synthetic")),
            PortableSettings(secrets=mapOf("mcp_host_token" to "synthetic")),PortableSettings(secrets=mapOf("api_key_unknown" to "synthetic")),
            PortableSettings(strings=mapOf("dark_mode" to "dark")))) {
            try{ConfigurationSyncCapture.capture(all,{ordinary()},{connections()},{_,_->value},{"ru"});fail()}catch(_:IllegalArgumentException){}
        }
    }
    @Test fun hydratedOrdinaryBackupAndUnknownFieldsFailBeforeSecretReads()=runBlocking {
        for(value in listOf(ordinary().copy(secrets=mapOf("api_key_custom_probe" to "synthetic")),
            ordinary().copy(strings=ordinary().strings+("agent_settings_json" to "{\"futureAuthorization\":true}")))) {
            try{ConfigurationSyncCapture.capture(all,{value},{connections()},{_,_->error("Must fail before vault")},{"ru"});fail()}catch(_:IllegalArgumentException){}
        }
    }
    @Test fun maliciousWireCannotCarryApprovalsSecretsInOrdinaryRowsOrHostTokenInSecretScope() {
        val bad=listOf(row(ConfigurationSyncKind.PREFERENCE,"saf_tree_uri",JsonPrimitive("content://test")),
            row(ConfigurationSyncKind.PREFERENCE,"agent_settings_json",buildJsonObject{put("autoApproveAll",true)}),
            row(ConfigurationSyncKind.PREFERENCE,"voice_settings_json",buildJsonObject{put("sttApiKey","synthetic")}),
            row(ConfigurationSyncKind.PROVIDER,"custom_probe",json.encodeToJsonElement(provider())),
            row(ConfigurationSyncKind.SECRET,"mcp_host_token",JsonPrimitive("synthetic")))
        bad.forEach{r->rejected{ConfigurationSyncState(scopes=all,rows=listOf(r)).validate()}}
    }
    @Test fun duplicateRowsWrongScopeInvalidKeyAndFutureWireVersionsAreRejected() {
        val valid=settings();rejected{valid.copy(rows=valid.rows+valid.rows).validate()}
        rejected{valid.copy(scopes=setOf(ConfigurationSyncScope.SECRETS)).validate()}
        rejected{valid.copy(version=2).validate()};rejected{valid.copy(scopes=emptySet()).validate()}
        rejected{valid.copy(rows=listOf(valid.rows.single().copy(key=ConfigurationSyncKey(ConfigurationSyncKind.PREFERENCE,"dark_mode\n")))).validate()}
        val bytes=ConfigurationSyncCodec.encode(valid).toString(Charsets.UTF_8)
        for(text in listOf(bytes.replace("PREFERENCE","FUTURE_KIND"),bytes.dropLast(1)+",\"future\":1}",bytes+"{}"))rejected{ConfigurationSyncCodec.decode(text.toByteArray())}
        rejected{ConfigurationSyncCodec.decode(byteArrayOf(0xc3.toByte(),0x28))}
    }
    @Test fun wireValidationDistinguishesBooleanFromStringAndRejectsUriCredentials() {
        rejected{ConfigurationSyncState(scopes=all,rows=listOf(row(ConfigurationSyncKind.PREFERENCE,"connection_strip_expanded",JsonPrimitive("true")))).validate()}
        rejected{ConfigurationSyncState(scopes=all,rows=listOf(row(ConfigurationSyncKind.MCP,"mcp",json.encodeToJsonElement(
            ConfigurationSyncMcp("mcp","Bad","STREAMABLE_HTTP","https://host/mcp?token=synthetic",""))))).validate()}
    }
    @Test fun canonicalObjectOrderingDoesNotCauseFalseConflictsAndFullUnicodeIsNotTruncated() {
        val prompt="Привет🙂世界".repeat(100000)+"FULL_INSTRUCTION_END"
        val a=ConfigurationSyncState(scopes=setOf(ConfigurationSyncScope.SETTINGS),rows=listOf(row(ConfigurationSyncKind.PREFERENCE,
            "agent_settings_json",buildJsonObject{put("globalSystemPrompt",prompt);put("maxTurns",42)})))
        val b=a.copy(rows=listOf(a.rows.single().copy(value=buildJsonObject{put("maxTurns",42);put("globalSystemPrompt",prompt)})))
        assertArrayEquals(ConfigurationSyncCodec.encode(a),ConfigurationSyncCodec.encode(b))
        val copy=ConfigurationSyncCodec.decode(ConfigurationSyncCodec.encode(a))
        assertEquals(prompt,copy.rows.single().value.jsonObject.getValue("globalSystemPrompt").jsonPrimitive.content)
        assertFalse(a.toString().contains(prompt.take(20)));assertFalse(a.rows.single().toString().contains(prompt.take(20)))
    }
    @Test fun historyV1WireStaysUnchangedAndRemainsReadableByConfigurationCapableReader() {
        val file=File(temp.root,"v1.zip")
        HistorySyncSnapshot.capture(workspace,temp.root){it.session(ChatSessionEntity("s","Title"))}.use{snapshot->
            snapshot.write(file);ZipFile(file).use{zip->val text=zip.getInputStream(zip.getEntry("manifest.json")).reader().readText()
                assertFalse(text.contains("configuration"));assertTrue(text.contains("\"version\":1"))}
            HistorySyncSnapshot.readWithConfiguration(file,temp.root,workspace,all).use{copy->
                assertNull(copy.configuration);assertEquals(snapshot.fingerprint(),copy.fingerprint())}
        }
    }
    @Test fun v2SnapshotRetainsExactHistoryConfigurationAndBlobButHistoryOnlyClientRefusesIt() {
        val config=settings();val blob=temp.newFile().also{it.writeText("BLOB_END")};val hash=HistorySyncHashes.file(blob)
        val file=File(temp.root,"v2.zip");val message=ChatMessageEntity("m","s",0,"ASSISTANT","CONTENT_END","THINK_END",createdAt=1)
        HistorySyncSnapshot.captureWithConfiguration(workspace,temp.root,mapOf(hash to blob),config){
            it.session(ChatSessionEntity("s","Title"));it.message(message)}.use{snapshot->
            snapshot.write(file);val original=file.readBytes()
            rejected{HistorySyncSnapshot.read(file,temp.root,workspace).close()}
            HistorySyncSnapshot.readWithConfiguration(file,temp.root,workspace,all).use{copy->
                assertEquals(snapshot.fingerprint(),copy.fingerprint());assertEquals(config.index(),copy.configuration!!.index())
                assertEquals(message,copy.get(ArchiveKind.Messages,"m"));assertEquals("BLOB_END",copy.blobs.getValue(hash).readText())}
            assertArrayEquals(original,file.readBytes())
        }
    }
    @Test fun unsupportedScopesAndV2WithoutPayloadCannotBecomeAnEmptyConfiguration() {
        val file=File(temp.root,"v2.zip")
        HistorySyncSnapshot.captureWithConfiguration(workspace,temp.root,configuration=settings()){}.use{it.write(file)}
        rejected{HistorySyncSnapshot.readWithConfiguration(file,temp.root,workspace,setOf(ConfigurationSyncScope.SECRETS)).close()}
        val malformed=File(temp.root,"no-config.zip")
        ZipOutputStream(malformed.outputStream()).use{zip->val writer=ArchiveZipCodec.Writer(zip)
            writer.entry("manifest.json"){it.write("{\"version\":2,\"workspace\":\"$workspace\",\"records\":0,\"configurationScopes\":[\"SETTINGS\"]}".toByteArray())}
            writer.entry("records.bin"){it.write("FMSROWS1".toByteArray());it.write(255)};writer.finish()}
        rejected{HistorySyncSnapshot.readWithConfiguration(malformed,temp.root,workspace,all).close()}
    }
    @Test fun historyOnlyMergeCannotSilentlyEraseConfigurationEvenWhenHistoryRowsMatch() {
        HistorySyncSnapshot.captureWithConfiguration(workspace,temp.root,configuration=settings()){}.use{a->
            HistorySyncSnapshot.capture(workspace,temp.root){}.use{b->
                val plan=HistorySyncMerge.plan(emptyMap(),a.index(),b.index())
                rejected{HistorySyncSnapshot.merge(temp.root,a,b,plan).close()}
                assertNotEquals(a.fingerprint(),b.fingerprint())
            }
        }
    }
    @Test fun realEnvelopeEncryptsConfigurationAndAuthenticatedReadbackPreservesIt() {
        val config=ConfigurationSyncState(scopes=setOf(ConfigurationSyncScope.SECRETS),rows=listOf(
            row(ConfigurationSyncKind.SECRET,"api_key_probe",JsonPrimitive("SYNTHETIC_SECRET_PAYLOAD_END"))))
        val file=File(temp.root,"plain.zip");HistorySyncSnapshot.captureWithConfiguration(workspace,temp.root,configuration=config){}.use{it.write(file)}
        HistorySyncKey.fromPassword(workspace,"synthetic-owner-password".toCharArray()).use{key->
            val cipher=java.io.ByteArrayOutputStream();file.inputStream().use{HistorySyncCipher.encrypt(it,cipher,key,"test/configuration")}
            assertFalse(cipher.toByteArray().toString(Charsets.ISO_8859_1).contains("SYNTHETIC_SECRET_PAYLOAD_END"))
            val copy=File(temp.root,"decrypted.zip");copy.outputStream().use{HistorySyncCipher.decrypt(cipher.toByteArray().inputStream(),it,key,"test/configuration")}
            HistorySyncSnapshot.readWithConfiguration(copy,temp.root,workspace,all).use{assertEquals(config.index(),it.configuration!!.index())}
        }
    }
}
