package com.forgemind.app.llm

import com.forgemind.app.data.model.ProviderConfig
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.URLEncoder
import java.util.Collections
import java.util.UUID
import java.util.WeakHashMap
import javax.net.ssl.SSLException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.Request
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Associates compaction and other auxiliary calls with their owning chat, without wire headers. */
class RequestSessionContext(val sessionId: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RequestSessionContext>
}

/** Read timeout measures network inactivity, never the total paid generation time. */
object RequestTimeoutPolicy {
    const val MIN_SECONDS = 10
    const val MAX_SECONDS = 900
    const val DEFAULT_SECONDS = 180
    fun normalize(seconds: Int) = seconds.coerceIn(MIN_SECONDS, MAX_SECONDS)
}

data class ApiRequestRecord(
    val id: String,
    val groupId: String,
    val sessionId: String,
    val purpose: String,
    val provider: String,
    val model: String,
    val origin: String,
    val startedAt: Long,
    val durationMs: Long = 0,
    val firstByteMs: Long? = null,
    val bytesRead: Long = 0,
    val httpCode: Int? = null,
    val exchanges: Int = 0,
    val outcome: String = "RUNNING",
    val failure: String = ""
)

data class ActiveApiRequest(
    val record: ApiRequestRecord,
    val startedNanos: Long,
    val lastActivityNanos: Long,
    val timeoutSeconds: Int,
    val phase: String = "reading"
) {
    fun elapsedSeconds(now: Long) = ((now - startedNanos).coerceAtLeast(0) / 1_000_000_000L)
    fun idleRemainingSeconds(now: Long) =
        (timeoutSeconds - (now - lastActivityNanos).coerceAtLeast(0) / 1_000_000_000L).coerceAtLeast(0)
}

/** No request/response content, headers, URL paths, query parameters or exception text. */
class RequestLabels(config: ProviderConfig) {
    private val secrets = buildSet {
        addAll(config.parsedKeys())
        addAll(ProviderProxyPolicy.sensitiveValues(config.proxy))
        runCatching { Json.parseToJsonElement(config.customHeadersJson) }.getOrNull()?.let { element ->
            (element as? kotlinx.serialization.json.JsonObject)?.values?.forEach {
                (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank)?.let(::add)
            }
        }
    }.filter { it.isNotBlank() }.flatMap { listOf(it, URLEncoder.encode(it, "UTF-8")) }.distinct().sortedByDescending(String::length)
    fun clean(value: String): String = secrets.fold(value) { text, secret -> text.replace(secret, "[redacted]") }
        .filter { !it.isISOControl() }.take(160)
    val provider = clean(config.providerId)
    val model = clean(config.modelId)
    val timeoutSeconds = RequestTimeoutPolicy.normalize(config.readTimeoutSec)
    fun origin(url: HttpUrl): String = clean("${url.scheme}://${if (':' in url.host) "[${url.host}]" else url.host}:${url.port}")
}

/** Each router collection gets its own binding, inherited through flowOn and child coroutines. */
data class RequestBinding(
    val hub: RequestDiagnosticsHub,
    val labels: RequestLabels,
    val sessionId: String,
    val purpose: String,
    val groupId: String = UUID.randomUUID().toString()
)

class RequestDiagnosticsHub(private val save: (ApiRequestRecord) -> Unit = {}) {
    private val lock = Any()
    private val _active = MutableStateFlow<List<ActiveApiRequest>>(emptyList())
    val active = _active.asStateFlow()
    internal fun update(value: ActiveApiRequest, persist: Boolean = false) {
        synchronized(lock) {
            _active.value = _active.value.filterNot { it.record.id == value.record.id } +
                if (value.record.outcome == "RUNNING") listOf(value) else emptyList()
            if (persist) runCatching { save(value.record) } // Diagnostics must never abort generation.
        }
    }
}

object RequestDiagnostics {
    val binding = ThreadLocal<RequestBinding?>()
    private val traces = Collections.synchronizedMap(WeakHashMap<Call, Trace>())
    val listenerFactory = EventListener.Factory { call ->
        binding.get()?.let { Trace(it).also { trace -> traces[call] = trace } } ?: EventListener.NONE
    }
    val bodyInterceptor = Interceptor { chain ->
        val response = chain.proceed(chain.request())
        val trace = traces[chain.call()]
        val body = response.body
        if (trace == null || body == null) response else response.newBuilder().body(object : ResponseBody() {
            private val tracedSource by lazy {
                object : ForwardingSource(body.source()) {
                    override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount).also {
                        if (it > 0) trace.received(it)
                    }
                }.buffer()
            }
            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun source(): BufferedSource = tracedSource
        }).build()
    }

    private class Trace(private val binding: RequestBinding) : EventListener() {
        private val start = System.nanoTime()
        private var lastActivity = start
        private var lastPublished = start
        private var phase = "connecting"
        private var record = ApiRequestRecord(UUID.randomUUID().toString(), binding.groupId,
            binding.sessionId, binding.purpose, binding.labels.provider, binding.labels.model, "", System.currentTimeMillis())
        private var finished = false
        private fun publish(persist: Boolean = false) {
            if (!finished) record = record.copy(durationMs = (System.nanoTime() - start) / 1_000_000L)
            binding.hub.update(ActiveApiRequest(record, start, lastActivity, binding.labels.timeoutSeconds, phase), persist)
        }
        @Synchronized override fun callStart(call: Call) {
            record = record.copy(origin = binding.labels.origin(call.request().url))
            publish(true)
        }
        @Synchronized override fun requestHeadersEnd(call: Call, request: Request) {
            lastActivity = System.nanoTime(); phase = "waiting"; publish()
        }
        @Synchronized override fun requestBodyStart(call: Call) {
            phase = "sending"; publish()
        }
        @Synchronized override fun requestBodyEnd(call: Call, byteCount: Long) {
            lastActivity = System.nanoTime(); phase = "waiting"; publish()
        }
        @Synchronized override fun responseHeadersEnd(call: Call, response: Response) {
            lastActivity = System.nanoTime()
            phase = "reading"
            record = record.copy(httpCode = response.code, exchanges = record.exchanges + 1,
                origin = binding.labels.origin(response.request.url))
            publish()
        }
        @Synchronized fun received(count: Long) {
            if (finished) return
            lastActivity = System.nanoTime()
            record = record.copy(bytesRead = record.bytesRead + count,
                firstByteMs = record.firstByteMs ?: ((lastActivity - start) / 1_000_000L))
            if (lastActivity - lastPublished >= 200_000_000L) { lastPublished = lastActivity; publish() }
        }
        @Synchronized override fun responseBodyEnd(call: Call, byteCount: Long) {
            // OkHttp may signal callEnd while the final underlying read is still returning.
            record = record.copy(bytesRead = maxOf(record.bytesRead, byteCount),
                firstByteMs = record.firstByteMs ?: if (byteCount > 0) (System.nanoTime() - start) / 1_000_000L else null)
        }
        @Synchronized private fun finish(call: Call, failure: IOException?) {
            if (finished) return
            finished = true
            val category = when {
                call.isCanceled() -> "cancelled"
                failure is SocketTimeoutException -> "timeout"
                failure is UnknownHostException -> "dns"
                failure is SSLException -> "tls"
                failure is ConnectException -> "connect"
                failure != null -> "network"
                record.httpCode == 407 -> "proxy_auth"
                record.httpCode == 401 || record.httpCode == 403 -> "auth"
                record.httpCode == 429 -> "rate_limit"
                (record.httpCode ?: 0) >= 500 -> "server"
                (record.httpCode ?: 0) >= 400 -> "request"
                else -> ""
            }
            record = record.copy(durationMs = (System.nanoTime() - start) / 1_000_000L,
                outcome = if (category == "cancelled") "CANCELLED" else if (category.isEmpty()) "SUCCEEDED" else "FAILED",
                failure = category)
            publish(true)
            traces.remove(call)
        }
        override fun callEnd(call: Call) = finish(call, null)
        override fun callFailed(call: Call, ioe: IOException) = finish(call, ioe)
    }
}
