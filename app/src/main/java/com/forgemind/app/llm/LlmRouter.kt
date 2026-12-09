package com.forgemind.app.llm

import com.forgemind.app.data.model.LlmRole
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.WireProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class ConnectionTestResult(
    val success: Boolean,
    val latencyMs: Long,
    val replyPreview: String = "",
    val errorMessage: String = ""
)

class LlmRouter(
    private val openAiClient: OpenAiCompatibleClient = OpenAiCompatibleClient(),
    private val openAiResponsesClient: OpenAiResponsesClient = OpenAiResponsesClient(),
    private val anthropicClient: AnthropicClient = AnthropicClient(),
    private val geminiClient: GeminiClient = GeminiClient(),
    private val ollamaClient: OllamaNativeClient = OllamaNativeClient(),
    private val diagnostics: RequestDiagnosticsHub? = null,
    private val usageRecorder: UsageRecorder? = null,
    private val isLocalOnlyMode: () -> Boolean = { false }
) {
    fun streamChat(
        config: ProviderConfig,
        messages: List<LlmWireMessage>,
        tools: List<LlmToolSpec>,
        sessionId: String = "",
        purpose: String = "chat",
        messageId: String = "",
        rootSessionId: String = "",
        turnId: String = ""
    ): Flow<LlmStreamEvent> = budgetedModelRequest {
        if (isLocalOnlyMode() && !ProviderLocalityPolicy.isLocalOrPrivate(config)) {
            return@budgetedModelRequest kotlinx.coroutines.flow.flowOf(
                LlmStreamEvent.Error(
                    message = ProviderLocalityPolicy.blockedByLocalOnlyMessage(config),
                    retryable = false
                )
            )
        }
        val textMode = config.toolCallingMode == com.forgemind.app.data.model.ToolCallingMode.XML_JSON
        val wireMessages = if (textMode && tools.isNotEmpty())
            LlmHttpFactory.downgradeWireMessagesForTextTools(messages, tools) else messages
        val wireTools = if (textMode) emptyList() else tools
        val upstream = when (config.effectiveWireProtocol()) {
            WireProtocol.OPENAI_COMPAT -> openAiClient.streamChat(config, wireMessages, wireTools)
            WireProtocol.OPENAI_RESPONSES -> openAiResponsesClient.streamChat(config, wireMessages, wireTools)
            WireProtocol.ANTHROPIC -> anthropicClient.streamChat(config, wireMessages, wireTools)
            WireProtocol.GEMINI -> geminiClient.streamChat(config, wireMessages, wireTools)
            WireProtocol.OLLAMA_NATIVE -> ollamaClient.streamChat(config, wireMessages, wireTools)
        }
        val safe = upstream
            .map { event ->
                if (event is LlmStreamEvent.Error) event.copy(message = ProviderProxyPolicy.redact(config.proxy, event.message)) else event
            }
            .catch { failure ->
                if (failure is CancellationException) throw failure
                val msg = ProviderProxyPolicy.redact(config.proxy, failure.message ?: failure::class.java.simpleName)
                emit(LlmStreamEvent.Error(msg, retryable = TransportRecoveryPolicy.transientException(failure)))
            }
        val hub = diagnostics
        if (hub == null && usageRecorder == null) {
            if (sessionId.isBlank()) return@budgetedModelRequest safe
            return@budgetedModelRequest channelFlow {
                withContext(RequestSessionContext(sessionId)) {
                    safe.collect { send(it) }
                }
            }
        }
        channelFlow {
            val owner = sessionId.ifBlank { kotlinx.coroutines.currentCoroutineContext()[RequestSessionContext]?.sessionId.orEmpty() }
            val inherited=kotlinx.coroutines.currentCoroutineContext()[UsageOwnerContext]
            val meter=usageRecorder?.let { UsageRequestBinding(it,config,owner,
                rootSessionId.ifBlank { inherited?.rootSessionId ?: owner },messageId,
                turnId.ifBlank { inherited?.turnId ?: java.util.UUID.randomUUID().toString() },purpose,
                (wireMessages.sumOf { m -> m.content.length.toLong()+m.toolCalls.sumOf { t -> t.argumentsJson.length.toLong() } }+
                    wireTools.sumOf { t -> t.description.length.toLong()+t.parametersSchema.toString().length })/3) }
            val trace = hub?.let { RequestBinding(it, RequestLabels(config), owner, purpose) }
            val sessionCtx = if (owner.isNotBlank()) RequestSessionContext(owner) else kotlin.coroutines.EmptyCoroutineContext
            withContext(sessionCtx + RequestDiagnostics.binding.asContextElement(trace)+ModelUsageTracking.binding.asContextElement(meter)) {
                safe.collect { send(it) }
            }
        }
    }

    suspend fun completeOnce(
        config: ProviderConfig,
        systemPrompt: String,
        userPrompt: String,
        allowPartial: Boolean = true,
        purpose: String = "auxiliary"
    ): Result<String> {
        val msgs = listOf(
            LlmWireMessage(role = LlmRole.SYSTEM, content = systemPrompt),
            LlmWireMessage(role = LlmRole.USER, content = userPrompt)
        )
        var mode=AuxiliaryCompletionPolicy.Reasoning.DISABLED
        val visited=mutableSetOf<AuxiliaryCompletionPolicy.Reasoning>()
        while(true) {
            visited+=mode
            val sb=StringBuilder();var failure:LlmStreamEvent.Error?=null
            var finishReason="";var hadReasoning=false
            val request=AuxiliaryCompletionPolicy.request(config,purpose,mode)
            streamChat(request,msgs,emptyList(),purpose=purpose).collect {event ->
                when(event) {
                    is LlmStreamEvent.TextDelta -> sb.append(event.text)
                    is LlmStreamEvent.ThinkingDelta -> if(event.text.isNotEmpty()) hadReasoning=true
                    is LlmStreamEvent.Done -> finishReason=event.finishReason
                    is LlmStreamEvent.Error -> failure=event
                    else -> Unit
                }
            }
            val result=AuxiliaryCompletionPolicy.result(sb.toString(),finishReason,hadReasoning,failure,allowPartial)
            if(result.isSuccess) return result
            mode=AuxiliaryCompletionPolicy.nextMode(purpose,config,mode,result.exceptionOrNull(),visited) ?: return result
        }
    }

    suspend fun testConnection(config: ProviderConfig): ConnectionTestResult {
        val t0 = System.currentTimeMillis()
        val hdrCheck = CustomHeadersParser.parse(config.customHeadersJson)
        if (!hdrCheck.isValid) {
            return ConnectionTestResult(
                success = false,
                latencyMs = (System.currentTimeMillis() - t0).coerceAtLeast(1L),
                errorMessage = "Custom Headers JSON error: ${hdrCheck.error}"
            )
        }
        val sb = StringBuilder()
        val thinkSb = StringBuilder()
        var errMsg: String? = null
        var sawDone = false
        val probeMaxTokens = if (LlmHttpFactory.isOpenAiReasoningModel(config.modelId) ||
            config.modelId.contains("2.5") || config.modelId.contains("gemini-3", ignoreCase = true) ||
            LlmHttpFactory.isDeepSeekReasoningModel(config.modelId)
        ) 256 else 64
        val probeCfg = config.copy(
            enableThinking = false,
            maxTokens = probeMaxTokens,
            readTimeoutSec = config.readTimeoutSec.coerceIn(15, 45)
        )
        val msgs = listOf(
            LlmWireMessage(role = LlmRole.USER, content = "Reply with OK.")
        )
        try {
            streamChat(probeCfg, msgs, emptyList(), purpose = "connection_test").collect { ev ->
                when (ev) {
                    is LlmStreamEvent.TextDelta -> if (sb.length < 160) sb.append(ev.text)
                    is LlmStreamEvent.ThinkingDelta -> if (thinkSb.length < 160) thinkSb.append(ev.text)
                    is LlmStreamEvent.Done -> sawDone = true
                    is LlmStreamEvent.Error -> errMsg = ev.message
                    else -> Unit
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            errMsg = ProviderProxyPolicy.redact(config.proxy, e.message ?: e::class.java.simpleName)
        }
        val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
        val preview = sb.toString().trim().ifBlank { thinkSb.toString().trim() }
            .replace('\n', ' ')
            .take(90)
        return if ((errMsg != null && preview.isEmpty()) || (!sawDone && preview.isEmpty())) {
            ConnectionTestResult(
                success = false,
                latencyMs = elapsed,
                errorMessage = (errMsg ?: "Empty response stream from server.").take(260)
            )
        } else {
            ConnectionTestResult(
                success = true,
                latencyMs = elapsed,
                replyPreview = preview.ifBlank { config.modelId }
            )
        }
    }
}
