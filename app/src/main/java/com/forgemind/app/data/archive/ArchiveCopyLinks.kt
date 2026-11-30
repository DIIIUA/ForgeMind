package com.forgemind.app.data.archive

import com.forgemind.app.data.db.ChatMessageEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Citation aliases belong to one copied source message, never to subsequent generated answers. */
@Serializable
data class ArchiveCitationLinks(val version: Int = 1, val sessionId: String,
    val byMessage: Map<String, Map<String, String>> = emptyMap())

object ArchiveCopyLinks {
    const val TOOL = "archive_copy_links"
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    fun rowId(session: String) = "archive-copy:$session"
    fun decode(row: ChatMessageEntity): ArchiveCitationLinks? {
        if (row.role != "SYSTEM" || row.toolName != TOOL || row.id != rowId(row.sessionId) ||
            row.parentMessageId != "archive-copy-detached:${row.sessionId}") return null
        return runCatching { json.decodeFromString<ArchiveCitationLinks>(row.content) }.getOrNull()?.takeIf {
            it.version == 1 && it.sessionId == row.sessionId && it.byMessage.keys.none(String::isBlank) &&
                it.byMessage.values.all { aliases -> aliases.all { (old, target) ->
                    old.matches(Regex("[a-f0-9]{32}")) && target.matches(Regex("[a-f0-9]{32}"))
                } }
        }
    }
    fun row(links: ArchiveCitationLinks, order: Int, createdAt: Long) = ChatMessageEntity(
        id = rowId(links.sessionId), sessionId = links.sessionId, orderIndex = order, role = "SYSTEM",
        content = json.encodeToString(links), toolName = TOOL,
        // An orphan branch makes bookkeeping invisible to active conversation resolution.
        parentMessageId = "archive-copy-detached:${links.sessionId}", createdAt = createdAt)

    fun resolve(row: ChatMessageEntity?, source: ChatMessageEntity?, sessionId: String, documentId: String): String {
        require(source != null && source.sessionId == sessionId && source.toolName != TOOL) {
            "source_message_id must identify an existing message of this chat"
        }
        val links = row?.let(::decode)?.takeIf { it.sessionId == sessionId } ?: return documentId
        return links.byMessage[source.id]?.get(documentId) ?: documentId
    }
}
