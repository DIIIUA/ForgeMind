package com.forgemind.app.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * Tolerant, safe parser and formatter for HTTP custom headers pasted by mobile users.
 *
 * Supports:
 * - Standard single-line or multi-line pretty JSON objects (including arbitrary indentation/newlines)
 * - Smart quotes (`“”„«»`) and trailing commas before `}`
 * - Unbraced JSON key-value pairs (`"CF-Access-Client-Id": "...", "CF-Access-Client-Secret": "..."`)
 * - Wrapped snippets (`"customHeaders": { ... }`, `{ "headers": { ... } }`, or full Antigravity/Colab JSON)
 * - Plain `Header-Name: value` lines and `curl -H "Header-Name: value"` flags
 */
object CustomHeadersParser {

    enum class DetectedFormat {
        EMPTY,
        JSON,
        WRAPPED_JSON,
        HEADER_LINES,
        CURL_FLAGS,
        INVALID
    }

    data class ParseResult(
        val headers: Map<String, String>,
        val error: String? = null,
        val format: DetectedFormat = DetectedFormat.EMPTY
    ) {
        val isValid: Boolean get() = error == null
    }

    private val prettyJson = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
    }

    private val trailingCommaRegex = Regex(",\\s*([}\\]])")
    private val curlHeaderRegex = Regex("""(?:^|\s)(?:-H|--header)\s+(?:"([^"]+)"|'([^']+)')""")

    fun parse(raw: String): ParseResult {
        val sanitized = sanitizeText(raw)
        if (sanitized.isBlank() || sanitized == "{}") {
            return ParseResult(emptyMap(), error = null, format = DetectedFormat.EMPTY)
        }

        // 1. JSON object (or JSON with trailing commas / smart quotes)
        if (sanitized.startsWith("{")) {
            val cleanedJson = stripTrailingCommas(sanitized)
            val parsedEl = runCatching { LlmHttpFactory.json.parseToJsonElement(cleanedJson) }.getOrNull()
                ?: return ParseResult(
                    emptyMap(),
                    error = "Invalid JSON syntax (check quotes, colons, and closing '}').",
                    format = DetectedFormat.INVALID
                )
            val obj = parsedEl as? JsonObject
                ?: return ParseResult(
                    emptyMap(),
                    error = "Headers must be a JSON object {\"Header\": \"Value\"}.",
                    format = DetectedFormat.INVALID
                )
            val unwrapped = unwrapKnownHeadersContainer(obj)
            val targetObj = unwrapped ?: obj
            val format = if (unwrapped != null) DetectedFormat.WRAPPED_JSON else DetectedFormat.JSON
            return extractValidatedHeaders(targetObj, format)
        }

        // Reject JSON arrays explicitly
        if (sanitized.startsWith("[")) {
            return ParseResult(
                emptyMap(),
                error = "Expected a JSON object {\"Header\": \"Value\"}, not a JSON array.",
                format = DetectedFormat.INVALID
            )
        }

        // 2. Fragment like `"customHeaders": { ... }` or `"Key": "Val", "Key2": "Val2"` (missing outer braces)
        if (sanitized.startsWith("\"")) {
            val wrappedCandidate = stripTrailingCommas("{$sanitized}")
            val parsedEl = runCatching { LlmHttpFactory.json.parseToJsonElement(wrappedCandidate) }.getOrNull()
            if (parsedEl is JsonObject) {
                val unwrapped = unwrapKnownHeadersContainer(parsedEl)
                val targetObj = unwrapped ?: parsedEl
                return extractValidatedHeaders(targetObj, DetectedFormat.WRAPPED_JSON)
            }
            return ParseResult(
                emptyMap(),
                error = "Invalid JSON fragment (check quotes, commas, and braces).",
                format = DetectedFormat.INVALID
            )
        }

        // 3. curl -H "Name: Value" flags
        val curlMatches = curlHeaderRegex.findAll(sanitized).toList()
        if (curlMatches.isNotEmpty()) {
            val map = linkedMapOf<String, String>()
            for (m in curlMatches) {
                val entry = (m.groupValues[1].ifEmpty { m.groupValues[2] }).trim()
                val colon = entry.indexOf(':')
                if (colon <= 0) continue
                val key = entry.substring(0, colon).trim()
                val value = entry.substring(colon + 1).trim()
                val err = validateHeaderEntry(key, value)
                if (err != null) return ParseResult(emptyMap(), error = err, format = DetectedFormat.INVALID)
                map[key] = value
            }
            if (map.isNotEmpty()) {
                return ParseResult(map, error = null, format = DetectedFormat.CURL_FLAGS)
            }
        }

        // 4. Plain HTTP header lines (`Name: Value` per line)
        val lines = sanitized.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }
            .toList()
        if (lines.isNotEmpty() && lines.all { line ->
                val colon = line.indexOf(':')
                colon > 0 && isValidHeaderName(line.substring(0, colon).trim())
            }
        ) {
            val map = linkedMapOf<String, String>()
            for (line in lines) {
                val colon = line.indexOf(':')
                val key = line.substring(0, colon).trim()
                val value = line.substring(colon + 1).trim()
                val err = validateHeaderEntry(key, value)
                if (err != null) return ParseResult(emptyMap(), error = err, format = DetectedFormat.INVALID)
                map[key] = value
            }
            return ParseResult(map, error = null, format = DetectedFormat.HEADER_LINES)
        }

        return ParseResult(
            emptyMap(),
            error = "Unrecognized format. Paste a JSON object {\"Header\": \"Value\"} or Header: Value lines.",
            format = DetectedFormat.INVALID
        )
    }

    fun toPrettyJson(headers: Map<String, String>): String {
        val cleaned = headers.entries
            .mapNotNull { (k, v) ->
                val ck = k.trim()
                val cv = v.trim()
                if (ck.isEmpty()) null else ck to cv
            }
        if (cleaned.isEmpty()) return "{}"
        val obj = buildJsonObject {
            cleaned.forEach { (k, v) -> put(k, JsonPrimitive(v)) }
        }
        return prettyJson.encodeToString(JsonObject.serializer(), obj)
    }

    fun toCanonicalJson(headers: Map<String, String>): String {
        val cleaned = headers.entries
            .mapNotNull { (k, v) ->
                val ck = k.trim()
                val cv = v.trim()
                if (ck.isEmpty()) null else ck to cv
            }
        if (cleaned.isEmpty()) return "{}"
        return buildJsonObject {
            cleaned.forEach { (k, v) -> put(k, JsonPrimitive(v)) }
        }.toString()
    }

    fun normalizeToJson(raw: String): String {
        val res = parse(raw)
        return if (res.isValid) toCanonicalJson(res.headers) else raw.trim().ifBlank { "{}" }
    }

    /**
     * Lenient parser for the HTTP transport layer (`LlmHttpFactory.applyCustomHeaders`):
     * extracts every valid header entry and skips individual malformed ones without dropping
     * valid sibling headers.
     */
    fun parseLenientForTransport(raw: String): Map<String, String> {
        val strict = parse(raw)
        if (strict.isValid) return strict.headers
        val sanitized = sanitizeText(raw)
        if (sanitized.isBlank() || sanitized == "{}") return emptyMap()
        val candidateJson = when {
            sanitized.startsWith("{") -> stripTrailingCommas(sanitized)
            sanitized.startsWith("\"") -> stripTrailingCommas("{$sanitized}")
            else -> return emptyMap()
        }
        val obj = runCatching { LlmHttpFactory.json.parseToJsonElement(candidateJson) as? JsonObject }
            .getOrNull() ?: return emptyMap()
        val targetObj = unwrapKnownHeadersContainer(obj) ?: obj
        val out = linkedMapOf<String, String>()
        for ((k, v) in targetObj) {
            val cleanKey = k.trim()
            if (cleanKey.isEmpty() || !isValidHeaderName(cleanKey)) continue
            val valStr = runCatching { (v as? JsonPrimitive)?.contentOrNull ?: v.toString() }.getOrNull().orEmpty().trim()
            if (valStr.isNotEmpty() && valStr.none { it == '\r' || it == '\n' || it == '\u0000' }) {
                out[cleanKey] = valStr
            }
        }
        return out
    }

    fun formatForEditor(raw: String): String {
        val res = parse(raw)
        return if (res.isValid) toPrettyJson(res.headers) else raw
    }

    fun isSensitiveHeader(name: String): Boolean {
        val low = name.trim().lowercase()
        return low.contains("secret") ||
            low.contains("token") ||
            low.contains("authorization") ||
            low.contains("api-key") ||
            low.contains("apikey") ||
            low.contains("cookie") ||
            low.contains("password") ||
            low.contains("passwd") ||
            low.contains("private")
    }

    fun maskHeaderValue(name: String, value: String): String {
        val clean = value.trim()
        if (!isSensitiveHeader(name) || clean.length <= 8) return clean
        return "${clean.take(4)}••••${clean.takeLast(4)}"
    }

    fun sanitizeText(raw: String): String {
        return raw
            .replace("\uFEFF", "")
            .replace("\u200B", "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace('“', '"')
            .replace('”', '"')
            .replace('„', '"')
            .replace('«', '"')
            .replace('»', '"')
            .replace('‘', '\'')
            .replace('’', '\'')
            .trim()
    }

    internal fun stripTrailingCommas(jsonText: String): String =
        trailingCommaRegex.replace(jsonText, "$1")

    private fun unwrapKnownHeadersContainer(obj: JsonObject): JsonObject? {
        // 1. Direct container like { "customHeaders": { ... } } or { "headers": { ... } }
        val directKeys = listOf("customHeaders", "custom_headers", "headers")
        for (k in directKeys) {
            val child = obj[k] as? JsonObject
            if (child != null && isStringMapLike(child)) {
                return child
            }
        }
        // 2. Nested Antigravity / Colab config like { "antigravity_add_model": { "customHeaders": { ... } } }
        for (wrapperKey in listOf("antigravity_add_model", "model_config", "provider_config", "config")) {
            val nested = obj[wrapperKey] as? JsonObject ?: continue
            for (k in directKeys) {
                val child = nested[k] as? JsonObject
                if (child != null && isStringMapLike(child)) {
                    return child
                }
            }
        }
        return null
    }

    private fun isStringMapLike(obj: JsonObject): Boolean =
        obj.values.all { it is JsonPrimitive }

    private fun extractValidatedHeaders(obj: JsonObject, format: DetectedFormat): ParseResult {
        val map = linkedMapOf<String, String>()
        for ((k, v) in obj) {
            val cleanKey = k.trim()
            if (cleanKey.isEmpty()) {
                return ParseResult(emptyMap(), error = "Header name cannot be empty.", format = DetectedFormat.INVALID)
            }
            if (v !is JsonPrimitive) {
                return ParseResult(
                    emptyMap(),
                    error = "Header '$cleanKey' must have a string/scalar value, not a nested object or array.",
                    format = DetectedFormat.INVALID
                )
            }
            val valStr = (v.contentOrNull ?: v.content).trim()
            val err = validateHeaderEntry(cleanKey, valStr)
            if (err != null) {
                return ParseResult(emptyMap(), error = err, format = DetectedFormat.INVALID)
            }
            map[cleanKey] = valStr
        }
        return ParseResult(map, error = null, format = format)
    }

    fun isValidHeaderName(name: String): Boolean {
        if (name.isEmpty() || name.length > 256) return false
        return name.all { ch ->
            ch.code in 0x21..0x7E && ch != ':' && ch != '"' && ch != '\'' && ch != '{' && ch != '}'
        }
    }

    private fun validateHeaderEntry(name: String, value: String): String? {
        if (!isValidHeaderName(name)) {
            return "Invalid HTTP header name '$name' (ASCII characters only, no spaces or colons)."
        }
        if (value.any { it == '\r' || it == '\n' || it == '\u0000' }) {
            return "Header '$name' value cannot contain line breaks."
        }
        return null
    }
}
