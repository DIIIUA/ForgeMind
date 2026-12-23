package com.forgemind.app.voice

import com.forgemind.app.data.model.SpeechEndpointRole
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Native Inworld STT. The same wire works through OpenRouter's realtime relay.
 * Uses the existing dictation recording; the microphone lifecycle and send/stop policy stay shared.
 * No chat response, assistant turn or tools are requested from this transcription connection.
 */
internal class SpeechSttWebSocketTransport(
    private val clientFactory: () -> OkHttpClient = {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).build()
    }
) {
    suspend fun transcribe(endpoint: SpeechHttpEndpoint, file: File): String = withContext(Dispatchers.IO) {
        require(endpoint.role == SpeechEndpointRole.STT)
        val wav = pcmWave(file) // Reject an invalid format before opening a billed session.
        val request = request(endpoint)
        val client = clientFactory()
        val opened = CompletableDeferred<Unit>()
        val complete = CompletableDeferred<String>()
        val closingInput = AtomicBoolean(false)
        val finals = mutableListOf<String>()
        var finalChars = 0
        var interim = ""
        var socket: WebSocket? = null
        fun fail(code: String) {
            val error = IOException(code)
            opened.completeExceptionally(error)
            complete.completeExceptionally(error)
        }
        try {
            val activeSocket = client.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (!webSocket.send(config(endpoint, wav.rate))) fail("STT_WEBSOCKET_SEND_FAILED")
                    else opened.complete(Unit)
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    try {
                        if (text.length > 1_000_000) { fail("STT_WEBSOCKET_RESPONSE_TOO_LARGE"); return }
                        val message = Json.parseToJsonElement(text).jsonObject
                        if (message["error"] != null) { fail("STT_WEBSOCKET_SERVER_ERROR"); return }
                        val result = message["result"] as? JsonObject ?: return
                        val transcription = result["transcription"] as? JsonObject ?: return
                        val transcript = (transcription["transcript"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                            ?: throw IOException("STT_WEBSOCKET_PROTOCOL")
                        if ((transcription["isFinal"] as? JsonPrimitive)?.booleanOrNull == true) {
                            if (transcript.isNotBlank()) {
                                val final = transcript.trim(); finals.add(final); finalChars += final.length
                            }
                            interim = ""
                        } else interim = transcript
                        if (finalChars + interim.length > 1_000_000) fail("STT_WEBSOCKET_RESPONSE_TOO_LARGE")
                    } catch (_: Exception) { fail("STT_WEBSOCKET_PROTOCOL") }
                }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onMessage(webSocket, bytes.utf8())
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    fail(response?.let { SpeechFailure.http("STT",it,OpenRouterSpeech.isOrigin(endpoint),webSocket=true) } ?: "STT_WEBSOCKET_CONNECTION_FAILED")
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    // A final is only a turn boundary. Wait for the server's normal stream close.
                    if (code == 1000 && closingInput.get() && webSocket.queueSize() == 0L && interim.isBlank()) {
                        val text = finals.joinToString(" ").trim()
                        if (text.isBlank()) fail("STT_NO_SPEECH") else complete.complete(text)
                    } else fail("STT_WEBSOCKET_INCOMPLETE")
                    webSocket.close(1000, null)
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!complete.isCompleted) fail("STT_WEBSOCKET_INCOMPLETE")
                }
            })
            socket = activeSocket
            withTimeout(20_000) { opened.await() }
            withTimeout(180_000) {
                RandomAccessFile(file, "r").use { input ->
                    input.seek(wav.offset)
                    var remaining = wav.size
                    val buffer = ByteArray(3200)
                    while (remaining > 0) {
                        currentCoroutineContext().ensureActive()
                        if (complete.isCompleted) { complete.await(); throw IOException("STT_WEBSOCKET_INCOMPLETE") }
                        while (activeSocket.queueSize() > 256 * 1024) {
                            if (complete.isCompleted) { complete.await(); throw IOException("STT_WEBSOCKET_INCOMPLETE") }
                            delay(10)
                        }
                        val count = minOf(remaining, buffer.size.toLong()).toInt()
                        input.readFully(buffer, 0, count)
                        if (!activeSocket.send(buffer.toByteString(0, count))) throw IOException("STT_WEBSOCKET_SEND_FAILED")
                        remaining -= count
                    }
                }
                closingInput.set(true)
                if (!activeSocket.send("{\"closeStream\":{}}")) throw IOException("STT_WEBSOCKET_SEND_FAILED")
                complete.await()
            }
        } catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw IOException("STT_WEBSOCKET_TIMEOUT")
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: IOException) {
            // Only our finite codes may leave the transport, never URLs or upstream wire text.
            val safe = error.message?.takeIf { it.matches(Regex("STT_[A-Z_0-9]+")) }
            throw IOException(safe ?: "STT_WEBSOCKET_FAILED")
        } finally {
            socket?.cancel()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    companion object {
        internal fun request(endpoint: SpeechHttpEndpoint): Request {
            require(endpoint.model.isNotBlank()) { "STT_MODEL_MISSING" }
            val base = SpeechHttpRequest.validateAddress(endpoint.url)
            val router = base.host == "openrouter.ai"
            val url = if (router) base.newBuilder().encodedPath("/api/alpha/realtime").query(null)
                .setQueryParameter("model", endpoint.model).build()
            else if (endpoint.options.webSocketPath.isNotBlank()) base.resolve(endpoint.options.webSocketPath)
                ?: throw IOException("STT_WEBSOCKET_ADDRESS") else base
            require(SpeechHttpRequest.sameOrigin(base, url)) { "STT_WEBSOCKET_ORIGIN" }
            SpeechHttpRequest.validateAddress(url.toString())
            return SpeechHttpRequest.auth(Request.Builder().url(url), endpoint, url).build()
        }
        internal fun config(endpoint: SpeechHttpEndpoint, rate: Int): String = buildJsonObject {
            put("audioProtocol", "BINARY")
            putJsonObject("transcribeConfig") {
                // The relay owns model selection. Native Inworld expects it in the config frame.
                if (SpeechHttpRequest.validateAddress(endpoint.url).host != "openrouter.ai") put("modelId", endpoint.model)
                put("audioEncoding", "LINEAR16"); put("sampleRateHertz", rate); put("numberOfChannels", 1)
                if (endpoint.language.isNotBlank() && !endpoint.language.equals("auto", true)) put("language", endpoint.language)
            }
        }.toString()

        internal data class Wave(val offset: Long, val size: Long, val rate: Int)
        internal fun pcmWave(file: File): Wave = RandomAccessFile(file, "r").use { input ->
            fun invalid(): Nothing = throw IOException("STT_WEBSOCKET_PCM_WAV_REQUIRED")
            fun four(): String = ByteArray(4).also { input.readFully(it) }.toString(Charsets.US_ASCII)
            fun u32(): Long = Integer.reverseBytes(input.readInt()).toLong() and 0xffffffffL
            fun u16(): Int = java.lang.Short.reverseBytes(input.readShort()).toInt() and 0xffff
            try {
                if (input.length() < 44 || four() != "RIFF") invalid()
                val end = u32() + 8
                if (end > input.length() || end < 44 || four() != "WAVE") invalid()
                var rate = 0; var offset = 0L; var size = 0L
                while (input.filePointer + 8 <= end) {
                    val kind = four(); val length = u32(); val start = input.filePointer
                    if (length > end - start) invalid()
                    when (kind) {
                        "fmt " -> {
                            if (length < 16 || u16() != 1 || u16() != 1) invalid()
                            rate = u32().toInt()
                            val byteRate = u32(); val align = u16(); val bits = u16()
                            if (rate !in 8000..48000 || byteRate != rate * 2L || align != 2 || bits != 16) invalid()
                        }
                        "data" -> { offset = start; size = length }
                    }
                    input.seek(start + length + length % 2)
                }
                if (rate == 0 || offset == 0L || size <= 0 || size % 2 != 0L) invalid()
                Wave(offset, size, rate)
            } catch (_: java.io.EOFException) { invalid() }
        }
    }
}
