package com.forgemind.app.data.sync

import com.forgemind.app.data.model.*
import com.forgemind.app.data.prefs.ProviderProxyCredential
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

@Serializable enum class ConfigurationSyncScope { SETTINGS, PROVIDERS, CONNECTIONS, SECRETS }

@Serializable enum class ConfigurationSyncKind(val scope:ConfigurationSyncScope) {
    PREFERENCE(ConfigurationSyncScope.SETTINGS), PROVIDER(ConfigurationSyncScope.PROVIDERS),
    MCP(ConfigurationSyncScope.CONNECTIONS), SSH(ConfigurationSyncScope.CONNECTIONS),
    SECRET(ConfigurationSyncScope.SECRETS), PROXY(ConfigurationSyncScope.SECRETS),
    PROVIDER_PRIVATE(ConfigurationSyncScope.SECRETS), MCP_PRIVATE(ConfigurationSyncScope.SECRETS),
    SSH_PRIVATE(ConfigurationSyncScope.SECRETS), PREFERENCE_PRIVATE(ConfigurationSyncScope.SECRETS)
}

@Serializable data class ConfigurationSyncKey(val kind:ConfigurationSyncKind,val id:String) {
    fun validate(){require(id.isNotBlank() && id.length<=512 && id.none(Char::isISOControl))}
}

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable data class ConfigurationSyncRow(val key:ConfigurationSyncKey,val value:JsonElement,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER) val targetBinding:String?=null) {
    override fun toString()="ConfigurationSyncRow(values=redacted)"
}

/** Scopes are complete observations. An absent scope is NOT an empty scope or permission to delete it.
 * This is a distinct wire domain, never a history row or a plain chat/settings ZIP entry.
 */
@Serializable data class ConfigurationSyncState(val version:Int=1,val scopes:Set<ConfigurationSyncScope>,
    val rows:List<ConfigurationSyncRow>) {
    fun validate(){
        require(version==1 && scopes.isNotEmpty() && rows.size<=10000)
        require(rows.distinctBy{it.key}.size==rows.size)
        rows.forEach{it.key.validate();require(it.key.kind.scope in scopes)
            if(it.key.kind.scope!=ConfigurationSyncScope.SECRETS)require(it.targetBinding==null)
            it.targetBinding?.let{binding->require(HistorySyncMerge.hash(binding))};ConfigurationSyncPolicy.validate(it)}
    }
    fun index():Map<ConfigurationSyncKey,String> {
        validate();return rows.associate{it.key to ConfigurationSyncCodec.hash(it)}
    }
    override fun toString()="ConfigurationSyncState(version=$version, scopes=$scopes, rows=${rows.size}, values=redacted)"
}

@Serializable data class ConfigurationSyncMcp(val id:String,val name:String,val transport:String,
    val endpoint:String,val instructions:String)
@Serializable data class ConfigurationSyncSsh(val id:String,val name:String,val host:String,val port:Int,
    val username:String,val defaultWorkDir:String,val useCloudflareAccess:Boolean)

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
object ConfigurationSyncCodec {
    const val MAX_BYTES=32*1024*1024
    internal val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private fun canonical(value:JsonElement):JsonElement=when(value) {
        is JsonObject->JsonObject(value.toSortedMap().mapValues{canonical(it.value)})
        is JsonArray->JsonArray(value.map(::canonical))
        else->value
    }
    internal fun canonicalRow(row:ConfigurationSyncRow)=row.copy(value=canonical(row.value))
    private fun bounded(output:java.io.OutputStream)=object:java.io.FilterOutputStream(output) {
        var written=0
        override fun write(value:Int){require(written<MAX_BYTES);out.write(value);written++}
        override fun write(bytes:ByteArray,offset:Int,length:Int){require(length<=MAX_BYTES-written);out.write(bytes,offset,length);written+=length}
    }
    internal fun hash(row:ConfigurationSyncRow):String {
        return hashElement(json.encodeToJsonElement(canonicalRow(row)))
    }
    internal fun hashElement(value:JsonElement):String {
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        val discard=object:java.io.OutputStream(){override fun write(value:Int)=Unit;override fun write(bytes:ByteArray,offset:Int,length:Int)=Unit}
        json.encodeToStream(canonical(value),bounded(java.security.DigestOutputStream(discard,digest)))
        return digest.digest().joinToString(""){"%02x".format(it)}
    }
    fun encode(state:ConfigurationSyncState):ByteArray {
        state.validate()
        val normalized=state.copy(scopes=state.scopes.sortedBy{it.name}.toSet(),
            rows=state.rows.sortedWith(compareBy({it.key.kind.name},{it.key.id})).map(::canonicalRow))
        val output=java.io.ByteArrayOutputStream();json.encodeToStream(normalized,bounded(output));return output.toByteArray()
    }
    fun decode(bytes:ByteArray):ConfigurationSyncState {
        require(bytes.size in 1..MAX_BYTES)
        val text=Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        return json.decodeFromString<ConfigurationSyncState>(text).also{it.validate()}
    }
}

/** Explicit schema: new settings/fields need a versioned policy decision, rather than being uploaded blindly. */
object ConfigurationSyncPolicy {
    private val json get()=ConfigurationSyncCodec.json
    internal val voiceSecrets=mapOf("sttApiKey" to "voice_stt_key","xttsCfClientId" to "xtts_cf_id",
        "xttsCfClientSecret" to "xtts_cf_secret","xttsBearerToken" to "xtts_bearer",
        "xttsExternalBearerToken" to "xtts_ext_bearer","openAiTtsKey" to "openai_tts_key")
    internal val searchSecrets=mapOf("tavilyApiKey" to "search_tavily","braveApiKey" to "search_brave","googleCseKey" to "search_gcse")
    internal val agentFields=setOf("enableTools","codeModeTools","askBeforeModelFallback","localOnlyMode","maxTurns","thinkEveryToolCalls",
        "parallelToolCalls","autoCompactContext","compactThresholdPercent","compactProviderId","compactModelId",
        "compactCustomPrompt","compactKeepMessages","memoryEnabled","memoryBudgetTokens","historyRecallEnabled",
        "historyRecallBudgetTokens","knowledgeEnabled","knowledgeBudgetTokens","preserveFullHistoryPrefix",
        "collapseOldToolResults","keepRecentToolResults","autoSnapshotBeforeEdit","globalSystemPrompt",
        "chatAutoFollow","chatPinAnswerStart","teamMaxJobsPerRun","teamParallelism","teamTimeoutSeconds",
        "teamMaxModelTurnsPerRun","teamMaxToolCallsPerRun","newChatProviderId","newChatModelId")
    internal val preferenceNames=setOf("active_provider","hidden_builtin_providers_json","favorite_models_json",
        "voice_settings_json","search_settings_json","agent_settings_json","ui_theme_settings_json",
        "connection_strip_expanded","editor_theme","dark_mode","language")
    internal val privateProviderFields=setOf("customHeadersJson","extraBodyJson","customAuthPrefix","baseUrl","modelsEndpointUrl")
    internal val sshSecretFields=setOf("password","privateKeyPem","keyPassphrase","cfAccessClientId","cfAccessClientSecret")
    internal val preferenceUrls=mapOf("voice_settings_json" to setOf("sttBaseUrl","xttsBaseUrl","xttsExternalUrl","openAiTtsUrl"),
        "search_settings_json" to setOf("searxngUrl"))
    internal val realtimeVoiceSecrets = com.forgemind.app.data.model.RealtimeVoiceProvider.entries
        .map { "realtime_voice_key_" + it.name.lowercase(java.util.Locale.ROOT) }.toSet()
    internal val speechConnectionSecrets = setOf(com.forgemind.app.data.model.SpeechConnections.SECRET_SLOT)
    internal val independentVoiceSecrets = realtimeVoiceSecrets + speechConnectionSecrets
    private val safeSecretNames=(voiceSecrets.values+searchSecrets.values+independentVoiceSecrets).toSet()
    internal fun secretName(name:String)=name in safeSecretNames || listOf("api_key_","ssh_pwd_","ssh_key_").any{
        name.startsWith(it) && name.length>it.length}
    internal fun objectValue(value:JsonElement)=value as? JsonObject?:error("Configuration synchronization requires an object")
    private fun strings(value:JsonElement,allowed:Set<String>,required:Set<String> = emptySet()) {
        val obj=objectValue(value);require(obj.keys.all{it in allowed} && obj.keys.containsAll(required))
        require(obj.values.all{it is JsonPrimitive && it.isString})
    }
    /** Credentials in URI user info, query and fragment are isolated with the explicitly opted-in secrets. */
    internal fun endpoint(value:String):String {
        if(value.isEmpty())return value
        val uri=java.net.URI(value)
        require(uri.isAbsolute && !uri.isOpaque && uri.rawAuthority!=null)
        return uri.scheme+"://"+uri.rawAuthority.substringAfterLast('@')+uri.rawPath.orEmpty()
    }
    private fun cleanEndpoint(value:String){require(endpoint(value)==value)}
    internal fun provider(value:JsonObject):JsonObject {
        // Decode strictly before removing fields, so an unknown field never silently disappears.
        val complete=json.encodeToJsonElement(json.decodeFromJsonElement<ProviderConfig>(value)).jsonObject
        val proxy=objectValue(complete.getValue("proxy"))
        return JsonObject(complete-setOf("apiKeysRaw","customHeadersJson","extraBodyJson","customAuthPrefix","allowInsecureSsl")+
            ("proxy" to JsonObject(proxy-setOf("username","password","credentialsAvailable"))))
    }
    internal fun preference(name:String,value:JsonElement):JsonElement {
        require(name in preferenceNames)
        return when(name) {
            "agent_settings_json"->{val obj=objectValue(value);json.decodeFromJsonElement<AgentSettings>(obj);JsonObject(obj.filterKeys{it in agentFields})}
            "voice_settings_json"->{val obj=objectValue(value);val voice=json.decodeFromJsonElement<VoiceSettings>(obj)
                // Named metadata duplicates legacy addresses; reject credential-bearing URLs here too.
                voice.speechConnections.forEach { record ->
                    if(record.url.isNotBlank()) {
                        if(record.kind==SpeechConnectionKind.REALTIME) record.realtime?.validateAddress()
                        else com.forgemind.app.voice.SpeechHttpRequest.validateAddress(record.url)
                    }
                    record.realtime?.validateAddress()
                }
                JsonObject(obj-voiceSecrets.keys)}
            "search_settings_json"->{val obj=objectValue(value);json.decodeFromJsonElement<SearchSettings>(obj);JsonObject(obj-searchSecrets.keys)}
            "ui_theme_settings_json"->value.also{json.decodeFromJsonElement<UiThemeSettings>(it)}
            "hidden_builtin_providers_json","favorite_models_json"->value.also{require(it is JsonArray && it.all{v->v is JsonPrimitive && v.isString})}
            "connection_strip_expanded"->value.also{require(it is JsonPrimitive && !it.isString && it.booleanOrNull!=null)}
            else->value.also{require(it is JsonPrimitive && it.isString)}
        }
    }
    internal fun validate(row:ConfigurationSyncRow) {
        val id=row.key.id;val value=row.value
        when(row.key.kind) {
            ConfigurationSyncKind.PREFERENCE->{require(preference(id,value)==value)
                preferenceUrls[id].orEmpty().forEach{field->objectValue(value)[field]?.jsonPrimitive?.content?.let(::cleanEndpoint)}}
            ConfigurationSyncKind.PROVIDER->{val obj=objectValue(value);require(provider(obj)==obj)
                val p=json.decodeFromJsonElement<ProviderConfig>(obj);require(p.providerId==id)
                cleanEndpoint(p.baseUrl);cleanEndpoint(p.modelsEndpointUrl);p.proxy.validate(requireCredentials=false)}
            ConfigurationSyncKind.MCP->{val m=json.decodeFromJsonElement<ConfigurationSyncMcp>(value)
                require(m.id==id && m.transport in setOf("STREAMABLE_HTTP","HTTP_SSE","SSH_STDIO"))
                if(m.transport=="SSH_STDIO")require(m.endpoint.isEmpty()) else cleanEndpoint(m.endpoint)}
            ConfigurationSyncKind.SSH->{val s=json.decodeFromJsonElement<ConfigurationSyncSsh>(value);require(s.id==id && s.port in 1..65535)}
            ConfigurationSyncKind.SECRET->require(secretName(id) && value is JsonPrimitive && value.isString)
            ConfigurationSyncKind.PROXY->{val c=json.decodeFromJsonElement<ProviderProxyCredential>(value)
                require(c.username.isNotBlank() && c.username.length<=4096 && ':' !in c.username && c.username.none(Char::isISOControl))
                require(c.password.length<=4096 && c.password.none(Char::isISOControl))}
            ConfigurationSyncKind.PROVIDER_PRIVATE->{strings(value,privateProviderFields);val obj=objectValue(value)
                listOf("customHeadersJson","extraBodyJson").forEach{field->obj[field]?.jsonPrimitive?.content?.let{require(json.parseToJsonElement(it) is JsonObject)}}}
            ConfigurationSyncKind.MCP_PRIVATE->{strings(value,setOf("endpoint","headersJson"));objectValue(value)["headersJson"]?.jsonPrimitive?.content?.let{require(json.parseToJsonElement(it) is JsonObject)}}
            ConfigurationSyncKind.SSH_PRIVATE->strings(value,sshSecretFields,sshSecretFields)
            ConfigurationSyncKind.PREFERENCE_PRIVATE->strings(value,requireNotNull(preferenceUrls[id]))
        }
    }
}
