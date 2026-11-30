package com.forgemind.app.data.credentials

import java.net.URI
import kotlinx.serialization.Serializable

@Serializable
data class CredentialRecord(val id: String, val label: String, val fields: Map<String,String>,
    val apps: Set<String> = emptySet(), val origins: Set<String> = emptySet(),
    val revision: Long = 1, val updatedAt: Long = System.currentTimeMillis()) {
    override fun toString() = "CredentialRecord(id=$id, values=[redacted])"
    fun metadata() = CredentialMetadata(id,label,fields.keys.sorted(),apps,origins,revision,updatedAt)
}

@Serializable
data class CredentialMetadata(val id: String, val label: String, val fields: List<String>,
    val apps: Set<String>, val origins: Set<String>, val revision: Long, val updatedAt: Long)

sealed interface CredentialTarget {
    data class App(val packageName: String): CredentialTarget
    data class Web(val origin: String): CredentialTarget
}

object CredentialPolicy {
    const val MAX_RECORDS = 200
    fun origin(raw: String): String {
        val uri=URI(raw.trim())
        require(uri.scheme?.lowercase() in setOf("https","http") && !uri.host.isNullOrBlank() &&
            uri.userInfo==null && uri.query==null && uri.fragment==null && uri.path.orEmpty() in setOf("","/")) {
            "Use an exact http(s) origin without path, user info, query or fragment"
        }
        val scheme=uri.scheme.lowercase();val host=uri.host.lowercase()
        require(uri.port in -1..65535 && uri.port!=0)
        val default=(scheme=="https" && uri.port==443)||(scheme=="http" && uri.port==80)
        return "$scheme://$host"+if(uri.port==-1 || default) "" else ":${uri.port}"
    }
    fun pageOrigin(url: String): String {
        val uri=URI(url)
        require(uri.scheme?.lowercase() in setOf("http","https") && !uri.host.isNullOrBlank() && uri.userInfo==null)
        val host=uri.host
        return origin("${uri.scheme}://$host"+if(uri.port==-1) "" else ":${uri.port}")
    }
    fun validate(record: CredentialRecord) {
        require(record.id.matches(Regex("[A-Za-z0-9_.-]{1,128}")) && record.label.isNotBlank() && record.label.length<=160)
        require(record.revision>0 && record.fields.size in 1..16)
        require(record.fields.all { (name,value) -> name.matches(Regex("[A-Za-z][A-Za-z0-9_.-]{0,63}")) && value.isNotEmpty() && value.length<=65536 })
        require(record.apps.size+record.origins.size in 1..32) { "Allow at least one exact application or web origin" }
        require(record.apps.all { it.matches(Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*")) })
        require(record.origins.all { origin(it)==it }) { "Origins must be normalized" }
    }
    fun validateAll(records: List<CredentialRecord>) {
        require(records.size<=MAX_RECORDS && records.map { it.id }.distinct().size==records.size)
        require(records.sumOf { r -> r.fields.values.sumOf { it.length.toLong() } } <= 4L*1024*1024) { "Credential storage is too large" }
        records.forEach(::validate)
    }
    fun allows(record: CredentialRecord,target: CredentialTarget) = when(target) {
        is CredentialTarget.App -> target.packageName in record.apps
        is CredentialTarget.Web -> runCatching { origin(target.origin) in record.origins }.getOrDefault(false)
    }
}
