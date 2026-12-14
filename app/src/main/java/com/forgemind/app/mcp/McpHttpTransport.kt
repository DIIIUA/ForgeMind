package com.forgemind.app.mcp

import com.forgemind.app.llm.LlmHttpFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.*
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A connection has a finite handshake budget. An executing RPC has no hidden idle deadline. */
internal object McpHttpTransport {
    fun client(): OkHttpClient = LlmHttpFactory.baseClientBuilder()
        .connectTimeout(20, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).build()

    fun isControl(method: String) = method == "initialize" || method == "ping" || method.startsWith("notifications/")
    fun stdioTimeoutSeconds(method: String) = if (isControl(method)) 30 else 600

    suspend fun awaitLegacyReply(method: String, reply: CompletableDeferred<JsonObject>): JsonObject =
        if (isControl(method)) withTimeout(30_000L) { reply.await() } else reply.await()

    suspend fun <T> execute(client: OkHttpClient, request: Request, parse: (Response) -> T): T = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) {
                    if (call.isCanceled()) cont.cancel(CancellationException("MCP request cancelled", e))
                    else cont.resumeWith(Result.failure(e))
                }
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val value = response.use(parse)
                    if (cont.isActive) cont.resumeWith(Result.success(value))
                } catch (error: Throwable) {
                    if (cont.isActive) {
                        if (call.isCanceled()) cont.cancel(CancellationException("MCP request cancelled", error))
                        else cont.resumeWith(Result.failure(error))
                    }
                }
            }
        })
    }

    /** Ownership transfers to the SSE session only after cancellable handshake validation. */
    suspend fun openStream(call: Call, validate: (Response) -> Unit): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWith(Result.failure(e))
            }
            override fun onResponse(call: Call, response: Response) {
                if (!cont.isActive) { response.close(); return }
                try {
                    validate(response)
                    cont.resume(response) { _, value, _ -> value.close() }
                } catch (error: Throwable) {
                    response.close()
                    if (cont.isActive) cont.resumeWith(Result.failure(error))
                }
            }
        })
    }

    /** Read one correlated result, not an entire SSE connection which may remain open afterwards. */
    fun readRpc(response: Response, expectedId: String?): JsonObject? {
        val body = response.body ?: return null
        val type = response.header("Content-Type").orEmpty()
        if (!type.contains("event-stream", ignoreCase = true)) {
            val text = body.string()
            if (text.isBlank()) return null
            val head = text.trimStart().take(400).lowercase()
            check(!type.contains("text/html", ignoreCase = true) && !head.startsWith("<html") && !head.startsWith("<!doctype html")) {
                "MCP returned an HTML authentication page (Cloudflare Access / Login)"
            }
            return McpClientManager.parseJsonOrSseResponse(text, type)
        }
        val source = body.source()
        val frame = StringBuilder()
        fun completed(): JsonObject? {
            val text = frame.toString().trim()
            frame.clear()
            if (text.isEmpty() || text == "[DONE]") return null
            val value = runCatching { McpClientManager.parseJsonOrSseResponse(text) }.getOrNull() ?: return null
            if (!value.containsKey("result") && !value.containsKey("error")) return null
            val id = (value["id"] as? JsonPrimitive)?.contentOrNull
            return value.takeIf { expectedId == null || id == null || id == expectedId }
        }
        while (true) {
            val line = source.readUtf8Line() ?: break
            if (line.isEmpty()) completed()?.let { return it }
            else if (line.startsWith("data:")) {
                if (frame.isNotEmpty()) frame.append('\n')
                frame.append(line.removePrefix("data:").trimStart())
            }
        }
        return completed()
    }
}
