package com.forgemind.app.agent

import com.forgemind.app.data.db.ChatMessageEntity

data class ContextHistorySelection(
    val messages: List<ChatMessageEntity>,
    val omittedMessages: Int,
    val foldedToolResults: Int,
    val sourceMessages: List<ChatMessageEntity> = messages
)

/** A request-only view. Originals, branches and tool call IDs are never edited. */
object ContextHistoryPolicy {
    fun select(
        messages: List<ChatMessageEntity>,
        limit: Int,
        foldOldTools: Boolean,
        keepRecentTools: Int
    ): ContextHistorySelection {
        // Bookkeeping rows are graph parents, but consume no model history slots.
        val source = messages.filterNot { it.role == "SYSTEM" && it.toolName in ModelFallbackSequence.NON_PROMPT_EVENT_TOOL_NAMES }
        // Anchor the cutoff to the latest user turn. Tool results grow after that fixed boundary;
        // a small history limit must not keep shifting the prefix while the same agent turn runs.
        val lastUser = source.indexOfLast { it.role == "USER" }
        val anchor = if(lastUser >= 0) lastUser + 1 else source.size
        var start = if (limit <= 0) 0 else (anchor - limit.coerceIn(1,10000)).coerceAtLeast(0)
        // A tool reply must keep its assistant tool_call batch.
        while (start > 0 && start < source.size && source[start].role == "TOOL") start--
        val selected = source.drop(start)
        val retainedIds = selected.filter { it.role == "TOOL" }.takeLast(keepRecentTools.coerceIn(1, 100)).map { it.id }.toSet()
        var folded = 0
        val result = selected.map { message ->
            if (!foldOldTools || message.role != "TOOL" || message.id in retainedIds || message.content.length <= 2400) message
            else {
                folded++
                message.copy(content = buildString {
                    appendLine("[Earlier tool output shortened for this request; ${message.content.length} characters remain in saved history.]")
                    appendLine(message.content.take(700))
                    appendLine("\n[...]")
                    appendLine(message.content.takeLast(700))
                    append("Read original with chat_read_session(session_id=\"${message.sessionId}\", message_id=\"${message.id}\", offset_char=0, limit_chars=12000).")
                })
            }
        }
        return ContextHistorySelection(result, start, folded,source)
    }

    fun effectiveLimit(chatLimit: Int, providerLimit: Int): Int =
        (if (chatLimit < 0) providerLimit else chatLimit).coerceIn(0, 10_000)
}
