package com.forgemind.app.voice.realtime

import com.forgemind.app.data.model.*
import com.forgemind.app.llm.ProviderProxyPolicy
import com.forgemind.app.llm.cancelCallWithCoroutine
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class VoiceCatalogOption(val id: String, val name: String = id, val description: String = "",
    val gender: String = "", val pitch: String = "", val sttTransport: SpeechTransport? = null,
    val ttsInfo: com.forgemind.app.voice.OpenRouterTtsInfo? = null) {
    fun matches(query: String): Boolean = query.trim().split(Regex("\\s+")).all { term ->
        listOf(id, name, description, gender, pitch).any { it.contains(term, ignoreCase = true) }
    }
}
enum class VoiceCatalogSource { API, BUILTIN, UNAVAILABLE }
data class VoiceCatalogList(val options: List<VoiceCatalogOption> = emptyList(),
    val source: VoiceCatalogSource = VoiceCatalogSource.UNAVAILABLE, val issue: String? = null,
    val complete: Boolean = true)
data class RealtimeCatalogState(val target: String = "", val loading: Boolean = false,
    val models: VoiceCatalogList = VoiceCatalogList(), val voices: VoiceCatalogList = VoiceCatalogList())

/** Catalogs are public metadata, kept in memory only. No logging/interceptor or stored credential copies. */
class RealtimeVoiceCatalog {
    suspend fun load(profile: RealtimeVoiceProfile, config: ProviderConfig): Pair<VoiceCatalogList, VoiceCatalogList> = withContext(Dispatchers.IO) {
        profile.validateAddress()
        val client = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS).retryOnConnectionFailure(false)
            .followRedirects(false).followSslRedirects(false)
            .also { ProviderProxyPolicy.apply(it, config.proxy.normalized()) }.build()
        try {
            supervisorScope {
                val models = async { fetch(client, profile, config, voices = false) }
                val voices = async { fetch(client, profile, config, voices = true) }
                models.await() to voices.await()
            }
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    private suspend fun fetch(client: OkHttpClient, profile: RealtimeVoiceProfile, config: ProviderConfig,
        voices: Boolean): VoiceCatalogList {
        val fallback = if (voices) initialVoices(profile) else VoiceCatalogList()
        if (isOpenRouter(profile) && profile.protocol != RealtimeVoiceProtocol.OPENAI_REALTIME)
            return VoiceCatalogList(issue = "openrouter_protocol")
        var collected = linkedMapOf<String, VoiceCatalogOption>()
        try {
            val urls = catalogUrls(profile, config, voices)
            if (urls.isEmpty()) return fallback
            if (profile.auth == RealtimeVoiceAuth.GOOGLE_EPHEMERAL) return fallback.copy(issue = "ephemeral")
            return withTimeout(60_000L) {
                var first: JsonElement? = null
                var currentUrl = urls.first()
                for (url in urls) {
                    try { first = get(client, profile, config, url); currentUrl = url; break }
                    catch (e: CatalogFailure) { if (e.code !in setOf("http_404", "http_405", "http_501") || url == urls.last()) throw e }
                }
                val seen = mutableSetOf(currentUrl)
                var body = first ?: throw CatalogFailure("empty")
                repeat(100) {
                    val page = if (isOpenRouter(profile) && (if (voices) profile.voicesCatalogUrl else profile.modelsCatalogUrl).isBlank())
                        parseOpenRouter(body, voices, profile.model) else parsePage(body, profile.protocol, voices)
                    page.forEach { collected[it.id] = it }
                    if (collected.size > 100_000) throw CatalogFailure("partial")
                    val next = nextUrl(body, currentUrl, profile.protocol, voices)
                    if (next == null) return@withTimeout VoiceCatalogList(collected.values.toList(), VoiceCatalogSource.API)
                    if (!seen.add(next)) throw CatalogFailure("partial")
                    currentUrl = next
                    body = get(client, profile, config, currentUrl)
                }
                throw CatalogFailure("partial")
            }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            return if (collected.isEmpty()) fallback.copy(issue = "timeout")
                else VoiceCatalogList(collected.values.toList(), VoiceCatalogSource.API, "timeout", complete = false)
        } catch (ce: CancellationException) { throw ce }
        catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val code = (e as? CatalogFailure)?.code ?: "unavailable"
            return if (collected.isEmpty()) fallback.copy(issue = code)
                else VoiceCatalogList(collected.values.toList(), VoiceCatalogSource.API, code, complete = false)
        }
    }

    private suspend fun get(client: OkHttpClient, profile: RealtimeVoiceProfile, config: ProviderConfig, url: String): JsonElement {
        val request = request(profile, config, url)
        val call = client.newCall(request)
        val hook = cancelCallWithCoroutine(call)
        try {
            return call.execute().use { response ->
                if (!response.isSuccessful) throw CatalogFailure("http_${response.code}")
                val source = response.body?.source() ?: throw CatalogFailure("empty")
                source.request(4L * 1024 * 1024 + 1)
                if (source.buffer.size > 4L * 1024 * 1024) throw CatalogFailure("too_large")
                Json.parseToJsonElement(source.buffer.readUtf8())
            }
        } finally { hook.dispose() }
    }

    private class CatalogFailure(val code: String) : Exception(code)

    companion object {
        /** A digest prevents keys/custom headers from becoming UI state or cache labels. */
        fun target(profile: RealtimeVoiceProfile, config: ProviderConfig?): String {
            val source = listOf(profile.protocol.name, profile.endpoint, profile.connectionId, profile.auth.name,
                profile.authHeader, profile.modelsCatalogUrl, profile.voicesCatalogUrl,
                if (isOpenRouter(profile)) profile.model else if (profile.protocol == RealtimeVoiceProtocol.GEMINI_LIVE) extendedGemini(profile.model).toString() else "",
                config?.apiKeysRaw.orEmpty(), config?.customHeadersJson.orEmpty(), config?.modelsEndpointUrl.orEmpty(),
                config?.proxy.toString()).joinToString("\u0000")
            return MessageDigest.getInstance("SHA-256").digest(source.toByteArray()).joinToString("") { "%02x".format(it) }
        }

        fun extendedGemini(model: String): Boolean = Regex("gemini-(\\d+)", RegexOption.IGNORE_CASE)
            .find(model)?.groupValues?.get(1)?.toIntOrNull()?.let { it >= 4 } == true

        fun initialVoices(profile: RealtimeVoiceProfile): VoiceCatalogList =
            if (isOpenRouter(profile)) VoiceCatalogList() else builtinVoices(profile.protocol)

        fun builtinVoices(protocol: RealtimeVoiceProtocol): VoiceCatalogList {
            val ids = when (protocol) {
                RealtimeVoiceProtocol.GEMINI_LIVE -> "Achernar Achird Algenib Algieba Alnilam Aoede Autonoe Callirrhoe Charon Despina Enceladus Erinome Fenrir Gacrux Iapetus Kore Laomedeia Leda Orus Puck Pulcherrima Rasalgethi Sadachbia Sadaltager Schedar Sulafat Umbriel Vindemiatrix Zephyr Zubenelgenubi"
                RealtimeVoiceProtocol.GROK_VOICE -> "ara eve leo rex sal carina zagan helix orion luna iris altair zenith perseus helios lux kepler rigel cosmo celeste ursa sirius lumen castor naksh atlas aurora liora"
                RealtimeVoiceProtocol.AZURE_REALTIME -> "alloy ash ballad coral echo sage shimmer verse"
                else -> "alloy ash ballad coral echo sage shimmer verse marin cedar"
            }
            val women = setOf("Achernar", "Aoede", "Autonoe", "Callirrhoe", "Despina", "Erinome", "Gacrux", "Kore", "Laomedeia", "Leda", "Pulcherrima", "Sulafat", "Vindemiatrix", "Zephyr")
            return VoiceCatalogList(ids.split(' ').map { VoiceCatalogOption(it, gender =
                if (protocol != RealtimeVoiceProtocol.GEMINI_LIVE) "" else if (it in women) "female" else "male") }, VoiceCatalogSource.BUILTIN)
        }

        fun catalogUrls(profile: RealtimeVoiceProfile, config: ProviderConfig, voices: Boolean): List<String> {
            profile.validateAddress()
            val explicit = if (voices) profile.voicesCatalogUrl else profile.modelsCatalogUrl
            if (explicit.isNotBlank()) return listOf(safeHttp(explicit).toString())
            val socket = safeHttp(profile.endpoint.replaceFirst(Regex("^wss:"), "https:").replaceFirst(Regex("^ws:"), "http:"))
            if (isOpenRouter(profile)) {
                val url = socket.newBuilder().encodedPath("/api/alpha/realtime/models").query(null)
                if (voices) {
                    val parts = profile.model.split('/')
                    if (parts.size != 2 || parts.any { it.isBlank() || it in setOf(".", "..") || it.any(Char::isISOControl) }) return emptyList()
                    parts.forEach { url.addPathSegment(it) }
                }
                return listOf(url.build().toString())
            }
            val basePath = when {
                profile.protocol == RealtimeVoiceProtocol.GEMINI_LIVE && socket.encodedPath.contains("/ws/") -> {
                    val version = Regex("generativelanguage\\.(v\\d+(?:beta|alpha)?)").find(socket.encodedPath)?.groupValues?.get(1) ?: "v1beta"
                    socket.encodedPath.substringBefore("/ws/") + "/$version"
                }
                socket.encodedPath.contains("/realtime") -> socket.encodedPath.substringBeforeLast("/realtime")
                else -> socket.encodedPath.trimEnd('/')
            }
            fun path(suffix: String) = socket.newBuilder().encodedPath(basePath.trimEnd('/') + suffix).query(null).build()
            if (!voices) {
                // A selected text connection may point to another host; never send voice credentials there implicitly.
                if (config.modelsEndpointUrl.isNotBlank()) {
                    val configured = runCatching { safeHttp(config.modelsEndpointUrl) }.getOrNull()
                    if (configured != null && sameOrigin(socket, configured)) return listOf(configured.toString())
                }
                if (profile.protocol == RealtimeVoiceProtocol.AZURE_REALTIME) return listOf(path("/models").newBuilder()
                    .setQueryParameter("api-version", socket.queryParameter("api-version") ?: "2024-10-21").build().toString())
                val url = path("/models").newBuilder()
                if (profile.protocol == RealtimeVoiceProtocol.GEMINI_LIVE) url.setQueryParameter("pageSize", "1000")
                return listOf(url.build().toString())
            }
            return when (profile.protocol) {
                RealtimeVoiceProtocol.GEMINI_LIVE -> if (!extendedGemini(profile.model)) emptyList() else listOf(
                    path("/voices").newBuilder().addQueryParameter("type", "prebuilt").addQueryParameter("type", "replicated")
                        .addQueryParameter("page_size", "1000").build().toString())
                RealtimeVoiceProtocol.GROK_VOICE -> listOf(path("/tts/voices").toString())
                else -> if (socket.host == "api.openai.com") emptyList()
                    else listOf(path("/audio/voices").toString(), path("/voices").toString())
            }
        }

        /** OpenRouter's realtime catalog is separate from its HTTP chat/speech catalogs. */
        fun isOpenRouter(profile: RealtimeVoiceProfile): Boolean = runCatching {
            java.net.URI(profile.endpoint.trim()).host?.lowercase(java.util.Locale.ROOT) in setOf("openrouter.ai", "api.openrouter.ai")
        }.getOrDefault(false)

        fun parseOpenRouter(root: JsonElement, voices: Boolean, selectedModel: String = ""): List<VoiceCatalogOption> {
            val data = (root as? JsonObject)?.get("data") ?: root
            val models = when (data) {
                is JsonArray -> data.filterIsInstance<JsonObject>()
                is JsonObject -> listOf(data)
                else -> throw CatalogFailure("format")
            }
            fun modality(model: JsonObject, key: String) = (model[key] as? JsonArray).orEmpty().mapNotNull {
                (it as? JsonObject)?.text("type") ?: (it as? JsonPrimitive)?.contentOrNull
            }
            fun compatible(model: JsonObject) = "audio" in modality(model,"input_modalities") &&
                "audio" in modality(model,"output_modalities") && (model["endpoints"] as? JsonArray).orEmpty().any {
                    (it as? JsonObject)?.text("event_schema") == "openai_realtime"
                }
            if (!voices) return models.filter(::compatible).mapNotNull { model ->
                val id = model.text("id")
                if (id.isBlank() || id.length > 512 || id.any(Char::isISOControl)) null else
                    VoiceCatalogOption(id, model.text("name", "display_name").ifBlank { id }.take(180), model.text("description").take(400))
            }.distinctBy { it.id }
            val model = models.firstOrNull { it.text("id") == selectedModel && compatible(it) } ?: return emptyList()
            val found = linkedSetOf<String>()
            fun values(value: JsonElement?) {
                val list = when(value) {
                    is JsonArray -> value
                    is JsonObject -> (value["enum"] ?: value["values"]) as? JsonArray
                    else -> null
                }
                list.orEmpty().forEach { item -> (item as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                    ?.takeIf { it.isNotBlank() && it.length <= 512 && !it.any(Char::isISOControl) }?.let(found::add) }
            }
            fun scan(value: JsonElement?, depth: Int = 0) {
                if(depth > 8) return
                if(value is JsonObject) value.forEach { (key, child) ->
                    if(key in setOf("voice","voices","voice_id","voiceId")) values(child)
                    else if(key in setOf("properties","audio","output","supported_parameters")) scan(child,depth+1)
                }
            }
            val modalities = buildList {
                addAll((model["output_modalities"] as? JsonArray).orEmpty())
                (model["endpoints"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                    .filter { it.text("event_schema") == "openai_realtime" }.forEach {
                        addAll((it["output_modalities"] as? JsonArray).orEmpty())
                    }
            }
            modalities.filterIsInstance<JsonObject>().filter { it.text("type") == "audio" }
                .forEach { scan(it["supported_parameters"]) }
            return found.map { VoiceCatalogOption(it) }
        }

        private fun safeHttp(raw: String): HttpUrl {
            RealtimeVoiceProfile(endpoint = raw).validateAddress()
            val url = raw.trim().toHttpUrl()
            require(url.scheme in setOf("http", "https"))
            return url
        }
        private fun sameOrigin(a: HttpUrl, b: HttpUrl) = a.scheme == b.scheme && a.host == b.host && a.port == b.port

        fun request(profile: RealtimeVoiceProfile, config: ProviderConfig, rawUrl: String): Request {
            val url = safeHttp(rawUrl)
            val key = config.parsedKeys().firstOrNull().orEmpty()
            if (profile.auth == RealtimeVoiceAuth.GOOGLE_EPHEMERAL) throw CatalogFailure("ephemeral")
            if (profile.auth != RealtimeVoiceAuth.NONE && key.isBlank()) throw CatalogFailure("key_missing")
            return Request.Builder().url(url).get().apply {
                val headers = Json.parseToJsonElement(config.customHeadersJson.ifBlank { "{}" }) as? JsonObject ?: error("headers")
                headers.forEach { (name, value) ->
                    require(name.lowercase() !in setOf("host", "connection", "upgrade", "content-length", "sec-websocket-key", "sec-websocket-version"))
                    header(name, value.jsonPrimitive.content)
                }
                when (profile.auth) {
                    RealtimeVoiceAuth.BEARER -> header("Authorization", "Bearer $key")
                    RealtimeVoiceAuth.API_KEY_HEADER -> header("api-key", key)
                    RealtimeVoiceAuth.GOOGLE_KEY -> header("x-goog-api-key", key)
                    RealtimeVoiceAuth.CUSTOM_HEADER -> header(profile.authHeader, key)
                    else -> Unit
                }
            }.build()
        }

        private fun JsonObject.text(vararg names: String): String = names.firstNotNullOfOrNull { (this[it] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }.orEmpty()
        private fun strings(value: JsonElement?): List<String> = when (value) {
            is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonPrimitive -> listOf(value.content)
            else -> emptyList()
        }
        fun parsePage(root: JsonElement, protocol: RealtimeVoiceProtocol, voices: Boolean): List<VoiceCatalogOption> {
            val array = when (root) {
                is JsonArray -> root
                is JsonObject -> listOf(if (voices) "voices" else "models", "data", "items", "results").firstNotNullOfOrNull { root[it] as? JsonArray }
                    ?: throw CatalogFailure("format")
                else -> throw CatalogFailure("format")
            }
            return array.mapNotNull { entry ->
                val obj = entry as? JsonObject
                val id = (obj?.text("id", "voice_id", "model_id", "name") ?: (entry as? JsonPrimitive)?.contentOrNull.orEmpty()).trim()
                    .let { if (protocol == RealtimeVoiceProtocol.GEMINI_LIVE) it.removePrefix(if (voices) "voices/" else "models/") else it }
                if (id.isBlank() || id.length > 512 || id.any(Char::isISOControl)) return@mapNotNull null
                if (voices && protocol == RealtimeVoiceProtocol.GEMINI_LIVE && obj?.text("type")?.lowercase() in setOf("prompted", "voice_type_prompted")) return@mapNotNull null
                if (!voices && !liveModel(id, obj, protocol)) return@mapNotNull null
                val label = obj?.text("display_name", "displayName", "name").orEmpty().takeIf { it != id && !it.startsWith("models/") } ?: id
                VoiceCatalogOption(id, label.take(180), obj?.text("description", "persona").orEmpty().take(400),
                    obj?.text("gender").orEmpty().lowercase(), obj?.text("pitch").orEmpty().lowercase())
            }.distinctBy { it.id }
        }

        private fun liveModel(id: String, obj: JsonObject?, protocol: RealtimeVoiceProtocol): Boolean {
            val lower = id.lowercase()
            if (listOf("transcrib", "whisper", "translate", "embedding", "-tts", "robotics").any(lower::contains)) return false
            val methods = strings(obj?.get("supportedGenerationMethods")) + strings(obj?.get("supported_generation_methods")) +
                strings(obj?.get("supported_endpoints")) + strings(obj?.get("supportedEndpoints"))
            if (methods.any { if (protocol == RealtimeVoiceProtocol.GEMINI_LIVE) it.contains("bidiGenerateContent", true)
                else it.contains("/realtime", true) }) return true
            if ((obj?.get("capabilities") as? JsonObject)?.get("realtime") == JsonPrimitive(true)) return true
            return when (protocol) {
                RealtimeVoiceProtocol.GEMINI_LIVE -> "live" in lower || "native-audio" in lower
                RealtimeVoiceProtocol.GROK_VOICE -> "voice" in lower || "realtime" in lower
                else -> "realtime" in lower // GPT-Live uses a different session protocol, not /realtime.
            }
        }

        fun nextUrl(root: JsonElement, current: String, protocol: RealtimeVoiceProtocol, voices: Boolean): String? {
            val obj = root as? JsonObject ?: return null
            val url = safeHttp(current)
            val token = obj.text("nextPageToken", "next_page_token", "next_cursor")
            if (token.isNotBlank()) {
                val parameter = when {
                    obj.containsKey("next_cursor") -> "cursor"
                    protocol == RealtimeVoiceProtocol.GEMINI_LIVE && !voices -> "pageToken"
                    else -> "page_token"
                }
                return url.newBuilder().setQueryParameter(parameter, token).build().toString()
            }
            val next = obj.text("next_url", "next") .ifBlank { (obj["links"] as? JsonObject)?.text("next").orEmpty() }
            if (next.isNotBlank()) {
                val resolved = url.resolve(next) ?: throw CatalogFailure("partial")
                if (!sameOrigin(url, resolved)) throw CatalogFailure("partial")
                return safeHttp(resolved.toString()).toString()
            }
            if ((obj["has_more"] as? JsonPrimitive)?.booleanOrNull == true) {
                val last = obj.text("last_id").ifBlank { (listOf("data", "models", "voices").firstNotNullOfOrNull { obj[it] as? JsonArray }
                    ?.lastOrNull() as? JsonObject)?.text("id").orEmpty() }
                if (last.isBlank()) throw CatalogFailure("partial")
                return url.newBuilder().setQueryParameter("after", last).build().toString()
            }
            return null
        }
    }
}
