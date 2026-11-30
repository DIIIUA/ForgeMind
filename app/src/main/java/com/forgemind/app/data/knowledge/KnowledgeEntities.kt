package com.forgemind.app.data.knowledge

import androidx.room.*
import com.forgemind.app.data.db.*
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "knowledge_documents", foreignKeys = [
    ForeignKey(entity = ChatSessionEntity::class, parentColumns = ["id"], childColumns = ["chatId"], onDelete = ForeignKey.CASCADE),
    ForeignKey(entity = ChatFolderEntity::class, parentColumns = ["id"], childColumns = ["folderId"], onDelete = ForeignKey.CASCADE),
    ForeignKey(entity = AssistantProfileEntity::class, parentColumns = ["id"], childColumns = ["assistantId"], onDelete = ForeignKey.CASCADE)
], indices = [Index("chatId"), Index("folderId"), Index("assistantId"), Index(value = ["scopeType", "scopeKey"]), Index("sourceHash")])
data class KnowledgeDocumentEntity(
    @PrimaryKey val id: String,
    val scopeType: String, val scopeKey: String,
    val chatId: String? = null, val folderId: String? = null, val assistantId: String? = null,
    val title: String, val sourceName: String, val sourceRef: String,
    val sourceHash: String, val textHash: String, val sourceBytes: Int, val textChars: Int,
    val chunkCount: Int, val revision: Long = 1, val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(), val updatedAt: Long = createdAt
)

@Serializable
@Entity(tableName = "knowledge_chunks", foreignKeys = [
    ForeignKey(entity = KnowledgeDocumentEntity::class, parentColumns = ["id"], childColumns = ["documentId"], onDelete = ForeignKey.CASCADE)
], indices = [Index(value = ["documentId", "ordinal"], unique = true)])
data class KnowledgeChunkEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "rowid") val rowid: Long = 0,
    val documentId: String, val ordinal: Int, val startChar: Int, val endChar: Int,
    val startLine: Int, val endLine: Int, val title: String, val text: String
)

/** Derived index. Only the content entity is written; Room maintains its FTS triggers. */
@Fts4(contentEntity = KnowledgeChunkEntity::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "knowledge_fts")
data class KnowledgeFtsEntity(val title: String, val text: String)

@Serializable
data class KnowledgeArchiveDocument(val document: KnowledgeDocumentEntity, val chunks: List<KnowledgeChunkEntity>)

@Serializable
data class KnowledgeHit(val citation: String, val documentId: String, val revision: Long,
    val title: String, val sourceName: String, val sourceHash: String, val ordinal: Int,
    val startLine: Int, val endLine: Int, val text: String, val score: Double)

@Serializable
data class KnowledgeSearchResult(val mode: String, val hits: List<KnowledgeHit>,
    val matchedChunks: Int, val candidateChunks: Int, val rerankedChunks: Int = 0,
    val nextCandidateOffset: Int? = null, val note: String = "")
