package com.forgemind.app.data.archive

import androidx.room.withTransaction
import com.forgemind.app.data.db.*
import com.forgemind.app.data.knowledge.*
import com.forgemind.app.data.prefs.ConversationFeatureStore
import com.forgemind.app.scheduling.ScheduledPrompt
import java.io.File

/** Mutation is legal only inside transaction; schedule writes are explicitly post-commit and disabled. */
interface ArchiveImportTarget:ArchiveRecordLookup {
    suspend fun <T> transaction(block:suspend ()->T):T
    suspend fun captureState(sink:ArchiveRecordVisitor)
    suspend fun <T:Any> put(kind:ArchiveKind<T>,value:T)
    suspend fun putFolders(folders:List<ChatFolderEntity>) { folders.forEach { put(ArchiveKind.Folders, it) } }
    suspend fun installOriginal(hash:String,file:File):Boolean
    suspend fun removeUnreferencedOriginal(hash:String)
    suspend fun importDisabledSchedule(task:ScheduledPrompt)
}

class RoomArchiveImportTarget(private val db:ForgeMindDatabase,private val knowledge:KnowledgeRepository,
    private val features:ConversationFeatureStore?):ArchiveImportTarget {
    override suspend fun <T> transaction(block:suspend ()->T):T=db.withTransaction{block()}
    override suspend fun captureState(sink:ArchiveRecordVisitor) =
        RoomArchiveExportSource(db,schedules={features?.schedules?.value.orEmpty()},completeState=true).capture(sink)
    @Suppress("UNCHECKED_CAST")
    override suspend fun <T:Any> get(kind:ArchiveKind<T>,id:String):T? = (when(kind) {
        ArchiveKind.Folders->db.folderDao().getById(id)
        ArchiveKind.Sessions->db.sessionDao().getById(id)
        ArchiveKind.Messages->{val owner=db.openHelper.writableDatabase.query("SELECT sessionId FROM chat_messages WHERE id = ?",arrayOf(id)).use{if(it.moveToFirst())it.getString(0) else null}
            owner?.let{db.messageDao().getMessage(it,id)}}
        ArchiveKind.Checkpoints->db.archiveCheckpoint(id)
        ArchiveKind.Assistants->db.assistantDao().get(id)
        ArchiveKind.Notes->db.memoryDao().note(id)
        ArchiveKind.Proposals->db.memoryDao().proposal(id)
        ArchiveKind.Schedules->features?.schedules?.value?.firstOrNull{it.id==id}
        ArchiveKind.Snapshots->db.snapshotDao().getById(id)
        ArchiveKind.Knowledge->db.knowledgeDao().document(id)?.let{KnowledgeArchiveDocument(it,db.knowledgeDao().chunks(id).map{chunk->chunk.copy(rowid=0)})}
        ArchiveKind.Usage->db.usageLedgerDao().get(id)?.record()
        else->error("Unknown archive family")
    }) as T?
    override suspend fun <T:Any> put(kind:ArchiveKind<T>,value:T) {when(kind) {
        ArchiveKind.Folders->db.folderDao().upsert(value as ChatFolderEntity)
        ArchiveKind.Sessions->db.sessionDao().upsertFromArchive(value as ChatSessionEntity)
        ArchiveKind.Messages->db.messageDao().upsert(value as ChatMessageEntity)
        ArchiveKind.Checkpoints->db.sessionDao().importCompactionCheckpoints(listOf(value as CompactionCheckpointEntity))
        ArchiveKind.Assistants->db.assistantDao().importProfile(value as AssistantProfileEntity)
        ArchiveKind.Notes->db.memoryDao().importNote(value as MemoryNoteEntity)
        ArchiveKind.Proposals->db.memoryDao().insertProposal(value as MemoryProposalEntity)
        ArchiveKind.Snapshots->db.snapshotDao().upsert(value as FileSnapshotEntity)
        ArchiveKind.Knowledge->knowledge.importSnapshot(value as KnowledgeArchiveDocument)
        ArchiveKind.Usage->db.usageLedgerDao().upsert(UsageAttemptEntity.from(value as com.forgemind.app.data.usage.UsageAttemptRecord))
        else->error("Unsupported transactional archive family")
    };Unit}
    override suspend fun putFolders(folders:List<ChatFolderEntity>) {
        if (folders.isNotEmpty()) db.folderDao().importFolders(folders)
    }
    override suspend fun installOriginal(hash:String,file:File):Boolean {
        val existed=knowledge.sources.file(hash).isFile
        val bytes=file.inputStream().use{KnowledgeSourceStore.readBounded(it)}
        require(KnowledgePolicy.sha(bytes)==hash);knowledge.sources.put(bytes)
        com.forgemind.app.data.recovery.DatabaseRecoveryManager.syncDirectory(knowledge.sources.directory)
        return !existed
    }
    override suspend fun removeUnreferencedOriginal(hash:String) {
        if(runCatching{db.knowledgeDao().sourceReferences(hash)}.getOrNull()==0)knowledge.sources.file(hash).delete()
    }
    override suspend fun importDisabledSchedule(task:ScheduledPrompt) {
        if(features?.schedules?.value?.none{it.id==task.id}==true)
            features.saveSchedule(task.copy(enabled=false,nextRunAt=0,lastStatus="Импортировано: отключено",lastError=""))
    }
}
