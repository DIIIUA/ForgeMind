package com.forgemind.app.agent

import com.forgemind.app.data.db.ChatMessageEntity
import kotlinx.serialization.json.*

/** Exclusion changes request history only. Resolve branch parents before applying this view. */
object ContextExclusionPolicy {
    private val json = Json { ignoreUnknownKeys = true }
    private fun calls(message: ChatMessageEntity): Set<String> = runCatching {
        json.parseToJsonElement(message.toolCallsJson).jsonArray.mapNotNull {
            it.jsonObject["id"]?.jsonPrimitive?.contentOrNull
        }.toSet()
    }.getOrDefault(emptySet())

    fun eligible(messages: List<ChatMessageEntity>): List<ChatMessageEntity> {
        val omitted = messages.filter { it.excludedFromContext }.map { it.id }.toMutableSet()
        val repliesByCall = messages.filter { it.role == "TOOL" }.groupBy { it.toolCallId }
        // A tool-call batch and its results are indivisible even for imported/malformed flags.
        messages.filter { it.role == "ASSISTANT" }.forEach { assistant ->
            val ids = calls(assistant)
            if (ids.isNotEmpty()) {
                val replies = ids.flatMap { repliesByCall[it].orEmpty() }
                if (assistant.id in omitted || replies.any { it.id in omitted }) {
                    omitted += assistant.id
                    omitted += replies.map { it.id }
                }
            }
        }
        return messages.filterNot { it.id in omitted }
    }

    fun affected(messages: List<ChatMessageEntity>, messageId: String, wholeTurn: Boolean): Set<String> {
        val index = messages.indexOfFirst { it.id == messageId }
        require(index >= 0) { "Сообщение больше не находится в активной ветке" }
        if (!wholeTurn) return setOf(messageId)
        val start = (index downTo 0).firstOrNull { messages[it].role == "USER" } ?: index
        val end = (index + 1 until messages.size).firstOrNull { messages[it].role == "USER" } ?: messages.size
        return messages.subList(start, end).map { it.id }.toSet()
    }

    /**
     * Resolves message IDs affected by excluding/restoring a visual chat bubble.
     * For a merged multi-step assistant bubble (`targetIds`), includes all assistant steps
     * in that bubble plus their paired TOOL replies so partial tool steps never leak into
     * wire history or ModelHandoff packets.
     */
    fun affectedGroup(
        messages: List<ChatMessageEntity>,
        targetIds: Set<String>,
        anchorId: String,
        wholeTurn: Boolean
    ): Set<String> {
        if (wholeTurn) return affected(messages, anchorId, wholeTurn = true)
        val seed = targetIds.ifEmpty { setOf(anchorId) }
        val inBranch = messages.filter { it.id in seed }
        require(inBranch.isNotEmpty()) { "Сообщение больше не находится в активной ветке" }
        val result = inBranch.mapTo(LinkedHashSet()) { it.id }
        val repliesByCall = messages.filter { it.role == "TOOL" }.groupBy { it.toolCallId }
        inBranch.filter { it.role == "ASSISTANT" }.forEach { assistant ->
            calls(assistant).forEach { callId ->
                repliesByCall[callId].orEmpty().forEach { result += it.id }
            }
        }
        return result
    }
}
