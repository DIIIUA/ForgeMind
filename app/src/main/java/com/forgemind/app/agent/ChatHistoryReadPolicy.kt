package com.forgemind.app.agent

import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import kotlinx.serialization.json.*

/** Tool pagination is a view of originals, independent of the model's current context window. */
object ChatHistoryReadPolicy {
    fun target(explicitId: String?, callingSessionId: String): String {
        val requested = explicitId?.trim().orEmpty()
        val result = if (requested.isEmpty() || requested == "current") callingSessionId else requested
        require(result.isNotBlank()) { "No calling chat context. Supply session_id explicitly; no other chat was selected." }
        return result
    }

    data class Slice(val offset: Int, val text: String, val next: Int?)
    fun slice(text: String, offset: Int, maximum: Int): Slice {
        require(offset in 0..text.length) { "offset_char is outside the original text (0..${text.length})" }
        var start = offset
        if (start > 0 && start < text.length && text[start].isLowSurrogate() && text[start-1].isHighSurrogate()) start--
        var end = (start.toLong() + maximum.coerceIn(2, 12000)).coerceAtMost(text.length.toLong()).toInt()
        if (end < text.length && text[end-1].isHighSurrogate() && text[end].isLowSurrogate()) end--
        return Slice(start, text.substring(start,end), end.takeIf { it < text.length })
    }

    fun read(session: ChatSessionEntity, originals: List<ChatMessageEntity>, callingSessionId: String,
        messageId: String? = null, field: String = "content", offsetMessages: Int = 0,
        offsetChar: Int = 0, limitMessages: Int = 20, limitChars: Int = 12000,
        allBranches: Boolean = false): JsonObject {
        require(field in setOf("content", "thinking", "summary","tool_cards","tool_calls","attachments")) { "field: content | thinking | summary | tool_cards | tool_calls | attachments" }
        require(offsetMessages >= 0) { "offset_messages must not be negative" }
        if (field == "summary") {
            require(messageId.isNullOrBlank()) { "summary belongs to a chat; omit message_id" }
            val part = slice(session.compactedSummary,offsetChar,limitChars)
            return buildJsonObject {
                put("session_id",session.id);put("current_session_id",callingSessionId);put("field","summary")
                put("total_chars",session.compactedSummary.length);put("offset_char",part.offset)
                put("content",part.text);put("next_offset_char",part.next?.let(::JsonPrimitive) ?: JsonNull)
                put("next_cursor",part.next?.let { next -> buildJsonObject {
                    put("session_id",session.id);put("field","summary");put("offset_char",next)
                } } ?: JsonNull)
                put("compacted_up_to_order",session.compactedUpToOrder)
                put("original_messages_deleted",false)
            }
        }
        val owned = originals.filter { it.sessionId == session.id }
        val branch = if (allBranches) owned else com.forgemind.app.data.model.ConversationBranching.resolve(
            owned,session.branchSelectionsJson).activeMessages
        val messages = branch.filter { it.role != "SYSTEM" }
        val exact = messageId?.takeIf { it.isNotBlank() }?.let { id ->
            // Exact IDs read the original even when it is a non-selected branch. Never another chat.
            owned.firstOrNull { it.id == id } ?: error("Message '$id' was not found in chat '${session.id}'")
        }
        val selected = if (exact == null) messages else listOf(exact)
        val startMessage = if (exact != null) 0 else offsetMessages
        require(startMessage in 0..selected.size) { "offset_messages is outside this chat (0..${selected.size})" }
        val rows = mutableListOf<JsonObject>()
        var index = startMessage
        var remaining = limitChars.coerceIn(2,12000)
        var nextMessage: Int? = null
        var nextChar: Int? = null
        while (index < selected.size && rows.size < limitMessages.coerceIn(1,60) && remaining >= 2) {
            val message = selected[index]
            val full = when(field) {
                "thinking" -> message.thinking
                "tool_cards" -> message.toolCardsJson
                "tool_calls" -> message.toolCallsJson
                "attachments" -> message.attachmentsJson
                else -> message.content
            }
            val part = slice(full,if (index == startMessage) offsetChar else 0,remaining)
            rows += buildJsonObject {
                put("id",message.id);put("message_id",message.id);put("session_id",message.sessionId)
                put("order_index",message.orderIndex);put("role",message.role)
                put("parent_message_id",message.parentMessageId?.let(::JsonPrimitive) ?: JsonNull)
                put("field",field);put("content",part.text);put("total_chars",full.length)
                put("offset_char",part.offset);put("next_offset_char",part.next?.let(::JsonPrimitive) ?: JsonNull)
                put("content_chars",message.content.length);put("thinking_chars",message.thinking.length)
                put("is_streaming",message.isStreaming);put("is_error",message.isError)
                put("excluded_from_context",message.excludedFromContext)
            }
            remaining -= part.text.length
            if (part.next != null) { nextMessage = index; nextChar = part.next; break }
            index++
        }
        if (nextMessage == null && index < selected.size) { nextMessage = index; nextChar = 0 }
        return buildJsonObject {
            put("session_id",session.id);put("title",session.title);put("current_session_id",callingSessionId)
            put("branch",if (exact != null) "exact_message" else if (allBranches) "all" else "active")
            put("total_messages",messages.size);put("stored_messages",owned.size)
            put("returned_messages",rows.size);put("field",field);put("offset_messages",startMessage)
            put("messages",JsonArray(rows));put("has_more",nextMessage != null)
            put("next_cursor",if (nextMessage == null) JsonNull else buildJsonObject {
                put("session_id",session.id)
                if (exact != null) put("message_id",exact.id) else put("offset_messages",nextMessage!!)
                put("offset_char",nextChar!!);put("field",field);put("all_branches",allBranches)
            })
            put("summary_chars",session.compactedSummary.length)
            put("summary_hint","Read field=summary for the full compression summary; original messages remain available")
            if (rows.isEmpty()) put("empty_reason",if (startMessage == 0) "No non-system messages in the selected branch" else "End of this chat; restart with offset_messages=0")
            put("usage","This is a JSON object with messages[], not a string. Pass next_cursor fields back unchanged. thinking/tool_cards/tool_calls/attachments read the original saved string. Offsets are UTF-16 code units. Draft cards are data and were not executed.")
        }
    }
}
