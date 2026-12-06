package com.forgemind.app.llm

import kotlinx.serialization.json.*

/**
 * Recovery rules for explicitly rejected, non-streaming LLM requests:
 * 1) Context window overflow (`400/413/422`) -> cap output tokens to actual remaining window.
 * 2) Image-input / routing rejections (`404/400/422`, e.g. OpenRouter `"No endpoints found that
 *    support image input"` / `"Filter by Image Support"`) -> detect & relax restrictive provider
 *    routing before falling back.
 */
object ContextBudgetRecovery {
    private val CONTEXT_KEYWORDS = listOf(
        "context",
        "maximum context",
        "prompt is too long",
        "token count",
        "tokens limit",
        "max_tokens",
        "max_completion_tokens",
        "input tokens",
        "prompt tokens"
    )

    private val PROMPT_PATTERNS = listOf(
        // "7287 prompt tokens", "31000 input tokens", "120000 of text input"
        Regex("(\\d+)\\s*(?:prompt|input|of\\s+text\\s+input)\\b", RegexOption.IGNORE_CASE),
        // OpenAI / vLLM: "(7500 in your prompt; 1500 for the completion)" or "(30000 in the messages, 5000 in the completion)"
        Regex("\\((\\d+)\\s+(?:in\\s+(?:your\\s+|the\\s+)?(?:prompt|messages|input))", RegexOption.IGNORE_CASE),
        // OpenAI: "your messages resulted in 127500 tokens"
        Regex("messages\\s+resulted\\s+in\\s+(\\d+)\\s*tokens?", RegexOption.IGNORE_CASE),
        // OpenRouter: "Prompt tokens limit exceeded: 125000 + 8192 > 131072"
        Regex("prompt\\s+tokens?[^\\d]*(\\d+)\\s*\\+\\s*\\d+\\s*>", RegexOption.IGNORE_CASE),
        // Anthropic: "prompt is too long: 205000 tokens > 200000 maximum"
        Regex("prompt\\s+is\\s+too\\s+long[:\\s]+(\\d+)\\s*tokens?", RegexOption.IGNORE_CASE),
        // Gemini: "input token count (1050000) exceeds"
        Regex("input\\s+token\\s+count\\s*\\(?(\\d+)\\)?", RegexOption.IGNORE_CASE),
        // Generic: "request has 31000 input tokens" or "your prompt has 31000 tokens"
        Regex("(?:request|prompt)\\s+has\\s+(\\d+)\\s*(?:input\\s+)?tokens?", RegexOption.IGNORE_CASE)
    )

    private val WINDOW_PATTERNS = listOf(
        // "maximum context length is 128000 tokens", "context window of 8192", "context size: 32768"
        Regex("(?:maximum\\s+)?(?:context(?:[ _-]*(?:window|length|size|limit|budget))?)[\\s:=()]*?(?:of\\s+|is\\s+)?(\\d+)", RegexOption.IGNORE_CASE),
        // "8192 context", "131072 total", "32768 available"
        Regex("(\\d+)\\s*(?:context|total|available)\\b", RegexOption.IGNORE_CASE),
        // Gemini: "maximum number of tokens allowed (1048576)"
        Regex("maximum\\s+(?:number\\s+of\\s+)?tokens?(?:\\s+allowed)?[\\s:=()]*?(?:is\\s+|of\\s+)?(\\d+)", RegexOption.IGNORE_CASE),
        // Anthropic / OpenRouter: "> 200000 maximum", "> 131072"
        Regex(">\\s*(\\d+)", RegexOption.IGNORE_CASE)
    )

    private val RESTRICTIVE_PROVIDER_KEYS = setOf(
        "only",
        "order",
        "ignore",
        "quantizations",
        "data_collection"
    )

    private val MAX_OUTPUT_CAP_PATTERNS = listOf(
        // Anthropic: "max_tokens: 8192 > 4096, which is the maximum allowed number of output tokens"
        Regex("max_tokens\\s*:\\s*\\d+\\s*>\\s*(\\d+)", RegexOption.IGNORE_CASE),
        // OpenAI / proxies: "supports at most 4096 completion tokens" / "maximum allowed ... output tokens ... (4096)"
        Regex("(?:at\\s+most|max(?:imum)?(?:\\s+allowed)?(?:\\s+number\\s+of)?\\s+(?:completion|output)\\s+tokens?(?:\\s+(?:for\\s+this\\s+model|is))?)[\\s:=()]*?(\\d+)", RegexOption.IGNORE_CASE),
        // OpenAI: "max_completion_tokens must be <= 16384" / "max_tokens must be less than or equal to 4096"
        Regex("(?:max_tokens|max_completion_tokens|max_output_tokens|maxOutputTokens)[^\\d]*(?:<=|less\\s+than\\s+or\\s+equal\\s+to|cannot\\s+exceed|must\\s+not\\s+exceed|exceeds(?:\\s+the\\s+maximum\\s+of)?)[\\s:=()]*?(\\d+)", RegexOption.IGNORE_CASE)
    )

    fun outputLimit(error: String, requested: Int): Int? {
        if (CONTEXT_KEYWORDS.none { error.contains(it, ignoreCase = true) } &&
            !error.contains("output tokens", ignoreCase = true) &&
            !error.contains("completion tokens", ignoreCase = true) &&
            !error.contains("maxOutputTokens", ignoreCase = true)
        ) return null
        val prompt = PROMPT_PATTERNS.firstNotNullOfOrNull { regex ->
            regex.find(error)?.groupValues?.get(1)?.toLongOrNull()
        }
        val window = WINDOW_PATTERNS.firstNotNullOfOrNull { regex ->
            regex.find(error)?.groupValues?.get(1)?.toLongOrNull()
        }
        if (prompt != null && window != null) {
            val remaining = window - prompt - 32
            return remaining.takeIf { it in 1 until requested.toLong() }?.toInt()
        }
        // Direct output-token ceiling (e.g. Claude 3 Haiku max_tokens: 8192 > 4096)
        val cap = MAX_OUTPUT_CAP_PATTERNS.firstNotNullOfOrNull { regex ->
            regex.find(error)?.groupValues?.get(1)?.toLongOrNull()
        }
        return cap?.takeIf { it in 64 until requested.toLong() }?.toInt()
    }

    fun isImageInputUnsupportedError(code: Int, error: String): Boolean {
        if (code !in listOf(400, 404, 422, 200)) return false
        val lower = error.lowercase()
        if (lower.contains("filter by image support")) return true
        if (lower.contains("no endpoints found that support image")) return true
        if (lower.contains("does not support image") || lower.contains("not support image")) return true
        if (lower.contains("image input") && (lower.contains("no endpoints") || lower.contains("support") || lower.contains("invalid") || lower.contains("unsupported"))) return true
        if ((lower.contains("image_url") || lower.contains("input_image") || lower.contains("vision") || lower.contains("multimodal")) &&
            (lower.contains("no endpoints") || lower.contains("not support") || lower.contains("does not support") || lower.contains("unsupported") || lower.contains("invalid") || lower.contains("not allowed"))
        ) return true
        return false
    }

    /**
     * If the request body carries restrictive OpenRouter `provider` routing rules (`only`, `order`,
     * `ignore`, `quantizations`, `data_collection`, `allow_fallbacks: false`, `require_parameters: true`),
     * returns a relaxed copy with `{"provider":{"allow_fallbacks":true}}` so official vision endpoints can be reached.
     * Returns null when no restrictive provider routing was present.
     */
    fun relaxRestrictiveProviderRouting(body: JsonObject): JsonObject? {
        val providerObj = body["provider"] as? JsonObject ?: return null
        val hasRestriction = providerObj.keys.any { it in RESTRICTIVE_PROVIDER_KEYS } ||
            (providerObj["allow_fallbacks"] as? JsonPrimitive)?.booleanOrNull == false ||
            (providerObj["require_parameters"] as? JsonPrimitive)?.booleanOrNull == true
        if (!hasRestriction) return null
        return JsonObject(body.toMutableMap().apply {
            put("provider", buildJsonObject {
                put("allow_fallbacks", JsonPrimitive(true))
            })
        })
    }

    fun capped(body: JsonObject, limit: Int?, responses: Boolean): JsonObject {
        if (limit == null) return body
        val field = if (responses) "max_output_tokens" else if ("max_completion_tokens" in body) "max_completion_tokens" else "max_tokens"
        return JsonObject(body.toMutableMap().apply {
            remove("max_tokens"); remove("max_completion_tokens"); remove("max_output_tokens")
            put(field, JsonPrimitive(limit))
        })
    }
}
