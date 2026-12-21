package com.forgemind.app

import com.forgemind.app.agent.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.model.*
import com.forgemind.app.voice.realtime.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.mockwebserver.*
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class SparkContextTests {
    private val chat=ChatSessionEntity("a","A",chatMode="spark")
    private val noArchive=ChatArchiveContext("",0,false)
    private fun message(n:Int,text:String="Message $n",role:String="USER")=ChatMessageEntity("m$n","a",n,role,text)
    private fun prepare(messages:List<ChatMessageEntity>,options:RealtimeContextSettings=RealtimeContextSettings(),
        session:ChatSessionEntity=chat,archive:ChatArchiveContext=noArchive)=VoiceContextPolicy.prepare(session,messages,archive,options,RealtimeVoiceProtocol.GEMINI_LIVE,5000)

    @Test fun expandedHistoryIncludesOlderOriginalsBeyondTwelveMessagesAndTwelveThousandCharacters() {
        val originals=(1..60).map {message(it,"$it:"+"Long content ".repeat(100))}
        val result=prepare(originals)
        assertEquals(60,result.included);assertEquals(0,result.omitted)
        assertTrue(result.text.length>12000);assertTrue(result.text.contains("message_id=m1;"))
        assertEquals(originals.first().content,"1:"+"Long content ".repeat(100))
    }
    @Test fun smallBudgetKeepsWholeRecentMessagesAndAnExplicitRecallNotice() {
        val originals=(1..40).map {message(it,"START-$it "+"text".repeat(400)+" END-$it")}
        val result=prepare(originals,RealtimeContextSettings(startupTokenBudget=18000))
        assertTrue(result.included in 1..39);assertEquals(40-result.included,result.omitted)
        assertTrue(result.text.contains(originals.last().content));assertFalse(result.text.contains("START-1 "))
        assertTrue(result.text.contains("chat_read_session"));assertTrue(result.estimatedTokens<18000)
    }
    @Test fun oversizedOriginalIsReferencedRatherThanCutInTheMiddle() {
        val huge=message(1,"FULL-START"+"X".repeat(100000)+"FULL-END")
        val result=prepare(listOf(huge,message(2,"recent")),RealtimeContextSettings(startupTokenBudget=16000))
        assertEquals(1,result.included);assertEquals(1,result.omitted)
        assertFalse(result.text.contains("FULL-START"));assertTrue(huge.content.endsWith("FULL-END"))
    }
    @Test fun exclusionsErrorsStreamingAndOtherChatsNeverEnterTheSeed() {
        val result=prepare(listOf(message(1),message(2).copy(excludedFromContext=true),message(3).copy(isStreaming=true),
            message(4).copy(isError=true),message(5).copy(sessionId="other")))
        assertEquals(1,result.included);assertEquals(0,result.omitted)
        assertFalse(result.text.contains("message_id=m2;"));assertFalse(result.text.contains("message_id=m5;"))
    }
    @Test fun verifiedChatSummaryAndNewOriginalsKeepTheirDistinctRoles() {
        val archive=ChatArchiveContext("Saved summary",5,false)
        val result=prepare((1..8).map {message(it)},archive=archive)
        assertEquals(4,result.included);assertTrue(result.text.contains("Saved summary"))
        assertFalse(result.text.contains("message_id=m1;"));assertTrue(result.text.contains("message_id=m5;"))
        assertTrue(result.text.contains("not global user memory"))
    }
    @Test fun historyCanBeDisabledAndAnExplicitMessageCountIsHonoured() {
        val originals=(1..30).map {message(it)}
        assertEquals("",prepare(originals,RealtimeContextSettings(includeHistory=false)).text)
        val result=prepare(originals,session=chat.copy(historyMessageLimit=5))
        assertEquals(5,result.included);assertEquals(25,result.omitted)
    }
    @Test fun boundVoiceContextNeverOverwritesThePrimaryModelCounter()=runBlocking {
        val stored=mutableMapOf("ordinary" to 7000,"spark" to 1000)
        val write:suspend (String,Int)->Unit = {id,tokens->stored[id]=tokens}
        VoiceContextPolicy.persistChatEstimate(false,"ordinary",90000,write)
        assertEquals(7000,stored["ordinary"])
        VoiceContextPolicy.persistChatEstimate(true,"spark",48000,write)
        assertEquals(48000,stored["spark"]);assertEquals(7000,stored["ordinary"])
    }
    @Test fun existingProfilesDeserializeWithSafeDefaultsAndCustomBudgetsSurviveRoundTrip() {
        val profile=Json.decodeFromString<RealtimeVoiceProfile>("""{"model":"custom"}""")
        assertEquals(RealtimeContextSettings(),profile.context)
        val config=SparkChatConfig("connection","voice",RealtimeContextSettings(startupTokenBudget=1_000_000))
        assertEquals(config,SparkChatConfig.decode(config.encode()))
        assertNull(SparkChatConfig.decode("""{"speechConnectionId":"old"}""").context)
    }
    @Test fun protocolsReceiveOnlyTheirOwnContextSettings() {
        val options=RealtimeContextSettings(triggerTokens=64000,targetTokens=32000)
        val google=RealtimeWire(VoiceSettings().realtimeGemini.copy(context=options)).setup("instructions")["setup"]!!.jsonObject
        assertEquals(64000,google["contextWindowCompression"]!!.jsonObject["triggerTokens"]!!.jsonPrimitive.int)
        assertEquals(32000,google["contextWindowCompression"]!!.jsonObject["slidingWindow"]!!.jsonObject["targetTokens"]!!.jsonPrimitive.int)
        val openai=RealtimeWire(RealtimeVoiceProfile(context=options)).setup("instructions")["session"]!!.jsonObject
        assertEquals(.5,openai["truncation"]!!.jsonObject["retention_ratio"]!!.jsonPrimitive.double,0.0)
        for(protocol in listOf(RealtimeVoiceProtocol.GROK_VOICE,RealtimeVoiceProtocol.OPENAI_LEGACY)) {
            val setup=RealtimeWire(RealtimeVoiceProfile(protocol=protocol,context=options)).setup("instructions").toString()
            assertFalse(setup.contains("contextWindowCompression"));assertFalse(setup.contains("truncation"))
        }
    }
    @Test fun turningOffAutomaticManagementIsExplicitAndNeverDeletesChatHistory() {
        val options=RealtimeContextSettings(autoManage=false)
        assertFalse(RealtimeWire(VoiceSettings().realtimeGemini.copy(context=options)).setup("x").toString().contains("contextWindowCompression"))
        val openai=RealtimeWire(RealtimeVoiceProfile(context=options)).setup("x")["session"]!!.jsonObject
        assertEquals("disabled",openai["truncation"]!!.jsonPrimitive.content)
        assertEquals(1,prepare(listOf(message(1)),options).included)
    }
    @Test fun historyBootstrapNeverRequestsAnAnswerOnAnyProtocol() {
        for(protocol in RealtimeVoiceProtocol.entries) {
            val wire=RealtimeWire(RealtimeVoiceProfile(protocol=protocol,model="gemini-4-live"),hasInitialHistory=true)
            assertFalse(wire.initialHistory("quoted history").toString().contains("response.create"))
            if(protocol==RealtimeVoiceProtocol.GEMINI_LIVE) {
                assertTrue(wire.setup("i")["setup"]!!.jsonObject["historyConfig"]!!.jsonObject["initialHistoryInClientContent"]!!.jsonPrimitive.boolean)
                assertTrue(wire.initialHistory("quoted").single()["clientContent"]!!.jsonObject["turnComplete"]!!.jsonPrimitive.boolean)
            }
        }
        val old=RealtimeWire(VoiceSettings().realtimeGemini.copy(model="gemini-2.5-flash-native-audio"),hasInitialHistory=true)
        assertNull(old.setup("i")["setup"]!!.jsonObject["historyConfig"])
        assertFalse(old.initialHistory("quoted").single()["clientContent"]!!.jsonObject["turnComplete"]!!.jsonPrimitive.boolean)
    }
    @Test fun providerUsageIsNumericAndNotInventedFromAnAbsentField() {
        val g=RealtimeWire(VoiceSettings().realtimeGemini)
        assertEquals(listOf(VoiceEvent.ContextUsage(12000)),g.decode("""{"usageMetadata":{"promptTokenCount":12000}}"""))
        val o=RealtimeWire(RealtimeVoiceProfile())
        assertTrue(o.decode("""{"type":"response.done","response":{"status":"completed","usage":{"input_tokens":1234}}}""").contains(VoiceEvent.ContextUsage(1234)))
        assertFalse(o.decode("""{"type":"response.done","response":{"status":"completed"}}""").any {it is VoiceEvent.ContextUsage})
    }
    @Test fun invalidNativeThresholdsFailValidationInsteadOfResettingASavedChoice() {
        for(options in listOf(RealtimeContextSettings(startupTokenBudget=-1),RealtimeContextSettings(triggerTokens=100),
            RealtimeContextSettings(triggerTokens=32000,targetTokens=64000),RealtimeContextSettings(triggerTokens=129000))) {
            assertThrows(IllegalArgumentException::class.java) {options.validate(RealtimeVoiceProtocol.GEMINI_LIVE)}
        }
    }
    @Test fun largeHistoryLeavesTheSocketQueueBeforeLiveAudioStarts()=runBlocking {
        val server=MockWebServer();val received=LinkedBlockingQueue<String>()
        server.enqueue(MockResponse().withWebSocketUpgrade(object:WebSocketListener() {
            override fun onMessage(webSocket:WebSocket,text:String) {
                val frame=Json.parseToJsonElement(text).jsonObject
                received.add(frame.keys.single())
                if(frame["setup"]!=null) webSocket.send("""{"setupComplete":{}}""")
            }
            override fun onClosing(webSocket:WebSocket,code:Int,reason:String) {webSocket.close(code,reason)}
        }));server.start()
        val wire=RealtimeWire(VoiceSettings().realtimeGemini.copy(endpoint=server.url("/live").toString(),
            auth=RealtimeVoiceAuth.NONE,model="gemini-4-live"),hasInitialHistory=true)
        val client=RealtimeVoiceClient(wire,ProviderConfig("custom"),"instructions")
        try {
            client.connect();client.awaitReady()
            wire.initialHistory("К".repeat(350000)).forEach(client::send)
            client.awaitOutgoingDrained();client.audio("AQI=")
            assertEquals("setup",received.poll(5,TimeUnit.SECONDS))
            assertEquals("clientContent",received.poll(5,TimeUnit.SECONDS))
            assertEquals("realtimeInput",received.poll(5,TimeUnit.SECONDS))
        } finally {client.close();server.shutdown()}
    }
}
