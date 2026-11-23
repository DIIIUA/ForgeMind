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
            emit(LlmStreamEvent.Error("Не указан API-ключ для $providerTitle. Откройте Настройки -> Провайдеры.", retryable = false))
            return@flow
        }

        val httpClient = LlmHttpFactory.clientForConfig(config, client)
        val keyPool = if (rawKeys.isEmpty()) listOf("") else rawKeys
        val isOpenRouter = LlmHttpFactory.isOpenRouterConfig(config, provider)
        var includeStreamOptions = isOpenRouter || (config.isBuiltInProvider() && provider in setOf(
            ProviderType.OPENAI, ProviderType.OPENROUTER, ProviderType.GROQ,
            ProviderType.XAI_GROK, ProviderType.VENICE
        ))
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
                emit(LlmStreamEvent.StatusNote("Ротация API-ключа (${keyIdx + 1}/${keyPool.size})..."))
                creditRecoveryAttempts = 0
                inFlightWaitedMs = 0L
            }

            var attempts = 0
            while (attempts < 3) {
                attempts++
                var emittedContent = false
                var shouldRotateKey = false
                var shouldRetrySameKey = false
                var retryDelayOverrideMs: Long? = null
                var pendingInFlightSleepMs: Long? = null
                var pendingInFlightCapMs = 0L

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
                    provider = provider,
                    messages = effectiveMessages,
                    tools = if (includeTools) tools else emptyList(),
                    includeStreamOptions = includeStreamOptions,
                    includeReasoning = includeReasoning,
                    stripImages = stripImages,
                    compactImages = compactImagesForBudget
                )

                var bodyJson = ContextBudgetRecovery.capped(uncappedBody, recoveredOutput, false)
                if (relaxProviderRouting) {
                    bodyJson = ContextBudgetRecovery.relaxRestrictiveProviderRouting(bodyJson) ?: bodyJson
                }

                val rawEndpoint = LlmHttpFactory.resolveEndpointUrl(config, provider.defaultBaseUrl) {
                    normalizeChatEndpoint(config.baseUrl.ifBlank { provider.defaultBaseUrl })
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

                val call = httpClient.newCall(reqBuilder.build())
                val cancelHook = cancelCallWithCoroutine(call)
                try {
                    call.execute().use { response ->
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
                                    emit(LlmStreamEvent.StatusNote("Сервер сообщил предел контекста; лимит ответа уменьшен до $limit токенов."))
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    shouldRetrySameKey = true
                                    return@use
                                }
                            }
                            // Graceful recovery on HTTP 402 (OpenRouter in_flight_budget_exhausted / weight_exceeds_budget / "can only afford N tokens")
                            if (ContextBudgetRecovery.isCreditBudgetError(code, errText)) {
                                val isInFlight = ContextBudgetRecovery.isInFlightBudgetError(code, errText)
                                val isWeightError = ContextBudgetRecovery.isWeightExceedsBudgetError(code, errText)
                                val requested = listOf("max_tokens", "max_completion_tokens", "max_output_tokens")
                                    .firstNotNullOfOrNull { bodyJson[it]?.jsonPrimitive?.intOrNull }
                                    ?: config.maxTokens.coerceAtLeast(0)
                                val nextLimit = ContextBudgetRecovery.creditOutputLimit(
                                    error = errText,
                                    requested = requested,
                                    attempt = creditRecoveryAttempts + 1
                                )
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
                                        emit(LlmStreamEvent.StatusNote("Лимит резерва вывода (HTTP $code); уменьшаю max_tokens до $targetOut..."))
                                    }
                                    retryDelayOverrideMs = if (isWeightError && !isInFlight) {
                                        minOf(quickRetryBaseMs, 250L)
                                    } else {
                                        quickRetryBaseMs * creditRecoveryAttempts.coerceAtMost(3)
                                    }
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    shouldRetrySameKey = true
                                    return@use
                                }
                                if (isInFlight) {
                                    val retryAfterSec = ContextBudgetRecovery.parseRetryAfterSeconds(
                                        response.header("Retry-After"),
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
                                        shouldRetrySameKey = true
                                        return@use
                                    }
                                }
                            }
                            // Multi-stage image-input recovery: first relax routing/tools so official vision endpoints can handle the image;
                            // only strip image_url to text metadata if the model truly has zero vision endpoints.
                            if (hasImagesInRequest && ContextBudgetRecovery.isImageInputUnsupportedError(code, errText)) {
                                if (!relaxProviderRouting && ContextBudgetRecovery.relaxRestrictiveProviderRouting(bodyJson) != null) {
                                    relaxProviderRouting = true
                                    emit(LlmStreamEvent.StatusNote("Снимаю ограничения маршрутизации, чтобы использовать официальные vision-эндпоинты..."))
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
                                    emit(LlmStreamEvent.StatusNote("Пробую официальный vision-эндпоинт модели без фильтра нативных инструментов..."))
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
                                    emit(LlmStreamEvent.StatusNote("Эндпоинты модели ${config.modelId} не поддерживают ввод изображений; отправляю описание файла."))
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    shouldRetrySameKey = true
                                    return@use
                                }
                            }
                            // Graceful fallback if endpoint rejects stream_options
                            if (code == 400 && includeStreamOptions && errText.contains("stream_options", ignoreCase = true)) {
                                includeStreamOptions = false
                                attempts = (attempts - 1).coerceAtLeast(0)
                                shouldRetrySameKey = true
                                return@use
                            }
                            // Graceful fallback if model / local server template does not support native tools
                            if (includeTools && config.toolCallingMode != com.forgemind.app.data.model.ToolCallingMode.NATIVE && LlmHttpFactory.isToolUnsupportedHttpError(code, errText)) {
                                includeTools = false
                                attempts = (attempts - 1).coerceAtLeast(0)
                                shouldRetrySameKey = true
                                return@use
                            }
                            if (LlmHttpFactory.isKeyRotationHttpCode(code) && keyIdx + 1 < keyPool.size && config.autoRotateKeys) {
                                lastError = LlmStreamEvent.Error("HTTP $code: $errText", code, retryable = true)
                                shouldRotateKey = true
                                return@use
                            }
                            if (LlmHttpFactory.isTransientHttpCode(code) && attempts < 3) {
                                lastError = LlmStreamEvent.Error("Временная ошибка HTTP $code: $errText", code, retryable = true)
                                shouldRetrySameKey = true
                                return@use
                            }
                            val finalErrMessage = if (code == 402 && isOpenRouter) {
                                val diagParts = buildList {
                                    recoveredOutput?.let { add("пробовали max_tokens=$it") }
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

                        val source = response.body?.source()
                        if (source == null) {
                            lastError = LlmStreamEvent.Error("Пустой поток ответа", retryable = true)
                            shouldRetrySameKey = attempts < 3
                            return@use
                        }

                        val toolBuffers = linkedMapOf<Int, MutableToolCallBuffer>()
                        val reportedIdxToBufferKey = mutableMapOf<Int, Int>()
                        val emittedImageSigs = HashSet<String>()
                        var finishReason = "stop"
                        var eventDataLines = mutableListOf<String>()

                        suspend fun flushSseEvent() {
                            if (eventDataLines.isEmpty()) return
                            val payload = eventDataLines.joinToString("\n").trim()
                            eventDataLines.clear()
                            if (payload.isEmpty()) return
                            if (payload == "[DONE]") return

                            val root = runCatching {
                                LlmHttpFactory.json.parseToJsonElement(payload).jsonObject
                            }.getOrNull() ?: return

                            // OpenRouter/Groq can send embedded {"error": ...} inside 200 stream
                            root["error"]?.let { errEl ->
                                val errObj = errEl as? JsonObject
                                val msg = runCatching { errObj?.get("message")?.jsonPrimitive?.content }.getOrNull()
                                    ?: errEl.toString()
                                val embeddedCode = runCatching { errObj?.get("code")?.jsonPrimitive?.intOrNull }.getOrNull() ?: 200
                                throw StreamEmbeddedException(msg, embeddedCode, errEl.toString())
                            }

                            root["usage"]?.let { uEl ->
                                runCatching {
                                    val u = uEl.jsonObject
                                    val p = u["prompt_tokens"]?.jsonPrimitive?.intOrNull ?: 0
                                    val c = u["completion_tokens"]?.jsonPrimitive?.intOrNull ?: 0
                                    if (p > 0 || c > 0) {
                                        emit(LlmStreamEvent.Usage(p, c))
                                    }
                                }
                            }

                            val choices = root["choices"] as? JsonArray ?: return
                            for (choiceEl in choices) {
                                val choice = choiceEl as? JsonObject ?: continue
                                (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull?.let { fr ->
                                    if (fr.isNotBlank()) finishReason = fr
                                }
                                val delta = (choice["delta"] as? JsonObject) ?: (choice["message"] as? JsonObject) ?: continue

                                val reasoning = (delta["reasoning_content"] as? JsonPrimitive)?.contentOrNull
                                    ?: (delta["reasoning"] as? JsonPrimitive)?.contentOrNull
                                    ?: (delta["thinking"] as? JsonPrimitive)?.contentOrNull
                                if (!reasoning.isNullOrEmpty()) {
                                    emittedContent = true
                                    emit(LlmStreamEvent.ThinkingDelta(reasoning))
                                }

                                val (extractedText, extractedImages) = extractMediaFromChoiceObject(delta)
                                if (extractedText.isNotEmpty()) {
                                    emittedContent = true
                                    emit(LlmStreamEvent.TextDelta(extractedText))
                                }
                                for ((imgData, imgMime) in extractedImages) {
                                    val sig = "${imgData.length}:${imgData.take(64)}:${imgData.takeLast(32)}"
                                    if (emittedImageSigs.add(sig)) {
                                        emittedContent = true
                                        emit(LlmStreamEvent.ImageGenerated(dataOrUrl = imgData, mimeType = imgMime))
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
                                        (fn?.get("arguments") as? JsonPrimitive)?.contentOrNull?.let { buf.args.append(it) }
                                    }
                                }
                            }
                        }

                        val rawNonSseLines = mutableListOf<String>()
                        var sawSseData = false
                        while (!source.exhausted()) {
                            val line = source.readUtf8Line() ?: break
                            if (line.isEmpty()) {
                                flushSseEvent()
                            } else if (line.startsWith("data:")) {
                                sawSseData = true
                                eventDataLines += line.removePrefix("data:").trimStart()
                            } else if (!sawSseData && !line.startsWith(":") &&
                                !line.startsWith("event:") && !line.startsWith("id:") && !line.startsWith("retry:")
                            ) {
                                rawNonSseLines += line
                            }
                        }
                        flushSseEvent()
                        if (!sawSseData && rawNonSseLines.isNotEmpty()) {
                            eventDataLines += rawNonSseLines.joinToString("\n")
                            flushSseEvent()
                        }

                        for ((idx, buf) in toolBuffers.toSortedMap()) {
                            if (buf.name.isNotBlank()) {
                                val finalId = buf.id.ifBlank { "call_${System.nanoTime()}_$idx" }
                                val argsText = buf.args.toString().ifBlank { "{}" }
                                emit(
                                    LlmStreamEvent.ToolCallReady(
                                        ToolCallInfo(
                                            id = finalId,
                                            name = buf.name.trim(),
                                            argumentsJson = argsText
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
                } catch (e: StreamEmbeddedException) {
                    val msg = e.message ?: "Stream error"
                    val rawErr = e.rawPayload.ifBlank { msg }
                    if (!emittedContent && ContextBudgetRecovery.isCreditBudgetError(e.code, rawErr) && creditRecoveryAttempts < 3) {
                        val requested = listOf("max_tokens", "max_completion_tokens", "max_output_tokens")
                            .firstNotNullOfOrNull { bodyJson[it]?.jsonPrimitive?.intOrNull }
                            ?: config.maxTokens.coerceAtLeast(0)
                        val nextLimit = ContextBudgetRecovery.creditOutputLimit(rawErr, requested, creditRecoveryAttempts + 1)
                        if (nextLimit != null) {
                            creditRecoveryAttempts++
                            recoveredOutput = nextLimit
                            if (ContextBudgetRecovery.isInFlightBudgetError(e.code, rawErr)) {
                                retryDelayOverrideMs = if (creditRecoveryAttempts == 1) 2200L else 3600L
                            }
                            emit(LlmStreamEvent.StatusNote("Сервер ограничил бюджет ответа; повторяю с лимитом $nextLimit токенов..."))
                            attempts = (attempts - 1).coerceAtLeast(0)
                            shouldRetrySameKey = true
                        }
                    } else if (!emittedContent && hasImagesInRequest && ContextBudgetRecovery.isImageInputUnsupportedError(e.code, rawErr)) {
                        if (!triedImageWithoutExtras && (includeTools || (includeReasoning && bodyJson.containsKey("reasoning")))) {
                            savedToolsBeforeImageFallback = includeTools
                            savedReasoningBeforeImageFallback = includeReasoning
                            triedImageWithoutExtras = true
                            includeTools = false
                            includeReasoning = false
                            relaxProviderRouting = true
                            emit(LlmStreamEvent.StatusNote("Пробую официальный vision-эндпоинт модели без фильтра нативных инструментов..."))
                            attempts = (attempts - 1).coerceAtLeast(0)
                            shouldRetrySameKey = true
                        } else if (!stripImages) {
                            stripImages = true
                            if (triedImageWithoutExtras) {
                                includeTools = savedToolsBeforeImageFallback
                                includeReasoning = savedReasoningBeforeImageFallback
                            }
                            emit(LlmStreamEvent.StatusNote("Эндпоинты модели ${config.modelId} не поддерживают ввод изображений; отправляю описание файла."))
                            attempts = (attempts - 1).coerceAtLeast(0)
                            shouldRetrySameKey = true
                        }
                    }
                    if (!shouldRetrySameKey) {
                        if (!emittedContent && msg.contains("rate", ignoreCase = true)) {
                            if (keyIdx + 1 < keyPool.size && config.autoRotateKeys) {
                                shouldRotateKey = true
                                lastError = LlmStreamEvent.Error(msg, retryable = true)
                            } else if (attempts < 3) {
                                shouldRetrySameKey = true
                                lastError = LlmStreamEvent.Error(msg, retryable = true)
                            } else {
                                emit(LlmStreamEvent.Error(msg, retryable = false))
                                return@flow
                            }
                        } else {
                            emit(LlmStreamEvent.Error(msg, retryable = false))
                            return@flow
                        }
                    }
                } catch (e: Exception) {
                    lastError = LlmStreamEvent.Error("Сетевая ошибка: ${e.message ?: e::class.simpleName}", retryable = true)
                    if (!emittedContent && attempts < 3) {
                        shouldRetrySameKey = true
                    } else {
                        emit(lastError!!)
                        return@flow
                    }
                } finally {
                    cancelHook.dispose()
                }

                if (shouldRotateKey) continue@keyLoop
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
                if (shouldRetrySameKey) {
                    delay(retryDelayOverrideMs ?: (750L * attempts.coerceAtLeast(1)))
                    continue
                }
                break
            }
        }

        emit(lastError ?: LlmStreamEvent.Error("Все API-ключи исчерпаны или недоступны.", retryable = false))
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
        fun normalizeChatEndpoint(baseUrl: String): String {
            val clean = LlmHttpFactory.normalizeBaseUrl(baseUrl, "https://api.openai.com/v1")
            return when {
                clean.endsWith("/chat/completions") -> clean
                clean.endsWith("/v1") || clean.endsWith("/api/v1") || clean.endsWith("/ai/v1") -> "$clean/chat/completions"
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
            compactImages: Boolean = false
        ): JsonObject {
            val isOpenRouter = LlmHttpFactory.isOpenRouterConfig(config, provider)
            val core = buildJsonObject {
                put("model", JsonPrimitive(config.modelId.trim()))
                put("stream", JsonPrimitive(true))
                if (includeStreamOptions) {
                    put("stream_options", buildJsonObject { put("include_usage", JsonPrimitive(true)) })
                }

                val isReasoningOpenAi = provider == ProviderType.OPENAI && config.isBuiltInProvider() &&
                    (config.modelId.startsWith("o1") || config.modelId.startsWith("o3") ||
                        config.modelId.startsWith("o4") || config.modelId.startsWith("gpt-5"))
                if (!isReasoningOpenAi) {
                    put("temperature", JsonPrimitive(config.temperature))
                }
                val safeMaxOut = config.maxTokens
                if (isReasoningOpenAi) {
                    if (safeMaxOut > 0) {
                        put("max_completion_tokens", JsonPrimitive(safeMaxOut))
                    }
                    if (includeReasoning) {
                        put("reasoning_effort", JsonPrimitive(config.reasoningEffort().id))
                    }
                } else {
                    if (safeMaxOut > 0) {
                        put("max_tokens", JsonPrimitive(safeMaxOut))
                    }
                    if (isOpenRouter && includeReasoning &&
                        (config.modelId.contains("o1") || config.modelId.contains("o3") ||
                            config.modelId.contains("o4") || config.modelId.contains("r1") ||
                            config.modelId.contains("thinking") || config.modelId.contains("qwq"))
                    ) {
                        put("reasoning", buildJsonObject {
                            put("effort", JsonPrimitive(config.reasoningEffort().id))
                        })
                    }
                }

                put("messages", buildJsonArray {
                    for (msg in messages) {
                        add(buildWireMessage(msg, stripImages = stripImages, compactImages = compactImages))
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
            compactImages: Boolean = false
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
                put("content", buildJsonArray {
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
                })
            } else {
                if (msg.role == LlmRole.ASSISTANT && msg.toolCalls.isNotEmpty()) {
                    if (fullText.isNotEmpty()) put("content", JsonPrimitive(fullText))
                    else put("content", kotlinx.serialization.json.JsonNull)
                } else {
                    put("content", JsonPrimitive(fullText))
                }
            }

            if (msg.role == LlmRole.TOOL && !msg.toolCallId.isNullOrBlank()) {
                put("tool_call_id", JsonPrimitive(msg.toolCallId))
                if (!msg.toolName.isNullOrBlank()) {
                    put("name", JsonPrimitive(msg.toolName))
                }
            }

            if (msg.role == LlmRole.ASSISTANT && msg.toolCalls.isNotEmpty()) {
                put("tool_calls", buildJsonArray {
                    for (tc in msg.toolCalls) {
                        add(buildJsonObject {
                            put("id", JsonPrimitive(tc.id))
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
