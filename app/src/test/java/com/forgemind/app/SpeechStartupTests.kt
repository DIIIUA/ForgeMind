package com.forgemind.app

import com.forgemind.app.voice.StreamingSpeechText
import com.forgemind.app.voice.TtsManager
import com.forgemind.app.voice.cleanSpeechMarkdown
import org.junit.Assert.*
import org.junit.Test

class SpeechStartupTests {
    @Test fun `unpunctuated streaming text produces a small first phrase without waiting for finish`() {
        val text = "Рассказываю о задаче подробно и спокойно без знаков конца предложения ".repeat(18).trim()
        val stream = StreamingSpeechText(160, 420)
        val parts = stream.append(text)
        assertTrue(parts.isNotEmpty())
        assertTrue(parts.first().length <= 160)
        val all = parts + stream.append("",finish=true)
        assertEquals(cleanSpeechMarkdown(text),all.joinToString(" "))
    }

    @Test fun `idle flush releases complete words and preserves the incomplete last word`() {
        val stream = StreamingSpeechText(160,420)
        val initial = "Сейчас я проверю настройки озвучивания и объясню причи"
        assertTrue(stream.append(initial).isEmpty())
        val first = stream.append("",flushPartial=true)
        assertTrue(first.isNotEmpty())
        assertFalse(first.joinToString(" ").contains("причи"))
        val rest = stream.append("ну задержки.",finish=true)
        assertEquals(initial+"ну задержки.",(first+rest).joinToString(" "))
    }

    @Test fun `fast startup never reads hidden fence or tool blocks including split markers`() {
        val stream = StreamingSpeechText(64,96)
        val spoken = mutableListOf<String>()
        listOf("Проверяем быстрый запуск и сохраняем весь полезный текст перед блоком ","``","`kotlin\nSECRET_CODE_1\n","``","`\n", "<tool_", "call>{\"secret\":\"SECRET_TOOL_2\"}","</tool_call>","Чтение продолжается после служебных блоков.").forEach {
            spoken += stream.append(it)
            spoken += stream.append("",flushPartial=true)
        }
        spoken += stream.append("",finish=true)
        val all = spoken.joinToString(" ")
        assertFalse(all.contains("SECRET"))
        assertTrue(all.contains("Чтение продолжается"))
        assertTrue(all.contains("полезный текст"))
    }

    @Test fun `long ready reply keeps the first Edge synthesis request small`() {
        val text = "Это готовый длинный ответ для проверки начала воспроизведения. ".repeat(24)
        val parts = TtsManager.splitIntoProgressiveChunks(text,TtsManager.EDGE_FIRST_CHUNK_MAX_LEN,TtsManager.EDGE_CHUNK_MAX_LEN)
        assertTrue(parts.size > 1)
        assertTrue(parts.first().length <= 128)
        assertTrue(TtsManager.edgeRequestLimit(true) in 64..128)
        assertEquals(480,TtsManager.edgeRequestLimit(false))
        assertTrue(parts[0].length + 1 + parts[1].length > TtsManager.edgeRequestLimit(true))
    }
}
