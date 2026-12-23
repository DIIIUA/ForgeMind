package com.forgemind.app.voice

import com.forgemind.app.data.model.*
import kotlinx.serialization.json.*
import java.io.IOException
import java.util.Base64

/** Native speech synthesis, not a conversational model. One context belongs to one utterance. */
internal class InworldTtsWire(private val endpoint:SpeechHttpEndpoint,private val id:String) {
    private val config=endpoint.options.webSocket
    val appliedSpeed=endpoint.speed.coerceIn(.5f,1.5f)
    init {
        if(endpoint.voice.isBlank()) throw IOException("TTS_VOICE_REQUIRED")
        require(config.channels==1 && config.sampleRate in 8000..192000)
        require(config.audioFormat in setOf(SpeechSocketAudio.PCM16,SpeechSocketAudio.MP3))
    }
    private fun frame(key:String,value:JsonObject=buildJsonObject {})=buildJsonObject {put("contextId",id);put(key,value)}.toString()
    fun create()=frame("create",buildJsonObject {
        put("voiceId",endpoint.voice)
        if(!OpenRouterSpeech.isOrigin(endpoint) && endpoint.model.isNotBlank()) put("modelId",endpoint.model)
        put("autoMode",false)
        put("audioConfig",buildJsonObject {
            put("audioEncoding",when(config.audioFormat) {
                SpeechSocketAudio.PCM16->"PCM";SpeechSocketAudio.OGG->"OGG_OPUS";else->config.audioFormat.name
            })
            put("sampleRateHertz",config.sampleRate);put("speakingRate",appliedSpeed)
        })
    })
    fun textFrames(text:String):List<String> {
        require(text.isNotBlank())
        val result=mutableListOf<String>();var start=0
        while(start<text.length) {
            var end=minOf(start+2000,text.length)
            if(end<text.length && text[end-1].isHighSurrogate() && text[end].isLowSurrogate()) end--
            result.add(frame("sendText",buildJsonObject {put("text",text.substring(start,end))}));start=end
        }
        return result
    }
    fun finish()=frame("closeContext")
    fun cancel()=frame("cancelContext")
    data class Packet(val audio:ByteArray?=null,val done:Boolean=false)
    fun decode(event:JsonElement):Packet {
        val root=event as? JsonObject ?: throw IOException("TTS_WEBSOCKET_PROTOCOL")
        if(root["error"]!=null) throw IOException("TTS_WEBSOCKET_SERVER_ERROR")
        val result=root["result"] as? JsonObject ?: return Packet()
        val context=(result["contextId"] as? JsonPrimitive)?.contentOrNull ?: throw IOException("TTS_WEBSOCKET_PROTOCOL")
        if(context!=id) return Packet()
        val status=result["status"] as? JsonObject
        if(status?.containsKey("code")==true && (status["code"] as? JsonPrimitive)?.intOrNull!=0)
            throw IOException("TTS_WEBSOCKET_SERVER_ERROR")
        val chunk=result["audioChunk"] as? JsonObject
        val audio=if(chunk!=null) {
            val data=chunk["audioContent"] as? JsonPrimitive
            if(data?.isString!=true) throw IOException("TTS_WEBSOCKET_PROTOCOL")
            Base64.getDecoder().decode(data.content)
        } else null
        // A flush ends only a batch. Closing the context is the terminal event for all its audio.
        return Packet(audio,result["contextClosed"] is JsonObject)
    }
}
