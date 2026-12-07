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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient

class OpenAiCompatibleClient(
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
            emitTracked(LlmStreamEvent.Error("Не указан API-ключ для $providerTitle. Откройте Настройки -> Провайдеры.", retryable = false))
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
        val rawEndpointForCache = runCatching {
            LlmHttpFactory.resolveEndpointUrl(config, provider.defaultBaseUrl) { normalized ->
                normalizeChatEndpoint(normalized)
            }
        }.getOrNull()
        val endpointModelCacheKey = rawEndpointForCache?.let { "$it|${config.modelId.trim().lowercase()}" }
        if (endpointModelCacheKey != null && !config.rawEndpointUrl && !config.baseUrl.trim().endsWith("#") &&
            responsesOnlyCache.containsKey(endpointModelCacheKey)
        ) {
            OpenAiResponsesClient(client).streamChat(config, messages, tools).collect { emit(it) }
            return@flow
        }
        val sessionId = kotlinx.coroutines.currentCoroutineContext()[RequestSessionContext]?.sessionId
        val sessionPromptCacheKey = if (isDirectOpenAi) {
            LlmHttpFactory.buildOpenAiPromptCacheKey(sessionId, config.modelId)
        } else null
        var includePromptCacheKey = sessionPromptCacheKey != null &&
            (endpointModelCacheKey == null || !promptCacheKeyUnsupportedCache.containsKey(endpointModelCacheKey))
        var includeStreamOptions = isOpenRouter || (config.isBuiltInProvider() && provider in setOf(
            ProviderType.OPENAI, ProviderType.OPENROUTER, ProviderType.GROQ,
            ProviderType.XAI_GROK, ProviderType.VENICE
        ))
        var includeTools = tools.isNotEmpty()
        var includeReasoning = config.enableThinking && config.reasoningEffort() != com.forgemind.app.data.model.ReasoningEffort.OFF
        var useMaxCompletionTokens = LlmHttpFactory.prefersMaxCompletionTokens(config, provider)
        var includeTemperature = !(LlmHttpFactory.isOpenAiReasoningModel(config.modelId) && !isOpenRouter) &&
            !LlmHttpFactory.isDeepSeekReasoningModel(config.modelId)
        var triedSwapMaxTokensParam = false
        var triedDropTemperature = false
        var triedDropReasoning = false
        var relaxProviderRouting = false
        var triedImageWithoutExtras = false
        var savedToolsBeforeImageFallback = includeTools
        var savedReasoningBeforeImageFallback = includeReasoning
        var stripImages = false
        var fallbackToResponses = false
        var lastError: LlmStreamEvent.Error? = null
        var recoveredOutput: Int? = null
        var contextRecoveryAttempts = 0

        keyLoop@ for ((keyIdx, apiKey) in keyPool.withIndex()) {
            if (keyIdx > 0 && !config.autoRotateKeys) break
            if (keyIdx > 0) {
                emitTracked(LlmStreamEvent.StatusNote("Ротация API-ключа (${keyIdx + 1}/${keyPool.size})..."))
            }

            var attempts = 0
            while (attempts < 3) {
                attempts++
                var emittedContent = false
                var retryAfterMillis:Long?=null
                var shouldRotateKey = false
                var shouldRetrySameKey = false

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
                    provider = provider,
                    messages = effectiveMessages,
                    tools = if (includeTools) tools else emptyList(),
                    includeStreamOptions = includeStreamOptions,
                    includeReasoning = includeReasoning,
                    stripImages = stripImages,
                    useMaxCompletionTokensOverride = useMaxCompletionTokens,
                    includeTemperature = includeTemperature,
                    promptCacheKey = if (includePromptCacheKey) sessionPromptCacheKey else null
                )

                var bodyJson = ContextBudgetRecovery.capped(uncappedBody, recoveredOutput, false)
                if (relaxProviderRouting) {
                    bodyJson = ContextBudgetRecovery.relaxRestrictiveProviderRouting(bodyJson) ?: bodyJson
                }

                val call = try {
                    val rawEndpoint = LlmHttpFactory.resolveEndpointUrl(config, provider.defaultBaseUrl) { normalized ->
                        normalizeChatEndpoint(normalized)
                    }
                    val reqBuilder = Request.Builder()
                        .url(rawEndpoint)
                        .header("Accept", "text/event-stream")
                        .header("Content-Type", "application/json")
                        .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))

                    val finalEndpoint = LlmHttpFactory.applyProviderAuth(
                        reqBuilder = reqBuilder,
                        endpointUrl = rawEndpoint,
                        config = config,
                        apiKey = apiKey,
                        defaultMode = ProviderAuthMode.BEARER
                    )
                    reqBuilder.url(finalEndpoint)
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
                    call.execute().use { response ->
                        retryAfterMillis=TransportRecoveryPolicy.retryAfterMillis(response.header("Retry-After"))
                        if (!response.isSuccessful) {
                            val errText = response.body?.string().orEmpty().take(1500)
                            val code = response.code
                            if (code in listOf(400, 413, 422) && contextRecoveryAttempts < 2) {
                                val requested = listOf("max_tokens", "max_completion_tokens", "max_output_tokens")
                                    .firstNotNullOfOrNull { bodyJson[it]?.jsonPrimitive?.intOrNull } ?: config.maxTokens
                                val limit = ContextBudgetRecovery.outputLimit(errText, requested)
                                if (limit != null) {
                                    contextRecoveryAttempts++
                                    recoveredOutput = limit
                                    emitTracked(LlmStreamEvent.StatusNote("Сервер сообщил предел контекста; лимит ответа уменьшен до $limit токенов."))
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    shouldRetrySameKey = true
                                    return@use
                                }
                            }
                            // Multi-stage image-input recovery: first relax routing/tools so official vision endpoints can handle the image;
                            // only strip image_url to text metadata if the model truly has zero vision endpoints.
                            if (hasImagesInRequest && ContextBudgetRecovery.isImageInputUnsupportedError(code, errText)) {
                                if (!relaxProviderRouting && ContextBudgetRecovery.relaxRestrictiveProviderRouting(bodyJson) != null) {
                                    relaxProviderRouting = true
                                    emitTracked(LlmStreamEvent.StatusNote("Снимаю ограничения маршрутизации, чтобы использовать официальные vision-эндпоинты..."))
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    shouldRetrySameKey = true
                                    return@use
                                }
                                if (!triedImageWithoutExtras && (includeTools || (includeReasoning && bodyJson.containsKey("reasoning")))) {
                                    savedToolsBeforeImageFallback = includeTools
                                    savedReasoningBeforeImageFallback = includeReasoning
                                    triedImageWithoutExtras = true
                                    includeTools = false
                                    includeReasoning = false
                                    relaxProviderRouting = true
                                    emitTracked(LlmStreamEvent.StatusNote("Пробую официальный vision-эндпоинт модели без фильтра нативных инструментов..."))
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    shouldRetrySameKey = true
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
                                    shouldRetrySameKey = true
                                    return@use
                                }
                            }
                            // Graceful fallback if endpoint rejects prompt_cache_key
                            if (code in listOf(400, 422) && includePromptCacheKey && errText.contains("prompt_cache_key", ignoreCase = true)) {
                                includePromptCacheKey = false
                                if (endpointModelCacheKey != null) {
                                    if (promptCacheKeyUnsupportedCache.size > 256) promptCacheKeyUnsupportedCache.clear()
                                    promptCacheKeyUnsupportedCache[endpointModelCacheKey] = true
                                }
                                attempts = (attempts - 1).coerceAtLeast(0)
                                shouldRetrySameKey = true
                                return@use
                            }
                            // Graceful fallback if endpoint rejects stream_options
                            if (code == 400 && includeStreamOptions && errText.contains("stream_options", ignoreCase = true)) {
                                includeStreamOptions = false
                                attempts = (attempts - 1).coerceAtLeast(0)
                                shouldRetrySameKey = true
                                return@use
                            }
                            // Self-healing fallback: OpenAI / Azure / modern proxies rejecting max_tokens in favor of max_completion_tokens (or vice-versa)
                            if (code in listOf(400, 422) && !triedSwapMaxTokensParam) {
                                val lowerErr = errText.lowercase()
                                val wantsCompletionTokens = !useMaxCompletionTokens &&
                                    lowerErr.contains("max_tokens") &&
                                    (lowerErr.contains("max_completion_tokens") || lowerErr.contains("unsupported parameter"))
                                val rejectsCompletionTokens = useMaxCompletionTokens &&
                                    lowerErr.contains("max_completion_tokens") &&
                                    (lowerErr.contains("unsupported") || lowerErr.contains("unrecognized") || lowerErr.contains("unknown") || lowerErr.contains("extra_forbidden"))
                                if (wantsCompletionTokens || rejectsCompletionTokens) {
                                    triedSwapMaxTokensParam = true
                                    useMaxCompletionTokens = wantsCompletionTokens
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    shouldRetrySameKey = true
                                    return@use
                                }
                            }
                            // Self-healing fallback: reasoning models rejecting custom temperature (e.g. o1/o3/o4/gpt-5/kimi/deepseek)
                            if (code in listOf(400, 422) && includeTemperature && !triedDropTemperature) {
                                val lowerErr = errText.lowercase()
                                if (lowerErr.contains("temperature") &&
                                    (lowerErr.contains("unsupported") || lowerErr.contains("not support") ||
                                        lowerErr.contains("default (1)") || lowerErr.contains("only the default") ||
                                        lowerErr.contains("invalid") || lowerErr.contains("not allowed"))
                                ) {
                                    triedDropTemperature = true
                                    includeTemperature = false
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    shouldRetrySameKey = true
                                    return@use
                                }
                            }
                            // Self-healing fallback: models rejecting reasoning_effort / reasoning parameter (e.g. gpt-5-chat-latest, grok-4)
                            if (code in listOf(400, 422) && includeReasoning && !triedDropReasoning) {
                                val lowerErr = errText.lowercase()
                                if ((lowerErr.contains("reasoning_effort") || lowerErr.contains("'reasoning'") || lowerErr.contains("\"reasoning\"")) &&
                                    (lowerErr.contains("unsupported") || lowerErr.contains("unrecognized") ||
                                        lowerErr.contains("not support") || lowerErr.contains("unknown") || lowerErr.contains("invalid"))
                                ) {
                                    triedDropReasoning = true
                                    includeReasoning = false
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    shouldRetrySameKey = true
                                    return@use
                                }
                            }
                            // Responses-only OpenAI models (e.g. gpt-5-pro, o3-pro, codex) transparently delegate to /v1/responses
                            if (code in listOf(400, 404) && !config.rawEndpointUrl && !config.baseUrl.trim().endsWith("#")) {
                                val lowerErr = errText.lowercase()
                                if (lowerErr.contains("v1/responses") || lowerErr.contains("responses api") ||
                                    (lowerErr.contains("not a chat model") && LlmHttpFactory.isDirectOpenAiEndpoint(config, provider))
                                ) {
                                    if (endpointModelCacheKey != null) {
                                        if (responsesOnlyCache.size > 256) responsesOnlyCache.clear()
                                        responsesOnlyCache[endpointModelCacheKey] = true
                                    }
                                    fallbackToResponses = true
                                    return@use
                                }
                            }
                            // Graceful fallback if model / local server template does not support native tools
                            if (includeTools && config.toolCallingMode != com.forgemind.app.data.model.ToolCallingMode.NATIVE && LlmHttpFactory.isToolUnsupportedHttpError(code, errText)) {
                                includeTools = false
                                attempts = (attempts - 1).coerceAtLeast(0)
                                shouldRetrySameKey = true
                                return@use
                            }
                            if (LlmHttpFactory.isKeyRotationHttpCode(code) && keyIdx + 1 < keyPool.size && config.autoRotateKeys) {
                                lastError = LlmStreamEvent.Error("HTTP $code: $errText", code, retryable = true,retryAfterMillis=retryAfterMillis)
                                shouldRotateKey = true
                                return@use
                            }
                            if (LlmHttpFactory.isTransientHttpCode(code) && TransportRecoveryPolicy.clientMayRetry(attempts,retryAfterMillis)) {
                                lastError = LlmStreamEvent.Error("Временная ошибка HTTP $code: $errText", code, retryable = true,retryAfterMillis=retryAfterMillis)
                                shouldRetrySameKey = true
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

                        val source = response.body?.source()
                        if (source == null) {
                            lastError = LlmStreamEvent.Error("Пустой поток ответа", retryable = true)
                            shouldRetrySameKey = TransportRecoveryPolicy.clientMayRetry(attempts,retryAfterMillis)
                            return@use
                        }

                        val toolBuffers = linkedMapOf<Int, MutableToolCallBuffer>()
                        val reportedIdxToBufferKey = mutableMapOf<Int, Int>()
                        val emittedImageSigs = HashSet<String>()
                        var finishReason = "stop"
                        var terminal=false
                        var stopReading=false
                        var eventDataLines = mutableListOf<String>()

                        suspend fun flushSseEvent() {
                            if (eventDataLines.isEmpty()) return
                            val payload = eventDataLines.joinToString("\n").trim()
                            eventDataLines.clear()
                            if (payload.isEmpty()) return
                            if (payload == "[DONE]") {terminal=true;stopReading=true;return}

                            val root = runCatching {
                                LlmHttpFactory.json.parseToJsonElement(payload).jsonObject
                            }.getOrNull() ?: return

                            // OpenRouter/Groq can send embedded {"error": ...} inside 200 stream
                            root["error"]?.let { errEl ->
                                val errObj = errEl as? JsonObject
                                val msg = runCatching { errObj?.get("message")?.jsonPrimitive?.content }.getOrNull()
                                    ?: errEl.toString()
                                val embeddedCode = TransportRecoveryPolicy.providerCode(
                                    runCatching {errObj?.get("code")?.jsonPrimitive?.intOrNull}.getOrNull(),
                                    errObj?.get("type")?.jsonPrimitive?.contentOrNull ?: errObj?.get("code")?.jsonPrimitive?.contentOrNull) ?: 200
                                throw StreamEmbeddedException(msg, embeddedCode, errEl.toString())
                            }

                            (root["usage"] as? JsonObject)?.let { u ->
                                val choices=root["choices"] as? JsonArray
                                val terminal=choices?.isEmpty()==true || choices?.any {
                                    ((it as? JsonObject)?.get("finish_reason") as? JsonPrimitive)?.contentOrNull!=null
                                }==true
                                ProviderUsageParser.openAi(u,config)?.let { emitTracked(it.copy(finalSnapshot=terminal)) }
                            }

                            val choices = root["choices"] as? JsonArray ?: return
                            for (choiceEl in choices) {
                                val choice = choiceEl as? JsonObject ?: continue
                                (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull?.let { fr ->
                                    if (fr.isNotBlank()) {finishReason = fr;terminal=true}
                                }
                                if(choice["message"] is JsonObject) terminal=true
                                val delta = (choice["delta"] as? JsonObject) ?: (choice["message"] as? JsonObject) ?: continue

                                val reasoning = (delta["reasoning_content"] as? JsonPrimitive)?.contentOrNull
                                    ?: (delta["reasoning"] as? JsonPrimitive)?.contentOrNull
                                    ?: (delta["thinking"] as? JsonPrimitive)?.contentOrNull
                                if (!reasoning.isNullOrEmpty()) {
                                    emittedContent = true
                                    emitTracked(LlmStreamEvent.ThinkingDelta(reasoning))
                                }

                                val (extractedText, extractedImages) = extractMediaFromChoiceObject(delta)
                                if (extractedText.isNotEmpty()) {
                                    emittedContent = true
                                    emitTracked(LlmStreamEvent.TextDelta(extractedText))
                                }
                                for ((imgData, imgMime) in extractedImages) {
                                    val sig = "${imgData.length}:${imgData.take(64)}:${imgData.takeLast(32)}"
                                    if (emittedImageSigs.add(sig)) {
                                        emittedContent = true
                                        emitTracked(LlmStreamEvent.ImageGenerated(dataOrUrl = imgData, mimeType = imgMime))
                                    }
                                }

                                val tcArray = delta["tool_calls"] as? JsonArray
                                if (tcArray != null) {
                                    emittedContent = true
                                    for (tcEl in tcArray) {
                                        val tcObj = tcEl as? JsonObject ?: continue
                                        val idx = (tcObj["index"] as? JsonPrimitive)?.intOrNull ?: 0
                                        val chunkId = (tcObj["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
                                        var targetKey = reportedIdxToBufferKey[idx] ?: idx
                                        var buf = toolBuffers.getOrPut(targetKey) { MutableToolCallBuffer() }
                                        if (chunkId != null) {
                                            if (buf.id.isNotEmpty() && buf.id != chunkId && buf.name.isNotEmpty()) {
                                                targetKey = (toolBuffers.keys.maxOrNull() ?: idx) + 1
                                                buf = toolBuffers.getOrPut(targetKey) { MutableToolCallBuffer() }
                                            }
                                            reportedIdxToBufferKey[idx] = targetKey
                                            buf.id = chunkId
                                        }
                                        val fn = tcObj["function"] as? JsonObject
                                        (fn?.get("name") as? JsonPrimitive)?.contentOrNull?.let { n ->
                                            if (n.isNotEmpty() && buf.name != n) buf.name += n
                                        }
                                        val fragment=(fn?.get("arguments") as? JsonPrimitive)?.contentOrNull.orEmpty()
                                        buf.args.append(fragment)
                                        emitTracked(LlmStreamEvent.ToolCallDraft("oa:$targetKey",buf.id,buf.name,fragment))
                                    }
                                }
                            }
                        }

                        val rawNonSseLines = mutableListOf<String>()
                        var rawNonSseChars = 0
                        var sawSseData = false
                        while (!stopReading && !source.exhausted()) {
                            val line = source.readUtf8Line() ?: break
                            if (line.isEmpty()) {
                                flushSseEvent()
                            } else if (line.startsWith("data:")) {
                                sawSseData = true
                                eventDataLines += line.removePrefix("data:").trimStart()
                            } else if (!sawSseData && !line.startsWith(":") &&
                                !line.startsWith("event:") && !line.startsWith("id:") && !line.startsWith("retry:") &&
                                rawNonSseChars < 65_536
                            ) {
                                rawNonSseLines += line
                                rawNonSseChars += line.length + 1
                            }
                        }
                        flushSseEvent()
                        if (!sawSseData && rawNonSseLines.isNotEmpty()) {
                            eventDataLines += rawNonSseLines.joinToString("\n")
                            flushSseEvent()
                        }

                        if(!terminal) throw IncompleteStreamException()
                        for ((idx, buf) in toolBuffers.toSortedMap()) {
                            if (buf.name.isNotBlank()) {
                                val finalId = buf.id.ifBlank { "call_${System.nanoTime()}_$idx" }
                                val argsText = buf.args.toString().ifBlank { "{}" }
                                emitTracked(
                                    LlmStreamEvent.ToolCallReady(
                                        ToolCallInfo(
                                            id = finalId,
                                            name = buf.name.trim(),
                                            argumentsJson = argsText
                                        ),draftKey="oa:$idx"
                                    )
                                )
                            }
                        }
                        emitTracked(LlmStreamEvent.Done(finishReason))
                        return@flow
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: StreamEmbeddedException) {
                    val msg = e.message ?: "Stream error"
                    val rawErr = e.rawPayload.ifBlank { msg }
                    if (!emittedContent && hasImagesInRequest && ContextBudgetRecovery.isImageInputUnsupportedError(e.code, rawErr)) {
                        if (!triedImageWithoutExtras && (includeTools || (includeReasoning && bodyJson.containsKey("reasoning")))) {
                            savedToolsBeforeImageFallback = includeTools
                            savedReasoningBeforeImageFallback = includeReasoning
                            triedImageWithoutExtras = true
                            includeTools = false
                            includeReasoning = false
                            relaxProviderRouting = true
                            emitTracked(LlmStreamEvent.StatusNote("Пробую официальный vision-эндпоинт модели без фильтра нативных инструментов..."))
                            attempts = (attempts - 1).coerceAtLeast(0)
                            shouldRetrySameKey = true
                        } else if (!stripImages) {
                            stripImages = true
                            if (triedImageWithoutExtras) {
                                includeTools = savedToolsBeforeImageFallback
                                includeReasoning = savedReasoningBeforeImageFallback
                            }
                            emitTracked(LlmStreamEvent.StatusNote("Эндпоинты модели ${config.modelId} не поддерживают ввод изображений; отправляю описание файла."))
                            attempts = (attempts - 1).coerceAtLeast(0)
                            shouldRetrySameKey = true
                        }
                    }
                    if (!shouldRetrySameKey) {
                        val embeddedCode = e.code.takeIf { it in 400..599 }
                        val transient = embeddedCode in setOf(408, 429, 500, 502, 503, 504, 520, 524, 529)
                        if (!emittedContent && transient && embeddedCode != 429 && TransportRecoveryPolicy.clientMayRetry(attempts,retryAfterMillis)) {
                            shouldRetrySameKey = true
                            lastError = LlmStreamEvent.Error(msg, embeddedCode, retryable = true,retryAfterMillis=retryAfterMillis)
                        } else if (!emittedContent && embeddedCode == 429) {
                            if (keyIdx + 1 < keyPool.size && config.autoRotateKeys) {
                                shouldRotateKey = true
                                lastError = LlmStreamEvent.Error(msg, embeddedCode, retryable = true,retryAfterMillis=retryAfterMillis)
                            } else if (TransportRecoveryPolicy.clientMayRetry(attempts,retryAfterMillis)) {
                                shouldRetrySameKey = true
                                lastError = LlmStreamEvent.Error(msg, embeddedCode, retryable = true,retryAfterMillis=retryAfterMillis)
                            } else {
                                emitTracked(LlmStreamEvent.Error(msg, embeddedCode, retryable = TransportRecoveryPolicy.transientHttp(embeddedCode),retryAfterMillis=retryAfterMillis))
                                return@flow
                            }
                        } else {
                            emitTracked(LlmStreamEvent.Error(msg, embeddedCode, retryable = transient,retryAfterMillis=retryAfterMillis))
                            return@flow
                        }
                    }
                } catch (e: Exception) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    lastError = TransportRecoveryPolicy.failure("Сетевая ошибка: ${e.message ?: e::class.simpleName}",e).copy(retryAfterMillis=retryAfterMillis)
                    if (!emittedContent && lastError?.retryable==true && e !is IncompleteStreamException && TransportRecoveryPolicy.clientMayRetry(attempts,retryAfterMillis)) {
                        shouldRetrySameKey = true
                    } else {
                        emitTracked(lastError!!)
                        return@flow
                    }
                } finally {
                    cancelHook.dispose()
                    usageMeter?.finish(call.isCanceled())
                }

                if (fallbackToResponses) {
                    emitTracked(LlmStreamEvent.StatusNote("Модель ${config.modelId} требует OpenAI Responses API (/v1/responses); переключаю протокол..."))
                    OpenAiResponsesClient(client).streamChat(config, messages, tools).collect { emit(it) }
                    return@flow
                }
                if (shouldRotateKey) {
                    if(lastError?.retryAfterMillis!=null) {
                        if(lastError!!.retryAfterMillis!!>TransportRecoveryPolicy.MAX_AUTO_WAIT_MS) {emitTracked(lastError!!);return@flow}
                        TransportRecoveryPolicy.clientWait(attempts,lastError)
                    }
                    continue@keyLoop
                }
                if (shouldRetrySameKey) {
                    TransportRecoveryPolicy.clientWait(attempts,lastError)
                    continue
                }
                break
            }
        }

        emitTracked(lastError ?: LlmStreamEvent.Error("Все API-ключи исчерпаны или недоступны.", retryable = false))
    }.flowOn(Dispatchers.IO)

    private class MutableToolCallBuffer(
        var id: String = "",
        var name: String = "",
        val args: StringBuilder = StringBuilder()
    )

    private class StreamEmbeddedException(
        message: String,
        val code: Int = 200,
        val rawPayload: String = ""
    ) : Exception(message)

    companion object {
        private val VERSIONED_SUFFIX_REGEX = Regex(""".*/v\d+$""", RegexOption.IGNORE_CASE)
        private val responsesOnlyCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        private val promptCacheKeyUnsupportedCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

        internal fun clearEndpointCachesForTest() {
            responsesOnlyCache.clear()
            promptCacheKeyUnsupportedCache.clear()
        }

        fun normalizeChatEndpoint(baseUrl: String): String {
            val clean = LlmHttpFactory.normalizeBaseUrl(baseUrl, "https://api.openai.com/v1")
            return when {
                clean.endsWith("/chat/completions") -> clean
                VERSIONED_SUFFIX_REGEX.matches(clean) || clean.endsWith("/openai", ignoreCase = true) -> "$clean/chat/completions"
                clean.contains("api.cloudflare.com") && !clean.endsWith("/v1") -> "$clean/v1/chat/completions"
                else -> "$clean/v1/chat/completions"
            }
        }

        /**
         * Extracts text and generated images from an OpenAI/OpenRouter `delta` or `message` object.
         * Supports both string `content`, multimodal `JsonArray` `content` (`text` + `image_url`/`image`),
         * and OpenRouter's `images` array (`[{"type":"image_url","image_url":{"url":"data:image/..."}}]`).
         */
        fun extractMediaFromChoiceObject(obj: JsonObject): Pair<String, List<Pair<String, String>>> {
            val textOut = StringBuilder()
            val imagesOut = mutableListOf<Pair<String, String>>()

            fun addImageCandidate(raw: String?, mimeHint: String = "image/png") {
                val cleaned = raw?.trim().orEmpty()
                if (cleaned.isEmpty()) return
                val mime = if (cleaned.startsWith("data:", ignoreCase = true)) {
                    cleaned.substring(5).substringBefore(';').trim().takeIf { it.startsWith("image/") } ?: mimeHint
                } else {
                    mimeHint
                }
                imagesOut += cleaned to mime
            }

            fun extractImageEntry(el: JsonElement) {
                when (el) {
                    is JsonPrimitive -> {
                        val s = el.contentOrNull
                        if (!s.isNullOrBlank() && (s.startsWith("data:image/") || s.startsWith("http://") || s.startsWith("https://"))) {
                            addImageCandidate(s)
                        }
                    }
                    is JsonObject -> {
                        val mimeHint = (el["mime_type"] as? JsonPrimitive)?.contentOrNull
                            ?: (el["media_type"] as? JsonPrimitive)?.contentOrNull
                            ?: "image/png"
                        when (val imgUrl = el["image_url"]) {
                            is JsonPrimitive -> addImageCandidate(imgUrl.contentOrNull, mimeHint)
                            is JsonObject -> addImageCandidate((imgUrl["url"] as? JsonPrimitive)?.contentOrNull, mimeHint)
                            else -> Unit
                        }
                        (el["url"] as? JsonPrimitive)?.contentOrNull?.let { addImageCandidate(it, mimeHint) }
                        (el["b64_json"] as? JsonPrimitive)?.contentOrNull?.let { b64 ->
                            addImageCandidate("data:$mimeHint;base64,$b64", mimeHint)
                        }
                        (el["data"] as? JsonPrimitive)?.contentOrNull?.let { data ->
                            val value = if (data.startsWith("data:") || data.startsWith("http")) data else "data:$mimeHint;base64,$data"
                            addImageCandidate(value, mimeHint)
                        }
                    }
                    else -> Unit
                }
            }

            when (val contentEl = obj["content"]) {
                is JsonPrimitive -> contentEl.contentOrNull?.let { textOut.append(it) }
                is JsonArray -> {
                    for (part in contentEl) {
                        val pObj = part as? JsonObject ?: continue
                        val partType = (pObj["type"] as? JsonPrimitive)?.contentOrNull.orEmpty().lowercase()
                        when (partType) {
                            "text", "output_text", "" -> {
                                (pObj["text"] as? JsonPrimitive)?.contentOrNull?.let { textOut.append(it) }
                            }
                            "image_url", "image", "output_image" -> extractImageEntry(pObj)
                        }
                    }
                }
                else -> Unit
            }

            val imagesArr = obj["images"] as? JsonArray
            if (imagesArr != null) {
                for (imgEl in imagesArr) {
                    extractImageEntry(imgEl)
                }
            }

            return textOut.toString() to imagesOut
        }

        fun buildRequestBody(
            config: ProviderConfig,
            provider: ProviderType,
            messages: List<LlmWireMessage>,
            tools: List<LlmToolSpec>,
            includeStreamOptions: Boolean,
            includeReasoning: Boolean = config.enableThinking,
            stripImages: Boolean = false,
            compactImages: Boolean = false,
            useMaxCompletionTokensOverride: Boolean? = null,
            includeTemperature: Boolean = true,
            promptCacheKey: String? = null
        ): JsonObject {
            val isOpenRouter = LlmHttpFactory.isOpenRouterConfig(config, provider)
            val isDirectOpenAi = LlmHttpFactory.isDirectOpenAiEndpoint(config, provider)
            val isMistral = LlmHttpFactory.isMistralEndpoint(config, provider)
            val isReasoningOpenAi = !isOpenRouter && LlmHttpFactory.isOpenAiReasoningModel(config.modelId)
            val useMaxCompletionTokens = useMaxCompletionTokensOverride ?: LlmHttpFactory.prefersMaxCompletionTokens(config, provider)
            val effort = config.reasoningEffort()
            val effectiveReasoning = includeReasoning && effort != com.forgemind.app.data.model.ReasoningEffort.OFF
            val sendTemp = includeTemperature && !isReasoningOpenAi && !LlmHttpFactory.isDeepSeekReasoningModel(config.modelId)
            val replayReasoningContent = !isDirectOpenAi && !isMistral && LlmHttpFactory.isDeepSeekReasoningModel(config.modelId)

            val core = buildJsonObject {
                put("model", JsonPrimitive(config.modelId.trim()))
                put("stream", JsonPrimitive(true))
                if (!promptCacheKey.isNullOrBlank()) {
                    put("prompt_cache_key", JsonPrimitive(promptCacheKey))
                }
                if (includeStreamOptions) {
                    put("stream_options", buildJsonObject { put("include_usage", JsonPrimitive(true)) })
                }

                if (sendTemp) {
                    put("temperature", JsonPrimitive(config.temperature))
                }
                val safeMaxOut = config.maxTokens
                if (safeMaxOut > 0) {
                    if (useMaxCompletionTokens) {
                        put("max_completion_tokens", JsonPrimitive(safeMaxOut))
                    } else {
                        put("max_tokens", JsonPrimitive(safeMaxOut))
                    }
                }
                if (isReasoningOpenAi) {
                    if (effectiveReasoning) {
                        put("reasoning_effort", JsonPrimitive(effort.id))
                    }
                } else if (isOpenRouter && effectiveReasoning) {
                    val lower = config.modelId.lowercase()
                    if (lower.contains("o1") || lower.contains("o3") || lower.contains("o4") ||
                        lower.contains("gpt-5") || lower.contains("r1") || lower.contains("thinking") ||
                        lower.contains("qwq") || lower.contains("qwen3") || lower.contains("gemini-2.5") ||
                        lower.contains("gemini-3") || lower.contains("claude-3.7") || lower.contains("sonnet-4") ||
                        lower.contains("opus-4")
                    ) {
                        put("reasoning", buildJsonObject {
                            put("effort", JsonPrimitive(effort.id))
                        })
                    }
                }

                put("messages", buildJsonArray {
                    for (msg in messages) {
                        if (msg.role == LlmRole.SYSTEM && msg.content.isBlank()) continue
                        add(
                            buildWireMessage(
                                msg = msg,
                                stripImages = stripImages,
                                compactImages = compactImages,
                                normalizeMistralIds = isMistral,
                                nonNullAssistantToolContent = isMistral || provider == ProviderType.CLOUDFLARE || provider == ProviderType.HUGGINGFACE,
                                replayReasoningContent = replayReasoningContent
                            )
                        )
                    }
                })

                if (tools.isNotEmpty()) {
                    put("tools", buildJsonArray {
                        for (t in tools) {
                            add(buildJsonObject {
                                put("type", JsonPrimitive("function"))
                                put("function", buildJsonObject {
                                    put("name", JsonPrimitive(t.name))
                                    put("description", JsonPrimitive(t.description))
                                    put("parameters", t.parametersSchema)
                                })
                            })
                        }
                    })
                    put("tool_choice", JsonPrimitive("auto"))
                }
            }
            return LlmHttpFactory.mergeExtraBody(core, config.extraBodyJson)
        }

        private fun buildWireMessage(
            msg: LlmWireMessage,
            stripImages: Boolean = false,
            compactImages: Boolean = false,
            normalizeMistralIds: Boolean = false,
            nonNullAssistantToolContent: Boolean = false,
            replayReasoningContent: Boolean = false
        ): JsonObject = buildJsonObject {
            val roleStr = when (msg.role) {
                LlmRole.SYSTEM -> "system"
                LlmRole.USER -> "user"
                LlmRole.ASSISTANT -> "assistant"
                LlmRole.TOOL -> "tool"
            }
            put("role", JsonPrimitive(roleStr))

            val extraFilesText = LlmHttpFactory.formatAttachmentsAsText(msg.attachments, includeImages = stripImages)
            val fullText = (msg.content + extraFilesText).trim()
            val images = if (stripImages) emptyList() else msg.attachments.filter { it.kind == AttachmentKind.IMAGE }

            if (msg.role == LlmRole.USER && images.isNotEmpty()) {
                val contentParts = buildJsonArray {
                    if (fullText.isNotEmpty()) {
                        add(buildJsonObject {
                            put("type", JsonPrimitive("text"))
                            put("text", JsonPrimitive(fullText))
                        })
                    }
                    for (img in images) {
                        val encoded = LlmHttpFactory.readImageAsBase64WithMime(img, compactForBudget = compactImages)
                        if (encoded != null) {
                            add(buildJsonObject {
                                put("type", JsonPrimitive("image_url"))
                                put("image_url", buildJsonObject {
                                    put("url", JsonPrimitive("data:${encoded.mimeType};base64,${encoded.base64}"))
                                })
                            })
                        }
                    }
                }
                if (contentParts.isNotEmpty()) {
                    put("content", contentParts)
                } else {
                    put("content", JsonPrimitive(fullText.ifEmpty { " " }))
                }
            } else {
                if (msg.role == LlmRole.ASSISTANT && msg.toolCalls.isNotEmpty()) {
                    if (fullText.isNotEmpty()) put("content", JsonPrimitive(fullText))
                    else if (nonNullAssistantToolContent) put("content", JsonPrimitive(""))
                    else put("content", kotlinx.serialization.json.JsonNull)
                } else {
                    put("content", JsonPrimitive(fullText))
                }
            }

            if (msg.role == LlmRole.ASSISTANT && replayReasoningContent && msg.toolCalls.isNotEmpty() && !msg.reasoningContent.isNullOrBlank()) {
                put("reasoning_content", JsonPrimitive(msg.reasoningContent))
            }

            if (msg.role == LlmRole.TOOL && !msg.toolCallId.isNullOrBlank()) {
                val mappedId = if (normalizeMistralIds) LlmHttpFactory.normalizeMistralToolCallId(msg.toolCallId) else msg.toolCallId
                put("tool_call_id", JsonPrimitive(mappedId))
                if (!msg.toolName.isNullOrBlank()) {
                    put("name", JsonPrimitive(msg.toolName))
                }
            }

            if (msg.role == LlmRole.ASSISTANT && msg.toolCalls.isNotEmpty()) {
                put("tool_calls", buildJsonArray {
                    for (tc in msg.toolCalls) {
                        val mappedId = if (normalizeMistralIds) LlmHttpFactory.normalizeMistralToolCallId(tc.id) else tc.id
                        add(buildJsonObject {
                            put("id", JsonPrimitive(mappedId))
                            put("type", JsonPrimitive("function"))
                            put("function", buildJsonObject {
                                put("name", JsonPrimitive(tc.name))
                                put("arguments", JsonPrimitive(tc.argumentsJson))
                            })
                        })
                    }
                })
            }
        }
    }
}
