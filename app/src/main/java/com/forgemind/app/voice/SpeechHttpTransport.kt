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
        val selected = if(nativePcm || endpoint.options.transport==com.forgemind.app.data.model.SpeechTransport.WEBSOCKET)
            endpoint else SpeechHttpRequest.playbackEndpoint(endpoint)
        trace.event(chunk, "request_start", text.length)
        try {
            val target = if(nativePcm || requestOverride!=null) selected else OpenRouterSpeech.prepareHttp(selected,catalogClient)
            if (target.options.transport == com.forgemind.app.data.model.SpeechTransport.WEBSOCKET) {
                SpeechWebSocketTransport().stream(target,text,pipe,trace,chunk)
                return@withContext
            }
            val call = streamingClient.newCall(requestOverride ?: SpeechHttpRequest.tts(target,text))
            val hook = cancelCallWithCoroutine(call); track(call,true)
            try { call.execute().use { response ->
                if (!response.isSuccessful) throw IOException(SpeechFailure.http("TTS",response,OpenRouterSpeech.isOrigin(target)))
                val body = response.body ?: error("Empty audio response")
                val input = body.byteStream(); val buffer = ByteArray(8192)
                val contentType=response.header("Content-Type")
                val jsonResponse = !nativePcm && SpeechResponseAudio.isJson(target,contentType)
                val whole = if (jsonResponse) ByteArrayOutputStream() else null
                var received = 0L
                val format=if(jsonResponse) null else if(nativePcm) SpeechAudioFormat(com.forgemind.app.data.model.SpeechSocketAudio.PCM16,
                    24000,1,if(response.header("X-XTTS-Speed-Applied")=="1") target.speed else 1f)
                    else SpeechResponseAudio.format(target,contentType,synthesisSpeed(target))
                if(format!=null) pipe.begin(format)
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
                    val decoded=SpeechResponseAudio.decode(target,contentType,responseBytes,synthesisSpeed(target))
                    val audio=decoded.bytes
                    require(audio.isNotEmpty()) { "Empty audio response" }
                    if(decoded.format.encoding==com.forgemind.app.data.model.SpeechSocketAudio.PCM16 && audio.size%(decoded.format.channels*2)!=0)
                        throw IOException("TTS_AUDIO_FORMAT_INVALID")
                    decoded.json?.let {pipe.timings=SpeechTimings.parse(it,text,target.options.responseTimingsPath)}
                    pipe.begin(decoded.format)
                    pipe.writeAudio(audio)
                    trace.event(chunk,"audio_ready",text.length,pipe.receivedBytes(),pipe.bufferedBytes())
                }
                if(format?.encoding==com.forgemind.app.data.model.SpeechSocketAudio.PCM16 && received%(format.channels*2)!=0L)
                    throw IOException("TTS_AUDIO_FORMAT_INVALID")
                pipe.finish(); trace.event(chunk,"request_end",text.length,received)
            } } finally { track(call,false);hook.dispose() }
        } catch (ce: CancellationException) { pipe.close(); throw ce }
        catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val safe = IOException(safeError(e,"TTS")); pipe.fail(safe); throw safe
        }
    }


    suspend fun transcribe(endpoint:SpeechHttpEndpoint,file:File):String = withContext(Dispatchers.IO) {
        if (endpoint.options.transport == com.forgemind.app.data.model.SpeechTransport.WEBSOCKET) {
            return@withContext SpeechSttWebSocketTransport().transcribe(endpoint, file)
        }
        try {
            val call=client.newCall(SpeechHttpRequest.stt(endpoint,file));val hook=cancelCallWithCoroutine(call)
            try {call.execute().use {response->
                if(!response.isSuccessful)throw IOException(SpeechFailure.http("STT",response,OpenRouterSpeech.isOrigin(endpoint)))
                SpeechHttpRequest.transcript(bounded(response,4*1024*1024).toString(Charsets.UTF_8),endpoint)
            }} finally{hook.dispose()}
        } catch(ce:CancellationException){throw ce}
        catch(e:Exception){currentCoroutineContext().ensureActive();throw IOException(safeError(e,"STT"))}
    }
    suspend fun synthesize(endpoint:SpeechHttpEndpoint,text:String,file:File,track:(Call,Boolean)->Unit) = withContext(Dispatchers.IO) {
        try {
            val target=OpenRouterSpeech.prepareHttp(endpoint,catalogClient)
            if(target.options.transport==com.forgemind.app.data.model.SpeechTransport.WEBSOCKET) {
                SpeechWebSocketTransport().synthesize(target,text,file)
                return@withContext
            }
            val call=client.newCall(SpeechHttpRequest.tts(target,text));val hook=cancelCallWithCoroutine(call);track(call,true)
            try {call.execute().use {response->
                if(!response.isSuccessful)throw IOException(SpeechFailure.http("TTS",response,OpenRouterSpeech.isOrigin(target)))
                val decoded=SpeechResponseAudio.decode(target,response.header("Content-Type"),bounded(response,32*1024*1024),synthesisSpeed(target))
                val bytes=decoded.bytes
                require(bytes.isNotEmpty()){"Empty audio response"}
                file.outputStream().use {
                    if(decoded.format.encoding==com.forgemind.app.data.model.SpeechSocketAudio.PCM16 && !SpeechResponseAudio.waveContainer(bytes))
                        it.write(SpeechResponseAudio.wavHeader(bytes.size,decoded.format.sampleRate,decoded.format.channels))
                    it.write(bytes)
                }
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
        private val catalogClient by lazy {streamingClient.newBuilder().readTimeout(20,TimeUnit.SECONDS).callTimeout(25,TimeUnit.SECONDS).build()}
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
            if(Regex("^Speech HTTP [0-9]{3}$").matches(message)) return "$kind HTTP ${message.takeLast(3)}"
            return if(Regex("^(?:(STT|TTS) HTTP [0-9]{3}|(?:STT|TTS)_[A-Z0-9_]+)$").matches(message))message
                else "$kind request failed (${e::class.java.simpleName})"
        }
    }
}
