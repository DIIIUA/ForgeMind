package com.forgemind.app.llm

import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.LlmRole
import com.forgemind.app.data.model.ProviderAuthMode
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ProviderType
import com.forgemind.app.data.model.ToolCallInfo
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Streaming SSE client for OpenAI Responses API (`/v1/responses`),
 * used by modern OpenAI endpoints, Codex/Responses proxies, Azure v1 Responses, and custom gateways.
 */
class OpenAiResponsesClient(
    private val client: OkHttpClient = LlmHttpFactory.streamingClient
) : LlmClient {

    override fun streamChat(
        config: ProviderConfig,
        messages: List<LlmWireMessage>,
        tools: List<LlmToolSpec>
    ): Flow<LlmStreamEvent> = flow {
        val provider = ProviderType.fromId(config.providerId)
        val providerTitle = config.customDisplayName.ifBlank { provider.displayName }
        val rawKeys = config.parsedKeys()
        if (config.requiresApiKey() && rawKeys.isEmpty()) {
            emitTracked(LlmStreamEvent.Error("Не указан API-ключ для $providerTitle.", retryable = false))
            return@flow
        }

        val httpClient = try {
            LlmHttpFactory.clientForConfig(config, client)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            emitTracked(LlmStreamEvent.Error("Ошибка конфигурации $providerTitle: ${e.message ?: e::class.java.simpleName}", retryable = false))
            return@flow
        }
        val keyPool = if (rawKeys.isEmpty()) listOf("") else rawKeys
        val isOpenRouter = LlmHttpFactory.isOpenRouterConfig(config, provider)
        val isDirectOpenAi = LlmHttpFactory.isDirectOpenAiEndpoint(config, provider)
        val endpointModelCacheKey = runCatching {
            LlmHttpFactory.resolveEndpointUrl(
                config = config,
                defaultBaseUrl = provider.defaultBaseUrl,
                buildStandardEndpoint = { normalized -> normalizeResponsesEndpoint(normalized) }
            )
        }.getOrNull()?.let { "$it|${config.modelId.trim().lowercase()}" }
        val sessionId = kotlinx.coroutines.currentCoroutineContext()[RequestSessionContext]?.sessionId
        val sessionPromptCacheKey = if (isDirectOpenAi) {
            LlmHttpFactory.buildOpenAiPromptCacheKey(sessionId, config.modelId)
        } else null
        var includePromptCacheKey = sessionPromptCacheKey != null &&
            (endpointModelCacheKey == null || !promptCacheKeyUnsupportedCache.containsKey(endpointModelCacheKey))
        var includeTools = tools.isNotEmpty()
        var includeReasoning = config.enableThinking &&
            config.reasoningEffort() != com.forgemind.app.data.model.ReasoningEffort.OFF &&
            isResponsesReasoningCapable(config.modelId)
        var includeReasoningSummary = isDirectOpenAi && includeReasoning &&
            (endpointModelCacheKey == null || !reasoningSummaryUnsupportedCache.containsKey(endpointModelCacheKey))
        var includeTemperature = !LlmHttpFactory.isOpenAiReasoningModel(config.modelId)
        var triedDropTemperature = false
        var relaxProviderRouting = false
        var triedImageWithoutExtras = false
        var savedToolsBeforeImageFallback = includeTools
        var savedReasoningBeforeImageFallback = includeReasoning
        var stripImages = false
        var lastError: LlmStreamEvent.Error? = null
        var recoveredOutput: Int? = null
        var contextRecoveryAttempts = 0

        keyLoop@ for ((keyIdx, apiKey) in keyPool.withIndex()) {
            if (keyIdx > 0 && !config.autoRotateKeys) break
            var attempts = 0
            while (attempts < 3) {
                attempts++
                var emittedAny = false
                var retryAfterMillis:Long?=null
                var retrySameKey = false
                var rotateKey = false

                val baseEndpoint = LlmHttpFactory.resolveEndpointUrl(
                    config = config,
                    defaultBaseUrl = provider.defaultBaseUrl,
                    buildStandardEndpoint = { normalized -> normalizeResponsesEndpoint(normalized) }
                )
                val effectiveMessages = if (!includeTools && tools.isNotEmpty()) {
                    LlmHttpFactory.downgradeWireMessagesForTextTools(messages, tools)
                } else {
                    messages
                }
                val hasImagesInRequest = !stripImages && effectiveMessages.any { m ->
                    m.role == LlmRole.USER && m.attachments.any { it.kind == AttachmentKind.IMAGE }
                }
                val uncappedBody = buildRequestBody(
                    config = config,
                    messages = effectiveMessages,
                    tools = if (includeTools) tools else emptyList(),
                    includeReasoning = includeReasoning,
                    stripImages = stripImages,
                    includeTemperature = includeTemperature,
                    promptCacheKey = if (includePromptCacheKey) sessionPromptCacheKey else null,
                    includeReasoningSummary = includeReasoningSummary
                )

                var bodyJson = ContextBudgetRecovery.capped(uncappedBody, recoveredOutput, true)
                if (relaxProviderRouting) {
                    bodyJson = ContextBudgetRecovery.relaxRestrictiveProviderRouting(bodyJson) ?: bodyJson
                }

                val call = try {
                    val reqBuilder = Request.Builder()
                        .header("Accept", "text/event-stream")
                        .header("Content-Type", "application/json")
                        .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))

                    val finalUrl = LlmHttpFactory.applyProviderAuth(
                        reqBuilder = reqBuilder,
                        endpointUrl = baseEndpoint,
                        config = config,
                        apiKey = apiKey,
                        defaultMode = if (apiKey.isNotBlank()) ProviderAuthMode.BEARER else ProviderAuthMode.NONE
                    )
                    reqBuilder.url(finalUrl)
                    if (isOpenRouter) {
                        reqBuilder.header("HTTP-Referer", "https://github.com/forgemind-android")
                        reqBuilder.header("X-Title", "ForgeMind Android IDE")
                    }
                    LlmHttpFactory.applyCustomHeaders(reqBuilder, config.customHeadersJson)
                    httpClient.newCall(reqBuilder.build())
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    emitTracked(LlmStreamEvent.Error("Ошибка URL/запроса $providerTitle: ${e.message ?: e::class.java.simpleName}", retryable = false))
                    return@flow
                }
                val usageMeter = ModelUsageTracking.begin()
                val cancelHook = cancelCallWithCoroutine(call)
                try {
                    call.execute().use { resp ->
                        retryAfterMillis=TransportRecoveryPolicy.retryAfterMillis(resp.header("Retry-After"))
                        if (!resp.isSuccessful) {
                            val errText = resp.body?.string().orEmpty().take(1500)
                            val code = resp.code
                            if (code in listOf(400, 413, 422) && contextRecoveryAttempts < 2) {
                                val requested = listOf("max_tokens", "max_completion_tokens", "max_output_tokens")
                                    .firstNotNullOfOrNull { bodyJson[it]?.jsonPrimitive?.intOrNull } ?: config.maxTokens
                                val limit = ContextBudgetRecovery.outputLimit(errText, requested)
                                if (limit != null) {
                                    contextRecoveryAttempts++
                                    recoveredOutput = limit
                                    emitTracked(LlmStreamEvent.StatusNote("Сервер сообщил предел контекста; лимит ответа уменьшен до $limit токенов."))
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    retrySameKey = true
                                    return@use
                                }
                            }
                            if (hasImagesInRequest && ContextBudgetRecovery.isImageInputUnsupportedError(code, errText)) {
                                if (!relaxProviderRouting && ContextBudgetRecovery.relaxRestrictiveProviderRouting(bodyJson) != null) {
                                    relaxProviderRouting = true
                                    emitTracked(LlmStreamEvent.StatusNote("Снимаю ограничения маршрутизации для официальных vision-эндпоинтов..."))
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    retrySameKey = true
                                    return@use
                                }
                                if (!triedImageWithoutExtras && (includeTools || includeReasoning)) {
                                    savedToolsBeforeImageFallback = includeTools
                                    savedReasoningBeforeImageFallback = includeReasoning
                                    triedImageWithoutExtras = true
                                    includeTools = false
                                    includeReasoning = false
                                    relaxProviderRouting = true
                                    emitTracked(LlmStreamEvent.StatusNote("Пробую официальный vision-эндпоинт модели без фильтра нативных инструментов..."))
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    retrySameKey = true
                                    return@use
                                }
                                if (!stripImages) {
                                    stripImages = true
                                    if (triedImageWithoutExtras) {
                                        includeTools = savedToolsBeforeImageFallback
                                        includeReasoning = savedReasoningBeforeImageFallback
                                    }
                                    emitTracked(LlmStreamEvent.StatusNote("Эндпоинты модели ${config.modelId} не поддерживают ввод изображений; отправляю описание файла."))
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    retrySameKey = true
                                    return@use
                                }
                            }
                            if (code in listOf(400, 422) && includePromptCacheKey &&
                                errText.contains("prompt_cache_key", ignoreCase = true)
                            ) {
                                includePromptCacheKey = false
                                if (endpointModelCacheKey != null) {
                                    if (promptCacheKeyUnsupportedCache.size > 256) promptCacheKeyUnsupportedCache.clear()
                                    promptCacheKeyUnsupportedCache[endpointModelCacheKey] = true
                                }
                                attempts = (attempts - 1).coerceAtLeast(0)
                                retrySameKey = true
                                return@use
                            }
                            if (code in listOf(400, 422) && includeReasoningSummary &&
                                (errText.contains("summary", ignoreCase = true) ||
                                    errText.contains("verified", ignoreCase = true))
                            ) {
                                includeReasoningSummary = false
                                if (endpointModelCacheKey != null) {
                                    if (reasoningSummaryUnsupportedCache.size > 256) reasoningSummaryUnsupportedCache.clear()
                                    reasoningSummaryUnsupportedCache[endpointModelCacheKey] = true
                                }
                                attempts = (attempts - 1).coerceAtLeast(0)
                                retrySameKey = true
                                return@use
                            }
                            if (code in listOf(400, 422) && includeReasoning &&
                                errText.contains("reasoning", ignoreCase = true)
                            ) {
                                includeReasoning = false
                                includeReasoningSummary = false
                                attempts = (attempts - 1).coerceAtLeast(0)
                                retrySameKey = true
                                return@use
                            }
                            if (code in listOf(400, 422) && includeTemperature && !triedDropTemperature &&
                                errText.contains("temperature", ignoreCase = true)
                            ) {
                                triedDropTemperature = true
                                includeTemperature = false
                                attempts = (attempts - 1).coerceAtLeast(0)
                                retrySameKey = true
                                return@use
                            }
                            if (code in listOf(400, 422) && includeTools && config.toolCallingMode != com.forgemind.app.data.model.ToolCallingMode.NATIVE &&
                                (errText.contains("tool", ignoreCase = true) || errText.contains("function", ignoreCase = true))
                            ) {
                                includeTools = false
                                attempts = (attempts - 1).coerceAtLeast(0)
                                retrySameKey = true
                                return@use
                            }
                            if (LlmHttpFactory.isKeyRotationHttpCode(code) && keyIdx + 1 < keyPool.size && config.autoRotateKeys) {
                                lastError = LlmStreamEvent.Error("HTTP $code: $errText", code, retryable = true,retryAfterMillis=retryAfterMillis)
                                rotateKey = true
                                return@use
                            }
                            if (LlmHttpFactory.isTransientHttpCode(code) && TransportRecoveryPolicy.clientMayRetry(attempts,retryAfterMillis)) {
                                lastError = LlmStreamEvent.Error("HTTP $code: $errText", code, retryable = true,retryAfterMillis=retryAfterMillis)
                                retrySameKey = true
                                return@use
                            }
                            val readableErr = LlmHttpFactory.extractReadableError(errText).ifBlank { errText }
                            val finalErrMessage = if (code == 402 && isOpenRouter) {
                                val diag = LlmHttpFactory.fetchOpenRouterAccountSummary(httpClient, config, apiKey)
                                val diagSuffix = if (!diag.isNullOrBlank()) " [$diag]" else ""
                                "$providerTitle HTTP $code$diagSuffix: $readableErr"
                            } else {
                                "$providerTitle HTTP $code: $readableErr"
                            }
                            emitTracked(LlmStreamEvent.Error(finalErrMessage, code, retryable = TransportRecoveryPolicy.transientHttp(code),retryAfterMillis=retryAfterMillis))
                            return@flow
                        }

                        val source = resp.body?.source()
                        if (source == null) {
                            lastError = LlmStreamEvent.Error("Пустой поток ответа от $providerTitle", retryable = true)
                            retrySameKey = TransportRecoveryPolicy.clientMayRetry(attempts,retryAfterMillis)
                            return@use
                        }

                        data class FnBuf(var callId: String = "", var name: String = "", val args: StringBuilder = StringBuilder())
                        val fnByItemId = linkedMapOf<String, FnBuf>()
                        val emittedCallIds = HashSet<String>()
                        var finishReason = "stop"
                        var terminal=false
                        var emittedReasoningSummary = false
                        val dataLines = mutableListOf<String>()

                        suspend fun processSse() {
                            if (dataLines.isEmpty()) return
                            val raw = dataLines.joinToString("\n").trim()
                            dataLines.clear()
                            if(raw.isEmpty()) return
                            if(raw=="[DONE]") {terminal=true;return}

                            val root = runCatching { LlmHttpFactory.json.parseToJsonElement(raw).jsonObject }
                                .getOrNull() ?: return

                            val type = (root["type"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                            when (type) {
                                "response.output_text.delta" -> {
                                    val delta = (root["delta"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                                    if (delta.isNotEmpty()) {
                                        emittedAny = true
                                        emitTracked(LlmStreamEvent.TextDelta(delta))
                                    }
                                }
                                "response.reasoning_summary_part.added" -> {
                                    if (emittedReasoningSummary) {
                                        emitTracked(LlmStreamEvent.ThinkingDelta("\n\n"))
                                    }
                                }
                                "response.reasoning_summary_text.delta",
                                "response.reasoning_text.delta" -> {
                                    val delta = (root["delta"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                                    if (delta.isNotEmpty()) {
                                        emittedAny = true
                                        if (type == "response.reasoning_summary_text.delta") {
                                            emittedReasoningSummary = true
                                        }
                                        emitTracked(LlmStreamEvent.ThinkingDelta(delta))
                                    }
                                }
                                "response.output_item.added" -> {
                                    val item = root["item"] as? JsonObject ?: return
                                    if ((item["type"] as? JsonPrimitive)?.contentOrNull == "function_call") {
                                        val itemId = (item["id"] as? JsonPrimitive)?.contentOrNull
                                            ?: (item["call_id"] as? JsonPrimitive)?.contentOrNull
                                            ?: "item_${fnByItemId.size}"
                                        val callId = (item["call_id"] as? JsonPrimitive)?.contentOrNull ?: itemId
                                        val fnName = (item["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                                        val buf = fnByItemId.getOrPut(itemId) { FnBuf() }
                                        buf.callId = callId
                                        if (fnName.isNotBlank()) buf.name = fnName
                                        emittedAny=true
                                        val initial=(item["arguments"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                                        if(initial.isNotEmpty() && buf.args.isEmpty()) buf.args.append(initial)
                                        emitTracked(LlmStreamEvent.ToolCallDraft(itemId,callId,buf.name,initial))
                                    }
                                }
                                "response.function_call_arguments.delta" -> {
                                    val itemId = (root["item_id"] as? JsonPrimitive)?.contentOrNull ?: "item_0"
                                    val delta = (root["delta"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                                    val buf = fnByItemId.getOrPut(itemId) { FnBuf(callId = itemId) }
                                    buf.args.append(delta)
                                    emittedAny=true
                                    emitTracked(LlmStreamEvent.ToolCallDraft(itemId,buf.callId,buf.name,delta))
                                }
                                "response.output_item.done" -> {
                                    val item = root["item"] as? JsonObject ?: return
                                    val itemType = (item["type"] as? JsonPrimitive)?.contentOrNull
                                    if (itemType == "image_generation_call") {
                                        val b64 = (item["result"] as? JsonPrimitive)?.contentOrNull
                                        if (!b64.isNullOrBlank()) {
                                            emittedAny = true
                                            val dataUrl = if (b64.startsWith("data:") || b64.startsWith("http")) b64 else "data:image/png;base64,$b64"
                                            emitTracked(LlmStreamEvent.ImageGenerated(dataUrl, "image/png"))
                                        }
                                    } else if (itemType == "function_call") {
                                        val itemId = (item["id"] as? JsonPrimitive)?.contentOrNull
                                            ?: (item["call_id"] as? JsonPrimitive)?.contentOrNull
                                            ?: "item_0"
                                        val buf = fnByItemId[itemId]
                                        val callId = (item["call_id"] as? JsonPrimitive)?.contentOrNull
                                            ?: buf?.callId?.takeIf { it.isNotBlank() }
                                            ?: "resp_call_${System.nanoTime()}"
                                        val fnName = (item["name"] as? JsonPrimitive)?.contentOrNull
                                            ?: buf?.name.orEmpty()
                                        val argsStr = (item["arguments"] as? JsonPrimitive)?.contentOrNull
                                            ?.takeIf { it.isNotBlank() }
                                            ?: buf?.args?.toString().orEmpty()
                                        if (fnName.isNotBlank() && emittedCallIds.add(callId)) {
                                            emittedAny = true
                                            finishReason = "tool_calls"
                                            emitTracked(
                                                LlmStreamEvent.ToolCallReady(
                                                    ToolCallInfo(
                                                        id = callId,
                                                        name = fnName,
                                                        argumentsJson = argsStr.ifBlank { "{}" }
                                                    ),draftKey=itemId
                                                )
                                            )
                                        }
                                    }
                                }
                                "response.completed", "response.incomplete" -> {
                                    terminal=true
                                    if((root["type"] as? JsonPrimitive)?.contentOrNull=="response.incomplete") finishReason="length"
                                    val respObj = root["response"] as? JsonObject
                                    val usage = respObj?.get("usage") as? JsonObject
                                    usage?.let { ProviderUsageParser.openAi(it,config,responses=true) }?.let { emitTracked(it) }
                                }
                                "error", "response.failed" -> {
                                    val errObj = (root["error"] as? JsonObject)
                                        ?: (root["response"] as? JsonObject)?.get("error") as? JsonObject
                                    val msg = (errObj?.get("message") as? JsonPrimitive)?.contentOrNull
                                        ?: root.toString()
                                    throw ProviderStreamException(msg,TransportRecoveryPolicy.providerCode(
                                        (errObj?.get("code") as? JsonPrimitive)?.intOrNull,
                                        (errObj?.get("type") as? JsonPrimitive)?.contentOrNull ?: (errObj?.get("code") as? JsonPrimitive)?.contentOrNull))
                                }
                                else -> {
                                    // Non-streaming JSON fallback if proxy returned a single `response` object
                                    if (!emittedAny && root.containsKey("output")) {
                                        terminal=true
                                        (root["usage"] as? JsonObject)?.let { ProviderUsageParser.openAi(it,config,true) }?.let { emitTracked(it) }
                                        val outArr = root["output"] as? JsonArray ?: return
                                        for (itemEl in outArr) {
                                            val item = itemEl as? JsonObject ?: continue
                                            when ((item["type"] as? JsonPrimitive)?.contentOrNull) {
                                                "message" -> {
                                                    val parts = item["content"] as? JsonArray ?: continue
                                                    for (pEl in parts) {
                                                        val p = pEl as? JsonObject ?: continue
                                                        val txt = (p["text"] as? JsonPrimitive)?.contentOrNull
                                                        if (!txt.isNullOrEmpty()) {
                                                            emittedAny = true
                                                            emitTracked(LlmStreamEvent.TextDelta(txt))
                                                        }
                                                    }
                                                }
                                                "image_generation_call" -> {
                                                    val b64 = (item["result"] as? JsonPrimitive)?.contentOrNull
                                                    if (!b64.isNullOrBlank()) {
                                                        emittedAny = true
                                                        val dataUrl = if (b64.startsWith("data:") || b64.startsWith("http")) b64 else "data:image/png;base64,$b64"
                                                        emitTracked(LlmStreamEvent.ImageGenerated(dataUrl, "image/png"))
                                                    }
                                                }
                                                "function_call" -> {
                                                    val callId = (item["call_id"] as? JsonPrimitive)?.contentOrNull
                                                        ?: "resp_call_${System.nanoTime()}"
                                                    val fnName = (item["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                                                    val args = (item["arguments"] as? JsonPrimitive)?.contentOrNull ?: "{}"
                                                    if (fnName.isNotBlank() && emittedCallIds.add(callId)) {
                                                        emittedAny = true
                                                        finishReason = "tool_calls"
                                                        emitTracked(LlmStreamEvent.ToolCallReady(ToolCallInfo(callId, fnName, args)))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        var sawSse = false
                        val rawLines = mutableListOf<String>()
                        var rawChars = 0
                        while (!terminal && !source.exhausted()) {
                            val line = source.readUtf8Line() ?: break
                            if (line.isEmpty()) {
                                processSse()
                            } else if (line.startsWith("data:")) {
                                sawSse = true
                                dataLines += line.removePrefix("data:").trimStart()
                            } else if (!sawSse && !line.startsWith("event:") && !line.startsWith(":") && rawChars < 65_536) {
                                rawLines += line
                                rawChars += line.length + 1
                            }
                        }
                        processSse()
                        if (!sawSse && rawLines.isNotEmpty()) {
                            dataLines += rawLines.joinToString("\n")
                            processSse()
                        }

                        if(!terminal) throw IncompleteStreamException()
                        for ((itemId, buf) in fnByItemId) {
                            if (buf.name.isNotBlank() && emittedCallIds.add(buf.callId.ifBlank { "call_${System.nanoTime()}" })) {
                                finishReason = "tool_calls"
                                emitTracked(
                                    LlmStreamEvent.ToolCallReady(
                                        ToolCallInfo(
                                            id = buf.callId.ifBlank { "call_${System.nanoTime()}" },
                                            name = buf.name,
                                            argumentsJson = buf.args.toString().ifBlank { "{}" }
                                        ),draftKey=itemId
                                    )
                                )
                            }
                        }

                        emitTracked(LlmStreamEvent.Done(finishReason))
                        return@flow
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    lastError = TransportRecoveryPolicy.failure("Ошибка $providerTitle: ${e.message ?: e::class.simpleName}",e).copy(retryAfterMillis=retryAfterMillis)
                    if (!emittedAny && lastError?.retryable==true && e !is IncompleteStreamException && TransportRecoveryPolicy.clientMayRetry(attempts,retryAfterMillis)) retrySameKey = true
                    else {
                        emitTracked(lastError!!)
                        return@flow
                    }
                } finally {
                    cancelHook.dispose()
                    usageMeter?.finish(call.isCanceled())
                }

                if (rotateKey) {
                    if(lastError?.retryAfterMillis!=null) {
                        if(lastError!!.retryAfterMillis!!>TransportRecoveryPolicy.MAX_AUTO_WAIT_MS) {emitTracked(lastError!!);return@flow}
                        TransportRecoveryPolicy.clientWait(attempts,lastError)
                    }
                    continue@keyLoop
                }
                if (retrySameKey) {
                    TransportRecoveryPolicy.clientWait(attempts,lastError)
                    continue
                }
                break
            }
        }

        emitTracked(lastError ?: LlmStreamEvent.Error("Все ключи или попытки $providerTitle исчерпаны.", retryable = false))
    }.flowOn(Dispatchers.IO)

    companion object {
        private val VERSIONED_SUFFIX_REGEX = Regex(""".*/v\d+$""", RegexOption.IGNORE_CASE)
        private val promptCacheKeyUnsupportedCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        private val reasoningSummaryUnsupportedCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

        internal fun clearEndpointCachesForTest() {
            promptCacheKeyUnsupportedCache.clear()
            reasoningSummaryUnsupportedCache.clear()
        }

        fun normalizeResponsesEndpoint(normalizedBase: String): String = when {
            normalizedBase.endsWith("/responses") -> normalizedBase
            VERSIONED_SUFFIX_REGEX.matches(normalizedBase) || normalizedBase.endsWith("/openai", ignoreCase = true) -> "$normalizedBase/responses"
            else -> "$normalizedBase/v1/responses"
        }

        fun isResponsesReasoningCapable(modelId: String): Boolean {
            if (LlmHttpFactory.isOpenAiReasoningModel(modelId)) return true
            val m = modelId.trim().lowercase()
            return m.contains("deepseek-r1") || m.contains("deepseek-reasoner") ||
                m.contains("thinking") || m.contains("qwq") || m.contains("grok-3-mini")
        }

        fun buildRequestBody(
            config: ProviderConfig,
            messages: List<LlmWireMessage>,
            tools: List<LlmToolSpec>,
            includeReasoning: Boolean,
            stripImages: Boolean = false,
            compactImages: Boolean = false,
            includeTemperature: Boolean = true,
            promptCacheKey: String? = null,
            includeReasoningSummary: Boolean = false
        ): JsonObject {
            val sysText = messages.filter { it.role == LlmRole.SYSTEM && it.content.isNotBlank() }
                .joinToString("\n\n") { it.content }
            val effort = config.reasoningEffort()
            val effectiveReasoning = includeReasoning &&
                effort != com.forgemind.app.data.model.ReasoningEffort.OFF &&
                isResponsesReasoningCapable(config.modelId)

            val core = buildJsonObject {
                put("model", JsonPrimitive(config.modelId.trim()))
                put("stream", JsonPrimitive(true))
                if (!promptCacheKey.isNullOrBlank()) {
                    put("prompt_cache_key", JsonPrimitive(promptCacheKey))
                }
                if (config.maxTokens > 0) {
                    put("max_output_tokens", JsonPrimitive(config.maxTokens))
                }
                if (sysText.isNotBlank()) {
                    put("instructions", JsonPrimitive(sysText))
                }
                if (effectiveReasoning) {
                    put("reasoning", buildJsonObject {
                        put("effort", JsonPrimitive(effort.id))
                        if (includeReasoningSummary) {
                            put("summary", JsonPrimitive("auto"))
                        }
                    })
                } else if (includeTemperature && !LlmHttpFactory.isOpenAiReasoningModel(config.modelId)) {
                    put("temperature", JsonPrimitive(config.temperature))
                }

                put("input", buildJsonArray {
                    for (msg in messages) {
                        when (msg.role) {
                            LlmRole.SYSTEM -> Unit
                            LlmRole.USER -> {
                                val extraText = LlmHttpFactory.formatAttachmentsAsText(msg.attachments, includeImages = stripImages)
                                val fullText = (msg.content + extraText).trim()
                                val imgs = if (stripImages) emptyList() else msg.attachments.filter { it.kind == AttachmentKind.IMAGE }
                                val contentParts = buildJsonArray {
                                    if (fullText.isNotEmpty()) {
                                        add(buildJsonObject {
                                            put("type", JsonPrimitive("input_text"))
                                            put("text", JsonPrimitive(fullText))
                                        })
                                    }
                                    for (img in imgs) {
                                        val encoded = LlmHttpFactory.readImageAsBase64WithMime(img, compactForBudget = compactImages) ?: continue
                                        add(buildJsonObject {
                                            put("type", JsonPrimitive("input_image"))
                                            put("image_url", JsonPrimitive("data:${encoded.mimeType};base64,${encoded.base64}"))
                                        })
                                    }
                                }.let { arr ->
                                    if (arr.isNotEmpty()) arr else buildJsonArray {
                                        add(buildJsonObject {
                                            put("type", JsonPrimitive("input_text"))
                                            put("text", JsonPrimitive(" "))
                                        })
                                    }
                                }
                                add(buildJsonObject {
                                    put("type", JsonPrimitive("message"))
                                    put("role", JsonPrimitive("user"))
                                    put("content", contentParts)
                                })
                            }
                            LlmRole.ASSISTANT -> {
                                if (msg.content.isNotBlank()) {
                                    add(buildJsonObject {
                                        put("type", JsonPrimitive("message"))
                                        put("role", JsonPrimitive("assistant"))
                                        put("content", buildJsonArray {
                                            add(buildJsonObject {
                                                put("type", JsonPrimitive("output_text"))
                                                put("text", JsonPrimitive(msg.content))
                                            })
                                        })
                                    })
                                }
                                for (tc in msg.toolCalls) {
                                    add(buildJsonObject {
                                        put("type", JsonPrimitive("function_call"))
                                        put("call_id", JsonPrimitive(tc.id))
                                        put("name", JsonPrimitive(tc.name))
                                        put("arguments", JsonPrimitive(tc.argumentsJson.ifBlank { "{}" }))
                                    })
                                }
                            }
                            LlmRole.TOOL -> {
                                add(buildJsonObject {
                                    put("type", JsonPrimitive("function_call_output"))
                                    put("call_id", JsonPrimitive(msg.toolCallId ?: "call_unknown"))
                                    put("output", JsonPrimitive(msg.content))
                                })
                            }
                        }
                    }
                })

                if (tools.isNotEmpty()) {
                    put("tools", buildJsonArray {
                        for (t in tools) {
                            add(buildJsonObject {
                                put("type", JsonPrimitive("function"))
                                put("name", JsonPrimitive(t.name))
                                put("description", JsonPrimitive(t.description))
                                put("parameters", t.parametersSchema)
                            })
                        }
                    })
                }
            }
            return LlmHttpFactory.mergeExtraBody(core, config.extraBodyJson)
        }
    }
}
