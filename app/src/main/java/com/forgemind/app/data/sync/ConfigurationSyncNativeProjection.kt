package com.forgemind.app.data.sync

import com.forgemind.app.data.archive.PortableSettings
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.db.SshProfileEntity
import com.forgemind.app.data.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** Local-only before/after. Never put these full preferences, local flags or cached rows on the server. */
@Serializable data class ConfigurationSyncNativeValues(val scopes:Set<ConfigurationSyncScope>,val settings:PortableSettings,
    val mcp:List<McpServerEntity>,val ssh:List<SshProfileEntity>,val language:String,
    val credentialTargets:Set<ConfigurationSyncKey> = emptySet()) {
    fun validate(){
        require(scopes.isNotEmpty() && mcp.size<=1000 && ssh.size<=1000)
        require(mcp.distinctBy{it.id}.size==mcp.size && ssh.distinctBy{it.id}.size==ssh.size)
        val keys=listOf(settings.strings.keys,settings.booleans.keys,settings.ints.keys,settings.longs.keys,
            settings.floats.keys,settings.doubles.keys,settings.stringSets.keys).flatten()
        require(keys.size<=4096 && keys.distinct().size==keys.size)
        require(settings.floats.values.all{it.isFinite()} && settings.doubles.values.all{it.isFinite()})
        require(settings.secrets.keys.all(ConfigurationSyncPolicy::secretName))
        if(ConfigurationSyncScope.SECRETS !in scopes)require(settings.secrets.isEmpty() && settings.proxySecrets==null)
        credentialTargets.forEach{it.validate();require(it.kind in setOf(ConfigurationSyncKind.PROVIDER,ConfigurationSyncKind.MCP,
            ConfigurationSyncKind.SSH,ConfigurationSyncKind.PREFERENCE))}
    }
    suspend fun publicState():ConfigurationSyncState=ConfigurationSyncCapture.capture(
        setOf(ConfigurationSyncScope.SETTINGS,ConfigurationSyncScope.PROVIDERS,ConfigurationSyncScope.CONNECTIONS),
        {settings.copy(secrets=emptyMap(),proxySecrets=null)},{mcp to ssh},{_,_->error("Native public projection cannot read secrets")},{language})
    suspend fun wireState():ConfigurationSyncState=ConfigurationSyncCapture.capture(scopes,
        {settings.copy(secrets=emptyMap(),proxySecrets=null)},{mcp to ssh},{providerIds,sshIds->
            val names=(ConfigurationSyncPolicy.voiceSecrets.values+ConfigurationSyncPolicy.searchSecrets.values+ConfigurationSyncPolicy.independentVoiceSecrets+
                providerIds.map{"api_key_$it"}+sshIds.flatMap{listOf("ssh_pwd_$it","ssh_key_$it")}).toSet()
            PortableSettings(secrets=settings.secrets.filterKeys{it in names},proxySecrets=settings.proxySecrets.orEmpty().filterKeys{it in providerIds})
        },{language})
    internal fun persisted():ConfigurationSyncNativeValues=copy(scopes=scopes.sortedBy{it.name}.toSet(),
        settings=settings.copy(stringSets=settings.stringSets.mapValues{it.value.sorted().toSet()}),
        mcp=mcp.sortedBy{it.id},ssh=ssh.sortedBy{it.id},credentialTargets=emptySet())
    fun fingerprint():String {
        validate()
        val element=ConfigurationSyncCodec.json.encodeToJsonElement(persisted())
        // Keep raw preference STRING values exact; canonicalize only their surrounding maps.
        return ConfigurationSyncCodec.hashElement(element)
    }
    fun planningFingerprint():String=ConfigurationSyncCodec.hashElement(ConfigurationSyncCodec.json.encodeToJsonElement(
        persisted().copy(credentialTargets=credentialTargets.sortedWith(compareBy({it.kind.name},{it.id})).toSet())))
    internal suspend fun serviceBindings():Map<ConfigurationSyncKey,String> {
        val explicit=publicState().rows;val known=explicit.map{it.key}.toSet()
        val implicit=credentialTargets.filter{it.kind==ConfigurationSyncKind.PROVIDER && it !in known && ProviderType.findById(it.id)!=null}.map{
            ConfigurationSyncRow(it,ConfigurationSyncPolicy.provider(ConfigurationSyncCodec.json.encodeToJsonElement(ProviderConfig(it.id)).jsonObject))}
        return ConfigurationSyncBindings.index(explicit+implicit)
    }
    fun databaseFingerprint(history:String):String {
        require(HistorySyncMerge.hash(history))
        return ConfigurationSyncCodec.hashElement(buildJsonObject{
            put("history",history);put("mcp",ConfigurationSyncCodec.json.encodeToJsonElement(mcp.sortedBy{it.id}))
            put("ssh",ConfigurationSyncCodec.json.encodeToJsonElement(ssh.sortedBy{it.id}))})
    }
    override fun toString()="ConfigurationSyncNativeValues(scopes=$scopes, values=redacted)"
}

enum class ConfigurationSyncProjectionReason { MISSING_TARGET, MISSING_BINDING, DIFFERENT_SERVICE, LOCAL_CREDENTIALS, MISSING_LANGUAGE }
class ConfigurationSyncProjectionConflict(val target:ConfigurationSyncKey,val reason:ConfigurationSyncProjectionReason):
    IllegalStateException("Configuration synchronization requires a coherent service/credential selection")

data class ConfigurationSyncProjection(val expectedFingerprint:String,val desired:ConfigurationSyncNativeValues) {
    override fun toString()="ConfigurationSyncProjection(values=redacted)"
}

/** Pure selective native projection. Its result is NOT authorization to write: the coordinated owner must
 * compare the fresh complete local preimage, journal the result and verify each native participant.
 */
object ConfigurationSyncNativeProjection {
    private val json get()=ConfigurationSyncCodec.json
    private val privateProvider=setOf("apiKeysRaw","customHeadersJson","extraBodyJson","customAuthPrefix","allowInsecureSsl")
    private fun objectFrom(raw:String?)=raw?.let{json.parseToJsonElement(it).jsonObject}?:JsonObject(emptyMap())
    private fun providers(settings:PortableSettings)=objectFrom(settings.strings["provider_configs_json"])
    private fun key(kind:ConfigurationSyncKind,id:String)=ConfigurationSyncKey(kind,id)
    private fun conflict(target:ConfigurationSyncKey,reason:ConfigurationSyncProjectionReason):Nothing=throw ConfigurationSyncProjectionConflict(target,reason)
    private fun preserveEndpoint(old:JsonElement?,incoming:JsonElement):JsonElement {
        val previous=old?.jsonPrimitive?.content?:return incoming
        return if(ConfigurationSyncPolicy.endpoint(previous)==incoming.jsonPrimitive.content)old else incoming
    }
    private fun nestedFields(name:String):Set<String> = when(name) {
        "agent_settings_json"->ConfigurationSyncPolicy.agentFields
        "voice_settings_json"->json.encodeToJsonElement(VoiceSettings()).jsonObject.keys-ConfigurationSyncPolicy.voiceSecrets.keys
        "search_settings_json"->json.encodeToJsonElement(SearchSettings()).jsonObject.keys-ConfigurationSyncPolicy.searchSecrets.keys
        else->emptySet()
    }
    /** This is only presence metadata from loaded settings and raw local rows; values never enter a review. */
    internal fun inlineCredentialTargets(before:ConfigurationSyncNativeValues):Set<ConfigurationSyncKey> {
        val result=before.credentialTargets.toMutableSet()
        for((id,value) in providers(before.settings)) {
            val p=json.decodeFromJsonElement<ProviderConfig>(value)
            if(p.apiKeysRaw.isNotEmpty() || p.customHeadersJson.trim() !in setOf("","{}") || p.extraBodyJson.trim() !in setOf("","{}") ||
                p.customAuthPrefix.isNotEmpty() || p.proxy.username.isNotEmpty() || p.proxy.password.isNotEmpty() ||
                ConfigurationSyncPolicy.endpoint(p.baseUrl)!=p.baseUrl || ConfigurationSyncPolicy.endpoint(p.modelsEndpointUrl)!=p.modelsEndpointUrl)
                result+=key(ConfigurationSyncKind.PROVIDER,id)
        }
        for(m in before.mcp)if(m.headersJson.trim() !in setOf("","{}") || m.transport=="SSH_STDIO" && m.endpoint.isNotEmpty() ||
            m.transport!="SSH_STDIO" && ConfigurationSyncPolicy.endpoint(m.endpoint)!=m.endpoint)result+=key(ConfigurationSyncKind.MCP,m.id)
        for(s in before.ssh)if(listOf(s.password,s.privateKeyPem,s.keyPassphrase,s.cfAccessClientId,s.cfAccessClientSecret).any{it.isNotEmpty()})
            result+=key(ConfigurationSyncKind.SSH,s.id)
        for((name,fields) in mapOf("voice_settings_json" to ConfigurationSyncPolicy.voiceSecrets,"search_settings_json" to ConfigurationSyncPolicy.searchSecrets)) {
            val obj=objectFrom(before.settings.strings[name])
            if(fields.keys.any{obj[it]?.jsonPrimitive?.content?.isNotEmpty()==true} || ConfigurationSyncPolicy.preferenceUrls[name].orEmpty().any{
                obj[it]?.jsonPrimitive?.content?.let{url->ConfigurationSyncPolicy.endpoint(url)!=url}==true})result+=key(ConfigurationSyncKind.PREFERENCE,name)
        }
        return result
    }
    suspend fun project(before:ConfigurationSyncNativeValues,merged:ConfigurationSyncState):ConfigurationSyncProjection {
        before.validate();merged.validate();require(merged.scopes.containsAll(before.scopes))
        val rows=merged.rows.associateBy{it.key};val scopes=before.scopes
        val secretScope=ConfigurationSyncScope.SECRETS in scopes
        var settings=before.settings
        val strings=settings.strings.toMutableMap();val booleans=settings.booleans.toMutableMap()
        val oldProviders=providers(settings);var nextProviders=oldProviders.toMutableMap()
        if(ConfigurationSyncScope.PROVIDERS in scopes) {
            nextProviders=linkedMapOf()
            for(row in merged.rows.filter{it.key.kind==ConfigurationSyncKind.PROVIDER}) {
                val candidate=row.value.jsonObject.toMutableMap();val previous=oldProviders[row.key.id]?.jsonObject
                val defaults=json.encodeToJsonElement(ProviderConfig(row.key.id)).jsonObject
                for(field in privateProvider)candidate[field]=previous?.get(field)?:defaults.getValue(field)
                for(field in setOf("baseUrl","modelsEndpointUrl"))candidate[field]=preserveEndpoint(previous?.get(field),candidate.getValue(field))
                val proxy=candidate.getValue("proxy").jsonObject.toMutableMap();val oldProxy=previous?.get("proxy")?.jsonObject
                for(field in setOf("username","password"))proxy[field]=oldProxy?.get(field)?:JsonPrimitive("")
                candidate["proxy"]=JsonObject(proxy);nextProviders[row.key.id]=JsonObject(candidate)
            }
            strings["provider_configs_json"]=JsonObject(nextProviders).toString()
        }
        var language=before.language
        if(ConfigurationSyncScope.SETTINGS in scopes) {
            val incoming=merged.rows.filter{it.key.kind==ConfigurationSyncKind.PREFERENCE}.associate{it.key.id to it.value}
            language=incoming["language"]?.jsonPrimitive?.content?:conflict(key(ConfigurationSyncKind.PREFERENCE,"language"),ConfigurationSyncProjectionReason.MISSING_LANGUAGE)
            for(name in ConfigurationSyncPolicy.preferenceNames-"language") {
                val value=incoming[name];val fields=nestedFields(name)
                if(name=="connection_strip_expanded") {
                    booleans.remove(name);value?.let{booleans[name]=it.jsonPrimitive.boolean};continue
                }
                if(fields.isNotEmpty()) {
                    val original=objectFrom(strings[name]);val candidate=(original-fields).toMutableMap()
                    value?.jsonObject?.let{candidate.putAll(it)}
                    for(field in ConfigurationSyncPolicy.preferenceUrls[name].orEmpty())candidate[field]?.let{candidate[field]=preserveEndpoint(original[field],it)}
                    if(candidate.isEmpty())strings.remove(name) else strings[name]=JsonObject(candidate).toString()
                }else if(value==null)strings.remove(name) else strings[name]=if(name.endsWith("_json"))value.toString() else value.jsonPrimitive.content
            }
        }
        var mcp=before.mcp;var ssh=before.ssh
        if(ConfigurationSyncScope.CONNECTIONS in scopes) {
            val oldMcp=before.mcp.associateBy{it.id};val oldSsh=before.ssh.associateBy{it.id}
            mcp=merged.rows.filter{it.key.kind==ConfigurationSyncKind.MCP}.map{row->
                val value=json.decodeFromJsonElement<ConfigurationSyncMcp>(row.value);val old=oldMcp[value.id]
                val endpoint=if(value.transport=="SSH_STDIO" && old?.transport=="SSH_STDIO")old.endpoint
                    else preserveEndpoint(old?.takeIf{it.transport!="SSH_STDIO"}?.endpoint?.let(::JsonPrimitive),JsonPrimitive(value.endpoint)).jsonPrimitive.content
                McpServerEntity(value.id,value.name,value.transport,endpoint,old?.headersJson?:"{}",old?.enabled?:false,
                    old?.cachedToolsJson?:"[]",old?.lastConnectedAt,old?.lastError,value.instructions)
            }
            ssh=merged.rows.filter{it.key.kind==ConfigurationSyncKind.SSH}.map{row->
                val value=json.decodeFromJsonElement<ConfigurationSyncSsh>(row.value);val old=oldSsh[value.id]
                SshProfileEntity(value.id,value.name,value.host,value.port,value.username,old?.password.orEmpty(),old?.privateKeyPem.orEmpty(),
                    old?.keyPassphrase.orEmpty(),value.defaultWorkDir,old?.isDefault?:false,old?.enabled?:false,value.useCloudflareAccess,
                    old?.cfAccessClientId.orEmpty(),old?.cfAccessClientSecret.orEmpty())
            }
        }
        settings=settings.copy(strings=strings.toMap(),booleans=booleans.toMap())
        var after=before.copy(settings=settings,mcp=mcp,ssh=ssh,language=language)
        val oldTargets=before.serviceBindings()
        val newTargets=after.serviceBindings()
        if(!secretScope)for(target in inlineCredentialTargets(before)) {
            if(target in newTargets && oldTargets[target]!=newTargets[target])conflict(target,ConfigurationSyncProjectionReason.LOCAL_CREDENTIALS)
        }
        if(secretScope) {
            val incoming=merged.rows.filter{it.key.kind.scope==ConfigurationSyncScope.SECRETS}
            for(row in incoming) {
                val target=ConfigurationSyncBindings.target(row.key)
                val actual=newTargets[target]?:conflict(target,ConfigurationSyncProjectionReason.MISSING_TARGET)
                val proof=row.targetBinding?:conflict(target,ConfigurationSyncProjectionReason.MISSING_BINDING)
                if(actual!=proof)conflict(target,ConfigurationSyncProjectionReason.DIFFERENT_SERVICE)
            }
            fun privateRow(kind:ConfigurationSyncKind,id:String)=rows[key(kind,id)]?.value?.jsonObject
            fun restoredUrl(target:ConfigurationSyncKey,current:String,original:String):String {
                if(ConfigurationSyncPolicy.endpoint(current)!=ConfigurationSyncPolicy.endpoint(original))conflict(target,ConfigurationSyncProjectionReason.DIFFERENT_SERVICE)
                return original
            }
            for((id,value) in nextProviders.toMap()) {
                val obj=value.jsonObject.toMutableMap();val original=privateRow(ConfigurationSyncKind.PROVIDER_PRIVATE,id)
                obj["apiKeysRaw"]=JsonPrimitive("")
                for(field in setOf("customHeadersJson","extraBodyJson","customAuthPrefix"))obj[field]=original?.get(field)?:JsonPrimitive(if(field=="customAuthPrefix")"" else "{}")
                for(field in setOf("baseUrl","modelsEndpointUrl")) {
                    val current=ConfigurationSyncPolicy.endpoint(obj.getValue(field).jsonPrimitive.content)
                    obj[field]=JsonPrimitive(original?.get(field)?.jsonPrimitive?.content?.let{restoredUrl(key(ConfigurationSyncKind.PROVIDER,id),current,it)}?:current)
                }
                obj["proxy"]=JsonObject(obj.getValue("proxy").jsonObject-setOf("username","password"));nextProviders[id]=JsonObject(obj)
            }
            if(nextProviders.isNotEmpty() || "provider_configs_json" in strings)strings["provider_configs_json"]=JsonObject(nextProviders).toString()
            for((name,fields) in mapOf("voice_settings_json" to ConfigurationSyncPolicy.voiceSecrets,"search_settings_json" to ConfigurationSyncPolicy.searchSecrets)) {
                val original=privateRow(ConfigurationSyncKind.PREFERENCE_PRIVATE,name)
                val obj=(objectFrom(strings[name])-fields.keys).toMutableMap()
                for(field in ConfigurationSyncPolicy.preferenceUrls[name].orEmpty()) {
                    val current=obj[field]?.jsonPrimitive?.content?:ConfigurationSyncBindings.defaultPreferences().first{it.key.id==name}.value.jsonObject.getValue(field).jsonPrimitive.content
                    val clean=ConfigurationSyncPolicy.endpoint(current)
                    original?.get(field)?.jsonPrimitive?.content?.let{obj[field]=JsonPrimitive(restoredUrl(key(ConfigurationSyncKind.PREFERENCE,name),clean,it))}
                        ?:run{if(field in obj)obj[field]=JsonPrimitive(clean)}
                }
                if(obj.isNotEmpty() || name in strings)strings[name]=JsonObject(obj).toString()
            }
            mcp=mcp.map{m->val protectedValues=privateRow(ConfigurationSyncKind.MCP_PRIVATE,m.id)
                val endpoint=if(m.transport=="SSH_STDIO")protectedValues?.get("endpoint")?.jsonPrimitive?.content.orEmpty()
                    else {val clean=ConfigurationSyncPolicy.endpoint(m.endpoint);protectedValues?.get("endpoint")?.jsonPrimitive?.content?.let{restoredUrl(key(ConfigurationSyncKind.MCP,m.id),clean,it)}?:clean}
                m.copy(endpoint=endpoint,headersJson=protectedValues?.get("headersJson")?.jsonPrimitive?.content?:"{}",enabled=m.enabled && endpoint.isNotEmpty())}
            ssh=ssh.map{s->val protectedValues=privateRow(ConfigurationSyncKind.SSH_PRIVATE,s.id)
                fun text(field:String)=protectedValues?.get(field)?.jsonPrimitive?.content.orEmpty()
                s.copy(password=text("password"),privateKeyPem=text("privateKeyPem"),keyPassphrase=text("keyPassphrase"),
                    cfAccessClientId=text("cfAccessClientId"),cfAccessClientSecret=text("cfAccessClientSecret"))}
            val knownProviderIds=oldProviders.keys+nextProviders.keys;val knownSshIds=before.ssh.map{it.id}+ssh.map{it.id}
            val managed=(ConfigurationSyncPolicy.voiceSecrets.values+ConfigurationSyncPolicy.searchSecrets.values+ConfigurationSyncPolicy.independentVoiceSecrets+
                knownProviderIds.map{"api_key_$it"}+knownSshIds.flatMap{listOf("ssh_pwd_$it","ssh_key_$it")}).toSet()
            val secrets=(settings.secrets-managed)+incoming.filter{it.key.kind==ConfigurationSyncKind.SECRET}.associate{it.key.id to it.value.jsonPrimitive.content}
            val proxies=(settings.proxySecrets.orEmpty()-knownProviderIds)+incoming.filter{it.key.kind==ConfigurationSyncKind.PROXY}
                .associate{it.key.id to json.decodeFromJsonElement<com.forgemind.app.data.prefs.ProviderProxyCredential>(it.value)}
            settings=settings.copy(strings=strings.toMap(),secrets=secrets,proxySecrets=proxies)
            after=after.copy(settings=settings,mcp=mcp,ssh=ssh)
        }
        // Runtime cache belongs to the exact old transport identity, never to a newly synchronized server.
        after=after.copy(mcp=after.mcp.map{m->val target=key(ConfigurationSyncKind.MCP,m.id);val old=before.mcp.firstOrNull{it.id==m.id}
            if(oldTargets[target]==newTargets[target] && old!=null && old.endpoint==m.endpoint && old.headersJson==m.headersJson)m
            else m.copy(cachedToolsJson="[]",lastConnectedAt=null,lastError=null)})
        val active=after.settings.strings["active_provider"]
        if(active!=null && active !in nextProviders && ProviderType.findById(active)==null)
            conflict(key(ConfigurationSyncKind.PROVIDER,active),ConfigurationSyncProjectionReason.MISSING_TARGET)
        // Hydrated presence is live planning evidence, never an expected value in a persisted store.
        after=after.copy(credentialTargets=emptySet())
        after.validate()
        val actual=after.wireState().index()
        val expected=merged.rows.filter{it.key.kind.scope in scopes}.associate{it.key to ConfigurationSyncCodec.hash(it)}
        check(actual==expected){"Native configuration projection does not reproduce the selected wire scopes"}
        return ConfigurationSyncProjection(before.fingerprint(),after)
    }
}
