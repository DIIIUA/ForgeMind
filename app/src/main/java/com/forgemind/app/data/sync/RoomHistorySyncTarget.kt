package com.forgemind.app.data.sync

import android.content.Context
import androidx.room.withTransaction
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.knowledge.*
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** Real Room capture/CRUD/readback. Manager holds AgentEngine.withMaintenance for apply.
 * External state is a required coordinated participant and is never silently ignored or activated.
 */
class RoomHistorySyncTarget(private val context:Context,private val db:ForgeMindDatabase,
    private val knowledge:KnowledgeRepository,private val workspace:String,private val scratch:File,
    private val external:HistorySyncExternalCommit,private val mayMutate:()->Unit,
    private val maintenance:suspend (suspend ()->Unit)->Unit,
    private val configuration:HistorySyncConfigurationCommit?=null,
    private val allowUnobservedConfiguration:Boolean=false):HistorySyncLocalTarget {
    override val configurationScopes get()=configuration?.scopes.orEmpty()
    private val installed=File(context.filesDir,"chat_files/sync")
    private var available=emptyMap<String,File>()
    private var captured:HistorySyncScheduleCapture?=null
    private var capturedNative:String?=null
    override fun availableSources(base:HistorySyncSnapshot?,remote:HistorySyncSnapshot) {
        check(remote.workspace==workspace && (base==null || base.workspace==workspace))
        available=base?.blobs.orEmpty()+remote.blobs
    }
    private fun local(path:String):File? {
        val file=File(path);val roots=listOf(File(context.filesDir,"chat_files"),File(context.cacheDir,"attachments"))
        return file.takeIf{it.isFile && !Files.isSymbolicLink(it.toPath()) &&
            roots.any{root->it.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())}}
    }
    private fun known(path:String):String? {
        val file=File(path)
        return file.name.takeIf{HistorySyncMerge.hash(it) && file.canonicalFile.parentFile==installed.canonicalFile}
    }
    private fun wire(task:ScheduledPrompt)=HistorySyncSchedulePolicy.wire(task)
    private suspend fun snapshot(tasks:List<ScheduledPrompt>,identity:HistorySyncNativeIdentity?=null,
        configurationState:ConfigurationSyncState?=null):HistorySyncSnapshot {
        val coroutine=currentCoroutineContext();val blobs=linkedMapOf<String,File>()
        val collector=HistorySyncBlobCollector(::local,::known,available){coroutine.ensureActive()}
        val source=ArchiveExportSource{sink->
            RoomArchiveExportSource(db,completeState=true,schedules={tasks.map(::wire)}).capture(object:ArchiveRecordSink() {
                override fun <T:Any> accept(kind:ArchiveKind<T>,value:T) {
                    identity?.accept(kind,value)
                    @Suppress("UNCHECKED_CAST")
                    val normalized=if(kind==ArchiveKind.Messages)collector.message(value as ChatMessageEntity) as T else value
                    if(kind==ArchiveKind.Knowledge) {
                        val doc=(value as KnowledgeArchiveDocument).document
                        val source=knowledge.sources.file(doc.sourceHash).takeIf{it.isFile}?:available[doc.sourceHash]
                        check(source!=null && source.length()==doc.sourceBytes.toLong() && HistorySyncHashes.file(source)==doc.sourceHash){"Knowledge original is unavailable"}
                        blobs[doc.sourceHash]=source
                    }
                    kind.deliver(sink,normalized)
                }
            })
            blobs.putAll(collector.blobs)
        }
        return HistorySyncSnapshot.captureFromWithConfiguration(workspace,scratch,blobs,configurationState,source)
    }
    override suspend fun capture():HistorySyncSnapshot = configuration?.capture{captureHistory(it)}?:captureHistory()
    private suspend fun captureHistory(configurationState:ConfigurationSyncState?=null):HistorySyncSnapshot =
        KnowledgeSourceStore.mutationLock.withLock {
            mayMutate();val before=external.capture();val identity=HistorySyncNativeIdentity()
            val value=db.withTransaction{snapshot(before.tasks,identity,configurationState)}
            try{check(external.capture()==before);captured=before;capturedNative=identity.finish();return@withLock value}catch(error:Throwable){value.close();throw error}
        }
    /** Recovery reads native logical fields even if an attachment file later went missing. */
    suspend fun databaseFingerprint():String=db.withTransaction {
        val identity=HistorySyncNativeIdentity()
        RoomArchiveExportSource(db,completeState=true).capture(identity);identity.finish()
    }
    private fun desiredNative(merged:HistorySyncSnapshot):String {
        val identity=HistorySyncNativeIdentity()
        fun <T:Any> add(kind:ArchiveKind<T>) {for(row in merged.rows(kind)) {
            @Suppress("UNCHECKED_CAST")
            val value=if(kind==ArchiveKind.Messages)HistorySyncNormalization.materializeMessage(
                row as ChatMessageEntity,merged.blobs){hash,_->File(installed,hash).absolutePath} as T else row
            identity.accept(kind,value)
        }}
        ArchiveKind.ALL.forEach{add(it)};return identity.finish()
    }
    override suspend fun validate(merged:HistorySyncSnapshot) {
        check(merged.configuration==null || configuration!=null || allowUnobservedConfiguration){"Configuration synchronization has no native owner"}
        configuration?.validate(checkNotNull(merged.configuration))
        check(merged.workspace==workspace);HistorySyncNativeGraph.validate(merged,scratch)
        // Detect an existing-ID ownership violation before the engine publishes a new remote head.
        db.withTransaction{ownership(merged,RoomArchiveImportTarget(db,knowledge,null))}
    }
    private fun install(hash:String,source:File,newlyInstalled:MutableSet<String>?=null):String {
        require(HistorySyncMerge.hash(hash));check(installed.isDirectory || installed.mkdirs())
        check(!Files.isSymbolicLink(installed.toPath()))
        val file=File(installed,hash)
        if(file.exists()){check(file.isFile && !Files.isSymbolicLink(file.toPath()) && HistorySyncHashes.file(file)==hash);return file.absolutePath}
        val part=File(installed,"."+UUID.randomUUID()+".partial")
        try {
            FileOutputStream(part).use{out->source.inputStream().use{it.copyTo(out,65536)};out.fd.sync()}
            check(HistorySyncHashes.file(part)==hash)
            Files.move(part.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE)
            com.forgemind.app.data.recovery.DatabaseRecoveryManager.syncDirectory(installed)
            newlyInstalled?.add(hash)
        }finally{part.delete()}
        return file.absolutePath
    }
    private val tables=mapOf("folders" to "chat_folders","sessions" to "chat_sessions","messages" to "chat_messages",
        "compactionCheckpoints" to "compaction_checkpoints","assistants" to "assistant_profiles","memoryNotes" to "memory_notes",
        "memoryProposals" to "memory_proposals","snapshots" to "file_snapshots","knowledgeDocuments" to "knowledge_documents","usageAttempts" to "usage_attempts")
    private suspend fun ownership(merged:HistorySyncSnapshot,target:RoomArchiveImportTarget) {
        for(row in merged.rows(ArchiveKind.Messages))target.get(ArchiveKind.Messages,row.id)?.let{check(it.sessionId==row.sessionId)}
        for(row in merged.rows(ArchiveKind.Notes))target.get(ArchiveKind.Notes,row.id)?.let{
            check(HistorySyncOwnershipPolicy.note(it,row))}
        for(row in merged.rows(ArchiveKind.Proposals))target.get(ArchiveKind.Proposals,row.id)?.let{
            check(HistorySyncOwnershipPolicy.proposal(it,row))}
        for(row in merged.rows(ArchiveKind.Knowledge))target.get(ArchiveKind.Knowledge,row.document.id)?.let{
            check(it.document.scopeType==row.document.scopeType && it.document.scopeKey==row.document.scopeKey)}
        for(row in merged.rows(ArchiveKind.Checkpoints))target.get(ArchiveKind.Checkpoints,row.id)?.let{check(it.sessionId==row.sessionId)}
        for(row in merged.rows(ArchiveKind.Snapshots))target.get(ArchiveKind.Snapshots,row.id)?.let{check(it.sessionId==row.sessionId && it.messageId==row.messageId)}
        for(row in merged.rows(ArchiveKind.Usage))target.get(ArchiveKind.Usage,row.id)?.let{
            check(it.chargeId==row.chargeId && it.sessionId==row.sessionId && it.rootSessionId==row.rootSessionId && it.messageId==row.messageId)}
    }
    private suspend fun put(
        merged:HistorySyncSnapshot,
        target:RoomArchiveImportTarget,
        installedOriginals:MutableSet<String>,
        installedSyncFiles:MutableSet<String>
    ) {
        for(row in merged.rows(ArchiveKind.Assistants)) {
            if(db.assistantDao().get(row.id)==null)db.assistantDao().insert(row) else db.assistantDao().update(row)
        }
        val folders=merged.rows(ArchiveKind.Folders).associateBy{it.id}
        fun depth(id:String):Int {var at:String?=id;val seen=mutableSetOf<String>();while(at!=null && seen.add(at))at=folders[at]?.parentId;return seen.size}
        val orderedFolders=folders.values.sortedWith(compareBy<ChatFolderEntity>{depth(it.id)}.thenBy{it.id})
        if(orderedFolders.isNotEmpty())db.folderDao().importFolders(orderedFolders)
        for(row in merged.rows(ArchiveKind.Sessions))db.sessionDao().upsertFromArchive(row)
        for(row in merged.rows(ArchiveKind.Notes)) {
            if(db.memoryDao().note(row.id)==null)db.memoryDao().insert(row) else db.memoryDao().update(row)
        }
        for(row in merged.rows(ArchiveKind.Proposals)){db.memoryDao().reject(row.id);db.memoryDao().insertProposal(row)}
        for(row in merged.rows(ArchiveKind.Checkpoints)) {
            // The archive importer uses IGNORE. Sync must update an existing restored checkpoint too.
            db.openHelper.writableDatabase.execSQL("DELETE FROM compaction_checkpoints WHERE id = ?",arrayOf(row.id))
            target.put(ArchiveKind.Checkpoints,row)
        }
        for(row in merged.rows(ArchiveKind.Messages)) {
            db.messageDao().upsert(HistorySyncNormalization.materializeMessage(row,merged.blobs){hash,file->
                install(hash,file,installedSyncFiles)
            })
        }
        for(row in merged.rows(ArchiveKind.Knowledge)) {
            if(target.installOriginal(row.document.sourceHash,checkNotNull(merged.blobs[row.document.sourceHash]))) {
                installedOriginals+=row.document.sourceHash
            }
            if(db.knowledgeDao().document(row.document.id)==null)db.knowledgeDao().insert(row.document) else {
                db.knowledgeDao().deleteChunks(row.document.id);db.knowledgeDao().update(row.document)
            }
            db.knowledgeDao().insertChunks(row.chunks.map{it.copy(rowid=0)})
        }
        for(row in merged.rows(ArchiveKind.Usage))target.put(ArchiveKind.Usage,row)
        for(row in merged.rows(ArchiveKind.Snapshots))target.put(ArchiveKind.Snapshots,row)
    }
    private fun extractSyncHashesFromAttachmentsJson(raw:String):Set<String> {
        if(raw.isBlank() || raw=="[]")return emptySet()
        return runCatching {
            val arr=kotlinx.serialization.json.Json.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonArray ?: return emptySet()
            arr.mapNotNull { el ->
                val p=(el as? kotlinx.serialization.json.JsonObject)?.get("localPath")
                    ?.let{it as? kotlinx.serialization.json.JsonPrimitive}?.content
                p?.let(::known)
            }.toSet()
        }.getOrDefault(emptySet())
    }
    private suspend fun pruneUnreferencedSyncFiles(candidates:Set<String>) {
        if(candidates.isEmpty() || !installed.isDirectory)return
        val referenced=mutableSetOf<String>()
        runCatching {
            db.openHelper.readableDatabase.query("SELECT attachmentsJson FROM chat_messages WHERE attachmentsJson != '[]'").use { cursor ->
                while(cursor.moveToNext()) {
                    referenced+=extractSyncHashesFromAttachmentsJson(cursor.getString(0).orEmpty())
                }
            }
        }.onFailure { return }
        for(hash in candidates) {
            if(hash !in referenced && HistorySyncMerge.hash(hash)) {
                runCatching { File(installed,hash).delete() }
            }
        }
    }
    override suspend fun apply(expectedFingerprint:String,merged:HistorySyncSnapshot) {
        val before=checkNotNull(captured);validate(merged)
        val change=HistorySyncDatabaseChange(checkNotNull(capturedNative),desiredNative(merged),expectedFingerprint).also{it.validate()}
        maintenance {
            KnowledgeSourceStore.mutationLock.withLock {
                mayMutate();check(external.capture()==before)
                val commit:suspend(suspend()->Unit)->Unit={action->
                    if(configuration!=null)configuration.apply(checkNotNull(merged.configuration),merged.rows(ArchiveKind.Schedules).toList(),change,action)
                    else external.apply(before,merged.rows(ArchiveKind.Schedules).toList(),change,action)
                }
                val candidateOriginals=mutableSetOf<String>()
                val candidateSyncFiles=mutableSetOf<String>()
                try {
                    commit {
                        db.withTransaction {
                            mayMutate();check(external.capture()==before)
                            val current=mutableMapOf<ArchiveKind<*>,Set<String>>()
                            snapshot(before.tasks,configurationState=configuration?.currentOwned()).use{value->
                                check(value.fingerprint()==expectedFingerprint){"Local history changed during synchronization"}
                                ArchiveKind.ALL.forEach{current[it]=value.ids(it)}
                            }
                            val target=RoomArchiveImportTarget(db,knowledge,null);ownership(merged,target)
                            val removedFolders=current[ArchiveKind.Folders].orEmpty()-merged.ids(ArchiveKind.Folders)
                            // Detach folders scheduled for deletion before upserting reparented depth-3 hierarchies.
                            for(id in removedFolders) {
                                db.openHelper.writableDatabase.execSQL("UPDATE chat_folders SET parentId = NULL WHERE id = ?",arrayOf(id))
                            }
                            for(id in current[ArchiveKind.Knowledge].orEmpty()-merged.ids(ArchiveKind.Knowledge)) {
                                db.knowledgeDao().document(id)?.sourceHash?.let(candidateOriginals::add)
                            }
                            for(id in current[ArchiveKind.Messages].orEmpty()-merged.ids(ArchiveKind.Messages)) {
                                db.openHelper.writableDatabase.query("SELECT attachmentsJson FROM chat_messages WHERE id = ?",arrayOf(id)).use { cursor ->
                                    if(cursor.moveToFirst())candidateSyncFiles+=extractSyncHashesFromAttachmentsJson(cursor.getString(0).orEmpty())
                                }
                            }
                            put(merged,target,candidateOriginals,candidateSyncFiles)
                            for(kind in listOf(ArchiveKind.Proposals,ArchiveKind.Checkpoints,ArchiveKind.Messages,ArchiveKind.Snapshots,
                                ArchiveKind.Knowledge,ArchiveKind.Usage,ArchiveKind.Notes,ArchiveKind.Sessions,ArchiveKind.Folders,ArchiveKind.Assistants)) {
                                val table=checkNotNull(tables[kind.name])
                                for(id in current[kind].orEmpty()-merged.ids(kind)) {
                                    if(kind==ArchiveKind.Knowledge)db.knowledgeDao().deleteChunks(id)
                                    db.openHelper.writableDatabase.execSQL("DELETE FROM "+table+" WHERE id = ?",arrayOf(id))
                                }
                            }
                            db.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use{check(!it.moveToFirst())}
                            snapshot(merged.rows(ArchiveKind.Schedules).toList()).use{check(it.index()==merged.index()){"Room rows do not match the synchronized outcome"}}
                        }
                    }
                } finally {
                    withContext(NonCancellable) {
                        val cleanupTarget=RoomArchiveImportTarget(db,knowledge,null)
                        for(hash in candidateOriginals)runCatching{cleanupTarget.removeUnreferencedOriginal(hash)}
                        runCatching{pruneUnreferencedSyncFiles(candidateSyncFiles)}
                    }
                }
            }
        }
    }
}
