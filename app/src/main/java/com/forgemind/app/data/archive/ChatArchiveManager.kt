package com.forgemind.app.data.archive

import com.forgemind.app.data.knowledge.*
import kotlinx.coroutines.sync.withLock
import com.forgemind.app.data.db.ChatFolderEntity
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.ConversationBranching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.InputStream
import java.io.OutputStream

@Serializable
data class ChatArchiveBundle(
    val formatVersion: Int = 10,
    val exportedAt: Long = System.currentTimeMillis(),
    val folders: List<ChatFolderEntity> = emptyList(),
    val sessions: List<ChatSessionEntity> = emptyList(),
    val messages: List<ChatMessageEntity> = emptyList(),
    val compactionCheckpoints: List<com.forgemind.app.data.db.CompactionCheckpointEntity> = emptyList(),
    val assistants: List<com.forgemind.app.data.db.AssistantProfileEntity> = emptyList(),
    val memoryNotes: List<com.forgemind.app.data.db.MemoryNoteEntity> = emptyList(),
    val memoryProposals: List<com.forgemind.app.data.db.MemoryProposalEntity> = emptyList(),
    val schedules: List<com.forgemind.app.scheduling.ScheduledPrompt> = emptyList(),
    val snapshots: List<com.forgemind.app.data.db.FileSnapshotEntity> = emptyList(),
    val attachmentPaths: Map<String, String> = emptyMap(),
    val missingAttachments: List<MissingArchiveAttachment> = emptyList(),
    val knowledgeDocuments: List<KnowledgeArchiveDocument> = emptyList(),
    val missingKnowledgeSources: List<String> = emptyList(),
    val usageAttempts: List<com.forgemind.app.data.usage.UsageAttemptRecord> = emptyList()
)

@Serializable
data class MissingArchiveAttachment(val messageId: String, val attachmentId: String, val name: String)

data class ArchiveImportStats(
    val foldersImported: Int,
    val sessionsImported: Int,
    val messagesImported: Int,
    val filesRestored: Int,
    val warnings: List<String> = emptyList(),
    val integrityVerified: Boolean = false,
    val verifiedEntities: Int = 0
)

class ChatArchiveManager(
    private val db: ForgeMindDatabase,
    private val chatFilesDir: File,
    private val features: com.forgemind.app.data.prefs.ConversationFeatureStore? = null,
    private val knowledge: KnowledgeRepository = KnowledgeRepository(db,
        KnowledgeSourceStore(File(chatFilesDir.parentFile, "knowledge_sources"))),
    private val attachmentCacheDir: File? = null
) {
    private fun importer()=ArchiveStreamImport(RoomArchiveImportTarget(db,knowledge,features),
        File(requireNotNull(chatFilesDir.absoluteFile.parentFile),"archive_import_staging"),chatFilesDir,
        com.forgemind.app.data.recovery.DatabaseRecoveryManager::syncDirectory)

    suspend fun previewImport(file:File,mode:ArchiveImportMode=ArchiveImportMode.RESTORE,
        copyNamespace:String=java.util.UUID.randomUUID().toString()):ArchivePreview = withContext(Dispatchers.IO) {
        importer().preview(file,mode,copyNamespace)
    }
    suspend fun applyPreview(preview:ArchivePreview):ArchiveImportStats = withContext(Dispatchers.IO) {
        preview.file.inputStream().use {importFullZip(it,preview.baseline,preview.mode,preview.copyNamespace,preview.digest)}
    }

    fun sanitizeFileName(rawTitle:String,fallback:String="chat"):String = ArchiveMarkdownWriter.fileName(rawTitle,fallback)

    fun exportSessionToMarkdown(session:ChatSessionEntity,messages:List<ChatMessageEntity>):String = buildString {
        val active=ConversationBranching.resolve(messages,session.branchSelectionsJson).activeMessages
        ArchiveMarkdownWriter.write(session,active.asSequence(),this)
    }

    suspend fun exportFullZip(outputStream:OutputStream,sessionIds:Set<String>? = null):ArchiveImportStats =
        withContext(Dispatchers.IO) {KnowledgeSourceStore.mutationLock.withLock {
            val allowedRoots = buildList {
                add(chatFilesDir)
                val cacheRoot = attachmentCacheDir
                    ?: chatFilesDir.absoluteFile.parentFile?.parentFile?.let { File(it, "cache/attachments") }
                if (cacheRoot != null) add(cacheRoot)
            }
            ArchiveStreamExporter(
                stagingParent = File(requireNotNull(chatFilesDir.absoluteFile.parentFile), "archive_export_staging"),
                source = RoomArchiveExportSource(db, sessionIds) { features?.schedules?.value.orEmpty() },
                allowedAttachmentRoots = allowedRoots,
                originalSource = { hash, size -> knowledge.sources.verified(hash, size) }
            ).export(outputStream)
        } }

    suspend fun importFullZip(inputStream:InputStream,expectedBaseline:String?=null,
        mode:ArchiveImportMode=ArchiveImportMode.RESTORE,copyNamespace:String=java.util.UUID.randomUUID().toString(),
        expectedDigest:String?=null):ArchiveImportStats = withContext(Dispatchers.IO) {
        KnowledgeSourceStore.mutationLock.withLock {importer().apply(inputStream,expectedBaseline,mode,copyNamespace,expectedDigest)}
    }
}
