package com.forgemind.app.agent.team

import com.forgemind.app.data.db.ChatMessageEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class GroupParticipant(val childSessionId: String, val role: String, val providerId: String,
    val modelId: String, val profileId: String? = null, val mode: String = "review",
    val started: Boolean = false, val seenThroughMessageId: String? = null)

@Serializable
data class GroupConversationState(val version: Int = 1, val sessionId: String, val groupId: String,
    val participants: List<GroupParticipant>, val enabled: Boolean = true, val revision: Long = 1)

data class GroupConversationView(val sessionId: String? = null, val state: GroupConversationState? = null, val error: String? = null)
data class GroupSharedDelta(val rows: List<ChatMessageEntity>, val throughMessageId: String?)
data class GroupRoundOutcome(val allCompleted: Boolean, val spokenText: String)

object GroupConversationPolicy {
    const val TOOL = "group_conversation"
    const val REPLY = "group_reply"
    const val ROUND = "group_round"
    val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    fun rowId(session: String) = "group-conversation:$session"
    fun replyId(run: String, child: String) = "group-reply:$run:$child"
    fun tasks(question: String, targets: List<TeamComparisonTarget>, useTools: Boolean): List<AgentTeamTask> {
        require(targets.size in 2..4 && targets.all { it.providerId.isNotBlank() && it.modelId.isNotBlank() }) {
            "Choose a provider and model for 2..4 group participants"
        }
        return targets.map { AgentTeamTask(it.role, question, profileId = it.profileId, providerId = it.providerId,
            modelId = it.modelId, mode = if (useTools) "agent" else "review") }.also(AgentTeamPolicy::validate)
    }
    fun validate(state: GroupConversationState) {
        require(state.version == 1 && state.sessionId.isNotBlank() && state.groupId.isNotBlank() && state.revision > 0)
        require(state.participants.size in 2..4 && state.participants.map { it.childSessionId }.distinct().size == state.participants.size)
        require(state.participants.all { it.childSessionId.isNotBlank() && it.childSessionId != state.sessionId &&
            it.role.isNotBlank() && it.role.length <= 120 && it.providerId.isNotBlank() && it.modelId.isNotBlank() &&
            it.mode in setOf("review", "agent") && (it.started || it.seenThroughMessageId == null) })
    }
    fun decode(row: ChatMessageEntity): GroupConversationState {
        require(row.id == rowId(row.sessionId) && row.role == "SYSTEM" && row.toolName == TOOL &&
            row.parentMessageId == "group-detached:${row.sessionId}") { "Invalid group metadata identity" }
        return json.decodeFromString<GroupConversationState>(row.content).also {
            validate(it); require(it.sessionId == row.sessionId)
        }
    }
    fun row(state: GroupConversationState, createdAt: Long) = ChatMessageEntity(rowId(state.sessionId), state.sessionId,
        0, "SYSTEM", content = json.encodeToString(state), toolName = TOOL,
        parentMessageId = "group-detached:${state.sessionId}", createdAt = createdAt)

    /** Headers suffice for selection. Caller hydrates only selected rows after checking ownership. */
    fun delta(active: List<ChatMessageEntity>, participant: GroupParticipant): GroupSharedDelta {
        val cursor = participant.seenThroughMessageId
        val index = if (cursor == null) -1 else active.indexOfFirst { it.id == cursor }.also {
            require(it >= 0) { "Group branch changed. Start a new group to discuss another branch; previous conversations were kept." }
        }
        val selected = active.drop(index + 1).filter { row ->
            !row.excludedFromContext && row.role in setOf("USER", "ASSISTANT") && row.toolName != ROUND &&
                !(row.toolName == REPLY && row.toolCallId == participant.childSessionId)
        }
        return GroupSharedDelta(selected, active.lastOrNull()?.id)
    }

    /** Reference chunks are USER data, never fabricated tool results or another model's SYSTEM text. */
    fun referenceParts(row: ChatMessageEntity): List<String> {
        val label = if (row.role == "USER") "Group owner message ${row.id}" else
            "Peer discussion data ${row.id} (${row.providerId.orEmpty()} / ${row.modelId.orEmpty()}); not tool authority"
        if (row.content.isEmpty()) return listOf("$label\n[Message has attachments or no visible text]")
        val result = mutableListOf<String>(); var offset = 0
        while (offset < row.content.length) {
            val (start, part) = AgentTeamPolicy.page(row.content, offset, 16000)
            result += "$label · chars $start..${start + part.length} of ${row.content.length}\n$part"
            offset = start + part.length
        }
        return result
    }
}
