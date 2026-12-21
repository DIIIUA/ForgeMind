package com.forgemind.app.data.sync

import com.forgemind.app.data.model.SearchSettings
import com.forgemind.app.data.model.VoiceSettings
import kotlinx.serialization.json.*

/** Connection identity, not model/temperature/name/instructions. No credential values occur in this digest. */
object ConfigurationSyncBindings {
    private val json get()=ConfigurationSyncCodec.json
    fun target(key:ConfigurationSyncKey):ConfigurationSyncKey=when(key.kind) {
        ConfigurationSyncKind.PROXY,ConfigurationSyncKind.PROVIDER_PRIVATE->ConfigurationSyncKey(ConfigurationSyncKind.PROVIDER,key.id)
        ConfigurationSyncKind.MCP_PRIVATE->ConfigurationSyncKey(ConfigurationSyncKind.MCP,key.id)
        ConfigurationSyncKind.SSH_PRIVATE->ConfigurationSyncKey(ConfigurationSyncKind.SSH,key.id)
        ConfigurationSyncKind.PREFERENCE_PRIVATE->ConfigurationSyncKey(ConfigurationSyncKind.PREFERENCE,key.id)
        ConfigurationSyncKind.SECRET->when {
            key.id in ConfigurationSyncPolicy.voiceSecrets.values || key.id in ConfigurationSyncPolicy.independentVoiceSecrets->ConfigurationSyncKey(ConfigurationSyncKind.PREFERENCE,"voice_settings_json")
            key.id in ConfigurationSyncPolicy.searchSecrets.values->ConfigurationSyncKey(ConfigurationSyncKind.PREFERENCE,"search_settings_json")
            key.id.startsWith("api_key_")->ConfigurationSyncKey(ConfigurationSyncKind.PROVIDER,key.id.removePrefix("api_key_"))
            key.id.startsWith("ssh_pwd_")->ConfigurationSyncKey(ConfigurationSyncKind.SSH,key.id.removePrefix("ssh_pwd_"))
            key.id.startsWith("ssh_key_")->ConfigurationSyncKey(ConfigurationSyncKind.SSH,key.id.removePrefix("ssh_key_"))
            else->error("Unsupported configuration credential target")
        }
        else->key
    }
    internal fun fingerprint(row:ConfigurationSyncRow):String {
        val obj=row.value.jsonObject
        val fields=when(row.key.kind) {
            ConfigurationSyncKind.PROVIDER->setOf("baseUrl","modelsEndpointUrl","wireProtocolOverride","authMode","customAuthHeader",
                "customQueryParam","rawEndpointUrl","proxy")
            ConfigurationSyncKind.MCP->setOf("transport","endpoint")
            ConfigurationSyncKind.SSH->setOf("host","port","username","useCloudflareAccess")
            ConfigurationSyncKind.PREFERENCE->when(row.key.id) {
                "voice_settings_json"->setOf("sttProvider","sttBaseUrl","ttsProvider","xttsBaseUrl","xttsExternalUrl","openAiTtsUrl","sttHttp","ttsHttp","realtimeOpenAi","realtimeGemini","realtimeGrok","realtimeCustom","speechConnections")
                "search_settings_json"->setOf("primaryEngine","searxngUrl","googleCseCx")
                else->error("Unsupported configuration credential target")
            }
            else->error("Unsupported configuration credential target")
        }
        // Fill schema defaults so omitted defaults and explicit defaults name the same service.
        val defaults:JsonObject=when(row.key.kind) {
            ConfigurationSyncKind.PROVIDER->json.encodeToJsonElement(json.decodeFromJsonElement<com.forgemind.app.data.model.ProviderConfig>(obj)).jsonObject
            ConfigurationSyncKind.PREFERENCE->if(row.key.id=="voice_settings_json")json.encodeToJsonElement(json.decodeFromJsonElement<VoiceSettings>(obj)).jsonObject
                else json.encodeToJsonElement(json.decodeFromJsonElement<SearchSettings>(obj)).jsonObject
            else->obj
        }
        val selected=defaults.filterKeys{it in fields}.toMutableMap()
        if(row.key.kind==ConfigurationSyncKind.PREFERENCE && row.key.id=="voice_settings_json") {
            selected["speechConnections"] = JsonArray(defaults["speechConnections"]!!.jsonArray.sortedBy { it.jsonObject["id"]!!.jsonPrimitive.content }.map { value ->
                val record=value.jsonObject
                val identity=record.filterKeys { it !in setOf("name","model","voice","language") }.toMutableMap()
                (identity["realtime"] as? JsonObject)?.let { profile ->
                    identity["realtime"]=JsonObject(profile-setOf("model","voice","transcriptionModel"))
                }
                JsonObject(identity)
            })
        }
        if(row.key.kind==ConfigurationSyncKind.PROVIDER)selected["proxy"]=JsonObject(selected.getValue("proxy").jsonObject-setOf("username","password"))
        return ConfigurationSyncCodec.hash(row.copy(value=JsonObject(selected),targetBinding=null))
    }
    internal fun defaultPreferences():List<ConfigurationSyncRow> = listOf(
        ConfigurationSyncRow(ConfigurationSyncKey(ConfigurationSyncKind.PREFERENCE,"voice_settings_json"),json.encodeToJsonElement(VoiceSettings())),
        ConfigurationSyncRow(ConfigurationSyncKey(ConfigurationSyncKind.PREFERENCE,"search_settings_json"),json.encodeToJsonElement(SearchSettings())))
    fun index(metadata:List<ConfigurationSyncRow>):Map<ConfigurationSyncKey,String> =
        (defaultPreferences()+metadata).filter{it.key.kind in setOf(ConfigurationSyncKind.PROVIDER,ConfigurationSyncKind.MCP,ConfigurationSyncKind.SSH) ||
            it.key.kind==ConfigurationSyncKind.PREFERENCE && it.key.id in setOf("voice_settings_json","search_settings_json")}
            .associate{it.key to fingerprint(it)}
    internal fun attach(state:ConfigurationSyncState,metadata:List<ConfigurationSyncRow>):ConfigurationSyncState {
        val targets=index(metadata)
        return state.copy(rows=state.rows.map{row->if(row.key.kind.scope!=ConfigurationSyncScope.SECRETS)row else
            row.copy(targetBinding=checkNotNull(targets[target(row.key)]){"Credential target is missing from native configuration"})})
            .also{it.validate()}
    }
}
