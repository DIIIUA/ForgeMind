package com.forgemind.app.ui.components

import com.forgemind.app.agent.AgentEngine
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.history.ChatLineagePolicy
import com.forgemind.app.data.model.BranchSwitchInfo
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.LlmRole
import com.forgemind.app.data.model.ToolCallInfo
import com.forgemind.app.data.model.ToolExecutionCard
import com.forgemind.app.llm.LlmHttpFactory
import kotlinx.serialization.encodeToString

/**
 * A single visible chat row after merging consecutive multi-step assistant turns
 * (e.g. `ASSISTANT(tool A) -> ASSISTANT(tool B) -> ASSISTANT(final answer)`) into one
 * unified assistant message that carries all executed commands beneath it.
 *
 * Underlying Room entities and API history remain untouched so LLM protocols,
 * branching, compaction, and exports keep exact turn-by-turn fidelity.
 */
data class ChatDisplayTurn(
    val stableKey: String,
    val messages: List<ChatMessageEntity>,
    val displayMessage: ChatMessageEntity,
    val preambleContent: String = ""
) {
    val leadMessage: ChatMessageEntity get() = messages.first()
    val tailMessage: ChatMessageEntity get() = messages.last()
    val messageIds: Set<String> = messages.mapTo(LinkedHashSet(messages.size)) { it.id }
    val isMergedTurn: Boolean get() = messages.size > 1

    fun containsMessageId(id: String?): Boolean = id != null && id in messageIds

    fun resolveBranchSwitch(switchByMessageId: Map<String, BranchSwitchInfo>): BranchSwitchInfo? {
        for (i in messages.indices) {
            switchByMessageId[messages[i].id]?.takeIf { it.totalCount > 1 }?.let { return it }
        }
        return switchByMessageId[tailMessage.id] ?: switchByMessageId[leadMessage.id]
    }
}

object AssistantTurnGrouping {

    fun group(
        visibleMessages: List<ChatMessageEntity>,
        switchByMessageId: Map<String, BranchSwitchInfo> = emptyMap()
    ): List<ChatDisplayTurn> {
        if (visibleMessages.isEmpty()) return emptyList()
        val out = ArrayList<ChatDisplayTurn>(visibleMessages.size)
        var i = 0
        while (i < visibleMessages.size) {
            val first = visibleMessages[i]
            if (!isGroupableAssistant(first)) {
                out += ChatDisplayTurn(
                    stableKey = first.id,
                    messages = listOf(first),
                    displayMessage = first
                )
                i++
                continue
            }
            val bucket = mutableListOf(first)
            var j = i + 1
            while (j < visibleMessages.size) {
                val next = visibleMessages[j]
                if (!canMergeIntoTurn(bucket, next, switchByMessageId)) break
                bucket += next
                j++
            }
            out += buildTurn(bucket)
            i = j
        }
        return out
    }

    private fun isGroupableAssistant(msg: ChatMessageEntity): Boolean {
        if (msg.role != LlmRole.ASSISTANT.name) return false
        if (com.forgemind.app.voice.realtime.VoiceMessagePolicy.isVoice(msg)) return false
        if (ChatLineagePolicy.parseHandoffCard(msg) != null) return false
        return true
    }

    private fun canMergeIntoTurn(
        currentBucket: List<ChatMessageEntity>,
        candidate: ChatMessageEntity,
        switchByMessageId: Map<String, BranchSwitchInfo>
    ): Boolean {
        if (!isGroupableAssistant(candidate)) return false
        val first = currentBucket.first()
        if (candidate.providerId != first.providerId || candidate.modelId != first.modelId) return false
        if (candidate.excludedFromContext != first.excludedFromContext) return false
        // If the candidate itself starts an explicit mid-turn branch split, keep it independently switchable.
        val candidateBranch = switchByMessageId[candidate.id]
        if (candidateBranch != null && candidateBranch.totalCount > 1) return false
        return true
    }

    private fun buildTurn(bucket: List<ChatMessageEntity>): ChatDisplayTurn {
        val first = bucket.first()
        if (bucket.size == 1) {
            return ChatDisplayTurn(
                stableKey = first.id,
                messages = bucket,
                displayMessage = first
            )
        }
        val last = bucket.last()

        // Merge tool execution cards in chronological order across all steps of the turn.
        val mergedCards = mutableListOf<ToolExecutionCard>()
        val cardIndexById = HashMap<String, Int>()
        for (msg in bucket) {
            if (msg.toolCardsJson.isBlank() || msg.toolCardsJson == "[]") continue
            val parsed = runCatching {
                LlmHttpFactory.json.decodeFromString<List<ToolExecutionCard>>(msg.toolCardsJson)
            }.getOrDefault(emptyList())
            for (card in parsed) {
                val existingIdx = card.callId.takeIf { it.isNotBlank() }?.let { cardIndexById[it] }
                if (existingIdx != null) {
                    mergedCards[existingIdx] = card
                } else {
                    if (card.callId.isNotBlank()) cardIndexById[card.callId] = mergedCards.size
                    mergedCards += card
                }
            }
        }

        // Merge tool calls so downstream checks (e.g., canEdit) reflect that tools ran in this turn.
        val mergedCalls = mutableListOf<ToolCallInfo>()
        val seenCallIds = HashSet<String>()
        for (msg in bucket) {
            if (msg.toolCallsJson.isBlank() || msg.toolCallsJson == "[]") continue
            val parsed = runCatching {
                LlmHttpFactory.json.decodeFromString<List<ToolCallInfo>>(msg.toolCallsJson)
            }.getOrDefault(emptyList())
            for (call in parsed) {
                if (call.id.isBlank() || seenCallIds.add(call.id)) {
                    mergedCalls += call
                }
            }
        }

        // Merge attachments across all steps (deduplicated by id).
        val mergedAttachments = mutableListOf<ChatAttachment>()
        val seenAttIds = HashSet<String>()
        for (msg in bucket) {
            if (msg.attachmentsJson.isBlank() || msg.attachmentsJson == "[]") continue
            val parsed = runCatching {
                LlmHttpFactory.json.decodeFromString<List<ChatAttachment>>(msg.attachmentsJson)
            }.getOrDefault(emptyList())
            for (att in parsed) {
                if (att.id.isBlank() || seenAttIds.add(att.id)) {
                    mergedAttachments += att
                }
            }
        }

        // Combine thinking blocks across all steps.
        val mergedThinking = bucket
            .map { it.thinking.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString("\n\n---\n\n")

        // Combine text segments. When the terminal step is an error, keep earlier step prose in
        // `preambleContent` so both the progress narration and the error card render cleanly.
        val preambleParts = if (last.isError) {
            bucket.dropLast(1)
                .map { it.content.trim() }
                .filter { it.isNotEmpty() && it != AgentEngine.STOPPED_BEFORE_ANSWER }
                .distinct()
        } else {
            emptyList()
        }
        val mergedContent = if (last.isError) {
            last.content
        } else {
            val parts = bucket
                .map { it.content.trim() }
                .filter { it.isNotEmpty() }
            val nonStub = parts.filterNot { it == AgentEngine.STOPPED_BEFORE_ANSWER }
            val chosen = if (nonStub.isNotEmpty()) nonStub else parts
            chosen.distinct().joinToString("\n\n")
        }

        val lastPromptTokens = bucket.lastOrNull { it.promptTokens > 0 }?.promptTokens ?: 0
        val totalCompletionTokens = bucket.sumOf { it.completionTokens.coerceAtLeast(0) }
        val resolvedModelId = bucket.lastOrNull { !it.modelId.isNullOrBlank() }?.modelId
        val resolvedProviderId = bucket.lastOrNull { !it.providerId.isNullOrBlank() }?.providerId
        val resolvedAssistantId = bucket.lastOrNull { !it.assistantId.isNullOrBlank() }?.assistantId

        val synthetic = last.copy(
            id = first.id,
            orderIndex = first.orderIndex,
            createdAt = first.createdAt,
            content = mergedContent,
            thinking = mergedThinking,
            toolCallsJson = if (mergedCalls.isEmpty()) "[]" else LlmHttpFactory.json.encodeToString(mergedCalls),
            toolCardsJson = if (mergedCards.isEmpty()) "[]" else LlmHttpFactory.json.encodeToString(mergedCards),
            attachmentsJson = if (mergedAttachments.isEmpty()) "[]" else LlmHttpFactory.json.encodeToString(mergedAttachments),
            isStreaming = bucket.any { it.isStreaming },
            isError = last.isError,
            providerId = resolvedProviderId,
            modelId = resolvedModelId,
            assistantId = resolvedAssistantId,
            promptTokens = lastPromptTokens,
            completionTokens = totalCompletionTokens
        )
        return ChatDisplayTurn(
            stableKey = first.id,
            messages = bucket,
            displayMessage = synthetic,
            preambleContent = preambleParts.joinToString("\n\n")
        )
    }
}
