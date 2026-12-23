package com.forgemind.app.voice

import com.forgemind.app.data.model.*
import com.forgemind.app.llm.cancelCallWithCoroutine
import com.forgemind.app.voice.realtime.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Catalog lookups are GET only, never speech generation or server-side model switching. */
class SpeechHttpCatalog(
    private val trace: SpeechCatalogTrace = SpeechCatalogTrace.android(),
    private val clientFactory: () -> OkHttpClient = {
        OkHttpClient.Builder().connectTimeout(12,TimeUnit.SECONDS).readTimeout(20,TimeUnit.SECONDS)
            .callTimeout(25,TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).build()
    }
) {
    private class HttpFailure(val status: Int): java.io.IOException()
    private class PartialFailure: java.io.IOException()

    suspend fun load(endpoint:SpeechHttpEndpoint,voices:Boolean):VoiceCatalogList = withContext(Dispatchers.IO) {
        val attempt = trace.begin(endpoint, voices)
        val collected = linkedMapOf<String,VoiceCatalogOption>()
        var client: OkHttpClient? = null
        var completed = false
        var lastStatus: Int? = null
        fun result(issue: String? = null, complete: Boolean = true) = VoiceCatalogList(collected.values.toList(),
            if(collected.isEmpty() && issue != null) VoiceCatalogSource.UNAVAILABLE else VoiceCatalogSource.API,
            issue, complete).also { completed = complete }
        try {
            if(voices && ((isNativeOpenAi(endpoint) && endpoint.options.voicesPath.isBlank()) || isGroq(endpoint))) {
                val builtin = if(isGroq(endpoint)) groqVoices(endpoint.model) else openAiVoices(endpoint.model)
                collected.putAll(builtin.options.associateBy { it.id })
                attempt.emit(CatalogStage.BUILTIN, count = collected.size)
                completed = true
                return@withContext builtin
            }
            val urls = urls(endpoint,voices)
            attempt.emit(CatalogStage.CONFIG, count = urls.size)
            if(urls.isEmpty()) return@withContext result("catalog_not_available", false)
            val activeClient = clientFactory().also { client = it }
            suspend fun fetch(url: HttpUrl, allowFallback: Boolean): JsonElement? {
                attempt.emit(CatalogStage.REQUEST, url)
                val request = SpeechHttpRequest.auth(Request.Builder().url(url).get(),endpoint,url).build()
                val call = activeClient.newCall(request)
                val hook = cancelCallWithCoroutine(call)
                try {
                    call.execute().use { response ->
                        lastStatus = response.code
                        attempt.emit(CatalogStage.RESPONSE, url, http = response.code,
                            mime = SpeechCatalogTrace.mime(response.header("Content-Type")))
                        if(allowFallback && response.code in setOf(404,405,501)) return null
                        if(!response.isSuccessful) throw HttpFailure(response.code)
                        return Json.parseToJsonElement(SpeechHttpTransport.bounded(response,4*1024*1024).toString(Charsets.UTF_8))
                    }
                } finally { hook.dispose() }
            }
            withTimeout(60_000) {
                if (!voices && (automaticOpenRouterStt(endpoint) || automaticOpenRouterTts(endpoint))) {
                    // HTTP and realtime catalogs are distinct, not fallback alternatives. Free variants
                    // may also be absent from the shorter HTTP-specific catalog: merge the supported APIs.
                    var issue: String? = null
                    for (url in urls) {
                        val realtime = url.encodedPath.trimEnd('/') == "/api/alpha/realtime/models"
                        val page = try { fetch(url, !realtime) } catch (failure: HttpFailure) {
                            issue = "catalog_http_${failure.status}"; continue
                        } ?: continue
                        val stt = endpoint.role == SpeechEndpointRole.STT
                        val parsed = if (realtime) {
                            if(stt) parseRealtimeStt(page) else OpenRouterSpeech.modelOptions(page,true)
                        } else parseEndpoint(page,endpoint,false).map {if(stt) it.copy(sttTransport=SpeechTransport.HTTP) else it}
                        attempt.emit(CatalogStage.PARSE, url, root = SpeechCatalogTrace.root(page), count = parsed.size)
                        parsed.forEach { if(endpoint.role==SpeechEndpointRole.STT || collected[it.id]?.ttsInfo==null || it.ttsInfo!=null) collected[it.id]=it }
                    }
                    return@withTimeout result(issue ?: if(collected.isEmpty()) "catalog_empty" else null, issue == null)
                }
                if(voices && isOpenRouter(endpoint) && endpoint.options.voicesPath.isBlank()) {
                    val page=fetch(urls.first(),false) ?: throw PartialFailure()
                    val realtime=OpenRouterSpeech.realtimeTts(endpoint)
                    val parsed=OpenRouterSpeech.voices(page,endpoint.model,realtime)
                    parsed.forEach {collected[it.id]=it}
                    attempt.emit(CatalogStage.PARSE,urls.first(),root=SpeechCatalogTrace.root(page),count=parsed.size)
                    val info=OpenRouterSpeech.rows(page).firstOrNull {(it["id"] as? JsonPrimitive)?.contentOrNull==endpoint.model}
                        ?.let {OpenRouterSpeech.modelInfo(it,realtime)}
                    return@withTimeout result(if(parsed.isNotEmpty()) null else if(info?.voicesPublished==false)
                        "catalog_voices_unpublished" else "catalog_empty")
                }
                var body: JsonElement? = null
                var current: HttpUrl? = null
                for(url in urls) {
                    body = fetch(url, true)
                    if(body != null) { current = url; break }
                }
                if(body == null) return@withTimeout result(lastStatus?.let { "catalog_http_$it" } ?: "catalog_not_available", false)
                val seen = mutableSetOf<String>()
                repeat(100) {
                    val page = body!!
                    val parsed = if (!voices && isOpenRouter(endpoint) && endpoint.role == SpeechEndpointRole.STT &&
                        current!!.encodedPath.trimEnd('/') == "/api/alpha/realtime/models") parseRealtimeStt(page)
                        else parseEndpoint(page,endpoint,voices)
                    attempt.emit(CatalogStage.PARSE, current, root = SpeechCatalogTrace.root(page), count = parsed.size,
                        unfiltered = if(attempt.enabled) parse(page,endpoint.options,voices).size else null)
                    parsed.forEach { collected[it.id] = it }
                    if(collected.size > 100_000) throw PartialFailure()
                    val obj = page as? JsonObject
                    val next = (obj?.get("next_page_token") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                    val hasMore = (obj?.get("has_more") as? JsonPrimitive)?.booleanOrNull == true
                    if(next == null) {
                        val issue = when { hasMore -> "catalog_partial"; collected.isEmpty() -> "catalog_empty"; else -> null }
                        if(collected.isEmpty()) attempt.emit(CatalogStage.FAILURE, failure = CatalogFailure.EMPTY)
                        return@withTimeout result(issue, !hasMore)
                    }
                    if(!seen.add(next)) throw PartialFailure()
                    current = current!!.newBuilder().setQueryParameter("next_page_token",next).build()
                    body = fetch(current!!, false)
                }
                attempt.emit(CatalogStage.FAILURE, failure = CatalogFailure.PARTIAL)
                result("catalog_partial", false)
            }
        } catch(timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            attempt.emit(CatalogStage.FAILURE, failure = CatalogFailure.TIMEOUT)
            result("timeout", false)
        } catch(ce: CancellationException) {
            throw ce
        } catch(error: Exception) {
            currentCoroutineContext().ensureActive()
            val category = when(error) {
                is HttpFailure -> CatalogFailure.HTTP
                is PartialFailure -> CatalogFailure.PARTIAL
                else -> SpeechCatalogTrace.failure(error)
            }
            attempt.emit(CatalogStage.FAILURE, http = (error as? HttpFailure)?.status, failure = category)
            result(when(error) {
                is HttpFailure -> "catalog_http_${error.status}"
                is PartialFailure -> "catalog_partial"
                else -> "catalog_${category.name.lowercase(java.util.Locale.ROOT)}"
            }, false)
        } finally {
            if(!currentCoroutineContext().isActive) attempt.emit(CatalogStage.CANCELLED)
            attempt.emit(CatalogStage.FINISH, count = collected.size, complete = completed)
            client?.connectionPool?.evictAll()
            client?.dispatcher?.executorService?.shutdown()
        }
    }
    companion object {
        // A custom wire format must not inherit a previous preset's hidden vendor filter.
        // Interpret the saved dialect only for its compatible OpenAI protocol; never rewrite stored settings.
        fun isNativeOpenAi(endpoint:SpeechHttpEndpoint) = endpoint.options.protocol == SpeechHttpProtocol.OPENAI && !isOpenRouter(endpoint) &&
            (endpoint.options.catalogDialect==SpeechCatalogDialect.OPENAI ||
            runCatching {SpeechHttpRequest.validateAddress(endpoint.url).host=="api.openai.com"}.getOrDefault(false))
        /** Model-specific built-ins from official Speech API docs, not a fabricated /voices API response. */
        fun openAiVoices(model:String):VoiceCatalogList {
            val ids=if(model=="tts-1" || model.startsWith("tts-1-"))
                listOf("alloy","ash","coral","echo","fable","onyx","nova","sage","shimmer")
            else listOf("alloy","ash","ballad","coral","echo","fable","nova","onyx","sage","shimmer","verse","marin","cedar")
            return VoiceCatalogList(ids.map {VoiceCatalogOption(it,it)},VoiceCatalogSource.BUILTIN)
        }

        fun isGroq(endpoint: SpeechHttpEndpoint) = endpoint.options.protocol == SpeechHttpProtocol.OPENAI &&
            (endpoint.options.catalogDialect == SpeechCatalogDialect.GROQ ||
            runCatching { SpeechHttpRequest.validateAddress(endpoint.url).host == "api.groq.com" }.getOrDefault(false))
        /** Groq publishes these in its Orpheus documentation, rather than a voices API. Manual IDs remain allowed. */
        fun groqVoices(model: String): VoiceCatalogList {
            val ids=when(model) {
                "canopylabs/orpheus-v1-english" -> listOf("autumn","diana","hannah","austin","daniel","troy")
                "canopylabs/orpheus-arabic-saudi" -> listOf("abdullah","fahad","sultan","lulwa","noura","aisha")
                else -> emptyList()
            }
            val female=setOf("autumn","diana","hannah","lulwa","noura","aisha")
            return VoiceCatalogList(ids.map { VoiceCatalogOption(it,it,gender=if(it in female) "female" else "male") },VoiceCatalogSource.BUILTIN)
        }
        fun isVenice(endpoint: SpeechHttpEndpoint) = endpoint.options.protocol == SpeechHttpProtocol.OPENAI &&
            (endpoint.options.catalogDialect == SpeechCatalogDialect.VENICE ||
            runCatching { SpeechHttpRequest.validateAddress(endpoint.url).host == "api.venice.ai" }.getOrDefault(false))
        fun isOpenRouter(endpoint: SpeechHttpEndpoint) = endpoint.options.protocol == SpeechHttpProtocol.OPENAI &&
            runCatching { SpeechHttpRequest.validateAddress(endpoint.url).host == "openrouter.ai" }.getOrDefault(false)
        internal fun automaticOpenRouterStt(endpoint: SpeechHttpEndpoint) = isOpenRouter(endpoint) &&
            endpoint.role == SpeechEndpointRole.STT && endpoint.options.modelsPath.trim() in setOf(
                "", "/models", "/v1/models", "/api/v1/models", "/api/v1/audio/transcriptions/models")
        internal fun parseRealtimeStt(body: JsonElement): List<VoiceCatalogOption> {
            val rows = (body as? JsonObject)?.get("data") as? JsonArray ?: return emptyList()
            return rows.filterIsInstance<JsonObject>().filter { model ->
                (model["endpoints"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().any {
                    (it["event_schema"] as? JsonPrimitive)?.contentOrNull == "inworld_stt"
                }
            }.mapNotNull { model ->
                val id = (model["id"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                VoiceCatalogOption(id, (model["name"] as? JsonPrimitive)?.contentOrNull ?: id,
                    (model["description"] as? JsonPrimitive)?.contentOrNull.orEmpty(), sttTransport = SpeechTransport.WEBSOCKET)
            }
        }
        internal fun automaticOpenRouterTts(endpoint:SpeechHttpEndpoint) = isOpenRouter(endpoint) &&
            endpoint.role==SpeechEndpointRole.TTS && endpoint.options.modelsPath.trim() in setOf(
                "","/models","/v1/models","/api/v1/models","/api/v1/audio/speech/models")
        private fun voicesNeedModel(endpoint: SpeechHttpEndpoint) = (isVenice(endpoint) || isGroq(endpoint) || isNativeOpenAi(endpoint) || isOpenRouter(endpoint)) && endpoint.role==SpeechEndpointRole.TTS
        fun parseEndpoint(body: JsonElement, endpoint: SpeechHttpEndpoint, voices: Boolean): List<VoiceCatalogOption> {
            if(isOpenRouter(endpoint) && endpoint.role==SpeechEndpointRole.TTS) {
                if(voices && endpoint.options.voicesPath.isBlank()) return OpenRouterSpeech.voices(body,endpoint.model,OpenRouterSpeech.realtimeTts(endpoint))
                if(!voices) {
                    val typed=OpenRouterSpeech.modelOptions(body,false)
                    if(typed.isNotEmpty()) return typed
                }
            }
            if(isNativeOpenAi(endpoint) && !voices) return parse(body,endpoint.options,false).filter {
                val id=it.id.lowercase(java.util.Locale.ROOT)
                if(endpoint.role==SpeechEndpointRole.TTS) id.startsWith("tts-") || "-tts" in id else "whisper" in id || "transcribe" in id
            }
            if(isGroq(endpoint) && !voices) return parse(body,endpoint.options,false).filter {
                val id=it.id.lowercase(java.util.Locale.ROOT)
                if(endpoint.role==SpeechEndpointRole.TTS) "orpheus" in id || "tts" in id else "whisper" in id
            }
            if(!isVenice(endpoint)) return parse(body,endpoint.options,voices)
            val type=if(endpoint.role==SpeechEndpointRole.STT) "asr" else "tts"
            val entries=(body as? JsonObject)?.get("data") as? JsonArray ?: return emptyList()
            val models=entries.filterIsInstance<JsonObject>().filter { (it["type"] as? JsonPrimitive)?.contentOrNull==type }
            if(!voices) return models.mapNotNull { model ->
                val id=(model["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val spec=model["model_spec"] as? JsonObject
                VoiceCatalogOption(id,(spec?.get("name") as? JsonPrimitive)?.contentOrNull ?: id,
                    (spec?.get("description") as? JsonPrimitive)?.contentOrNull.orEmpty())
            }
            if(endpoint.role!=SpeechEndpointRole.TTS) return emptyList()
            val selected=models.firstOrNull { (it["id"] as? JsonPrimitive)?.contentOrNull==endpoint.model } ?: return emptyList()
            val list=SpeechHttpRequest.at(selected,"model_spec.voices") ?: return emptyList()
            return parse(list,SpeechHttpOptions(),true)
        }
        /** Native Azure models are selected by deployment URL; Google TTS selects by voice. */
        fun canSelectModel(endpoint: SpeechHttpEndpoint): Boolean = when (endpoint.options.protocol) {
            SpeechHttpProtocol.AZURE -> false
            SpeechHttpProtocol.GOOGLE_CLOUD -> endpoint.role == SpeechEndpointRole.STT
            SpeechHttpProtocol.DEEPGRAM -> endpoint.role == SpeechEndpointRole.STT
            else -> true
        }
        fun target(endpoint:SpeechHttpEndpoint)=MessageDigest.getInstance("SHA-256")
            .digest(listOf(endpoint.role.name,endpoint.url,if(voicesNeedModel(endpoint)) endpoint.model else "",endpoint.options.toString(),endpoint.key,endpoint.extraHeaders.toSortedMap().toString()).joinToString("\u0000").toByteArray())
            .joinToString(""){"%02x".format(java.util.Locale.ROOT,it)}
        fun urls(endpoint:SpeechHttpEndpoint,voices:Boolean):List<HttpUrl> {
            val base=SpeechHttpRequest.validateAddress(endpoint.url);val o=endpoint.options
            val explicit=if(voices)o.voicesPath else o.modelsPath
            val paths=if(!voices && automaticOpenRouterStt(endpoint)) listOf("/api/v1/audio/transcriptions/models",
                    "/api/v1/models?output_modalities=transcription", "/api/alpha/realtime/models")
                else if(!voices && automaticOpenRouterTts(endpoint)) listOf("/api/v1/audio/speech/models",
                    "/api/v1/models?output_modalities=speech","/api/alpha/realtime/models")
                else if(explicit.isNotBlank())listOf(explicit)
                else if(isOpenRouter(endpoint) && voices) listOfNotNull(OpenRouterSpeech.detailUrl(endpoint)?.toString())
                else if(isOpenRouter(endpoint) && !voices) {
                    val task=if(endpoint.role==SpeechEndpointRole.STT) "transcriptions" else "speech"
                    val modality=if(endpoint.role==SpeechEndpointRole.STT) "transcription" else "speech"
                    listOf("/api/v1/audio/$task/models", "/api/v1/models?output_modalities=$modality")
                }
                else when(o.protocol) {
                SpeechHttpProtocol.OPENAI->if(voices)listOf("/v1/voices","/voices") else {
                    val prefix=base.encodedPath.substringBefore("/audio/").trimEnd('/')
                    listOf("$prefix/models")
                }
                SpeechHttpProtocol.ELEVENLABS->if(!voices && endpoint.role == SpeechEndpointRole.STT) emptyList() else listOf(if(voices)"/v2/voices?page_size=100" else "/v1/models")
                SpeechHttpProtocol.AZURE->if(voices)listOf("/cognitiveservices/voices/list") else emptyList()
                SpeechHttpProtocol.GOOGLE_CLOUD->if(voices)listOf("/v1/voices") else emptyList()
                SpeechHttpProtocol.DEEPGRAM->listOf("/v1/models")
                else->if(voices)listOf("/voices","/speakers_list","/speakers") else listOf("/models","/get_models_list")
            }
            val resolvedPaths = if(isVenice(endpoint)) {
                val prefix=base.encodedPath.substringBefore("/audio/").trimEnd('/')
                listOf((if(explicit.isNotBlank()) explicit else "$prefix/models"))
            } else paths
            return resolvedPaths.map {path->
                val url=if(path.startsWith("http://") || path.startsWith("https://"))SpeechHttpRequest.validateAddress(path) else base.resolve(path)?:error("Invalid catalog path")
                require(SpeechHttpRequest.sameOrigin(base,url)){"Catalog address must use endpoint origin"}
                if(isVenice(endpoint)) url.newBuilder().setQueryParameter("type",if(endpoint.role==SpeechEndpointRole.STT) "asr" else "tts").build()
                else if(isOpenRouter(endpoint) && !voices && url.encodedPath.trimEnd('/')=="/api/v1/models" && url.queryParameter("output_modalities")==null)
                    url.newBuilder().setQueryParameter("output_modalities",if(endpoint.role==SpeechEndpointRole.STT) "transcription" else "speech").build()
                else url
            }.distinct()
        }
        fun parse(body:JsonElement,options:SpeechHttpOptions,voices:Boolean):List<VoiceCatalogOption> {
            val path=if(voices)options.voicesListPath else options.modelsListPath
            var root=if(path.isNotBlank())SpeechHttpRequest.at(body,path)?:return emptyList() else body
            if(path.isBlank() && root is JsonObject) {
                val names=if(options.protocol==SpeechHttpProtocol.DEEPGRAM)listOf(if(voices)"tts" else "stt")
                    else if(voices)listOf("voices","speakers","speakers_list","data","items","results") else listOf("models","model_names","data","items","results")
                val objectRoot = root
                root=names.firstNotNullOfOrNull {objectRoot[it]}?:root
            }
            val explicitId=if(voices)options.voiceIdField else options.modelIdField
            val idFields=if(explicitId.isNotBlank())listOf(explicitId) else
                if(voices)listOf("voice_id","ShortName","short_name","canonical_name","id","name") else listOf("canonical_name","id","model_id","name","model")
            fun str(obj:JsonObject,keys:List<String>)=keys.firstNotNullOfOrNull{(SpeechHttpRequest.at(obj,it) as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)}
            fun entry(value:JsonElement,key:String?=null):VoiceCatalogOption? {
                if(value is JsonPrimitive)return value.takeIf { it.isString }?.contentOrNull?.takeIf(String::isNotBlank)?.let{VoiceCatalogOption(key?:it,it)}
                val obj=value as? JsonObject?:return null
                val id=str(obj,idFields)?:key?:return null
                if(id.isBlank() || id.length>4096)return null
                val name=str(obj,if(options.labelField.isNotBlank())listOf(options.labelField) else listOf("name","display_name","DisplayName","FriendlyName","label"))?:id
                return VoiceCatalogOption(id,name,description=str(obj,listOf("description","Locale","language","languageCode")).orEmpty(),gender=str(obj,listOf("Gender","gender","ssmlGender","labels.gender")).orEmpty().lowercase(java.util.Locale.ROOT))
            }
            return when(root) {
                is JsonArray->root.mapNotNull{entry(it)}
                is JsonObject->root.entries.mapNotNull{(k,v)->if(k in setOf("default_voice","default","status","version","has_more","next_page_token","error","errors","message","detail","code","request_id"))null else entry(v,k)}
                else->listOfNotNull(entry(root))
            }.distinctBy{it.id}
        }
    }
}
