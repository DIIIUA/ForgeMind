package com.forgemind.app.data.config

import com.forgemind.app.data.archive.PortableSettings
import com.forgemind.app.data.archive.SettingsBackupCipher
import com.forgemind.app.data.credentials.CredentialPolicy
import com.forgemind.app.data.credentials.CredentialRecord
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.db.SshProfileEntity
import com.forgemind.app.data.skills.SkillPolicy
import com.forgemind.app.data.skills.SkillRecord
import com.forgemind.app.i18n.AppLanguage
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Same wire fields as encrypted settings versions 1..4. Never expose this through agent tools. */
@Serializable
data class ConfigurationDocument(val version:Int=4,val settings:PortableSettings,
    val mcpServers:List<McpServerEntity>,val sshProfiles:List<SshProfileEntity>,val language:String,
    val credentials:List<CredentialRecord>?=null,val skills:List<SkillRecord>?=null,
    val edgeMirror:String?=null) {
    override fun toString()="ConfigurationDocument(version=$version, values=redacted)"
}
data class ConfigurationReview(val providers:Int,val mcp:Int,val ssh:Int,val credentials:Int?,val skills:Int?,val language:String)
class ConfigurationPreview internal constructor(private var document:ConfigurationDocument?,private var source:ByteArray?,
    private var writer:SettingsBackupCipher.Writer?=null):Closeable {
    val review:ConfigurationReview get()=requireNotNull(document).let{doc->ConfigurationReview(
        doc.settings.secrets.keys.count{it.startsWith("api_key_")},doc.mcpServers.size,doc.sshProfiles.size,
        doc.credentials?.size,doc.skills?.size,AppLanguage.fromCode(doc.language).displayName)}
    internal fun value()=checkNotNull(document){"Settings preview was closed"}
    internal fun encrypted()=checkNotNull(source){"Settings preview was closed"}.copyOf()
    internal fun ownerCopies(id:String,binding:ConfigurationBinding,before:ConfigurationDocument,after:ConfigurationDocument):ConfigurationOwnerCopies {
        val current=checkNotNull(writer){"An authenticated settings preview is required for independent snapshots"}
        writer=null
        return current.use{ConfigurationOwnerCopies.seal(id,binding,before,after,it)}
    }
    override fun close(){document=null;source?.fill(0);source=null;writer?.close();writer=null}
    override fun toString()="ConfigurationPreview(values=redacted)"
}
object ConfigurationDocuments {
    internal val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    internal fun utf8(value:String):ByteArray {
        val encoded=Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .encode(java.nio.CharBuffer.wrap(value))
        return ByteArray(encoded.remaining()).also{encoded.get(it)}
    }
    fun encode(value:ConfigurationDocument)=utf8(json.encodeToString(value))
    fun decode(bytes:ByteArray):ConfigurationDocument=try {
        val text=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        val element=json.parseToJsonElement(text)
        val document=if(element is JsonObject && element["kind"]?.jsonPrimitive?.content=="forgemind-configuration-snapshot") {
            json.decodeFromString<ConfigurationOwnerSnapshot>(text).also{it.validate()}.document
        }else json.decodeFromString<ConfigurationDocument>(text)
        document.also(::validate)
    }catch(_:Exception){throw IllegalArgumentException("Invalid configuration document")}
    fun validate(doc:ConfigurationDocument) {
        require(doc.version in 1..4)
        require(doc.mcpServers.size<=1000 && doc.sshProfiles.size<=1000)
        require(doc.mcpServers.all{it.id.isNotBlank()} && doc.mcpServers.distinctBy{it.id}.size==doc.mcpServers.size)
        require(doc.sshProfiles.all{it.id.isNotBlank() && it.port in 1..65535} && doc.sshProfiles.distinctBy{it.id}.size==doc.sshProfiles.size)
        doc.credentials?.let(CredentialPolicy::validateAll);doc.skills?.let(SkillPolicy::validateAll)
    }
    fun preview(encrypted:ByteArray,password:CharArray,validateSettings:(PortableSettings)->Unit):ConfigurationPreview {
        val plain=SettingsBackupCipher.decrypt(encrypted,password)
        val doc=try{decode(plain)}finally{plain.fill(0)}
        try{validateSettings(doc.settings)}catch(_:Exception){throw IllegalArgumentException("Invalid configuration settings")}
        return ConfigurationPreview(doc,encrypted.copyOf(),SettingsBackupCipher.writer(password))
    }
    /** Compute once, then encrypt the exact desired outcome. Retrying must not increment skill revisions again. */
    fun desired(imported:ConfigurationDocument,before:ConfigurationDocument):ConfigurationDocument {
        validate(imported);validate(before)
        return imported.copy(version=4,
            settings=imported.settings.copy(strings=imported.settings.strings-setOf("saf_tree_uri","active_session_id"),
                proxySecrets=imported.settings.proxySecrets?:before.settings.proxySecrets),
            language=AppLanguage.fromCode(imported.language).code,
            edgeMirror=imported.settings.strings["edge_workspace_config_json"],
            credentials=imported.credentials?:before.credentials,
            skills=imported.skills?.map{it.copy(approvedDigest=null,enabled=false,granted=emptyList(),revision=Math.addExact(it.revision,1))}?:before.skills)
    }
}
