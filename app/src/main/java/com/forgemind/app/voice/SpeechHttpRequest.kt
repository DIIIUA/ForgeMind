package com.forgemind.app.voice

import com.forgemind.app.data.model.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.util.Base64

data class SpeechHttpEndpoint(val role: SpeechEndpointRole, val url: String, val model: String,
    val voice: String, val language: String, val key: String, val options: SpeechHttpOptions,
    val speed: Float = 1f, val extraHeaders: Map<String,String> = emptyMap()) {
    override fun toString() = "SpeechHttpEndpoint(role=$role, protocol=${options.protocol}, credentials=redacted)"
}

/** Exact request shapes. A template is not proof that a server/model exists or accepts a request. */
object SpeechHttpRequest {
    private val json=Json {ignoreUnknownKeys=true}
    fun endpoint(settings: VoiceSettings, role: SpeechEndpointRole): SpeechHttpEndpoint = if(role==SpeechEndpointRole.STT)
        SpeechHttpEndpoint(role,settings.sttBaseUrl,settings.sttModel,"",settings.sttLanguage,settings.sttApiKey,settings.sttHttp)
    else if (settings.ttsProvider in setOf(TtsProviderType.XTTS_V2, TtsProviderType.XTTS_EXTERNAL))
        SpeechHttpEndpoint(role, settings.activeXttsBaseUrl(), "", settings.activeXttsVoice(), settings.xttsLanguage,
            settings.activeXttsBearerToken(), settings.ttsHttp.copy(protocol = SpeechHttpProtocol.CUSTOM_JSON,
                modelsPath = settings.ttsHttp.modelsPath.ifBlank { "/get_models_list" },
                voicesPath = settings.ttsHttp.voicesPath.ifBlank { "/speakers_list" }),
            speed = settings.ttsSpeed, extraHeaders = cloudflareHeaders(settings))
    else SpeechHttpEndpoint(role,settings.openAiTtsUrl,settings.openAiTtsModel,settings.openAiTtsVoice,
        settings.xttsLanguage,settings.openAiTtsKey,settings.ttsHttp,settings.ttsSpeed,
        extraHeaders = cloudflareHeaders(settings))

    private fun cloudflareHeaders(settings: VoiceSettings): Map<String, String> =
        if (settings.ttsHttp.auth != SpeechHttpAuth.NONE &&
            (settings.ttsHttp.auth == SpeechHttpAuth.CLOUDFLARE_ACCESS ||
                settings.ttsProvider in setOf(TtsProviderType.XTTS_V2, TtsProviderType.XTTS_EXTERNAL))) buildMap {
            if (settings.xttsCfClientId.isNotBlank()) put("CF-Access-Client-Id", settings.xttsCfClientId)
            if (settings.xttsCfClientSecret.isNotBlank()) put("CF-Access-Client-Secret", settings.xttsCfClientSecret)
        } else emptyMap()

    fun validateSettings(settings: VoiceSettings) {
        val roles = buildList {
            if (settings.sttProvider == SttProviderType.CUSTOM_HTTP) add(SpeechEndpointRole.STT)
            if (settings.ttsProvider == TtsProviderType.CUSTOM_HTTP) add(SpeechEndpointRole.TTS)
        }
        for (role in roles) {
            val endpoint = endpoint(settings, role)
            generationUrl(endpoint)
            if(role==SpeechEndpointRole.TTS) validatePlaybackOptions(endpoint)
            SpeechHttpCatalog.urls(endpoint, false)
            if (role == SpeechEndpointRole.TTS) SpeechHttpCatalog.urls(endpoint, true)
        }
    }
    fun validateAddress(raw:String):HttpUrl {
        val normalized = raw.trim().replaceFirst(Regex("^wss:", RegexOption.IGNORE_CASE), "https:")
            .replaceFirst(Regex("^ws:", RegexOption.IGNORE_CASE), "http:")
        val url=normalized.toHttpUrl()
        require(url.username.isEmpty() && url.password.isEmpty() && url.fragment==null){"Use the protected API key field, not URL credentials"}
        val sensitive=setOf("key","api_key","api-key","token","access_token","authorization","auth","secret","signature","sig","password","client_secret")
        require(url.queryParameterNames.none {it.lowercase() in sensitive}){"Use the protected API key field, not URL credentials"}
        return url
    }
    fun sameOrigin(a:HttpUrl,b:HttpUrl)=a.scheme==b.scheme && a.host==b.host && a.port==b.port
    fun auth(builder:Request.Builder,endpoint:SpeechHttpEndpoint,url:HttpUrl=validateAddress(endpoint.url)):Request.Builder {
        // Catalog pagination/alternative URLs may never carry credentials to another origin.
        require(sameOrigin(validateAddress(endpoint.url),url)){"Catalog address must use the endpoint origin"}
        endpoint.extraHeaders.forEach { (name,value) -> builder.header(name, value) }
        if (endpoint.options.auth == SpeechHttpAuth.CLOUDFLARE_ACCESS) {
            require(!endpoint.extraHeaders["CF-Access-Client-Id"].isNullOrBlank() &&
                !endpoint.extraHeaders["CF-Access-Client-Secret"].isNullOrBlank()) { "Cloudflare Access requires Client ID and Client Secret" }
            return builder
        }
        val key=endpoint.key.trim();if(key.isEmpty() || endpoint.options.auth==SpeechHttpAuth.NONE)return builder
        val (header,prefix)=when(endpoint.options.auth) {
            SpeechHttpAuth.HEADER->endpoint.options.authHeader to endpoint.options.authPrefix
            SpeechHttpAuth.BEARER->"Authorization" to "Bearer "
            SpeechHttpAuth.NONE->return builder
            SpeechHttpAuth.CLOUDFLARE_ACCESS->return builder
            SpeechHttpAuth.AUTO->when(endpoint.options.protocol) {
                SpeechHttpProtocol.ELEVENLABS->"xi-api-key" to ""
                SpeechHttpProtocol.AZURE->"Ocp-Apim-Subscription-Key" to ""
                SpeechHttpProtocol.GOOGLE_CLOUD->"x-goog-api-key" to ""
                SpeechHttpProtocol.DEEPGRAM->"Authorization" to "Token "
                else->"Authorization" to "Bearer "
            }
        }
        require(Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+").matches(header) && prefix.none(Char::isISOControl)){"Invalid API key header"}
        return builder.header(header,prefix+key)
    }
    private fun field(name:String)=name.also{require(it.isNotBlank() && it.length<=128 && it.none(Char::isISOControl)){"Invalid request field"}}
    fun validatePlaybackOptions(e:SpeechHttpEndpoint) {
        val o=e.options
        require(o.maxInputChars>=0 && o.pcmSampleRate in 8000..192000 && o.pcmChannels in 1..2) {"Invalid speech input or audio format limit"}
        if(o.streamingUrl.isNotBlank()) playbackEndpoint(e)
        if(o.requestExtraJson.isNotBlank()) {
            require(o.requestExtraJson.length<=8192) {"Speech parameters are too large"}
            val extras=runCatching {json.parseToJsonElement(o.requestExtraJson) as? JsonObject}.getOrNull()
                ?: throw IllegalArgumentException("Additional speech parameters must be a JSON object")
            val reserved=setOf("input","text","model","voice",o.textField,o.modelField,o.voiceField)
            val credentials=setOf("authorization","api_key","api-key","token","access_token","password","headers","client_secret","secret")
            fun checkObject(value:JsonElement,depth:Int) {
                require(depth<=10) {"Speech parameters are too deeply nested"}
                when(value) {
                    is JsonObject -> value.forEach {(key,child)->require(key.lowercase() !in credentials) {"Credentials belong in the protected key fields"};checkObject(child,depth+1)}
                    is JsonArray -> value.forEach {checkObject(it,depth+1)}
                    else -> Unit
                }
            }
            require(extras.keys.none {it in reserved}) {"Speech parameters cannot replace text, model or voice"}
            checkObject(extras,0)
        }
        if(o.requestTimings!=null) {
            val name=field(o.timingParameter)
            require(name !in setOf("input","text","model","voice",o.textField,o.modelField,o.voiceField) &&
                name.lowercase() !in setOf("key","token","api_key","api-key","secret","client_secret","password","authorization")) {
                "Timing parameter cannot replace text, model, voice or credentials"
            }
        }
    }
    private fun JsonObjectBuilder.optional(name:String,value:String){if(value.isNotBlank())put(field(name),value)}
    private fun language(endpoint:SpeechHttpEndpoint)=endpoint.language.takeUnless {it.isBlank() || it.equals("auto",true)}
    private fun jsonBody(value:JsonObject)=value.toString().toRequestBody("application/json".toMediaType())
    private fun encodedSegment(value:String)="https://placeholder.invalid/".toHttpUrl().newBuilder().addPathSegment(value).build().encodedPath.substring(1)
    fun generationUrl(endpoint:SpeechHttpEndpoint):HttpUrl {
        var raw=endpoint.url.trim()
        raw=raw.replace("{voice}",encodedSegment(endpoint.voice)).replace("{model}",encodedSegment(endpoint.model))
        var url=validateAddress(raw)
        if(endpoint.options.protocol==SpeechHttpProtocol.OPENAI) {
            val suffix=if(endpoint.role==SpeechEndpointRole.STT)"audio/transcriptions" else "audio/speech"
            if(!url.encodedPath.trimEnd('/').endsWith(if(endpoint.role==SpeechEndpointRole.STT)"/transcriptions" else "/speech"))
                url=url.newBuilder().encodedPath(url.encodedPath.trimEnd('/')+"/"+suffix).build()
        }
        return url
    }
    fun playbackEndpoint(endpoint: SpeechHttpEndpoint): SpeechHttpEndpoint {
        val explicit = endpoint.options.streamingUrl.trim()
        if (explicit.isEmpty()) return endpoint
        val base = validateAddress(endpoint.url)
        val resolved = base.resolve(explicit) ?: error("Invalid speech stream address")
        validateAddress(resolved.toString())
        require(sameOrigin(base, resolved)) { "Speech stream address must use the saved endpoint origin" }
        // An explicitly entered stream address returns audio bytes, independently of the saved JSON fallback.
        return endpoint.copy(url = resolved.toString(), options = endpoint.options.copy(audioResponse = SpeechAudioResponse.BINARY))
    }
    fun tts(endpoint:SpeechHttpEndpoint,text:String):Request {
        require(endpoint.role==SpeechEndpointRole.TTS && text.isNotBlank())
        validatePlaybackOptions(endpoint)
        var url=generationUrl(endpoint);val o=endpoint.options
        if(o.requestTimings!=null) {
            val name=field(o.timingParameter)
            require(name !in setOf("input","text","model","voice",o.textField,o.modelField,o.voiceField) &&
                name.lowercase() !in setOf("key","token","api_key","api-key","secret","client_secret","password","authorization")) {
                "Timing parameter cannot replace text, model, voice or credentials"
            }
        }
        var body:RequestBody=when(o.protocol) {
            SpeechHttpProtocol.AZURE->{
                require(endpoint.voice.isNotBlank()){"Choose a voice"}
                fun xml(t:String)=t.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;")
                "<speak version=\"1.0\" xml:lang=\"${xml(endpoint.language.ifBlank {"en-US"})}\"><voice name=\"${xml(endpoint.voice)}\">${xml(text)}</voice></speak>"
                    .toRequestBody("application/ssml+xml".toMediaType())
            }
            SpeechHttpProtocol.GOOGLE_CLOUD->jsonBody(buildJsonObject {
                put("input",buildJsonObject{put("text",text)});put("voice",buildJsonObject{put("languageCode",endpoint.language.ifBlank {"en-US"});optional("name",endpoint.voice)})
                put("audioConfig",buildJsonObject{put("audioEncoding","MP3");put("speakingRate",endpoint.speed.coerceIn(.25f,4f))})
            })
            SpeechHttpProtocol.ELEVENLABS->{require(endpoint.voice.isNotBlank()){"Choose a voice"};jsonBody(buildJsonObject{
                put("text",text);optional("model_id",endpoint.model)
                put("voice_settings",buildJsonObject{put("speed",endpoint.speed.coerceIn(.7f,1.2f))})
            })}
            SpeechHttpProtocol.DEEPGRAM->{
                url=url.newBuilder().setQueryParameter("model",endpoint.voice.ifBlank {endpoint.model}).setQueryParameter("encoding","mp3").build()
                jsonBody(buildJsonObject{put("text",text)})
            }
            SpeechHttpProtocol.OPENAI->jsonBody(buildJsonObject{optional("model",endpoint.model);put("input",text);optional("voice",endpoint.voice)
                // Each speech service chooses its supported default (Groq Orpheus only accepts WAV).
                if(!SpeechHttpCatalog.isGroq(endpoint) && (!OpenRouterSpeech.isEndpoint(endpoint) || endpoint.speed!=1f))
                    put("speed",endpoint.speed.coerceIn(.25f,4f))})
            else->jsonBody(buildJsonObject{put(field(o.textField),text);optional(o.modelField,endpoint.model);optional(o.voiceField,endpoint.voice);language(endpoint)?.let{optional(o.languageField,it)}})
        }
        if (o.requestExtraJson.isNotBlank() || o.requestTimings != null && !o.timingParameterInQuery) {
            require(o.protocol != SpeechHttpProtocol.AZURE) { "JSON parameters are not supported for SSML requests" }
            val original = okio.Buffer().also { body.writeTo(it) }.readUtf8()
            val originalFields = json.parseToJsonElement(original).jsonObject
            val extras = if (o.requestExtraJson.isBlank()) buildJsonObject {} else {
                require(o.requestExtraJson.length <= 8192) { "Speech parameters are too large" }
                json.parseToJsonElement(o.requestExtraJson).jsonObject
            }
            val reserved = setOf("input", "text", "model", "voice", o.textField, o.modelField, o.voiceField)
            require(extras.keys.none { it in reserved || it.lowercase() in setOf("authorization", "api_key", "token", "password", "headers") }) {
                "Speech parameters cannot replace text, model, voice or credentials"
            }
            body = jsonBody(buildJsonObject {
                originalFields.forEach { (k,v) -> put(k,v) }; extras.forEach { (k,v) -> put(field(k),v) }
                if (o.requestTimings != null && !o.timingParameterInQuery) put(field(o.timingParameter), o.requestTimings)
            })
        }
        if (o.requestTimings != null && o.timingParameterInQuery) {
            require(o.timingParameter.lowercase() !in setOf("key", "token", "api_key", "secret", "password", "authorization"))
            url = url.newBuilder().setQueryParameter(field(o.timingParameter), o.requestTimings.toString()).build()
        }
        val builder=Request.Builder().url(url).post(body)
        if(o.protocol==SpeechHttpProtocol.AZURE)builder.header("X-Microsoft-OutputFormat","audio-24khz-48kbitrate-mono-mp3")
        return auth(builder,endpoint,url).build()
    }
    fun stt(endpoint:SpeechHttpEndpoint,file:File):Request {
        require(endpoint.role==SpeechEndpointRole.STT && file.isFile && file.length() in 1..(32L*1024*1024)){"Audio file is missing or too large"}
        val o=endpoint.options;var url=generationUrl(endpoint)
        val body=when(o.protocol) {
            SpeechHttpProtocol.OPENAI,SpeechHttpProtocol.ELEVENLABS->MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file",file.name,file.asRequestBody("audio/wav".toMediaType())).apply {
                    if(endpoint.model.isNotBlank())addFormDataPart(if(o.protocol==SpeechHttpProtocol.ELEVENLABS)"model_id" else "model",endpoint.model)
                    language(endpoint)?.let{addFormDataPart(if(o.protocol==SpeechHttpProtocol.ELEVENLABS)"language_code" else "language",it.substringBefore('-'))}
                    if(o.protocol==SpeechHttpProtocol.OPENAI)addFormDataPart("response_format","json")
                }.build()
            SpeechHttpProtocol.AZURE->{
                url=url.newBuilder().setQueryParameter("language",endpoint.language.ifBlank {"en-US"}).setQueryParameter("format","detailed").build()
                file.asRequestBody("audio/wav; codecs=\"audio/pcm\"; samplerate=16000".toMediaType())
            }
            SpeechHttpProtocol.DEEPGRAM->{url=url.newBuilder().apply{if(endpoint.model.isNotBlank())setQueryParameter("model",endpoint.model);language(endpoint)?.let{setQueryParameter("language",it.substringBefore('-'))};setQueryParameter("smart_format","true")}.build();file.asRequestBody("audio/wav".toMediaType())}
            SpeechHttpProtocol.CUSTOM_RAW->{
                url = url.newBuilder().apply {
                    if(endpoint.model.isNotBlank()) addQueryParameter(field(o.modelField), endpoint.model)
                    language(endpoint)?.let { addQueryParameter(field(o.languageField), it) }
                }.build()
                file.asRequestBody("audio/wav".toMediaType())
            }
            SpeechHttpProtocol.GOOGLE_CLOUD->jsonBody(buildJsonObject{
                put("config",buildJsonObject{put("languageCode",endpoint.language.ifBlank {"en-US"});optional("model",endpoint.model)})
                put("audio",buildJsonObject{put("content",Base64.getEncoder().encodeToString(file.readBytes()))})
            })
            SpeechHttpProtocol.CUSTOM_JSON->jsonBody(buildJsonObject{put(field(o.audioField),Base64.getEncoder().encodeToString(file.readBytes()));optional(o.modelField,endpoint.model);language(endpoint)?.let{optional(o.languageField,it)}})
        }
        return auth(Request.Builder().url(url).post(body),endpoint,url).build()
    }
    fun at(value:JsonElement,path:String):JsonElement? {
        if(path.isBlank())return value
        var current:JsonElement?=value
        for(part in path.removePrefix("$.").split('.'))current=when(val v=current){is JsonObject->v[part];is JsonArray->part.toIntOrNull()?.let{v.getOrNull(it)};else->null}
        return current
    }
    fun transcript(raw:String,endpoint:SpeechHttpEndpoint):String {
        val value=json.parseToJsonElement(raw)
        val text=when(endpoint.options.protocol) {
            SpeechHttpProtocol.GOOGLE_CLOUD->(at(value,"results") as? JsonArray).orEmpty().mapNotNull{(at(it,"alternatives.0.transcript") as? JsonPrimitive)?.contentOrNull}.joinToString(" ")
            SpeechHttpProtocol.AZURE->(at(value,"DisplayText") ?: at(value,"NBest.0.Display"))?.jsonPrimitive?.contentOrNull
            SpeechHttpProtocol.DEEPGRAM->(at(value,"results.channels.0.alternatives.0.transcript") as? JsonPrimitive)?.contentOrNull
            else->(at(value,endpoint.options.responseTextPath) as? JsonPrimitive)?.contentOrNull
        }.orEmpty().trim()
        require(text.isNotEmpty()){"No speech recognized"};return text
    }
    fun audio(bytes:ByteArray,endpoint:SpeechHttpEndpoint):ByteArray = if(endpoint.options.protocol==SpeechHttpProtocol.GOOGLE_CLOUD || endpoint.options.audioResponse==SpeechAudioResponse.JSON_BASE64) {
        val value=json.parseToJsonElement(bytes.toString(Charsets.UTF_8));val encoded=(at(value,endpoint.options.responseAudioPath) as? JsonPrimitive)?.contentOrNull?:error("Audio field missing from response")
        Base64.getDecoder().decode(encoded)
    } else bytes
}
