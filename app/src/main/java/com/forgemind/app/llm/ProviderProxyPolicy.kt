package com.forgemind.app.llm

import com.forgemind.app.data.model.*
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.MessageDigest
import java.security.SecureRandom
import okhttp3.*

/** Provider-local routing only. An explicit proxy never falls back to direct or a global authenticator. */
object ProviderProxyPolicy {
    private val cacheSalt=ByteArray(32).also { SecureRandom().nextBytes(it) }
    fun cacheIdentity(config: ProviderConfig): String {
        val p=config.proxy
        val digest=MessageDigest.getInstance("SHA-256");digest.update(cacheSalt)
        listOf(config.providerId,p.mode.name,p.host,p.port.toString(),p.authEnabled.toString(),p.username,p.password,p.credentialsAvailable.toString())
            .forEach { value -> val bytes=value.toByteArray(Charsets.UTF_8);digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array());digest.update(bytes) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    fun sensitiveValues(proxy: ProviderProxyConfig): List<String> = buildSet {
        add(proxy.username);add(proxy.password)
        if(proxy.authEnabled) for(charset in listOf(Charsets.ISO_8859_1,Charsets.UTF_8)) {
            val header=Credentials.basic(proxy.username,proxy.password,charset);add(header);add(header.removePrefix("Basic "))
        }
    }.filter { it.isNotBlank() }.flatMap { listOf(it,java.net.URLEncoder.encode(it,"UTF-8")) }.distinct().sortedByDescending { it.length }
    fun redact(proxy: ProviderProxyConfig,text: String)=sensitiveValues(proxy).fold(text) { out,secret -> out.replace(secret,"[redacted]") }
    val removeOriginProxyCredentials=Interceptor { chain ->
        val request=chain.request()
        val httpProxy=chain.connection()?.route()?.proxy?.type()==Proxy.Type.HTTP
        chain.proceed(if(request.isHttps || !httpProxy) request.newBuilder().removeHeader("Proxy-Authorization").build() else request)
    }
    fun apply(builder: OkHttpClient.Builder,proxy: ProviderProxyConfig) {
        proxy.validate()
        if(proxy.mode==ProviderProxyMode.SYSTEM) return
        builder.proxyAuthenticator(Authenticator.NONE)
        if(removeOriginProxyCredentials !in builder.networkInterceptors()) builder.addNetworkInterceptor(removeOriginProxyCredentials)
        when(proxy.mode) {
            ProviderProxyMode.SYSTEM -> Unit
            ProviderProxyMode.DIRECT -> builder.proxy(Proxy.NO_PROXY)
            ProviderProxyMode.HTTP,ProviderProxyMode.SOCKS5 -> {
                val target=Proxy(if(proxy.mode==ProviderProxyMode.HTTP) Proxy.Type.HTTP else Proxy.Type.SOCKS,
                    InetSocketAddress.createUnresolved(proxy.host,proxy.port))
                builder.proxy(target).dns(Dns.SYSTEM)
                if(proxy.authEnabled) builder.proxyAuthenticator(Authenticator { route,response ->
                    if(response.code!=407 || route?.proxy!=target || response.request.header("Proxy-Authorization")!=null) null
                    else {
                        val basic=response.challenges().firstOrNull { it.scheme.equals("Basic",true) }
                        val preemptive=response.challenges().any { it.scheme.equals("OkHttp-Preemptive",true) }
                        val ascii=(proxy.username+proxy.password).all { it.code in 32..126 }
                        val credential=when {
                            basic!=null -> Credentials.basic(proxy.username,proxy.password,basic.charset)
                            preemptive && ascii -> Credentials.basic(proxy.username,proxy.password)
                            else -> null
                        }
                        credential?.let { response.request.newBuilder().header("Proxy-Authorization",it).build() }
                    }
                })
            }
        }
    }
}
