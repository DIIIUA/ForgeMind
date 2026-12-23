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
    private val diagnostics=VoiceConnectionDiagnostics({android.util.Log.i("ForgeMindLive",it)})
    private val stopped = AtomicBoolean(false)
    private val ready = CompletableDeferred<Unit>()
    private val responseLock = Any()
    private var responseActive = false
    private var responsePending = false
    private val toolExchange = VoiceToolExchange()
    private val incoming = Channel<VoiceEvent>(256)
    val events = incoming
    private val client = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false)
        .readTimeout(0, TimeUnit.SECONDS).writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).also { ProviderProxyPolicy.apply(it, config.proxy.normalized()) }.build()
    private val request = wire.request(config.parsedKeys().firstOrNull().orEmpty(),
        Json.parseToJsonElement(config.customHeadersJson.ifBlank { "{}" }).jsonObject.mapValues { it.value.jsonPrimitive.content })
    @Volatile private var socket: WebSocket? = null

    val isOpen:Boolean get() = !stopped.get() && ready.isCompleted && !ready.isCancelled
    fun terminate(code:String) = fail(code)

    fun connect() {
        check(socket == null && !stopped.get())
        diagnostics.mark(VoiceConnectionDiagnostics.Phase.OPENING)
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                socket = webSocket
                if (stopped.get()) webSocket.cancel() else {
                    val setup=wire.setup(instructions)
                    diagnostics.mark(VoiceConnectionDiagnostics.Phase.SETUP,setup.toString().length)
                    send(setup)
                }
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (stopped.get()) return
                try {
                    wire.decode(text).forEach { event ->
                        synchronized(responseLock) {
                            if (event is VoiceEvent.ResponseStarted || event is VoiceEvent.Audio ||
                                event is VoiceEvent.Transcript && !event.user) responseActive = true
                            if (event is VoiceEvent.Tool && toolExchange.register(event.id) &&
                                wire.profile.protocol != com.forgemind.app.data.model.RealtimeVoiceProtocol.GEMINI_LIVE) responseActive = true
                            if (event is VoiceEvent.CancelTools) toolExchange.cancel(event.ids)
                            if (event is VoiceEvent.TurnEnded) {
                                responseActive = false
                                continueAfterTools()
                            }
                            if (event is VoiceEvent.ResponseError) { responseActive = false; responsePending = false }
                        }
                        if (event is VoiceEvent.Ready) { diagnostics.mark(VoiceConnectionDiagnostics.Phase.READY);ready.complete(Unit) }
                        if(event is VoiceEvent.Audio || event is VoiceEvent.Transcript) diagnostics.mark(VoiceConnectionDiagnostics.Phase.LIVE)
                        if (event is VoiceEvent.Failure) { fail(event.code); return }
                        if (event is VoiceEvent.ResponseError && !ready.isCompleted) { fail(event.code); return }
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
            override fun onClosing(webSocket:WebSocket,code:Int,reason:String) {
                diagnostics.closed(code,reason)
                // A peer close is terminal immediately; waiting for onClosed leaves a half-closed
                // paused connection falsely active until the handshake eventually times out.
                fail(VoiceConnectionDiagnostics.closeFailureCode(code, reason))
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!stopped.get()) fail("voice_connection_closed_$code")
            }
        })
    }

    suspend fun awaitReady() = withTimeout(20_000L) { ready.await() }
    fun noteInitialHistory(chars:Int)=diagnostics.mark(VoiceConnectionDiagnostics.Phase.HISTORY,chars)
    /** A large history frame must leave the queue before live microphone packets are admitted. */
    suspend fun awaitOutgoingDrained() = withTimeout(30_000L) {
        while (true) {
            check(!stopped.get()) { "voice_connection_closed" }
            val current=socket ?: error("voice_not_connected")
            if(current.queueSize()==0L) break
            delay(10)
        }
    }
    fun send(event: JsonObject) {
        check(!stopped.get()) { "voice_connection_closed" }
        if (event["type"]?.jsonPrimitive?.contentOrNull == "response.create") synchronized(responseLock) {
            if (responseActive || toolExchange.hasPending) { responsePending = true; return }
            responseActive = true
        }
        val ws = socket ?: error("voice_not_connected")
        if (ws.queueSize() > 512 * 1024) {
            fail("voice_send_overflow"); error("voice_send_overflow")
        }
        if(!ws.send(event.toString())) {fail("voice_connection_lost");error("voice_connection_lost")}
    }
    fun audio(base64: String) = send(wire.audio(base64))
    /** Correlate once, finish the whole parallel tool batch, then continue the provider response. */
    fun replyTool(id: String, name: String, result: JsonObject, onAccepted: () -> Unit = {}): Boolean = synchronized(responseLock) {
        if (stopped.get() || !toolExchange.complete(id)) return@synchronized false
        // Arm controller state before sending: a fast peer can complete before send() returns.
        onAccepted()
        wire.toolResult(id, name, result, requestResponse = false).forEach(::send)
        if (wire.profile.protocol != com.forgemind.app.data.model.RealtimeVoiceProtocol.GEMINI_LIVE) {
            responsePending = true
            continueAfterTools()
        }
        true
    }
    private fun continueAfterTools() {
        if (responsePending && !responseActive && !toolExchange.hasPending) {
            responsePending = false
            send(RealtimeWire.obj("type" to JsonPrimitive("response.create")))
        }
    }
    private fun fail(code: String) {
        if (!stopped.compareAndSet(false, true)) return
        diagnostics.failed(code)
        val safe = code.takeIf { it.length <= 128 && it.all { c -> c.isLetterOrDigit() || c in "._-" } } ?: "provider_error"
        if (!ready.isCompleted) ready.completeExceptionally(IllegalStateException(safe))
        incoming.close(IllegalStateException(safe))
        socket?.cancel()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }
    override fun close() {
        if(!stopped.get()) diagnostics.localStop()
        stopped.set(true)
        if (!ready.isCompleted) ready.cancel()
        socket?.close(1000, "End")
        incoming.close()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }
}
