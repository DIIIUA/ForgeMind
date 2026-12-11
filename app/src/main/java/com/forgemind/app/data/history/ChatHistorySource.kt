package com.forgemind.app.data.history

import androidx.room.withTransaction
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.mapLatest
import com.forgemind.app.agent.ContextExclusionPolicy
import com.forgemind.app.data.db.*
import com.forgemind.app.data.model.ConversationBranching
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

/** Headers are graph/exclusion data, never an outgoing model message. Bodies stay in the canonical DB. */
data class HistoryMessageHeader(val graph: ChatMessageEntity, val contentHash: String,
    val revision:String="",val longContent:Boolean=false,
    val handoffTarget:com.forgemind.app.agent.HandoffModel?=null)

data class ChatHistorySnapshot(val session: ChatSessionEntity, val headers: List<HistoryMessageHeader>) {
    fun branch(parentId: String? = null): List<HistoryMessageHeader> {
        val path = ConversationBranching.resolve(headers.map { it.graph },session.branchSelectionsJson).activeMessages
        val end = if(parentId == null) path.size else path.indexOfFirst { it.id == parentId } + 1
        // A missing parent is not permission to switch to a different path.
        val eligible = ContextExclusionPolicy.eligible(path.take(end.coerceAtLeast(0))).map { it.id }.toSet()
        val byId = headers.associateBy { it.graph.id }
        return path.take(end.coerceAtLeast(0)).filter { it.id in eligible }.map { byId.getValue(it.id) }
    }
}

class ChatHistorySource(private val db: ForgeMindDatabase) : LazyHistorySource {
    private val large = LargeTextStorage(db)

    /** Read one small archive proof, never previous large summaries or every checkpoint in the app. */
    suspend fun archiveCheckpoint(id:String):com.forgemind.app.agent.ArchiveCheckpointProof? = db.withTransaction {
        db.openHelper.readableDatabase.query(
            "SELECT id,sessionId,appliedSummary,appliedUpToOrder,restored FROM compaction_checkpoints WHERE id=?",arrayOf(id)).use {c ->
            if(!c.moveToFirst()) null else com.forgemind.app.agent.ArchiveCheckpointProof(
                c.getString(0),c.getString(1),c.getString(2),c.getInt(3),c.getInt(4)!=0)
        }
    }

    /** Export/copy can reorder checkpoints sharing a timestamp. Undo the applied state, not a rowid. */
    suspend fun undoMatchingCompaction(sessionId:String):Boolean = db.withTransaction {
        val session=db.sessionDao().getById(sessionId) ?: return@withTransaction false
        var selected:String?=null
        db.openHelper.readableDatabase.query(
            "SELECT id,appliedSummary FROM compaction_checkpoints WHERE sessionId=? AND restored=0 AND appliedUpToOrder=? ORDER BY createdAt DESC,rowid DESC",
            arrayOf(sessionId,session.compactedUpToOrder)).use {c ->
            while(c.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val id=c.getString(0)
                if(large.text("compaction_checkpoints",id,"appliedSummary",c.getString(1))==session.compactedSummary) {
                    selected=id;break
                }
            }
        }
        val id=selected ?: return@withTransaction false
        data class Previous(val summary:String,val cutoff:Int,val tokens:Int)
        val previous=db.openHelper.readableDatabase.query(
            "SELECT previousSummary,previousUpToOrder,previousTokens FROM compaction_checkpoints WHERE id=? AND sessionId=?",
            arrayOf(id,sessionId)).use {c ->
            check(c.moveToFirst()) {"Точка отмены изменилась; история сохранена"}
            Previous(checkNotNull(large.text("compaction_checkpoints",id,"previousSummary",c.getString(0))) {
                "Точка отмены повреждена; текущее состояние сохранено"
            },c.getInt(1),c.getInt(2))
        }
        db.sessionDao().updateCompaction(sessionId,previous.summary,previous.cutoff,previous.tokens)
        db.sessionDao().markCompactionRestored(id)
        true
    }

    suspend fun hasAnyMessages(sessionId: String): Boolean = db.withTransaction {
        db.openHelper.readableDatabase.query(
            "SELECT 1 FROM chat_messages WHERE sessionId=? LIMIT 1",
            arrayOf(sessionId)
        ).use { c -> c.moveToFirst() }
    }

    private fun readHeaderRows(sessionId: String, job: kotlin.coroutines.CoroutineContext): Pair<List<HistoryMessageHeader>, Boolean> {
        val rows = mutableListOf<HistoryMessageHeader>()
        var missingMeta = false
        db.openHelper.readableDatabase.query(HEADER_SQL, arrayOf(sessionId)).use { c ->
            while (c.moveToNext()) {
                job.ensureActive()
                if (c.isNull(11) || c.isNull(12)) {
                    missingMeta = true
                    break
                }
                val id = c.getString(0)
                val ids = c.getString(10)
                rows += HistoryMessageHeader(
                    ChatMessageEntity(
                        id = id, sessionId = sessionId, orderIndex = c.getInt(1),
                        role = c.getString(2), parentMessageId = if (c.isNull(3)) null else c.getString(3),
                        toolCallId = if (c.isNull(4)) null else c.getString(4), toolName = if (c.isNull(5)) null else c.getString(5),
                        isStreaming = c.getInt(6) != 0, isError = c.getInt(7) != 0, excludedFromContext = c.getInt(8) != 0,
                        createdAt = c.getLong(9), toolCallsJson = ids, providerId = if (c.isNull(15)) null else c.getString(15),
                        modelId = if (c.isNull(16)) null else c.getString(16), assistantId = if (c.isNull(17)) null else c.getString(17),
                        promptTokens = c.getInt(18), completionTokens = c.getInt(19),
                        attachmentsJson = if (c.getInt(13) != 0) "[{\"mimeType\":\"image/unknown\"}]" else "[]"
                    ),
                    c.getString(11), c.getString(12), c.getInt(14) != 0,
                    if (c.isNull(20) || c.isNull(21)) null else com.forgemind.app.agent.HandoffModel(c.getString(20), c.getString(21))
                )
            }
        }
        return rows to missingMeta
    }

    override suspend fun snapshot(sessionId: String): ChatHistorySnapshot? = db.withTransaction {
        val job = currentCoroutineContext()
        job.ensureActive()
        val session = db.sessionDao().getById(sessionId) ?: return@withTransaction null
        val (initialRows, missingMeta) = readHeaderRows(sessionId, job)
        val rows = if (!missingMeta) {
            initialRows
        } else {
            MessageReadMetadataSql.repairMissing(db.openHelper.writableDatabase)
            val (repairedRows, stillMissing) = readHeaderRows(sessionId, job)
            check(!stillMissing) { "Message metadata unavailable; original retained" }
            repairedRows
        }
        ChatHistorySnapshot(session, rows)
    }

    suspend fun content(header: HistoryMessageHeader): String {
        var resyncTarget: Pair<ChatMessageEntity, String>? = null
        val text = db.withTransaction {
            val m = header.graph
            checkRevision(header)
            val inline = db.openHelper.readableDatabase.query(
                "SELECT content FROM chat_messages WHERE sessionId=? AND id=?", arrayOf(m.sessionId, m.id)
            ).use { c ->
                check(c.moveToFirst()) { "History source was removed" }; c.getString(0)
            }
            val value = large.text("chat_messages", m.id, "content", inline).orEmpty()
            val actualHash = LargeTextCodec.hash(value.toByteArray(Charsets.UTF_8))
            if (actualHash != header.contentHash) {
                val full = db.messageDao().getMessage(m.sessionId, m.id) ?: throw StaleHistorySnapshotException()
                resyncTarget = full to LargeTextCodec.hash(full.content.toByteArray(Charsets.UTF_8))
                null
            } else {
                value
            }
        }
        val stale = resyncTarget
        if (stale != null) {
            resyncProjections(listOf(stale))
            throw StaleHistorySnapshotException()
        }
        return requireNotNull(text)
    }

    override suspend fun hydrate(headers: List<HistoryMessageHeader>): List<ChatMessageEntity> {
        if (headers.isEmpty()) return emptyList()
        var resyncTargets: MutableList<Pair<ChatMessageEntity, String>>? = null
        val rows = db.withTransaction {
            val externalKeys = large.externalFieldKeys("chat_messages")
            val sessionIds = headers.mapTo(linkedSetOf()) { it.graph.sessionId }
            val revisionsById = HashMap<String, String>(headers.size * 2)
            for (sid in sessionIds) {
                db.openHelper.readableDatabase.query(
                    "SELECT r.id, r.revision FROM message_read_metadata r INNER JOIN chat_messages m ON r.id = m.id WHERE m.sessionId = ?",
                    arrayOf(sid)
                ).use { c ->
                    while (c.moveToNext()) revisionsById[c.getString(0)] = c.getString(1)
                }
            }
            headers.map { h ->
                currentCoroutineContext().ensureActive()
                if (h.revision.isNotEmpty() && revisionsById[h.graph.id] != h.revision) {
                    throw StaleHistorySnapshotException()
                }
                val rawRow = db.rawGetMessage(h.graph.sessionId, h.graph.id) ?: throw StaleHistorySnapshotException()
                val m = large.restore(rawRow, externalKeys)
                if (m.excludedFromContext != h.graph.excludedFromContext || m.parentMessageId != h.graph.parentMessageId ||
                    m.isStreaming != h.graph.isStreaming || m.isError != h.graph.isError) throw StaleHistorySnapshotException()
                // message_read_metadata is a disposable projection; if its cached contentHash drifted
                // (e.g. legacy inline NUL/surrogate encoding mismatch), rebuild the projection in a
                // committed transaction and ask callers to re-snapshot instead of permanently bricking the chat.
                val actualHash = LargeTextCodec.hash(m.content.toByteArray(Charsets.UTF_8))
                if (actualHash != h.contentHash) {
                    val targets = resyncTargets ?: mutableListOf<Pair<ChatMessageEntity, String>>().also { resyncTargets = it }
                    targets += m to actualHash
                }
                m
            }
        }
        val stale = resyncTargets
        if (!stale.isNullOrEmpty()) {
            resyncProjections(stale)
            throw StaleHistorySnapshotException()
        }
        return rows
    }

    private suspend fun resyncProjections(targets: List<Pair<ChatMessageEntity, String>>) {
        db.withTransaction {
            val sqlite = db.openHelper.writableDatabase
            if (!sqlite.isReadOnly) {
                for ((row, actualHash) in targets) {
                    MessageReadMetadataSql.put(sqlite, MessageReadMetadataSql.from(row, actualHash))
                }
            }
        }
    }

    suspend fun sessionIds(): Set<String> = db.withTransaction {
        db.openHelper.readableDatabase.query("SELECT id FROM chat_sessions").use { c ->
            buildSet { while(c.moveToNext()) add(c.getString(0)) }
        }
    }

    private fun checkRevision(header:HistoryMessageHeader) {
        if(header.revision.isEmpty()) return
        val fresh=db.openHelper.readableDatabase.query("SELECT revision FROM message_read_metadata WHERE id=?",arrayOf(header.graph.id)).use { c ->
            if(c.moveToFirst()) c.getString(0) else null
        }
        if(fresh!=header.revision) throw StaleHistorySnapshotException()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observe(sessionId:String):kotlinx.coroutines.flow.Flow<ChatHistorySnapshot?> = db.invalidationTracker
        .createFlow("chat_messages","message_read_metadata","chat_sessions","large_text_fields","large_text_chunks",emitInitialState=true)
        .conflate().mapLatest { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { snapshot(sessionId) } }

    companion object {
        const val HEADER_SQL = "SELECT m.id,m.orderIndex,m.role,m.parentMessageId,m.toolCallId,m.toolName,m.isStreaming,m.isError,m.excludedFromContext,m.createdAt,r.toolIdsJson,r.contentHash,r.revision,r.hasImage,r.longContent,m.providerId,m.modelId,m.assistantId,m.promptTokens,m.completionTokens,r.handoffProvider,r.handoffModel FROM chat_messages m LEFT JOIN message_read_metadata r ON r.id=m.id WHERE m.sessionId=? ORDER BY m.orderIndex,m.createdAt"
    }
}
