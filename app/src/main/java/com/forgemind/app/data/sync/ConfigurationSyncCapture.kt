package com.forgemind.app.data.sync

import com.forgemind.app.data.archive.PortableSettings
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.db.SshProfileEntity
import kotlinx.serialization.json.*

/** The caller freezes the real configuration write gate around all callbacks and native capture.
 * Secret suppliers are lazy: an ordinary-settings capture never initializes/decrypts the vault.
 */
object ConfigurationSyncCapture {
    suspend fun capture(scopes:Set<ConfigurationSyncScope>,ordinary:suspend()->PortableSettings,
        connections:suspend()->Pair<List<McpServerEntity>,List<SshProfileEntity>>,
        secrets:suspend(Set<String>,Set<String>)->PortableSettings,
        language:suspend()->String):ConfigurationSyncState {
        require(scopes.isNotEmpty())
        val json=ConfigurationSyncCodec.json;val rows=mutableListOf<ConfigurationSyncRow>();val metadata=mutableListOf<ConfigurationSyncRow>()
        fun meta(kind:ConfigurationSyncKind,id:String,value:JsonElement,observed:Boolean){
            val row=ConfigurationSyncRow(ConfigurationSyncKey(kind,id),value);metadata+=row;if(observed)rows+=row}
        val needPrefs=scopes.any{it in setOf(ConfigurationSyncScope.SETTINGS,ConfigurationSyncScope.PROVIDERS,ConfigurationSyncScope.SECRETS)}
        val prefs=if(needPrefs)ordinary() else PortableSettings()
        // An ordinary callback must not smuggle a fully hydrated portable backup into this path.
        require(prefs.secrets.isEmpty() && prefs.proxySecrets==null)
        val providers=if(ConfigurationSyncScope.PROVIDERS in scopes || ConfigurationSyncScope.SECRETS in scopes)
            prefs.strings["provider_configs_json"]?.let{json.parseToJsonElement(it).jsonObject}.orEmpty() else emptyMap()
        val pair=if(ConfigurationSyncScope.CONNECTIONS in scopes || ConfigurationSyncScope.SECRETS in scopes)connections() else emptyList<McpServerEntity>() to emptyList()
        require(pair.first.distinctBy{it.id}.size==pair.first.size && pair.second.distinctBy{it.id}.size==pair.second.size)
        val privateRows=mutableListOf<ConfigurationSyncRow>()
        fun privateRow(kind:ConfigurationSyncKind,id:String,obj:JsonObject){
            val meaningful=if(kind==ConfigurationSyncKind.SSH_PRIVATE)obj.values.any{it.jsonPrimitive.content.isNotEmpty()}
                else obj.any{(field,value)->val text=value.jsonPrimitive.content
                    text.isNotEmpty() && !(field in setOf("headersJson","customHeadersJson","extraBodyJson") && json.parseToJsonElement(text)==JsonObject(emptyMap()))}
            if(meaningful)privateRows+=ConfigurationSyncRow(ConfigurationSyncKey(kind,id),obj)
        }
        fun urls(name:String,obj:JsonObject,fields:Set<String>,kind:ConfigurationSyncKind):JsonObject {
            val safe=obj.toMutableMap();val sensitive=linkedMapOf<String,JsonElement>()
            for(field in fields){val original=obj[field]?.jsonPrimitive?.content?:continue
                val clean=ConfigurationSyncPolicy.endpoint(original);safe[field]=JsonPrimitive(clean)
                if(clean!=original)sensitive[field]=JsonPrimitive(original)}
            privateRow(kind,name,JsonObject(sensitive));return JsonObject(safe)
        }
        if(ConfigurationSyncScope.SETTINGS in scopes || ConfigurationSyncScope.SECRETS in scopes) {
            val names=if(ConfigurationSyncScope.SETTINGS in scopes)ConfigurationSyncPolicy.preferenceNames-"language"
                else setOf("voice_settings_json","search_settings_json")
            for(name in names) {
                val raw=prefs.strings[name]
                val value:JsonElement=when {
                    name=="connection_strip_expanded"->prefs.booleans[name]?.let(::JsonPrimitive)?:continue
                    raw==null->continue
                    name.endsWith("_json")->json.parseToJsonElement(raw)
                    else->JsonPrimitive(raw)
                }
                val allowed=ConfigurationSyncPolicy.preference(name,value)
                val safe=if(name in ConfigurationSyncPolicy.preferenceUrls)urls(name,allowed.jsonObject,
                    ConfigurationSyncPolicy.preferenceUrls.getValue(name),ConfigurationSyncKind.PREFERENCE_PRIVATE) else allowed
                meta(ConfigurationSyncKind.PREFERENCE,name,safe,ConfigurationSyncScope.SETTINGS in scopes)
                val secretFields=when(name){"voice_settings_json"->ConfigurationSyncPolicy.voiceSecrets;"search_settings_json"->ConfigurationSyncPolicy.searchSecrets;else->emptyMap()}
                for((field,key) in secretFields) value.jsonObject[field]?.jsonPrimitive?.content?.takeIf{it.isNotEmpty()}?.let{
                    privateRows+=ConfigurationSyncRow(ConfigurationSyncKey(ConfigurationSyncKind.SECRET,key),JsonPrimitive(it))}
            }
            if(ConfigurationSyncScope.SETTINGS in scopes)meta(ConfigurationSyncKind.PREFERENCE,"language",JsonPrimitive(language()),true)
        }
        for((id,value) in providers) {
            val original=value.jsonObject;val safe=urls(id,ConfigurationSyncPolicy.provider(original),setOf("baseUrl","modelsEndpointUrl"),ConfigurationSyncKind.PROVIDER_PRIVATE)
            require(json.decodeFromJsonElement<com.forgemind.app.data.model.ProviderConfig>(original).providerId==id)
            meta(ConfigurationSyncKind.PROVIDER,id,safe,ConfigurationSyncScope.PROVIDERS in scopes)
            val extra=JsonObject(original.filterKeys{it in setOf("customHeadersJson","extraBodyJson","customAuthPrefix")})
            privateRow(ConfigurationSyncKind.PROVIDER_PRIVATE,id,extra)
            original["apiKeysRaw"]?.jsonPrimitive?.content?.takeIf{it.isNotEmpty()}?.let{
                privateRows+=ConfigurationSyncRow(ConfigurationSyncKey(ConfigurationSyncKind.SECRET,"api_key_$id"),JsonPrimitive(it))}
            val proxy=original["proxy"]?.jsonObject
            proxy?.get("username")?.jsonPrimitive?.content?.takeIf{it.isNotEmpty()}?.let{user->
                privateRows+=ConfigurationSyncRow(ConfigurationSyncKey(ConfigurationSyncKind.PROXY,id),buildJsonObject{
                    put("username",user);put("password",proxy["password"]?.jsonPrimitive?.content.orEmpty())})}
        }
        for(m in pair.first) {
            // SSH stdio is an opaque shell command; tokens/environment assignments may be anywhere in it.
            val endpoint=if(m.transport=="SSH_STDIO")"" else ConfigurationSyncPolicy.endpoint(m.endpoint)
            meta(ConfigurationSyncKind.MCP,m.id,json.encodeToJsonElement(
                ConfigurationSyncMcp(m.id,m.name,m.transport,endpoint,m.instructions)),ConfigurationSyncScope.CONNECTIONS in scopes)
            privateRow(ConfigurationSyncKind.MCP_PRIVATE,m.id,buildJsonObject{
                put("headersJson",m.headersJson);if(endpoint!=m.endpoint)put("endpoint",m.endpoint)})
        }
        for(s in pair.second) {
            meta(ConfigurationSyncKind.SSH,s.id,json.encodeToJsonElement(
                ConfigurationSyncSsh(s.id,s.name,s.host,s.port,s.username,s.defaultWorkDir,s.useCloudflareAccess)),ConfigurationSyncScope.CONNECTIONS in scopes)
            privateRow(ConfigurationSyncKind.SSH_PRIVATE,s.id,buildJsonObject{
                put("password",s.password);put("privateKeyPem",s.privateKeyPem);put("keyPassphrase",s.keyPassphrase)
                put("cfAccessClientId",s.cfAccessClientId);put("cfAccessClientSecret",s.cfAccessClientSecret)})
        }
        if(ConfigurationSyncScope.SECRETS in scopes) {
            val protected=secrets(providers.keys,pair.second.map{it.id}.toSet())
            require(protected.strings.isEmpty() && protected.booleans.isEmpty() && protected.ints.isEmpty() && protected.longs.isEmpty() &&
                protected.floats.isEmpty() && protected.doubles.isEmpty() && protected.stringSets.isEmpty())
            val allowed=(ConfigurationSyncPolicy.voiceSecrets.values+ConfigurationSyncPolicy.searchSecrets.values+ConfigurationSyncPolicy.independentVoiceSecrets+
                providers.keys.map{"api_key_$it"}+pair.second.flatMap{listOf("ssh_pwd_${it.id}","ssh_key_${it.id}")}).toSet()
            require(protected.secrets.keys.all{it in allowed})
            // Protected values take precedence over legacy inline values, including an explicit empty string.
            val byKey=linkedMapOf<ConfigurationSyncKey,ConfigurationSyncRow>()
            for(row in privateRows) {
                val previous=byKey[row.key]
                byKey[row.key]=if(previous!=null && row.value is JsonObject && previous.value is JsonObject)
                    row.copy(value=JsonObject(previous.value+row.value)) else row
            }
            protected.secrets.forEach{(key,value)->val row=ConfigurationSyncRow(ConfigurationSyncKey(ConfigurationSyncKind.SECRET,key),JsonPrimitive(value));byKey[row.key]=row}
            protected.proxySecrets.orEmpty().forEach{(id,value)->require(id in providers);val row=ConfigurationSyncRow(
                ConfigurationSyncKey(ConfigurationSyncKind.PROXY,id),json.encodeToJsonElement(value));byKey[row.key]=row}
            rows+=byKey.values
        }
        return ConfigurationSyncBindings.attach(ConfigurationSyncState(scopes=scopes.toSet(),rows=rows),metadata)
    }
}
