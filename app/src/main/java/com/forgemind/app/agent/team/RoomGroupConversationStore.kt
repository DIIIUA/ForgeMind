package com.forgemind.app.agent.team

import androidx.room.withTransaction
import com.forgemind.app.agent.tasks.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.history.ChatHistorySource
import com.forgemind.app.data.model.ConversationBranching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString

class RoomGroupConversationStore(private val db: ForgeMindDatabase,
    private val partialResultText: String = "Response incomplete; inspect the participant status") {
    private val history = ChatHistorySource(db)
    private val plans = TaskPlanRepository(RoomTaskPlanStorage(db))
    suspend fun load(session: String): GroupConversationState? {
        val row = db.messageDao().getMessage(session, GroupConversationPolicy.rowId(session)) ?: return null
        return GroupConversationPolicy.decode(row) // Corrupt/unknown state must not silently become a normal chat.
    }
    fun observe(session: String) = db.invalidationTracker.createFlow("chat_messages", "large_text_fields", "large_text_chunks")
        .conflate().map { withContext(Dispatchers.IO) { GroupConversationView(session, load(session)) } }

    suspend fun create(sourceSession: String, participants: List<GroupParticipant>, title: String): String = db.withTransaction {
        val source = db.sessionDao().getById(sourceSession) ?: throw AgentTeamChatDeleted()
        val id = AgentTeamPolicy.newId(); val group = AgentTeamPolicy.newId()
        val state = GroupConversationState(sessionId = id, groupId = group, participants = participants)
        GroupConversationPolicy.validate(state)
        val first = participants.first()
        val now = System.currentTimeMillis()
        val folder = AgentTeamPolicy.folderId(group)
        db.folderDao().insertFolder(ChatFolderEntity(folder, title, now))
        check(db.sessionDao().insertIgnore(ChatSessionEntity(id, title, folderId = folder,
            providerId = first.providerId, modelId = first.modelId,
            workspaceEnv = source.workspaceEnv, workspacePath = source.workspacePath, createdAt = now, updatedAt = now)) != -1L)
        db.messageDao().upsert(GroupConversationPolicy.row(state, now))
        id
    }
    suspend fun leave(session: String, revision: Long) = db.withTransaction {
        val state = load(session) ?: error("Group no longer exists")
        check(state.revision == revision) { "Group changed; reopen its settings" }
        val row = db.messageDao().getMessage(session, GroupConversationPolicy.rowId(session)) ?: throw AgentTeamChatDeleted()
        db.messageDao().upsert(row.copy(content = GroupConversationPolicy.json.encodeToString(state.copy(enabled = false, revision = revision + 1))))
    }
    suspend fun delta(state: GroupConversationState, participant: GroupParticipant): GroupSharedDelta = db.withTransaction {
        val current = load(state.sessionId) ?: throw AgentTeamChatDeleted()
        check(current.enabled && current.revision == state.revision) { "Group changed; no participant was started" }
        val member = current.participants.single { it.childSessionId == participant.childSessionId }
        val snapshot = history.snapshot(state.sessionId) ?: throw AgentTeamChatDeleted()
        val active = ConversationBranching.resolve(snapshot.headers.map { it.graph }, snapshot.session.branchSelectionsJson).activeMessages
        val selected = GroupConversationPolicy.delta(active, member)
        selected.copy(rows = selected.rows.map { db.messageDao().getMessage(state.sessionId, it.id) ?: throw AgentTeamSuperseded() })
    }
    /** Called from the same transaction that appends the shared input to a child. */
    suspend fun acknowledge(call: AgentTeamCall) {
        if (call.groupRevision == null) return
        val state = load(call.record.parentSessionId) ?: throw AgentTeamChatDeleted()
        check(state.enabled && state.revision == call.groupRevision && state.groupId == call.record.groupId) { "Group changed" }
        val member = state.participants.single { it.childSessionId == call.record.childSessionId }
        check(member.started == (call.resumeFromAnswerId != null)) { "Participant start state changed" }
        check(member.role == call.record.role && member.providerId == call.record.providerId && member.modelId == call.record.modelId &&
            member.profileId == call.record.profileId && member.mode == call.record.mode) { "Participant changed" }
        val row = db.messageDao().getMessage(state.sessionId, GroupConversationPolicy.rowId(state.sessionId)) ?: throw AgentTeamChatDeleted()
        val next = state.copy(participants = state.participants.map {
            if (it.childSessionId == member.childSessionId) it.copy(started = true, seenThroughMessageId = call.sharedThroughMessageId) else it
        })
        db.messageDao().upsert(row.copy(content = GroupConversationPolicy.json.encodeToString(next)))
    }
    suspend fun publish(state: GroupConversationState, invocation: String, runId: String,
        participant: GroupParticipant, result: AgentTeamResult?): String? = db.withTransaction {
        val current = load(state.sessionId) ?: return@withTransaction null
        if (!current.enabled || current.revision != state.revision || plans.get(state.sessionId).runId != runId) return@withTransaction null
        val snapshot = history.snapshot(state.sessionId) ?: return@withTransaction null
        val path = ConversationBranching.resolve(snapshot.headers.map { it.graph }, snapshot.session.branchSelectionsJson).activeMessages
        if (path.none { it.id == invocation }) return@withTransaction null
        val id = GroupConversationPolicy.replyId(runId, participant.childSessionId)
        db.messageDao().getMessage(state.sessionId, id)?.let { return@withTransaction it.content }
        // On cancellation, recover only this round's committed child output, never a previous answer.
        val metadata = db.messageDao().getMessage(participant.childSessionId, AgentTeamPolicy.metadataId(participant.childSessionId))
        val record = metadata?.let { com.forgemind.app.data.archive.ArchiveSelection.record(it) }?.takeIf {
            it.parentSessionId == state.sessionId && it.parentMessageId == invocation && it.parentRunId == runId
        }
        val answer = record?.let { db.messageDao().getMessage(it.childSessionId, it.answerMessageId) }
        val transcript = result?.transcript ?: answer?.let { AgentTeamTranscript(it.content, it.thinking, it.promptTokens, it.completionTokens, record?.finishReason) }
            ?: return@withTransaction null
        val status = result?.status?.name ?: record?.status ?: "INCOMPLETE"
        val completed = status == AgentTeamOutcome.COMPLETED.name && (result?.persisted ?: (answer != null))
        val text = buildString {
            appendLine("${participant.role} · ${participant.providerId} / ${participant.modelId}")
            if (!completed) {
                appendLine(partialResultText)
                (result?.error ?: record?.error)?.takeIf { it.isNotBlank() }?.let { appendLine(it) }
            }
            appendLine(); append(transcript.text)
        }
        val parent = path.lastOrNull()?.id ?: invocation
        db.messageDao().upsert(ChatMessageEntity(id, state.sessionId, db.messageDao().getMaxOrderIndex(state.sessionId) + 1,
            "ASSISTANT", content = text, thinking = transcript.thinking, toolName = GroupConversationPolicy.REPLY,
            toolCallId = participant.childSessionId, providerId = participant.providerId, modelId = participant.modelId,
            assistantId = participant.profileId, promptTokens = transcript.promptTokens, completionTokens = transcript.completionTokens,
            isError = !completed, parentMessageId = parent))
        db.sessionDao().updateBranchSelections(state.sessionId,
            ConversationBranching.withSelection(snapshot.session.branchSelectionsJson, parent, id))
        db.sessionDao().touchUpdatedAt(state.sessionId)
        text
    }
}
