package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.knowledge.KnowledgeArchiveDocument
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

/** Real disk rows and rollback metadata; this target is not a native Room runtime proof. */
@OptIn(ExperimentalSerializationApi::class)
private class DiskImportTarget(private val root:File):ArchiveImportTarget {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=true}
    private val rows=mutableMapOf<ArchiveKind<*>,LinkedHashMap<String,File>>()
    private val owned=mutableSetOf<File>()
    override suspend fun <T> transaction(block:suspend ()->T):T {
        val before=rows.mapValues{LinkedHashMap(it.value)};val oldFiles=owned.toSet()
        try{return block()}catch(error:Throwable){rows.clear();before.forEach{(key,value)->rows[key]=value}
            (owned-oldFiles).forEach{it.delete();owned.remove(it)};throw error}
    }
    override suspend fun <T:Any> get(kind:ArchiveKind<T>,id:String):T?=rows[kind]?.get(id)?.inputStream()?.use{json.decodeFromStream(kind.serializer,it)}
    override suspend fun <T:Any> put(kind:ArchiveKind<T>,value:T) {
        val folder=File(root,kind.name).apply{check(isDirectory || mkdirs())};val file=File(folder,"${UUID.randomUUID()}.json")
        owned+=file;file.outputStream().use{json.encodeToStream(kind.serializer,value,it)}
        rows.getOrPut(kind){linkedMapOf()}[kind.id(value)]=file
    }
    override suspend fun captureState(sink:ArchiveRecordVisitor) {
        suspend fun <T:Any> emit(kind:ArchiveKind<T>){for(id in rows[kind].orEmpty().keys.sorted())kind.deliver(sink,requireNotNull(get(kind,id)))}
        ArchiveKind.ALL.forEach{emit(it)}
    }
    override suspend fun installOriginal(hash:String,file:File):Boolean {val target=File(root,"originals/$hash");val existed=target.isFile
        requireNotNull(target.parentFile).mkdirs();file.copyTo(target,overwrite=true);return !existed}
    override suspend fun removeUnreferencedOriginal(hash:String) {
        var referenced=false
        for(id in rows[ArchiveKind.Knowledge].orEmpty().keys)if(get(ArchiveKind.Knowledge,id)?.document?.sourceHash==hash)referenced=true
        if(!referenced)File(root,"originals/$hash").delete()
    }
    override suspend fun importDisabledSchedule(task:ScheduledPrompt){if(get(ArchiveKind.Schedules,task.id)==null)put(ArchiveKind.Schedules,task.copy(enabled=false,nextRunAt=0))}
}

object ArchiveImportHeapProbe {
    @JvmStatic fun main(args:Array<String>)=runBlocking {
        val root=File(args[0]);val source=File(root,"source.zip");val staging=File(root,"staging")
        fun answer(index:Int)="a".repeat(150_000)+"ANSWER_END_$index🚀"
        fun thinking(index:Int)="b".repeat(30_000)+"THINKING_END_$index🧠"
        source.outputStream().use{ArchiveStreamExporter(staging,ArchiveExportSource {sink->
            sink.session(ChatSessionEntity("s","Large source",createdAt=0,updatedAt=0))
            repeat(600){sink.message(ChatMessageEntity("m$it","s",it,"ASSISTANT",answer(it),thinking(it),createdAt=0))}
        }).export(it)}
        val manifestBytes=ZipFile(source).use{it.getEntry("manifest.json").size};check(manifestBytes>100L*1024*1024)
        val restore=DiskImportTarget(File(root,"restore"));val restoreImporter=ArchiveStreamImport(restore,staging,File(root,"restore-files"))
        val restored=source.inputStream().use{restoreImporter.apply(it)};check(restored.messagesImported==600)
        val copy=DiskImportTarget(File(root,"copy"));val copyImporter=ArchiveStreamImport(copy,staging,File(root,"copy-files"))
        val namespace=UUID.randomUUID().toString();val preview=copyImporter.preview(source,ArchiveImportMode.COPY,namespace)
        check(preview.messages==600 && preview.conflicts.isEmpty())
        val copied=source.inputStream().use{copyImporter.apply(it,preview.baseline,ArchiveImportMode.COPY,namespace,preview.digest)}
        check(copied.messagesImported==600)
        val after=copyImporter.preview(source,ArchiveImportMode.COPY,namespace);check(after.conflicts.isNotEmpty())
        check(runCatching{source.inputStream().use{copyImporter.apply(it,preview.baseline,ArchiveImportMode.COPY,namespace,preview.digest)}}.isFailure)
        var verified=0
        for(target in listOf(restore,copy))target.captureState(object:ArchiveRecordVisitor {
            override fun message(value:ChatMessageEntity){check(value.content==answer(value.orderIndex) && value.thinking==thinking(value.orderIndex));verified++}
        })
        check(verified==1200 && staging.listFiles().orEmpty().isEmpty())
        println("IMPORT_OK messages=600 exactRecordChecks=$verified manifestBytes=$manifestBytes restore=true copy=true preview=true baselineGuard=true maxHeap=${Runtime.getRuntime().maxMemory()}")
    }
}
