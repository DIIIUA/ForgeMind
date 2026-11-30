package com.forgemind.app.data.sync

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.ChatMessageEntity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.UUID

/** Explicit relational/scope/branch checks plus the streaming archive/blob validator; no DB writes. */
object HistorySyncNativeGraph {
    suspend fun validate(snapshot:HistorySyncSnapshot,scratch:File) {
        check(scratch.isDirectory || scratch.mkdirs())
        val file=File(scratch,"sync-graph-"+UUID.randomUUID()+".zip")
        try {
            val coroutine=currentCoroutineContext()
            HistorySyncGraph.capture(snapshot){coroutine.ensureActive()}.requireValid{coroutine.ensureActive()}
            val source=ArchiveExportSource{visitor->
                fun <T:Any> deliver(kind:ArchiveKind<T>) {
                    for(row in snapshot.rows(kind)) {
                        @Suppress("UNCHECKED_CAST")
                        val hydrated=if(kind==ArchiveKind.Messages)HistorySyncNormalization.materializeMessage(
                            row as ChatMessageEntity,snapshot.blobs){_,blob->blob.absolutePath} as T else row
                        kind.deliver(visitor,hydrated)
                    }
                }
                ArchiveKind.ALL.forEach{deliver(it)}
            }
            for(doc in snapshot.rows(ArchiveKind.Knowledge)) {
                val original=checkNotNull(snapshot.blobs[doc.document.sourceHash]){"Knowledge original is missing"}
                check(original.length()==doc.document.sourceBytes.toLong() && HistorySyncHashes.file(original)==doc.document.sourceHash)
            }
            file.outputStream().use{ArchiveStreamExporter(scratch,source){hash,bytes->
                snapshot.blobs[hash]?.takeIf{it.isFile && it.length()==bytes.toLong()}
            }.export(it)}
            file.inputStream().use{check(ArchivePreviewReader.inspectSummary(it){coroutine.ensureActive()}.integrityVerified)}
        }finally{file.delete()}
    }
}
