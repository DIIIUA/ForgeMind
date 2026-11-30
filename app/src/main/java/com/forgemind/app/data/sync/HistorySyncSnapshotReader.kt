package com.forgemind.app.data.sync

import com.forgemind.app.data.archive.ArchiveKind
import kotlinx.serialization.json.*
import java.io.Closeable
import java.io.File
import java.io.OutputStreamWriter
import java.nio.charset.CodingErrorAction
import java.util.UUID

/** Full retained snapshot reader. Pages never truncate the underlying text; a fork gets independent
 * staged records/blobs so a restore job can outlive the UI and its original reader.
 */
class HistorySyncSnapshotReader(val snapshot:HistorySyncSnapshot,private val scratch:File):Closeable {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val rendered=mutableMapOf<Pair<HistorySyncRecordKey,HistorySyncReviewSection>,File>()
    private val keys=snapshot.index().keys.sortedWith(compareBy({it.kind},{it.id}))
    private var closed=false
    @Synchronized fun keys(kind:String,offset:Int=0,limit:Int=50):List<HistorySyncRecordKey> {
        check(!closed);require(kind in HistorySyncRecordKey.KINDS && offset>=0 && limit in 1..200)
        return keys.asSequence().filter{it.kind==kind}.drop(offset).take(limit).toList()
    }
    @Synchronized fun count(kind:String):Int {check(!closed);return keys.count{it.kind==kind}}
    @Synchronized fun heading(key:HistorySyncRecordKey):HistorySyncReviewHeading {
        check(!closed);key.validate()
        if(key.kind==ArchiveKind.Messages.name) {
            val message=snapshot.get(ArchiveKind.Messages,key.id)?:return HistorySyncReviewHeading("")
            return HistorySyncReviewHeading(snapshot.get(ArchiveKind.Sessions,message.sessionId)?.title.orEmpty(),message.role,message.createdAt)
        }
        val kind=ArchiveKind.ALL.single{it.name==key.kind}
        fun <T:Any> read(kind:ArchiveKind<T>):HistorySyncReviewHeading {
            val row=snapshot.get(kind,key.id)?:return HistorySyncReviewHeading("")
            val fields=json.encodeToJsonElement(kind.serializer,row).jsonObject
            return HistorySyncReviewHeading(listOf("title","name").firstNotNullOfOrNull{(fields[it] as? JsonPrimitive)?.contentOrNull}.orEmpty())
        }
        return read(kind)
    }
    @Synchronized fun page(key:HistorySyncRecordKey,section:HistorySyncReviewSection,offset:Long=0,limit:Int=12000,
        cancelled:()->Unit={}):HistorySyncReviewPage {
        check(!closed);key.validate();cancelled()
        if(key !in snapshot.index())return HistorySyncReviewPage("",0,null,true)
        val id=key to section
        val file=rendered[id]?:File(scratch,"snapshot-text-"+UUID.randomUUID()+".txt").also{file->
            try {
                val kind=ArchiveKind.ALL.single{it.name==key.kind}
                fun <T:Any> render(kind:ArchiveKind<T>) {
                    val fields=json.encodeToJsonElement(kind.serializer,checkNotNull(snapshot.get(kind,key.id))).jsonObject
                    OutputStreamWriter(file.outputStream(),Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)).buffered().use{out->
                        fun write(text:String) {var at=0;while(at<text.length){cancelled();var end=minOf(at+8192,text.length)
                            if(end<text.length && text[end-1].isHighSurrogate())end++;out.write(text,at,end-at);at=end}}
                        if(section==HistorySyncReviewSection.DETAILS)fields.forEach{(name,value)->
                            write(name+":\n");write((value as? JsonPrimitive)?.takeIf{it.isString}?.content?:value.toString());write("\n\n")
                        }else {
                            val names=if(section==HistorySyncReviewSection.THINKING)listOf("thinking")
                                else listOf("content","prompt","customSystemPrompt","systemPrompt","summary","title","name")
                            names.firstNotNullOfOrNull{(fields[it] as? JsonPrimitive)?.takeIf{it.isString}?.content}?.let(::write)
                        }
                    }
                }
                render(kind);rendered[id]=file
            }catch(error:Throwable){file.delete();throw error}
        }
        return HistorySyncReviewPages.read(file,offset,limit,cancelled)
    }
    @Synchronized fun fork(parent:File,cancelled:()->Unit={}):HistorySyncSnapshot {
        check(!closed);check(parent.isDirectory || parent.mkdirs())
        val file=File(parent,"snapshot-fork-"+UUID.randomUUID()+".zip")
        return try{snapshot.write(file,cancelled);HistorySyncSnapshot.readWithConfiguration(file,parent,snapshot.workspace,
            snapshot.configuration?.scopes.orEmpty(),cancelled)}finally{file.delete()}
    }
    @Synchronized override fun close() {
        if(closed)return;closed=true
        try{snapshot.close()}finally{rendered.values.forEach{it.delete()};rendered.clear()}
    }
}
