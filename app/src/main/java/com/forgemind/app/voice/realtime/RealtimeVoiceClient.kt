package com.forgemind.app.voice.realtime

import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.llm.ProviderProxyPolicy
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import okhttp3.*
import okio.ByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** One socket, one explicit protocol, no automatic reconnection or replay of tool calls. */
class RealtimeVoiceClient(val wire: RealtimeWire, config: ProviderConfig, private val instructions: String) : AutoCloseable {
    private val stopped = AtomicBoolean(false)
    private val ready = CompletableDeferred<Unit>()
    private val responseLock = Any()
    private var responseActive = false
    private var responsePending = false
    private val incoming = Channel<VoiceEvent>(256)
    val events = incoming
    private val client = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS).writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).also { ProviderProxyPolicy.apply(it, config.proxy.normalized()) }.build()
    private val request = wire.request(config.parsedKeys().firstOrNull().orEmpty(),
        Json.parseToJsonElement(config.customHeadersJson.ifBlank { "{}" }).jsonObject.mapValues { it.value.jsonPrimitive.content })
    @Volatile private var socket: WebSocket? = null

    fun connect() {
        check(socket == null && !stopped.get())
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                socket = webSocket
                if (stopped.get()) webSocket.cancel() else send(wire.setup(instructions))
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (stopped.get()) return
                try {
                    wire.decode(text).forEach { event ->
                        synchronized(responseLock) {
                            if (event is VoiceEvent.ResponseStarted) responseActive = true
                            if (event is VoiceEvent.TurnEnded) {
                                responseActive = false
                                if (responsePending) { responsePending = false; send(RealtimeWire.obj("type" to JsonPrimitive("response.create"))) }
                            }
                        }
                        if (event is VoiceEvent.Ready) ready.complete(Unit)
                        if (event is VoiceEvent.Failure) { fail(event.code); return }
                        if (incoming.trySend(event).isFailure) { fail("voice_receive_overflow"); return }
                    }
                } catch (_: Exception) { fail("voice_protocol_error") }
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                // Gemini may send its JSON envelope as a binary WebSocket frame.
                onMessage(webSocket, bytes.utf8())
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                fail(response?.let { "http_${it.code}" } ?: "voice_connection_failed")
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!stopped.get()) fail("voice_connection_closed_$code")
            }
        })
    }

    suspend fun awaitReady() = withTimeout(20_000L) { ready.await() }
    fun send(event: JsonObject) {
        if (stopped.get()) return
        if (event["type"]?.jsonPrimitive?.contentOrNull == "response.create") synchronized(responseLock) {
            if (responseActive) { responsePending = true; return }
            responseActive = true
        }
        val ws = socket ?: error("voice_not_connected")
        if (ws.queueSize() > 512 * 1024 || !ws.send(event.toString())) fail("voice_send_overflow")
    }
    fun audio(base64: String) = send(wire.audio(base64))
    private fun fail(code: String) {
        if (!stopped.compareAndSet(false, true)) return
        val safe = code.takeIf { it.length <= 128 && it.all { c -> c.isLetterOrDigit() || c in "._-" } } ?: "provider_error"
        if (!ready.isCompleted) ready.completeExceptionally(IllegalStateException(safe))
        incoming.close(IllegalStateException(safe))
        socket?.cancel()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }
    override fun close() {
        stopped.set(true)
        if (!ready.isCompleted) ready.cancel()
        socket?.close(1000, "End")
        incoming.close()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }
}
