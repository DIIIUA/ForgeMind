package com.forgemind.app

import com.forgemind.app.data.archive.PortableSettings
import com.forgemind.app.data.model.*
import com.forgemind.app.data.sync.*
import com.forgemind.app.quickcontrols.QuickControlActions
import com.forgemind.app.voice.*
import com.forgemind.app.voice.realtime.VoiceCatalogSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class SpeechConnectionsTests {
    @Test fun malformedStoredVoiceSettingsFailInsteadOfReplacingConnectionsWithEmptyDefaults() {
        val format=Json {ignoreUnknownKeys=true}
        assertEquals(VoiceSettings(),VoicePreferences.decodeStored(null,format))
        for(raw in listOf("{broken","{\"ttsProvider\":\"unknown-engine\"}")) {
            assertThrows(kotlinx.serialization.SerializationException::class.java) {VoicePreferences.decodeStored(raw,format)}
        }
    }
    @Test fun staleGlobalPreferencesCannotRestoreOldServerOrKeyAfterConnectionSwitch() {
        val before=VoiceSettings(activeTtsConnectionId="a",openAiTtsKey="old-key",openAiTtsUrl="https://a.example/v1")
        val live=before.copy(activeTtsConnectionId="b",openAiTtsKey="new-key",openAiTtsUrl="https://b.example/v1",edgeTtsVoice="new-voice")
        val merged=VoicePreferences.patch(before,before.copy(ttsSpeed=1.4f),live)
        assertEquals("b",merged.activeTtsConnectionId);assertEquals("new-key",merged.openAiTtsKey)
        assertEquals(live.openAiTtsUrl,merged.openAiTtsUrl);assertEquals("new-voice",merged.edgeTtsVoice)
        assertEquals(1.4f,merged.ttsSpeed)
    }
    @Test fun quickFieldsMatchTheActualSpeechRoleAndProtocolWithoutCredentialControls() {
        val tts=tts()
        assertEquals(listOf("model","voice","language"),com.forgemind.app.quickcontrols.SpeechQuickField.available(tts).map {it.field})
        assertEquals(listOf("voice","language"),com.forgemind.app.quickcontrols.SpeechQuickField.available(tts.copy(ttsProvider=TtsProviderType.XTTS_V2)).map {it.field})
        assertEquals(listOf("voice","language"),com.forgemind.app.quickcontrols.SpeechQuickField.available(tts.copy(http=SpeechHttpOptions(protocol=SpeechHttpProtocol.AZURE))).map {it.field})
        assertEquals(listOf("language"),com.forgemind.app.quickcontrols.SpeechQuickField.available(tts.copy(kind=SpeechConnectionKind.STT,http=SpeechHttpOptions(protocol=SpeechHttpProtocol.AZURE))).map {it.field})
        assertEquals(listOf("model","voice"),com.forgemind.app.quickcontrols.SpeechQuickField.available(tts.copy(kind=SpeechConnectionKind.REALTIME)).map {it.field})
    }
    @Test fun savedLegacyButtonsNowAddressTheSameMigratedConnection() {
        val old=QuickControlBinding("setting:voice:realtimeGemini.voice")
        val mapped=com.forgemind.app.quickcontrols.SpeechQuickField.legacyBinding(old)!!
        assertEquals("speech-field:legacy-realtime-gemini:voice",mapped.id)
        assertEquals("speech-field:legacy-http-tts:model",com.forgemind.app.quickcontrols.SpeechQuickField.legacyBinding(QuickControlBinding("setting:voice:openAiTtsModel"))!!.id)
        assertNull(com.forgemind.app.quickcontrols.SpeechQuickField.legacyBinding(QuickControlBinding("setting:voice:ttsSpeed")))
    }
    @Test fun legacyButtonMigrationPreservesTheEntireLayoutAndIsIdempotent() {
        val trigger=EdgeTriggerConfig(title="My voice",widthDp=58,heightDp=42,quickControl=QuickControlBinding("setting:voice:xttsExternalVoice"))
        val old=EdgeWorkspaceConfig(triggers=listOf(trigger))
        val next=com.forgemind.app.quickcontrols.SpeechQuickField.migrateConfig(old)
        assertEquals(trigger.copy(quickControl=QuickControlBinding("speech-field:legacy-xtts-external:voice")),next.triggers.single())
        assertEquals(next,com.forgemind.app.quickcontrols.SpeechQuickField.migrateConfig(next))
    }
    @Test fun oldButtonCannotRedirectToAnotherNewServerAfterLegacyRecordWasDeleted() {
        val binding=com.forgemind.app.quickcontrols.SpeechQuickField.legacyBinding(QuickControlBinding("setting:voice:realtimeGemini.model"))!!
        val field=com.forgemind.app.quickcontrols.SpeechQuickField.parse(binding.id)!!
        assertEquals("legacy-realtime-gemini",field.connectionId)
        assertNotEquals("new-gemini-server",field.connectionId)
    }
    @Test fun nativeOpenAiVoiceListUsesDocumentedModelSpecificSets()=runBlocking {
        val e=SpeechHttpEndpoint(SpeechEndpointRole.TTS,"https://api.openai.com/v1/audio/speech","gpt-4o-mini-tts","nova","en","",SpeechHttpOptions())
        val modern=SpeechHttpCatalog().load(e,true)
        assertEquals(VoiceCatalogSource.BUILTIN,modern.source);assertEquals(13,modern.options.size)
        assertTrue(modern.options.any {it.id=="cedar"})
        val legacy=SpeechHttpCatalog().load(e.copy(model="tts-1-hd"),true)
        assertEquals(9,legacy.options.size);assertFalse(legacy.options.any {it.id=="cedar"})
    }
    @Test fun nativeOpenAiSpeechCatalogDoesNotOfferChatOrRealtimeModelsToSpeechEndpoint() {
        val e=SpeechHttpEndpoint(SpeechEndpointRole.TTS,"https://api.openai.com/v1/audio/speech","","","en","",SpeechHttpOptions())
        val body=buildJsonObject {put("data",buildJsonArray {listOf("gpt-5","gpt-realtime-2.1-mini","gpt-4o-mini-tts","tts-1","whisper-1","gpt-4o-transcribe").forEach {id->add(buildJsonObject {put("id",id)})}})}
        assertEquals(listOf("gpt-4o-mini-tts","tts-1"),SpeechHttpCatalog.parseEndpoint(body,e,false).map {it.id})
        assertEquals(listOf("whisper-1","gpt-4o-transcribe"),SpeechHttpCatalog.parseEndpoint(body,e.copy(role=SpeechEndpointRole.STT),false).map {it.id})
        assertEquals(6,SpeechHttpCatalog.parseEndpoint(body,e.copy(url="https://custom.example/v1/audio/speech"),false).size)
    }
    @Test fun proxyUsingExplicitOpenAiTemplateKeepsNativeCatalogAndInvalidatesVoicesForModelChange() {
        val draft=SpeechEndpointTemplate.OPENAI.applyTo(VoiceSettings(),SpeechEndpointRole.TTS).copy(openAiTtsUrl="https://proxy.example/v1/audio/speech")
        val e=SpeechHttpRequest.endpoint(draft,SpeechEndpointRole.TTS)
        assertTrue(SpeechHttpCatalog.isNativeOpenAi(e));assertNotEquals(SpeechHttpCatalog.target(e),SpeechHttpCatalog.target(e.copy(model="tts-1")))
    }
    private val json=Json { encodeDefaults=true }
    private fun tts(id:String="tts",url:String="https://speech.example/v1/audio/speech") =
        SpeechConnection(id,"My voice",SpeechConnectionKind.TTS,url=url,model="chosen",voice="custom")
    private fun fixture(name:String)=javaClass.getResourceAsStream("/speech/$name")!!.use { Json.parseToJsonElement(it.reader().readText()) }
    private fun body(request:okhttp3.Request)=Buffer().also { request.body!!.writeTo(it) }.readUtf8()
    @Test fun newInstallHasNoEmptyConnectionRecords() {
        val (settings,keys)=SpeechConnections.migrate(VoiceSettings(),emptyMap())
        assertTrue(settings.speechConnections.isEmpty());assertTrue(keys.isEmpty())
        assertEquals(TtsProviderType.MICROSOFT_EDGE,settings.ttsProvider)
    }
    @Test fun inactiveGroqLocalAndExternalXttsSurviveWithoutReenteringCredentials() {
        val old=VoiceSettings(ttsProvider=TtsProviderType.MICROSOFT_EDGE,openAiTtsUrl="https://api.groq.com/openai/v1/audio/speech",
            openAiTtsModel="saved-model",openAiTtsVoice="saved-voice",openAiTtsKey="groq-marker",
            xttsBaseUrl="http://192.168.1.9:8020",xttsBearerToken="local-marker",xttsVoice="saved-local",
            xttsExternalUrl="https://xtts.example",xttsExternalBearerToken="external-marker",xttsExternalVoice="saved-external",
            xttsCfClientId="cf-id",xttsCfClientSecret="cf-marker")
        val (next,keys)=SpeechConnections.migrate(old,emptyMap())
        assertEquals(setOf("legacy-http-tts","legacy-xtts-local","legacy-xtts-external"),next.speechConnections.map {it.id}.toSet())
        assertEquals("Groq",next.speechConnections.first {it.id=="legacy-http-tts"}.name)
        assertEquals("",next.activeTtsConnectionId);assertEquals(old.openAiTtsKey,next.openAiTtsKey)
        for((id,marker) in mapOf("legacy-http-tts" to "groq-marker","legacy-xtts-local" to "local-marker","legacy-xtts-external" to "external-marker")) {
            val selected=SpeechConnections.apply(next,next.speechConnections.single {it.id==id},keys.getValue(id))
            assertEquals(marker,SpeechConnections.credentials(selected,SpeechConnectionKind.TTS).key)
        }
        assertEquals("cf-marker",keys.getValue("legacy-xtts-external").cfSecret)
    }
    @Test fun migrationIsIdempotentAndDeletedRecordsDoNotReturnFromLegacySlots() {
        val first=SpeechConnections.migrate(VoiceSettings(openAiTtsKey="marker"),emptyMap()).first
        val second=SpeechConnections.migrate(first,emptyMap())
        assertEquals(first,second.first);assertTrue(second.second.isEmpty())
        val deleted=first.copy(speechConnections=emptyList(),activeTtsConnectionId="")
        assertEquals(deleted,SpeechConnections.migrate(deleted,emptyMap()).first)
    }
    @Test fun realtimeMigrationPreservesOwnAndLinkedConnectionsSeparately() {
        val base=VoiceSettings(handsFreeBackend=HandsFreeBackend.REALTIME,realtimeProvider=RealtimeVoiceProvider.GEMINI)
        val old=base.copy(realtimeGemini=base.realtimeGemini.copy(credentialSource=RealtimeCredentialSource.INDEPENDENT),
            realtimeCustom=base.realtimeCustom.copy(endpoint="wss://voice.example/live",model="my-live-model",connectionId="saved-cloud",credentialSource=RealtimeCredentialSource.LINKED_PROVIDER))
        val (next,keys)=SpeechConnections.migrate(old,mapOf(RealtimeVoiceProvider.GEMINI to "gemini-marker"))
        assertEquals("legacy-realtime-gemini",next.activeRealtimeConnectionId)
        assertEquals("gemini-marker",keys.getValue(next.activeRealtimeConnectionId).key)
        val custom=next.speechConnections.single {it.realtimeProvider==RealtimeVoiceProvider.CUSTOM}
        assertEquals("saved-cloud",custom.realtime!!.connectionId)
        assertEquals(RealtimeCredentialSource.LINKED_PROVIDER,custom.realtime.credentialSource)
    }
    @Test fun selectingOneRoleCannotOverwriteAnotherRolesSettingsOrCredentials() {
        val current=VoiceSettings(sttApiKey="stt-marker",realtimeProvider=RealtimeVoiceProvider.GEMINI)
        val next=SpeechConnections.apply(current,tts(),SpeechConnectionCredentials("tts-marker"))
        assertEquals("stt-marker",next.sttApiKey);assertEquals(current.realtimeGemini,next.realtimeGemini)
        assertEquals("tts-marker",next.openAiTtsKey);assertEquals("tts",next.activeTtsConnectionId)
    }
    @Test fun twoSavedServersKeepDistinctAddressesAndKeysAcrossSwitchAndRestart() {
        val a=tts("a");val b=tts("b","https://other.example/v1/audio/speech")
        val keys=mapOf("a" to SpeechConnectionCredentials("a-marker"),"b" to SpeechConnectionCredentials("b-marker"))
        val settings=VoiceSettings(speechConnections=listOf(a,b),speechConnectionsVersion=1)
        val selected=SpeechConnections.apply(SpeechConnections.apply(settings,a,keys.getValue("a")),b,keys.getValue("b"))
        val metadata=json.decodeFromString<VoiceSettings>(json.encodeToString(selected.copy(openAiTtsKey="")))
        val protected=json.decodeFromString<Map<String,SpeechConnectionCredentials>>(json.encodeToString(keys))
        val restarted=SpeechConnections.hydrate(metadata,protected)
        assertEquals(b.url,restarted.openAiTtsUrl);assertEquals("b-marker",restarted.openAiTtsKey)
        assertEquals("a-marker",SpeechConnections.apply(restarted,a,protected.getValue("a")).openAiTtsKey)
    }
    @Test fun metadataOnlyRestoreNeverBorrowsThePreviousServersKey() {
        val record=tts("new-server")
        val previous=VoiceSettings(speechConnections=listOf(record),activeTtsConnectionId=record.id,
            ttsProvider=record.ttsProvider,openAiTtsKey="other-server-marker")
        assertEquals("",SpeechConnections.hydrate(previous,emptyMap()).openAiTtsKey)
    }
    @Test fun publicConnectionMetadataAndEdgeBindingsContainNoCredentialValues() {
        val keys=SpeechConnectionCredentials("secret-marker","cf-id","cf-secret")
        val public=SpeechConnections.capture("my-server","My server",SpeechConnectionKind.TTS,
            SpeechConnections.apply(VoiceSettings(),tts(),keys))
        val encoded=json.encodeToString(public)
        assertFalse(encoded.contains("secret-marker"));assertFalse(encoded.contains("cf-secret"))
        assertFalse(keys.toString().contains("secret-marker"))
        assertTrue(QuickControlActions.isKnown("speech:my-server"))
        assertNull(QuickControlActions.speechConnectionId("speech:"))
        assertNull(QuickControlActions.speechConnectionId("speech:../other"))
    }
    @Test fun pinnedFieldChangesOnlyTheAddressedRecordFieldWithoutChangingItsServiceIdentity() {
        val field=com.forgemind.app.quickcontrols.SpeechQuickField.parse("speech-field:my-server:voice")!!
        assertEquals("my-server",field.connectionId);assertEquals("voice",field.field)
        val before=tts("my-server");val after=field.patch(before,"new-voice")
        assertEquals(before.copy(voice="new-voice"),after);assertEquals("new-voice",field.read(after))
        assertTrue(QuickControlActions.isKnown(field.id))
        assertNull(com.forgemind.app.quickcontrols.SpeechQuickField.parse("speech-field:my-server:key"))
    }
    @Test fun oldOpenEditorPreservesNewKeyAndIndependentlyChangedVoice() {
        val before=tts();val oldKey=SpeechConnectionCredentials("old-key")
        val result=SpeechConnections.mergeEdit(before,before.copy(model="edited-model"),before.copy(voice="new-live-voice"),
            oldKey,oldKey,SpeechConnectionCredentials("new-live-key"))
        assertEquals("edited-model",result.first.model);assertEquals("new-live-voice",result.first.voice)
        assertEquals("new-live-key",result.second.key)
    }
    @Test fun competingKeysOrAddressesAreRejectedInsteadOfSilentlyOverwritingEachOther() {
        val before=tts();val old=SpeechConnectionCredentials("old-key")
        assertThrows(IllegalStateException::class.java) {SpeechConnections.mergeEdit(before,before,before,
            old,SpeechConnectionCredentials("edited-key"),SpeechConnectionCredentials("new-live-key"))}
        assertThrows(IllegalStateException::class.java) {SpeechConnections.mergeEdit(before,
            before.copy(url="https://edited.example/v1/audio/speech"),before.copy(url="https://live.example/v1/audio/speech"),old,old,old)}
    }
    @Test fun oldEditorCannotResurrectDeletedRecordOrChangeItsIdentity() {
        val before=tts();val key=SpeechConnectionCredentials()
        assertThrows(IllegalArgumentException::class.java) {SpeechConnections.mergeEdit(before,before,null,key,key,key)}
        assertThrows(IllegalArgumentException::class.java) {SpeechConnections.mergeEdit(before,before.copy(id="different"),before,key,key,key)}
    }
    @Test fun selectedStateTracksBuiltinFallbackAndDeletedConnection() {
        val entry=tts();val active=SpeechConnections.apply(VoiceSettings(),entry,SpeechConnectionCredentials())
        assertTrue(SpeechConnections.isSelected(active,entry))
        assertFalse(SpeechConnections.isSelected(active.copy(ttsProvider=TtsProviderType.MICROSOFT_EDGE,activeTtsConnectionId=""),entry))
        val rt=SpeechConnections.capture("live","My live",SpeechConnectionKind.REALTIME,VoiceSettings())
        val selected=SpeechConnections.apply(active,rt,SpeechConnectionCredentials())
        assertTrue(SpeechConnections.isSelected(selected,rt))
        assertFalse(SpeechConnections.isSelected(selected.copy(handsFreeBackend=HandsFreeBackend.STANDARD),rt))
    }
    @Test fun independentRealtimeUsesSavedConnectionIdentityInsteadOfSharedTemplateSlot() {
        val base=VoiceSettings().let {it.withRealtimeProfile(it.realtimeProfile().copy(credentialSource=RealtimeCredentialSource.INDEPENDENT))}
        val record=SpeechConnections.capture("one","One",SpeechConnectionKind.REALTIME,base)
        val next=SpeechConnections.apply(base,record,SpeechConnectionCredentials("own-marker"))
        val config=resolveRealtimeConnection(next,emptyMap(),"own-marker")!!
        assertEquals("speech_one",config.providerId);assertEquals("own-marker",config.apiKeysRaw)
    }
    @Test fun templatesCreateIndependentDraftsIncludingLocalAndCustom() {
        val existing=VoiceSettings(speechConnections=listOf(tts()),openAiTtsKey="existing-marker")
        assertEquals(TtsProviderType.XTTS_V2,SpeechEndpointTemplate.XTTS_LOCAL.applyTo(existing,SpeechEndpointRole.TTS).ttsProvider)
        assertEquals(TtsProviderType.XTTS_EXTERNAL,SpeechEndpointTemplate.XTTS.applyTo(existing,SpeechEndpointRole.TTS).ttsProvider)
        assertEquals("",SpeechEndpointTemplate.JSON.applyTo(existing,SpeechEndpointRole.TTS).openAiTtsKey)
        assertEquals("existing-marker",existing.openAiTtsKey);assertEquals(1,existing.speechConnections.size)
    }
    @Test fun publicSyncDoesNotReadOrExposeSavedSpeechKeysAndExplicitOptInRoundtripsThem()=runBlocking {
        val record=tts();val voice=VoiceSettings(speechConnections=listOf(record),speechConnectionsVersion=1)
        val ordinary=PortableSettings(strings=mapOf("voice_settings_json" to json.encodeToString(voice)))
        val secret=json.encodeToString(mapOf(record.id to SpeechConnectionCredentials("speech-marker")))
        val scopes=setOf(ConfigurationSyncScope.SETTINGS)
        val public=ConfigurationSyncCapture.capture(scopes,{ordinary},{emptyList<com.forgemind.app.data.db.McpServerEntity>() to emptyList()},
            {_,_->error("Vault should not be read")},{"ru"})
        assertFalse(ConfigurationSyncCodec.encode(public).toString(Charsets.UTF_8).contains("speech-marker"))
        val full=ConfigurationSyncCapture.capture(scopes+ConfigurationSyncScope.SECRETS,{ordinary},
            {emptyList<com.forgemind.app.data.db.McpServerEntity>() to emptyList()},
            {_,_->PortableSettings(secrets=mapOf(SpeechConnections.SECRET_SLOT to secret))},{"ru"})
        val encoded=ConfigurationSyncCodec.encode(full)
        val decoded=ConfigurationSyncCodec.decode(encoded)
        assertEquals(secret,decoded.rows.single {it.key.id==SpeechConnections.SECRET_SLOT}.value.jsonPrimitive.content)
        assertNotNull(decoded.rows.single {it.key.id==SpeechConnections.SECRET_SLOT}.targetBinding)
    }
    @Test fun renamingAndChoosingVoiceDoNotChangeCredentialServiceBinding() {
        fun target(record:SpeechConnection)=ConfigurationSyncBindings.index(listOf(ConfigurationSyncRow(
            ConfigurationSyncKey(ConfigurationSyncKind.PREFERENCE,"voice_settings_json"),
            json.encodeToJsonElement(VoiceSettings(speechConnections=listOf(record),speechConnectionsVersion=1)))))
        assertEquals(target(tts()),target(tts().copy(name="New name",model="new-model",voice="new-voice")))
        assertNotEquals(target(tts()),target(tts(url="https://other.example/v1/audio/speech")))
    }
    @Test fun syncCannotExposeCredentialsEmbeddedInLegacyNamedConnectionUrl() {
        val invalid=tts(url="https://speech.example/v1/audio/speech?api_key=PRIVATE_URL_MARKER")
        val settings=PortableSettings(strings=mapOf("voice_settings_json" to json.encodeToString(VoiceSettings(speechConnections=listOf(invalid)))))
        assertThrows(IllegalArgumentException::class.java) { runBlocking {
            ConfigurationSyncCapture.capture(setOf(ConfigurationSyncScope.SETTINGS),{settings},
                {emptyList<com.forgemind.app.data.db.McpServerEntity>() to emptyList()},
                {_,_->error("Vault must not be read")},{"ru"})
        } }
    }
    @Test fun venicePublicCatalogContainsOnlyRequestedAudioTypes() {
        for((role,file,count) in listOf(Triple(SpeechEndpointRole.TTS,"venice-tts.json",11),Triple(SpeechEndpointRole.STT,"venice-asr.json",5))) {
            val endpoint=SpeechHttpEndpoint(role,"https://api.venice.ai/api/v1","","","en","",SpeechHttpOptions())
            val models=SpeechHttpCatalog.parseEndpoint(fixture(file),endpoint,false)
            assertEquals(count,models.size)
            val wrong=fixture(file).jsonObject.toMutableMap().apply { this["data"]=JsonArray(listOf(buildJsonObject {put("id","chat-model");put("type","text")})+fixture(file).jsonObject.getValue("data").jsonArray) }
            assertFalse(SpeechHttpCatalog.parseEndpoint(JsonObject(wrong),endpoint,false).any {it.id=="chat-model"})
            val url=SpeechHttpCatalog.urls(endpoint,false).single()
            assertEquals("/api/v1/models",url.encodedPath);assertEquals(if(role==SpeechEndpointRole.TTS)"tts" else "asr",url.queryParameter("type"))
        }
    }
    @Test fun veniceVoicesBelongOnlyToChosenModelAndCacheInvalidatesOnModelChange() {
        val e=SpeechHttpEndpoint(SpeechEndpointRole.TTS,"https://api.venice.ai/api/v1/audio/speech","tts-kokoro","","en","",SpeechHttpOptions())
        val a=SpeechHttpCatalog.parseEndpoint(fixture("venice-tts.json"),e,true)
        val other=e.copy(model="tts-gemini-3-1-flash")
        val b=SpeechHttpCatalog.parseEndpoint(fixture("venice-tts.json"),other,true)
        assertEquals(54,a.size);assertEquals(30,b.size)
        assertNotEquals(SpeechHttpCatalog.target(e),SpeechHttpCatalog.target(other))
        assertTrue(SpeechHttpCatalog.parseEndpoint(fixture("venice-tts.json"),e.copy(model="missing"),true).isEmpty())
    }
    @Test fun veniceTypedGetAndModelSpecificVoicesWorkOnCustomProxy()=runBlocking {
        val server=MockWebServer();server.start()
        try {
            server.enqueue(MockResponse().setBody(fixture("venice-tts.json").toString()))
            val e=SpeechHttpEndpoint(SpeechEndpointRole.TTS,server.url("/api/v1/audio/speech").toString(),"tts-kokoro","","en","TEST_ONLY",
                SpeechHttpOptions(catalogDialect=SpeechCatalogDialect.VENICE))
            val result=SpeechHttpCatalog().load(e,true)
            assertEquals(54,result.options.size);assertEquals(VoiceCatalogSource.API,result.source)
            val request=server.takeRequest();assertEquals("GET",request.method);assertEquals("/api/v1/models?type=tts",request.path)
            assertEquals("Bearer TEST_ONLY",request.getHeader("Authorization"))
        } finally {server.shutdown()}
    }
    @Test fun groqAudioPickerExcludesChatModelsAndVoicesAreMarkedAsDocumentedFallback() {
        val e=SpeechHttpEndpoint(SpeechEndpointRole.TTS,"https://api.groq.com/openai/v1/audio/speech","canopylabs/orpheus-v1-english","hannah","en","",SpeechHttpOptions())
        val catalog=Json.parseToJsonElement("""{"data":[{"id":"llama-3.3-70b-versatile"},{"id":"whisper-large-v3"},{"id":"canopylabs/orpheus-v1-english"}]}""")
        assertEquals(listOf("canopylabs/orpheus-v1-english"),SpeechHttpCatalog.parseEndpoint(catalog,e,false).map {it.id})
        assertEquals(listOf("whisper-large-v3"),SpeechHttpCatalog.parseEndpoint(catalog,e.copy(role=SpeechEndpointRole.STT),false).map {it.id})
        assertEquals(VoiceCatalogSource.BUILTIN,SpeechHttpCatalog.groqVoices(e.model).source)
        assertTrue(SpeechHttpCatalog.groqVoices(e.model).options.any {it.id=="hannah" && it.gender=="female"})
    }
    @Test fun speechRequestsDoNotForceUnsupportedMp3AndGroqDoesNotClaimServerSpeed() {
        val e=SpeechHttpEndpoint(SpeechEndpointRole.TTS,"https://api.groq.com/openai/v1/audio/speech","canopylabs/orpheus-v1-english","hannah","en","",SpeechHttpOptions(),speed=2f)
        val payload=Json.parseToJsonElement(body(SpeechHttpRequest.tts(e,"Hello"))).jsonObject
        assertFalse(payload.containsKey("response_format"));assertFalse(payload.containsKey("speed"))
        val venice=e.copy(url="https://api.venice.ai/api/v1/audio/speech")
        assertFalse(Json.parseToJsonElement(body(SpeechHttpRequest.tts(venice,"Hello"))).jsonObject.containsKey("response_format"))
    }
    @Test fun groqOrpheusChunkBudgetPreservesEntireLongAnswer() {
        val settings=VoiceSettings(ttsProvider=TtsProviderType.CUSTOM_HTTP,openAiTtsUrl="https://api.groq.com/openai/v1/audio/speech",openAiTtsModel="canopylabs/orpheus-v1-english")
        val policy=SpeechBatchPolicy.forSettings(settings)
        assertEquals(200,policy.nextChars)
        val text=(1..300).joinToString(" ") {"word$it"}
        val parts=TtsManager.splitIntoProgressiveChunks(text,policy.firstChars,policy.nextChars)
        assertTrue(parts.all {it.length<=200});assertEquals(text,parts.joinToString(" "))
    }
}
