package com.forgemind.app.data.knowledge

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface KnowledgeDao {
    @Query("SELECT * FROM knowledge_documents WHERE " + KnowledgeSql.VISIBLE + " AND (enabled = 1 OR :includeDisabled) ORDER BY updatedAt DESC, id LIMIT :limit OFFSET :offset")
    suspend fun visible(chat: String, folder: String?, assistant: String?, model: String, limit: Int = 100, offset: Int = 0, includeDisabled: Boolean = false): List<KnowledgeDocumentEntity>
    @Query("SELECT COUNT(*) FROM knowledge_documents WHERE enabled = 1 AND " + KnowledgeSql.VISIBLE)
    suspend fun countVisible(chat: String, folder: String?, assistant: String?, model: String): Int
    @Query("SELECT * FROM knowledge_documents WHERE id = :id")
    suspend fun document(id: String): KnowledgeDocumentEntity?
    @Query("SELECT * FROM knowledge_documents WHERE scopeType = :scope AND scopeKey = :key AND sourceRef = :source ORDER BY updatedAt DESC, id LIMIT 1")
    suspend fun bySource(scope: String, key: String, source: String): KnowledgeDocumentEntity?
    @Query("SELECT * FROM knowledge_documents ORDER BY id")
    suspend fun allDocuments(): List<KnowledgeDocumentEntity>
    @Query("SELECT * FROM knowledge_chunks WHERE documentId = :id ORDER BY ordinal")
    suspend fun chunks(id: String): List<KnowledgeChunkEntity>
    @Query("SELECT * FROM knowledge_chunks WHERE documentId = :id AND ordinal = :ordinal")
    suspend fun chunk(id: String, ordinal: Int): KnowledgeChunkEntity?
    @Query("SELECT * FROM knowledge_chunks WHERE rowid IN (:ids)")
    suspend fun byRowIds(ids: List<Long>): List<KnowledgeChunkEntity>
    @Query("SELECT * FROM knowledge_chunks WHERE documentId IN (SELECT id FROM knowledge_documents WHERE enabled = 1 AND " + KnowledgeSql.VISIBLE + ") AND (:document IS NULL OR documentId = :document) ORDER BY documentId, ordinal LIMIT :limit OFFSET :offset")
    suspend fun candidates(chat: String, folder: String?, assistant: String?, model: String, document: String?, limit: Int, offset: Int): List<KnowledgeChunkEntity>
    @Query("SELECT COUNT(*) FROM knowledge_chunks WHERE documentId IN (SELECT id FROM knowledge_documents WHERE enabled = 1 AND " + KnowledgeSql.VISIBLE + ") AND (:document IS NULL OR documentId = :document)")
    suspend fun candidateCount(chat: String, folder: String?, assistant: String?, model: String, document: String?): Int
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insert(document: KnowledgeDocumentEntity)
    @Update suspend fun update(document: KnowledgeDocumentEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertChunks(chunks: List<KnowledgeChunkEntity>)
    @Query("DELETE FROM knowledge_chunks WHERE documentId = :id") suspend fun deleteChunks(id: String)
    @Query("DELETE FROM knowledge_documents WHERE id = :id") suspend fun delete(id: String)
    @Query("SELECT COUNT(*) FROM knowledge_documents WHERE sourceHash = :hash") suspend fun sourceReferences(hash: String): Int
}
