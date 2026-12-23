package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.llm.LlmToolSpec
import com.forgemind.app.voice.realtime.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sin

class SparkSchedulesAndOriginsTests {
    private val scheduleSchema=Json.parseToJsonElement("""{"type":"object","properties":{"action":{"type":"string","enum":["list","create","update","pause","enable","delete","run_now"]},"expected_revision":{"type":"integer"}},"required":["action"]}""").jsonObject
    private val schedule=LlmToolSpec("schedule_manage","Owner-confirmed application schedules",scheduleSchema)

    @Test fun schedulingHasAnExplicitNativeSchemaInEveryLiveProtocol() {
        for(protocol in RealtimeVoiceProtocol.entries) {
            val wire=RealtimeWire(RealtimeVoiceProfile(protocol=protocol),directApplicationTools=listOf(schedule))
            val root=wire.setup("test")
            val definitions=if(protocol==RealtimeVoiceProtocol.GEMINI_LIVE)
                root["setup"]!!.jsonObject["tools"]!!.jsonArray.flatMap {it.jsonObject["functionDeclarations"]!!.jsonArray}
                else root["session"]!!.jsonObject["tools"]!!.jsonArray.toList()
            val direct=definitions.map {it.jsonObject}.single {it["name"]?.jsonPrimitive?.content=="schedule_manage"}
            assertEquals(scheduleSchema,direct["parameters"])
            assertTrue(direct["description"]!!.jsonPrimitive.content.contains("owner approvals"))
        }
    }
    @Test fun disablingToolsAlsoRemovesTheDirectScheduleSurface() {
        for(protocol in RealtimeVoiceProtocol.entries) {
            val text=RealtimeWire(RealtimeVoiceProfile(protocol=protocol),false,directApplicationTools=listOf(schedule)).setup("test").toString()
            assertFalse(text.contains("schedule_manage"))
        }
    }
    @Test fun completeCommandNamesAndScheduleDiscoverySurviveALargeCatalogue() {
        val specs=listOf(schedule)+List(180) {LlmToolSpec("command_${it.toString().padStart(3,'0')}","",buildJsonObject {})}
        val guide=VoiceToolGuide.build(specs,true,true,12000)
        assertTrue(guide.length<=12000)
        assertTrue(guide.contains("SCHEDULES ARE AVAILABLE"))
        for(spec in specs) assertTrue(spec.name,guide.contains(spec.name))
        assertTrue(guide.contains("fresh owner confirmation"))
    }
    @Test fun scheduleEventsStayOutOfTheMicrophoneTextStreamForAllProtocols() {
        for(protocol in RealtimeVoiceProtocol.entries) {
            val frames=VoiceScheduledPrompt.frames(RealtimeWire(RealtimeVoiceProfile(protocol=protocol)),"run-one","Continue")
            assertFalse(frames.any {it["realtimeInput"]!=null})
            assertTrue(frames.toString().contains(VoiceScheduledPrompt.MARKER))
            assertTrue(frames.toString().contains("not a new human utterance"))
            if(protocol!=RealtimeVoiceProtocol.GEMINI_LIVE) assertEquals("system",frames.first()["item"]!!.jsonObject["role"]!!.jsonPrimitive.content)
        }
    }
    @Test fun textOnlyProviderCaptionsCannotManufactureHumanTurns() {
        val input=VoiceEvent.Transcript("",true,"Model speech mislabelled as input",true)
        val output=input.copy(user=false)
        assertFalse(VoiceTranscriptProvenance.acceptsProvider(input,false))
        assertTrue(VoiceTranscriptProvenance.acceptsProvider(output,false))
        assertTrue(VoiceTranscriptProvenance.acceptsProvider(input,true))
        // A real human quoting the assistant is preserved. There is no text-similarity rule.
        assertTrue(VoiceTranscriptProvenance.acceptsProvider(output.copy(user=true),true))
    }
    private fun sample(i:Int,rate:Int,other:Boolean=false):Short {
        val t=i.toDouble()/rate
        val v=if(other) sin(2*Math.PI*(311*t+67*t*t))+.4*sin(2*Math.PI*717*t)
            else sin(2*Math.PI*(173*t+51*t*t))+.3*sin(2*Math.PI*491*t)+.2*sin(2*Math.PI*919*t)
        return (v*9000).toInt().toShort()
    }
    private fun playback():ByteArray = ByteArray(24000*2).also {pcm ->
        for(i in 0 until 24000) {val v=sample(i,24000).toInt();pcm[2*i]=v.toByte();pcm[2*i+1]=(v shr 8).toByte()}
    }
    @Test fun actualSpeakerPcmEchoIsRecognizedAtBothLiveMicrophoneRates() {
        for(rate in listOf(16000,24000)) {
            val guard=VoicePlaybackEchoGuard(rate) {1000}
            val pcm=playback();guard.wrotePlayback(pcm,0,pcm.size)
            var detected=false
            for(start in 0 until rate/4 step rate/50) {
                val input=ShortArray(rate/50) {(sample(start+it,rate)*.35).toInt().toShort()}
                detected=guard.isPlaybackEcho(input,input.size) || detected
            }
            assertTrue("rate=$rate",detected)
        }
    }
    @Test fun differentHumanSpeechAndOverlappingBargeInAreNotSuppressed() {
        for(mixed in listOf(false,true)) {
            val guard=VoicePlaybackEchoGuard(16000) {1000};val pcm=playback();guard.wrotePlayback(pcm,0,pcm.size)
            for(start in 0 until 4000 step 320) {
                val input=ShortArray(320) {
                    val near=sample(start+it,16000,true).toDouble()
                    (near+if(mixed) sample(start+it,16000)*.4 else 0.0).toInt().toShort()
                }
                assertFalse("start=$start mixed=$mixed",guard.isPlaybackEcho(input,input.size))
            }
        }
    }
    @Test fun oldPlaybackAndSilenceCannotSuppressANewHumanTurn() {
        var now=1000L;val guard=VoicePlaybackEchoGuard(16000) {now};val pcm=playback()
        assertFalse(guard.isPlaybackEcho(ShortArray(320),320))
        guard.wrotePlayback(pcm,0,pcm.size)
        assertFalse(guard.isPlaybackEcho(ShortArray(960),960))
        now=1801
        assertFalse(guard.isPlaybackEcho(ShortArray(960){sample(it,16000)},960))
    }
}
