package com.forgemind.app.llm

import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.LlmRole
import com.forgemind.app.data.model.ProviderAuthMode
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ToolCallInfo
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class GeminiClient(
    private val client: OkHttpClient = LlmHttpFactory.streamingClient
) : LlmClient {

    override fun streamChat(
        config: ProviderConfig,
        messages: List<LlmWireMessage>,
        tools: List<LlmToolSpec>
    ): Flow<LlmStreamEvent> = flow {
        val rawKeys = config.parsedKeys()
        if (config.requiresApiKey() && rawKeys.isEmpty()) {
            emitTracked(LlmStreamEvent.Error("Не указан API-ключ Google Gemini.", retryable = false))
            return@flow
        }

        val httpClient = try {
            LlmHttpFactory.clientForConfig(config, client)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            emitTracked(LlmStreamEvent.Error("Ошибка конфигурации Gemini: ${e.message ?: e::class.java.simpleName}", retryable = false))
            return@flow
        }
        val keyPool = if (rawKeys.isEmpty()) listOf("") else rawKeys
        val cleanModelId = config.modelId.trim().removePrefix("models/")
        val rawUrl = LlmHttpFactory.resolveEndpointUrl(config, "https://generativelanguage.googleapis.com") { base ->
            val cleanBase = base.removeSuffix("/v1beta").removeSuffix("/v1")
            "$cleanBase/v1beta/models/${cleanModelId}:streamGenerateContent?alt=sse"
        }
        var includeThinkingConfig = true
        var inlineSystemIntoUser = cleanModelId.startsWith("gemma", ignoreCase = true)
        var includeTools = tools.isNotEmpty()
        var recoveredOutput: Int? = null
        var contextRecoveryAttempts = 0
        var lastError: LlmStreamEvent.Error? = null

        keyLoop@ for ((keyIdx, apiKey) in keyPool.withIndex()) {
            if (keyIdx > 0 && !config.autoRotateKeys) break
            if (keyIdx > 0) emitTracked(LlmStreamEvent.StatusNote("Ротация ключа Gemini (${keyIdx + 1}/${keyPool.size})..."))

            var attempts = 0
            while (attempts < 3) {
                attempts++
                var emittedAny = false
                var retryAfterMillis:Long?=null
                var rotateKey = false
                var retrySame = false

                val effectiveMessages = if (!includeTools && tools.isNotEmpty()) {
                    LlmHttpFactory.downgradeWireMessagesForTextTools(messages, tools)
                } else {
                    messages
                }
                val effectiveConfig = if (recoveredOutput != null) {
                    config.copy(maxTokens = recoveredOutput)
                } else {
                    config
                }
                val body = buildRequestBodyInternal(
                    config = effectiveConfig,
                    messages = effectiveMessages,
                    tools = if (includeTools) tools else emptyList(),
                    includeThinkingConfig = includeThinkingConfig,
                    inlineSystemIntoUser = inlineSystemIntoUser
                )
                val call = try {
                    val reqBuilder = Request.Builder()
                        .url(rawUrl)
                        .header("Accept", "text/event-stream")
                        .header("Content-Type", "application/json")
                        .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    val finalUrl = LlmHttpFactory.applyProviderAuth(
                        reqBuilder = reqBuilder,
                        endpointUrl = rawUrl,
                        config = config,
                        apiKey = apiKey,
                        defaultMode = ProviderAuthMode.QUERY_KEY
                    )
                    reqBuilder.url(finalUrl)
                    LlmHttpFactory.applyCustomHeaders(reqBuilder, config.customHeadersJson)
                    httpClient.newCall(reqBuilder.build())
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    emitTracked(LlmStreamEvent.Error("Ошибка URL/запроса Gemini: ${e.message ?: e::class.java.simpleName}", retryable = false))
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
                                val requested = effectiveConfig.maxTokens.coerceAtLeast(1)
                                val limit = ContextBudgetRecovery.outputLimit(errText, requested)
                                if (limit != null) {
                                    contextRecoveryAttempts++
                                    recoveredOutput = limit
                                    emitTracked(LlmStreamEvent.StatusNote("Gemini сообщил предел токенов; лимит ответа уменьшен до $limit токенов."))
                                    attempts = (attempts - 1).coerceAtLeast(0)
                                    retrySame = true
                                    return@use
                                }
                            }
                            if (code == 400 && includeThinkingConfig &&
                                (errText.contains("thinkingConfig", ignoreCase = true) ||
                                    errText.contains("thinking_config", ignoreCase = true) ||
                                    errText.contains("thinkingBudget", ignoreCase = true) ||
                                    errText.contains("thinkingLevel", ignoreCase = true) ||
                                    errText.contains("includeThoughts", ignoreCase = true))
                            ) {
                                includeThinkingConfig = false
                                attempts = (attempts - 1).coerceAtLeast(0)
                                retrySame = true
                                return@use
                            }
                            if (code == 400 && !inlineSystemIntoUser &&
                                (errText.contains("Developer instruction", ignoreCase = true) ||
                                    errText.contains("systemInstruction", ignoreCase = true) ||
                                    errText.contains("system_instruction", ignoreCase = true))
                            ) {
                                inlineSystemIntoUser = true
                                attempts = (attempts - 1).coerceAtLeast(0)
                                retrySame = true
                                return@use
                            }
                            if (includeTools && config.toolCallingMode != com.forgemind.app.data.model.ToolCallingMode.NATIVE &&
                                (LlmHttpFactory.isToolUnsupportedHttpError(code, errText) ||
                                    (code == 400 && errText.contains("functionDeclarations", ignoreCase = true)))
                            ) {
                                includeTools = false
                                attempts = (attempts - 1).coerceAtLeast(0)
                                retrySame = true
                                return@use
                            }
                            if (LlmHttpFactory.isKeyRotationHttpCode(code) && keyIdx + 1 < keyPool.size && config.autoRotateKeys) {
                                lastError = LlmStreamEvent.Error("HTTP $code: $errText", code, true,retryAfterMillis)
                                rotateKey = true
                                return@use
                            }
                            if (LlmHttpFactory.isTransientHttpCode(code) && TransportRecoveryPolicy.clientMayRetry(attempts,retryAfterMillis)) {
                                lastError = LlmStreamEvent.Error("HTTP $code: $errText", code, true,retryAfterMillis)
                                retrySame = true
                                return@use
                            }
                            val readable = LlmHttpFactory.extractReadableError(errText).ifBlank { errText }
                            emitTracked(LlmStreamEvent.Error("Gemini HTTP $code: $readable", code, TransportRecoveryPolicy.transientHttp(code),retryAfterMillis))
                            return@flow
                        }

                        val source = resp.body?.source()
                        if (source == null) {
                            emitTracked(LlmStreamEvent.Error("Пустой поток ответа Gemini", retryable = true))
                            return@flow
                        }

                        var finishReason = "STOP"
                        var terminal=false
                        var streamFailure:LlmStreamEvent.Error?=null
                        var toolCallSeq = 0
                        val dataLines = mutableListOf<String>()

                        suspend fun flushChunk() {
                            if (dataLines.isEmpty()) return
                            val raw = dataLines.joinToString("\n").trim()
                            dataLines.clear()
                            if (raw.isEmpty()) return
                            if(raw=="[DONE]") {terminal=true;return}

                            val root = runCatching {
                                LlmHttpFactory.json.parseToJsonElement(raw) as? JsonObject
                            }.getOrNull() ?: return

                            (root["error"] as? JsonObject)?.let { error ->
                                val code = (error["code"] as? JsonPrimitive)?.intOrNull
                                streamFailure = LlmStreamEvent.Error(
                                    (error["message"] as? JsonPrimitive)?.contentOrNull ?: error.toString(),
                                    code,
                                    TransportRecoveryPolicy.transientHttp(code),
                                    retryAfterMillis
                                )
                                return
                            }
                            (root["usageMetadata"] as? JsonObject)?.let { u ->
                                val isFinal = (root["candidates"] as? JsonArray)?.any {
                                    val fr = ((it as? JsonObject)?.get("finishReason") as? JsonPrimitive)?.contentOrNull
                                    !fr.isNullOrBlank() && fr != "FINISH_REASON_UNSPECIFIED"
                                } == true
                                ProviderUsageParser.gemini(u)?.let { emitTracked(it.copy(finalSnapshot = isFinal)) }
                            }

                            val candidates = root["candidates"] as? JsonArray
                            if (candidates == null || candidates.isEmpty()) {
                                val blockReason = ((root["promptFeedback"] as? JsonObject)?.get("blockReason") as? JsonPrimitive)?.contentOrNull
                                if (!blockReason.isNullOrBlank() && blockReason != "BLOCK_REASON_UNSPECIFIED") {
                                    streamFailure = LlmStreamEvent.Error("Gemini blocked prompt: $blockReason", 400, false, retryAfterMillis)
                                }
                                return
                            }
                            for (candEl in candidates) {
                                val cand = candEl as? JsonObject ?: continue
                                (cand["finishReason"] as? JsonPrimitive)?.contentOrNull
                                    ?.takeIf { it.isNotBlank() && it != "FINISH_REASON_UNSPECIFIED" }
                                    ?.let { finishReason = it; terminal = true }
                                val parts = ((cand["content"] as? JsonObject)?.get("parts") as? JsonArray) ?: continue
                                for (partEl in parts) {
                                    val part = partEl as? JsonObject ?: continue
                                    val isThought = (part["thought"] as? JsonPrimitive)?.booleanOrNull == true
                                    val text = (part["text"] as? JsonPrimitive)?.contentOrNull
                                    if (!text.isNullOrEmpty()) {
                                        emittedAny = true
                                        if (isThought) emitTracked(LlmStreamEvent.ThinkingDelta(text))
                                        else emitTracked(LlmStreamEvent.TextDelta(text))
                                    }

                                    val inline = (part["inlineData"] as? JsonObject) ?: (part["inline_data"] as? JsonObject)
                                    if (inline != null) {
                                        val iMime = (inline["mimeType"] as? JsonPrimitive)?.contentOrNull
                                            ?: (inline["mime_type"] as? JsonPrimitive)?.contentOrNull
                                            ?: "image/png"
                                        val iData = (inline["data"] as? JsonPrimitive)?.contentOrNull
                                        if (!iData.isNullOrBlank() && iMime.startsWith("image/", ignoreCase = true)) {
                                            emittedAny = true
                                            emitTracked(LlmStreamEvent.ImageGenerated("data:$iMime;base64,$iData", iMime))
                                        }
                                    }

                                    val fc = part["functionCall"] as? JsonObject
                                    if (fc != null) {
                                        emittedAny = true
                                        val name = (fc["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                                        val args = fc["args"]?.toString() ?: "{}"
                                        val sig = (part["thoughtSignature"] as? JsonPrimitive)?.contentOrNull
                                        if (name.isNotBlank()) {
                                            emitTracked(
                                                LlmStreamEvent.ToolCallReady(
                                                    ToolCallInfo(
                                                        id = "gem_${System.nanoTime()}_${toolCallSeq++}",
                                                        name = name,
                                                        argumentsJson = args,
                                                        thoughtSignature = sig
                                                    )
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        while (!terminal && streamFailure==null && !source.exhausted()) {
                            val line = source.readUtf8Line() ?: break
                            if (line.isEmpty()) {
                                flushChunk()
                            } else if (line.startsWith("data:")) {
                                dataLines += line.removePrefix("data:").trimStart()
                            }
                        }
                        flushChunk()
                        if(streamFailure!=null) {emitTracked(streamFailure!!);return@flow}
                        if(!terminal) throw IncompleteStreamException()
                        emitTracked(LlmStreamEvent.Done(finishReason))
                        return@flow
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    lastError = TransportRecoveryPolicy.failure("Сетевая ошибка Gemini: ${e.message}",e).copy(retryAfterMillis=retryAfterMillis)
                    if (!emittedAny && lastError?.retryable==true && e !is IncompleteStreamException && TransportRecoveryPolicy.clientMayRetry(attempts,retryAfterMillis)) retrySame = true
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
                if (retrySame) {
                    TransportRecoveryPolicy.clientWait(attempts,lastError)
                    continue
                }
                break
            }
        }
        emitTracked(lastError ?: LlmStreamEvent.Error("Все ключи Gemini недоступны.", retryable = false))
    }.flowOn(Dispatchers.IO)

    // Keep exact 3-arg signature for reflection-based contract tests (SystemPromptComposerTests / ToolMediaHistoryTests)
    private fun buildRequestBody(
        config: ProviderConfig,
        messages: List<LlmWireMessage>,
        tools: List<LlmToolSpec>
    ): JsonObject = buildRequestBodyInternal(
        config = config,
        messages = messages,
        tools = tools,
        includeThinkingConfig = true,
        inlineSystemIntoUser = config.modelId.trim().removePrefix("models/").startsWith("gemma", ignoreCase = true)
    )

    internal fun buildRequestBodyInternal(
        config: ProviderConfig,
        messages: List<LlmWireMessage>,
        tools: List<LlmToolSpec>,
        includeThinkingConfig: Boolean = true,
        inlineSystemIntoUser: Boolean = false
    ): JsonObject {
        val core = buildJsonObject {
            val sysText = messages.filter { it.role == LlmRole.SYSTEM && it.content.isNotBlank() }
                .joinToString("\n\n") { it.content }
            if (sysText.isNotBlank() && !inlineSystemIntoUser) {
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", JsonPrimitive(sysText)) })
                    })
                })
            }

            put("generationConfig", buildJsonObject {
                put("temperature", JsonPrimitive(config.temperature))
                if (config.maxTokens > 0) {
                    put("maxOutputTokens", JsonPrimitive(config.maxTokens))
                }
                val isGemini25 = config.modelId.contains("2.5")
                val isGemini3 = GEMINI_3_MODEL_REGEX.containsMatchIn(config.modelId)
                val isImageGenModel = config.modelId.contains("image", ignoreCase = true)
                val effort = config.reasoningEffort()
                val wantThinking = config.enableThinking && effort != com.forgemind.app.data.model.ReasoningEffort.OFF
                if (includeThinkingConfig && !isImageGenModel && (isGemini25 || isGemini3)) {
                    if (wantThinking) {
                        put("thinkingConfig", buildJsonObject {
                            put("includeThoughts", JsonPrimitive(true))
                            if (isGemini25) {
                                put("thinkingBudget", JsonPrimitive(config.thinkingBudget.coerceIn(512, 24576)))
                            } else if (isGemini3) {
                                val level = when (effort) {
                                    com.forgemind.app.data.model.ReasoningEffort.LOW -> "LOW"
                                    com.forgemind.app.data.model.ReasoningEffort.MEDIUM -> "MEDIUM"
                                    com.forgemind.app.data.model.ReasoningEffort.HIGH -> "HIGH"
                                    com.forgemind.app.data.model.ReasoningEffort.OFF -> "LOW"
                                }
                                put("thinkingLevel", JsonPrimitive(level))
                            }
                        })
                    } else if (isGemini25 && config.modelId.contains("flash", ignoreCase = true)) {
                        put("thinkingConfig", buildJsonObject {
                            put("thinkingBudget", JsonPrimitive(0))
                        })
                    }
                }
            })

            val nonSystem = messages.filter { it.role != LlmRole.SYSTEM }
            val builtContents = mutableListOf<Pair<String, MutableList<JsonElement>>>()
            var injectedInlineSystem = !inlineSystemIntoUser || sysText.isBlank()
            fun pushContent(roleName: String, newParts: List<JsonElement>) {
                val safeParts = if (newParts.isEmpty()) {
                    listOf(buildJsonObject { put("text", JsonPrimitive(" ")) })
                } else {
                    newParts
                }
                val withSystem = if (!injectedInlineSystem && roleName == "user") {
                    injectedInlineSystem = true
                    listOf(buildJsonObject { put("text", JsonPrimitive("[System instructions]\n$sysText")) }) + safeParts
                } else {
                    safeParts
                }
                val last = builtContents.lastOrNull()
                if (last != null && last.first == roleName) {
                    last.second.addAll(withSystem)
                } else {
                    builtContents += roleName to withSystem.toMutableList()
                }
            }

        var i = 0
        while (i < nonSystem.size) {
            val msg = nonSystem[i]
            when (msg.role) {
                LlmRole.USER -> {
                    pushContent("user", buildUserParts(msg).toList())
                    i++
                }
                LlmRole.ASSISTANT -> {
                    val parts = buildList {
                        if (msg.content.isNotBlank()) {
                            add(buildJsonObject { put("text", JsonPrimitive(msg.content)) })
                        }
                        for (tc in msg.toolCalls) {
                            val argsObj: JsonElement = runCatching {
                                LlmHttpFactory.json.parseToJsonElement(tc.argumentsJson.ifBlank { "{}" })
                            }.getOrElse { buildJsonObject {} }
                            add(buildJsonObject {
                                if (!tc.thoughtSignature.isNullOrBlank()) {
                                    put("thoughtSignature", JsonPrimitive(tc.thoughtSignature))
                                }
                                put("functionCall", buildJsonObject {
                                    put("name", JsonPrimitive(tc.name))
                                    put("args", argsObj)
                                })
                            })
                        }
                    }
                    pushContent("model", parts)
                    i++
                }
                LlmRole.TOOL -> {
                    val grouped = mutableListOf<LlmWireMessage>()
                    while (i < nonSystem.size && nonSystem[i].role == LlmRole.TOOL) {
                        grouped += nonSystem[i]
                        i++
                    }
                    val parts = grouped.map { tm ->
                        buildJsonObject {
                            put("functionResponse", buildJsonObject {
                                put("name", JsonPrimitive(tm.toolName ?: "tool"))
                                put("response", buildJsonObject {
                                    put("output", JsonPrimitive(tm.content))
                                })
                            })
                        }
                    }
                    pushContent("user", parts)
                }
                LlmRole.SYSTEM -> i++
            }
        }
        put("contents", buildJsonArray {
            for ((roleName, partsList) in builtContents) {
                add(buildJsonObject {
                    put("role", JsonPrimitive(roleName))
                    put("parts", buildJsonArray { partsList.forEach { add(it) } })
                })
            }
        })

        if (tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                add(buildJsonObject {
                    put("functionDeclarations", buildJsonArray {
                        for (t in tools) {
                            add(buildJsonObject {
                                put("name", JsonPrimitive(t.name))
                                put("description", JsonPrimitive(t.description))
                                put("parameters", sanitizeGeminiSchema(t.parametersSchema))
                            })
                        }
                    })
                })
            })
        }
        }
        return LlmHttpFactory.mergeExtraBody(core, config.extraBodyJson)
    }

    private fun buildUserParts(msg: LlmWireMessage) = buildJsonArray {
        val inlineSentIds = mutableSetOf<String>()
        for (att in msg.attachments) {
            if (att.kind == AttachmentKind.IMAGE) {
                val encoded = LlmHttpFactory.readImageAsBase64WithMime(att)
                if (encoded != null) {
                    inlineSentIds += att.id
                    add(buildJsonObject {
                        put("inlineData", buildJsonObject {
                            put("mimeType", JsonPrimitive(encoded.mimeType))
                            put("data", JsonPrimitive(encoded.base64))
                        })
                    })
                }
            } else if (att.kind == AttachmentKind.PDF || att.kind == AttachmentKind.VIDEO) {
                val b64 = LlmHttpFactory.readAttachmentAsBase64(att)
                if (b64 != null) {
                    inlineSentIds += att.id
                    val safeMime = att.mimeType.trim().ifBlank {
                        if (att.kind == AttachmentKind.PDF) "application/pdf" else "video/mp4"
                    }
                    add(buildJsonObject {
                        put("inlineData", buildJsonObject {
                            put("mimeType", JsonPrimitive(safeMime))
                            put("data", JsonPrimitive(b64))
                        })
                    })
                }
            }
        }
        val otherText = LlmHttpFactory.formatNonImageAttachments(
            msg.attachments.filter { it.id !in inlineSentIds }
        )
        val combined = (msg.content + otherText).trim()
        if (combined.isNotEmpty()) {
            add(buildJsonObject { put("text", JsonPrimitive(combined)) })
        }
    }

    companion object {
        private val GEMINI_3_MODEL_REGEX = Regex("""gemini-3(?:\.|[-_]|$)""", RegexOption.IGNORE_CASE)
        private val UNSUPPORTED_GEMINI_SCHEMA_KEYS = setOf(
            "additionalProperties", "\$schema", "\$defs", "definitions", "default", "title", "examples", "\$id"
        )

        /** Gemini OpenAPI schema rejects additionalProperties, union type arrays, and JSON Schema meta keys. */
        internal fun sanitizeGeminiSchema(el: JsonElement): JsonElement = when (el) {
            is JsonObject -> buildJsonObject {
                for ((k, v) in el) {
                    if (k in UNSUPPORTED_GEMINI_SCHEMA_KEYS) continue
                    if (k == "type" && v is JsonArray) {
                        val types = v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }.filter { it.isNotEmpty() }
                        val primary = types.firstOrNull { !it.equals("null", ignoreCase = true) }
                        if (primary != null) put("type", JsonPrimitive(primary))
                        if (types.any { it.equals("null", ignoreCase = true) }) put("nullable", JsonPrimitive(true))
                        continue
                    }
                    put(k, sanitizeGeminiSchema(v))
                }
            }
            is JsonArray -> buildJsonArray { el.forEach { add(sanitizeGeminiSchema(it)) } }
            else -> el
        }
    }
}
