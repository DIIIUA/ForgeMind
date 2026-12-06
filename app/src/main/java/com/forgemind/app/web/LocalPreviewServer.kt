package com.forgemind.app.web

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class PreviewProxyRoute(
    val prefix: String,
    val targetBaseUrl: String,
    val stripPrefix: Boolean = false
)

class LocalPreviewServer {
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    @Volatile
    private var rootDir: File? = null

    private val proxyRoutes = ConcurrentHashMap<String, PreviewProxyRoute>()

    private val proxyClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    @Volatile
    var port: Int = 0
        private set

    @Synchronized
    fun start(directory: File): Int {
        rootDir = directory
        if (serverSocket?.isClosed == false && port > 0) {
            return port
        }
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        port = ss.localPort
        acceptJob = scope.launch {
            while (isActive && !ss.isClosed) {
                val sock = runCatching { ss.accept() }.getOrNull() ?: break
                launch {
                    runCatching { handleClient(sock) }
                }
            }
        }
        return port
    }

    fun updateDirectory(directory: File) {
        rootDir = directory
    }

    fun setProxyRoute(prefix: String, targetBaseUrl: String, stripPrefix: Boolean = false): PreviewProxyRoute {
        val normPrefix = normalizeProxyPrefix(prefix)
        val normTarget = validateLoopbackTarget(targetBaseUrl)
        val route = PreviewProxyRoute(normPrefix, normTarget, stripPrefix)
        proxyRoutes[normPrefix] = route
        return route
    }

    fun removeProxyRoute(prefix: String): Boolean {
        val normPrefix = normalizeProxyPrefix(prefix)
        return proxyRoutes.remove(normPrefix) != null
    }

    fun clearProxyRoutes() {
        proxyRoutes.clear()
    }

    fun listProxyRoutes(): List<PreviewProxyRoute> =
        proxyRoutes.values.sortedByDescending { it.prefix.length }

    internal fun matchProxyRoute(path: String): PreviewProxyRoute? {
        val cleanPath = if (path.startsWith("/")) path else "/$path"
        return proxyRoutes.values
            .filter { route ->
                cleanPath == route.prefix || cleanPath.startsWith("${route.prefix}/")
            }
            .maxByOrNull { it.prefix.length }
    }

    @Synchronized
    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        port = 0
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 30_000
            val input = BufferedInputStream(s.getInputStream())
            val reqLine = readAsciiLine(input) ?: return
            val parts = reqLine.split(' ')
            val method = parts.getOrNull(0)?.uppercase(Locale.ROOT) ?: "GET"
            val rawTarget = parts.getOrNull(1) ?: "/"
            val rawPath = rawTarget.substringBefore('?')
            val rawQuery = rawTarget.substringAfter('?', "")

            val headers = ArrayList<Pair<String, String>>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val k = line.substring(0, colon).trim()
                    val v = line.substring(colon + 1).trim()
                    if (k.isNotEmpty() && headers.size < 128) {
                        headers += k to v
                    }
                }
            }

            val out = s.getOutputStream()
            val matchedProxy = matchProxyRoute(rawPath)
            if (matchedProxy != null) {
                val rawLen = headers
                    .firstOrNull { it.first.equals("Content-Length", ignoreCase = true) }
                    ?.second?.toLongOrNull() ?: 0L
                if (rawLen > MAX_PROXY_BODY_BYTES.toLong()) {
                    sendText(out, 413, "413 Payload Too Large")
                    return
                }
                val contentLength = rawLen.toInt().coerceAtLeast(0)
                val reqBodyBytes = if (contentLength > 0) readExactBytes(input, contentLength) else ByteArray(0)
                forwardToProxy(out, method, rawPath, rawQuery, headers, reqBodyBytes, matchedProxy)
                return
            }

            val decodedPath = percentDecodePath(rawPath)
            val relPath = decodedPath.trimStart('/').ifBlank { "index.html" }
            val base = rootDir

            if (base == null || !base.exists()) {
                sendHtml(out, 404, missingHtml("Workspace folder is not selected"))
                return
            }

            val candidate = File(base, relPath)
            val resolved = if (candidate.isDirectory) File(candidate, "index.html") else candidate
            val baseCanon = base.canonicalPath
            val resolvedCanon = resolved.canonicalPath
            if (resolvedCanon != baseCanon && !resolvedCanon.startsWith(baseCanon + File.separator)) {
                sendText(out, 403, "403 Forbidden")
                return
            }
            if (!resolved.exists() || !resolved.isFile) {
                sendHtml(
                    out,
                    404,
                    missingHtml("File <code>${escapeHtml(relPath)}</code> not found. Start a dev server in Terminal or create <code>index.html</code>.")
                )
                return
            }

            val length = resolved.length().coerceAtLeast(0L)
            val mime = guessMime(resolved.name)
            val header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: $mime\r\n" +
                "Content-Length: $length\r\n" +
                "Cache-Control: no-store\r\n" +
                "Connection: close\r\n\r\n"
            out.write(header.toByteArray(Charsets.US_ASCII))
            if (method != "HEAD" && length > 0L) {
                resolved.inputStream().use { fis ->
                    fis.copyTo(out, 32 * 1024)
                }
            }
            out.flush()
        }
    }

    private fun forwardToProxy(
        out: OutputStream,
        method: String,
        rawPath: String,
        rawQuery: String,
        headers: List<Pair<String, String>>,
        bodyBytes: ByteArray,
        route: PreviewProxyRoute
    ) {
        val upstreamPath = buildUpstreamPath(rawPath, route)
        val upstreamUrl = buildString {
            append(route.targetBaseUrl)
            append(upstreamPath)
            if (rawQuery.isNotEmpty()) {
                append('?')
                append(rawQuery)
            }
        }
        runCatching {
            val contentType = headers
                .firstOrNull { it.first.equals("Content-Type", ignoreCase = true) }
                ?.second
            val allowsBody = method !in setOf("GET", "HEAD")
            val okBody = when {
                allowsBody -> bodyBytes.toRequestBody(contentType?.toMediaTypeOrNull())
                else -> null
            }
            val reqBuilder = Request.Builder().url(upstreamUrl).method(method, okBody)
            headers.forEach { (k, v) ->
                val lower = k.lowercase(Locale.ROOT)
                if (lower !in HOP_BY_HOP_HEADERS && lower != "host" && lower != "content-length") {
                    reqBuilder.addHeader(k, v)
                }
            }
            proxyClient.newCall(reqBuilder.build()).execute().use { resp ->
                val respBytes = resp.body?.byteStream()?.use { stream ->
                    readBoundedBytes(stream, MAX_PROXY_BODY_BYTES)
                } ?: ByteArray(0)
                val statusMsg = resp.message.ifBlank { "OK" }
                val headerBuf = StringBuilder()
                headerBuf.append("HTTP/1.1 ").append(resp.code).append(' ').append(statusMsg).append("\r\n")
                for (i in 0 until resp.headers.size) {
                    val hk = resp.headers.name(i)
                    val hv = resp.headers.value(i)
                    val lower = hk.lowercase(Locale.ROOT)
                    if (lower !in HOP_BY_HOP_HEADERS && lower != "content-length") {
                        headerBuf.append(hk).append(": ").append(hv).append("\r\n")
                    }
                }
                headerBuf.append("Content-Length: ").append(respBytes.size).append("\r\n")
                headerBuf.append("Connection: close\r\n\r\n")
                out.write(headerBuf.toString().toByteArray(Charsets.US_ASCII))
                if (method != "HEAD" && respBytes.isNotEmpty()) {
                    out.write(respBytes)
                }
                out.flush()
            }
        }.onFailure { err ->
            runCatching {
                sendText(out, 502, "502 Bad Gateway (proxy ${route.prefix} -> ${route.targetBaseUrl}): ${err.message}")
            }
        }
    }

    private fun readBoundedBytes(input: InputStream, maxBytes: Int): ByteArray {
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) error("Proxy response exceeded $maxBytes bytes")
            baos.write(buf, 0, n)
        }
        return baos.toByteArray()
    }

    private fun readAsciiLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream(128)
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
            if (baos.size() > 16_384) break
            b = input.read()
        }
        return baos.toString(Charsets.US_ASCII.name())
    }

    private fun readExactBytes(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(buf, offset, count - offset)
            if (n <= 0) break
            offset += n
        }
        return if (offset == count) buf else buf.copyOf(offset)
    }

    private fun sendText(out: OutputStream, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $code Text\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun sendHtml(out: OutputStream, code: Int, html: String) {
        val bytes = html.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $code HTML\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun missingHtml(msg: String) = """
        <!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <style>body{background:#0E1117;color:#E6EDF3;font-family:system-ui;display:flex;flex-direction:column;align-items:center;justify-content:center;height:100vh;margin:0;padding:24px;text-align:center}code{background:#1F2937;padding:2px 6px;border-radius:4px}</style>
        </head><body><h2>Web Preview</h2><p>$msg</p></body></html>
    """.trimIndent()

    private fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "js", "mjs" -> "application/javascript; charset=utf-8"
        "json" -> "application/json; charset=utf-8"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "ico" -> "image/x-icon"
        "wasm" -> "application/wasm"
        "txt", "md" -> "text/plain; charset=utf-8"
        "xml" -> "application/xml; charset=utf-8"
        "pdf" -> "application/pdf"
        "woff2" -> "font/woff2"
        "woff" -> "font/woff"
        else -> "application/octet-stream"
    }

    companion object {
        private const val MAX_PROXY_BODY_BYTES = 10 * 1024 * 1024
        private val HOP_BY_HOP_HEADERS = setOf(
            "connection", "keep-alive", "proxy-authenticate", "proxy-authorization",
            "te", "trailers", "transfer-encoding", "upgrade"
        )

        fun normalizeProxyPrefix(raw: String): String {
            val cleaned = "/" + raw.trim().trim('/')
            require(cleaned != "/") { "proxy_prefix cannot be root '/'; use a sub-path like '/api'." }
            require(!cleaned.contains("..")) { "proxy_prefix cannot contain '..'." }
            return cleaned
        }

        fun validateLoopbackTarget(rawTarget: String): String {
            val trimmed = rawTarget.trim().trimEnd('/')
            val uri = runCatching { URI(trimmed) }.getOrNull()
                ?: throw IllegalArgumentException("Invalid proxy_target URL: '$rawTarget'")
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            require(scheme == "http" || scheme == "https") {
                "proxy_target must start with http:// or https://"
            }
            require(uri.rawUserInfo.isNullOrEmpty()) {
                "proxy_target must not contain userinfo credentials"
            }
            require(uri.rawQuery == null && uri.rawFragment == null) {
                "proxy_target must not contain query parameters or fragments"
            }
            val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
            require(host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]") {
                "proxy_target is restricted to loopback (127.0.0.1 or localhost) for security; got '$host'"
            }
            return trimmed
        }

        internal fun percentDecodePath(rawPath: String): String {
            if (!rawPath.contains('%')) return rawPath
            val out = ByteArrayOutputStream(rawPath.length)
            var i = 0
            while (i < rawPath.length) {
                val ch = rawPath[i]
                if (ch == '%' && i + 2 < rawPath.length) {
                    val hi = Character.digit(rawPath[i + 1], 16)
                    val lo = Character.digit(rawPath[i + 2], 16)
                    if (hi >= 0 && lo >= 0) {
                        out.write((hi shl 4) or lo)
                        i += 3
                        continue
                    }
                }
                val bytes = ch.toString().toByteArray(Charsets.UTF_8)
                out.write(bytes)
                i++
            }
            return out.toString(Charsets.UTF_8.name())
        }

        internal fun escapeHtml(raw: String): String = buildString(raw.length) {
            for (ch in raw) {
                when (ch) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&#39;")
                    else -> append(ch)
                }
            }
        }

        internal fun buildUpstreamPath(rawPath: String, route: PreviewProxyRoute): String {
            val clean = if (rawPath.startsWith("/")) rawPath else "/$rawPath"
            if (!route.stripPrefix) return clean
            val stripped = clean.removePrefix(route.prefix)
            return if (stripped.isEmpty()) "/" else if (stripped.startsWith("/")) stripped else "/$stripped"
        }
    }
}
