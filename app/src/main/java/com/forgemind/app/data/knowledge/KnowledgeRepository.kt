package com.forgemind.app.data.knowledge

import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.memory.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import java.util.PriorityQueue

class KnowledgeRepository(
    private val db: ForgeMindDatabase,
    val sources: KnowledgeSourceStore,
    private val semantic: LocalSemanticSearch? = null
) {
    private val dao get() = db.knowledgeDao()
    suspend fun context(chatId: String, provider: String? = null, model: String? = null) =
        MemoryRepository(db).context(chatId, provider, model)
    private suspend fun checkContext(context: MemoryContext) {
        val chat = db.sessionDao().getById(context.chatId) ?: error("Chat no longer exists")
        check(chat.folderId == context.folderId) { "Chat folder changed; repeat the operation" }
    }
    private fun allowed(context: MemoryContext, doc: KnowledgeDocumentEntity) = context.allows(doc.scopeType, doc.scopeKey)
    suspend fun getDocument(context: MemoryContext, id: String, includeDisabled: Boolean = true): KnowledgeDocumentEntity? = db.withTransaction {
        checkContext(context)
        dao.document(id)?.takeIf { allowed(context, it) && (it.enabled || includeDisabled) }
    }
    suspend fun list(context: MemoryContext, limit: Int = 100, offset: Int = 0, includeDisabled: Boolean = false) = db.withTransaction {
        checkContext(context)
        dao.visible(context.chatId, context.folderId, context.assistantId, context.modelKey,
            limit.coerceIn(1, 100), offset.coerceAtLeast(0), includeDisabled)
    }
    suspend fun index(context: MemoryContext, scope: MemoryScope, title: String, name: String, sourceRef: String,
                      bytes: ByteArray, id: String? = null, expectedRevision: Long? = null): KnowledgeDocumentEntity = withContext(Dispatchers.IO) {
        val docId = id ?: dao.bySource(scope.name, context.key(scope), sourceRef)?.id ?: KnowledgePolicy.documentId(context, scope, sourceRef)
        val job = currentCoroutineContext()
        val text = withContext(Dispatchers.Default) { KnowledgeDocumentReader.extract(name, bytes) { job.ensureActive() } }
        val chunked = KnowledgePolicy.chunks(docId, title.trim(), text)
        val candidate = KnowledgeDocumentEntity(docId, scope.name, context.key(scope),
            chatId = if (scope == MemoryScope.CHAT) context.chatId else null,
            folderId = if (scope == MemoryScope.FOLDER) context.folderId else null,
            assistantId = if (scope == MemoryScope.ASSISTANT) context.assistantId else null,
            title = title.trim(), sourceName = name, sourceRef = sourceRef,
            sourceHash = KnowledgePolicy.sha(bytes), textHash = KnowledgePolicy.hash(text), sourceBytes = bytes.size,
            textChars = text.length, chunkCount = chunked.size)
        KnowledgePolicy.validateDocument(candidate)
        KnowledgeSourceStore.mutationLock.withLock {
            sources.put(bytes)
            var oldHash: String? = null
            try {
                db.withTransaction {
                    checkContext(context)
                    if (scope == MemoryScope.ASSISTANT) {
                        check(db.assistantDao().get(context.key(scope)) != null) { "Assistant no longer exists" }
                    }
                    val old = dao.document(docId)
                    oldHash = old?.sourceHash
                    if (old != null) {
                        check(allowed(context, old) && old.scopeType == scope.name && old.scopeKey == context.key(scope)) { "Document is not in this scope" }
                        if (expectedRevision == null) {
                            check(old.sourceHash == candidate.sourceHash && old.textHash == candidate.textHash &&
                                old.title == candidate.title && old.sourceRef == candidate.sourceRef) { "Document exists; read its revision before replacing it" }
                            return@withTransaction old
                        }
                        check(old.revision == expectedRevision) { "Document changed; reopen it before reindexing" }
                    } else check(expectedRevision == null) { "Document was removed" }
                    val next = candidate.copy(revision = (old?.revision ?: 0) + 1,
                        enabled = old?.enabled ?: true, createdAt = old?.createdAt ?: candidate.createdAt)
                    if (old == null) dao.insert(next) else { dao.deleteChunks(docId); dao.update(next) }
                    dao.insertChunks(chunked)
                    next
                }
            } finally {
                withContext(NonCancellable) {
                    for (hash in listOfNotNull(oldHash, candidate.sourceHash).distinct())
                        if (dao.sourceReferences(hash) == 0) sources.file(hash).delete()
                }
            }
        }
    }
    suspend fun setEnabled(context: MemoryContext, id: String, revision: Long, enabled: Boolean): KnowledgeDocumentEntity = db.withTransaction {
        checkContext(context)
        val doc = dao.document(id) ?: error("Document removed")
        check(allowed(context, doc) && doc.revision == revision) { "Document changed; refresh the list" }
        val updated = doc.copy(enabled = enabled, revision = doc.revision + 1, updatedAt = System.currentTimeMillis())
        dao.update(updated)
        updated
    }
    suspend fun remove(context: MemoryContext, id: String, revision: Long) = withContext(Dispatchers.IO) {
        KnowledgeSourceStore.mutationLock.withLock {
            val hash = db.withTransaction {
                checkContext(context)
                val doc = dao.document(id) ?: return@withTransaction null
                check(allowed(context, doc) && doc.revision == revision) { "Document changed; refresh the list" }
                dao.delete(id); doc.sourceHash
            }
            withContext(NonCancellable) {
                if (hash != null && dao.sourceReferences(hash) == 0) sources.file(hash).delete()
            }
        }
    }
    /** Removes app-owned source copies whose owning chats/folders/assistants were deleted via cascade. */
    suspend fun pruneUnreferencedSources(): Int = withContext(Dispatchers.IO) {
        KnowledgeSourceStore.mutationLock.withLock {
            val files = sources.directory.listFiles()?.filter { it.isFile && it.name.matches(Regex("[a-f0-9]{64}")) }.orEmpty()
            var removed = 0
            for (file in files) {
                currentCoroutineContext().ensureActive()
                if (dao.sourceReferences(file.name) == 0) {
                    if (file.delete()) removed++
                }
            }
            removed
        }
    }
    suspend fun read(context: MemoryContext, citation: String, includeDisabled: Boolean = false,
                     sourceMessageId: String? = null): KnowledgeHit = db.withTransaction {
        checkContext(context)
        val (originalId, revision, ordinal) = KnowledgePolicy.parseCitation(citation)
        val id = if (sourceMessageId == null) originalId else {
            val links = com.forgemind.app.data.archive.ArchiveCopyLinks
            links.resolve(db.messageDao().getMessage(context.chatId, links.rowId(context.chatId)),
                db.messageDao().getMessage(context.chatId, sourceMessageId), context.chatId, originalId)
        }
        val doc = dao.document(id)?.takeIf { allowed(context, it) && (it.enabled || includeDisabled) }
            ?: error("Source not available in this scope")
        check(doc.revision == revision) { "Source revision changed; search again. Old citations never point to new text" }
        val chunk = dao.chunk(id, ordinal) ?: error("Fragment removed")
        hit(doc, chunk, 0.0)
    }
    private data class Candidate(val chunk: KnowledgeChunkEntity, val document: KnowledgeDocumentEntity, val score: Double)
    private fun hit(doc: KnowledgeDocumentEntity, chunk: KnowledgeChunkEntity, score: Double) = KnowledgeHit(
        KnowledgePolicy.citation(doc, chunk), doc.id, doc.revision, doc.title, doc.sourceName,
        doc.sourceHash, chunk.ordinal, chunk.startLine, chunk.endLine, chunk.text, score)
    suspend fun search(context: MemoryContext, query: String, mode: String = "auto", documentId: String? = null,
                       limit: Int = 6, candidateOffset: Int = 0, candidateLimit: Int = 128): KnowledgeSearchResult = withContext(Dispatchers.IO) {
        require(mode in setOf("auto", "text", "semantic"))
        require(query.isNotBlank() && query.length <= 8000 && candidateOffset >= 0)
        val requested = limit.coerceIn(1, 20)
        var total = 0
        val candidates = db.withTransaction {
            checkContext(context)
            if (documentId != null) check(dao.document(documentId)?.let { allowed(context, it) && it.enabled } == true) { "Source not available in this scope" }
            val rows: List<Pair<KnowledgeChunkEntity, Double>> = if (mode == "semantic") {
                check(semantic?.ready?.value == true) { "Download the local search model first" }
                total = dao.candidateCount(context.chatId, context.folderId, context.assistantId, context.modelKey, documentId)
                dao.candidates(context.chatId, context.folderId, context.assistantId, context.modelKey,
                    documentId, candidateLimit.coerceIn(1, 512), candidateOffset).map { it to 0.0 }
            } else {
                val match = KnowledgePolicy.matchQuery(query)
                val top = PriorityQueue<Pair<Long, Double>>(compareBy<Pair<Long, Double>> { it.second }.thenByDescending { it.first })
                if (match.isNotBlank()) db.openHelper.writableDatabase.query(SimpleSQLiteQuery(KnowledgeSql.SEARCH,
                    arrayOf(match, context.chatId, context.folderId, context.assistantId, context.modelKey, documentId, documentId))).use { cursor ->
                    while (cursor.moveToNext()) {
                        currentCoroutineContext().ensureActive()
                        total++
                        top.add(cursor.getLong(0) to KnowledgePolicy.lexicalScore(cursor.getBlob(1)))
                        if (top.size > 64) top.poll()
                    }
                }
                val scores = top.toMap()
                if (scores.isEmpty()) emptyList() else dao.byRowIds(scores.keys.toList()).map { it to scores.getValue(it.rowid) }
            }
            val documents = rows.map { it.first.documentId }.distinct().associateWith { requireNotNull(dao.document(it)) }
            rows.map { (chunk, score) -> Candidate(chunk, documents.getValue(chunk.documentId), score) }
                .sortedWith(compareByDescending<Candidate> { it.score }.thenBy { it.chunk.rowid })
        }
        var ranked = candidates
        var effectiveMode = "text_fts4"
        var reranked = 0
        if (mode == "semantic" || mode == "auto" && semantic?.ready?.value == true && candidates.isNotEmpty()) {
            val toRank = if (mode == "semantic") candidates else candidates.take(32)
            try {
                val scores = requireNotNull(semantic).rank(query, toRank.map {
                    SemanticDocument(it.chunk.rowid.toString(), it.chunk.title + "\n" + it.chunk.text)
                })
                val order = scores.mapIndexed { index, score -> score.id to index }.toMap()
                val values = scores.associate { it.id to it.score }
                ranked = toRank.mapIndexed { index, value -> value.copy(score = if (mode == "semantic")
                    values.getValue(value.chunk.rowid.toString()).toDouble()
                    else 1.0 / (61 + index) + 1.0 / (61 + order.getValue(value.chunk.rowid.toString()))) }
                    .sortedWith(compareByDescending<Candidate> { it.score }.thenBy { it.chunk.rowid })
                effectiveMode = if (mode == "semantic") "semantic_local_window" else "hybrid_local_rerank"
                reranked = toRank.size
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (mode == "semantic") throw failure
                effectiveMode = "text_fts4_semantic_unavailable"
            }
        }
        db.withTransaction {
            checkContext(context)
            // Every candidate used for ranking must still belong to its visible, enabled revision.
            for (doc in candidates.map { it.document }.distinctBy { it.id })
                check(dao.document(doc.id) == doc && doc.enabled && allowed(context, doc)) { "Knowledge changed during search; repeat it" }
        }
        KnowledgeSearchResult(effectiveMode, ranked.take(requested).map { hit(it.document, it.chunk, it.score) },
            total, candidates.size, reranked,
            if (mode == "semantic") (candidateOffset + candidates.size).takeIf { candidates.isNotEmpty() && it < total } else null,
            if (mode == "semantic") "Semantic search covers this candidate window only; continue nextCandidateOffset and merge scores for whole-library search."
            else "FTS searched all visible enabled fragments; auto reranks up to 32 of the best 64 lexical candidates locally. No OCR. No document text is sent to an embedding service.")
    }
    suspend fun requestBlock(context: MemoryContext, query: String, budgetTokens: Int): String {
        if (query.isBlank()) return ""
        return KnowledgePolicy.prompt(search(context, query.take(8000), limit = 4), budgetTokens, query.take(8000))
    }
    suspend fun snapshots(): List<KnowledgeArchiveDocument> = db.withTransaction {
        dao.allDocuments().map { doc -> KnowledgeArchiveDocument(doc, dao.chunks(doc.id).map { it.copy(rowid = 0) }) }
    }
    /** Called inside archive's transaction; existing documents win and never mix fragment revisions. */
    suspend fun importSnapshot(snapshot: KnowledgeArchiveDocument): Boolean {
        KnowledgePolicy.validateArchive(snapshot)
        val old = dao.document(snapshot.document.id)
        if (old != null) {
            require(old.scopeType == snapshot.document.scopeType && old.scopeKey == snapshot.document.scopeKey) { "Knowledge ID belongs to another scope" }
            return false
        }
        dao.insert(snapshot.document)
        dao.insertChunks(snapshot.chunks)
        val restored = KnowledgeArchiveDocument(requireNotNull(dao.document(snapshot.document.id)),
            dao.chunks(snapshot.document.id).map { it.copy(rowid = 0) })
        check(restored == snapshot) { "Knowledge restoration verification failed" }
        return true
    }
}
