package com.forgemind.app

import com.forgemind.app.voice.TtsManager
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.StringReader

class XttsSpeakerCatalogTests {
    @Test fun `escaped unicode and valid surrogate pair preserve speaker name`() {
        val raw = """{"\u0410\u043D\u043D\u0430 \uD83D\uDE00":{"speaker_embedding":[0.1]}}"""
        assertEquals(listOf("Анна 😀"), TtsManager.extractSpeakerNamesFromStream(StringReader(raw)))
        assertEquals("Анна 😀", TtsManager.extractSingleSpeakerJsonFromStream(StringReader(raw), "Анна 😀")!!.first)
    }

    @Test fun `invalid escape syntax has a bounded content-free error`() {
        for ((raw, code) in listOf(
            """{"\uGGGG":{}}""" to "INVALID_UNICODE_ESCAPE",
            """{"\uＦＦＦＦ":{}}""" to "INVALID_UNICODE_ESCAPE",
            "{\"\\u12" to "UNTERMINATED_UNICODE_ESCAPE",
            """{"\q":{}}""" to "INVALID_ESCAPE",
            "{\"line\nbreak\":{}}" to "UNESCAPED_CONTROL_CHARACTER",
        )) {
            val error = assertThrows(IOException::class.java) { TtsManager.extractSpeakerNamesFromStream(StringReader(raw)) }
            assertEquals("Invalid XTTS speaker catalog ($code)", error.message)
            assertFalse(error.message!!.contains(raw))
        }
    }

    @Test fun `truncated response is not a successful partial directory`() {
        for (raw in listOf("""{"voice":{"embedding":[1,2]""", """{"voice":"unfinished""", """{"voice":{}""")) {
            assertThrows(IOException::class.java) { TtsManager.extractSpeakerNamesFromStream(StringReader(raw)) }
        }
        assertThrows(IOException::class.java) { TtsManager.extractSingleSpeakerJsonFromStream(StringReader("""{"voice":{"embedding":[1,2]"""), "voice") }
    }

    @Test fun `empty valid catalog stays empty and wrong top level is an error`() {
        assertEquals(emptyList<String>(), TtsManager.extractSpeakerNamesFromStream(StringReader("{}")))
        assertNull(TtsManager.extractSingleSpeakerJsonFromStream(StringReader("{}"), null))
        for (raw in listOf("", "[]", "unrelated response"))
            assertThrows(IOException::class.java) { TtsManager.extractSpeakerNamesFromStream(StringReader(raw)) }
    }
}
