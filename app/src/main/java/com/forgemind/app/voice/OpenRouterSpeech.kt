package com.forgemind.app.voice

import com.forgemind.app.data.model.*
import com.forgemind.app.llm.cancelCallWithCoroutine
import com.forgemind.app.voice.realtime.VoiceCatalogOption
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import okhttp3.*
import java.io.IOException
import java.security.MessageDigest

/** Public model metadata only. Never persisted with credentials or used as proof of live access. */
data class OpenRouterTtsInfo(val id:String, val realtime:Boolean, val voices:List<String>,
    val voicesPublished:Boolean, val formats:List<SpeechSocketAudio>, val speedMin:Float?=null,
    val speedMax:Float?=null, val pcmRate:Int?=null, val maxCharacters:Int?=null) {
    fun preferredFormat() = listOf(SpeechSocketAudio.MP3,SpeechSocketAudio.WAV,SpeechSocketAudio.PCM16)
        .firstOrNull {it in formats} ?: formats.firstOrNull()
}

object OpenRouterSpeech {
    fun isOrigin(e:SpeechHttpEndpoint) = runCatching {SpeechHttpRequest.validateAddress(e.url).host=="openrouter.ai"}.getOrDefault(false)
    fun isEndpoint(e:SpeechHttpEndpoint) = e.options.protocol==SpeechHttpProtocol.OPENAI && isOrigin(e)
    fun realtimeTts(e:SpeechHttpEndpoint) = e.options.transport==SpeechTransport.WEBSOCKET &&
        e.options.webSocket.wireProtocol==SpeechSocketProtocol.INWORLD_TTS
    fun detailUrl(e:SpeechHttpEndpoint, realtime:Boolean=realtimeTts(e)):HttpUrl? {
        val parts=e.model.split('/')
        if(parts.size!=2 || parts.any {it.isBlank() || it in setOf(".","..") || it.any(Char::isISOControl)}) return null
        val path=if(realtime) "/api/alpha/realtime/models" else "/api/v1/audio/speech/models"
        return SpeechHttpRequest.validateAddress(e.url).newBuilder().encodedPath(path).query(null)
            .apply {parts.forEach {addPathSegment(it)}}.build()
    }
    fun rows(root:JsonElement):List<JsonObject> {
        val data=(root as? JsonObject)?.get("data") ?: root
        return when(data) {is JsonArray->data.filterIsInstance<JsonObject>();is JsonObject->listOf(data);else->emptyList()}
    }
    private fun JsonObject.text(key:String)=(this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    fun modelInfo(row:JsonObject, realtime:Boolean):OpenRouterTtsInfo? {
        val id=row.text("id");if(id.isBlank() || id.length>512 || id.any(Char::isISOControl)) return null
        val endpoints=(row["endpoints"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        if(realtime && endpoints.none {it.text("event_schema")=="inworld_tts"}) return null
        val modalities=buildList {
            addAll((row["output_modalities"] as? JsonArray).orEmpty())
            endpoints.filter { !realtime || it.text("event_schema")=="inworld_tts" }.forEach {
                addAll((it["output_modalities"] as? JsonArray).orEmpty())
            }
        }.filterIsInstance<JsonObject>().filter {it.text("type")==if(realtime) "audio" else "speech"}
        if(modalities.isEmpty()) return null
        val voices=linkedSetOf<String>();val formats=linkedSetOf<SpeechSocketAudio>()
        var voicesPublished=false;var min:Float?=null;var max:Float?=null
        fun values(v:JsonElement?):List<String> {
            val array=when(v) {is JsonArray->v;is JsonObject->(v["values"] ?: v["enum"]) as? JsonArray;else->null}
            return array.orEmpty().mapNotNull {(it as? JsonPrimitive)?.takeIf {x->x.isString}?.contentOrNull}
                .filter {it.isNotBlank() && it.length<=512 && !it.any(Char::isISOControl)}
        }
        fun scan(node:JsonElement?,depth:Int=0) {
            if(depth>8 || node !is JsonObject) return
            node.forEach {(key,value)->when(key) {
                "voice","voiceId","voice_id"->{val v=values(value);if(v.isNotEmpty()) voicesPublished=true;voices.addAll(v)}
                "response_format","audioEncoding"->values(value).mapNotNull(::audioFormat).forEach(formats::add)
                "speed","speakingRate"->{
                    val range=value as? JsonObject
                    (range?.get("min") as? JsonPrimitive)?.floatOrNull?.takeIf {it.isFinite() && it>0}?.let {min=it}
                    (range?.get("max") as? JsonPrimitive)?.floatOrNull?.takeIf {it.isFinite() && it>0}?.let {max=it}
                }
                "audio","output","properties","supported_parameters","audioConfig"->scan(value,depth+1)
            }}
        }
        modalities.forEach {scan(it["supported_parameters"])}
        val limit=if(realtime) null else (row["input_modalities"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .filter {it.text("type")=="text"}.mapNotNull {(it["max_characters"] as? JsonPrimitive)?.intOrNull?.takeIf {x->x>0}}.maxOrNull()
        // HeyGen's PCM clock is documented as 44.1 kHz mono; the catalog publishes only the codec.
        val rate=if(id.startsWith("heygen/heygen-voice-")) 44100 else null
        return OpenRouterTtsInfo(id,realtime,voices.toList(),voicesPublished,formats.toList(),min,max,rate,limit)
    }
    fun modelOptions(root:JsonElement,realtime:Boolean):List<VoiceCatalogOption> = rows(root).mapNotNull { row ->
        val info=modelInfo(row,realtime) ?: return@mapNotNull null
        VoiceCatalogOption(info.id,row.text("name").ifBlank {info.id}.take(180),row.text("description").take(400),ttsInfo=info)
    }.distinctBy {it.id}
    fun voices(root:JsonElement,model:String,realtime:Boolean):List<VoiceCatalogOption> = rows(root)
        .firstOrNull {it.text("id")==model}?.let {modelInfo(it,realtime)}?.voices.orEmpty().map {VoiceCatalogOption(it)}
    fun audioFormat(value:String):SpeechSocketAudio? = when(value.lowercase()) {
        "mp3"->SpeechSocketAudio.MP3;"pcm","pcm16","linear16"->SpeechSocketAudio.PCM16
        "wav"->SpeechSocketAudio.WAV;"opus","ogg","ogg_opus"->SpeechSocketAudio.OGG
        "flac"->SpeechSocketAudio.FLAC;"aac","aac_adts"->SpeechSocketAudio.AAC_ADTS;else->null
    }
    fun formatName(value:SpeechSocketAudio)=when(value) {
        SpeechSocketAudio.PCM16->"pcm";SpeechSocketAudio.OGG->"opus";SpeechSocketAudio.AAC_ADTS->"aac";else->value.name.lowercase()
    }
    fun selectModel(settings:VoiceSettings,option:VoiceCatalogOption):VoiceSettings {
        val info=option.ttsInfo ?: return settings.copy(openAiTtsModel=option.id,ttsHttp=settings.ttsHttp.copy(transport=SpeechTransport.HTTP))
        val old=settings.ttsHttp
        val voice=if(option.id!=settings.openAiTtsModel && info.voices.isNotEmpty() && settings.openAiTtsVoice !in info.voices)
            info.voices.first() else settings.openAiTtsVoice
        var next=old.copy(transport=if(info.realtime) SpeechTransport.WEBSOCKET else SpeechTransport.HTTP,
            audioFormat=info.preferredFormat(),pcmSampleRate=info.pcmRate ?: old.pcmSampleRate,
            maxInputChars=info.maxCharacters?.let {if(old.maxInputChars>0) minOf(old.maxInputChars,it) else it} ?: old.maxInputChars)
        if(info.realtime) next=next.copy(webSocket=SpeechWebSocketOptions.inworldTts(),
            webSocketPath="/api/alpha/realtime?model={model}")
        return settings.copy(openAiTtsModel=option.id,openAiTtsVoice=voice,ttsHttp=next)
    }
    fun prepare(e:SpeechHttpEndpoint,info:OpenRouterTtsInfo?):SpeechHttpEndpoint {
        if(info==null && e.options.transport==SpeechTransport.WEBSOCKET) return e
        if(info?.realtime==true) return e.copy(options=e.options.copy(transport=SpeechTransport.WEBSOCKET,
            webSocketPath="/api/alpha/realtime?model={model}",
            webSocket=if(e.options.webSocket.wireProtocol==SpeechSocketProtocol.INWORLD_TTS) e.options.webSocket else SpeechWebSocketOptions.inworldTts()))
        val extras=Json.parseToJsonElement(e.options.requestExtraJson.ifBlank {"{}"}).jsonObject
        val explicit=(extras["response_format"] as? JsonPrimitive)?.contentOrNull
        val format=explicit?.let {audioFormat(it) ?: throw IOException("TTS_UNSUPPORTED_FORMAT")}
            ?: e.options.audioFormat ?: info?.preferredFormat()
        if(format!=null && !info?.formats.isNullOrEmpty() && format !in info!!.formats) throw IOException("TTS_UNSUPPORTED_FORMAT")
        val explicitSpeed=extras["speed"]?.let {(it as? JsonPrimitive)?.floatOrNull
            ?.takeIf {v->v.isFinite() && v in .25f..4f} ?: throw IOException("TTS_UNSUPPORTED_SPEED")}
        if(info?.id?.startsWith("heygen/heygen-voice-")==true && explicitSpeed!=null && explicitSpeed!=1f)
            throw IOException("TTS_UNSUPPORTED_SPEED")
        val speed=if(info?.speedMin!=null && info.speedMax!=null && info.speedMin<=info.speedMax)
            (explicitSpeed ?: e.speed).coerceIn(info.speedMin,info.speedMax) else explicitSpeed ?: 1f
        return e.copy(speed=speed,options=e.options.copy(transport=if(info!=null) SpeechTransport.HTTP else e.options.transport,audioFormat=format,
            pcmSampleRate=if(format==SpeechSocketAudio.PCM16) info?.pcmRate ?: e.options.pcmSampleRate else e.options.pcmSampleRate,
            requestExtraJson=buildJsonObject {
                extras.forEach {(k,v)->put(k,v)}
                if(explicitSpeed!=null) put("speed",speed)
                if(format!=null) put("response_format",formatName(format))
                if(!extras.containsKey("output_delivery")) put("output_delivery","stream")
            }.toString()))
    }
    private data class Cached(val at:Long,val info:OpenRouterTtsInfo?)
    private val cache=linkedMapOf<String,Cached>()
    suspend fun prepareHttp(e:SpeechHttpEndpoint,client:OkHttpClient):SpeechHttpEndpoint {
        if(!isEndpoint(e) || e.role!=SpeechEndpointRole.TTS) return e
        val address=detailUrl(e,false) ?: return prepare(e,null)
        val identity=MessageDigest.getInstance("SHA-256").digest((address.toString()+"\u0000"+e.key+"\u0000"+e.extraHeaders.toSortedMap()).toByteArray())
            .joinToString(""){"%02x".format(it)}
        val now=System.nanoTime()
        val existing=synchronized(cache) {cache[identity]?.takeIf {now-it.at<(if(it.info==null) 30_000_000_000L else 600_000_000_000L)}}
        if(existing!=null) return prepare(e,existing.info)
        suspend fun lookup(url:HttpUrl,realtime:Boolean):Pair<Boolean,OpenRouterTtsInfo?> {
            val call=client.newCall(SpeechHttpRequest.auth(Request.Builder().url(url).get(),e,url).build())
            val hook=cancelCallWithCoroutine(call)
            return try {call.execute().use {response->
                if(response.code==404) true to null else {
                    if(!response.isSuccessful) throw IOException("TTS HTTP ${response.code}")
                    false to rows(Json.parseToJsonElement(SpeechHttpTransport.bounded(response,4*1024*1024).toString(Charsets.UTF_8)))
                        .firstOrNull {it.text("id")==e.model}?.let {modelInfo(it,realtime)}
                }
            }} finally {hook.dispose()}
        }
        val info=try {
            val (missing,httpInfo)=lookup(address,false)
            if(missing) detailUrl(e,true)?.let {lookup(it,true).second} else httpInfo
        } catch(cancelled:CancellationException) {throw cancelled}
        catch(_:Exception) {
            currentCoroutineContext().ensureActive()
            null // Discovery is optional: private/BYOK models may work without a public catalog entry.
        }
        currentCoroutineContext().ensureActive()
        synchronized(cache) {if(cache.size>=64) cache.remove(cache.keys.first());cache[identity]=Cached(now,info)}
        return prepare(e,info)
    }
}
