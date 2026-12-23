package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.voice.*
import com.forgemind.app.voice.realtime.*
import kotlinx.coroutines.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Public catalog snapshots and local fake servers only. No owner accounts, audio or paid requests. */
class OpenRouterTtsTests {
    private val fish="fish-audio/s3-pro:free"
    private val heygen="heygen/heygen-voice-1-turbo:free"
    private val root=Json.parseToJsonElement(javaClass.classLoader!!.getResourceAsStream("openrouter/tts-public-20261223.json")!!
        .bufferedReader().use {it.readText()})
    private fun row(id:String)=OpenRouterSpeech.rows(root).single {it["id"]?.jsonPrimitive?.content==id}
    private fun info(id:String)=OpenRouterSpeech.modelInfo(row(id),false)!!
    private fun endpoint(model:String=fish,options:SpeechHttpOptions=SpeechHttpOptions())=SpeechHttpEndpoint(
        SpeechEndpointRole.TTS,"https://openrouter.ai/api/v1",model,"", "ru","",options)
    private fun body(request:Request)=Json.parseToJsonElement(Buffer().also {request.body!!.writeTo(it)}.readUtf8()).jsonObject
    private fun nativeRow(id:String="inworld/inworld-tts-2-realtime:free")=Json.parseToJsonElement("""{
        "id":"$id","name":"Synthetic native TTS",
        "input_modalities":[{"type":"text","max_characters":2000}],
        "output_modalities":[{"type":"audio","supported_parameters":{"voiceId":{"type":"enum","values":["voice-a","voice-b"]}}}],
        "endpoints":[{"event_schema":"inworld_tts"}]
    }""").jsonObject
    private fun rewriteClient(server:MockWebServer)=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .addInterceptor {chain->
            check(chain.request().url.host=="openrouter.ai")
            val old=chain.request().url
            chain.proceed(chain.request().newBuilder().url(server.url(old.encodedPath+(old.encodedQuery?.let {"?$it"} ?: ""))).build())
        }.build()
    private fun localNative(server:MockWebServer)=endpoint("inworld-tts-2",SpeechHttpOptions(
        transport=SpeechTransport.WEBSOCKET,auth=SpeechHttpAuth.NONE,webSocket=SpeechWebSocketOptions.inworldTts()))
        .copy(url=server.url("/native").toString(),voice="voice-a")

    @Test fun fishFreeNegotiatesAFramedFormatInsteadOfSendingDefaultPcmToAnUnknownDecoder() {
        val model=info(fish)
        assertFalse(model.voicesPublished);assertTrue(model.voices.isEmpty())
        assertEquals(listOf(SpeechSocketAudio.MP3,SpeechSocketAudio.PCM16),model.formats)
        val e=OpenRouterSpeech.prepare(endpoint(),model)
        assertEquals(SpeechSocketAudio.MP3,e.options.audioFormat)
        val wire=body(SpeechHttpRequest.tts(e,"Synthetic text"))
        assertEquals(fish,wire["model"]!!.jsonPrimitive.content)
        assertEquals("mp3",wire["response_format"]!!.jsonPrimitive.content)
        assertEquals("stream",wire["output_delivery"]!!.jsonPrimitive.content)
        assertFalse(wire.containsKey("speed"))
    }
    @Test fun heygenFreeUsesPublishedVoices44100PcmAndClientSideSpeed() {
        val model=info(heygen)
        assertEquals(10,model.voices.size);assertEquals("nadine",model.voices.first())
        val e=OpenRouterSpeech.prepare(endpoint(heygen).copy(speed=1.4f),model)
        assertEquals(44100,e.options.pcmSampleRate);assertEquals(SpeechSocketAudio.PCM16,e.options.audioFormat)
        assertEquals(1f,e.speed,0f)
        val wire=body(SpeechHttpRequest.tts(e.copy(voice="nadine"),"Synthetic text"))
        assertEquals("pcm",wire["response_format"]!!.jsonPrimitive.content);assertFalse(wire.containsKey("speed"))
        val format=SpeechResponseAudio.format(e,"audio/pcm",SpeechHttpTransport.synthesisSpeed(e))
        assertEquals(44100,format.sampleRate);assertEquals(1,format.channels);assertEquals(1f,format.synthesizedSpeed,0f)
    }
    @Test fun unsupportedExplicitHeygenFormatAndSpeedAreRejectedBeforeGeneration() {
        for(extra in listOf("""{"response_format":"mp3"}""","""{"speed":1.2}"""))
            assertThrows(IOException::class.java) {OpenRouterSpeech.prepare(endpoint(heygen,SpeechHttpOptions(requestExtraJson=extra)),info(heygen))}
    }
    @Test fun selectedModelDefaultsDoNotCopyAForeignVoiceOrRewriteKeys() {
        val before=VoiceSettings().copy(openAiTtsModel=fish,openAiTtsVoice="alloy",openAiTtsKey="synthetic-only",
            openAiTtsUrl="https://openrouter.ai/api/v1",ttsSpeed=1.4f)
        val option=OpenRouterSpeech.modelOptions(root,false).single {it.id==heygen}
        val next=OpenRouterSpeech.selectModel(before,option)
        assertEquals("nadine",next.openAiTtsVoice);assertEquals(44100,next.ttsHttp.pcmSampleRate)
        assertEquals(before.openAiTtsKey,next.openAiTtsKey);assertEquals(before.openAiTtsUrl,next.openAiTtsUrl)
        assertEquals(before.sttHttp,next.sttHttp);assertEquals(before.realtimeGemini,next.realtimeGemini)
        assertEquals("alloy",before.openAiTtsVoice)
    }
    @Test fun nativeFreeModelIsASeparateTtsWireAndKeepsItsFreeIdentifier() {
        val catalog=JsonObject(mapOf("data" to JsonArray(listOf(nativeRow(),nativeRow().toMutableMap().let {
            it["id"]=JsonPrimitive("other/conversation");it["endpoints"]=JsonArray(listOf(buildJsonObject {put("event_schema","openai_realtime")}));JsonObject(it)
        }))))
        val option=OpenRouterSpeech.modelOptions(catalog,true).single()
        val next=OpenRouterSpeech.selectModel(VoiceSettings(),option)
        assertTrue(next.openAiTtsModel.endsWith(":free"));assertEquals(SpeechTransport.WEBSOCKET,next.ttsHttp.transport)
        assertEquals(SpeechSocketProtocol.INWORLD_TTS,next.ttsHttp.webSocket.wireProtocol)
        assertEquals(0,next.ttsHttp.maxInputChars) // 2000 is a frame limit, not a whole-utterance split.
        val e=SpeechHttpRequest.endpoint(next.copy(ttsProvider=TtsProviderType.CUSTOM_HTTP,openAiTtsUrl="https://openrouter.ai/api/v1"),SpeechEndpointRole.TTS)
        assertEquals(option.id,SpeechWebSocketTransport.url(e).queryParameter("model"))
        assertEquals("/api/alpha/realtime",SpeechWebSocketTransport.url(e).encodedPath)
    }
    @Test fun selectedVoiceDetailAcceptsBareObjectAndDataWrappersWithoutMixingModels() {
        for(value in listOf(row(heygen),buildJsonObject {put("data",row(heygen))},root))
            assertEquals(info(heygen).voices,OpenRouterSpeech.voices(value,heygen,false).map {it.id})
        assertTrue(OpenRouterSpeech.voices(root,"missing/model",false).isEmpty())
        val url=OpenRouterSpeech.detailUrl(endpoint(heygen))!!
        assertEquals("/api/v1/audio/speech/models/heygen/heygen-voice-1-turbo:free",url.encodedPath)
        assertNull(OpenRouterSpeech.detailUrl(endpoint("../unsafe/other")))
    }
    @Test fun nativeWirePipelinesTextAndFinishesOnlyWhenItsOwnContextIsClosed() {
        val e=endpoint("inworld/inworld-tts-2-realtime:free",SpeechHttpOptions(transport=SpeechTransport.WEBSOCKET,
            webSocket=SpeechWebSocketOptions.inworldTts())).copy(voice="voice-a")
        val wire=InworldTtsWire(e,"context-one")
        val create=Json.parseToJsonElement(wire.create()).jsonObject["create"]!!.jsonObject
        assertFalse(create.containsKey("modelId"));assertEquals("PCM",create["audioConfig"]!!.jsonObject["audioEncoding"]!!.jsonPrimitive.content)
        val text="a".repeat(1999)+"\uD83D\uDE00"+"b".repeat(2200)
        val frames=wire.textFrames(text).map {Json.parseToJsonElement(it).jsonObject["sendText"]!!.jsonObject["text"]!!.jsonPrimitive.content}
        assertEquals(text,frames.joinToString(""));assertTrue(frames.all {it.length<=2000})
        assertFalse(frames.first().last().isHighSurrogate())
        fun packet(value:String)=wire.decode(Json.parseToJsonElement(value))
        assertFalse(packet("""{"result":{"contextId":"context-one","flushCompleted":{},"status":{"code":0}}}""").done)
        assertFalse(packet("""{"result":{"contextId":"other","contextClosed":{}}}""").done)
        assertTrue(packet("""{"result":{"contextId":"context-one","contextClosed":{},"status":{"code":0}}}""").done)
        assertThrows(IOException::class.java) {packet("""{"result":{"contextId":"context-one","status":{"code":3,"message":"DO_NOT_EXPOSE"}}}""")}
    }
    @Test fun nativeDirectServiceReceivesItsModelWhileOpenRouterSelectsItInTheUrl() {
        val e=endpoint("inworld-tts-2",SpeechHttpOptions(webSocket=SpeechWebSocketOptions.inworldTts())).copy(url="https://api.inworld.ai/tts/v1",voice="voice-a")
        val create=Json.parseToJsonElement(InworldTtsWire(e,"one").create()).jsonObject["create"]!!.jsonObject
        assertEquals("inworld-tts-2",create["modelId"]!!.jsonPrimitive.content)
        assertEquals(SpeechSocketProtocol.GENERIC,Json.decodeFromString<SpeechWebSocketOptions>("""{"profile":"custom"}""").wireProtocol)
    }
    @Test fun responseMimeSelectsRawPcmClockAndRejectsDocumentsBeforeTheDecoder() {
        val e=endpoint().copy(url="https://custom.example/speech")
        val format=SpeechResponseAudio.format(e,"audio/pcm; rate=44100; channels=1",1f)
        assertEquals(SpeechSocketAudio.PCM16,format.encoding);assertEquals(44100,format.sampleRate)
        for(mime in listOf("application/json","text/html","text/event-stream"))
            assertEquals("TTS_RESPONSE_NOT_AUDIO",assertThrows(IOException::class.java) {SpeechResponseAudio.format(e,mime,1f)}.message)
        assertThrows(IOException::class.java) {SpeechResponseAudio.format(e,"audio/pcm; rate=0",1f)}
    }
    @Test fun bufferedRouterTimingsRemainAudioAndCannotTurnASignedUrlIntoADecoderInput() {
        val e=OpenRouterSpeech.prepare(endpoint(heygen),info(heygen))
        val decoded=SpeechResponseAudio.decode(e,"application/json","""{"audio":"AQIDBA==","media_type":"audio/pcm","words":[{"text":"Hi","start":0,"end":0.2}]}""".toByteArray(),1f)
        assertArrayEquals(byteArrayOf(1,2,3,4),decoded.bytes);assertEquals(44100,decoded.format.sampleRate)
        assertEquals(1,SpeechTimings.parse(decoded.json!!,"Hi").size)
        assertThrows(IOException::class.java) {SpeechResponseAudio.decode(e,"application/json","""{"url":"https://untrusted.example/private-audio"}""".toByteArray(),1f)}
    }
    @Test fun actualRouterAudioMimeWinsOverALegacySavedJsonResponsePreference() {
        val e=endpoint(options=SpeechHttpOptions(audioResponse=SpeechAudioResponse.JSON_BASE64,responseAudioPath="oldField"))
        assertFalse(SpeechResponseAudio.isJson(e,"audio/mpeg"))
        assertEquals(SpeechSocketAudio.MP3,SpeechResponseAudio.decode(e,"audio/mpeg",byteArrayOf(1,2),1f).format.encoding)
        val json=SpeechResponseAudio.decode(e,"application/json","""{"audio":"AQI=","media_type":"audio/pcm"}""".toByteArray(),1f)
        assertArrayEquals(byteArrayOf(1,2),json.bytes)
        assertEquals(SpeechAudioResponse.JSON_BASE64,e.options.audioResponse) // Resolve does not write preferences.
    }
    @Test fun pcmFileFallbackWritesARealWaveHeaderAtTheAdvertisedRate() = runBlocking {
        MockWebServer().use {server->
            server.enqueue(MockResponse().setHeader("Content-Type","audio/pcm; rate=44100").setBody(Buffer().write(byteArrayOf(1,2,3,4))))
            server.start();val file=File.createTempFile("tts-pcm-", ".wav")
            try {
                SpeechHttpTransport().synthesize(endpoint().copy(url=server.url("/v1").toString()),"Synthetic",file) {_,_->}
                val data=file.readBytes();assertEquals(48,data.size);assertTrue(SpeechResponseAudio.waveContainer(data))
                assertEquals(44100,ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt(24))
                assertArrayEquals(byteArrayOf(1,2,3,4),data.copyOfRange(44,48))
            } finally {file.delete()}
        }
    }
    @Test fun httpPcmStreamsBeforeEofWithItsFormatAlreadyKnown() = runBlocking {
        MockWebServer().use {server->
            server.enqueue(MockResponse().setHeader("Content-Type","audio/pcm; rate=44100").setBody("1234567890123456").throttleBody(4,200,TimeUnit.MILLISECONDS))
            server.start();val pipe=SpeechAudioPipe()
            val job=launch(Dispatchers.IO) {SpeechHttpTransport().stream(endpoint().copy(url=server.url("/v1").toString()),"Synthetic",pipe,SpeechPlaybackTrace(),0) {_,_->}}
            try {
                val format=withTimeout(4000) {pipe.format.await()};assertEquals(SpeechSocketAudio.PCM16,format.encoding);assertEquals(44100,format.sampleRate)
                assertEquals(4,withContext(Dispatchers.IO) {pipe.read(ByteArray(4))});assertFalse(job.isCompleted)
            } finally {job.cancel();pipe.close();job.join()}
        }
    }
    @Test fun metadataLookupIsAnAuthenticatedGetCachedWithoutASecondGenerationRequest() = runBlocking {
        MockWebServer().use {server->
            server.enqueue(MockResponse().setHeader("Content-Type","application/json").setBody(row(heygen).toString()));server.start()
            val client=rewriteClient(server);val e=endpoint(heygen).copy(key="synthetic-"+UUID.randomUUID(),speed=1.4f)
            val first=OpenRouterSpeech.prepareHttp(e,client);val second=OpenRouterSpeech.prepareHttp(e,client)
            assertEquals(first,second);assertEquals(44100,first.options.pcmSampleRate);assertEquals(1,server.requestCount)
            val request=server.takeRequest();assertEquals("GET",request.method);assertNotNull(request.getHeader("Authorization"))
            assertTrue(request.path!!.contains("heygen-voice-1-turbo:free"));assertFalse(request.path!!.contains(e.key))
        }
    }
    @Test fun anExistingSavedModelCanResolveItsNativeProtocolWithoutRecreatingTheConnection() = runBlocking {
        MockWebServer().use {server->
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setHeader("Content-Type","application/json").setBody(nativeRow().toString()))
            server.start();val client=rewriteClient(server)
            val e=endpoint("inworld/inworld-tts-2-realtime:free").copy(key="synthetic-"+UUID.randomUUID(),voice="voice-a")
            val prepared=OpenRouterSpeech.prepareHttp(e,client)
            assertEquals(SpeechTransport.WEBSOCKET,prepared.options.transport)
            assertEquals(SpeechSocketProtocol.INWORLD_TTS,prepared.options.webSocket.wireProtocol)
            assertEquals(e.key,prepared.key);assertEquals(e.voice,prepared.voice)
            assertEquals(2,server.requestCount);assertEquals(SpeechTransport.HTTP,e.options.transport)
        }
    }
    @Test fun unavailablePublicMetadataCannotBlockPrivateModelsOrEraseAnExplicitNativeWire() = runBlocking {
        MockWebServer().use {server->
            repeat(2) {
                server.enqueue(MockResponse().setResponseCode(404))
                server.enqueue(MockResponse().setResponseCode(403))
            }
            server.start();val client=rewriteClient(server)
            val plain=endpoint("private/owner-preset").copy(key="synthetic-"+UUID.randomUUID(),voice="owner-voice")
            val prepared=OpenRouterSpeech.prepareHttp(plain,client)
            assertEquals(plain.model,prepared.model);assertEquals(plain.voice,prepared.voice)
            assertEquals(SpeechTransport.HTTP,prepared.options.transport)
            val native=plain.copy(key="synthetic-"+UUID.randomUUID(),options=plain.options.copy(
                transport=SpeechTransport.WEBSOCKET,webSocketPath="/api/alpha/realtime?model={model}",webSocket=SpeechWebSocketOptions.inworldTts()))
            assertEquals(native,OpenRouterSpeech.prepareHttp(native,client))
            assertEquals(4,server.requestCount)
        }
    }
    @Test fun nativeWebsocketDoesNotTreatFirstFlushAsTheEndOrWaitForAllAudioBeforePlayback() = runBlocking {
        MockWebServer().use {server->
            val release=CountDownLatch(1)
            server.enqueue(MockResponse().withWebSocketUpgrade(object:WebSocketListener() {
                var context=""
                override fun onMessage(ws:WebSocket,text:String) {
                    val obj=Json.parseToJsonElement(text).jsonObject;context=obj["contextId"]!!.jsonPrimitive.content
                    if(obj.containsKey("closeContext")) {
                        ws.send("""{"result":{"contextId":"$context","audioChunk":{"audioContent":"AQI="},"status":{"code":0}}}""")
                        ws.send("""{"result":{"contextId":"$context","flushCompleted":{}}}""")
                        check(release.await(5,TimeUnit.SECONDS))
                        ws.send("""{"result":{"contextId":"$context","audioChunk":{"audioContent":"AwQ="}}}""")
                        ws.send("""{"result":{"contextId":"$context","contextClosed":{}}}""")
                    }
                }
                override fun onClosing(ws:WebSocket,code:Int,reason:String) {ws.close(1000,null)}
            }));server.start();val pipe=SpeechAudioPipe()
            val job=launch(Dispatchers.IO) {SpeechWebSocketTransport().stream(localNative(server),"Synthetic",pipe,SpeechPlaybackTrace(),0)}
            try {
                assertEquals(SpeechSocketAudio.PCM16,withTimeout(4000) {pipe.format.await()}.encoding)
                val first=withContext(Dispatchers.IO) {ByteArray(2).also {assertEquals(2,pipe.read(it))}}
                assertArrayEquals(byteArrayOf(1,2),first);assertFalse(job.isCompleted)
                release.countDown();val rest=withContext(Dispatchers.IO) {pipe.readBytes()}
                assertArrayEquals(byteArrayOf(3,4),rest);withTimeout(4000) {job.join()}
            } finally {release.countDown();job.cancel();pipe.close();job.join()}
        }
    }
    @Test fun cancellingNativeTtsSendsCancelContextAndReleasesTheConnection() = runBlocking {
        MockWebServer().use {server->
            val ready=CountDownLatch(1);val cancelled=CountDownLatch(1)
            server.enqueue(MockResponse().withWebSocketUpgrade(object:WebSocketListener() {
                override fun onMessage(ws:WebSocket,text:String) {
                    val obj=Json.parseToJsonElement(text).jsonObject
                    if(obj.containsKey("closeContext")) ready.countDown()
                    if(obj.containsKey("cancelContext")) cancelled.countDown()
                }
                override fun onClosing(ws:WebSocket,code:Int,reason:String) {ws.close(1000,null)}
            }));server.start();val pipe=SpeechAudioPipe()
            val job=launch(Dispatchers.IO) {SpeechWebSocketTransport().stream(localNative(server),"Synthetic",pipe,SpeechPlaybackTrace(),0)}
            try {
                assertTrue(withContext(Dispatchers.IO) {ready.await(5,TimeUnit.SECONDS)})
                withTimeout(4000) {job.cancelAndJoin()}
                assertTrue(withContext(Dispatchers.IO) {cancelled.await(3,TimeUnit.SECONDS)})
            } finally {job.cancel();pipe.close();job.join()}
        }
    }
    @Test fun closingAFilledNativeAudioBufferCannotAbortTheCancelControlFrame() = runBlocking {
        MockWebServer().use {server->
            val cancelled=CountDownLatch(1)
            server.enqueue(MockResponse().withWebSocketUpgrade(object:WebSocketListener() {
                override fun onMessage(ws:WebSocket,text:String) {
                    val obj=Json.parseToJsonElement(text).jsonObject
                    if(obj.containsKey("closeContext")) {
                        val context=obj["contextId"]!!.jsonPrimitive.content
                        val data=java.util.Base64.getEncoder().encodeToString(ByteArray(32768) {1})
                        ws.send("""{"result":{"contextId":"$context","audioChunk":{"audioContent":"$data"}}}""")
                    }
                    if(obj.containsKey("cancelContext")) cancelled.countDown()
                }
                override fun onClosing(ws:WebSocket,code:Int,reason:String) {ws.close(1000,null)}
            }));server.start();val pipe=SpeechAudioPipe(8192)
            val job=launch(Dispatchers.IO) {SpeechWebSocketTransport().stream(localNative(server),"Synthetic",pipe,SpeechPlaybackTrace(),0)}
            try {
                withTimeout(5000) {while(pipe.bufferedBytes()<8192) delay(10)}
                pipe.close() // Player stop may precede cancellation reaching the waiting producer.
                withTimeout(4000) {job.join()}
                assertTrue(job.isCancelled)
                assertTrue(withContext(Dispatchers.IO) {cancelled.await(3,TimeUnit.SECONDS)})
            } finally {job.cancel();pipe.close();job.join()}
        }
    }
    @Test fun catalogMergesHttpAndNativeFreeModelsAndLoadsSelectedVoiceDetails() = runBlocking {
        MockWebServer().use {server->
            server.dispatcher=object:okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request:RecordedRequest):MockResponse {
                    val path=request.requestUrl!!.encodedPath
                    val body=when {
                        path=="/api/v1/audio/speech/models"->root.toString()
                        path=="/api/v1/models"->"""{"data":[{"id":"$fish"},{"id":"$heygen"}]}"""
                        path=="/api/alpha/realtime/models"->buildJsonObject {put("data",JsonArray(listOf(nativeRow())))}.toString()
                        path.endsWith("heygen-voice-1-turbo:free")->row(heygen).toString()
                        path.endsWith("s3-pro:free")->row(fish).toString()
                        else->return MockResponse().setResponseCode(404)
                    }
                    return MockResponse().setHeader("Content-Type","application/json").setBody(body)
                }
            };server.start();val client=rewriteClient(server)
            val catalog=SpeechHttpCatalog(clientFactory={rewriteClient(server)})
            val e=endpoint(heygen)
            val models=catalog.load(e,false)
            assertEquals(setOf(fish,heygen,"inworld/inworld-tts-2-realtime:free"),models.options.map {it.id}.toSet())
            assertNotNull(models.options.single {it.id==heygen}.ttsInfo)
            assertEquals(10,catalog.load(e,true).options.size)
            val fishVoices=catalog.load(endpoint(fish),true)
            assertEquals("catalog_voices_unpublished",fishVoices.issue);assertTrue(fishVoices.options.isEmpty())
        }
    }
}
