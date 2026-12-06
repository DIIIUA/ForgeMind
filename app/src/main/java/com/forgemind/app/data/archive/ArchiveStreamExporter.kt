package com.forgemind.app.data.archive

import com.forgemind.app.data.db.*
import com.forgemind.app.data.knowledge.*
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.ConversationBranching
import com.forgemind.app.data.usage.UsageAttemptRecord
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import java.io.*
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipOutputStream

/** Implementations deliver complete records from one consistent snapshot; never retain the sink. */
fun interface ArchiveExportSource { suspend fun capture(sink:ArchiveRecordVisitor) }

/** Disk-backed snapshot first, ZIP/Markdown second. No aggregate collection of message bodies. */
@OptIn(ExperimentalSerializationApi::class)
class ArchiveStreamExporter(
    private val stagingParent: File,
    private val source: ArchiveExportSource,
    private val allowedAttachmentRoots: List<File>? = null,
    private val originalSource: (String, Int) -> File? = { _, _ -> null }
) {
    constructor(
        stagingParent: File,
        source: ArchiveExportSource,
        originalSource: (String, Int) -> File?
    ) : this(stagingParent, source, null, originalSource)
    suspend fun export(output:OutputStream):ArchiveImportStats {
        val coroutine=currentCoroutineContext();val checkCancelled={coroutine.ensureActive()}
        Capture(stagingParent,originalSource,allowedAttachmentRoots,checkCancelled).use { snapshot ->
            source.capture(snapshot);checkCancelled();snapshot.seal()
            val checked=object:FilterOutputStream(output) {
                override fun write(value:Int) {checkCancelled();out.write(value)}
                override fun write(buffer:ByteArray,offset:Int,length:Int) {checkCancelled();out.write(buffer,offset,length)}
            }
            ZipOutputStream(checked.buffered()).use { zip ->
                val writer=ArchiveZipCodec.Writer(zip)
                writer.entry("manifest.json",snapshot::manifest)
                for((index,id) in snapshot.sessionIds.withIndex()) {
                    checkCancelled()
                    val session=snapshot.session(id)
                    val active=ConversationBranching.resolve(snapshot.graph[id].orEmpty(),session.branchSelectionsJson).activeMessages
                    val title=ArchiveMarkdownWriter.fileName(session.title,"chat_${index+1}")
                    val short=id.take(6).replace(Regex("[^A-Za-z0-9_-]"),"_")
                    writer.entry("chats_markdown/${index+1}_${title}_${short}.md") { stream ->
                        val text=OutputStreamWriter(stream,Charsets.UTF_8)
                        ArchiveMarkdownWriter.write(session,active.asSequence().map { row ->checkCancelled();snapshot.message(row.id) },text)
                        text.flush()
                    }
                }
                for((relative,file) in snapshot.attachments)writer.entry("attachments/$relative") { snapshot.copy(file,it) }
                for((hash,original) in snapshot.originals)writer.entry("knowledge_sources/$hash") { stream ->
                    val digest=MessageDigest.getInstance("SHA-256");var bytes=0L
                    original.first.inputStream().use { input ->
                        val buffer=ByteArray(65_536)
                        while(true) {checkCancelled();val n=input.read(buffer);if(n<0)break
                            stream.write(buffer,0,n);digest.update(buffer,0,n);bytes+=n}
                    }
                    check(bytes==original.second.toLong() && digest.digest().joinToString(""){"%02x".format(it)}==hash) {"Knowledge original changed during export"}
                }
                checkCancelled();writer.finish()
            }
            return snapshot.stats()
        }
    }

    private data class Slice(val file:File,val start:Long,val length:Long)
    private class Capture(parent:File,private val originalSource:(String,Int)->File?,
        allowedRoots:List<File>?,private val cancelled:()->Unit):ArchiveRecordVisitor,Closeable {
        private val allowedCanonicalRoots=allowedRoots?.map { it.canonicalFile.toPath() }
        private val json=Json {encodeDefaults=true;ignoreUnknownKeys=true}
        private val root:File
        private var sealed=false
        private var expanded=0L
        private val fields=linkedMapOf<String,Spool>()
        private val ownedFiles=mutableSetOf<File>()
        private val sessionRows=linkedMapOf<String,Slice>()
        private val messageRows=mutableMapOf<String,Slice>()
        val sessionIds get()=sessionRows.keys
        val graph=mutableMapOf<String,MutableList<ChatMessageEntity>>()
        val attachments=linkedMapOf<String,File>()
        val originals=linkedMapOf<String,Pair<File,Int>>()
        private val paths=linkedMapOf<String,String>()
        private val missing=linkedSetOf<MissingArchiveAttachment>()
        private val missingSources=linkedSetOf<String>()
        private val exportedAt=System.currentTimeMillis()
        init {
            check(parent.isDirectory || parent.mkdirs())
            root=File(parent,"archive-export-${UUID.randomUUID()}")
            check(root.mkdir())
        }
        private inner class Spool(val file:File) {
            var count=0;var bytes=0L
            val output=object:FilterOutputStream(file.outputStream().buffered(65_536)) {
                override fun write(value:Int) {write(byteArrayOf(value.toByte()),0,1)}
                override fun write(buffer:ByteArray,offset:Int,length:Int) {
                    cancelled();require(expanded+length<=ArchivePreviewReader.MAX_EXPANDED){"Распакованный архив больше 512 МБ"}
                    out.write(buffer,offset,length);bytes+=length;expanded+=length
                }
            }
        }
        private fun <T> append(kind:String,serializer:SerializationStrategy<T>,row:T):Slice {
            check(!sealed);cancelled()
            val spool=fields.getOrPut(kind){val file=File(root,"$kind.json");ownedFiles+=file;Spool(file)}
            if(spool.count>0)spool.output.write(','.code)
            val start=spool.bytes;json.encodeToStream(serializer,row,spool.output);spool.count++
            return Slice(spool.file,start,spool.bytes-start)
        }
        override fun folder(value:ChatFolderEntity) {append("folders",ChatFolderEntity.serializer(),value)}
        override fun session(value:ChatSessionEntity) {
            require(value.id !in sessionRows){"Duplicate exported session"}
            sessionRows[value.id]=append("sessions",ChatSessionEntity.serializer(),value)
        }
        override fun message(value:ChatMessageEntity) {
            require(value.id !in messageRows){"Duplicate exported message"}
            messageRows[value.id]=append("messages",ChatMessageEntity.serializer(),value)
            // Only relational metadata survives this callback, not text, reasoning, tool JSON or attachments.
            graph.getOrPut(value.sessionId){mutableListOf()}.add(ChatMessageEntity(value.id,value.sessionId,value.orderIndex,
                value.role,parentMessageId=value.parentMessageId,createdAt=value.createdAt))
            for(attachment in json.decodeFromString<List<ChatAttachment>>(value.attachmentsJson)) {
                val rawPath=attachment.localPath.trim()
                val file=if(rawPath.isNotEmpty()) File(rawPath) else null
                val allowed=file!=null && file.isFile && runCatching {
                    !Files.isSymbolicLink(file.toPath()) &&
                        (allowedCanonicalRoots==null || allowedCanonicalRoots.any { root ->
                            file.canonicalFile.toPath().startsWith(root)
                        })
                }.getOrDefault(false)
                if(allowed && file!=null) {val relative=ArchiveAttachmentPaths.relative(file);attachments[relative]=file;paths[attachment.localPath]=relative}
                else missing+=MissingArchiveAttachment(value.id,attachment.id,attachment.name)
            }
        }
        override fun checkpoint(value:CompactionCheckpointEntity) {append("compactionCheckpoints",CompactionCheckpointEntity.serializer(),value)}
        override fun assistant(value:AssistantProfileEntity) {append("assistants",AssistantProfileEntity.serializer(),value)}
        override fun note(value:MemoryNoteEntity) {append("memoryNotes",MemoryNoteEntity.serializer(),value)}
        override fun proposal(value:MemoryProposalEntity) {append("memoryProposals",MemoryProposalEntity.serializer(),value)}
        override fun schedule(value:ScheduledPrompt) {append("schedules",ScheduledPrompt.serializer(),value)}
        override fun snapshot(value:FileSnapshotEntity) {append("snapshots",FileSnapshotEntity.serializer(),value)}
        override fun usage(value:UsageAttemptRecord) {ArchiveUsageRules.validate(value);append("usageAttempts",UsageAttemptRecord.serializer(),value)}
        override fun knowledge(value:KnowledgeArchiveDocument) {
            KnowledgePolicy.validateArchive(value);append("knowledgeDocuments",KnowledgeArchiveDocument.serializer(),value)
            val doc=value.document;val file=originalSource(doc.sourceHash,doc.sourceBytes)
            if(file==null)missingSources+=doc.sourceHash else originals[doc.sourceHash]=file to doc.sourceBytes
        }
        fun seal() {
            if(sealed)return
            var failure:Throwable?=null
            for(spool in fields.values)try {spool.output.close()}catch(error:Throwable) {if(failure==null)failure=error else failure.addSuppressed(error)}
            sealed=true;failure?.let{throw it}
        }
        fun copy(file:File,output:OutputStream) {
            file.inputStream().use { input ->
                val buffer=ByteArray(65_536)
                while(true) {cancelled();val n=input.read(buffer);if(n<0)break;output.write(buffer,0,n)}
            }
        }
        private fun <T> row(slice:Slice,serializer:DeserializationStrategy<T>):T {
            check(sealed);cancelled()
            val input=FileInputStream(slice.file);input.channel.position(slice.start)
            val limited=object:FilterInputStream(input) {
                var left=slice.length
                override fun read():Int {if(left==0L)return -1;cancelled();val value=`in`.read();if(value<0)throw EOFException();left--;return value}
                override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
                    if(length==0)return 0;if(left==0L)return -1;cancelled()
                    val n=`in`.read(buffer,offset,minOf(left,length.toLong()).toInt());if(n<0)throw EOFException();left-=n;return n
                }
            }
            return limited.use {json.decodeFromStream(serializer,it)}
        }
        fun session(id:String)=row(sessionRows.getValue(id),ChatSessionEntity.serializer())
        fun message(id:String)=row(messageRows.getValue(id),ChatMessageEntity.serializer())
        fun manifest(output:OutputStream) {
            check(sealed);output.write("{\"formatVersion\":10,\"exportedAt\":$exportedAt".toByteArray())
            for(kind in listOf("folders","sessions","messages","compactionCheckpoints","assistants","memoryNotes","memoryProposals","schedules","snapshots","knowledgeDocuments","usageAttempts")) {
                output.write(",\"$kind\":[".toByteArray());fields[kind]?.let{copy(it.file,output)};output.write(']'.code)
            }
            output.write(",\"attachmentPaths\":".toByteArray());json.encodeToStream(paths,output)
            output.write(",\"missingAttachments\":".toByteArray());json.encodeToStream(missing.toList(),output)
            output.write(",\"missingKnowledgeSources\":".toByteArray());json.encodeToStream(missingSources.toList(),output)
            output.write('}'.code)
        }
        fun stats()=ArchiveImportStats(fields["folders"]?.count?:0,sessionRows.size,messageRows.size,attachments.size+originals.size,
            missing.map{"Исходный файл вложения недоступен: ${it.name}"}+missingSources.map{"Оригинал документа базы знаний недоступен: $it; извлечённый текст сохранён"})
        override fun close() {
            try {seal()} finally {
                // Only files created by this capture. Never recursively delete a shared or unknown directory.
                ownedFiles.forEach {it.delete()};root.delete()
            }
        }
    }
}
