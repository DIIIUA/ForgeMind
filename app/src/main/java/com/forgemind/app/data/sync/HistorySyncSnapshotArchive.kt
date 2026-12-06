package com.forgemind.app.data.sync

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.ChatMessageEntity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import androidx.room.withTransaction

/** Real archive bridge: only app-owned verified content-addressed blobs become local files.
 * The original text/thinking and future attachment metadata are never rewritten or shortened.
 */
object HistorySyncSnapshotArchive {
    /** Runs ONLY against an isolated recovery candidate cloned from the preserved original DB.
     * Preferences are a prepared participant: their durable source is the recovery input ZIP,
     * and DatabaseRecoveryManager installs disabled schedules only after candidate selection.
     */
    internal suspend fun prepareCandidate(context:android.content.Context,db:com.forgemind.app.data.db.ForgeMindDatabase,
        snapshot:HistorySyncSnapshot) {
        db.withTransaction {
            for(table in listOf("memory_proposals","compaction_checkpoints","file_snapshots","knowledge_chunks","knowledge_documents","usage_attempts",
                "chat_messages","memory_notes","chat_sessions","chat_folders","assistant_profiles"))
                db.openHelper.writableDatabase.execSQL("DELETE FROM "+table)
            db.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use{check(!it.moveToFirst())}
        }
        var prepared=HistorySyncSchedulePolicy.capture(emptyList())
        val external=object:HistorySyncExternalCommit {
            override fun capture()=prepared
            override suspend fun apply(expected:HistorySyncScheduleCapture,desired:List<com.forgemind.app.scheduling.ScheduledPrompt>,
                change:HistorySyncDatabaseChange,database:suspend ()->Unit) {
                check(expected==prepared);change.validate();require(desired.all{it==HistorySyncSchedulePolicy.wire(it)})
                database();prepared=HistorySyncSchedulePolicy.capture(desired)
            }
        }
        val scratch=File(context.cacheDir,"owner-candidate-"+java.util.UUID.randomUUID()).apply{check(mkdirs())}
        val target=RoomHistorySyncTarget(context,db,com.forgemind.app.data.knowledge.KnowledgeRepository(db,
            com.forgemind.app.data.knowledge.KnowledgeSourceStore(File(context.filesDir,"knowledge_sources"))),
            snapshot.workspace,scratch,external,{},maintenance={it()})
        try {
            target.availableSources(null,snapshot)
            target.capture().use{empty->check(empty.index().isEmpty());target.apply(empty.fingerprint(),snapshot)}
            target.capture().use{check(it.index()==snapshot.index())}
        }finally{scratch.delete()}
    }
    suspend fun write(snapshot:HistorySyncSnapshot,scratch:File,destination:File):ArchiveInspectionSummary {
        val scope=currentCoroutineContext()
        HistorySyncGraph.capture(snapshot){scope.ensureActive()}.requireValid{scope.ensureActive()}
        for(row in snapshot.rows(ArchiveKind.Knowledge)) {
            scope.ensureActive();val original=checkNotNull(snapshot.blobs[row.document.sourceHash])
            check(original.isFile && original.length()==row.document.sourceBytes.toLong() &&
                HistorySyncHashes.file(original){scope.ensureActive()}==row.document.sourceHash)
        }
        val source=ArchiveExportSource{visitor->
            fun <T:Any> emit(kind:ArchiveKind<T>) {for(row in snapshot.rows(kind)) {
                scope.ensureActive()
                @Suppress("UNCHECKED_CAST")
                val output=if(kind==ArchiveKind.Messages)HistorySyncNormalization.materializeMessage(row as ChatMessageEntity,snapshot.blobs) {
                    _,blob->blob.absolutePath
                } as T else row
                kind.deliver(visitor,output)
            }}
            ArchiveKind.ALL.forEach{emit(it)}
        }
        require(!destination.exists())
        var created=false
        try {
            check(destination.createNewFile())
            created=true
            FileOutputStream(destination).use{out->ArchiveStreamExporter(scratch,source){hash,size->
                snapshot.blobs[hash]?.takeIf{it.isFile && it.length()==size.toLong()}
            }.export(object:java.io.FilterOutputStream(out){override fun close(){flush()}});out.fd.sync()}
            val result=destination.inputStream().use{ArchivePreviewReader.inspectSummary(it){scope.ensureActive()}}
            check(result.integrityVerified && result.sessions==snapshot.count(ArchiveKind.Sessions) && result.messages==snapshot.count(ArchiveKind.Messages))
            check(result.missingAttachments==0 && result.missingKnowledgeSources==0)
            return result
        }catch(error:Throwable){if(created)destination.delete();throw error}
    }
}
