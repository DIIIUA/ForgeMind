package com.forgemind.app.voice

import com.forgemind.app.llm.LlmHttpFactory
import com.forgemind.app.llm.cancelCallWithCoroutine
import kotlinx.coroutines.*
import okhttp3.*
import java.io.File
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/** Cancellable, bounded HTTP audio. Error bodies and URLs never become UI/log messages. */
class SpeechHttpTransport {

    /** Reading and playback overlap. JSON/Base64 remains a complete-response protocol. */
    suspend fun stream(endpoint: SpeechHttpEndpoint, text: String, pipe: SpeechAudioPipe,
        trace: SpeechPlaybackTrace, chunk: Int, requestOverride: Request? = null, nativePcm: Boolean = false,
        track: (Call, Boolean) -> Unit) = withContext(Dispatchers.IO) {
        val target = if(nativePcm) endpoint else SpeechHttpRequest.playbackEndpoint(endpoint)
        trace.event(chunk, "request_start", text.length)
        if (target.options.transport == com.forgemind.app.data.model.SpeechTransport.WEBSOCKET) {
            SpeechWebSocketTransport().stream(target, text, pipe, trace, chunk)
            return@withContext
        }
        try {
            val call = streamingClient.newCall(requestOverride ?: SpeechHttpRequest.tts(target,text))
            val hook = cancelCallWithCoroutine(call); track(call,true)
            try { call.execute().use { response ->
                if (!response.isSuccessful) error("TTS HTTP ${response.code}")
                val body = response.body ?: error("Empty audio response")
                val input = body.byteStream(); val buffer = ByteArray(8192)
                val jsonResponse = !nativePcm && (target.options.audioResponse == com.forgemind.app.data.model.SpeechAudioResponse.JSON_BASE64 ||
                    target.options.protocol == com.forgemind.app.data.model.SpeechHttpProtocol.GOOGLE_CLOUD)
                val whole = if (jsonResponse) ByteArrayOutputStream() else null
                var received = 0L
                if (!jsonResponse) pipe.begin(if (nativePcm) SpeechAudioFormat(com.forgemind.app.data.model.SpeechSocketAudio.PCM16,
                    24000,1,if(response.header("X-XTTS-Speed-Applied")=="1") target.speed else 1f)
                    else SpeechAudioFormat(target.options.audioFormat, target.options.pcmSampleRate,
                        target.options.pcmChannels, synthesisSpeed(target)))
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer); if (n < 0) break
                    if (n == 0) continue
                    if (received == 0L) trace.event(chunk,"first_byte",text.length)
                    received += n
                    if (whole != null) {
                        require(received <= 32L*1024*1024) { "Response is too large" }; whole.write(buffer,0,n)
                    } else {
                        pipe.writeAudio(buffer,0,n)
                        if(received==n.toLong()) trace.event(chunk,"audio_ready",text.length,pipe.receivedBytes(),pipe.bufferedBytes())
                    }
                }
                require(received > 0) { "Empty audio response" }
                if (whole != null) {
                    val responseBytes = whole.toByteArray()
                    val audio = SpeechHttpRequest.audio(responseBytes,target)
                    require(audio.isNotEmpty()) { "Empty audio response" }
                    val responseJson = kotlinx.serialization.json.Json.parseToJsonElement(responseBytes.toString(Charsets.UTF_8))
                    pipe.timings = SpeechTimings.parse(responseJson,text,target.options.responseTimingsPath)
                    pipe.begin(SpeechAudioFormat(target.options.audioFormat, target.options.pcmSampleRate,
                        target.options.pcmChannels,synthesisSpeed(target)))
                    pipe.writeAudio(audio)
                    trace.event(chunk,"audio_ready",text.length,pipe.receivedBytes(),pipe.bufferedBytes())
                }
                pipe.finish(); trace.event(chunk,"request_end",text.length,received)
            } } finally { track(call,false);hook.dispose() }
        } catch (ce: CancellationException) { pipe.close(); throw ce }
        catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val safe = IOException(safeError(e,"TTS")); pipe.fail(safe); throw safe
        }
    }


    suspend fun transcribe(endpoint:SpeechHttpEndpoint,file:File):String = withContext(Dispatchers.IO) {
        try {
            val call=client.newCall(SpeechHttpRequest.stt(endpoint,file));val hook=cancelCallWithCoroutine(call)
            try {call.execute().use {response->
                if(!response.isSuccessful)error("STT HTTP ${response.code}")
                SpeechHttpRequest.transcript(bounded(response,4*1024*1024).toString(Charsets.UTF_8),endpoint)
            }} finally{hook.dispose()}
        } catch(ce:CancellationException){throw ce}
        catch(e:Exception){currentCoroutineContext().ensureActive();throw IOException(safeError(e,"STT"))}
    }
    suspend fun synthesize(endpoint:SpeechHttpEndpoint,text:String,file:File,track:(Call,Boolean)->Unit) = withContext(Dispatchers.IO) {
        if (endpoint.options.transport == com.forgemind.app.data.model.SpeechTransport.WEBSOCKET) {
            SpeechWebSocketTransport().synthesize(endpoint, text, file)
            return@withContext
        }
        try {
            val call=client.newCall(SpeechHttpRequest.tts(endpoint,text));val hook=cancelCallWithCoroutine(call);track(call,true)
            try {call.execute().use {response->
                if(!response.isSuccessful)error("TTS HTTP ${response.code}")
                val bytes=SpeechHttpRequest.audio(bounded(response,32*1024*1024),endpoint)
                require(bytes.isNotEmpty()){"Empty audio response"};file.outputStream().use{it.write(bytes)}
            }}finally{track(call,false);hook.dispose()}
        }catch(ce:CancellationException){file.delete();throw ce}
        catch(e:Exception){file.delete();currentCoroutineContext().ensureActive();throw IOException(safeError(e,"TTS"))}
    }
    companion object {
        fun synthesisSpeed(e: SpeechHttpEndpoint): Float = when(e.options.protocol) {
            com.forgemind.app.data.model.SpeechHttpProtocol.OPENAI -> if (SpeechHttpCatalog.isGroq(e)) 1f else e.speed
            com.forgemind.app.data.model.SpeechHttpProtocol.ELEVENLABS,
            com.forgemind.app.data.model.SpeechHttpProtocol.GOOGLE_CLOUD -> e.speed
            else -> 1f
        }
        private val streamingClient by lazy { LlmHttpFactory.baseClientBuilder().connectTimeout(20,TimeUnit.SECONDS)
            .readTimeout(120,TimeUnit.SECONDS).callTimeout(0,TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build() }
        // Reuse connections across chunks and STT calls; do not create a pool per paragraph.
        private val client by lazy { LlmHttpFactory.baseClientBuilder().connectTimeout(20,TimeUnit.SECONDS)
        .readTimeout(120,TimeUnit.SECONDS).callTimeout(150,TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build() }
        fun bounded(response:Response,limit:Int):ByteArray {
            val source=response.body?.source()?:error("Empty audio response")
            source.request(limit.toLong()+1);require(source.buffer.size<=limit){"Response is too large"}
            return source.buffer.readByteArray()
        }
        private fun safeError(e:Exception,kind:String):String {
            val message=e.message.orEmpty()
            return if(Regex("^(STT|TTS) HTTP [0-9]{3}$").matches(message))message
                else "$kind request failed (${e::class.java.simpleName})"
        }
    }
}
