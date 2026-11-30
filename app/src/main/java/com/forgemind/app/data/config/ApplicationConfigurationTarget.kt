package com.forgemind.app.data.config

import android.content.Context
import com.forgemind.app.data.credentials.CredentialVault
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.data.skills.SkillRepository
import com.forgemind.app.i18n.LocaleHelper
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.db.SshProfileEntity

/** Shared application settings behavior. Native connections are supplied by the owning recovery phase. */
abstract class ApplicationConfigurationTarget(protected val context:Context,
    protected val settings:SettingsRepository,protected val credentials:CredentialVault,protected val skills:SkillRepository):ConfigurationTarget {
    protected abstract suspend fun connections():Pair<List<McpServerEntity>,List<SshProfileEntity>>
    protected abstract suspend fun replaceConnections(document:ConfigurationDocument)
    override suspend fun snapshot():ConfigurationDocument {
        val (mcp,ssh)=connections()
        return ConfigurationDocument(settings=settings.exportPortableSettings(),mcpServers=mcp,sshProfiles=ssh,
            language=LocaleHelper.recoveryLanguage(context),credentials=credentials.ownerExport(),
            skills=skills.ownerExport(),edgeMirror=settings.configurationEdgeMirror())
    }
    override fun validate(document:ConfigurationDocument){ConfigurationDocuments.validate(document);settings.validatePortableSettings(document.settings)}
    override fun desired(imported:ConfigurationDocument,before:ConfigurationDocument):ConfigurationDocument {
        val desired=ConfigurationDocuments.desired(imported,before)
        val ordinary=desired.settings.strings.toMutableMap();val fallback=linkedMapOf<String,String>()
        fun sanitize(name:String,fields:Map<String,String>) {
            val raw=ordinary[name]?:return
            val obj=ConfigurationDocuments.json.parseToJsonElement(raw).jsonObject.toMutableMap()
            fields.forEach{(field,key)->
                obj[field]?.jsonPrimitive?.content?.takeIf{it.isNotBlank()}?.let{fallback[key]=it}
                if(field in obj)obj[field]=JsonPrimitive("")
            };ordinary[name]=JsonObject(obj).toString()
        }
        ordinary["provider_configs_json"]?.let{raw->
            val providers=ConfigurationDocuments.json.parseToJsonElement(raw).jsonObject.mapValues{(id,value)->
                val obj=value.jsonObject.toMutableMap()
                obj["apiKeysRaw"]?.jsonPrimitive?.content?.takeIf{it.isNotBlank()}?.let{fallback["api_key_$id"]=it}
                if("apiKeysRaw" in obj)obj["apiKeysRaw"]=JsonPrimitive("")
                JsonObject(obj)
            };ordinary["provider_configs_json"]=JsonObject(providers).toString()
        }
        sanitize("voice_settings_json",mapOf("sttApiKey" to "voice_stt_key","xttsCfClientId" to "xtts_cf_id",
            "xttsCfClientSecret" to "xtts_cf_secret","xttsBearerToken" to "xtts_bearer","xttsExternalBearerToken" to "xtts_ext_bearer","openAiTtsKey" to "openai_tts_key"))
        sanitize("search_settings_json",mapOf("tavilyApiKey" to "search_tavily","braveApiKey" to "search_brave","googleCseKey" to "search_gcse"))
        sanitize("mcp_host_settings_json",mapOf("authToken" to "mcp_host_token"))
        val incoming=desired.settings.secrets.toMutableMap()
        if(incoming["mcp_host_token"].isNullOrBlank() && fallback["mcp_host_token"].isNullOrBlank())incoming["mcp_host_token"]=SettingsRepository.generateRandomToken()
        val secrets=settings.protectedSecrets.plannedReplacement(incoming,fallback)
        return desired.copy(settings=desired.settings.copy(strings=ordinary,secrets=secrets))
    }
    override suspend fun apply(part:ConfigurationPart,document:ConfigurationDocument) {
        when(part) {
            ConfigurationPart.CONNECTIONS->replaceConnections(document)
            ConfigurationPart.PROXY->settings.restoreConfigurationProxy(requireNotNull(document.settings.proxySecrets))
            ConfigurationPart.SECRETS->settings.restoreConfigurationSecrets(document.settings.secrets)
            ConfigurationPart.PREFERENCES->settings.restoreConfigurationPreferences(document.settings)
            ConfigurationPart.EDGE_MIRROR->settings.restoreConfigurationEdgeMirror(document.edgeMirror)
            ConfigurationPart.CREDENTIALS->credentials.ownerRestore(requireNotNull(document.credentials))
            ConfigurationPart.SKILLS->skills.ownerRestore(requireNotNull(document.skills),restoreTrust=true)
            ConfigurationPart.LANGUAGE->LocaleHelper.restoreRecoveryLanguage(context,document.language)
        }
    }
    override suspend fun matches(part:ConfigurationPart,document:ConfigurationDocument):Boolean {
        val current=snapshot();val a=current.settings;val b=document.settings
        return when(part) {
            ConfigurationPart.CONNECTIONS->current.mcpServers.sortedBy{it.id}==document.mcpServers.sortedBy{it.id} && current.sshProfiles.sortedBy{it.id}==document.sshProfiles.sortedBy{it.id}
            ConfigurationPart.PROXY->a.proxySecrets==b.proxySecrets
            ConfigurationPart.SECRETS->settings.protectedSecrets.recoveryMatches(b.secrets,a.secrets)
            ConfigurationPart.PREFERENCES->a.copy(secrets=emptyMap(),proxySecrets=null)==b.copy(secrets=emptyMap(),proxySecrets=null)
            ConfigurationPart.EDGE_MIRROR->current.edgeMirror==document.edgeMirror
            ConfigurationPart.CREDENTIALS->current.credentials?.sortedBy{it.id}==document.credentials?.sortedBy{it.id}
            ConfigurationPart.SKILLS->current.skills?.sortedBy{it.id}==document.skills?.sortedBy{it.id}
            ConfigurationPart.LANGUAGE->current.language==document.language
        }
    }
}
