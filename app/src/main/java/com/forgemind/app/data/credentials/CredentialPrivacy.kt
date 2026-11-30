package com.forgemind.app.data.credentials

import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.serialization.json.*

/** Process-local observation protection; never a persisted or model-readable secret cache. */
object CredentialPrivacy {
    private val scopes=ConcurrentHashMap<String,CopyOnWriteArraySet<String>>()
    fun app(packageName: String) = "app:$packageName"
    fun web(origin: String) = "web:$origin"
    fun protect(scope: String,value: String) {
        require(value.isNotEmpty())
        val set=scopes.getOrPut(scope) { CopyOnWriteArraySet() }
        set+=value
        set+=URLEncoder.encode(value,"UTF-8")
        set+=JsonPrimitive(value).toString().removeSurrounding("\"")
        set+=Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))
    }
    fun containsEverywhere(text: String) = scopes.keys.any { contains(it,text) }
    fun active(scope: String) = !scopes[scope].isNullOrEmpty()
    fun contains(scope: String,text: String) = scopes[scope].orEmpty().any { it.isNotEmpty() && text.contains(it) }
    fun redact(scope: String,text: String): String = scopes[scope].orEmpty().filter { it.isNotEmpty() }
        .sortedByDescending { it.length }.fold(text) { result,value -> result.replace(value,"[credential]") }
    fun observationEverywhere(text: String): String = scopes.keys.fold(text) { out,scope -> observation(scope,out) }
    fun redactEverywhere(text: String): String = scopes.keys.fold(text) { out,scope -> redact(scope,out) }
    fun persistedUrl(url: String): String = if(scopes.keys.any { contains(it,url) })
        runCatching { CredentialPolicy.pageOrigin(url) }.getOrDefault("about:blank") else url
    fun observation(scope: String,text: String): String {
        fun clean(element: JsonElement): JsonElement = when(element) {
            is JsonObject -> JsonObject(element.entries.associate { redact(scope,it.key) to clean(it.value) })
            is JsonArray -> JsonArray(element.map(::clean))
            is JsonPrimitive -> if(element.isString) JsonPrimitive(redact(scope,element.content)) else element
        }
        val parsed=runCatching { Json.parseToJsonElement(text) }.getOrNull()
        return if(parsed is JsonObject || parsed is JsonArray) clean(parsed).toString() else redact(scope,text)
    }
}
