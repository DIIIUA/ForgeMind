package com.forgemind.app.llm

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.LlmRole
import com.forgemind.app.data.model.ProviderAuthMode
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ProviderType
import com.forgemind.app.data.model.ToolCallInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetAddress
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

data class LlmWireMessage(
    val role: LlmRole,
    val content: String = "",
    val toolCalls: List<ToolCallInfo> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
    val attachments: List<ChatAttachment> = emptyList(),
    val reasoningContent: String? = null
)

data class LlmToolSpec(
    val name: String,
    val description: String,
    val parametersSchema: JsonObject
)

sealed interface LlmStreamEvent {
    data class TextDelta(val text: String) : LlmStreamEvent
    data class ThinkingDelta(val text: String) : LlmStreamEvent
    data class ToolCallReady(val toolCall: ToolCallInfo,val draftKey:String?=null) : LlmStreamEvent
    data class ToolCallDraft(val key:String,val callId:String="",val name:String="",
        val argumentsDelta:String="",val replaceArguments:Boolean=false):LlmStreamEvent
    data class ImageGenerated(
        val dataOrUrl: String,
        val mimeType: String = "image/png",
        val suggestedName: String? = null
    ) : LlmStreamEvent
    data class Usage(val promptTokens: Int, val completionTokens: Int,
        val details: com.forgemind.app.data.usage.TokenUsage? = null,
        val finalSnapshot: Boolean = true) : LlmStreamEvent
    data class StatusNote(val text: String) : LlmStreamEvent
    data class Done(val finishReason: String = "stop") : LlmStreamEvent
    data class Error(
        val message: String,
        val httpCode: Int? = null,
        val retryable: Boolean = false,
        val retryAfterMillis:Long?=null,
        val incomplete:Boolean=false
    ) : LlmStreamEvent
}

data class EncodedImagePayload(
    val base64: String,
    val mimeType: String
)

interface LlmClient {
    fun streamChat(
        config: ProviderConfig,
        messages: List<LlmWireMessage>,
        tools: List<LlmToolSpec>
    ): Flow<LlmStreamEvent>
}

object LlmHttpFactory {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val dohCache = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()

    private val dohBootstrapClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .writeTimeout(4, TimeUnit.SECONDS)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    listOf(InetAddress.getByName(hostname))
            })
            .build()
    }

    /**
     * System DNS with automatic DNS-over-HTTPS (1.1.1.1 / 8.8.8.8) fallback
     * when VPN/local resolvers fail to resolve external API hosts.
     * Private LAN / mDNS / Tailscale hosts skip external DoH so LAN errors fail fast.
     */
    val smartDns: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val clean = hostname.trim()
            try {
                val sys = Dns.SYSTEM.lookup(clean)
                if (sys.isNotEmpty()) return sys
            } catch (uhe: UnknownHostException) {
                if (isIpLiteral(clean) || isLocalOrPrivateHost(clean)) {
                    throw uhe
                }
            }
            if (isIpLiteral(clean) || isLocalOrPrivateHost(clean)) {
                throw UnknownHostException("Unable to resolve local host \"$clean\"")
            }
            val key = clean.lowercase()
            val now = System.currentTimeMillis()
            dohCache[key]?.let { (ts, cached) ->
                if (now - ts < 300_000L && cached.isNotEmpty()) return cached
            }
            val resolved = resolveViaDoh(clean)
            if (resolved.isNotEmpty()) {
                dohCache[key] = now to resolved
                return resolved
            }
            throw UnknownHostException("Unable to resolve host \"$clean\" (System DNS & DoH 1.1.1.1/8.8.8.8 failed)")
        }
    }

    fun parseDohAnswerIps(jsonBody: String): List<InetAddress> = runCatching {
        val root = json.parseToJsonElement(jsonBody).jsonObject
        val answers = root["Answer"] as? JsonArray ?: return emptyList()
        answers.mapNotNull { el ->
            val obj = el.jsonObject
            val type = obj["type"]?.jsonPrimitive?.content?.toIntOrNull()
            if (type != 1 && type != 28) return@mapNotNull null
            val data = obj["data"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (data.isBlank()) return@mapNotNull null
            runCatching { InetAddress.getByName(data) }.getOrNull()
        }
    }.getOrDefault(emptyList())

    private fun resolveViaDoh(hostname: String): List<InetAddress> {
        val encoded = runCatching { URLEncoder.encode(hostname, "UTF-8") }.getOrDefault(hostname)
        val endpoints = listOf(
            "https://1.1.1.1/dns-query?name=$encoded&type=A",
            "https://8.8.8.8/resolve?name=$encoded&type=A",
            "https://1.0.0.1/dns-query?name=$encoded&type=A"
        )
        for (url in endpoints) {
            val ips = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/dns-json")
                    .build()
                dohBootstrapClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) emptyList()
                    else parseDohAnswerIps(resp.body?.string().orEmpty())
                }
            }.getOrDefault(emptyList())
            if (ips.isNotEmpty()) return ips
        }
        return emptyList()
    }

    fun baseClientBuilder(): OkHttpClient.Builder = OkHttpClient.Builder()
        .dns(smartDns)
        .retryOnConnectionFailure(true)
        .addNetworkInterceptor(HttpsRedirectPolicy)
        .eventListenerFactory(RequestDiagnostics.listenerFactory)
        .addInterceptor(RequestDiagnostics.bodyInterceptor)

    val streamingClient: OkHttpClient by lazy {
        baseClientBuilder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS) // streaming must not cut long generations
            .build()
    }

    private val customClientCache = ConcurrentHashMap<String, OkHttpClient>()

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun createTrustAllManager(): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private val trustAllManager: X509TrustManager by lazy { createTrustAllManager() }

    fun clientForConfig(
        config: ProviderConfig,
        baseClient: OkHttpClient = streamingClient
    ): OkHttpClient {
        val timeoutSec = RequestTimeoutPolicy.normalize(config.readTimeoutSec)
        val proxy=config.proxy.normalized().also { it.validate() }
        if (baseClient === streamingClient && timeoutSec == RequestTimeoutPolicy.DEFAULT_SECONDS && !config.allowInsecureSsl &&
            proxy.mode==com.forgemind.app.data.model.ProviderProxyMode.SYSTEM) return baseClient
        fun build(): OkHttpClient {
            val b=baseClient.newBuilder().eventListenerFactory(RequestDiagnostics.listenerFactory)
                .readTimeout(timeoutSec.toLong(),TimeUnit.SECONDS)
            if(RequestDiagnostics.bodyInterceptor !in b.interceptors()) b.addInterceptor(RequestDiagnostics.bodyInterceptor)
            if(config.allowInsecureSsl) applyInsecureSsl(b)
            ProviderProxyPolicy.apply(b,proxy)
            return b.build()
        }
        if(baseClient!==streamingClient) return build()
        val key="${timeoutSec}_${config.allowInsecureSsl}_${ProviderProxyPolicy.cacheIdentity(config.copy(proxy=proxy))}"
        return synchronized(customClientCache) {
            customClientCache[key] ?: build().also { fresh ->
                if(customClientCache.size>=32) customClientCache.keys.firstOrNull()?.let(customClientCache::remove)
                customClientCache[key]=fresh
            }
        }
    }

    private fun applyInsecureSsl(builder: OkHttpClient.Builder) {
        runCatching {
            val sslCtx = SSLContext.getInstance("TLS")
            sslCtx.init(null, arrayOf(trustAllManager), SecureRandom())
            builder.sslSocketFactory(sslCtx.socketFactory, trustAllManager)
            builder.hostnameVerifier { _, _ -> true }
        }
    }

    fun applyProviderAuth(
        reqBuilder: Request.Builder,
        endpointUrl: String,
        config: ProviderConfig,
        apiKey: String,
        defaultMode: ProviderAuthMode
    ): String {
        val cleanKey = apiKey.trim()
        val mode = if (config.authMode == ProviderAuthMode.AUTO) defaultMode else config.authMode
        if (mode == ProviderAuthMode.NONE || cleanKey.isEmpty()) {
            return endpointUrl
        }
        return when (mode) {
            ProviderAuthMode.BEARER -> {
                reqBuilder.header("Authorization", "Bearer $cleanKey")
                endpointUrl
            }
            ProviderAuthMode.X_API_KEY -> {
                reqBuilder.header("x-api-key", cleanKey)
                endpointUrl
            }
            ProviderAuthMode.CUSTOM_HEADER -> {
                val h = config.customAuthHeader.trim().ifBlank { "X-API-Key" }
                reqBuilder.header(h, "${config.customAuthPrefix}$cleanKey")
                endpointUrl
            }
            ProviderAuthMode.QUERY_KEY -> {
                val param = config.customQueryParam.trim().ifBlank { "key" }
                val encodedParam = runCatching { URLEncoder.encode(param, "UTF-8") }.getOrDefault(param)
                val encodedVal = runCatching { URLEncoder.encode(cleanKey, "UTF-8") }.getOrDefault(cleanKey)
                val existingParam = Regex("""(?:^|[?&])${Regex.escape(encodedParam)}=""")
                if (existingParam.containsMatchIn(endpointUrl)) {
                    endpointUrl
                } else {
                    val sep = if ('?' in endpointUrl) '&' else '?'
                    "${endpointUrl}${sep}${encodedParam}=${encodedVal}"
                }
            }
            ProviderAuthMode.AUTO, ProviderAuthMode.NONE -> endpointUrl
        }
    }

    fun mergeExtraBody(base: JsonObject, extraBodyJson: String): JsonObject {
        val trimmed = extraBodyJson.trim()
        if (trimmed.isEmpty() || trimmed == "{}") return base
        val extraObj = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull()
            ?: return base
        if (extraObj.isEmpty()) return base
        return mergeJsonObjects(base, extraObj)
    }

    private fun mergeJsonObjects(target: JsonObject, patch: JsonObject): JsonObject = buildJsonObject {
        for ((k, v) in target) {
            val overrideVal = patch[k]
            if (overrideVal == null) {
                put(k, v)
            } else if (v is JsonObject && overrideVal is JsonObject) {
                put(k, mergeJsonObjects(v, overrideVal))
            } else {
                put(k, overrideVal)
            }
        }
        for ((k, v) in patch) {
            if (k !in target) {
                put(k, v)
            }
        }
    }

    fun applyCustomHeaders(builder: Request.Builder, headersJson: String) {
        if (headersJson.isBlank() || headersJson.trim() == "{}") return
        val headers = CustomHeadersParser.parseLenientForTransport(headersJson)
        if (headers.isEmpty()) return
        headers.forEach { (k, v) ->
            val cleanKey = k.trim()
            if (cleanKey.isBlank() || cleanKey.startsWith("_")) return@forEach
            if (v.isNotBlank()) {
                runCatching { builder.header(cleanKey, v) }
            }
        }
    }

    fun isOpenRouterConfig(
        config: ProviderConfig,
        provider: ProviderType = ProviderType.fromId(config.providerId)
    ): Boolean = provider == ProviderType.OPENROUTER ||
        config.baseUrl.contains("openrouter.ai", ignoreCase = true)

    /**
     * Queries OpenRouter's lightweight free account endpoints (`/api/v1/credits` and `/api/v1/auth/key`)
     * to attach real balance / key-limit diagnostics when an HTTP 402 error cannot be resolved automatically.
     */
    fun fetchOpenRouterAccountSummary(
        httpClient: OkHttpClient,
        config: ProviderConfig,
        apiKey: String
    ): String? {
        if (apiKey.isBlank() || !isOpenRouterConfig(config)) return null
        val fastClient = httpClient.newBuilder()
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(3000, TimeUnit.MILLISECONDS)
            .callTimeout(3500, TimeUnit.MILLISECONDS)
            .build()
        val base = normalizeBaseUrl(config.baseUrl, ProviderType.OPENROUTER.defaultBaseUrl)
            .removeSuffix("/chat/completions")
            .removeSuffix("/responses")
        val apiRoot = when {
            base.endsWith("/api/v1") -> base
            base.endsWith("/v1") -> base
            else -> "$base/api/v1"
        }

        fun getJson(path: String): JsonObject? = runCatching {
            val req = Request.Builder()
                .url("$apiRoot/$path")
                .header("Authorization", "Bearer ${apiKey.trim()}")
                .get()
                .build()
            fastClient.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@use null
                json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject["data"] as? JsonObject
            }
        }.getOrNull()

        val parts = mutableListOf<String>()
        getJson("credits")?.let { c ->
            val total = c["total_credits"]?.jsonPrimitive?.content?.toDoubleOrNull()
            val usage = c["total_usage"]?.jsonPrimitive?.content?.toDoubleOrNull()
            if (total != null && usage != null) {
                val rem = total - usage
                parts += String.format(java.util.Locale.US, "кредиты аккаунта: осталось \$%.4f (из \$%.2f)", rem, total)
            }
        }
        getJson("auth/key")?.let { k ->
            val limRem = k["limit_remaining"]?.jsonPrimitive?.content?.toDoubleOrNull()
            val lim = k["limit"]?.jsonPrimitive?.content?.toDoubleOrNull()
            val isFree = k["is_free_tier"]?.jsonPrimitive?.content?.toBooleanStrictOrNull()
            if (limRem != null && lim != null) {
                parts += String.format(java.util.Locale.US, "лимит ключа: осталось \$%.4f / \$%.2f", limRem, lim)
            }
            if (isFree == true) {
                parts += "режим аккаунта: free tier"
            }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    fun readAttachmentAsBase64(attachment: ChatAttachment, maxBytes: Long = 10 * 1024 * 1024): String? {
        if (attachment.kind == AttachmentKind.IMAGE) {
            return readImageAsBase64WithMime(attachment)?.base64
        }
        val file = File(attachment.localPath)
        if (!file.exists() || !file.isFile || file.length() > maxBytes) return null
        return runCatching {
            val bytes = file.readBytes()
            Base64.getEncoder().encodeToString(bytes)
        }.getOrNull()
    }

    /**
     * Encodes an image attachment to base64. Small images (<= [targetMaxBytes] and <= [maxDimensionPx])
     * are preserved byte-for-byte. Large camera photos or high-res screenshots (up to [maxRawBytes])
     * are safely downscaled and JPEG-compressed so they neither get dropped nor explode token/credit
     * budgets on providers such as OpenRouter. When [compactForBudget] is true (after a 402
     * `weight_exceeds_budget` response), aggressively compacts to <= 1024px / ~180 KB.
     * Falls back gracefully on non-Android JVM unit tests.
     */
    fun readImageAsBase64WithMime(
        attachment: ChatAttachment,
        maxRawBytes: Long = 30L * 1024 * 1024,
        maxDimensionPx: Int = 1536,
        targetMaxBytes: Int = 650_000,
        compactForBudget: Boolean = false
    ): EncodedImagePayload? {
        val effMaxDim = if (compactForBudget) minOf(maxDimensionPx, 1024) else maxDimensionPx
        val effTargetBytes = if (compactForBudget) minOf(targetMaxBytes, 180_000) else targetMaxBytes
        val file = File(attachment.localPath)
        if (!file.exists() || !file.isFile || file.length() <= 0L || file.length() > maxRawBytes) return null
        val rawMime = attachment.mimeType.trim().lowercase().ifBlank { "image/jpeg" }
        val origMime = if (rawMime == "image/jpg") "image/jpeg" else rawMime
        val rawLen = file.length()

        // Fast path for animated GIFs
        if (origMime == "image/gif" && !compactForBudget) {
            if (rawLen > 10L * 1024 * 1024) return null
            val b64 = runCatching { Base64.getEncoder().encodeToString(file.readBytes()) }.getOrNull() ?: return null
            return EncodedImagePayload(b64, origMime)
        }

        val isStandardVisionMime = origMime == "image/jpeg" || origMime == "image/png" || origMime == "image/webp"
        val bounds = runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
        }.getOrNull()

        val needsResizeOrConvert = !isStandardVisionMime ||
            (bounds != null && maxOf(bounds.first, bounds.second) > effMaxDim) ||
            rawLen > effTargetBytes
        if (!needsResizeOrConvert || bounds == null) {
            if (rawLen > 12L * 1024 * 1024) return null
            val b64 = runCatching { Base64.getEncoder().encodeToString(file.readBytes()) }.getOrNull() ?: return null
            return EncodedImagePayload(b64, origMime)
        }

        // Downscale & compress on Android
        val compressed: ByteArray? = runCatching {
            val (w, h) = bounds
            var sample = 1
            while ((w / sample) > effMaxDim * 2 || (h / sample) > effMaxDim * 2) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return@runCatching null
            val scaled = try {
                val maxSide = maxOf(decoded.width, decoded.height)
                if (maxSide > effMaxDim) {
                    val ratio = effMaxDim.toFloat() / maxSide.toFloat()
                    val nw = (decoded.width * ratio).toInt().coerceAtLeast(1)
                    val nh = (decoded.height * ratio).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(decoded, nw, nh, true).also {
                        if (it !== decoded) decoded.recycle()
                    }
                } else {
                    decoded
                }
            } catch (e: Throwable) {
                decoded.recycle()
                throw e
            }
            try {
                var quality = if (compactForBudget) 72 else 85
                val minQuality = if (compactForBudget) 52 else 65
                var outBytes: ByteArray
                while (true) {
                    val baos = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                    outBytes = baos.toByteArray()
                    if (outBytes.size <= effTargetBytes || quality <= minQuality) break
                    quality -= 10
                }
                outBytes
            } finally {
                scaled.recycle()
            }
        }.getOrNull()

        if (compressed != null && compressed.isNotEmpty() && (!isStandardVisionMime || compressed.size < rawLen)) {
            return EncodedImagePayload(
                base64 = Base64.getEncoder().encodeToString(compressed),
                mimeType = "image/jpeg"
            )
        }
        if (rawLen > 12L * 1024 * 1024) return null
        val fallbackB64 = runCatching { Base64.getEncoder().encodeToString(file.readBytes()) }.getOrNull() ?: return null
        return EncodedImagePayload(fallbackB64, origMime)
    }

    /**
     * Reduces wire-history media to only the single most recent image (turning older images into
     * compact text file descriptors) to slash base64 payload weight on `402 weight_exceeds_budget`.
     */
    fun keepOnlyLatestImage(messages: List<LlmWireMessage>): List<LlmWireMessage> {
        var keptOne = false
        val out = ArrayList<LlmWireMessage>(messages.size)
        for (msg in messages.asReversed()) {
            if (msg.attachments.none { it.kind == AttachmentKind.IMAGE }) {
                out += msg
                continue
            }
            val updated = msg.attachments.asReversed().map { att ->
                if (att.kind != AttachmentKind.IMAGE) {
                    att
                } else if (!keptOne) {
                    keptOne = true
                    att
                } else {
                    att.copy(kind = AttachmentKind.BINARY)
                }
            }.asReversed()
            out += msg.copy(attachments = updated)
        }
        return out.asReversed()
    }

    /**
     * Persists a model-generated image (either `data:image/...;base64,...`, raw base64, or `http(s)://` URL)
     * into `filesDir/chat_files` with no artificial character-length truncation, returning a [ChatAttachment]
     * ready to render inline in chat.
     */
    fun saveGeneratedImageAttachment(
        context: Context,
        dataOrUrl: String,
        mimeTypeHint: String = "image/png",
        suggestedName: String? = null,
        httpClient: OkHttpClient = streamingClient,
        requestJob: kotlinx.coroutines.Job? = null
    ): ChatAttachment? {
        val raw = dataOrUrl.trim()
        if (raw.isEmpty()) return null
        var mime = mimeTypeHint.ifBlank { "image/png" }
        val bytes: ByteArray = when {
            raw.startsWith("data:", ignoreCase = true) -> {
                val comma = raw.indexOf(',')
                if (comma <= 0) return null
                val meta = raw.substring(5, comma)
                val metaMime = meta.substringBefore(';').trim()
                if (metaMime.startsWith("image/", ignoreCase = true)) mime = metaMime
                val payload = raw.substring(comma + 1).replace("\\s+".toRegex(), "")
                runCatching { Base64.getDecoder().decode(payload) }.getOrNull() ?: return null
            }
            raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true) -> {
                runCatching {
                    val req = Request.Builder().url(raw).get().build()
                    val call=httpClient.newCall(req)
                    val cancellation=cancelCallWithJob(call,requestJob)
                    try { call.execute().use { resp ->
                        if (!resp.isSuccessful) return@runCatching null
                        resp.header("Content-Type")?.substringBefore(';')?.trim()
                            ?.takeIf { it.startsWith("image/", ignoreCase = true) }
                            ?.let { mime = it }
                        val bodyBytes = resp.body?.bytes() ?: return@runCatching null
                        if (bodyBytes.isEmpty() || bodyBytes.size > 30 * 1024 * 1024) null else bodyBytes
                    } } finally { cancellation.dispose() }
                }.getOrNull() ?: return null
            }
            else -> {
                val cleaned = raw.replace("\\s+".toRegex(), "")
                runCatching { Base64.getDecoder().decode(cleaned) }.getOrNull() ?: return null
            }
        }
        if (bytes.size < 16) return null

        // Refine MIME from magic bytes
        mime = when {
            bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() -> "image/png"
            bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() &&
                bytes[2] == 0xFF.toByte() -> "image/jpeg"
            bytes.size >= 12 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() -> "image/webp"
            bytes.size >= 6 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() -> "image/gif"
            else -> mime
        }
        val ext = when (mime.lowercase()) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            else -> "png"
        }
        val dir = File(context.filesDir, "chat_files").apply { mkdirs() }
        val cleanSuggested = suggestedName?.trim()?.replace(Regex("[^a-zA-Z0-9._-]"), "_")?.take(48)?.takeIf { it.isNotBlank() }
        val fileName = if (cleanSuggested != null) {
            if (cleanSuggested.contains('.')) cleanSuggested else "$cleanSuggested.$ext"
        } else {
            "gen_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.$ext"
        }
        val outFile = File(dir, fileName)
        return runCatching {
            outFile.writeBytes(bytes)
            ChatAttachment(
                id = UUID.randomUUID().toString(),
                name = outFile.name,
                mimeType = mime,
                localPath = outFile.absolutePath,
                sizeBytes = outFile.length(),
                kind = AttachmentKind.IMAGE,
                isFromAssistant = true
            )
        }.getOrNull()
    }

    fun formatNonImageAttachments(attachments: List<ChatAttachment>): String =
        formatAttachmentsAsText(attachments, includeImages = false)

    fun formatAttachmentsAsText(attachments: List<ChatAttachment>, includeImages: Boolean): String {
        val extras = if (includeImages) attachments else attachments.filter { it.kind != AttachmentKind.IMAGE }
        if (extras.isEmpty()) return ""
        return buildString {
            for (att in extras) {
                if (att.kind == AttachmentKind.IMAGE) {
                    appendLine("\n[Прикреплённое изображение: ${att.name} (${att.mimeType}, ${att.sizeBytes} байт, путь: ${att.localPath}) — текущие эндпоинты модели не принимают изображения напрямую]")
                } else {
                    appendLine("\n[Прикреплённый файл: ${att.name} (${att.mimeType}, ${att.sizeBytes} байт, путь: ${att.localPath})]")
                }
                if (!att.previewText.isNullOrBlank()) {
                    appendLine("```")
                    appendLine(att.previewText.take(12_000))
                    appendLine("```")
                }
            }
        }
    }

    fun isKeyRotationHttpCode(code: Int): Boolean =
        code == 429 || code == 401 || code == 402 || code == 403

    fun isTransientHttpCode(code: Int): Boolean =
        TransportRecoveryPolicy.transientHttp(code)

    fun extractHostFromRawUrl(raw: String): String {
        val noScheme = raw.trim().removeSuffix("#").trim()
            .replaceFirst(Regex("^https?://", RegexOption.IGNORE_CASE), "")
        val authority = noScheme.substringBefore('/').substringBefore('?').substringAfterLast('@')
        return if (authority.startsWith('[')) {
            authority.substringAfter('[').substringBefore(']')
        } else if (authority.count { it == ':' } > 1) {
            authority // Bare IPv6 host; a port requires brackets.
        } else {
            authority.substringBefore(':')
        }.trim().lowercase()
    }

    fun isIpLiteral(host: String): Boolean {
        val h = host.trim().removePrefix("[").removeSuffix("]")
        if (h.contains(':')) return true // IPv6
        val parts = h.split('.')
        return parts.size == 4 && parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }
    }

    fun isLocalOrPrivateHost(rawHostOrUrl: String): Boolean {
        val h = extractHostFromRawUrl(rawHostOrUrl)
        if (h.isBlank()) return false
        if (h == "localhost") return true
        if (h.contains(':')) {
            // No DNS probe: parse only a literal IPv6 address. Public IPv6 is not a LAN hostname.
            val literal = "http://[$h]/".toHttpUrlOrNull()?.host ?: return false
            val first = literal.substringBefore(':').toIntOrNull(16)
            return literal == "::1" || first != null && (first in 0xfc00..0xfdff || first in 0xfe80..0xfebf)
        }
        val ip = h.split('.').takeIf { parts -> parts.size == 4 && parts.all { part ->
            part.isNotEmpty() && part.all { it in '0'..'9' } && part.toIntOrNull()?.let { it in 0..255 } == true
        } }
            ?.map { it.toInt() }
        if (ip != null) {
            return ip == listOf(0, 0, 0, 0) || ip[0] in setOf(10, 127) ||
                ip[0] == 192 && ip[1] == 168 || ip[0] == 169 && ip[1] == 254 ||
                ip[0] == 172 && ip[1] in 16..31 || ip[0] == 100 && ip[1] in 64..127
        }
        if (h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home") ||
            h.endsWith(".internal") || h.endsWith(".home.arpa") || h.endsWith(".localdomain")
        ) {
            return true
        }
        // Single-label LAN machine name (e.g. "desktop-pc:11434")
        if (!h.contains('.') && h.any { it.isLetter() } && h.all { it.isLetterOrDigit() || it in "-_" }) return true
        return false
    }

    fun resolveEndpointUrl(
        config: ProviderConfig,
        defaultBaseUrl: String,
        buildStandardEndpoint: (String) -> String
    ): String {
        val rawTrimmed = config.baseUrl.replace(Regex("\\s+"), "")
        val forceExact = config.rawEndpointUrl || rawTrimmed.endsWith("#")
        if (forceExact && rawTrimmed.removeSuffix("#").isNotBlank()) {
            val exact = rawTrimmed.removeSuffix("#")
            val withScheme = if (exact.startsWith("http://", ignoreCase = true) ||
                exact.startsWith("https://", ignoreCase = true)
            ) {
                exact
            } else {
                (if (isLocalOrPrivateHost(exact)) "http://" else "https://") + exact
            }
            return withScheme
        }
        return buildStandardEndpoint(normalizeBaseUrl(config.baseUrl, defaultBaseUrl))
    }

    fun normalizeBaseUrl(raw: String, fallback: String): String {
        val compact = raw.replace(Regex("\\s+"), "")
            .removeSuffix("#")
            .ifBlank { fallback.trim().removeSuffix("#") }
            .trimEnd('/')
        val withScheme = if (compact.startsWith("http://", ignoreCase = true) ||
            compact.startsWith("https://", ignoreCase = true)
        ) {
            compact
        } else {
            val isLocal = isLocalOrPrivateHost(compact)
            (if (isLocal) "http://" else "https://") + compact
        }
        val schemeEnd = withScheme.indexOf("://") + 3
        val head = withScheme.substring(0, schemeEnd)
        val tail = withScheme.substring(schemeEnd).replace(Regex("/{2,}"), "/")
        return (head + tail).trimEnd('/')
    }

    fun isOpenAiReasoningModel(modelId: String): Boolean {
        val m = modelId.trim().lowercase().substringAfterLast('/')
        if (m.startsWith("gpt-5-chat")) return false
        return m == "o1" || m.startsWith("o1-") ||
            m == "o3" || m.startsWith("o3-") ||
            m == "o4" || m.startsWith("o4-") ||
            m == "gpt-5" || m.startsWith("gpt-5-") || m.startsWith("gpt-5.") ||
            m == "codex" || m.startsWith("codex-") || m.contains("-codex")
    }

    /**
     * OpenAI deprecated `max_tokens` in `/v1/chat/completions` in favor of `max_completion_tokens`
     * and rejects `max_tokens` with HTTP 400 on GPT-5 / o-series / Codex / newer models.
     */
    fun isDirectOpenAiEndpoint(config: ProviderConfig, provider: ProviderType): Boolean =
        (provider == ProviderType.OPENAI && config.isBuiltInProvider()) ||
            config.baseUrl.contains("api.openai.com", ignoreCase = true)

    /**
     * Stable, opaque per-session routing key for OpenAI Prompt Caching (`prompt_cache_key`)
     * so repeated turns of the same conversation land on the same warm KV-cache shard instead
     * of cold-prefilling after prefix hash collisions across chats.
     */
    fun buildOpenAiPromptCacheKey(sessionId: String?, modelId: String): String? {
        val sid = sessionId?.trim().orEmpty()
        if (sid.isEmpty()) return null
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("$sid|${modelId.trim().lowercase()}".toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(27)
        sb.append("fm-")
        for (i in 0 until 12) {
            sb.append(String.format(java.util.Locale.US, "%02x", digest[i].toInt() and 0xFF))
        }
        return sb.toString()
    }

    fun prefersMaxCompletionTokens(config: ProviderConfig, provider: ProviderType): Boolean {
        if (isOpenRouterConfig(config, provider)) return false
        if (isDirectOpenAiEndpoint(config, provider)) return true
        val m = config.modelId.trim().lowercase().substringAfterLast('/')
        return isOpenAiReasoningModel(m) || m.startsWith("gpt-5-chat")
    }

    fun isMistralEndpoint(config: ProviderConfig, provider: ProviderType): Boolean =
        (provider == ProviderType.MISTRAL && config.isBuiltInProvider()) ||
            config.baseUrl.contains("api.mistral.ai", ignoreCase = true)

    fun isDeepSeekReasoningModel(modelId: String): Boolean {
        val m = modelId.trim().lowercase()
        return m.contains("deepseek-reasoner") || m.contains("deepseek-r1") ||
            m.contains("kimi-k2-thinking") || m.contains("qwq") ||
            (m.contains("deepseek") && m.contains("thinking"))
    }

    private val MISTRAL_TOOL_ID_REGEX = Regex("^[a-zA-Z0-9]{9}$")
    private const val BASE62_ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"

    /** Mistral strictly requires tool_call_id to match ^[a-zA-Z0-9]{9}$. Deterministically maps foreign IDs. */
    fun normalizeMistralToolCallId(rawId: String): String {
        val trimmed = rawId.trim()
        if (MISTRAL_TOOL_ID_REGEX.matches(trimmed)) return trimmed
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(trimmed.ifEmpty { "tool" }.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(9)
        for (i in 0 until 9) {
            val unsigned = digest[i].toInt() and 0xFF
            sb.append(BASE62_ALPHABET[unsigned % BASE62_ALPHABET.length])
        }
        return sb.toString()
    }

    fun extractReadableError(rawBody: String, maxChars: Int = 500): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return ""
        val parsed = runCatching { json.parseToJsonElement(trimmed) }.getOrNull()
        if (parsed is JsonObject) {
            val errEl = parsed["error"]
            val extracted = when (errEl) {
                is JsonObject -> {
                    val msg = (errEl["message"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                        ?.takeIf { it.isNotBlank() }
                    val detail = (errEl["metadata"] as? JsonObject)
                        ?.get("raw")
                        ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                        ?.takeIf { it.isNotBlank() }
                    listOfNotNull(msg, detail?.takeIf { it != msg }).joinToString(" — ").takeIf { it.isNotBlank() }
                }
                is kotlinx.serialization.json.JsonPrimitive -> errEl.content.takeIf { it.isNotBlank() }
                else -> null
            } ?: (parsed["message"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                ?: (parsed["detail"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            if (!extracted.isNullOrBlank()) {
                return extracted.replace(Regex("\\s+"), " ").trim().take(maxChars)
            }
        }
        val cleaned = if (trimmed.startsWith("<") && trimmed.contains(">")) {
            trimmed
                .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
                .replace(Regex("<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
        } else {
            trimmed.replace(Regex("\\s+"), " ").trim()
        }
        return cleaned.take(maxChars)
    }

    fun isToolUnsupportedHttpError(code: Int, errText: String): Boolean {
        if (code !in listOf(400, 404, 422)) return false
        if (ContextBudgetRecovery.isImageInputUnsupportedError(code, errText)) return false
        val lower = errText.lowercase()
        val mentionsToolsOrTemplate = lower.contains("tool") ||
            lower.contains("function") ||
            lower.contains("jinja") ||
            lower.contains("chat_template")
        if (!mentionsToolsOrTemplate) return false
        return lower.contains("does not support") ||
            lower.contains("not support") ||
            lower.contains("unsupported") ||
            lower.contains("not enabled") ||
            lower.contains("no endpoints found that support tool") ||
            lower.contains("jinja") ||
            lower.contains("chat_template")
    }

    fun formatCompactToolCatalogForPrompt(tools: List<LlmToolSpec>, maxTools: Int = 36): String {
        if (tools.isEmpty()) return ""
        return buildString {
            appendLine()
            appendLine("=== РЕЗЕРВНЫЙ ТЕКСТОВЫЙ ПРОТОКОЛ ИНСТРУМЕНТОВ (<tool_call>) ===")
            appendLine("Сервер этой модели не принимает нативное поле API `tools`. Чтобы реально выполнить команду или инструмент, выведи блок `<tool_call>` с валидным JSON и останови генерацию до получения результата:")
            appendLine("<tool_call>")
            appendLine("{\"name\": \"run_command\", \"arguments\": {\"command\": \"ls -la\", \"target_env\": \"internal\"}}")
            appendLine("</tool_call>")
            appendLine("Для выполнения используй отдельный закрытый блок <tool_call> с JSON-объектом name и arguments (arguments тоже объект). Только имена из доступного каталога. Не выдумывай результат.")
            appendLine("Примеры кода и XML пиши внутри Markdown-блоков кода: они никогда не выполняются. Обычный текст, цитаты и inline-код тоже не являются вызовом.")
            appendLine("Полный каталог с JSON-схемами можно получить одним вызовом capabilities_catalog({}).")
            appendLine("Доступные инструменты:")
            tools.take(maxTools).forEach { spec ->
                val props = (spec.parametersSchema["properties"] as? JsonObject)?.keys.orEmpty()
                val req = (spec.parametersSchema["required"] as? JsonArray)
                    ?.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
                    ?.toSet()
                    .orEmpty()
                val paramsSig = props.joinToString(", ") { p -> if (p in req) p else "$p?" }
                val shortDesc = spec.description.lineSequence().firstOrNull().orEmpty().take(110)
                appendLine("- ${spec.name}($paramsSig): $shortDesc")
            }
            if (tools.size > maxTools) {
                appendLine("- ...и ещё ${tools.size - maxTools} инструментов (для MCP используй mcp_list_servers / mcp_call_tool).")
            }
        }
    }

    fun downgradeWireMessagesForTextTools(
        messages: List<LlmWireMessage>,
        tools: List<LlmToolSpec>
    ): List<LlmWireMessage> {
        val result = mutableListOf<LlmWireMessage>()
        val catalogSuffix = formatCompactToolCatalogForPrompt(tools)
        var injectedCatalog = false
        val pendingToolOutputs = StringBuilder()

        fun flushToolOutputsAsUser() {
            if (pendingToolOutputs.isEmpty()) return
            val text = pendingToolOutputs.toString()
            pendingToolOutputs.clear()
            val prev = result.lastOrNull()
            if (prev != null && prev.role == LlmRole.USER) {
                result[result.lastIndex] = prev.copy(
                    content = listOf(prev.content, text).filter { it.isNotBlank() }.joinToString("\n\n")
                )
            } else {
                result += LlmWireMessage(role = LlmRole.USER, content = text)
            }
        }

        for (m in messages) {
            when (m.role) {
                LlmRole.SYSTEM -> {
                    flushToolOutputsAsUser()
                    val content = if (!injectedCatalog && catalogSuffix.isNotBlank()) {
                        injectedCatalog = true
                        m.content + "\n" + catalogSuffix
                    } else {
                        m.content
                    }
                    result += m.copy(content = content, toolCalls = emptyList())
                }
                LlmRole.TOOL -> {
                    if (pendingToolOutputs.isNotEmpty()) pendingToolOutputs.append("\n\n")
                    pendingToolOutputs.append("[Результат инструмента ${m.toolName ?: "tool"}]:\n${m.content}")
                }
                LlmRole.ASSISTANT -> {
                    flushToolOutputsAsUser()
                    val callsText = if (m.toolCalls.isNotEmpty()) {
                        m.toolCalls.joinToString("\n") { tc ->
                            "<tool_call>\n{\"name\": ${json.encodeToString(kotlinx.serialization.serializer<String>(), tc.name)}, \"arguments\": ${tc.argumentsJson.ifBlank { "{}" }}}\n</tool_call>"
                        }
                    } else ""
                    val merged = listOf(m.content, callsText).filter { it.isNotBlank() }.joinToString("\n\n")
                    if (merged.isNotBlank()) {
                        result += LlmWireMessage(role = LlmRole.ASSISTANT, content = merged, attachments = m.attachments)
                    }
                }
                LlmRole.USER -> {
                    flushToolOutputsAsUser()
                    val prev = result.lastOrNull()
                    if (prev != null && prev.role == LlmRole.USER) {
                        result[result.lastIndex] = prev.copy(
                            content = listOf(prev.content, m.content).filter { it.isNotBlank() }.joinToString("\n\n"),
                            attachments = prev.attachments + m.attachments
                        )
                    } else {
                        result += m.copy(toolCalls = emptyList())
                    }
                }
            }
        }
        flushToolOutputsAsUser()
        if (!injectedCatalog && catalogSuffix.isNotBlank()) {
            result.add(0, LlmWireMessage(role = LlmRole.SYSTEM, content = catalogSuffix.trim()))
        }
        return result
    }
}
