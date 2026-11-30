package com.forgemind.app.data.sync

import com.forgemind.app.data.archive.ArchiveKind
import kotlinx.serialization.json.*
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.CodingErrorAction
import java.util.UUID

enum class HistorySyncReviewSection { TEXT,THINKING,DETAILS }
data class HistorySyncReviewPage(val text:String,val offset:Long,val nextOffset:Long?,val missing:Boolean=false)
data class HistorySyncReviewHeading(val title:String,val role:String="",val createdAt:Long=0)

/** Byte offsets permit direct seeking; decoder read-ahead never determines the next page position. */
object HistorySyncReviewPages {
    fun read(file:File,offset:Long=0,limit:Int=12000,cancelled:()->Unit={}):HistorySyncReviewPage {
        require(offset in 0..file.length() && limit in 2..100000)
        FileInputStream(file).use{stream->
            stream.channel.position(offset)
            return InputStreamReader(stream,Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)).use{input->
                val text=StringBuilder(limit+1)
                while(text.length<limit){cancelled();val ch=input.read();if(ch<0)break;text.append(ch.toChar())}
                if(text.lastOrNull()?.isHighSurrogate()==true) {
                    val ch=input.read();require(ch>=0 && ch.toChar().isLowSurrogate());text.append(ch.toChar())
                }
                val more=input.read()>=0;val value=text.toString()
                HistorySyncReviewPage(value,offset,if(more)offset+value.toByteArray(Charsets.UTF_8).size else null)
            }
        }
    }
}

/** Private transient reader. A key is needed only to open it; close waits for any active page read.
 * Durable encrypted snapshots remain owned by the store after this reader is disposed.
 */
class HistorySyncReviewReader internal constructor(val review:HistorySyncReview,
    private val local:HistorySyncSnapshot,private val remote:HistorySyncSnapshot,private val scratch:File):Closeable {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val rendered=mutableMapOf<Triple<HistorySyncRecordKey,HistorySyncSide,HistorySyncReviewSection>,File>()
    private val configurationRendered=mutableMapOf<Pair<ConfigurationSyncKey,HistorySyncSide>,File>()
    private var closed=false
    private val readable=review.conflicts.flatMap{listOf(it.key)+it.related}.toSet()
    val localFingerprint get()=local.fingerprint()
    val remoteFingerprint get()=remote.fingerprint()
    @Synchronized fun heading(key:HistorySyncRecordKey):HistorySyncReviewHeading {
        check(!closed);require(key in readable)
        val snapshot=if(key in local.index())local else remote
        if(key.kind==ArchiveKind.Messages.name) {
            val message=snapshot.get(ArchiveKind.Messages,key.id)?:return HistorySyncReviewHeading("")
            return HistorySyncReviewHeading(snapshot.get(ArchiveKind.Sessions,message.sessionId)?.title.orEmpty(),message.role,message.createdAt)
        }
        val kind=ArchiveKind.ALL.single{it.name==key.kind}
        fun <T:Any> header(kind:ArchiveKind<T>):HistorySyncReviewHeading {
            val row=snapshot.get(kind,key.id)?:return HistorySyncReviewHeading("")
            val value=json.encodeToJsonElement(kind.serializer,row).jsonObject
            return HistorySyncReviewHeading(listOf("title","name").firstNotNullOfOrNull{(value[it] as? JsonPrimitive)?.contentOrNull}.orEmpty())
        }
        return header(kind)
    }
    @Synchronized fun page(key:HistorySyncRecordKey,side:HistorySyncSide,section:HistorySyncReviewSection,
        offset:Long=0,limit:Int=12000,cancelled:()->Unit={}):HistorySyncReviewPage {
        check(!closed);cancelled();require(key in readable)
        val snapshot=if(side==HistorySyncSide.LOCAL)local else remote
        if(key !in snapshot.index())return HistorySyncReviewPage("",0,null,missing=true)
        val cacheKey=Triple(key,side,section)
        val file=rendered[cacheKey]?:File(scratch,"comparison-text-"+UUID.randomUUID()+".txt").also{file->
            try {
                val kind=ArchiveKind.ALL.single{it.name==key.kind}
                fun <T:Any> render(kind:ArchiveKind<T>) {
                    val value=json.encodeToJsonElement(kind.serializer,checkNotNull(snapshot.get(kind,key.id))).jsonObject
                    OutputStreamWriter(file.outputStream(),Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)).buffered().use{out->
                        fun write(text:String) {
                            var start=0
                            while(start<text.length){cancelled();var end=minOf(start+8192,text.length)
                                if(end<text.length && text[end-1].isHighSurrogate())end++
                                out.write(text,start,end-start);start=end}
                        }
                        if(section==HistorySyncReviewSection.DETAILS)value.forEach{(name,field)->
                            write(name+":\n");write((field as? JsonPrimitive)?.takeIf{it.isString}?.content?:field.toString());write("\n\n")
                        }else {
                            val names=if(section==HistorySyncReviewSection.THINKING)listOf("thinking")
                                else listOf("content","prompt","systemPrompt","summary","title","name")
                            val field=names.firstNotNullOfOrNull{name->(value[name] as? JsonPrimitive)?.takeIf{it.isString}?.content}
                            if(field!=null)write(field)
                        }
                    }
                }
                render(kind);rendered[cacheKey]=file
            }catch(error:Throwable){file.delete();throw error}
        }
        return HistorySyncReviewPages.read(file,offset,limit,cancelled)
    }
    /** Owner-only complete JSON pages. The UI must explicitly reveal secret-scoped rows before calling this. */
    @Synchronized fun configurationPage(key:ConfigurationSyncKey,side:HistorySyncSide,
        offset:Long=0,limit:Int=12000,cancelled:()->Unit={}):HistorySyncReviewPage {
        check(!closed);cancelled();require(review.configurationConflicts.any{it.key==key})
        val snapshot=if(side==HistorySyncSide.LOCAL)local else remote
        val row=snapshot.configuration?.rows?.singleOrNull{it.key==key}?:return HistorySyncReviewPage("",0,null,missing=true)
        val cacheKey=key to side
        val file=configurationRendered[cacheKey]?:File(scratch,"comparison-configuration-"+UUID.randomUUID()+".txt").also{file->
            try{val bytes=json.encodeToString(ConfigurationSyncRow.serializer(),row).toByteArray(Charsets.UTF_8)
                try{file.outputStream().use{out->var start=0;while(start<bytes.size){cancelled();val length=minOf(8192,bytes.size-start)
                    out.write(bytes,start,length);start+=length}}}finally{bytes.fill(0)}
                configurationRendered[cacheKey]=file
            }catch(error:Throwable){file.delete();throw error}
        }
        return HistorySyncReviewPages.read(file,offset,limit,cancelled)
    }
    @Synchronized override fun close() {
        if(closed)return
        closed=true
        try{local.close()}finally{try{remote.close()}finally{
            (rendered.values+configurationRendered.values).forEach{it.delete()};rendered.clear();configurationRendered.clear()}}
    }
}
