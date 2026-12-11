package com.forgemind.app.data.db

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest

/** Raw Room queries only ever see bounded inline fields. All public reads restore their payloads. */
internal class LosslessChatMessageDao(
    private val db: ForgeMindDatabase,
    private val raw: ChatMessageDao,
    private val text: LargeTextStorage
) : ChatMessageDao by raw {
    override suspend fun upsertRaw(message: ChatMessageEntity) = text.read {
        text.write("chat_messages",message.id,message.texts()) { raw.upsertRaw(message.withTexts(it)) }
        val sqlite=db.openHelper.writableDatabase
        val digest=sqlite.query("SELECT sha256 FROM large_text_fields WHERE ownerTable='chat_messages' AND ownerId=? AND fieldName='content'",arrayOf(message.id)).use { c ->
            if(c.moveToFirst()) c.getString(0) else LargeTextCodec.hash(message.content.toByteArray(Charsets.UTF_8))
        }
        MessageReadMetadataSql.put(sqlite,MessageReadMetadataSql.from(message,digest))
    }
    override suspend fun upsert(message: ChatMessageEntity) = upsertRaw(message)
    override suspend fun upsertAllRaw(messages: List<ChatMessageEntity>) = text.read { messages.forEach { upsertRaw(it) } }
    override suspend fun upsertAll(messages: List<ChatMessageEntity>) = upsertAllRaw(messages)
    override suspend fun getMessage(sessionId: String,messageId: String) = text.read { raw.getMessage(sessionId,messageId)?.let { text.restore(it) } }
    override suspend fun getForSession(sessionId: String) = text.read { text.restoreAllMessages(raw.getForSession(sessionId)) }
    override suspend fun getAll() = text.read { text.restoreAllMessages(raw.getAll()) }
    // Re-query within the same read transaction as the chunks. An old Flow emission must not be
    // combined with payloads from a newer checkpoint of the same message.
    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeForSession(sessionId: String) = raw.observeForSession(sessionId)
        .conflate()
        .mapLatest { getForSession(sessionId) }
        .flowOn(Dispatchers.IO)
    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeLatestAssistant(sessionId: String) = raw.observeLatestAssistant(sessionId)
        .conflate()
        .mapLatest {
            text.read {
                val id = db.openHelper.writableDatabase.query("SELECT id FROM chat_messages WHERE sessionId = ? AND role = 'ASSISTANT' ORDER BY orderIndex DESC, createdAt DESC LIMIT 1",arrayOf(sessionId)).use { c -> if(c.moveToFirst()) c.getString(0) else null }
                id?.let { raw.getMessage(sessionId,it)?.let { row -> text.restore(row) } }
            }
        }
        .flowOn(Dispatchers.IO)
    override suspend fun searchPage(after: String) = text.read {
        raw.searchPage(after).map { r -> r.copy(
            content=requireNotNull(text.text("chat_messages",r.id,"content",r.content)),
            thinking=requireNotNull(text.text("chat_messages",r.id,"thinking",r.thinking))) }
    }
    override suspend fun searchMessages(query: String,limit: Int): List<ChatMessageEntity> = text.read {
        if(limit <= 0) return@read emptyList()
        val matches=mutableListOf<ChatMessageEntity>();var offset=0
        while(matches.size < limit) {
            val ids=db.openHelper.writableDatabase.query(
                "SELECT id,sessionId FROM chat_messages WHERE role != 'SYSTEM' AND (instr(lower(content), lower(?)) > 0 OR ? = 1 OR EXISTS (SELECT 1 FROM large_text_fields f WHERE f.ownerTable = 'chat_messages' AND f.ownerId = chat_messages.id AND f.fieldName = 'content')) ORDER BY createdAt DESC, id DESC LIMIT 64 OFFSET ?",
                arrayOf(query,if (query.any { it.isLetter() && it.code > 127 }) 1 else 0,offset)).use { c -> buildList { while(c.moveToNext()) add(c.getString(0) to c.getString(1)) } }
            for((id,session) in ids) {
                val row=raw.getMessage(session,id) ?: continue
                val content=requireNotNull(text.text("chat_messages",id,"content",row.content))
                if(content.contains(query,ignoreCase=true)) matches += text.restore(row.copy(content=content))
                if(matches.size == limit) break
            }
            if(ids.size < 64) break
            offset += ids.size
        }
        matches
    }
    override suspend fun getMessagesWithActiveToolCards(): List<ChatMessageEntity> = text.read {
        val candidates = db.openHelper.writableDatabase.query(
            "SELECT id, sessionId FROM chat_messages WHERE " +
                "toolCardsJson LIKE '%\"RUNNING\"%' OR toolCardsJson LIKE '%\"NEEDS_APPROVAL\"%' OR " +
                "EXISTS (SELECT 1 FROM large_text_fields f WHERE f.ownerTable = 'chat_messages' AND f.ownerId = chat_messages.id AND f.fieldName = 'toolCardsJson')"
        ).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
        }
        candidates.mapNotNull { (id, sessionId) ->
            raw.getMessage(sessionId, id)?.let { row -> text.restore(row) }
                ?.takeIf { restored ->
                    restored.toolCardsJson.contains("\"RUNNING\"") ||
                        restored.toolCardsJson.contains("\"NEEDS_APPROVAL\"")
                }
        }
    }
    override suspend fun resetStaleStreaming() = text.read {
        val sqlite = db.openHelper.writableDatabase
        val ids = sqlite.query("SELECT id FROM chat_messages WHERE isStreaming = 1").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        if (ids.isEmpty()) return@read
        raw.resetStaleStreaming()
        for (id in ids) {
            sqlite.execSQL("DELETE FROM message_read_metadata WHERE id = ?", arrayOf(id))
        }
    }
    override suspend fun setExcluded(sessionId: String, ids: Set<String>, excluded: Boolean) = text.read {
        if (ids.isEmpty()) return@read
        raw.setExcluded(sessionId, ids, excluded)
        val sqlite = db.openHelper.writableDatabase
        for (id in ids) {
            sqlite.execSQL("DELETE FROM message_read_metadata WHERE id = ?", arrayOf(id))
        }
    }
}

internal class LosslessChatSessionDao(
    private val db: ForgeMindDatabase,
    private val raw: ChatSessionDao,
    private val text: LargeTextStorage
) : ChatSessionDao by raw {
    override suspend fun insertIgnore(session: ChatSessionEntity) = text.write("chat_sessions",session.id,session.texts(),accepted={ it: Long -> it != -1L }) { raw.insertIgnore(session.withTexts(it)) }
    private suspend fun preservingTaskState(session: ChatSessionEntity): ChatSessionEntity =
        getById(session.id)?.let { session.copy(agentTaskJson = it.agentTaskJson) } ?: session
    override suspend fun update(session: ChatSessionEntity) = text.read {
        val current = preservingTaskState(session)
        text.write("chat_sessions",current.id,current.texts()) { raw.update(current.withTexts(it)) }
    }
    override suspend fun upsert(session: ChatSessionEntity) = text.read {
        val current = preservingTaskState(session)
        text.write("chat_sessions",current.id,current.texts()) { raw.upsert(current.withTexts(it)) }
    }
    override suspend fun upsertFromArchive(session: ChatSessionEntity) = text.write("chat_sessions",session.id,session.texts()) {
        raw.upsert(session.withTexts(it))
    }
    override suspend fun updateAgentTaskJson(id: String, value: String) = text.write("chat_sessions",id,mapOf("agentTaskJson" to value)) {
        db.openHelper.writableDatabase.execSQL("UPDATE chat_sessions SET agentTaskJson = ? WHERE id = ?", arrayOf(it.required("agentTaskJson"),id))
    }
    override suspend fun getAll() = text.read { text.restoreAllSessions(raw.getAll()) }
    override suspend fun getById(id: String) = text.read { raw.getById(id)?.let { text.restore(it) } }
    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeById(id: String) = raw.observeById(id)
        .conflate()
        .mapLatest { getById(id) }
        .flowOn(Dispatchers.IO)
    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeByArchive(archived: Boolean) = raw.observeByArchive(archived)
        .conflate()
        .mapLatest { rows ->
            if (rows.isEmpty()) return@mapLatest emptyList()
            val externalKeys = text.externalFieldKeysReadOnly("chat_sessions")
            val needsRestore = externalKeys.isNotEmpty() && rows.any { row ->
                (row.id to "compactedSummary") in externalKeys ||
                    (row.id to "customSystemPrompt") in externalKeys ||
                    (row.id to "branchSelectionsJson") in externalKeys ||
                    (row.id to "agentTaskJson") in externalKeys
            }
            if (!needsRestore) rows
            else text.read { text.restoreAllSessions(rows) }
        }
        .flowOn(Dispatchers.IO)
    override fun observeLightByArchive(archived: Boolean, limit: Int) = raw.observeLightByArchive(archived, limit)
        .conflate()
        .flowOn(Dispatchers.IO)
    override fun observeLightArchivedInFolder(folderId: String, limit: Int) = raw.observeLightArchivedInFolder(folderId, limit)
        .conflate()
        .flowOn(Dispatchers.IO)
    override fun observeCountByArchive(archived: Boolean) = raw.observeCountByArchive(archived)
        .conflate()
        .flowOn(Dispatchers.IO)
    override fun observeArchivedCountsByFolder() = raw.observeArchivedCountsByFolder()
        .conflate()
        .flowOn(Dispatchers.IO)
    override suspend fun getLightAll() = raw.getLightAll()
    override suspend fun search(query: String) = text.read {
        val matched=db.messageDao().searchMessages(query,Int.MAX_VALUE).mapTo(mutableSetOf()) { it.sessionId }
        getAll().filter { it.title.contains(query,ignoreCase=true) || it.id in matched }
    }
    override suspend fun updateCompaction(id: String,summary: String,upToOrder: Int,tokens: Int,ts: Long) =
        text.write("chat_sessions",id,mapOf("compactedSummary" to summary)) { raw.updateCompaction(id,it.required("compactedSummary"),upToOrder,tokens,ts) }
    override suspend fun updateBranchSelections(id: String,branchSelectionsJson: String,ts: Long) =
        text.write("chat_sessions",id,mapOf("branchSelectionsJson" to branchSelectionsJson)) { raw.updateBranchSelections(id,it.required("branchSelectionsJson"),ts) }

    override suspend fun insertCompactionCheckpoint(checkpoint: CompactionCheckpointEntity) =
        text.write("compaction_checkpoints",checkpoint.id,checkpoint.texts()) { raw.insertCompactionCheckpoint(checkpoint.withTexts(it)) }
    override suspend fun allCompactionCheckpoints() = text.read { text.restoreAllCheckpoints(raw.allCompactionCheckpoints()) }
    override suspend fun latestCompactionCheckpoint(sessionId: String) = text.read { raw.latestCompactionCheckpoint(sessionId)?.let { text.restore(it) } }
    override suspend fun importCompactionCheckpoints(checkpoints: List<CompactionCheckpointEntity>) = text.read {
        for(row in checkpoints) {
            val exists=db.openHelper.writableDatabase.query("SELECT 1 FROM compaction_checkpoints WHERE id = ?",arrayOf(row.id)).use { it.moveToFirst() }
            if(!exists) text.write("compaction_checkpoints",row.id,row.texts()) { raw.importCompactionCheckpoints(listOf(row.withTexts(it))) }
        }
    }
    // The raw DAO's default implementations cannot compare hydrated summaries, so run these here.
    override suspend fun applyCompactionCheckpoint(checkpoint: CompactionCheckpointEntity,tokensAfter: Int) = text.read {
        val current=getById(checkpoint.sessionId) ?: error("Chat no longer exists")
        check(current.compactedSummary == checkpoint.previousSummary && current.compactedUpToOrder == checkpoint.previousUpToOrder) { "Context changed during compaction; the original history was kept" }
        insertCompactionCheckpoint(checkpoint)
        updateCompaction(checkpoint.sessionId,checkpoint.appliedSummary,checkpoint.appliedUpToOrder,tokensAfter)
    }
    override suspend fun applyBranchCompactionCheckpoint(checkpoint: CompactionCheckpointEntity,tokensAfter: Int,expectedBranch: String,expectedRunId: String?) = text.read {
        CompactionOwnership.requireCurrent(getById(checkpoint.sessionId) ?: error("Chat no longer exists"),checkpoint,expectedBranch,expectedRunId)
        applyCompactionCheckpoint(checkpoint,tokensAfter)
    }
    override suspend fun undoLatestCompaction(sessionId: String): Boolean = text.read {
        val checkpoint=latestCompactionCheckpoint(sessionId) ?: return@read false
        val current=getById(sessionId) ?: return@read false
        check(current.compactedSummary == checkpoint.appliedSummary && current.compactedUpToOrder == checkpoint.appliedUpToOrder) { "Context has changed since this checkpoint; no history was overwritten" }
        updateCompaction(sessionId,checkpoint.previousSummary,checkpoint.previousUpToOrder,checkpoint.previousTokens)
        markCompactionRestored(checkpoint.id)
        true
    }
}

internal class LosslessFileSnapshotDao(private val raw: FileSnapshotDao,private val text: LargeTextStorage) : FileSnapshotDao by raw {
    override suspend fun upsert(snapshot: FileSnapshotEntity) = text.write("file_snapshots",snapshot.id,snapshot.texts()) { raw.upsert(snapshot.withTexts(it)) }
    override suspend fun getById(id: String) = text.read { raw.getById(id)?.let { text.restore(it) } }
    override suspend fun getRecentForSession(sessionId: String,limit: Int) = text.read { text.restoreAllSnapshots(raw.getRecentForSession(sessionId,limit)) }
    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeForSession(sessionId: String) = raw.observeForSession(sessionId)
        .conflate()
        .mapLatest {
            // The public interface does not need an extra generated raw query just for this re-read.
            getRecentForSession(sessionId,Int.MAX_VALUE)
        }
        .flowOn(Dispatchers.IO)
}
