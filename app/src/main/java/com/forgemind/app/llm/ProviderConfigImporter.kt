package com.forgemind.app.llm

import com.forgemind.app.data.model.ProviderAuthMode
import com.forgemind.app.data.model.ProviderCategory
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.WireProtocol
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.util.UUID

/**
 * Parses pasted JSON provider configurations (including Antigravity/Colab Cloudflare Access
 * secret configs, OpenAI/Ollama/Anthropic/Gemini JSON snippets, or curl commands) into a
 * ready-to-save [ProviderConfig] draft.
 */
object ProviderConfigImporter {

    data class ImportedProviderDraft(
        val displayName: String,
        val baseUrl: String,
        val modelId: String,
        val wireProtocol: WireProtocol,
        val authMode: ProviderAuthMode,
        val apiKey: String,
        val rawEndpointUrl: Boolean,
        val customHeaders: Map<String, String>,
        val extraBodyJson: String = "{}",
        val contextWindow: Int? = null,
        val category: ProviderCategory = ProviderCategory.CUSTOM,
        val notes: List<String> = emptyList()
    )

    private val urlInCurlRegex = Regex("""https?://[^\s'"\\]+""")

    fun parse(raw: String): Result<ImportedProviderDraft> = runCatching {
        val cleaned = CustomHeadersParser.sanitizeText(raw)
        require(cleaned.isNotEmpty()) { "Paste a JSON configuration or curl command first." }

        if (cleaned.startsWith("{")) {
            val noTrailing = CustomHeadersParser.stripTrailingCommas(cleaned)
            val root = LlmHttpFactory.json.parseToJsonElement(noTrailing) as? JsonObject
                ?: error("Expected a JSON object.")
            return@runCatching parseJsonObject(root)
        }

        // Fallback: parse pasted `curl` snippet
        val urlMatch = urlInCurlRegex.find(cleaned)
            ?: error("Could not find a JSON object or http(s):// URL in pasted text.")
        val rawUrl = urlMatch.value.trimEnd(',', ';', ')')
        val hdrRes = CustomHeadersParser.parse(cleaned)
        val headers = hdrRes.headers.toMutableMap()
        var extractedApiKey = ""
        val authEntry = headers.entries.firstOrNull { it.key.equals("Authorization", ignoreCase = true) }
        if (authEntry != null && authEntry.value.startsWith("Bearer ", ignoreCase = true)) {
            extractedApiKey = authEntry.value.substring(7).trim()
            headers.remove(authEntry.key)
        }
        val modelRegex = Regex(""""model"\s*:\s*"([^"]+)"""")
        val modelId = modelRegex.find(cleaned)?.groupValues?.getOrNull(1).orEmpty()
        buildDraft(
            explicitName = "",
            rawUrl = rawUrl,
            providerHint = "",
            apiFormatHint = "",
            apiKey = extractedApiKey,
            modelId = modelId,
            headers = headers,
            extraBodyJson = "{}",
            contextWindow = null
        )
    }

    private fun parseJsonObject(root: JsonObject): ImportedProviderDraft {
        val nested = (root["antigravity_add_model"] as? JsonObject)
            ?: (root["model_config"] as? JsonObject)
            ?: (root["provider_config"] as? JsonObject)
            ?: (root["config"] as? JsonObject)
        val src = nested ?: root

        fun str(vararg keys: String): String {
            for (k in keys) {
                val fromSrc = (src[k] as? JsonPrimitive)?.contentOrNull?.trim()
                if (!fromSrc.isNullOrEmpty()) return fromSrc
                val fromRoot = (root[k] as? JsonPrimitive)?.contentOrNull?.trim()
                if (!fromRoot.isNullOrEmpty()) return fromRoot
            }
            return ""
        }

        val colabHostname = ((root["colab_secrets"] as? JsonObject)?.get("cloudflare_hostname") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val rawUrl = str("apiUrl", "api_url", "baseUrl", "base_url", "endpoint", "url", "hostname")
            .ifBlank { colabHostname }
        require(rawUrl.isNotBlank()) {
            "JSON does not contain a URL (expected apiUrl, baseUrl, url, endpoint, or hostname)."
        }

        val headersObj = (src["customHeaders"] as? JsonObject)
            ?: (src["custom_headers"] as? JsonObject)
            ?: (src["headers"] as? JsonObject)
            ?: (root["customHeaders"] as? JsonObject)
            ?: (root["custom_headers"] as? JsonObject)
            ?: (root["headers"] as? JsonObject)

        val headersMap = linkedMapOf<String, String>()
        headersObj?.forEach { (k, v) ->
            val ck = k.trim()
            val cv = (v as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (ck.isNotEmpty() && CustomHeadersParser.isValidHeaderName(ck)) {
                headersMap[ck] = cv
            }
        }

        val extraBodyEl = src["extraBody"] ?: src["extra_body"] ?: src["extraBodyJson"]
        val extraBodyJson = when (extraBodyEl) {
            is JsonObject -> extraBodyEl.toString()
            is JsonPrimitive -> extraBodyEl.contentOrNull?.trim().orEmpty().ifBlank { "{}" }
            else -> "{}"
        }

        val ctxWin = (src["contextWindow"] as? JsonPrimitive)?.intOrNull
            ?: (src["context_window"] as? JsonPrimitive)?.intOrNull
            ?: (src["contextLength"] as? JsonPrimitive)?.intOrNull

        return buildDraft(
            explicitName = str("name", "displayName", "display_name", "title", "label"),
            rawUrl = rawUrl,
            providerHint = str("provider", "providerType", "engine"),
            apiFormatHint = str("apiFormat", "api_format", "protocol", "wireProtocol", "wire_protocol"),
            apiKey = str("apiKey", "api_key", "key", "token"),
            modelId = str("model", "modelId", "model_id"),
            headers = headersMap,
            extraBodyJson = extraBodyJson,
            contextWindow = ctxWin?.takeIf { it >= 1024 }
        )
    }

    private fun buildDraft(
        explicitName: String,
        rawUrl: String,
        providerHint: String,
        apiFormatHint: String,
        apiKey: String,
        modelId: String,
        headers: Map<String, String>,
        extraBodyJson: String,
        contextWindow: Int?
    ): ImportedProviderDraft {
        val trimmedUrl = rawUrl.trim().trimEnd('/')
        val hasQuery = '?' in trimmedUrl
        val lowUrl = trimmedUrl.lowercase()
        val lowFmt = apiFormatHint.lowercase()
        val lowProv = providerHint.lowercase()
        val notes = mutableListOf<String>()

        val wireProtocol = when {
            lowFmt.contains("responses") || lowUrl.endsWith("/v1/responses") || lowUrl.endsWith("/responses") ->
                WireProtocol.OPENAI_RESPONSES
            lowFmt.contains("anthropic") || lowProv.contains("anthropic") || lowProv.contains("claude") || lowUrl.endsWith("/v1/messages") ->
                WireProtocol.ANTHROPIC
            lowFmt.contains("gemini") || lowProv.contains("gemini") || lowUrl.contains("/v1beta") ->
                WireProtocol.GEMINI
            lowFmt.contains("openai") || lowUrl.contains("/v1/chat/completions") || lowUrl.endsWith("/v1") ->
                WireProtocol.OPENAI_COMPAT
            lowFmt.contains("ollama") || lowProv.contains("ollama") || lowUrl.endsWith("/api/chat") || lowUrl.contains(":11434") ->
                WireProtocol.OLLAMA_NATIVE
            else -> WireProtocol.OPENAI_COMPAT
        }

        // Normalize standard endpoint suffixes into baseUrl so both chat AND /models discovery work out of the box.
        var rawEndpoint = false
        val normalizedBaseUrl = when {
            hasQuery -> {
                rawEndpoint = true
                trimmedUrl
            }
            wireProtocol == WireProtocol.OPENAI_COMPAT && lowUrl.endsWith("/v1/chat/completions") -> {
                notes += "Normalized /v1/chat/completions → /v1 so model discovery works automatically."
                trimmedUrl.dropLast("/chat/completions".length)
            }
            wireProtocol == WireProtocol.OPENAI_COMPAT && lowUrl.endsWith("/chat/completions") -> {
                trimmedUrl.dropLast("/chat/completions".length)
            }
            wireProtocol == WireProtocol.OPENAI_RESPONSES && lowUrl.endsWith("/v1/responses") -> {
                trimmedUrl.dropLast("/responses".length)
            }
            wireProtocol == WireProtocol.ANTHROPIC && lowUrl.endsWith("/v1/messages") -> {
                trimmedUrl.dropLast("/v1/messages".length)
            }
            wireProtocol == WireProtocol.OLLAMA_NATIVE && lowUrl.endsWith("/api/chat") -> {
                trimmedUrl.dropLast("/api/chat".length)
            }
            else -> trimmedUrl
        }

        val isLocal = LlmHttpFactory.isLocalOrPrivateHost(normalizedBaseUrl)
        val hasCfAccess = headers.keys.any { it.equals("CF-Access-Client-Id", ignoreCase = true) }
        val authMode = when {
            apiKey.isBlank() && (hasCfAccess || headers.isNotEmpty() || isLocal || wireProtocol == WireProtocol.OLLAMA_NATIVE) ->
                ProviderAuthMode.NONE
            apiKey.isBlank() -> ProviderAuthMode.NONE
            wireProtocol == WireProtocol.ANTHROPIC -> ProviderAuthMode.X_API_KEY
            wireProtocol == WireProtocol.GEMINI -> ProviderAuthMode.QUERY_KEY
            else -> ProviderAuthMode.BEARER
        }

        if (hasCfAccess) {
            notes += "Cloudflare Access headers detected (${headers.size})."
        }

        val host = normalizedBaseUrl
            .substringAfter("://", normalizedBaseUrl)
            .substringBefore('/')
            .substringBefore('?')
        val resolvedName = explicitName.ifBlank {
            val labelPrefix = when {
                lowProv.contains("ollama") -> "Ollama"
                wireProtocol == WireProtocol.ANTHROPIC -> "Anthropic"
                wireProtocol == WireProtocol.GEMINI -> "Gemini"
                hasCfAccess -> "Cloudflare AI"
                else -> "Custom AI"
            }
            if (host.isNotBlank()) "$labelPrefix · $host" else labelPrefix
        }

        return ImportedProviderDraft(
            displayName = resolvedName,
            baseUrl = normalizedBaseUrl,
            modelId = modelId.trim(),
            wireProtocol = wireProtocol,
            authMode = authMode,
            apiKey = apiKey.trim(),
            rawEndpointUrl = rawEndpoint,
            customHeaders = headers,
            extraBodyJson = extraBodyJson,
            contextWindow = contextWindow,
            category = if (isLocal) ProviderCategory.LOCAL_LAN else ProviderCategory.CUSTOM,
            notes = notes
        )
    }

    fun toProviderConfig(
        draft: ImportedProviderDraft,
        categoryOverride: ProviderCategory? = null
    ): ProviderConfig {
        val effCategory = categoryOverride ?: draft.category
        val prefix = if (effCategory == ProviderCategory.LOCAL_LAN) "lan" else "custom"
        val id = "${prefix}_${UUID.randomUUID().toString().take(8)}"
        val cleanModel = draft.modelId.trim()
        val ctx = draft.contextWindow ?: if (draft.wireProtocol == WireProtocol.OLLAMA_NATIVE) 32_768 else 128_000
        return ProviderConfig(
            providerId = id,
            customDisplayName = draft.displayName.trim(),
            baseUrl = draft.baseUrl.trim(),
            modelId = cleanModel,
            apiKeysRaw = draft.apiKey.trim(),
            customHeadersJson = CustomHeadersParser.toCanonicalJson(draft.customHeaders),
            extraBodyJson = draft.extraBodyJson.trim().ifBlank { "{}" },
            contextWindow = ctx,
            autoContextWindow = draft.contextWindow == null,
            modelContextOverrides = if (draft.contextWindow != null && cleanModel.isNotEmpty()) {
                mapOf(cleanModel to draft.contextWindow)
            } else emptyMap(),
            isUserCreated = true,
            categoryOverride = effCategory,
            wireProtocolOverride = draft.wireProtocol,
            authMode = draft.authMode,
            rawEndpointUrl = draft.rawEndpointUrl,
            savedModels = if (cleanModel.isNotEmpty()) listOf(cleanModel) else emptyList()
        )
    }
}
