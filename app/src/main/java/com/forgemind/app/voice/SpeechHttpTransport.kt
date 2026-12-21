package com.forgemind.app.voice

import com.forgemind.app.llm.LlmHttpFactory
import com.forgemind.app.llm.cancelCallWithCoroutine
import kotlinx.coroutines.*
import okhttp3.*
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Cancellable, bounded HTTP audio. Error bodies and URLs never become UI/log messages. */
class SpeechHttpTransport {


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
