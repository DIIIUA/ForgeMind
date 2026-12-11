package com.forgemind.app.data.history

import com.forgemind.app.agent.team.AgentTeamPolicy
import com.forgemind.app.agent.team.AgentTeamRecord
import com.forgemind.app.agent.team.GroupConversationPolicy
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.db.ForgeMindDatabase
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class ChatRelationKind {
    FRAGMENT_BRANCH,
    GROUP_PARTICIPANT,
    TEAM_COMPARISON,
    PROJECT_CONTINUE
}

@Serializable
data class ChatOriginMeta(
    val version: Int = 1,
    val kind: String = ChatRelationKind.FRAGMENT_BRANCH.name,
    val parentSessionId: String,
    val parentTitleSnapshot: String = "",
    val sourceMessageId: String? = null,
    val sourceExcerptPreview: String = "",
    val createdAt: Long = 0L,
    val mergedIntoSessionId: String? = null,
    val mergedAt: Long? = null,
    val mode: String = "full"
) {
    fun relationKind(): ChatRelationKind =
        runCatching { ChatRelationKind.valueOf(kind) }.getOrDefault(ChatRelationKind.FRAGMENT_BRANCH)
}

data class HandoffCardMeta(
    val isMerge: Boolean,
    val isContinue: Boolean,
    val sourceSessionId: String?,
    val sourceTitle: String,
    val modeLabel: String,
    val body: String
)

data class ChatSessionLineage(
    val sessionId: String,
    val parentSessionId: String? = null,
    val parentTitleFallback: String = "",
    val relationKind: ChatRelationKind? = null,
    val roleLabel: String = "",
    val sourceMessageId: String? = null,
    val excerptPreview: String = "",
    val mergedIntoSessionId: String? = null,
    val mergedAt: Long? = null,
    val internalForkCount: Int = 0,
    val groupParticipantCount: Int = 0,
    val groupEnabled: Boolean = false,
    val childSessionIds: List<String> = emptyList()
)

data class ChatLineageGraph(
    val bySessionId: Map<String, ChatSessionLineage> = emptyMap(),
    val childrenByParent: Map<String, List<String>> = emptyMap()
) {
    fun childrenOf(sessionId: String): List<String> = childrenByParent[sessionId].orEmpty()
    fun lineageOf(sessionId: String): ChatSessionLineage? = bySessionId[sessionId]

    /** Walks parentSessionId links upward (cycle-safe) to find the root/main chat of this tree. */
    fun rootOf(sessionId: String): String {
        var cur = sessionId
        val visited = hashSetOf(cur)
        while (true) {
            val parent = bySessionId[cur]?.parentSessionId?.takeIf { it.isNotBlank() } ?: return cur
            if (!visited.add(parent)) return cur
            cur = parent
        }
    }

    /** Returns all direct and nested child sessions (branches, created sub-chats, team/group children). */
    fun descendantsOf(sessionId: String): Set<String> {
        val out = linkedSetOf<String>()
        val queue = ArrayDeque(childrenOf(sessionId))
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            if (id != sessionId && out.add(id)) {
                childrenOf(id).forEach { queue.addLast(it) }
            }
        }
        return out
    }

    /** Returns the whole tree containing [sessionId]: root/main chat + all branches, children, and siblings. */
    fun familyOf(sessionId: String): Set<String> {
        val root = rootOf(sessionId)
        val out = linkedSetOf(root)
        out.addAll(descendantsOf(root))
        out.add(sessionId)
        return out
    }

    /** True when [a] and [b] belong to the same main-chat / branch / child / sibling family. */
    fun areInSameFamily(a: String, b: String): Boolean = a == b || rootOf(a) == rootOf(b)

    fun hasBranchActivity(sessionId: String): Boolean {
        val item = bySessionId[sessionId] ?: return false
        return item.parentSessionId != null ||
            item.childSessionIds.isNotEmpty() ||
            item.internalForkCount > 0 ||
            item.groupParticipantCount > 0 ||
            item.mergedIntoSessionId != null
    }
}

object ChatLineagePolicy {
    const val ORIGIN_TOOL = "branch_origin"
    const val MERGE_CONTEXT_TOOL = "branch_merge_context"
    const val CONTINUE_CONTEXT_TOOL = "project_continue_context"

    val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun originRowId(sessionId: String): String = "branch-origin:$sessionId"
    fun originParentKey(sessionId: String): String = "branch-origin-detached:$sessionId"

    fun encodeOrigin(meta: ChatOriginMeta): String = json.encodeToString(meta)

    fun decodeOrigin(row: ChatMessageEntity): ChatOriginMeta? {
        if (row.role != "SYSTEM" || row.toolName != ORIGIN_TOOL) return null
        return runCatching { json.decodeFromString<ChatOriginMeta>(row.content) }
            .getOrNull()
            ?.takeIf { it.parentSessionId.isNotBlank() && it.parentSessionId != row.sessionId }
    }

    fun originRow(sessionId: String, meta: ChatOriginMeta, now: Long = System.currentTimeMillis()): ChatMessageEntity =
        ChatMessageEntity(
            id = originRowId(sessionId),
            sessionId = sessionId,
            orderIndex = -1,
            role = "SYSTEM",
            content = encodeOrigin(meta),
            toolCallId = meta.parentSessionId,
            toolName = ORIGIN_TOOL,
            parentMessageId = originParentKey(sessionId),
            createdAt = now
        )

    fun isHandoffContextMessage(message: ChatMessageEntity): Boolean =
        message.role == "USER" && (message.toolName == MERGE_CONTEXT_TOOL || message.toolName == CONTINUE_CONTEXT_TOOL)

    private val HEADER_TITLE_RE = Regex("""^\[(?:BRANCH_MERGE|PROJECT_CONTINUE)\s+mode=([^\s\]]+)\s+source="([^"]*)"\]""")

    fun formatMergeContext(
        sourceTitle: String,
        sourceSessionId: String,
        modeTag: String,
        body: String,
        userNote: String = "",
        isInternalFork: Boolean = false
    ): String {
        val safeTitle = sourceTitle.replace('"', '\'').replace('\n', ' ').trim().take(120)
        return buildString {
            appendLine("""[BRANCH_MERGE mode=$modeTag source="$safeTitle"]""")
            if (isInternalFork) {
                appendLine("Merged an alternative internal branch from this chat (source_session_id=$sourceSessionId).")
            } else {
                appendLine("Merged context from branch chat \"$safeTitle\" (source_session_id=$sourceSessionId).")
                appendLine("The original branch chat remains intact and can be inspected in full via chat_read_session(session_id=\"$sourceSessionId\").")
            }
            if (userNote.isNotBlank()) {
                appendLine()
                appendLine("Owner note: ${userNote.trim()}")
            }
            appendLine()
            append(body.trim())
        }
    }

    fun formatContinueContext(
        folderName: String?,
        sourceTitle: String,
        sourceSessionId: String,
        modeTag: String,
        body: String,
        projectProfileText: String = "",
        userNote: String = ""
    ): String {
        val safeTitle = sourceTitle.replace('"', '\'').replace('\n', ' ').trim().take(120)
        return buildString {
            appendLine("""[PROJECT_CONTINUE mode=$modeTag source="$safeTitle"]""")
            if (!folderName.isNullOrBlank()) {
                appendLine("Continuing project \"$folderName\" from previous chat \"$safeTitle\" (source_session_id=$sourceSessionId).")
            } else {
                appendLine("Continuing work from previous chat \"$safeTitle\" (source_session_id=$sourceSessionId).")
            }
            appendLine("Previous chat stays isolated and intact; inspect full verbatim turns if needed via chat_read_session(session_id=\"$sourceSessionId\").")
            if (projectProfileText.isNotBlank()) {
                appendLine()
                appendLine("=== PROJECT PROFILE (.forgemind/profile.json) ===")
                appendLine(projectProfileText.trim())
            }
            if (userNote.isNotBlank()) {
                appendLine()
                appendLine("Goal for this session: ${userNote.trim()}")
            }
            appendLine()
            append(body.trim())
        }
    }

    fun parseHandoffCard(message: ChatMessageEntity): HandoffCardMeta? {
        if (!isHandoffContextMessage(message)) return null
        val isMerge = message.toolName == MERGE_CONTEXT_TOOL
        val isContinue = message.toolName == CONTINUE_CONTEXT_TOOL
        val lines = message.content.lines()
        val first = lines.firstOrNull().orEmpty()
        val match = HEADER_TITLE_RE.find(first)
        val mode = match?.groupValues?.getOrNull(1)?.trim().orEmpty().ifBlank { "full" }
        val title = match?.groupValues?.getOrNull(2)?.trim().orEmpty()
        val body = if (match != null) lines.drop(1).joinToString("\n").trimStart() else message.content
        return HandoffCardMeta(
            isMerge = isMerge,
            isContinue = isContinue,
            sourceSessionId = message.toolCallId?.takeIf { it.isNotBlank() },
            sourceTitle = title,
            modeLabel = mode,
            body = body
        )
    }
}

object ChatLineageResolver {
    private val LEGACY_RU_FRAGMENT_RE = Regex("""^Продолжим обсуждение фрагмента из чата «(.+?)» \(сообщение ([^)]+)\):""")
    private val LEGACY_EN_FRAGMENT_RE = Regex("""^Let's continue discussing a fragment from chat "(.+?)" \(message ([^)]+)\):""")

    /** Pure resolver for unit testing and Room snapshot assembly. */
    fun resolve(
        sessions: List<ChatSessionEntity>,
        originRows: List<ChatMessageEntity>,
        groupRows: List<ChatMessageEntity>,
        teamRows: List<ChatMessageEntity>,
        internalForkCounts: Map<String, Int>,
        legacyFirstUserRows: Map<String, String> = emptyMap()
    ): ChatLineageGraph {
        val sessionsById = sessions.associateBy { it.id }
        val sessionsByTitle = sessions.groupBy { it.title }
        val mutable = linkedMapOf<String, ChatSessionLineage>()
        fun ensure(id: String): ChatSessionLineage =
            mutable.getOrPut(id) { ChatSessionLineage(sessionId = id, internalForkCount = internalForkCounts[id] ?: 0) }

        sessions.forEach { s ->
            val forks = internalForkCounts[s.id] ?: 0
            if (forks > 0) ensure(s.id)
        }

        // 1. Explicit branch_origin metadata (fragment branches, continue-project, merge markers)
        for (row in originRows) {
            val meta = ChatLineagePolicy.decodeOrigin(row) ?: continue
            val existing = ensure(row.sessionId)
            mutable[row.sessionId] = existing.copy(
                parentSessionId = meta.parentSessionId,
                parentTitleFallback = meta.parentTitleSnapshot,
                relationKind = meta.relationKind(),
                sourceMessageId = meta.sourceMessageId,
                excerptPreview = meta.sourceExcerptPreview,
                mergedIntoSessionId = meta.mergedIntoSessionId,
                mergedAt = meta.mergedAt
            )
        }

        // 2. Group conversations (2..4 AI participants)
        val groupChildIds = mutableSetOf<String>()
        for (row in groupRows) {
            val state = runCatching { GroupConversationPolicy.decode(row) }.getOrNull() ?: continue
            val parentItem = ensure(state.sessionId)
            mutable[state.sessionId] = parentItem.copy(
                groupParticipantCount = state.participants.size,
                groupEnabled = state.enabled
            )
            for (member in state.participants) {
                groupChildIds += member.childSessionId
                val child = ensure(member.childSessionId)
                if (child.parentSessionId == null) {
                    mutable[member.childSessionId] = child.copy(
                        parentSessionId = state.sessionId,
                        relationKind = ChatRelationKind.GROUP_PARTICIPANT,
                        roleLabel = member.role
                    )
                }
            }
        }

        // 3. Agent Team / Model Comparison workers
        for (row in teamRows) {
            if (row.role != "SYSTEM" || row.toolName != AgentTeamPolicy.RECORD_TOOL) continue
            val rec = runCatching { AgentTeamPolicy.json.decodeFromString<AgentTeamRecord>(row.content) }.getOrNull() ?: continue
            if (!AgentTeamPolicy.validLink(rec, row.id, row.sessionId, row.toolCallId)) continue
            val child = ensure(rec.childSessionId)
            if (child.parentSessionId == null) {
                val kind = if (rec.childSessionId in groupChildIds) ChatRelationKind.GROUP_PARTICIPANT else ChatRelationKind.TEAM_COMPARISON
                mutable[rec.childSessionId] = child.copy(
                    parentSessionId = rec.parentSessionId,
                    relationKind = kind,
                    roleLabel = rec.role
                )
            }
        }

        // 4. Legacy fragment branch fallback (sessions created before branch_origin existed)
        for ((sessionId, firstContent) in legacyFirstUserRows) {
            val existing = mutable[sessionId]
            if (existing?.parentSessionId != null) continue
            val match = LEGACY_RU_FRAGMENT_RE.find(firstContent) ?: LEGACY_EN_FRAGMENT_RE.find(firstContent) ?: continue
            val parentTitle = match.groupValues[1].trim()
            val srcMsgId = match.groupValues[2].trim()
            val candidateParent = sessionsByTitle[parentTitle]?.firstOrNull { it.id != sessionId }
            val excerpt = firstContent.substringAfter("\n\n", "").replace('\n', ' ').trim().take(120)
            mutable[sessionId] = ensure(sessionId).copy(
                parentSessionId = candidateParent?.id,
                parentTitleFallback = parentTitle,
                relationKind = ChatRelationKind.FRAGMENT_BRANCH,
                sourceMessageId = srcMsgId,
                excerptPreview = excerpt
            )
        }

        // Build parent -> ordered children map (avoid self-loops and 2-node cycles)
        val childrenMap = linkedMapOf<String, MutableList<String>>()
        val orderedSessions = sessions.sortedByDescending { it.updatedAt }
        for (session in orderedSessions) {
            val lineage = mutable[session.id] ?: continue
            val parentId = lineage.parentSessionId ?: continue
            if (parentId == session.id || parentId !in sessionsById) continue
            // Guard against cycles
            if (mutable[parentId]?.parentSessionId == session.id) continue
            childrenMap.getOrPut(parentId) { mutableListOf() }.add(session.id)
        }
        for ((parentId, kids) in childrenMap) {
            val cur = ensure(parentId)
            mutable[parentId] = cur.copy(childSessionIds = kids.toList())
        }

        return ChatLineageGraph(
            bySessionId = mutable.toMap(),
            childrenByParent = childrenMap.mapValues { it.value.toList() }
        )
    }

    /** Fast read-only DB loader scoped to [sessions] using covering index index_chat_messages_graph_read. */
    fun loadFromDb(db: ForgeMindDatabase, sessions: List<ChatSessionEntity>): ChatLineageGraph {
        if (sessions.isEmpty()) return ChatLineageGraph()
        val readable = db.openHelper.readableDatabase
        val originRows = mutableListOf<ChatMessageEntity>()
        val groupRows = mutableListOf<ChatMessageEntity>()
        val teamRows = mutableListOf<ChatMessageEntity>()
        val forkCounts = mutableMapOf<String, Int>()
        val legacyFirstUser = mutableMapOf<String, String>()
        val sessionIdBatches = sessions.map { it.id }.distinct().chunked(400)

        for (batch in sessionIdBatches) {
            val placeholders = batch.joinToString(",") { "?" }
            val originArgs = (batch + listOf(ChatLineagePolicy.ORIGIN_TOOL, GroupConversationPolicy.TOOL, AgentTeamPolicy.RECORD_TOOL)).toTypedArray()
            readable.query(
                "SELECT id, sessionId, orderIndex, role, content, toolCallId, toolName, parentMessageId, createdAt " +
                    "FROM chat_messages WHERE sessionId IN ($placeholders) AND role = 'SYSTEM' AND toolName IN (?, ?, ?)",
                originArgs
            ).use { c ->
                while (c.moveToNext()) {
                    val row = ChatMessageEntity(
                        id = c.getString(0),
                        sessionId = c.getString(1),
                        orderIndex = c.getInt(2),
                        role = c.getString(3),
                        content = c.getString(4) ?: "",
                        toolCallId = if (c.isNull(5)) null else c.getString(5),
                        toolName = if (c.isNull(6)) null else c.getString(6),
                        parentMessageId = if (c.isNull(7)) null else c.getString(7),
                        createdAt = c.getLong(8)
                    )
                    when (row.toolName) {
                        ChatLineagePolicy.ORIGIN_TOOL -> originRows += row
                        GroupConversationPolicy.TOOL -> groupRows += row
                        AgentTeamPolicy.RECORD_TOOL -> teamRows += row
                    }
                }
            }

            readable.query(
                "SELECT sessionId, COUNT(*) FROM (" +
                    "SELECT sessionId, COALESCE(parentMessageId, '__root__') AS pKey " +
                    "FROM chat_messages WHERE sessionId IN ($placeholders) AND role IN ('USER', 'ASSISTANT') " +
                    "GROUP BY sessionId, COALESCE(parentMessageId, '__root__') HAVING COUNT(*) > 1" +
                    ") GROUP BY sessionId",
                batch.toTypedArray()
            ).use { c ->
                while (c.moveToNext()) {
                    forkCounts[c.getString(0)] = c.getInt(1)
                }
            }

            val knownOrigins = originRows.map { it.sessionId }.toSet() + teamRows.map { it.sessionId }.toSet()
            readable.query(
                "SELECT sessionId, SUBSTR(content, 1, 320) FROM chat_messages " +
                    "WHERE sessionId IN ($placeholders) AND role = 'USER' AND orderIndex = 0 AND " +
                    "(content LIKE 'Продолжим обсуждение фрагмента из чата%' OR content LIKE 'Let''s continue discussing a fragment from chat%')",
                batch.toTypedArray()
            ).use { c ->
                while (c.moveToNext()) {
                    val sid = c.getString(0)
                    if (sid !in knownOrigins) {
                        legacyFirstUser[sid] = c.getString(1) ?: ""
                    }
                }
            }
        }

        return resolve(
            sessions = sessions,
            originRows = originRows,
            groupRows = groupRows,
            teamRows = teamRows,
            internalForkCounts = forkCounts,
            legacyFirstUserRows = legacyFirstUser
        )
    }
}
