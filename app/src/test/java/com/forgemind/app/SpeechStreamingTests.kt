package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.voice.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.Response
import okio.ByteString.Companion.toByteString
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.*

class SpeechStreamingTests {
    @Test fun nativeServiceLimitsDoNotLeakIntoCompatibleCustomServers() {
        val base=VoiceSettings(ttsProvider=TtsProviderType.CUSTOM_HTTP,
            openAiTtsUrl="https://api.openai.com/v1/audio/speech",ttsHttp=SpeechHttpOptions(protocol=SpeechHttpProtocol.OPENAI))
        assertEquals(4096,SpeechBatchPolicy.forSettings(base).nextChars)
        assertEquals(300,SpeechBatchPolicy.forSettings(base.copy(ttsHttp=base.ttsHttp.copy(maxInputChars=300))).nextChars)
        for(url in listOf("https://speech.example.org/tts","https://api.openai.com.example.org/tts"))
            assertEquals(Int.MAX_VALUE,SpeechBatchPolicy.forSettings(base.copy(openAiTtsUrl=url)).nextChars)
        for((model,limit) in mapOf("eleven_v4" to 100000,"eleven_v3" to 5000,"eleven_multilingual_v2" to 10000,
            "eleven_flash_v2_5" to 40000,"eleven_turbo_v2" to 30000,"custom_model" to Int.MAX_VALUE)) {
            val eleven=base.copy(openAiTtsUrl="https://api.elevenlabs.io/v1/text-to-speech/voice",openAiTtsModel=model,
                ttsHttp=SpeechHttpOptions(protocol=SpeechHttpProtocol.ELEVENLABS))
            assertEquals(limit,SpeechBatchPolicy.forSettings(eleven).nextChars)
            assertEquals(Int.MAX_VALUE,SpeechBatchPolicy.forSettings(eleven.copy(openAiTtsUrl="https://speech.example.org/tts")).nextChars)
        }
    }
    @Test fun oneModelUpdateKeepsAllReadySentencesInTheSameDispatchPacket() {
        val text="Первое предложение готово. Второе предложение тоже готово. Третье предложение уже здесь."
        val stream=StreamingSpeechText(minimumPartialChars=16)
        assertEquals(text,stream.appendReady(text))
        assertEquals("",stream.appendReady("",finish=true))
    }
    @Test fun readyResponseUsesOneRequestWithoutTheOldShortIntroduction() {
        val text = "Рано утром мы вышли к воде и увидели первые лучи солнца. " + "Затем мы спокойно продолжили путь вдоль реки. ".repeat(30)
        val policy = SpeechBatchPolicy.forSettings(VoiceSettings(ttsProvider=TtsProviderType.CUSTOM_HTTP))
        val parts=TtsManager.splitIntoProgressiveChunks(text,policy.firstChars,policy.nextChars)
        assertEquals(listOf(text.trim()),parts)
        assertEquals(0L,policy.coalesceWaitMs(false,true))
    }
    @Test fun explicitServiceLimitPreservesAllText() {
        val settings=VoiceSettings(ttsProvider=TtsProviderType.CUSTOM_HTTP,ttsHttp=SpeechHttpOptions(maxInputChars=350))
        val text=(1..200).joinToString(" ") {"word$it"}
        val policy=SpeechBatchPolicy.forSettings(settings)
        val parts=TtsManager.splitIntoProgressiveChunks(text,policy.firstChars,policy.nextChars)
        assertTrue(parts.all {it.length<=350});assertEquals(text,parts.joinToString(" "))
    }
    @Test fun bufferedPipePreservesOddNetworkBoundariesAndEOF() {
        val pipe=SpeechAudioPipe(8192);pipe.begin(SpeechAudioFormat(SpeechSocketAudio.PCM16))
        pipe.writeAudio(byteArrayOf(1));pipe.writeAudio(byteArrayOf(2,3,4));pipe.finish()
        assertArrayEquals(byteArrayOf(1,2,3,4),pipe.readBytes());assertEquals(-1,pipe.read())
    }
    @Test fun boundedPipeAppliesBackpressureAndCancelUnblocksWriter() {
        val pipe=SpeechAudioPipe(8192);val pool=Executors.newSingleThreadExecutor()
        try {
            val blocked=pool.submit<Boolean> {try {pipe.writeAudio(ByteArray(32768));false} catch(_:IOException){true}}
            val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(2)
            while(pipe.bufferedBytes()<8192 && System.nanoTime()<until) Thread.yield()
            assertEquals(8192,pipe.bufferedBytes());assertFalse(blocked.isDone)
            pipe.close();assertTrue(blocked.get(2,TimeUnit.SECONDS))
        } finally {pipe.close();pool.shutdownNow()}
    }
    @Test fun cancellingPipeAlsoUnblocksEmptyReader() {
        val pipe=SpeechAudioPipe();val pool=Executors.newSingleThreadExecutor()
        try {
            val result=pool.submit<Boolean> {try {pipe.read();false} catch(_:IOException){true}}
            pipe.close();assertTrue(result.get(2,TimeUnit.SECONDS))
        } finally {pool.shutdownNow()}
    }
    @Test fun httpAudioCanBeReadBeforeTheResponseHasFinished() = runBlocking {
        MockWebServer().use {server ->
            server.enqueue(MockResponse().setBody("1234567890123456").throttleBody(4,1,TimeUnit.SECONDS))
            server.start()
            val pipe=SpeechAudioPipe();val e=SpeechHttpEndpoint(SpeechEndpointRole.TTS,server.url("/speech").toString(),"","","ru","",SpeechHttpOptions(protocol=SpeechHttpProtocol.CUSTOM_JSON))
            val before=System.nanoTime()
            val job=launch(Dispatchers.IO) {SpeechHttpTransport().stream(e,"Synthetic",pipe,SpeechPlaybackTrace(),0) {_,_->}}
            try {
                // Separate request arrival from waiting for an audio response.
                assertNotNull(withContext(Dispatchers.IO) {server.takeRequest(10,TimeUnit.SECONDS)})
                val arrivalMs=(System.nanoTime()-before)/1_000_000
                withTimeout(2000) {pipe.format.await()}
                val first=withContext(Dispatchers.IO) {ByteArray(4).also {assertEquals(4,pipe.read(it))}}
                assertEquals("1234",first.toString(Charsets.UTF_8));assertFalse("Must not wait for the entire response",job.isCompleted)
                println("HTTP_STREAM_PROBE request_arrival_ms=$arrivalMs before_eof=true")
            } finally {job.cancel();pipe.close();job.join()}
        }
    }
    @Test fun binaryAndJsonResponseModesKeepTheirExistingContracts() = runBlocking {
        MockWebServer().use {server ->
            server.enqueue(MockResponse().setBody("""{"audio":"AQIDBA=="}"""));server.start()
            val e=SpeechHttpEndpoint(SpeechEndpointRole.TTS,server.url("/sync").toString(),"","","", "",SpeechHttpOptions(protocol=SpeechHttpProtocol.CUSTOM_JSON,audioResponse=SpeechAudioResponse.JSON_BASE64,responseAudioPath="audio"))
            val pipe=SpeechAudioPipe()
            val job=launch(Dispatchers.IO) {SpeechHttpTransport().stream(e,"Synthetic",pipe,SpeechPlaybackTrace(),0) {_,_->}}
            assertArrayEquals(byteArrayOf(1,2,3,4),withContext(Dispatchers.IO) {pipe.readBytes()});job.join()
        }
    }
    @Test fun alternateStreamAddressIsExplicitAndCannotRedirectCredentials() {
        val e=SpeechHttpEndpoint(SpeechEndpointRole.TTS,"https://tts.example/sync","","","","",SpeechHttpOptions())
        assertEquals(e,SpeechHttpRequest.playbackEndpoint(e))
        assertEquals("https://tts.example/stream",SpeechHttpRequest.playbackEndpoint(e.copy(options=e.options.copy(streamingUrl="/stream"))).url)
        assertThrows(IllegalArgumentException::class.java) {SpeechHttpRequest.playbackEndpoint(e.copy(options=e.options.copy(streamingUrl="https://other.example/stream")))}
        val saved=e.copy(options=e.options.copy(streamingUrl="/stream",audioResponse=SpeechAudioResponse.JSON_BASE64))
        assertEquals(SpeechAudioResponse.BINARY,SpeechHttpRequest.playbackEndpoint(saved).options.audioResponse)
        assertEquals(SpeechAudioResponse.JSON_BASE64,saved.options.audioResponse)
    }
    @Test fun additionalStreamAndTimingParametersAreOptInAndCannotReplaceText() {
        fun endpoint(o:SpeechHttpOptions)=SpeechHttpEndpoint(SpeechEndpointRole.TTS,"https://tts.example/speech","m","v","ru","",o)
        val base=SpeechHttpOptions(protocol=SpeechHttpProtocol.CUSTOM_JSON)
        val original=SpeechHttpRequest.tts(endpoint(base),"Test")
        assertNull(original.url.queryParameter("word_timestamps"))
        val request=SpeechHttpRequest.tts(endpoint(base.copy(requestExtraJson="""{"stream":true,"add_wav_header":false}""",requestTimings=false,timingParameter="word_timestamps")),"Test")
        val text=Buffer().also {request.body!!.writeTo(it)}.readUtf8();val json=Json.parseToJsonElement(text).jsonObject
        assertEquals("Test",json["text"]!!.jsonPrimitive.content);assertTrue(json["stream"]!!.jsonPrimitive.boolean)
        assertEquals("false",request.url.queryParameter("word_timestamps"))
        assertThrows(IllegalArgumentException::class.java) {SpeechHttpRequest.tts(endpoint(base.copy(requestExtraJson="""{"text":"replacement"}""")),"Test")}
    }
    @Test fun timingMetadataHasNoTextOrConnectionFields() {
        val events=mutableListOf<SpeechPlaybackEvent>();var now=0L
        val trace=SpeechPlaybackTrace(emit={events.add(it)},clockNanos={now})
        trace.event(0,"request_start",1107);now=1_844_000_000;trace.event(0,"first_byte",1107)
        assertEquals(1844L,events.last().elapsedMs);assertEquals(events.first().operationId,events.last().operationId)
        assertThrows(IllegalArgumentException::class.java) {trace.event(0,"https://private.invalid")}
    }
    @Test fun websocketFramesReachTheReaderBeforeDoneAndPreserveOddBoundaries() = runBlocking {
        MockWebServer().use {server ->
            val finish=CountDownLatch(1)
            server.enqueue(MockResponse().withWebSocketUpgrade(object:WebSocketListener() {
                override fun onMessage(ws:WebSocket,text:String) {
                    ws.send(byteArrayOf(1,2,3).toByteString());ws.send(byteArrayOf(4).toByteString())
                    finish.await(3,TimeUnit.SECONDS);ws.send("""{"type":"done"}""")
                }
            }));server.start()
            val e=SpeechHttpEndpoint(SpeechEndpointRole.TTS,server.url("/ws").toString(),"","","ru","",SpeechHttpOptions(transport=SpeechTransport.WEBSOCKET))
            val pipe=SpeechAudioPipe();val job=launch(Dispatchers.IO) {SpeechWebSocketTransport().stream(e,"Test",pipe,SpeechPlaybackTrace(),0)}
            try {
                withTimeout(2000) {pipe.format.await()}
                assertArrayEquals(byteArrayOf(1,2,3,4),withContext(Dispatchers.IO){pipe.readNBytes(4)})
                assertFalse(job.isCompleted);finish.countDown();job.join();assertEquals(-1,pipe.read())
            } finally {finish.countDown();job.cancel();pipe.close();job.join()}
        }
    }
    @Test fun edgeStreamNeverRetriesAudioThatWasAlreadyForwarded() = runBlocking {
        MockWebServer().use {server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object:WebSocketListener() {
                override fun onMessage(ws:WebSocket,text:String) {
                    if(!text.contains("Path:ssml")) return
                    val header="Path:audio\r\nContent-Type:audio/mpeg\r\n".toByteArray()
                    ws.send((byteArrayOf((header.size ushr 8).toByte(),header.size.toByte())+header+byteArrayOf(1,2,3,4)).toByteString())
                    ws.close(1000,"synthetic interrupted turn")
                }
                override fun onClosing(ws:WebSocket,code:Int,reason:String) {ws.close(1000,null)}
            }));server.start()
            val client=OkHttpClient.Builder().addInterceptor {chain -> chain.proceed(chain.request().newBuilder().url(server.url("/speech")).removeHeader("Cookie").build())}.build()
            val forwarded=java.io.ByteArrayOutputStream()
            try {
                val failure=runCatching {withTimeout(4000) {MicrosoftEdgeTtsClient.synthesizeMp3(client,"Synthetic speech","en-US-AriaNeural",onAudioChunk={forwarded.write(it)})}}.exceptionOrNull()
                assertNotNull(failure);assertArrayEquals(byteArrayOf(1,2,3,4),forwarded.toByteArray());assertEquals(1,server.requestCount)
            } finally {client.dispatcher.executorService.shutdown();client.connectionPool.evictAll()}
        }
    }
}
