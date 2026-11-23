package com.forgemind.app.llm

import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.LlmRole
import com.forgemind.app.data.model.ProviderAuthMode
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ProviderType
import com.forgemind.app.data.model.ToolCallInfo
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
    private val client: OkHttpClient = LlmHttpFactory.streamingClient,
    private val inFlightWaitCapMs: Long = 125_000L,
    private val inFlightProbeIntervalMs: Long = 15_000L,
    private val quickRetryBaseMs: Long = 1200L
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
            emit(LlmStreamEvent.Error("Не указан API-ключ для $providerTitle.", retryable = false))
            return@flow
        }

        val httpClient = LlmHttpFactory.clientForConfig(config, client)
        val keyPool = if (rawKeys.isEmpty()) listOf("") else rawKeys
        val isOpenRouter = LlmHttpFactory.isOpenRouterConfig(config, provider)
        var includeTools = tools.isNotEmpty()
        var includeReasoning = config.enableThinking
        var relaxProviderRouting = false
        var triedImageWithoutExtras = false
        var savedToolsBeforeImageFallback = includeTools
        var savedReasoningBeforeImageFallback = includeReasoning
        var stripImages = false
        var compactToolsForBudget = false
        var compactImagesForBudget = false
        var lastError: LlmStreamEvent.Error? = null
        var recoveredOutput: Int? = null
        var contextRecoveryAttempts = 0
        var creditRecoveryAttempts = 0
        var inFlightWaitedMs = 0L

        keyLoop@ for ((keyIdx, apiKey) in keyPool.withIndex()) {
            if (keyIdx > 0 && !config.autoRotateKeys) break
            if (keyIdx > 0) {
                creditRecoveryAttempts = 0
                inFlightWaitedMs = 0L
            }
            var attempts = 0
            while (attempts < 3) {
                attempts++
                var emittedAny = false
                var retrySameKey = false
                var rotateKey = false
                var retryDelayOverrideMs: Long? = null
                var pendingInFlightSleepMs: Long? = null
                var pendingInFlightCapMs = 0L

                val baseEndpoint = LlmHttpFactory.resolveEndpointUrl(
                    config = config,
                    defaultBaseUrl = provider.defaultBaseUrl,
                    buildStandardEndpoint = { normalized -> normalizeResponsesEndpoint(normalized) }
                )
                val baseWireMessages = if (!includeTools && tools.isNotEmpty()) {
                    LlmHttpFactory.downgradeWireMessagesForTextTools(
                        messages,
                        if (compactToolsForBudget) emptyList() else tools
                    )
                } else {
                    messages
                }
                val effectiveMessages = if (compactImagesForBudget && !stripImages) {
                    LlmHttpFactory.keepOnlyLatestImage(baseWireMessages)
                } else {
                    baseWireMessages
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
                    compactImages = compactImagesForBudget
                )

                var bodyJson = ContextBudgetRecovery.capped(uncappedBody, recoveredOutput, true)
                if (relaxProviderRouting) {
                    bodyJson = ContextBudgetRecovery.relaxRestrictiveProviderRouting(bodyJson) ?: bodyJson
                }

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

                val call = httpClient.newCall(reqBuilder.build())
                val cancelHook = cancelCallWithCoroutine(call)
                try {
                    call.execute().use { resp ->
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
                                    emit(LlmStreamEvent.StatusNote("Сервер сообщил предел контекста; лимит ответа уменьшен до $limit токенов."))
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    retrySameKey = true
                                    return@use
                                }
                            }
                            if (ContextBudgetRecovery.isCreditBudgetError(code, errText)) {
                                val isInFlight = ContextBudgetRecovery.isInFlightBudgetError(code, errText)
                                val isWeightError = ContextBudgetRecovery.isWeightExceedsBudgetError(code, errText)
                                val requested = listOf("max_tokens", "max_completion_tokens", "max_output_tokens")
                                    .firstNotNullOfOrNull { bodyJson[it]?.jsonPrimitive?.intOrNull }
                                    ?: config.maxTokens.coerceAtLeast(0)
                                val nextLimit = ContextBudgetRecovery.creditOutputLimit(errText, requested, creditRecoveryAttempts + 1)
                                val canShrinkOutput = nextLimit != null && (requested <= 0 || nextLimit < requested)
                                val canTrimTools = (isInFlight || isWeightError) && includeTools && tools.size > 6 && !compactToolsForBudget
                                val canCompactImages = (isInFlight || isWeightError) && hasImagesInRequest && !compactImagesForBudget
                                if (creditRecoveryAttempts < 6 && (canShrinkOutput || canTrimTools || canCompactImages)) {
                                    creditRecoveryAttempts++
                                    if (canShrinkOutput) {
                                        recoveredOutput = nextLimit
                                    }
                                    val targetOut = recoveredOutput ?: nextLimit ?: 256
                                    if (canCompactImages && (!canShrinkOutput || targetOut <= 1024)) {
                                        compactImagesForBudget = true
                                        if (canTrimTools) {
                                            compactToolsForBudget = true
                                            includeTools = false
                                        }
                                        emit(LlmStreamEvent.StatusNote("OpenRouter 402 (вес запроса): сжимаю изображение и снижаю лимит вывода до $targetOut..."))
                                    } else if (canTrimTools && targetOut <= 512) {
                                        compactToolsForBudget = true
                                        includeTools = false
                                        emit(LlmStreamEvent.StatusNote("OpenRouter 402 (бюджет): уменьшаю лимит вывода до $targetOut и облегчаю схемы инструментов..."))
                                    } else if (isInFlight) {
                                        emit(LlmStreamEvent.StatusNote("OpenRouter 402 (in-flight бюджет): уменьшаю лимит вывода до $targetOut токенов..."))
                                    } else {
                                        emit(LlmStreamEvent.StatusNote("Лимит резерва вывода (HTTP $code); уменьшаю max_output_tokens до $targetOut..."))
                                    }
                                    retryDelayOverrideMs = if (isWeightError && !isInFlight) {
                                        minOf(quickRetryBaseMs, 250L)
                                    } else {
                                        quickRetryBaseMs * creditRecoveryAttempts.coerceAtMost(3)
                                    }
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    retrySameKey = true
                                    return@use
                                }
                                if (isInFlight) {
                                    val retryAfterSec = ContextBudgetRecovery.parseRetryAfterSeconds(
                                        resp.header("Retry-After"),
                                        errText
                                    ) ?: 60
                                    val capMs = minOf(retryAfterSec * 1000L, inFlightWaitCapMs)
                                    val remainingBudgetMs = capMs - inFlightWaitedMs
                                    if (remainingBudgetMs > 0L) {
                                        if (recoveredOutput == null || recoveredOutput!! > 512) {
                                            recoveredOutput = 512
                                        }
                                        pendingInFlightSleepMs = minOf(inFlightProbeIntervalMs, remainingBudgetMs)
                                        pendingInFlightCapMs = capMs
                                        attempts = (attempts - 1).coerceAtLeast(0)
                                        retrySameKey = true
                                        return@use
                                    }
                                }
                            }
                            if (hasImagesInRequest && ContextBudgetRecovery.isImageInputUnsupportedError(code, errText)) {
                                if (!relaxProviderRouting && ContextBudgetRecovery.relaxRestrictiveProviderRouting(bodyJson) != null) {
                                    relaxProviderRouting = true
                                    emit(LlmStreamEvent.StatusNote("Снимаю ограничения маршрутизации для официальных vision-эндпоинтов..."))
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
                                    emit(LlmStreamEvent.StatusNote("Пробую официальный vision-эндпоинт модели без фильтра нативных инструментов..."))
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
                                    emit(LlmStreamEvent.StatusNote("Эндпоинты модели ${config.modelId} не поддерживают ввод изображений; отправляю описание файла."))
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    retrySameKey = true
                                    return@use
                                }
                            }
                            if (code in listOf(400, 422) && includeReasoning &&
                                errText.contains("reasoning", ignoreCase = true)
                            ) {
                                includeReasoning = false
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
                                lastError = LlmStreamEvent.Error("HTTP $code: $errText", code, retryable = true)
                                rotateKey = true
                                return@use
                            }
                            if (LlmHttpFactory.isTransientHttpCode(code) && attempts < 3) {
                                lastError = LlmStreamEvent.Error("HTTP $code: $errText", code, retryable = true)
                                retrySameKey = true
                                return@use
                            }
                            val finalErrMessage = if (code == 402 && isOpenRouter) {
                                val diagParts = buildList {
                                    recoveredOutput?.let { add("пробовали max_output_tokens=$it") }
                                    if (inFlightWaitedMs > 0L) add("ждали ${inFlightWaitedMs / 1000L}с")
                                    LlmHttpFactory.fetchOpenRouterAccountSummary(httpClient, config, apiKey)?.let { add(it) }
                                }
                                val diagSuffix = if (diagParts.isNotEmpty()) " [${diagParts.joinToString("; ")}]" else ""
                                "$providerTitle HTTP $code$diagSuffix: $errText"
                            } else {
                                "$providerTitle HTTP $code: $errText"
                            }
                            emit(LlmStreamEvent.Error(finalErrMessage, code, retryable = false))
                            return@flow
                        }

                        val source = resp.body?.source()
                        if (source == null) {
                            lastError = LlmStreamEvent.Error("Пустой поток ответа от $providerTitle", retryable = true)
                            retrySameKey = attempts < 3
                            return@use
                        }

                        data class FnBuf(var callId: String = "", var name: String = "", val args: StringBuilder = StringBuilder())
                        val fnByItemId = linkedMapOf<String, FnBuf>()
                        val emittedCallIds = HashSet<String>()
                        var finishReason = "stop"
                        val dataLines = mutableListOf<String>()

                        suspend fun processSse() {
                            if (dataLines.isEmpty()) return
                            val raw = dataLines.joinToString("\n").trim()
                            dataLines.clear()
                            if (raw.isEmpty() || raw == "[DONE]") return

                            val root = runCatching { LlmHttpFactory.json.parseToJsonElement(raw).jsonObject }
                                .getOrNull() ?: return

                            val type = (root["type"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                            when (type) {
                                "response.output_text.delta" -> {
                                    val delta = (root["delta"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                                    if (delta.isNotEmpty()) {
                                        emittedAny = true
                                        emit(LlmStreamEvent.TextDelta(delta))
                                    }
                                }
                                "response.reasoning_summary_text.delta",
                                "response.reasoning_text.delta" -> {
                                    val delta = (root["delta"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                                    if (delta.isNotEmpty()) {
                                        emittedAny = true
                                        emit(LlmStreamEvent.ThinkingDelta(delta))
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
                                    }
                                }
                                "response.function_call_arguments.delta" -> {
                                    val itemId = (root["item_id"] as? JsonPrimitive)?.contentOrNull ?: "item_0"
                                    val delta = (root["delta"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                                    val buf = fnByItemId.getOrPut(itemId) { FnBuf(callId = itemId) }
                                    buf.args.append(delta)
                                }
                                "response.output_item.done" -> {
                                    val item = root["item"] as? JsonObject ?: return
                                    val itemType = (item["type"] as? JsonPrimitive)?.contentOrNull
                                    if (itemType == "image_generation_call") {
                                        val b64 = (item["result"] as? JsonPrimitive)?.contentOrNull
                                        if (!b64.isNullOrBlank()) {
                                            emittedAny = true
                                            val dataUrl = if (b64.startsWith("data:") || b64.startsWith("http")) b64 else "data:image/png;base64,$b64"
                                            emit(LlmStreamEvent.ImageGenerated(dataUrl, "image/png"))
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
                                            emit(
                                                LlmStreamEvent.ToolCallReady(
                                                    ToolCallInfo(
                                                        id = callId,
                                                        name = fnName,
                                                        argumentsJson = argsStr.ifBlank { "{}" }
                                                    )
                                                )
                                            )
                                        }
                                    }
                                }
                                "response.completed" -> {
                                    val respObj = root["response"] as? JsonObject
                                    val usage = respObj?.get("usage") as? JsonObject
                                    val inTok = (usage?.get("input_tokens") as? JsonPrimitive)?.intOrNull ?: 0
                                    val outTok = (usage?.get("output_tokens") as? JsonPrimitive)?.intOrNull ?: 0
                                    if (inTok > 0 || outTok > 0) {
                                        emit(LlmStreamEvent.Usage(inTok, outTok))
                                    }
                                }
                                "error", "response.failed" -> {
                                    val errObj = (root["error"] as? JsonObject)
                                        ?: (root["response"] as? JsonObject)?.get("error") as? JsonObject
                                    val msg = (errObj?.get("message") as? JsonPrimitive)?.contentOrNull
                                        ?: root.toString()
                                    throw IllegalStateException(msg)
                                }
                                else -> {
                                    // Non-streaming JSON fallback if proxy returned a single `response` object
                                    if (!emittedAny && root.containsKey("output")) {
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
                                                            emit(LlmStreamEvent.TextDelta(txt))
                                                        }
                                                    }
                                                }
                                                "image_generation_call" -> {
                                                    val b64 = (item["result"] as? JsonPrimitive)?.contentOrNull
                                                    if (!b64.isNullOrBlank()) {
                                                        emittedAny = true
                                                        val dataUrl = if (b64.startsWith("data:") || b64.startsWith("http")) b64 else "data:image/png;base64,$b64"
                                                        emit(LlmStreamEvent.ImageGenerated(dataUrl, "image/png"))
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
                                                        emit(LlmStreamEvent.ToolCallReady(ToolCallInfo(callId, fnName, args)))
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
                        while (!source.exhausted()) {
                            val line = source.readUtf8Line() ?: break
                            if (line.isEmpty()) {
                                processSse()
                            } else if (line.startsWith("data:")) {
                                sawSse = true
                                dataLines += line.removePrefix("data:").trimStart()
                            } else if (!sawSse && !line.startsWith("event:") && !line.startsWith(":")) {
                                rawLines += line
                            }
                        }
                        processSse()
                        if (!sawSse && rawLines.isNotEmpty()) {
                            dataLines += rawLines.joinToString("\n")
                            processSse()
                        }

                        for ((_, buf) in fnByItemId) {
                            if (buf.name.isNotBlank() && emittedCallIds.add(buf.callId.ifBlank { "call_${System.nanoTime()}" })) {
                                finishReason = "tool_calls"
                                emit(
                                    LlmStreamEvent.ToolCallReady(
                                        ToolCallInfo(
                                            id = buf.callId.ifBlank { "call_${System.nanoTime()}" },
                                            name = buf.name,
                                            argumentsJson = buf.args.toString().ifBlank { "{}" }
                                        )
                                    )
                                )
                            }
                        }

                        emit(LlmStreamEvent.Done(finishReason))
                        return@flow
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    lastError = LlmStreamEvent.Error("Ошибка $providerTitle: ${e.message ?: e::class.simpleName}", retryable = true)
                    if (!emittedAny && attempts < 3) retrySameKey = true
                    else {
                        emit(lastError!!)
                        return@flow
                    }
                } finally {
                    cancelHook.dispose()
                }

                if (rotateKey) continue@keyLoop
                if (pendingInFlightSleepMs != null) {
                    var left = pendingInFlightSleepMs!!
                    val step = if (left >= 3000L) 3000L else left
                    while (left > 0L) {
                        val totalLeftSec = ((pendingInFlightCapMs - inFlightWaitedMs).coerceAtLeast(0L) + 999L) / 1000L
                        val nextProbeSec = ((left + 999L) / 1000L).coerceAtLeast(1L)
                        emit(
                            LlmStreamEvent.StatusNote(
                                "OpenRouter 402 (очередь in-flight): повтор через ${nextProbeSec}с (макс. ожидание ${totalLeftSec}с, можно нажать Стоп)..."
                            )
                        )
                        val chunk = minOf(step, left)
                        delay(chunk)
                        left -= chunk
                        inFlightWaitedMs += chunk
                    }
                    continue
                }
                if (retrySameKey) {
                    delay(retryDelayOverrideMs ?: (700L * attempts.coerceAtLeast(1)))
                    continue
                }
                break
            }
        }

        emit(lastError ?: LlmStreamEvent.Error("Все ключи или попытки $providerTitle исчерпаны.", retryable = false))
    }.flowOn(Dispatchers.IO)

    companion object {
        fun normalizeResponsesEndpoint(normalizedBase: String): String = when {
            normalizedBase.endsWith("/responses") -> normalizedBase
            normalizedBase.endsWith("/v1") || normalizedBase.endsWith("/api/v1") -> "$normalizedBase/responses"
            else -> "$normalizedBase/v1/responses"
        }

        fun buildRequestBody(
            config: ProviderConfig,
            messages: List<LlmWireMessage>,
            tools: List<LlmToolSpec>,
            includeReasoning: Boolean,
            stripImages: Boolean = false,
            compactImages: Boolean = false
        ): JsonObject {
            val sysText = messages.filter { it.role == LlmRole.SYSTEM && it.content.isNotBlank() }
                .joinToString("\n\n") { it.content }

            val core = buildJsonObject {
                put("model", JsonPrimitive(config.modelId.trim()))
                put("stream", JsonPrimitive(true))
                if (config.maxTokens > 0) {
                    put("max_output_tokens", JsonPrimitive(config.maxTokens))
                }
                if (sysText.isNotBlank()) {
                    put("instructions", JsonPrimitive(sysText))
                }
                if (includeReasoning) {
                    put("reasoning", buildJsonObject {
                        put("effort", JsonPrimitive(config.reasoningEffort().id))
                    })
                } else {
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
                                add(buildJsonObject {
                                    put("type", JsonPrimitive("message"))
                                    put("role", JsonPrimitive("user"))
                                    put("content", buildJsonArray {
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
                                    })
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
