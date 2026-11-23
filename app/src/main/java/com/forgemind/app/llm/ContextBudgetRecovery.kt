package com.forgemind.app.llm

import kotlinx.serialization.json.*

/**
 * Recovery rules for explicitly rejected, non-streaming LLM requests:
 * 1) Context window overflow (`400/413/422`) -> cap output tokens to actual remaining window.
 * 2) Credit / in-flight reservation rejections (`402`, e.g. OpenRouter `in_flight_budget_exhausted`
 *    or `"can only afford N tokens"`) -> lower `max_tokens` to fit available reservation budget.
 * 3) Image-input / routing rejections (`404/400/422`, e.g. OpenRouter `"No endpoints found that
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

    private val AFFORDABLE_TOKEN_PATTERNS = listOf(
        // OpenRouter: "You requested up to 16384 tokens, but can only afford 4096."
        Regex("can\\s+only\\s+afford\\s+(?:up\\s+to\\s+)?(\\d+)\\b", RegexOption.IGNORE_CASE),
        Regex("only\\s+afford(?:ed)?\\s+(?:up\\s+to\\s+)?(\\d+)\\s*tokens?", RegexOption.IGNORE_CASE),
        Regex("affordable\\s+(?:max_tokens|tokens?)[:\\s=]+(\\d+)\\b", RegexOption.IGNORE_CASE)
    )

    private val RETRY_AFTER_JSON_PATTERN = Regex(
        "\"Retry-After\"\\s*:\\s*\"?(\\d+)\"?",
        RegexOption.IGNORE_CASE
    )

    private val IN_FLIGHT_KEYWORDS = listOf(
        "in_flight_budget_exhausted",
        "openrouter_in_flight_budget",
        "in-flight requests",
        "in_flight_budget",
        "in-flight budget"
    )

    private val WEIGHT_BUDGET_KEYWORDS = listOf(
        "weight_exceeds_budget",
        "openrouter_credits",
        "reduce max_tokens",
        "prompt size"
    )

    private val CREDIT_BUDGET_KEYWORDS = listOf(
        "in_flight_budget_exhausted",
        "openrouter_in_flight_budget",
        "in-flight requests",
        "weight_exceeds_budget",
        "openrouter_credits",
        "reduce max_tokens",
        "prompt size",
        "add credits",
        "exceed your available credits",
        "exceeds your",
        "fewer max_tokens",
        "can only afford",
        "more credits",
        "insufficient credits",
        "afford"
    )

    private val RESTRICTIVE_PROVIDER_KEYS = setOf(
        "only",
        "order",
        "ignore",
        "quantizations",
        "data_collection"
    )

    fun outputLimit(error: String, requested: Int): Int? {
        if (CONTEXT_KEYWORDS.none { error.contains(it, ignoreCase = true) }) return null
        val prompt = PROMPT_PATTERNS.firstNotNullOfOrNull { regex ->
            regex.find(error)?.groupValues?.get(1)?.toLongOrNull()
        } ?: return null
        val window = WINDOW_PATTERNS.firstNotNullOfOrNull { regex ->
            regex.find(error)?.groupValues?.get(1)?.toLongOrNull()
        } ?: return null
        val remaining = window - prompt - 32
        return remaining.takeIf { it in 1 until requested.toLong() }?.toInt()
    }

    fun isInFlightBudgetError(code: Int, error: String): Boolean {
        if (code != 402 && code != 429 && code != 200) return false
        return IN_FLIGHT_KEYWORDS.any { error.contains(it, ignoreCase = true) }
    }

    fun isWeightExceedsBudgetError(code: Int, error: String): Boolean {
        if (code != 402 && code != 400 && code != 200) return false
        return WEIGHT_BUDGET_KEYWORDS.any { error.contains(it, ignoreCase = true) }
    }

    fun isCreditBudgetError(code: Int, error: String): Boolean {
        if (code == 402) return true
        return code in listOf(400, 429, 200) && CREDIT_BUDGET_KEYWORDS.any { error.contains(it, ignoreCase = true) }
    }

    fun parseRetryAfterSeconds(headerValue: String?, errorBody: String): Int? {
        val fromHeader = headerValue?.trim()?.toIntOrNull()
        if (fromHeader != null && fromHeader > 0) return fromHeader.coerceAtMost(600)
        val fromJson = RETRY_AFTER_JSON_PATTERN.find(errorBody)?.groupValues?.get(1)?.toIntOrNull()
        return fromJson?.takeIf { it > 0 }?.coerceAtMost(600)
    }

    /**
     * Computes a reduced `max_tokens` ceiling when a provider (notably OpenRouter HTTP 402) rejects
     * the request's reserved output budget (`can only afford N` or `in_flight_budget_exhausted`).
     *
     * When [requested] <= 0 (Auto / omitted `max_tokens`), OpenRouter reserves up to a high fixed
     * per-request cap, so stepping aggressively `2048 -> 1024 -> 512 -> 256` slashes the upfront
     * reservation immediately before entering a `Retry-After` settle wait.
     */
    fun creditOutputLimit(error: String, requested: Int, attempt: Int = 1): Int? {
        val affordable = AFFORDABLE_TOKEN_PATTERNS.firstNotNullOfOrNull { regex ->
            regex.find(error)?.groupValues?.get(1)?.toIntOrNull()
        }
        if (affordable != null && affordable >= 64) {
            val safe = if (affordable > 256) (affordable - 64).coerceAtLeast(128) else affordable
            if (requested <= 0 || safe < requested) return safe
        }

        val isInFlight = IN_FLIGHT_KEYWORDS.any { error.contains(it, ignoreCase = true) }
        val isCreditMsg = isInFlight || CREDIT_BUDGET_KEYWORDS.any { error.contains(it, ignoreCase = true) }
        if (!isCreditMsg) return null

        val nextCap = when {
            requested <= 0 -> 2048
            requested > 4096 -> 2048
            requested > 2048 -> 1024
            requested > 1024 -> 512
            requested > 256 -> 256
            isInFlight -> requested.coerceAtLeast(256)
            else -> null
        }
        return nextCap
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
     * `ignore`, `allow_fallbacks: false`, `require_parameters: true`, etc.), returns a relaxed copy
     * with `{"provider":{"allow_fallbacks":true}}` so official vision/model endpoints can be reached.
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
