package com.forgemind.app

import com.forgemind.app.voice.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SpeechTimingTests {
    @Test fun sampleOffsetsReferToThisAudioAndRepeatedWordsStayInOrder() {
        val data=Json.parseToJsonElement("""{"sample_rate":24000,"alignment":"whisper-small-forced","segments":[{"words":[{"text":"Да","char_start":0,"start_sample":0,"end_sample":2400}]},{"words":[{"text":"Да","char_start":0,"start_sample":4800,"end_sample":7200}]}]}""")
        val words=SpeechTimings.parse(data,"Да. Да.")
        assertEquals(2,words.size);assertEquals(0,words[0].textStart);assertEquals(4,words[1].textStart)
        assertEquals(100000L,words[0].endUs);assertEquals(200000L,words[1].startUs)
        assertEquals(SpeechTimingSource.FORCED_ALIGNMENT,words[0].source)
    }
    @Test fun missingTimesAndDifferentTextNeverBecomeInventedWordPositions() {
        val data=Json.parseToJsonElement("""{"sample_rate":24000,"words":[{"text":"lost","start_sample":null,"end_sample":null},{"text":"other","start":0,"end":1}]}""")
        assertTrue(SpeechTimings.parse(data,"Actual words").isEmpty())
    }
    @Test fun characterTimingsHandleUnicodeOffsetsAndWordGaps() {
        val data=Json.parseToJsonElement("""{"alignment":{"characters":["H","i"," ","🙂"],"character_start_times_seconds":[0,0.1,0.2,0.4],"character_end_times_seconds":[0.1,0.2,0.3,0.5]}}""")
        val words=SpeechTimings.parse(data,"Hi 🙂")
        assertEquals(2,words.size);assertEquals(3,words[1].textStart);assertEquals(5,words[1].textEnd)
        assertNull(SpeechTimings.current(words,300000));assertEquals(words[1],SpeechTimings.current(words,450000))
        assertNull(SpeechTimings.current(words,500000))
    }
    @Test fun characterTimingsMustMatchTheActualSpeechText() {
        val data=Json.parseToJsonElement("""{"alignment":{"characters":["A"],"character_start_times_seconds":[0],"character_end_times_seconds":[1]}}""")
        assertTrue(SpeechTimings.parse(data,"B").isEmpty())
    }
    @Test fun explicitCustomPathIsSupportedWithoutDependingOnAnEndpointName() {
        val data=Json.parseToJsonElement("""{"result":{"timings":[{"word":"Hello","start_ms":20,"end_ms":800}]}}""")
        val words=SpeechTimings.parse(data,"Hello world","result.timings")
        assertEquals(20000L,words.single().startUs);assertEquals(800000L,words.single().endUs)
    }
    @Test fun backwardsOrInvalidTimesAreRejected() {
        val data=Json.parseToJsonElement("""{"words":[{"text":"One","start":0,"end":1},{"text":"two","start":0.2,"end":0.9},{"text":"three","start":2,"end":1}]}""")
        assertEquals(1,SpeechTimings.parse(data,"One two three").size)
    }
    @Test fun protocolFrameSplittingUsesEncodedBytesAndPreservesUnicode() {
        val text=(1..400).joinToString(" ") {"🙂 слово$it & <tag>"}
        fun bytes(s:String)=s.replace("&","&amp;").replace("<","&lt;").toByteArray().size+100
        val parts=SpeechRequestFrames.split(text,1024,::bytes)
        assertTrue(parts.all {bytes(it)<=1024});assertEquals(text,parts.joinToString(" "))
        assertTrue(parts.none {it.last().isHighSurrogate() || it.first().isLowSurrogate()})
    }
    @Test fun edgeReadyReplyHasNoTinyFirstPartAndOnlySplitsOversizedFrames() {
        val text="Первая короткая фраза. " + "Следующая фраза остаётся частью того же запроса. ".repeat(30)
        assertEquals(listOf(text.trim()),MicrosoftEdgeTtsClient.splitForRequest(text,"ru-RU-SvetlanaNeural"))
        val long="A & B привет 🙂. ".repeat(10000).trim()
        val parts=MicrosoftEdgeTtsClient.splitForRequest(long,"ru-RU-SvetlanaNeural")
        assertTrue(parts.size>1);assertEquals(long,parts.joinToString(" "))
        assertTrue(parts.all {MicrosoftEdgeTtsClient.buildSsml("ru-RU-SvetlanaNeural",MicrosoftEdgeTtsClient.sanitizeAndEscapeForSsml(it)).toByteArray().size<65536})
    }
}
