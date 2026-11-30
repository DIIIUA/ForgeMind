package com.forgemind.app.data.prefs

import com.forgemind.app.data.credentials.CredentialBackend
import com.forgemind.app.data.model.ProviderProxyConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class ProviderProxyCredential(val username: String,val password: String) {
    override fun toString()="ProviderProxyCredential([redacted])"
}
/** Dedicated encrypted backend. Never stored in DataStore or the legacy plaintext fallback. */
class ProviderProxySecrets(private val backend: CredentialBackend) {
    private val lock=Any();private val json=Json { encodeDefaults=true;ignoreUnknownKeys=false }
    private fun read(): Map<String,ProviderProxyCredential> = try {
        backend.read()?.let { json.decodeFromString<Map<String,ProviderProxyCredential>>(it) }.orEmpty().also(::validate)
    } catch(_: Exception) { error("Proxy credential storage unavailable") }
    fun validate(value: Map<String,ProviderProxyCredential>) {
        require(value.size<=500 && value.keys.all { it.isNotBlank() && it.length<=256 })
        value.values.forEach {
            require(it.username.isNotBlank() && it.username.length<=4096 && ':' !in it.username && it.username.none(Char::isISOControl) &&
                it.password.length<=4096 && it.password.none(Char::isISOControl)) { "Invalid proxy credentials" }
        }
    }
    fun snapshot(): Map<String,ProviderProxyCredential> = synchronized(lock) { read() }
    fun put(id: String,value: ProviderProxyCredential?) = synchronized(lock) {
        val all=read().toMutableMap();if(value==null) all.remove(id) else all[id]=value
        write(all)
    }
    fun remove(ids: Set<String>) = synchronized(lock) { write(read()-ids) }
    fun replace(value: Map<String,ProviderProxyCredential>) = synchronized(lock) { write(value) }
    private fun write(value: Map<String,ProviderProxyCredential>) {
        validate(value)
        try { backend.write(json.encodeToString(value)) } catch(_: Exception) { error("Proxy credential storage write failed") }
    }
    fun hydrateAll(configs: Map<String,com.forgemind.app.data.model.ProviderConfig>): Map<String,com.forgemind.app.data.model.ProviderConfig> {
        val all=if(configs.values.any { it.proxy.authEnabled }) runCatching { snapshot() }.getOrNull() else emptyMap()
        return configs.mapValues { (id,cfg) ->
            val secret=all?.get(id)
            cfg.copy(proxy=if(!cfg.proxy.authEnabled) cfg.proxy.withoutSecrets() else cfg.proxy.copy(
                username=secret?.username.orEmpty(),password=secret?.password.orEmpty(),credentialsAvailable=secret!=null))
        }
    }
    fun hydrate(id: String,proxy: ProviderProxyConfig): ProviderProxyConfig {
        if(!proxy.authEnabled) return proxy.withoutSecrets()
        val credential=runCatching { snapshot()[id] }.getOrNull()
        return proxy.copy(username=credential?.username.orEmpty(),password=credential?.password.orEmpty(),credentialsAvailable=credential!=null)
    }
}
