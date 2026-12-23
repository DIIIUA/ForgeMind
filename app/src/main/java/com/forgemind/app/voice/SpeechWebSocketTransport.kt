package com.forgemind.app.voice

import com.forgemind.app.data.model.*
import com.forgemind.app.llm.LlmHttpFactory
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Shared bounded player transport for declarative wires and the native Inworld protocol. */
class SpeechWebSocketTransport {
    suspend fun synthesize(endpoint: SpeechHttpEndpoint, text: String, file: File) = receive(endpoint,text,file,null,null,0)
    suspend fun stream(endpoint: SpeechHttpEndpoint, text: String, pipe: SpeechAudioPipe,
        trace: SpeechPlaybackTrace, chunk: Int) = receive(endpoint,text,null,pipe,trace,chunk)
    private suspend fun receive(endpoint: SpeechHttpEndpoint, text: String, file: File?,
        pipe: SpeechAudioPipe?, trace: SpeechPlaybackTrace?, chunk: Int) = withContext(Dispatchers.IO) {
        require(endpoint.role == SpeechEndpointRole.TTS && text.isNotBlank())
        val config = endpoint.options.webSocket
        require(config.sampleRate in 8000..192000 && config.channels in 1..2 && config.timeoutMs >= 0)
        val requestId = UUID.randomUUID().toString()
        val spokenText = text
        val variables = variables(endpoint, text, requestId)
        // Validate all templates before opening a socket; errors never quote payloads or keys.
        val native = if(config.wireProtocol==SpeechSocketProtocol.INWORLD_TTS) InworldTtsWire(endpoint,requestId) else null
        val init = native?.create() ?: render(config.initJson, variables)
        val requests = native?.textFrames(text) ?: listOf(render(config.requestJson, variables) ?: error("Speech request JSON is empty"))
        val finish = native?.finish() ?: render(config.finishJson, variables)
        val cancel = native?.cancel() ?: render(config.cancelJson, variables)
        val url = url(endpoint)
        val handshake = if (config.sendKeyInHeader) endpoint else endpoint.copy(options = endpoint.options.copy(auth = SpeechHttpAuth.NONE))
        val request = SpeechHttpRequest.auth(Request.Builder().url(url), handshake, url).build()
        val client = LlmHttpFactory.baseClientBuilder().connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
        val completed = CompletableDeferred<Pair<Int, ByteArray>>()
        val closed = CompletableDeferred<Unit>()
        val stopping = AtomicBoolean(false)
        val producer = currentCoroutineContext()[Job]
        var finished = false
        val sent = AtomicBoolean(false)
        val pcm = ByteArrayOutputStream()
        var audioBytes = 0L
        var pipeStarted = false
        var rate = config.sampleRate
        var socket: WebSocket? = null
        fun fail() { completed.completeExceptionally(IOException("Speech WebSocket protocol or connection failed")) }
        fun callbackFailed(webSocket:WebSocket, failure:Exception) {
            if(native!=null && (stopping.get() || producer?.isActive==false || failure.message=="Speech stream cancelled")) {
                stopping.set(true);producer?.cancel()
                return // Producer sends cancelContext before closing; do not abort its control frame.
            }
            fail();webSocket.cancel()
        }
        fun complete() {
            require(sent.get() && audioBytes > 0)
            if (config.audioFormat == SpeechSocketAudio.PCM16) require(audioBytes % (2 * config.channels) == 0L)
            completed.complete(rate to pcm.toByteArray())
        }
        fun append(bytes: ByteArray) {
            require(sent.get())
            if (bytes.isEmpty()) return
            if (pipe == null) {
                require(audioBytes + bytes.size <= MAX_AUDIO_BYTES); pcm.write(bytes)
            } else {
                if (!pipeStarted) {
                    pipe.begin(SpeechAudioFormat(config.audioFormat,rate,config.channels,
                        native?.appliedSpeed ?: if(config.requestJson.contains("{{speed}}")) endpoint.speed else 1f))
                    pipeStarted = true
                    trace?.event(chunk,"first_byte",text.length)
                }
                pipe.writeAudio(bytes)
                if(audioBytes==0L) trace?.event(chunk,"audio_ready",text.length,bytes.size.toLong(),pipe.bufferedBytes())
            }
            audioBytes += bytes.size
        }
        fun sendText(webSocket: WebSocket) {
            if (sent.compareAndSet(false, true)) {
                requests.forEach {require(webSocket.send(it))}
                if (finish != null) require(webSocket.send(finish))
            }
        }
        try {
            socket = client.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    try {
                        if (init != null) require(webSocket.send(init))
                        if (native!=null || config.readyValue.isBlank()) sendText(webSocket)
                    } catch (failure: Exception) { callbackFailed(webSocket,failure) }
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (completed.isCompleted) return
                    try {
                        require(text.length <= MAX_AUDIO_BYTES * 4 / 3 + 65536)
                        val event = Json.parseToJsonElement(text)
                        if(native!=null) {
                            val packet=native.decode(event)
                            packet.audio?.let(::append)
                            if(packet.done) complete()
                            return
                        }
                        if (pipe != null) {
                            val marks = SpeechTimings.parse(event, spokenText, endpoint.options.responseTimingsPath)
                            if (marks.isNotEmpty()) pipe.timings = (pipe.timings + marks).distinct().sortedBy { it.startUs }
                        }
                        if (config.responseIdPath.isNotBlank()) {
                            val id = valueAt(event, config.responseIdPath)?.jsonPrimitive?.contentOrNull
                            if (id != null && id != requestId) return
                        }
                        if (matches(event, config.errorPath, config.errorValue)) { fail(); webSocket.cancel(); return }
                        val nextRate = valueAt(event, config.sampleRatePath)?.let { (it as? JsonPrimitive)?.intOrNull }
                        if (nextRate != null && config.audioFormat == SpeechSocketAudio.PCM16) {
                            require(nextRate in 8000..192000 && (audioBytes == 0L || rate == nextRate))
                            rate = nextRate
                        }
                        if (config.readyValue.isNotBlank() && matches(event, config.readyPath, config.readyValue)) sendText(webSocket)
                        if (config.audioBase64Path.isNotBlank()) {
                            val encoded = (valueAt(event, config.audioBase64Path) as? JsonPrimitive)?.contentOrNull
                            if (!encoded.isNullOrBlank()) {
                                val payload = if (encoded.startsWith("data:audio/") && encoded.contains(";base64,")) encoded.substringAfter(";base64,") else encoded
                                append(Base64.getDecoder().decode(payload))
                            }
                        }
                        if (matches(event, config.donePath, config.doneValue)) complete()
                    } catch (failure: Exception) { callbackFailed(webSocket,failure) }
                }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (!completed.isCompleted) try {
                        require(native==null);append(bytes.toByteArray())
                    } catch (failure: Exception) { callbackFailed(webSocket,failure) }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    completed.completeExceptionally(IOException(response?.let {
                        SpeechFailure.http("TTS",it,OpenRouterSpeech.isOrigin(endpoint),webSocket=true)
                    } ?: "Speech WebSocket connection failed"))
                    closed.complete(Unit)
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    if (!completed.isCompleted) try {
                        if (config.closeCompletes && code in setOf(1000, 1001)) complete() else fail()
                    } catch (_: Exception) { fail() }
                    webSocket.close(1000, null)
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { if (!completed.isCompleted) fail();closed.complete(Unit) }
            })
            val (sampleRate, data) = if (config.timeoutMs == 0L) completed.await() else withTimeout(config.timeoutMs) { completed.await() }
            finished = true
            currentCoroutineContext().ensureActive()
            file?.outputStream()?.use { output ->
                if (config.audioFormat == SpeechSocketAudio.PCM16) output.write(wavHeader(data.size, sampleRate, config.channels))
                output.write(data)
            }
            pipe?.finish(); trace?.event(chunk,"request_end",text.length,audioBytes)
        } catch (failure: Throwable) {
            stopping.set(true)
            file?.delete(); pipe?.fail(IOException("Speech WebSocket stream failed")); throw failure
        }
        finally {
            stopping.set(true)
            if ((native!=null && !finished || !completed.isCompleted) && cancel != null) socket?.send(cancel)
            if(native!=null && socket!=null) withContext(NonCancellable) {
                socket?.close(1000,null)
                if(withTimeoutOrNull(1000) {closed.await();true}!=true) socket?.cancel()
            } else socket?.cancel()
            client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
        }
    }
    companion object {
        const val MAX_AUDIO_BYTES = 32 * 1024 * 1024
        private fun segment(value: String) = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        fun url(endpoint: SpeechHttpEndpoint): HttpUrl {
            fun expand(raw: String): String = raw.replace("{voice}", segment(endpoint.voice))
                .replace("{model}", segment(endpoint.model)).replace("{language}", segment(endpoint.language))
            val base = SpeechHttpRequest.validateAddress(expand(endpoint.url))
            val path = expand(endpoint.options.webSocketPath)
            val target = if (path.isBlank() || (!path.contains('?') && base.encodedPath.trimEnd('/') == path.trimEnd('/'))) base
                else base.resolve(path) ?: error("Speech WebSocket address invalid")
            require(SpeechHttpRequest.sameOrigin(base, target)) { "Speech WebSocket must use endpoint origin" }
            return SpeechHttpRequest.validateAddress(target.toString())
        }
        fun variables(endpoint: SpeechHttpEndpoint, text: String, requestId: String) = mapOf(
            "text" to JsonPrimitive(text), "model" to JsonPrimitive(endpoint.model), "voice" to JsonPrimitive(endpoint.voice),
            "language" to JsonPrimitive(endpoint.language), "speed" to JsonPrimitive(endpoint.speed),
            "api_key" to JsonPrimitive(endpoint.key), "request_id" to JsonPrimitive(requestId))
        fun render(template: String, variables: Map<String, JsonElement>): String? {
            if (template.isBlank()) return null
            require(template.length <= 65536) { "Speech JSON template too large" }
            try {
                val placeholder = Regex("\\{\\{([a-z_]+)}}")
                fun replace(value: JsonElement): JsonElement = when (value) {
                    is JsonObject -> JsonObject(value.mapValues { replace(it.value) })
                    is JsonArray -> JsonArray(value.map(::replace))
                    is JsonPrimitive -> if (!value.isString) value else {
                        val full = placeholder.matchEntire(value.content)
                        if (full != null) variables[full.groupValues[1]] ?: error("Unknown placeholder")
                        else JsonPrimitive(placeholder.replace(value.content) { (variables[it.groupValues[1]] as? JsonPrimitive)?.content ?: error("Unknown placeholder") })
                    }
                }
                return replace(Json.parseToJsonElement(template)).toString()
            } catch (_: Exception) { throw IllegalArgumentException("Speech JSON template is invalid") }
        }
        fun valueAt(root: JsonElement, paths: String): JsonElement? = paths.split('|').firstNotNullOfOrNull { path ->
            if (path.isBlank()) null else if (path == "$") root else SpeechHttpRequest.at(root, path)
        }
        fun matches(root: JsonElement, path: String, expected: String): Boolean {
            val value = valueAt(root, path) ?: return false
            if (expected.isBlank()) return value != JsonNull && value != JsonPrimitive(false) && value != JsonPrimitive("")
            return (value as? JsonPrimitive)?.contentOrNull == expected
        }
        private fun wavHeader(size: Int, rate: Int, channels: Int): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(size + 36).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(channels.toShort()).putInt(rate).putInt(rate * channels * 2)
            .putShort((channels * 2).toShort()).putShort(16).put("data".toByteArray()).putInt(size).array()
    }
}
