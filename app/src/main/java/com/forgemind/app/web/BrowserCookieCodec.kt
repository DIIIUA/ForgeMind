package com.forgemind.app.web

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class BrowserCookieEntry(
    val name: String,
    val value: String,
    val domain: String,
    val path: String = "/",
    val secure: Boolean = false,
    val httpOnly: Boolean = false,
    val expiresEpochSec: Long? = null,
    val sameSite: String? = null
)

/**
 * Pure-Kotlin codec for browser cookie import/export in JSON (Cookie-Editor / EditThisCookie /
 * Playwright / Chrome DevTools) and Netscape cookies.txt formats, plus Cookie header fallback.
 */
object BrowserCookieCodec {

    private val prettyJson = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    private val looseJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun extractHost(rawUrl: String?): String {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isBlank() || trimmed.equals("about:blank", ignoreCase = true)) return ""
        val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        val parsed = runCatching { URI(withScheme).host }.getOrNull().orEmpty()
        if (parsed.isNotBlank()) return parsed.lowercase(Locale.ROOT)
        return trimmed
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringBefore(':')
            .trim()
            .lowercase(Locale.ROOT)
    }

    fun extractScheme(rawUrl: String?): String {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.startsWith("http://", ignoreCase = true)) return "http"
        return "https"
    }

    /**
     * Parses cookies from JSON, Netscape cookies.txt, or raw `Cookie:` header syntax.
     * [format]: "auto" | "json" | "netscape" | "header".
     */
    fun parseCookies(
        rawData: String,
        format: String = "auto",
        fallbackUrl: String? = null
    ): List<BrowserCookieEntry> {
        val text = rawData.trim()
        if (text.isBlank()) return emptyList()
        val fallbackDomain = extractHost(fallbackUrl)
        val fallbackSecure = extractScheme(fallbackUrl) == "https"

        val fmt = format.trim().lowercase(Locale.ROOT)
        val effectiveFmt = when (fmt) {
            "json" -> "json"
            "netscape", "cookies.txt", "txt" -> "netscape"
            "header", "raw" -> "header"
            else -> detectFormat(text)
        }

        val parsed = when (effectiveFmt) {
            "json" -> parseJson(text, fallbackDomain, fallbackSecure)
            "netscape" -> parseNetscape(text, fallbackDomain)
            else -> parseCookieHeader(text, fallbackDomain, fallbackSecure)
        }

        // Deduplicate by (domain.lowercase, path, name) keeping the last entry
        val deduped = LinkedHashMap<Triple<String, String, String>, BrowserCookieEntry>()
        for (c in parsed) {
            val cleanName = c.name.trim()
            val cleanDomain = c.domain.trim()
            if (cleanName.isEmpty() || cleanDomain.isEmpty()) continue
            val cleanPath = c.path.trim().ifBlank { "/" }
            val entry = c.copy(name = cleanName, domain = cleanDomain, path = cleanPath)
            deduped[Triple(cleanDomain.lowercase(Locale.ROOT), cleanPath, cleanName)] = entry
        }
        return deduped.values.toList()
    }

    fun detectFormat(rawText: String): String {
        val trimmed = rawText.trim()
        if (trimmed.startsWith("[") || trimmed.startsWith("{")) return "json"
        val lines = trimmed.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.any { it.startsWith("# Netscape", ignoreCase = true) || it.startsWith("# HTTP Cookie", ignoreCase = true) || it.startsWith("#HttpOnly_", ignoreCase = true) }) {
            return "netscape"
        }
        if (lines.any { !it.startsWith("#") && it.count { ch -> ch == '\t' } >= 6 }) {
            return "netscape"
        }
        return "header"
    }

    private fun parseJson(
        text: String,
        fallbackDomain: String,
        fallbackSecure: Boolean
    ): List<BrowserCookieEntry> {
        val root = looseJson.parseToJsonElement(text)
        return when (root) {
            is JsonArray -> root.mapNotNull { parseJsonCookieObject(it, fallbackDomain, fallbackSecure) }
            is JsonObject -> {
                val nested = root["cookies"]
                if (nested is JsonArray) {
                    nested.mapNotNull { parseJsonCookieObject(it, fallbackDomain, fallbackSecure) }
                } else if (root.containsKey("name") && root.containsKey("value")) {
                    listOfNotNull(parseJsonCookieObject(root, fallbackDomain, fallbackSecure))
                } else {
                    // Simple {"cookie_name": "cookie_value", ...} map
                    root.entries.mapNotNull { (k, v) ->
                        val prim = v as? JsonPrimitive ?: return@mapNotNull null
                        val valueStr = prim.contentOrNull ?: return@mapNotNull null
                        if (fallbackDomain.isBlank()) return@mapNotNull null
                        BrowserCookieEntry(
                            name = k.trim(),
                            value = valueStr,
                            domain = fallbackDomain,
                            path = "/",
                            secure = fallbackSecure
                        )
                    }
                }
            }
            else -> emptyList()
        }
    }

    private fun parseJsonCookieObject(
        el: JsonElement,
        fallbackDomain: String,
        fallbackSecure: Boolean
    ): BrowserCookieEntry? {
        val obj = el as? JsonObject ?: return null
        val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (name.isEmpty()) return null
        val value = (obj["value"] as? JsonPrimitive)?.contentOrNull ?: ""
        val rawDomain = (obj["domain"] as? JsonPrimitive)?.contentOrNull
            ?: (obj["host"] as? JsonPrimitive)?.contentOrNull
            ?: (obj["url"] as? JsonPrimitive)?.contentOrNull?.let { extractHost(it) }
            ?: fallbackDomain
        val domain = rawDomain.trim().ifBlank { fallbackDomain }
        if (domain.isBlank()) return null

        val path = (obj["path"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { "/" }
        val secure = (obj["secure"] as? JsonPrimitive)?.booleanOrNull ?: false
        val httpOnly = (obj["httpOnly"] as? JsonPrimitive)?.booleanOrNull
            ?: (obj["httponly"] as? JsonPrimitive)?.booleanOrNull
            ?: false

        val rawExp = obj["expirationDate"] ?: obj["expires"] ?: obj["expiry"] ?: obj["expiresAt"]
        val expiresSec = parseExpirySeconds(rawExp)

        val sameSite = normalizeSameSite((obj["sameSite"] as? JsonPrimitive)?.contentOrNull)

        return BrowserCookieEntry(
            name = name,
            value = value,
            domain = domain,
            path = path,
            secure = secure,
            httpOnly = httpOnly,
            expiresEpochSec = expiresSec,
            sameSite = sameSite
        )
    }

    private fun parseExpirySeconds(el: JsonElement?): Long? {
        val prim = el as? JsonPrimitive ?: return null
        val asLong = prim.longOrNull ?: prim.doubleOrNull?.toLong()
        if (asLong != null) {
            if (asLong <= 0L) return null
            // Convert milliseconds to seconds if value looks like epoch millis (> year 2286 in sec)
            return if (asLong > 10_000_000_000L) asLong / 1000L else asLong
        }
        val str = prim.contentOrNull?.trim().orEmpty()
        if (str.isEmpty() || str.equals("session", ignoreCase = true)) return null
        str.toDoubleOrNull()?.toLong()?.let { num ->
            if (num <= 0L) return null
            return if (num > 10_000_000_000L) num / 1000L else num
        }
        return null
    }

    private fun normalizeSameSite(raw: String?): String? {
        val s = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
        return when (s) {
            "strict" -> "Strict"
            "lax" -> "Lax"
            "none", "no_restriction" -> "None"
            else -> null
        }
    }

    private fun parseNetscape(text: String, fallbackDomain: String): List<BrowserCookieEntry> {
        val out = mutableListOf<BrowserCookieEntry>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trimEnd('\r', '\n')
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            var httpOnly = false
            val effectiveLine = when {
                trimmed.startsWith("#HttpOnly_", ignoreCase = true) -> {
                    httpOnly = true
                    trimmed.substring("#HttpOnly_".length)
                }
                trimmed.startsWith("#") -> continue
                else -> trimmed
            }
            val parts = effectiveLine.split('\t')
            if (parts.size < 6) continue
            val domain = parts[0].trim().ifBlank { fallbackDomain }
            if (domain.isBlank()) continue
            val path = parts[2].trim().ifBlank { "/" }
            val secure = parts[3].trim().equals("TRUE", ignoreCase = true)
            val expVal = parts[4].trim().toLongOrNull()?.takeIf { it > 0L }
            val name = parts[5].trim()
            val value = if (parts.size >= 7) parts.subList(6, parts.size).joinToString("\t") else ""
            if (name.isEmpty()) continue
            out += BrowserCookieEntry(
                name = name,
                value = value,
                domain = domain,
                path = path,
                secure = secure,
                httpOnly = httpOnly,
                expiresEpochSec = expVal
            )
        }
        return out
    }

    private fun parseCookieHeader(
        text: String,
        fallbackDomain: String,
        fallbackSecure: Boolean
    ): List<BrowserCookieEntry> {
        if (fallbackDomain.isBlank()) return emptyList()
        val cleaned = text.removePrefix("Cookie:").removePrefix("cookie:").trim()
        val out = mutableListOf<BrowserCookieEntry>()
        for (pair in cleaned.split(';')) {
            val trimmed = pair.trim()
            if (trimmed.isEmpty()) continue
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) continue
            val name = trimmed.substring(0, eqIdx).trim()
            val value = trimmed.substring(eqIdx + 1).trim()
            if (name.isEmpty()) continue
            out += BrowserCookieEntry(
                name = name,
                value = value,
                domain = fallbackDomain,
                path = "/",
                secure = fallbackSecure
            )
        }
        return out
    }

    /**
     * Parses the raw `name=val; name2=val2` string returned by Android's `CookieManager.getCookie(url)`.
     */
    fun parseRawCookieString(
        rawCookieHeader: String?,
        domain: String,
        secureDefault: Boolean = true,
        metadataLookup: ((name: String, domain: String) -> BrowserCookieEntry?)? = null
    ): List<BrowserCookieEntry> {
        val raw = rawCookieHeader?.trim().orEmpty()
        if (raw.isEmpty() || domain.isBlank()) return emptyList()
        val out = mutableListOf<BrowserCookieEntry>()
        for (segment in raw.split(';')) {
            val trimmed = segment.trim()
            if (trimmed.isEmpty()) continue
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) continue
            val name = trimmed.substring(0, eqIdx).trim()
            val value = trimmed.substring(eqIdx + 1).trim()
            if (name.isEmpty()) continue
            val meta = metadataLookup?.invoke(name, domain)
            out += if (meta != null) {
                meta.copy(name = name, value = value)
            } else {
                BrowserCookieEntry(
                    name = name,
                    value = value,
                    domain = domain,
                    path = "/",
                    secure = secureDefault
                )
            }
        }
        return out
    }

    fun formatAsJson(cookies: List<BrowserCookieEntry>): String {
        val arr = buildJsonArray {
            for (c in cookies) {
                add(
                    buildJsonObject {
                        put("name", JsonPrimitive(c.name))
                        put("value", JsonPrimitive(c.value))
                        put("domain", JsonPrimitive(c.domain))
                        put("path", JsonPrimitive(c.path.ifBlank { "/" }))
                        put("secure", JsonPrimitive(c.secure))
                        put("httpOnly", JsonPrimitive(c.httpOnly))
                        c.expiresEpochSec?.let { put("expirationDate", JsonPrimitive(it)) }
                        c.sameSite?.let { put("sameSite", JsonPrimitive(it)) }
                    }
                )
            }
        }
        return prettyJson.encodeToString(JsonArray.serializer(), arr)
    }

    fun formatAsNetscape(cookies: List<BrowserCookieEntry>): String = buildString {
        appendLine("# Netscape HTTP Cookie File")
        appendLine("# Exported by ForgeMind Agent Browser")
        for (c in cookies) {
            val prefix = if (c.httpOnly) "#HttpOnly_" else ""
            val includeSubdomains = if (c.domain.startsWith(".")) "TRUE" else "FALSE"
            val path = c.path.ifBlank { "/" }
            val secure = if (c.secure) "TRUE" else "FALSE"
            val expiry = c.expiresEpochSec ?: 0L
            appendLine("$prefix${c.domain}\t$includeSubdomains\t$path\t$secure\t$expiry\t${c.name}\t${c.value}")
        }
    }.trimEnd()

    /**
     * Resolves the URL to pass to Android `CookieManager.setCookie(url, setCookieHeader)`.
     */
    fun resolveTargetUrl(entry: BrowserCookieEntry, fallbackUrl: String? = null): String {
        val rawHost = entry.domain.trim().trimStart('.')
        if (rawHost.isBlank()) {
            val fb = fallbackUrl?.trim().orEmpty()
            return if (fb.contains("://")) fb else "https://$fb"
        }
        val scheme = when {
            entry.secure -> "https"
            fallbackUrl != null && extractHost(fallbackUrl).equals(rawHost, ignoreCase = true) ->
                extractScheme(fallbackUrl)
            rawHost == "localhost" || rawHost == "127.0.0.1" -> "http"
            else -> "https"
        }
        val path = entry.path.trim().ifBlank { "/" }.let { if (it.startsWith("/")) it else "/$it" }
        return "$scheme://$rawHost$path"
    }

    /**
     * Formats an RFC-compliant `Set-Cookie` header value for Android `CookieManager.setCookie`.
     */
    fun toSetCookieHeader(entry: BrowserCookieEntry): String = buildString {
        append(entry.name.trim()).append('=').append(entry.value)
        val path = entry.path.trim().ifBlank { "/" }
        append("; Path=").append(path)
        val domain = entry.domain.trim()
        if (domain.startsWith(".") && domain.length > 1) {
            append("; Domain=").append(domain)
        }
        entry.expiresEpochSec?.takeIf { it > 0L }?.let { sec ->
            append("; Expires=").append(formatRfc1123Date(sec))
        }
        if (entry.secure) {
            append("; Secure")
        }
        if (entry.httpOnly) {
            append("; HttpOnly")
        }
        normalizeSameSite(entry.sameSite)?.let { ss ->
            append("; SameSite=").append(ss)
            if (ss == "None" && !entry.secure) {
                append("; Secure")
            }
        }
    }

    fun formatRfc1123Date(epochSeconds: Long): String {
        val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("GMT")
        return fmt.format(Date(epochSeconds * 1000L))
    }

    /**
     * Strips the Android WebView `; wv` and `Version/X.Y` tokens from the platform default UA
     * so standard responsive web apps render properly instead of serving broken WebView fallbacks.
     */
    fun cleanWebViewUserAgent(defaultUa: String): String {
        val raw = defaultUa.trim()
        if (raw.isEmpty()) return ""
        return raw
            .replace(Regex(";\\s*wv(?=\\))"), "")
            .replace(Regex("\\s+Version/\\d+(?:\\.\\d+)*"), "")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
    }
}
