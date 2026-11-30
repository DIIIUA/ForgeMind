package com.forgemind.app.data.archive

import com.forgemind.app.agent.team.AgentTeamPolicy
import com.forgemind.app.agent.team.AgentTeamRecord
import com.forgemind.app.data.db.ChatFolderEntity
import com.forgemind.app.data.db.ChatMessageEntity

/** Descendants only: exporting one child never pulls its parent, siblings or their memories. */
object ArchiveSelection {
    fun record(row: ChatMessageEntity): AgentTeamRecord? {
        if (row.role != "SYSTEM" || row.toolName != AgentTeamPolicy.RECORD_TOOL) return null
        val record = runCatching { AgentTeamPolicy.json.decodeFromString<AgentTeamRecord>(row.content) }.getOrNull()
            ?: return null
        return record.takeIf { AgentTeamPolicy.validLink(it, row.id, row.sessionId, row.toolCallId) }
    }

    fun descendants(requested: Set<String>, sessions: Set<String>, metadata: List<ChatMessageEntity>,
                    messageOwner: (String) -> Pair<String, String>?): Set<String> {
        val edges = metadata.mapNotNull(::record).filter {
            it.parentSessionId in sessions && it.childSessionId in sessions &&
                messageOwner(it.parentMessageId) == (it.parentSessionId to "ASSISTANT")
        }.groupBy { it.parentSessionId }
        return descendantsFromEdges(requested,sessions,edges.mapValues { (_,rows)->rows.mapTo(mutableSetOf()){it.childSessionId} })
    }

    /** Callers validate link ownership before reducing records to ID-only edges. */
    fun descendantsFromEdges(requested:Set<String>,sessions:Set<String>,edges:Map<String,Set<String>>):Set<String> {
        val selected = requested.intersect(sessions).toMutableSet()
        val pending = ArrayDeque(selected)
        while (pending.isNotEmpty()) {
            edges[pending.removeFirst()].orEmpty().forEach {
                if (it in sessions && selected.add(it)) pending.addLast(it)
            }
        }
        return selected
    }

    fun folders(all: List<ChatFolderEntity>, used: Set<String>): List<ChatFolderEntity> {
        val byId = all.associateBy { it.id }
        val selected = mutableSetOf<String>()
        for (id in used) {
            var current: String? = id
            while (current != null && selected.add(current)) current = byId[current]?.parentId
        }
        return all.filter { it.id in selected }
    }
}
