package com.forgemind.app.data.model

import java.net.IDN
import java.net.URI
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
enum class ProviderProxyMode { SYSTEM, DIRECT, HTTP, SOCKS5 }
@Serializable
data class ProviderProxyConfig(val mode: ProviderProxyMode=ProviderProxyMode.SYSTEM,
    val host: String="",val port: Int=8080,val authEnabled: Boolean=false,
    val username: String="",val password: String="",
    @Transient val credentialsAvailable: Boolean=true) {
    override fun toString()="ProviderProxyConfig(mode=$mode, host=$host, port=$port, authEnabled=$authEnabled, credentials=[redacted])"
    fun normalized(): ProviderProxyConfig = copy(host=if(host.isBlank()) "" else normalizeHost(host))
    fun withoutSecrets() = copy(username="",password="",credentialsAvailable=true)
    fun validate(requireCredentials: Boolean=true) {
        if(mode in setOf(ProviderProxyMode.HTTP,ProviderProxyMode.SOCKS5)) {
            require(host.isNotBlank() && host==normalizeHost(host) && port in 1..65535) { "Use a proxy host and port from 1 to 65535" }
        }
        require(!authEnabled || mode==ProviderProxyMode.HTTP) { "Authentication is supported for HTTP proxies" }
        require(username.length<=4096 && password.length<=4096 && ':' !in username && username.none(Char::isISOControl) && password.none(Char::isISOControl)) { "Invalid proxy credentials" }
        if(authEnabled && requireCredentials) check(credentialsAvailable && username.isNotBlank()) { "Proxy credentials are unavailable; reopen provider settings" }
    }
    companion object {
        fun normalizeHost(raw: String): String {
            val value=raw.trim().removeSurrounding("[","]")
            require(value.isNotEmpty() && value.length<=253 && value.none { it.isWhitespace() || it.isISOControl() || it in "/\\@?#" }) { "Use a host only, without URL, path or credentials" }
            if(':' in value) {
                val uri=URI("http://[$value]")
                require(uri.host!=null && uri.port==-1 && uri.userInfo==null) { "Invalid IPv6 proxy host" }
                return value.lowercase()
            }
            require(value.none { it in "[]:" })
            return IDN.toASCII(value,IDN.USE_STD3_ASCII_RULES).lowercase()
        }
    }
}
