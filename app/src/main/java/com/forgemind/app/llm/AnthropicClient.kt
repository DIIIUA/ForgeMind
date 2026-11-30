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
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class AnthropicClient(
    private val client: OkHttpClient = LlmHttpFactory.streamingClient
) : LlmClient {

    override fun streamChat(
        config: ProviderConfig,
        messages: List<LlmWireMessage>,
        tools: List<LlmToolSpec>
    ): Flow<LlmStreamEvent> = flow {
        val rawKeys = config.parsedKeys()
        if (config.requiresApiKey() && rawKeys.isEmpty()) {
            emitTracked(LlmStreamEvent.Error("Не указан API-ключ Anthropic.", retryable = false))
            return@flow
        }

        val httpClient = LlmHttpFactory.clientForConfig(config, client)
        val keyPool = if (rawKeys.isEmpty()) listOf("") else rawKeys
        val rawUrl = LlmHttpFactory.resolveEndpointUrl(config, "https://api.anthropic.com") { base ->
            when {
                base.endsWith("/v1/messages") || base.endsWith("/messages") -> base
                base.endsWith("/v1") -> "$base/messages"
                else -> "$base/v1/messages"
            }
        }
        var lastError: LlmStreamEvent.Error? = null

        keyLoop@ for ((keyIdx, apiKey) in keyPool.withIndex()) {
            if (keyIdx > 0 && !config.autoRotateKeys) break
            if (keyIdx > 0) emitTracked(LlmStreamEvent.StatusNote("Ротация ключа Anthropic (${keyIdx + 1}/${keyPool.size})..."))

            var attempts = 0
            while (attempts < 3) {
                attempts++
                var emittedAny = false
                var retryAfterMillis:Long?=null
                var rotateKey = false
                var retrySame = false

                val body = buildRequestBody(config, messages, tools)
                val reqBuilder = Request.Builder()
                    .url(rawUrl)
                    .header("anthropic-version", "2023-06-01")
                    .header("Accept", "text/event-stream")
                    .header("Content-Type", "application/json")
                    .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                val finalUrl = LlmHttpFactory.applyProviderAuth(
                    reqBuilder = reqBuilder,
                    endpointUrl = rawUrl,
                    config = config,
                    apiKey = apiKey,
                    defaultMode = ProviderAuthMode.X_API_KEY
                )
                reqBuilder.url(finalUrl)
                LlmHttpFactory.applyCustomHeaders(reqBuilder, config.customHeadersJson)

                val call = httpClient.newCall(reqBuilder.build())
                val usageMeter = ModelUsageTracking.begin()
                val cancelHook = cancelCallWithCoroutine(call)
                try {
                    call.execute().use { resp ->
                        retryAfterMillis=TransportRecoveryPolicy.retryAfterMillis(resp.header("Retry-After"))
                        if (!resp.isSuccessful) {
                            val errText = resp.body?.string().orEmpty().take(1500)
                            val code = resp.code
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
                            emitTracked(LlmStreamEvent.Error("Anthropic HTTP $code: $errText", code, TransportRecoveryPolicy.transientHttp(code),retryAfterMillis))
                            return@flow
                        }

                        val source = resp.body?.source()
                        if (source == null) {
                            emitTracked(LlmStreamEvent.Error("Пустой ответ от Anthropic", retryable = true))
                            return@flow
                        }

                        val activeToolBlocks = mutableMapOf<Int, Triple<String, String, StringBuilder>>()
                        var stopReason = "end_turn"
                        var terminalUsage = false
                        var cumulativeUsage = JsonObject(emptyMap())
                        var inputTokens = 0
                        var outputTokens = 0
                        var streamFailed = false
                        val dataLines = mutableListOf<String>()

                        suspend fun processEvent() {
                            if (dataLines.isEmpty()) return
                            val raw = dataLines.joinToString("\n").trim()
                            dataLines.clear()
                            if (raw.isEmpty()) return

                            val root = runCatching {
                                LlmHttpFactory.json.parseToJsonElement(raw).jsonObject
                            }.getOrNull() ?: return

                            when (root["type"]?.jsonPrimitive?.contentOrNull) {
                                "message_start" -> {
                                    val usage = root["message"]?.jsonObject?.get("usage")?.jsonObject
                                    inputTokens = usage?.get("input_tokens")?.jsonPrimitive?.intOrNull ?: inputTokens
                                    if(usage!=null) { cumulativeUsage=JsonObject(cumulativeUsage+usage)
                                        ProviderUsageParser.anthropic(cumulativeUsage)?.let { emitTracked(it.copy(finalSnapshot=false)) } }
                                }
                                "content_block_start" -> {
                                    val idx = root["index"]?.jsonPrimitive?.intOrNull ?: 0
                                    val cb = root["content_block"]?.jsonObject ?: return
                                    if (cb["type"]?.jsonPrimitive?.contentOrNull == "tool_use") {
                                        val id = cb["id"]?.jsonPrimitive?.contentOrNull ?: "toolu_$idx"
                                        val name = cb["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                        val initial=cb["input"]?.takeIf {it is JsonObject && it.isNotEmpty()}?.toString().orEmpty()
                                        activeToolBlocks[idx] = Triple(id, name, StringBuilder(initial))
                                        emittedAny=true
                                        emitTracked(LlmStreamEvent.ToolCallDraft("anthropic:$idx",id,name,initial))
                                    }
                                }
                                "content_block_delta" -> {
                                    val idx = root["index"]?.jsonPrimitive?.intOrNull ?: 0
                                    val delta = root["delta"]?.jsonObject ?: return
                                    when (delta["type"]?.jsonPrimitive?.contentOrNull) {
                                        "text_delta" -> {
                                            val t = delta["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                            if (t.isNotEmpty()) {
                                                emittedAny = true
                                                emitTracked(LlmStreamEvent.TextDelta(t))
                                            }
                                        }
                                        "thinking_delta" -> {
                                            val t = delta["thinking"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                            if (t.isNotEmpty()) {
                                                emittedAny = true
                                                emitTracked(LlmStreamEvent.ThinkingDelta(t))
                                            }
                                        }
                                        "input_json_delta" -> {
                                            val part = delta["partial_json"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                            activeToolBlocks[idx]?.third?.append(part)
                                            emitTracked(LlmStreamEvent.ToolCallDraft("anthropic:$idx",argumentsDelta=part))
                                        }
                                    }
                                }
                                "content_block_stop" -> {
                                    val idx = root["index"]?.jsonPrimitive?.intOrNull ?: 0
                                    activeToolBlocks.remove(idx)?.let { (id, name, buf) ->
                                        if (name.isNotBlank()) {
                                            emittedAny = true
                                            emitTracked(
                                                LlmStreamEvent.ToolCallReady(
                                                    ToolCallInfo(
                                                        id = id,
                                                        name = name,
                                                        argumentsJson = buf.toString().ifBlank { "{}" }
                                                    ),draftKey="anthropic:$idx"
                                                )
                                            )
                                        }
                                    }
                                }
                                "message_delta" -> {
                                    val delta = root["delta"]?.jsonObject
                                    delta?.get("stop_reason")?.jsonPrimitive?.contentOrNull?.let { stopReason = it;terminalUsage=true }
                                    val usage = root["usage"]?.jsonObject
                                    outputTokens = usage?.get("output_tokens")?.jsonPrimitive?.intOrNull ?: outputTokens
                                    if(usage!=null) { cumulativeUsage=JsonObject(cumulativeUsage+usage)
                                        ProviderUsageParser.anthropic(cumulativeUsage)?.let { emitTracked(it.copy(finalSnapshot=terminalUsage)) } }
                                }
                                "message_stop" -> terminalUsage=true
                                "error" -> {
                                    val msg = root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                                        ?: root.toString()
                                    val code=TransportRecoveryPolicy.providerCode(null,root["error"]?.jsonObject?.get("type")?.jsonPrimitive?.contentOrNull)
                                    emitTracked(LlmStreamEvent.Error("Anthropic error: $msg",code,TransportRecoveryPolicy.transientHttp(code),retryAfterMillis))
                                    streamFailed = true
                                }
                            }
                        }

                        while (!terminalUsage && !source.exhausted() && !streamFailed) {
                            val line = source.readUtf8Line() ?: break
                            if (line.isEmpty()) {
                                processEvent()
                            } else if (line.startsWith("data:")) {
                                dataLines += line.removePrefix("data:").trimStart()
                            }
                        }
                        if (!streamFailed) processEvent()
                        if (streamFailed) return@flow

                        if(!terminalUsage) throw IncompleteStreamException()
                        if (inputTokens > 0 || outputTokens > 0) {
                            ProviderUsageParser.anthropic(cumulativeUsage)?.let { emitTracked(it.copy(finalSnapshot=terminalUsage)) }
                        }
                        emitTracked(LlmStreamEvent.Done(if(terminalUsage) stopReason else "incomplete"))
                        return@flow
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    lastError = TransportRecoveryPolicy.failure("Сетевая ошибка Anthropic: ${e.message}",e).copy(retryAfterMillis=retryAfterMillis)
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
        emitTracked(lastError ?: LlmStreamEvent.Error("Все ключи Anthropic недоступны.", retryable = false))
    }.flowOn(Dispatchers.IO)

    private fun buildRequestBody(
        config: ProviderConfig,
        messages: List<LlmWireMessage>,
        tools: List<LlmToolSpec>
    ): JsonObject {
        val effMaxTokens = if (config.maxTokens > 0) config.maxTokens else 8192
        val core = buildJsonObject {
            put("model", JsonPrimitive(config.modelId.trim()))
        put("stream", JsonPrimitive(true))
        put("max_tokens", JsonPrimitive(effMaxTokens))

        val systemTexts = messages.filter { it.role == LlmRole.SYSTEM && it.content.isNotBlank() }
            .joinToString("\n\n") { it.content }
        if (systemTexts.isNotBlank()) {
            put("system", JsonPrimitive(systemTexts))
        }

        val lowerModel = config.modelId.lowercase()
        val supportsThinking = lowerModel.contains("3-7") || lowerModel.contains("3.7") ||
            lowerModel.contains("-4-") || lowerModel.contains("claude-4") ||
            lowerModel.contains("sonnet-4") || lowerModel.contains("opus-4") || lowerModel.contains("haiku-4")
        if (config.enableThinking && supportsThinking && effMaxTokens >= 1280) {
            val budget = config.thinkingBudget.coerceIn(1024, effMaxTokens - 256)
            put("thinking", buildJsonObject {
                put("type", JsonPrimitive("enabled"))
                put("budget_tokens", JsonPrimitive(budget))
            })
        } else {
            put("temperature", JsonPrimitive(config.temperature))
        }

        val chatMessages = messages.filter { it.role != LlmRole.SYSTEM }
        val builtMessages = mutableListOf<Pair<String, MutableList<JsonElement>>>()
        fun pushAnthropicMsg(roleName: String, blocks: List<JsonElement>) {
            val safeBlocks = if (blocks.isEmpty()) {
                listOf(buildJsonObject {
                    put("type", JsonPrimitive("text"))
                    put("text", JsonPrimitive(" "))
                })
            } else {
                blocks
            }
            val last = builtMessages.lastOrNull()
            if (last != null && last.first == roleName) {
                last.second.addAll(safeBlocks)
            } else {
                builtMessages += roleName to safeBlocks.toMutableList()
            }
        }

        var i = 0
        while (i < chatMessages.size) {
            val msg = chatMessages[i]
            when (msg.role) {
                LlmRole.USER -> {
                    pushAnthropicMsg("user", buildUserContentBlocks(msg).toList())
                    i++
                }
                LlmRole.ASSISTANT -> {
                    val blocks = buildList {
                        if (msg.content.isNotBlank()) {
                            add(buildJsonObject {
                                put("type", JsonPrimitive("text"))
                                put("text", JsonPrimitive(msg.content))
                            })
                        }
                        for (tc in msg.toolCalls) {
                            val inputObj: JsonElement = runCatching {
                                LlmHttpFactory.json.parseToJsonElement(tc.argumentsJson.ifBlank { "{}" })
                            }.getOrElse { buildJsonObject {} }
                            add(buildJsonObject {
                                put("type", JsonPrimitive("tool_use"))
                                put("id", JsonPrimitive(tc.id))
                                put("name", JsonPrimitive(tc.name))
                                put("input", inputObj)
                            })
                        }
                    }
                    pushAnthropicMsg("assistant", blocks)
                    i++
                }
                LlmRole.TOOL -> {
                    // Group contiguous tool responses into one Anthropic user message
                    val grouped = mutableListOf<LlmWireMessage>()
                    while (i < chatMessages.size && chatMessages[i].role == LlmRole.TOOL) {
                        grouped += chatMessages[i]
                        i++
                    }
                    val blocks = grouped.map { tm ->
                        buildJsonObject {
                            put("type", JsonPrimitive("tool_result"))
                            put("tool_use_id", JsonPrimitive(tm.toolCallId ?: "unknown"))
                            put("content", JsonPrimitive(tm.content))
                        }
                    }
                    pushAnthropicMsg("user", blocks)
                }
                LlmRole.SYSTEM -> i++
            }
        }
        put("messages", buildJsonArray {
            for ((roleName, blocks) in builtMessages) {
                add(buildJsonObject {
                    put("role", JsonPrimitive(roleName))
                    put("content", buildJsonArray { blocks.forEach { add(it) } })
                })
            }
        })

        if (tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                for (t in tools) {
                    add(buildJsonObject {
                        put("name", JsonPrimitive(t.name))
                        put("description", JsonPrimitive(t.description))
                        put("input_schema", t.parametersSchema)
                    })
                }
            })
        }
        }
        return LlmHttpFactory.mergeExtraBody(core, config.extraBodyJson)
    }

    private fun buildUserContentBlocks(msg: LlmWireMessage) = buildJsonArray {
        val text = (msg.content + LlmHttpFactory.formatNonImageAttachments(msg.attachments)).trim()
        for (att in msg.attachments.filter { it.kind == AttachmentKind.IMAGE }) {
            val encoded = LlmHttpFactory.readImageAsBase64WithMime(att) ?: continue
            add(buildJsonObject {
                put("type", JsonPrimitive("image"))
                put("source", buildJsonObject {
                    put("type", JsonPrimitive("base64"))
                    put("media_type", JsonPrimitive(encoded.mimeType))
                    put("data", JsonPrimitive(encoded.base64))
                })
            })
        }
        if (text.isNotEmpty()) {
            add(buildJsonObject {
                put("type", JsonPrimitive("text"))
                put("text", JsonPrimitive(text))
            })
        }
    }
}
