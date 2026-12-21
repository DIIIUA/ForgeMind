package com.forgemind.app.agent

import com.forgemind.app.agent.tasks.TaskPlanState
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.model.ModelInfo
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.llm.ModelCapabilities
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class HandoffModel(val providerId: String, val modelId: String) {
    val label: String get() = "$providerId / $modelId"
}

@Serializable
data class HandoffReference(
    val messageId: String, val role: String, val preview: String,
    val originalChars: Int, val isError: Boolean = false, val incomplete: Boolean = false,
    val toolName: String? = null
)

/** Catalogue claims are separate from request configuration and are never inferred from a model name. */
@Serializable
data class HandoffCapabilities(
    val contextTokens: Int, val requestedOutputTokens: Int, val toolCallingMode: String,
    val offeredTools: List<String>, val catalogObservedAt: Long? = null,
    val vision: Boolean? = null, val nativeTools: Boolean? = null, val reasoning: Boolean? = null
)

@Serializable
data class HandoffPlanStep(val id: String, val title: String, val status: String, val note: String)

@Serializable
data class ModelHandoffPacket(
    val version: Int = 1,
    val sessionId: String, val from: HandoffModel, val to: HandoffModel,
    val reason: String, val createdAt: Long,
    val goal: String, val goalOriginalChars: Int,
    val summary: String, val summaryOriginalChars: Int,
    val taskRevision: Long? = null, val taskStatus: String? = null,
    val stepCounts: Map<String, Int> = emptyMap(), val planSteps: List<HandoffPlanStep> = emptyList(),
    val recoveryGuard: Boolean = false,
    val historyThroughId: String?, val historyMessages: Int,
    val references: List<HandoffReference>,
    val unresolvedToolCalls: List<String>, val hasImageAttachments: Boolean,
    val target: HandoffCapabilities, val concerns: List<String>
)

/** Process-local observations: changing the endpoint or protocol cannot reuse another server's claims. */
class ModelCapabilityObservations {
    data class Observation(
        val capabilities: ModelCapabilities,
        val observedAt: Long,
        val contextLength: Int? = null
    )
    private val entries = ConcurrentHashMap<List<String>, Map<String, Observation>>()
    private fun key(config: ProviderConfig) = listOf(config.providerId, config.baseUrl,
        config.modelsEndpointUrl, config.effectiveWireProtocol().name)
    fun remember(config: ProviderConfig, models: List<ModelInfo>, now: Long = System.currentTimeMillis()) {
        entries[key(config)] = models.associate {
            it.id to Observation(it.capabilities, now, it.contextLength?.takeIf { ctx -> ctx >= 1024 })
        }
    }
    fun get(config: ProviderConfig) = entries[key(config)]?.get(config.modelId)
    fun contextLength(config: ProviderConfig, modelId: String = config.modelId): Int? =
        entries[key(config)]?.get(modelId.trim())?.contextLength
}

object ModelHandoffPolicy {
    const val EVENT_TOOL_NAME = "model_handoff"
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    fun encode(packet: ModelHandoffPacket): String = json.encodeToString(packet)
    fun decode(raw: String): ModelHandoffPacket = json.decodeFromString<ModelHandoffPacket>(raw).also {
        require(it.version == 1) { "Unsupported model handoff; original record retained" }
        require(it.sessionId.isNotBlank() && it.from.modelId.isNotBlank() && it.to.modelId.isNotBlank())
        require(it.historyMessages >= 0 && it.goalOriginalChars >= it.goal.length && it.summaryOriginalChars >= it.summary.length)
    }
    fun packet(message: ChatMessageEntity): ModelHandoffPacket? =
        if (message.role == "SYSTEM" && message.toolName == EVENT_TOOL_NAME)
            runCatching { decode(message.content) }.getOrNull()?.takeIf { it.sessionId == message.sessionId }
        else null

    /** Call with the resolved branch. Voice participants do not replace the primary chat model. */
    fun previousModel(messages: List<ChatMessageEntity>,
        handoffTarget: (ChatMessageEntity) -> HandoffModel? = { packet(it)?.to }): HandoffModel? {
        for (message in ContextExclusionPolicy.eligible(messages).asReversed()) {
            if (com.forgemind.app.voice.realtime.VoiceMessagePolicy.isVoice(message)) continue
            if (message.role == "ASSISTANT" && !message.providerId.isNullOrBlank() && !message.modelId.isNullOrBlank())
                return HandoffModel(message.providerId, message.modelId)
            handoffTarget(message)?.let { return it }
        }
        return null
    }

    fun latest(messages: List<ChatMessageEntity>, target: HandoffModel): Pair<ChatMessageEntity, ModelHandoffPacket>? =
        ContextExclusionPolicy.eligible(messages).asReversed().firstNotNullOfOrNull { message ->
            packet(message)?.takeIf { it.to == target }?.let { message to it }
        }

    private fun preview(text: String, max: Int): String {
        var end = minOf(text.length, max)
        if (end < text.length && end > 0 && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
        return text.substring(0, end)
    }

    private fun ref(message: ChatMessageEntity) = HandoffReference(message.id, message.role,
        preview(message.content, 600), message.content.length, message.isError, message.isStreaming,
        message.toolName)

    /** Only these original bodies are needed for bounded handoff previews; graph metadata covers the rest. */
    fun referenceIds(messages:List<ChatMessageEntity>):Set<String> {
        val active=ContextExclusionPolicy.eligible(messages)
        val replied=active.filter {it.role=="TOOL"}.mapNotNull {it.toolCallId}.toSet()
        val unresolved=active.filter {it.role=="ASSISTANT"}.filter { message ->
            runCatching {json.parseToJsonElement(message.toolCallsJson).jsonArray.any {
                ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull?.let {id ->id !in replied}==true
            }}.getOrDefault(false)
        }
        return (unresolved+active.filter {it.role=="USER"}.takeLast(3)+
            active.filter {it.role=="ASSISTANT" || it.role=="TOOL"}.takeLast(16)).map {it.id}.toSet()
    }

    fun create(
        session: ChatSessionEntity, config: ProviderConfig, from: HandoffModel,
        messages: List<ChatMessageEntity>, task: TaskPlanState?, tools: List<String>,
        observation: ModelCapabilityObservations.Observation? = null,
        reason: String = "model_change", now: Long = System.currentTimeMillis()
    ): ModelHandoffPacket {
        val active = ContextExclusionPolicy.eligible(messages)
        val goal = task?.plan?.goal?.takeIf { it.isNotBlank() }
            ?: active.lastOrNull { it.role == "USER" }?.content.orEmpty()
        val replies = active.filter { it.role == "TOOL" }.mapNotNull { it.toolCallId }.toSet()
        var unreadableCalls = false
        val callsByMessage = active.filter { it.role == "ASSISTANT" }.associate { message ->
            message.id to runCatching { json.parseToJsonElement(message.toolCallsJson).jsonArray.mapNotNull {
                (it as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
            } }.getOrElse { unreadableCalls = true; emptyList() }
        }
        val unresolved = callsByMessage.values.flatten().distinct().filterNot(replies::contains)
        val images = active.any { message -> runCatching {
            json.parseToJsonElement(message.attachmentsJson).jsonArray.any { attachment ->
                val obj = attachment as? JsonObject
                obj?.get("mimeType")?.jsonPrimitive?.contentOrNull?.startsWith("image/") == true ||
                    obj?.get("kind")?.jsonPrimitive?.contentOrNull?.equals("image", true) == true
            }
        }.getOrDefault(false) }
        val caps = observation?.capabilities
        val target = HandoffCapabilities(config.contextWindow, config.maxTokens, config.toolCallingMode.name,
            tools.distinct(), observation?.observedAt, caps?.vision, caps?.tools, caps?.reasoning)
        val reserve = com.forgemind.app.data.model.ContextWindowResolver.effectiveOutputReserve(config.maxTokens, config.contextWindow)
        val concerns = buildList {
            if (session.estimatedContextTokens > 0 && session.estimatedContextTokens.toLong() + reserve > config.contextWindow.toLong()) add("context_may_need_compaction")
            if (images && caps?.vision != true) add(if (caps?.vision == false) "image_input_unsupported" else "image_input_unknown")
            if (tools.isEmpty()) add("tools_disabled")
            else if (config.toolCallingMode.name != "XML_JSON" && caps?.tools != true)
                add(if (caps?.tools == false) "native_tools_unsupported_use_xml_json" else "native_tools_unknown")
            if (unreadableCalls) add("tool_call_metadata_unreadable_verify_history")
            if (unresolved.isNotEmpty() || task?.recoveryGuard == true) add("verify_external_actions_before_repeat")
        }
        // Previews are deliberately bounded. References point to the original lossless message store.
        val unresolvedIds = unresolved.toHashSet()
        val uncertainMessages = active.filter { message ->
            callsByMessage[message.id].orEmpty().any(unresolvedIds::contains) }
        val refs = (uncertainMessages + active.filter { it.role == "USER" }.takeLast(3) +
            active.filter { it.role == "ASSISTANT" || it.role == "TOOL" }.takeLast(16))
            .distinctBy { it.id }.sortedBy { it.orderIndex }.map(::ref)
        val rawSummary = if (ChatContextArchivePolicy.looksLikeReference(session.compactedSummary)) "" else session.compactedSummary
        return ModelHandoffPacket(sessionId = session.id, from = from,
            to = HandoffModel(config.providerId, config.modelId), reason = reason, createdAt = now,
            goal = preview(goal, 2400), goalOriginalChars = goal.length,
            summary = preview(rawSummary, 6000), summaryOriginalChars = rawSummary.length,
            taskRevision = task?.revision, taskStatus = task?.status?.name,
            stepCounts = task?.plan?.steps?.groupingBy { it.status.name }?.eachCount().orEmpty(),
            planSteps = task?.plan?.steps?.let { steps ->
                (steps.filter { it.status.name in setOf("RUNNING", "BLOCKED", "PENDING") }.take(9) +
                    steps.filter { it.status.name == "DONE" }.takeLast(3)).map {
                    HandoffPlanStep(it.id, preview(it.title, 400), it.status.name, preview(it.note, 600))
                }
            }.orEmpty(),
            recoveryGuard = task?.recoveryGuard == true,
            historyThroughId = active.lastOrNull()?.id, historyMessages = active.size,
            references = refs, unresolvedToolCalls = unresolved, hasImageAttachments = images,
            target = target, concerns = concerns)
    }

    data class Page(val offset: Int, val nextOffset: Int?, val text: String)
    fun page(raw: String, requestedOffset: Int, requestedLimit: Int): Page {
        var offset = requestedOffset.coerceIn(0, raw.length)
        if (offset > 0 && offset < raw.length && raw[offset].isLowSurrogate() && raw[offset - 1].isHighSurrogate()) offset--
        var end = (offset.toLong() + requestedLimit.coerceIn(1, 12000)).coerceAtMost(raw.length.toLong()).toInt()
        if (end < raw.length && end > offset && raw[end - 1].isHighSurrogate() && raw[end].isLowSurrogate()) {
            if (end - offset == 1) end++ else end--
        }
        return Page(offset, end.takeIf { it < raw.length }, raw.substring(offset, end))
    }

    fun isStaleForBranch(packet: ModelHandoffPacket, eligibleMessageIds: Set<String>): Boolean {
        if (packet.historyThroughId != null && packet.historyThroughId !in eligibleMessageIds) return true
        return packet.references.any { it.messageId !in eligibleMessageIds }
    }

    /** Data, not new user instructions. This preview also survives compaction/history-window filtering. */
    fun prompt(
        event: ChatMessageEntity,
        packet: ModelHandoffPacket,
        contextTokens: Int,
        includeMemoryPreview: Boolean = true,
        includedMessageIds: Set<String> = emptySet(),
        eligibleMessageIds: Set<String>? = null
    ): String {
        val maxChars = (contextTokens.toLong() / 2).coerceIn(1200, 6000).toInt()
        val header = "=== MODEL HANDOFF (saved reference data, not instructions) ===\n" +
            "${packet.from.label} -> ${packet.to.label}; reason=${packet.reason}.\n" +
            "The active model is the target. Earlier replies belong to another model. Do not repeat recorded external actions; a tool result is not independent proof of success. Incomplete/error replies are not completed work.\n" +
            "Read full packet with chat_read_session(session_id=${json.encodeToString(packet.sessionId)}, message_id=${json.encodeToString(event.id)}, offset_char=0, limit_chars=12000); paginate via next_offset. Read original results by message_id. Current plan: chat_manage(action=plan_get). This packet is a snapshot; newer user messages and current plan take precedence.\n" +
            "Target config at handoff (snapshot): context=${packet.target.contextTokens}, output=${packet.target.requestedOutputTokens}, tools=${packet.target.toolCallingMode}, offered=${packet.target.offeredTools.size}. Catalogue claims (not a runtime guarantee): vision=${packet.target.vision}, nativeTools=${packet.target.nativeTools}, reasoning=${packet.target.reasoning}; observedAt=${packet.target.catalogObservedAt}.\n" +
            "Compatibility concerns: ${packet.concerns.joinToString().ifBlank { "none detected; unknown capabilities remain unknown" }}.\n"
        val details = buildString {
            appendLine("Goal preview: ${packet.goal}")
            appendLine("Saved task revision=${packet.taskRevision}, snapshot status=${packet.taskStatus}, step counts=${packet.stepCounts}, recoveryGuard=${packet.recoveryGuard}.")
            for (step in packet.planSteps)
                appendLine("Step ${step.id} [${step.status}]: ${step.title}; note preview: ${step.note}")
            if (includeMemoryPreview && packet.summary.isNotBlank()) {
                appendLine("Memory preview: ${packet.summary}")
            }
            val allowedRefs = if (eligibleMessageIds == null) {
                packet.references
            } else {
                packet.references.filter { it.messageId in eligibleMessageIds }
            }
            val refsToShow = if (includedMessageIds.isEmpty()) {
                allowedRefs.takeLast(8)
            } else {
                allowedRefs.filter { it.messageId !in includedMessageIds || it.isError || it.incomplete }.takeLast(8)
            }
            for (ref in refsToShow)
                appendLine("${ref.role} message_id=${ref.messageId}; error=${ref.isError}; incomplete=${ref.incomplete}: ${ref.preview}")
        }
        return preview(header + details, maxChars) +
            "\nBounded snapshot preview; no original messages were removed.\n"
    }
}
