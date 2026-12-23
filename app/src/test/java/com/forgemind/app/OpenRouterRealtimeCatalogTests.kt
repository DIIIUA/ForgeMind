package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.voice.realtime.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class OpenRouterRealtimeCatalogTests {
    private val profile = RealtimeVoiceProfile(endpoint="wss://openrouter.ai/api/alpha/realtime",
        model="test/voice-one", auth=RealtimeVoiceAuth.NONE)
    private val config = ProviderConfig("synthetic", modelsEndpointUrl="https://openrouter.ai/api/v1/models")
    private fun model(id:String, input:String="audio", output:String="audio", schema:String="openai_realtime",
        parameters:JsonObject=buildJsonObject {}) = buildJsonObject {
        put("id",id);put("name",id)
        put("input_modalities",buildJsonArray {add(buildJsonObject {put("type",input)})})
        put("output_modalities",buildJsonArray {add(buildJsonObject {put("type",output);put("supported_parameters",parameters)})})
        put("endpoints",buildJsonArray {add(buildJsonObject {put("event_schema",schema)})})
    }
    private fun page(vararg rows:JsonObject)=buildJsonObject {put("data",JsonArray(rows.toList()))}

    @Test fun `gateway uses dedicated realtime API instead of configured text catalog`() {
        assertEquals(listOf("https://openrouter.ai/api/alpha/realtime/models"),
            RealtimeVoiceCatalog.catalogUrls(profile,config,false))
        assertEquals(listOf("https://openrouter.ai/api/alpha/realtime/models/test/voice-one"),
            RealtimeVoiceCatalog.catalogUrls(profile,config,true))
    }
    @Test fun `explicit catalog overrides remain authoritative`() {
        val p=profile.copy(modelsCatalogUrl="https://example.invalid/own-models",voicesCatalogUrl="https://example.invalid/own-voices")
        assertEquals(listOf(p.modelsCatalogUrl),RealtimeVoiceCatalog.catalogUrls(p,config,false))
        assertEquals(listOf(p.voicesCatalogUrl),RealtimeVoiceCatalog.catalogUrls(p,config,true))
        assertFalse(RealtimeVoiceCatalog.isOpenRouter(profile.copy(endpoint="wss://openrouter.ai.example.invalid/live")))
        assertEquals("https://voice.invalid/v1/models",RealtimeVoiceCatalog.catalogUrls(
            profile.copy(endpoint="wss://voice.invalid/v1/realtime"),config,false).single())
    }
    @Test fun `voice detail path preserves free suffix without model changing URL structure`() {
        assertEquals("https://openrouter.ai/api/alpha/realtime/models/test/voice:free",
            RealtimeVoiceCatalog.catalogUrls(profile.copy(model="test/voice:free"),config,true).single())
        for(id in listOf("test","test/../other","test/..","test/","test/voice\n"))
            assertTrue(RealtimeVoiceCatalog.catalogUrls(profile.copy(model=id),config,true).isEmpty())
    }
    @Test fun `voice conversation list excludes native STT TTS and unsupported delegation protocols`() {
        val data=page(model("test/voice-one"),model("test/voice-two"),
            model("inworld/stt:free",output="text",schema="inworld_stt"),
            model("inworld/tts:free",input="text",schema="inworld_tts"),
            model("test/native-live",schema="gpt_live"),model("test/text",input="text",output="text"))
        assertEquals(listOf("test/voice-one","test/voice-two"),RealtimeVoiceCatalog.parseOpenRouter(data,false).map {it.id})
    }
    @Test fun `voices come only from selected model metadata and are not inferred from its name`() {
        val params=Json.parseToJsonElement("""{"audio":{"output":{"voice":{"type":"enum","values":["voice-a","voice-b","voice-a"]}}}}""").jsonObject
        val row=model(profile.model,parameters=params)
        assertEquals(listOf("voice-a","voice-b"),RealtimeVoiceCatalog.parseOpenRouter(page(row),true,profile.model).map {it.id})
        assertEquals(listOf("voice-a","voice-b"),RealtimeVoiceCatalog.parseOpenRouter(buildJsonObject {put("data",row)},true,profile.model).map {it.id})
        assertTrue(RealtimeVoiceCatalog.parseOpenRouter(page(row),true,"test/another").isEmpty())
        assertTrue(RealtimeVoiceCatalog.parseOpenRouter(page(model(profile.model)),true,profile.model).isEmpty())
        assertEquals(VoiceCatalogSource.UNAVAILABLE,RealtimeVoiceCatalog.initialVoices(profile).source)
        assertTrue(RealtimeVoiceCatalog.initialVoices(profile).options.isEmpty())
    }
    @Test fun `changing gateway model invalidates its voice catalog but changing voice does not`() {
        val target=RealtimeVoiceCatalog.target(profile,config)
        assertNotEquals(target,RealtimeVoiceCatalog.target(profile.copy(model="test/voice-two"),config))
        assertEquals(target,RealtimeVoiceCatalog.target(profile.copy(voice="another-voice"),config))
    }
    @Test fun `wrong gateway wire reports protocol mismatch without network or invented fallback`() = runBlocking {
        val (models,voices)=RealtimeVoiceCatalog().load(profile.copy(protocol=RealtimeVoiceProtocol.GEMINI_LIVE),config)
        assertEquals("openrouter_protocol",models.issue);assertEquals("openrouter_protocol",voices.issue)
        assertTrue(models.options.isEmpty());assertTrue(voices.options.isEmpty())
    }
    @Test fun `endpoint voices are accepted only for the implemented event schema`() {
        val row=model(profile.model).toMutableMap()
        row["endpoints"]=Json.parseToJsonElement("""[
          {"event_schema":"openai_realtime","output_modalities":[{"type":"audio","supported_parameters":{"voice":{"values":["supported-voice"]}}}]},
          {"event_schema":"native_other","output_modalities":[{"type":"audio","supported_parameters":{"voice":{"values":["wrong-wire-voice"]}}}]}
        ]""")
        assertEquals(listOf("supported-voice"),RealtimeVoiceCatalog.parseOpenRouter(page(JsonObject(row)),true,profile.model).map {it.id})
    }

}
