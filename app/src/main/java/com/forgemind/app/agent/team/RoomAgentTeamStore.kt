package com.forgemind.app.agent.team

import androidx.room.withTransaction
import com.forgemind.app.agent.tasks.*
import com.forgemind.app.agent.ToolResultFormatter
import com.forgemind.app.agent.ToolRunOutput
import com.forgemind.app.data.model.ToolCallInfo
import com.forgemind.app.data.model.ToolExecutionCard
import com.forgemind.app.data.model.ToolExecutionStatus
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.db.ChatFolderEntity
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.model.ConversationBranching
import kotlinx.serialization.encodeToString
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Every flush uses the public lossless DAO; deleting a child never resurrects it. */
class RoomAgentTeamStore(private val db: ForgeMindDatabase) : AgentTeamToolStore {
    private val plans = TaskPlanRepository(RoomTaskPlanStorage(db))
    private val createMutex=Mutex()
    private val initializedGroups=mutableSetOf<String>()
    private val historySource=com.forgemind.app.data.history.ChatHistorySource(db)
    private val groups=RoomGroupConversationStore(db)

    override suspend fun create(call: AgentTeamCall): AgentTeamChild = createMutex.withLock {
        val record=call.record
        val runId=AgentTeamPolicy.runId(record)
        TaskProcessIdentity.activate(runId,plans.processId)
        try {
            db.withTransaction {
                val parent=db.sessionDao().getById(record.parentSessionId) ?: throw AgentTeamChatDeleted()
                check(db.messageDao().getMessage(parent.id,record.parentMessageId)?.role=="ASSISTANT") { "Parent invocation no longer exists" }
                if(plans.get(parent.id).runId!=record.parentRunId) throw AgentTeamSuperseded()
                if(call.resumeFromAnswerId!=null) return@withTransaction resume(call,parent)
                // INSERT IGNORE preserves an owner edit to a folder made while sibling jobs start.
                if(call.groupRevision==null && record.groupId !in initializedGroups)
                    db.folderDao().insertFolder(ChatFolderEntity(AgentTeamPolicy.folderId(record.groupId),call.folderTitle))
                val folderPresent=db.openHelper.readableDatabase.query("SELECT 1 FROM chat_folders WHERE id=?",arrayOf(AgentTeamPolicy.folderId(record.groupId))).use { it.moveToFirst() }
                val task=TaskPlanState(runId=runId,processId=plans.processId,status=TaskRunStatus.RUNNING,phase=TaskPhase.MODEL)
                val chat=ChatSessionEntity(record.childSessionId,"${record.role.take(48)} · ${record.modelId.take(60)}",
                    folderId=AgentTeamPolicy.folderId(record.groupId).takeIf { folderPresent },providerId=record.providerId,modelId=record.modelId,
                    workspaceEnv=parent.workspaceEnv,workspacePath=parent.workspacePath,
                    customSystemPrompt=call.chatInstructions,assistantId=record.profileId,agentTaskJson=TaskPlanCodec.encode(task))
                check(db.sessionDao().insertIgnore(chat)!=-1L) { "Child chat identity collision" }
                val meta=ChatMessageEntity(AgentTeamPolicy.metadataId(chat.id),chat.id,0,"SYSTEM",
                    content=AgentTeamPolicy.json.encodeToString(record),toolName=AgentTeamPolicy.RECORD_TOOL,
                    toolCallId=record.parentSessionId,parentMessageId=ConversationBranching.ROOT_KEY)
                db.messageDao().upsert(meta)
                val inputParent=appendInputs(call,meta.id)
                val answer=ChatMessageEntity(record.answerMessageId,chat.id,db.messageDao().getMaxOrderIndex(chat.id)+1,"ASSISTANT",isStreaming=true,
                    parentMessageId=inputParent,providerId=record.providerId,modelId=record.modelId,assistantId=record.profileId)
                db.messageDao().upsert(answer)
                groups.acknowledge(call)
                AgentTeamChild(record,chat.workspaceEnv,chat.workspacePath)
            }.also { initializedGroups+=record.groupId }
        } catch (failure: Throwable) { TaskProcessIdentity.deactivate(runId); throw failure }
    }

    private suspend fun appendInputs(call: AgentTeamCall,initialParent: String): String {
        val sid=call.record.childSessionId
        var parent=initialParent
        for(source in call.sharedRows) {
            GroupConversationPolicy.referenceParts(source).forEachIndexed { index,part ->
                val row=ChatMessageEntity(AgentTeamPolicy.newId(),sid,db.messageDao().getMaxOrderIndex(sid)+1,"USER",
                    content=part,parentMessageId=parent,attachmentsJson=if(index==0) source.attachmentsJson else "[]")
                db.messageDao().upsert(row);parent=row.id
            }
        }
        val request=ChatMessageEntity(AgentTeamPolicy.newId(),sid,db.messageDao().getMaxOrderIndex(sid)+1,"USER",
            content=call.userPrompt,parentMessageId=parent)
        db.messageDao().upsert(request)
        return request.id
    }

    /** Reuse a participant only if its last worker, branch and owner context are unchanged. */
    private suspend fun resume(call: AgentTeamCall,parent: ChatSessionEntity): AgentTeamChild {
        check(call.groupRevision!=null) { "Only an explicit group conversation can reuse a worker" }
        val record=call.record
        val chat=db.sessionDao().getById(record.childSessionId) ?: throw AgentTeamChatDeleted()
        val meta=db.messageDao().getMessage(chat.id,AgentTeamPolicy.metadataId(chat.id)) ?: throw AgentTeamChatDeleted()
        val old=com.forgemind.app.data.archive.ArchiveSelection.record(meta) ?: throw AgentTeamSuperseded()
        if(old.answerMessageId!=call.resumeFromAnswerId || old.groupId!=record.groupId || old.parentSessionId!=parent.id ||
            old.profileId!=record.profileId || old.providerId!=record.providerId || old.modelId!=record.modelId || old.mode!=record.mode ||
            chat.providerId!=record.providerId || chat.modelId!=record.modelId || chat.assistantId!=record.profileId ||
            chat.workspaceEnv!=parent.workspaceEnv || chat.workspacePath!=parent.workspacePath) throw AgentTeamSuperseded()
        val task=plans.get(chat.id)
        if(task.runId!=AgentTeamPolicy.runId(old) || task.status in setOf(TaskRunStatus.RUNNING,TaskRunStatus.PAUSED)) throw AgentTeamSuperseded()
        val snapshot=historySource.snapshot(chat.id) ?: throw AgentTeamChatDeleted()
        val branch=ConversationBranching.resolve(snapshot.headers.map { it.graph },chat.branchSelectionsJson).activeMessages
        if(branch.none { it.id==old.answerMessageId }) throw AgentTeamSuperseded()
        val inputParent=appendInputs(call,branch.lastOrNull()?.id ?: throw AgentTeamSuperseded())
        db.messageDao().upsert(ChatMessageEntity(record.answerMessageId,chat.id,db.messageDao().getMaxOrderIndex(chat.id)+1,"ASSISTANT",
            isStreaming=true,parentMessageId=inputParent,providerId=record.providerId,modelId=record.modelId,assistantId=record.profileId))
        db.messageDao().upsert(meta.copy(content=AgentTeamPolicy.json.encodeToString(record)))
        db.sessionDao().updateAgentTaskJson(chat.id,TaskPlanCodec.encode(task.copy(runId=AgentTeamPolicy.runId(record),
            processId=plans.processId,status=TaskRunStatus.RUNNING,phase=TaskPhase.MODEL,checkpointMessageId=record.answerMessageId)))
        db.sessionDao().updateBranchSelections(chat.id,ConversationBranching.withSelection(chat.branchSelectionsJson,inputParent,record.answerMessageId))
        groups.acknowledge(call)
        return AgentTeamChild(record,chat.workspaceEnv,chat.workspacePath)
    }

    override suspend fun checkpoint(child: AgentTeamChild, transcript: AgentTeamTranscript) = db.withTransaction {
        writeAnswer(child,transcript,true,false)
    }

    override suspend fun ensureOwned(child: AgentTeamChild) {
        val record=child.record
        val chat=db.sessionDao().getById(record.childSessionId) ?: throw AgentTeamChatDeleted()
        if(db.messageDao().getMessage(record.childSessionId,record.answerMessageId)==null) throw AgentTeamChatDeleted()
        if(chat.providerId!=record.providerId || chat.modelId!=record.modelId || chat.assistantId!=record.profileId ||
            child.workspaceEnv?.let { it!=chat.workspaceEnv }==true || child.workspacePath?.let { it!=chat.workspacePath }==true) throw AgentTeamSuperseded()
        if(plans.get(record.childSessionId).runId!=AgentTeamPolicy.runId(record)) throw AgentTeamSuperseded()
        val metadata=db.messageDao().getMessage(record.childSessionId,AgentTeamPolicy.metadataId(record.childSessionId))
            ?.let { com.forgemind.app.data.archive.ArchiveSelection.record(it) } ?: throw AgentTeamSuperseded()
        if(metadata.answerMessageId!=record.answerMessageId || AgentTeamPolicy.runId(metadata)!=AgentTeamPolicy.runId(record)) throw AgentTeamSuperseded()
        val parent=db.sessionDao().getById(record.parentSessionId) ?: throw AgentTeamSuperseded()
        if(plans.get(record.parentSessionId).runId!=record.parentRunId || parent.workspaceEnv!=chat.workspaceEnv || parent.workspacePath!=chat.workspacePath)
            throw AgentTeamSuperseded()
        if(historySource.snapshot(record.parentSessionId)?.branch()?.none { it.graph.id==record.parentMessageId }!=false)
            throw AgentTeamSuperseded()
        if(historySource.snapshot(record.childSessionId)?.branch()?.none { it.graph.id==record.answerMessageId }!=false)
            throw AgentTeamSuperseded()
    }

    override suspend fun history(child: AgentTeamChild): List<ChatMessageEntity> = db.withTransaction {
        ensureOwned(child)
        val chat=db.sessionDao().getById(child.record.childSessionId) ?: throw AgentTeamChatDeleted()
        com.forgemind.app.agent.ContextExclusionPolicy.eligible(ConversationBranching.resolve(
            db.messageDao().getForSession(chat.id),chat.branchSelectionsJson).activeMessages)
            .takeWhile { it.id!=child.record.answerMessageId }
    }

    override suspend fun prepareTools(child: AgentTeamChild,transcript: AgentTeamTranscript,calls: List<ToolCallInfo>) = db.withTransaction {
        ensureOwned(child)
        writeAnswer(child,transcript,false,false)
        val answer=db.messageDao().getMessage(child.record.childSessionId,child.record.answerMessageId) ?: throw AgentTeamChatDeleted()
        db.messageDao().upsert(answer.copy(toolCallsJson=AgentTeamPolicy.json.encodeToString(calls),
            toolCardsJson=AgentTeamPolicy.json.encodeToString(calls.map { ToolExecutionCard(it.id,it.name,ToolExecutionStatus.RUNNING,argumentsJson=it.argumentsJson) })))
    }

    override suspend fun saveToolResult(child: AgentTeamChild,call: ToolCallInfo,output: ToolRunOutput) = db.withTransaction {
        ensureOwned(child)
        val sid=child.record.childSessionId
        val answer=db.messageDao().getMessage(sid,child.record.answerMessageId) ?: throw AgentTeamChatDeleted()
        val calls=AgentTeamPolicy.json.decodeFromString<List<ToolCallInfo>>(answer.toolCallsJson)
        check(calls.any { it.id==call.id && it.name==call.name }) { "Tool invocation changed" }
        val snapshot=historySource.snapshot(sid) ?: throw AgentTeamChatDeleted()
        val existing=snapshot.headers.map { it.graph }
        check(existing.none { it.orderIndex>answer.orderIndex && it.role=="TOOL" && it.toolCallId==call.id }) { "Tool result already stored; never repeat the action" }
        val chat=snapshot.session
        val branch=ConversationBranching.resolve(existing,chat.branchSelectionsJson).activeMessages
        val parent=branch.lastOrNull()?.id ?: answer.id
        val row=ChatMessageEntity(AgentTeamPolicy.newId(),sid,db.messageDao().getMaxOrderIndex(sid)+1,"TOOL",
            content=ToolResultFormatter.forHistory(call.name,output),toolCallId=call.id,toolName=call.name,
            isError=output.isError,parentMessageId=parent)
        db.messageDao().upsert(row)
        val cards=AgentTeamPolicy.json.decodeFromString<List<ToolExecutionCard>>(answer.toolCardsJson).map {
            if(it.callId==call.id) it.copy(status=if(output.isError) ToolExecutionStatus.ERROR else ToolExecutionStatus.SUCCESS,
                argumentsJson=call.argumentsJson,resultPreview=output.text.take(800),diffText=output.diffText,snapshotId=output.snapshotId,mcpServerName=output.mcpServerName) else it
        }
        val attachments=AgentTeamPolicy.json.decodeFromString<List<ChatAttachment>>(answer.attachmentsJson)+output.outgoingAttachments
        db.messageDao().upsert(answer.copy(toolCallsJson=AgentTeamPolicy.json.encodeToString(calls.map { if(it.id==call.id) call else it }),
            toolCardsJson=AgentTeamPolicy.json.encodeToString(cards),attachmentsJson=AgentTeamPolicy.json.encodeToString(attachments)))
        db.sessionDao().updateBranchSelections(sid,ConversationBranching.withSelection(chat.branchSelectionsJson,parent,row.id))
    }

    override suspend fun nextAnswer(child: AgentTeamChild): AgentTeamChild = db.withTransaction {
        ensureOwned(child)
        val snapshot=historySource.snapshot(child.record.childSessionId) ?: throw AgentTeamChatDeleted()
        val chat=snapshot.session
        val path=ConversationBranching.resolve(snapshot.headers.map { it.graph },chat.branchSelectionsJson).activeMessages
        val parent=path.lastOrNull()?.id ?: error("Worker branch was removed")
        val record=child.record.copy(answerMessageId=AgentTeamPolicy.newId())
        db.messageDao().upsert(ChatMessageEntity(record.answerMessageId,chat.id,db.messageDao().getMaxOrderIndex(chat.id)+1,"ASSISTANT",
            isStreaming=true,parentMessageId=parent,providerId=record.providerId,modelId=record.modelId,assistantId=record.profileId))
        val meta=db.messageDao().getMessage(chat.id,AgentTeamPolicy.metadataId(chat.id)) ?: throw AgentTeamChatDeleted()
        db.messageDao().upsert(meta.copy(content=AgentTeamPolicy.json.encodeToString(record)))
        db.sessionDao().updateBranchSelections(chat.id,ConversationBranching.withSelection(chat.branchSelectionsJson,parent,record.answerMessageId))
        child.copy(record=record)
    }

    override suspend fun paused(child: AgentTeamChild,value: Boolean) {
        ensureOwned(child)
        plans.checkpoint(child.record.childSessionId,AgentTeamPolicy.runId(child.record),TaskPhase.READY,
            child.record.answerMessageId,paused=value)
    }

    override suspend fun phase(child: AgentTeamChild,phase: TaskPhase) {
        ensureOwned(child)
        plans.checkpoint(child.record.childSessionId,AgentTeamPolicy.runId(child.record),phase,child.record.answerMessageId)
    }

    override suspend fun finish(child: AgentTeamChild, status: AgentTeamOutcome, transcript: AgentTeamTranscript, error: String?) {
        val runId=AgentTeamPolicy.runId(child.record)
        var superseded=false
        try { db.withTransaction {
            if(db.sessionDao().getById(child.record.childSessionId)==null) throw AgentTeamChatDeleted()
            if(plans.get(child.record.childSessionId).runId!=runId) {
                superseded=true
                // Change only the old worker's streaming flag, never its owner's edited text or new task.
                db.openHelper.writableDatabase.execSQL("UPDATE chat_messages SET isStreaming = 0 WHERE sessionId = ? AND id = ?",
                    arrayOf(child.record.childSessionId,child.record.answerMessageId))
                val metadata=db.messageDao().getMessage(child.record.childSessionId,AgentTeamPolicy.metadataId(child.record.childSessionId))
                val current=metadata?.let { com.forgemind.app.data.archive.ArchiveSelection.record(it) }
                if(metadata!=null && current!=null && AgentTeamPolicy.runId(current)==runId && current.answerMessageId==child.record.answerMessageId)
                    db.messageDao().upsert(metadata.copy(content=AgentTeamPolicy.json.encodeToString(
                        child.record.copy(status=AgentTeamOutcome.SUPERSEDED.name,error="A new owner run superseded this worker"))))
                return@withTransaction
            }
            writeAnswer(child,transcript,false,transcript.text.isBlank() &&
                status !in setOf(AgentTeamOutcome.COMPLETED,AgentTeamOutcome.OUTPUT_LIMIT,AgentTeamOutcome.INCOMPLETE))
            val old=db.messageDao().getMessage(child.record.childSessionId,AgentTeamPolicy.metadataId(child.record.childSessionId))
                ?: throw AgentTeamChatDeleted()
            db.messageDao().upsert(old.copy(content=AgentTeamPolicy.json.encodeToString(child.record.copy(status=status.name,error=error,finishReason=transcript.finishReason))))
            val finalStatus=when(status) {
                AgentTeamOutcome.COMPLETED -> TaskRunStatus.COMPLETED
                AgentTeamOutcome.OUTPUT_LIMIT, AgentTeamOutcome.INCOMPLETE, AgentTeamOutcome.BUDGET_LIMIT -> TaskRunStatus.WAITING_CONTINUATION
                AgentTeamOutcome.STOPPED -> TaskRunStatus.STOPPED
                else -> TaskRunStatus.FAILED
            }
            // Keep live ownership until the outer transaction commits; observers must not see
            // a false INTERRUPTED phase between metadata/text persistence and final task status.
            plans.edit(child.record.childSessionId) { it.copy(status=finalStatus,updatedAt=System.currentTimeMillis()) }
        } } finally { TaskProcessIdentity.deactivate(runId) }
        if(superseded) throw AgentTeamSuperseded()
    }

    private suspend fun writeAnswer(child: AgentTeamChild, transcript: AgentTeamTranscript, streaming: Boolean, isError: Boolean) {
        val id=child.record.childSessionId
        val chat=db.sessionDao().getById(id) ?: throw AgentTeamChatDeleted()
        val answer=db.messageDao().getMessage(id,child.record.answerMessageId) ?: throw AgentTeamChatDeleted()
        // Starting a new owner run in a child supersedes the old worker rather than overwriting it.
        if(plans.get(id).runId!=AgentTeamPolicy.runId(child.record)) throw AgentTeamSuperseded()
        val current=db.messageDao().getMessage(id,AgentTeamPolicy.metadataId(id))
            ?.let { com.forgemind.app.data.archive.ArchiveSelection.record(it) } ?: throw AgentTeamSuperseded()
        if(current.answerMessageId!=child.record.answerMessageId || AgentTeamPolicy.runId(current)!=AgentTeamPolicy.runId(child.record)) throw AgentTeamSuperseded()
        val cards=if(transcript.toolCardsJson=="[]") answer.toolCardsJson else {
            val saved=AgentTeamPolicy.json.decodeFromString<List<ToolExecutionCard>>(answer.toolCardsJson)
            val partial=AgentTeamPolicy.json.decodeFromString<List<ToolExecutionCard>>(transcript.toolCardsJson)
            val nativeIds=AgentTeamPolicy.json.decodeFromString<List<ToolCallInfo>>(answer.toolCallsJson).map {it.id}.toSet()
            AgentTeamPolicy.json.encodeToString((saved.filter {it.callId in nativeIds}+partial.filter {it.callId !in nativeIds}+
                saved.filter {old->partial.none {it.callId==old.callId}}).distinctBy {it.callId})
        }
        db.messageDao().upsert(answer.copy(content=transcript.text,thinking=transcript.thinking,
            toolCardsJson=cards,
            promptTokens=transcript.promptTokens,completionTokens=transcript.completionTokens,
            isStreaming=streaming,isError=isError))
        db.sessionDao().upsert(chat.copy(updatedAt=System.currentTimeMillis()))
    }
}
