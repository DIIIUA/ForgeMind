package com.forgemind.app.voice

import android.util.Log
import com.forgemind.app.BuildConfig
import com.forgemind.app.data.model.*
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import java.io.IOException
import java.net.*
import java.security.cert.CertificateException
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.*

enum class CatalogStage { START, CONFIG, REQUEST, RESPONSE, PARSE, BUILTIN, FAILURE, CANCELLED, FINISH }
enum class CatalogKind { MODELS, VOICES }
enum class CatalogTarget { LOCAL, REMOTE }
enum class CatalogScheme { HTTP, HTTPS }
enum class CatalogRoute { MODELS, V1_MODELS, NATIVE_MODELS, VOICES, V1_VOICES, V2_VOICES, SPEAKERS, SPEAKERS_LIST, AZURE_VOICES, CUSTOM }
enum class CatalogMime { JSON, HTML, AUDIO, OTHER, ABSENT }
enum class CatalogRoot { ARRAY, OBJECT, PRIMITIVE }
enum class CatalogFailure { DNS, CONNECT, TIMEOUT, TLS_TRUST, TLS_HANDSHAKE, INVALID_CONFIG, INVALID_JSON, NETWORK_IO, HTTP, EMPTY, PARTIAL, UNKNOWN }

/** Deliberately no String fields: even a future caller cannot pass a URL, header, ID or body. */
data class CatalogTraceEvent(
    val attempt: Long, val kind: CatalogKind, val stage: CatalogStage, val elapsedMs: Long,
    val role: SpeechEndpointRole, val protocol: SpeechHttpProtocol, val auth: SpeechHttpAuth,
    val dialect: SpeechCatalogDialect, val transport: SpeechTransport,
    val scheme: CatalogScheme? = null, val target: CatalogTarget? = null, val route: CatalogRoute? = null,
    val http: Int? = null, val mime: CatalogMime? = null, val root: CatalogRoot? = null,
    val count: Int? = null, val unfiltered: Int? = null, val failure: CatalogFailure? = null,
    val complete: Boolean? = null
)

/** Only allowlisted metadata leaves this class. Never log an exception, endpoint, request or response. */
class SpeechCatalogTrace(private val sink: ((CatalogTraceEvent) -> Unit)? = null) {
    fun begin(endpoint: SpeechHttpEndpoint, voices: Boolean): Attempt = Attempt(endpoint, voices)

    inner class Attempt(endpoint: SpeechHttpEndpoint, voices: Boolean) {
        private val started = System.nanoTime()
        private val base = CatalogTraceEvent(ids.incrementAndGet(), if(voices) CatalogKind.VOICES else CatalogKind.MODELS,
            CatalogStage.START, 0, endpoint.role, endpoint.options.protocol, endpoint.options.auth,
            endpoint.options.catalogDialect, endpoint.options.transport)
        val enabled get() = sink != null
        init { emit(CatalogStage.START) }
        fun emit(stage: CatalogStage, url: HttpUrl? = null, http: Int? = null, mime: CatalogMime? = null,
                 root: CatalogRoot? = null, count: Int? = null, unfiltered: Int? = null,
                 failure: CatalogFailure? = null, complete: Boolean? = null) {
            val receiver = sink ?: return
            val event = base.copy(stage = stage, elapsedMs = (System.nanoTime() - started) / 1_000_000,
                scheme = url?.let { if(it.isHttps) CatalogScheme.HTTPS else CatalogScheme.HTTP },
                target = url?.let { target(it.host) }, route = url?.let { route(it.encodedPath) },
                http = http?.takeIf { it in 100..599 }, mime = mime, root = root,
                count = count?.coerceIn(0,100_001), unfiltered = unfiltered?.coerceIn(0,100_001),
                failure = failure, complete = complete)
            runCatching { receiver(event) } // Diagnostics must not break the actual request.
        }
    }

    companion object {
        const val TAG = "ForgeSpeechCatalog"
        private val ids = AtomicLong()
        fun android(): SpeechCatalogTrace = if(BuildConfig.SPEECH_CATALOG_DIAGNOSTICS)
            SpeechCatalogTrace { Log.i(TAG, it.toString()) } else SpeechCatalogTrace()
        fun route(path: String): CatalogRoute = when(path) {
            "/models" -> CatalogRoute.MODELS
            "/v1/models" -> CatalogRoute.V1_MODELS
            "/get_models_list" -> CatalogRoute.NATIVE_MODELS
            "/voices" -> CatalogRoute.VOICES
            "/v1/voices" -> CatalogRoute.V1_VOICES
            "/v2/voices" -> CatalogRoute.V2_VOICES
            "/speakers" -> CatalogRoute.SPEAKERS
            "/speakers_list" -> CatalogRoute.SPEAKERS_LIST
            "/cognitiveservices/voices/list" -> CatalogRoute.AZURE_VOICES
            else -> CatalogRoute.CUSTOM
        }
        private fun target(host: String): CatalogTarget = if(host == "localhost" || host == "::1" ||
            host.startsWith("127.") || host.startsWith("10.") || host.startsWith("192.168.") ||
            (host.startsWith("172.") && (host.split('.').getOrNull(1)?.toIntOrNull() ?: -1) in 16..31) ||
            host.endsWith(".local")) CatalogTarget.LOCAL else CatalogTarget.REMOTE
        fun mime(value: String?): CatalogMime = when {
            value == null -> CatalogMime.ABSENT
            value.substringBefore(';').trim().let { it == "application/json" || it.endsWith("+json") } -> CatalogMime.JSON
            value.startsWith("text/html", true) -> CatalogMime.HTML
            value.startsWith("audio/", true) -> CatalogMime.AUDIO
            else -> CatalogMime.OTHER
        }
        fun root(value: JsonElement): CatalogRoot = when(value) {
            is JsonArray -> CatalogRoot.ARRAY
            is JsonObject -> CatalogRoot.OBJECT
            else -> CatalogRoot.PRIMITIVE
        }
        fun failure(error: Exception): CatalogFailure {
            val chain = generateSequence<Throwable>(error) { it.cause }.take(8).toList()
            return when {
                chain.any { it is UnknownHostException } -> CatalogFailure.DNS
                chain.any { it is SocketTimeoutException } -> CatalogFailure.TIMEOUT
                chain.any { it is SSLPeerUnverifiedException || it is CertificateException } -> CatalogFailure.TLS_TRUST
                chain.any { it is SSLException } -> CatalogFailure.TLS_HANDSHAKE
                chain.any { it is ConnectException || it is NoRouteToHostException } -> CatalogFailure.CONNECT
                chain.any { it is SerializationException } -> CatalogFailure.INVALID_JSON
                error is IllegalArgumentException || error is IllegalStateException -> CatalogFailure.INVALID_CONFIG
                error is IOException -> CatalogFailure.NETWORK_IO
                else -> CatalogFailure.UNKNOWN
            }
        }
    }
}
