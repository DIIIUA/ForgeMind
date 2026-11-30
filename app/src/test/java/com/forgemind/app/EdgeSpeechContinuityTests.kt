package com.forgemind.app

import com.forgemind.app.voice.MicrosoftEdgeTtsClient
import com.forgemind.app.voice.TtsManager
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test

/** Protocol and text-coverage checks; these do not exercise Android MediaPlayer. */
class EdgeSpeechContinuityTests {
    private fun enqueue(server: MockWebServer, audio: ByteArray, complete: Boolean) {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!text.contains("Path:ssml")) return
                if (audio.isNotEmpty()) {
                    val header = "Path:audio\r\nContent-Type:audio/mpeg\r\n".toByteArray()
                    val frame = byteArrayOf((header.size ushr 8).toByte(), header.size.toByte()) + header + audio
                    webSocket.send(frame.toByteString())
                }
                if (complete) webSocket.send("Path:turn.end\r\n\r\n")
                else webSocket.close(1000, "incomplete synthetic turn")
            }
        }))
    }

    private fun client(server: MockWebServer) = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS)
        .addInterceptor { chain -> chain.proceed(chain.request().newBuilder()
            .url(server.url("/synthetic-tts")).removeHeader("Cookie").build()) }.build()

    @Test fun partialAudioWithoutTurnEndIsRetriedInsteadOfAcceptedAsAParagraph() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            enqueue(server, "PARTIAL".toByteArray(), complete = false)
            val complete = "COMPLETE_SYNTHETIC_AUDIO".toByteArray()
            enqueue(server, complete, complete = true)
            val client = client(server)
            try {
                val actual = MicrosoftEdgeTtsClient.synthesizeMp3(client, "Synthetic speech", "en-US-AriaNeural")
                assertArrayEquals(complete, actual)
                assertEquals(2, server.requestCount)
            } finally { client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll() }
        }
    }

    @Test fun emptySynthesisForWordsCannotBeReportedAsSuccessfulSilentPlayback() = runBlocking {
        MockWebServer().use { server ->
            server.start(); repeat(4) { enqueue(server, ByteArray(0), complete = true) }
            val client = client(server)
            try {
                assertTrue(runCatching { MicrosoftEdgeTtsClient.synthesizeMp3(client, "Words must remain", "en-US-AriaNeural") }.isFailure)
                assertEquals(4, server.requestCount)
            } finally { client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll() }
        }
    }

    @Test fun allParagraphsRemainInBoundedFollowupRequests() {
        val original = (1..30).joinToString("\n\n") { "Абзац $it. Это текст для проверки непрерывной озвучки без потери конца ответа." }
        val chunks = TtsManager.splitIntoProgressiveChunks(original, TtsManager.edgeRequestLimit(true), TtsManager.edgeRequestLimit(false))
        assertTrue(chunks.first().length <= 160)
        assertTrue(chunks.drop(1).all { it.length <= 480 })
        assertEquals(original.split(Regex("\\s+")), chunks.joinToString(" ").split(Regex("\\s+")))
    }
}
