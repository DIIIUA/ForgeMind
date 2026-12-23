package com.forgemind.app.voice

import com.forgemind.app.data.model.*
import kotlinx.serialization.json.*
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/** Response metadata selects the decoder, never an arbitrary default for unframed PCM. */
internal object SpeechResponseAudio {
    private fun mime(value:String?)=value.orEmpty().substringBefore(';').trim().lowercase()
    fun isJson(e:SpeechHttpEndpoint,contentType:String?):Boolean {
        if(OpenRouterSpeech.isEndpoint(e) && mime(contentType).startsWith("audio/")) return false
        return e.options.audioResponse==SpeechAudioResponse.JSON_BASE64 ||
            e.options.protocol==SpeechHttpProtocol.GOOGLE_CLOUD || OpenRouterSpeech.isEndpoint(e) && mime(contentType)=="application/json"
    }
    fun format(e:SpeechHttpEndpoint,contentType:String?,speed:Float):SpeechAudioFormat {
        val type=mime(contentType)
        if(type.startsWith("text/") || type=="application/json" || type.endsWith("+json")) throw IOException("TTS_RESPONSE_NOT_AUDIO")
        val encoding=when(type) {
            "audio/pcm","audio/x-pcm"->SpeechSocketAudio.PCM16
            "audio/mpeg","audio/mp3"->SpeechSocketAudio.MP3
            "audio/wav","audio/x-wav","audio/wave"->SpeechSocketAudio.WAV
            "audio/ogg","application/ogg","audio/opus"->SpeechSocketAudio.OGG
            "audio/flac","audio/x-flac"->SpeechSocketAudio.FLAC
            "audio/aac"->SpeechSocketAudio.AAC_ADTS
            else->e.options.audioFormat
        }
        fun parameter(name:String):Int? = contentType.orEmpty().split(';').drop(1).map {it.trim().split('=',limit=2)}
            .firstOrNull {it.size==2 && it[0].equals(name,true)}?.get(1)?.trim('"')?.toIntOrNull()
        val rate=parameter("rate") ?: parameter("samplerate") ?: e.options.pcmSampleRate
        val channels=parameter("channels") ?: e.options.pcmChannels
        if(rate !in 8000..192000 || channels !in 1..2) throw IOException("TTS_AUDIO_FORMAT_INVALID")
        return SpeechAudioFormat(encoding,rate,channels,speed)
    }
    data class Decoded(val bytes:ByteArray,val format:SpeechAudioFormat,val json:JsonElement?=null)
    fun decode(e:SpeechHttpEndpoint,contentType:String?,bytes:ByteArray,speed:Float):Decoded {
        if(!isJson(e,contentType)) return Decoded(bytes,format(e,contentType,speed))
        val root=Json.parseToJsonElement(bytes.toString(Charsets.UTF_8))
        val router=OpenRouterSpeech.isEndpoint(e)
        val audio=if(router) {
            val encoded=(root as? JsonObject)?.get("audio") as? JsonPrimitive
            if(encoded?.isString!=true) throw IOException("TTS_RESPONSE_NOT_AUDIO")
            Base64.getDecoder().decode(encoded.content)
        } else SpeechHttpRequest.audio(bytes,e)
        val media=if(router) ((root as? JsonObject)?.get("media_type") as? JsonPrimitive)?.contentOrNull else null
        return Decoded(audio,format(e,media,speed),root)
    }
    fun wavHeader(size:Int,rate:Int,channels:Int):ByteArray {
        require(channels in 1..2 && size>=0 && size% (channels*2)==0 && rate in 8000..192000)
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(size+36)
            .put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort())
            .putInt(rate).putInt(rate*channels*2).putShort((channels*2).toShort()).putShort(16)
            .put("data".toByteArray()).putInt(size).array()
    }
    fun waveContainer(bytes:ByteArray)=bytes.size>=12 && bytes.copyOfRange(0,4).contentEquals("RIFF".toByteArray()) &&
        bytes.copyOfRange(8,12).contentEquals("WAVE".toByteArray())
}
