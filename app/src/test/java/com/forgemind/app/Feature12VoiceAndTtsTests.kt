package com.forgemind.app

import com.forgemind.app.data.model.SttProviderType
import com.forgemind.app.data.model.VoiceSettings
import com.forgemind.app.voice.MicrosoftEdgeTtsClient
import com.forgemind.app.voice.SttHallucinationFilter
import com.forgemind.app.voice.SttManager
import com.forgemind.app.voice.StreamingSpeechText
import com.forgemind.app.voice.TtsManager
import com.forgemind.app.voice.VoiceTempFileCleaner
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

class Feature12VoiceAndTtsTests {

    @Test
    fun `StreamingSpeechText does not stall or delete text on math less-than or arrows`() {
        val stream = StreamingSpeechText(firstChunkChars = 120, nextChunkChars = 240, skipCodeBlocks = true)
        val emitted = mutableListOf<String>()
        emitted += stream.append("Первое предложение готово. Второе предложение готово. Третье предложение готово. ")
        emitted += stream.append("Если x < 5 и y < 10, то стрелка <- ведёт дальше. ")
        emitted += stream.append("Четвёртое предложение должно сразу прозвучать без паузы! ")
        // Must have already emitted the sentences containing '<' BEFORE finish=true!
        val beforeFinish = emitted.joinToString(" ")
        assertTrue("Speech stalled on '<': $beforeFinish", beforeFinish.contains("Четвёртое предложение"))
        assertTrue(beforeFinish.contains("x < 5"))

        val tail = stream.append("", finish = true)
        val all = (emitted + tail).joinToString(" ")
        assertTrue(all.contains("Первое предложение"))
        assertTrue(all.contains("Четвёртое предложение"))
    }

    @Test
    fun `StreamingSpeechText honors skipCodeBlocks false while still hiding tool blocks`() {
        val stream = StreamingSpeechText(firstChunkChars = 120, nextChunkChars = 240, skipCodeBlocks = false)
        val out = stream.append("Начало. ```kotlin\nval answer = 42\n``` <tool_call>{\"x\":1}</tool_call> Конец.", finish = true)
        val all = out.joinToString(" ")
        assertTrue(all.contains("val answer = 42"))
        assertFalse(all.contains("\"x\":1"))
        assertTrue(all.contains("Конец."))
    }

    @Test
    fun `TtsManager computeStreamingDelta resyncs cleanly after retroactive tag stripping`() {
        // Tick 1: model emitted partial "<thi" before AgentEngine stripped <think>
        val (d1, c1) = TtsManager.computeStreamingDelta("", "Привет! <thi")
        assertEquals("Привет! <thi", d1)
        assertEquals("Привет! <thi", c1)

        // Tick 2: AgentEngine stripped <think>...</think>, leaving shorter "Привет! "
        val (d2, c2) = TtsManager.computeStreamingDelta(c1, "Привет! ")
        assertEquals("", d2)
        assertEquals("Привет! ", c2)

        // Tick 3: Next tokens arrive — speech MUST resume instead of stalling permanently!
        val (d3, c3) = TtsManager.computeStreamingDelta(c2, "Привет! Дальше всё работает.")
        assertEquals("Дальше всё работает.", d3)
        assertEquals("Привет! Дальше всё работает.", c3)
    }

    @Test
    fun `MicrosoftEdgeTtsClient escapes voice attribute, sets real xml lang, strips lone surrogates, and drops stray Z`() = runBlocking {
        val ssml = MicrosoftEdgeTtsClient.buildSsml(
            voice = "ru-RU-SvetlanaNeural'><bad>",
            escapedText = MicrosoftEdgeTtsClient.sanitizeAndEscapeForSsml("Привет \uD83D\uDE00 и \uD83D тест\u007F")
        )
        assertTrue(ssml.contains("xml:lang='ru-RU'"))
        assertFalse("Voice attribute was not escaped: $ssml", ssml.contains("'><bad>"))
        assertTrue("Valid emoji surrogate pair must be preserved", ssml.contains("\uD83D\uDE00"))
        assertFalse("Lone high surrogate must be stripped", ssml.contains("и \uD83D тест"))

        // Verify splitCodePointSafe never bisects emoji pairs
        val emojiRun = "\uD83D\uDE80".repeat(20)
        val pieces = TtsManager.splitCodePointSafe(emojiRun, 5)
        pieces.forEach { piece ->
            assertFalse(piece.first().isLowSurrogate())
            assertFalse(piece.last().isHighSurrogate())
        }
        assertEquals(emojiRun, pieces.joinToString(""))

        // Verify CJK sentence splitting
        val cjkChunks = TtsManager.splitIntoChunks("你好世界。这是第二句！第三句？", maxLen = 24)
        assertTrue(cjkChunks.isNotEmpty())
        assertTrue(cjkChunks.joinToString("").contains("这是第二句"))

        // Verify WebSocket frames omit stray 'Z' in X-Timestamp and disable unused sentenceBoundaryEnabled
        val frames = mutableListOf<String>()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    frames += text
                    if (text.contains("Path:ssml")) {
                        val header = "Path:audio\r\nContent-Type:audio/mpeg\r\n".toByteArray()
                        val audio = "FAKE_MP3_BYTES".toByteArray()
                        val frame = byteArrayOf((header.size ushr 8).toByte(), header.size.toByte()) + header + audio
                        webSocket.send(frame.toByteString())
                        webSocket.send("Path:turn.end\r\n\r\n")
                    }
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }
            }))
            server.start()
            val client = OkHttpClient.Builder()
                .readTimeout(10, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    chain.proceed(chain.request().newBuilder().url(server.url("/edge")).removeHeader("Cookie").build())
                }
                .build()
            try {
                val mp3 = MicrosoftEdgeTtsClient.synthesizeMp3(client, "Привет мир", "ru-RU-SvetlanaNeural")
                assertEquals("FAKE_MP3_BYTES", String(mp3))
                val configFrame = frames.first { it.contains("Path:speech.config") }
                val ssmlFrame = frames.first { it.contains("Path:ssml") }
                assertTrue(configFrame.contains("\"sentenceBoundaryEnabled\":\"false\""))
                assertFalse("Stray Z must not appear in X-Timestamp", ssmlFrame.contains("(Coordinated Universal Time)Z"))
                assertTrue(ssmlFrame.contains("xml:lang='ru-RU'"))
            } finally {
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }

    @Test
    fun `SttManager resolves provider-specific models, URLs, keys, and language codes cleanly`() {
        val groqDefault = VoiceSettings(
            sttProvider = SttProviderType.OPENAI_WHISPER,
            sttBaseUrl = "https://api.groq.com/openai/v1",
            sttModel = "whisper-large-v3-turbo",
            sttApiKey = "sk-openai-direct"
        )
        val openAiTarget = SttManager.resolveSttTarget(
            voice = groqDefault,
            provider = SttProviderType.OPENAI_WHISPER,
            groqProviderKey = "gsk_groq",
            openAiProviderKey = "sk-openai-provider"
        )
        assertEquals("https://api.openai.com/v1/audio/transcriptions", openAiTarget.url)
        assertEquals("gpt-4o-mini-transcribe", openAiTarget.model)
        assertEquals("sk-openai-direct", openAiTarget.apiKey)

        // Fallback to OpenAI while primary is ANDROID_SPEECH must NOT send voice.sttApiKey (which might be Groq's)
        val androidVoice = VoiceSettings(
            sttProvider = SttProviderType.ANDROID_SPEECH,
            sttApiKey = "gsk_stale_key",
            sttModel = "whisper-large-v3-turbo"
        )
        val fallbackOpenAi = SttManager.resolveSttTarget(
            voice = androidVoice,
            provider = SttProviderType.OPENAI_WHISPER,
            groqProviderKey = "gsk_groq",
            openAiProviderKey = "sk-real-openai"
        )
        assertEquals("sk-real-openai", fallbackOpenAi.apiKey)
        assertEquals("gpt-4o-mini-transcribe", fallbackOpenAi.model)

        // Custom blank URL returns blank so caller validates instead of crashing OkHttp
        val customBlank = SttManager.resolveSttTarget(
            voice = VoiceSettings(sttProvider = SttProviderType.CUSTOM_WHISPER, sttBaseUrl = "   "),
            provider = SttProviderType.CUSTOM_WHISPER
        )
        assertEquals("", customBlank.url)

        // Language normalization
        assertEquals("en", SttManager.normalizeWhisperLanguage("en-US"))
        assertEquals("ru", SttManager.normalizeWhisperLanguage("ru_RU"))
        assertNull(SttManager.normalizeWhisperLanguage("auto"))
        assertEquals("ru-RU", SttManager.normalizeAndroidSpeechLocale("ru"))
        assertEquals("uk-UA", SttManager.normalizeAndroidSpeechLocale("uk"))
        assertNull(SttManager.normalizeAndroidSpeechLocale("auto"))
    }

    @Test
    fun `SttHallucinationFilter removes stacked hallucinations and VoiceTempFileCleaner redacts secrets & sweeps old temp files`() {
        val stacked = "Привет, как дела? Продолжение следует. Подписывайтесь на канал!"
        assertEquals("Привет, как дела?", SttHallucinationFilter.clean(stacked))

        val leaked = "HTTP 401 Invalid token Bearer super_secret_token_999 and sk-live1234567890"
        val redacted = VoiceTempFileCleaner.redactSecrets(leaked, listOf("super_secret_token_999"))
        assertFalse(redacted.contains("super_secret_token_999"))
        assertFalse(redacted.contains("sk-live1234567890"))

        val tmpDir = createTempDir(prefix = "fm_voice_sweep_")
        try {
            val oldWav = File(tmpDir, "voice_in_old.wav").apply { writeText("old"); setLastModified(System.currentTimeMillis() - 60L * 60_000L) }
            val freshWav = File(tmpDir, "voice_in_fresh.wav").apply { writeText("new") }
            val unrelated = File(tmpDir, "keep_me.wav").apply { writeText("keep"); setLastModified(System.currentTimeMillis() - 60L * 60_000L) }

            val removed = VoiceTempFileCleaner.sweepOrphanedTempFiles(tmpDir, maxAgeMs = 30L * 60_000L)
            assertEquals(1, removed)
            assertFalse(oldWav.exists())
            assertTrue(freshWav.exists())
            assertTrue(unrelated.exists())
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
