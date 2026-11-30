package com.forgemind.app.data.archive

import java.io.Closeable
import java.io.File
import java.security.MessageDigest

/** Verified immutable record view. Nothing in this class can write to canonical chat storage. */
class ArchiveStreamInput private constructor(val file:File,val digest:String,val inspection:ArchiveInspectionSummary,
    val records:ArchiveRecords,val warnings:List<String>,private val owned:List<ArchiveRecordStore>):Closeable {
    override fun close(){owned.asReversed().forEach{it.close()}}
    companion object {
        fun digest(file:File,cancelled:()->Unit = {}):String {
            val sha=MessageDigest.getInstance("SHA-256")
            file.inputStream().use {input->val buffer=ByteArray(65_536)
                while(true){cancelled();val n=input.read(buffer);if(n<0)break;sha.update(buffer,0,n)}}
            return sha.digest().joinToString(""){"%02x".format(it)}
        }
        fun open(file:File,parent:File,mode:ArchiveImportMode=ArchiveImportMode.RESTORE,
            namespace:String=java.util.UUID.randomUUID().toString(),expectedDigest:String?=null,cancelled:()->Unit = {}):ArchiveStreamInput {
            require(file.isFile && file.length() in 1..ArchivePreviewReader.MAX_COMPRESSED){"Некорректный размер архива"}
            val digest=digest(file,cancelled);check(expectedDigest==null || digest==expectedDigest){"Архив изменился после просмотра"}
            val owned=mutableListOf<ArchiveRecordStore>()
            try {
                val original=ArchiveRecordStore(parent,cancelled).also{owned+=it}
                val inspection=file.inputStream().use{ArchiveStreamInspector.inspect(it,original,cancelled)}
                check(digest(file,cancelled)==digest){"Архив изменился во время просмотра"}
                original.seal(inspection.manifest)
                val copy=if(mode==ArchiveImportMode.COPY)ArchiveCopyPlanner.planRecords(original,namespace) else null
                val records=if(copy==null)original else ArchiveRecordStore(parent,cancelled).also {
                    owned+=it;copy.records.visit(it);it.seal(copy.records.metadata)
                }
                check(digest(file,cancelled)==digest){"Архив изменился во время подготовки"}
                return ArchiveStreamInput(file,digest,inspection,records,copy?.warnings.orEmpty(),owned)
            } catch(error:Throwable){owned.asReversed().forEach{it.close()};throw error}
        }
    }
}
