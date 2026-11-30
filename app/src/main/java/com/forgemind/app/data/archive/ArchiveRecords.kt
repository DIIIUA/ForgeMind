package com.forgemind.app.data.archive

import com.forgemind.app.data.db.*
import com.forgemind.app.data.knowledge.KnowledgeArchiveDocument
import com.forgemind.app.data.usage.UsageAttemptRecord
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.serialization.KSerializer

data class ArchiveManifestMetadata(val formatVersion:Int=10,val exportedAt:Long=0,
    val attachmentPaths:Map<String,String> = emptyMap(),val missingAttachments:List<MissingArchiveAttachment> = emptyList(),
    val missingKnowledgeSources:List<String> = emptyList())

class ArchiveKind<T:Any> private constructor(val name:String,val serializer:KSerializer<T>,val id:(T)->String,
    val deliver:(ArchiveRecordVisitor,T)->Unit) {
    companion object {
        val Folders=ArchiveKind("folders",ChatFolderEntity.serializer(),ChatFolderEntity::id,ArchiveRecordVisitor::folder)
        val Sessions=ArchiveKind("sessions",ChatSessionEntity.serializer(),ChatSessionEntity::id,ArchiveRecordVisitor::session)
        val Messages=ArchiveKind("messages",ChatMessageEntity.serializer(),ChatMessageEntity::id,ArchiveRecordVisitor::message)
        val Checkpoints=ArchiveKind("compactionCheckpoints",CompactionCheckpointEntity.serializer(),CompactionCheckpointEntity::id,ArchiveRecordVisitor::checkpoint)
        val Assistants=ArchiveKind("assistants",AssistantProfileEntity.serializer(),AssistantProfileEntity::id,ArchiveRecordVisitor::assistant)
        val Notes=ArchiveKind("memoryNotes",MemoryNoteEntity.serializer(),MemoryNoteEntity::id,ArchiveRecordVisitor::note)
        val Proposals=ArchiveKind("memoryProposals",MemoryProposalEntity.serializer(),MemoryProposalEntity::id,ArchiveRecordVisitor::proposal)
        val Schedules=ArchiveKind("schedules",ScheduledPrompt.serializer(),ScheduledPrompt::id,ArchiveRecordVisitor::schedule)
        val Snapshots=ArchiveKind("snapshots",FileSnapshotEntity.serializer(),FileSnapshotEntity::id,ArchiveRecordVisitor::snapshot)
        val Knowledge=ArchiveKind("knowledgeDocuments",KnowledgeArchiveDocument.serializer(),{it:KnowledgeArchiveDocument->it.document.id},ArchiveRecordVisitor::knowledge)
        val Usage=ArchiveKind("usageAttempts",UsageAttemptRecord.serializer(),UsageAttemptRecord::id,ArchiveRecordVisitor::usage)
        val ALL:List<ArchiveKind<*>> = listOf(Folders,Sessions,Messages,Checkpoints,Assistants,Notes,Proposals,Schedules,Snapshots,Knowledge,Usage)
    }
}

/** A new iteration must return the same frozen records. Iterators close resources before yielding a record. */
interface ArchiveRecords {
    val metadata:ArchiveManifestMetadata
    fun <T:Any> rows(kind:ArchiveKind<T>):Sequence<T>
    fun <T:Any> get(kind:ArchiveKind<T>,id:String):T?=rows(kind).firstOrNull{kind.id(it)==id}
    fun <T:Any> ids(kind:ArchiveKind<T>):Set<String> = rows(kind).map(kind.id).toSet()
    fun <T:Any> count(kind:ArchiveKind<T>):Int=rows(kind).count()
}
interface ArchiveRecordLookup {suspend fun <T:Any> get(kind:ArchiveKind<T>,id:String):T?}
val ArchiveRecords.folders get()=rows(ArchiveKind.Folders)
val ArchiveRecords.sessions get()=rows(ArchiveKind.Sessions)
val ArchiveRecords.messages get()=rows(ArchiveKind.Messages)
val ArchiveRecords.compactionCheckpoints get()=rows(ArchiveKind.Checkpoints)
val ArchiveRecords.assistants get()=rows(ArchiveKind.Assistants)
val ArchiveRecords.memoryNotes get()=rows(ArchiveKind.Notes)
val ArchiveRecords.memoryProposals get()=rows(ArchiveKind.Proposals)
val ArchiveRecords.schedules get()=rows(ArchiveKind.Schedules)
val ArchiveRecords.snapshots get()=rows(ArchiveKind.Snapshots)
val ArchiveRecords.knowledgeDocuments get()=rows(ArchiveKind.Knowledge)
val ArchiveRecords.usageAttempts get()=rows(ArchiveKind.Usage)

abstract class ArchiveRecordSink:ArchiveRecordVisitor {
    abstract fun <T:Any> accept(kind:ArchiveKind<T>,value:T)
    final override fun folder(value:ChatFolderEntity)=accept(ArchiveKind.Folders,value)
    final override fun session(value:ChatSessionEntity)=accept(ArchiveKind.Sessions,value)
    final override fun message(value:ChatMessageEntity)=accept(ArchiveKind.Messages,value)
    final override fun checkpoint(value:CompactionCheckpointEntity)=accept(ArchiveKind.Checkpoints,value)
    final override fun assistant(value:AssistantProfileEntity)=accept(ArchiveKind.Assistants,value)
    final override fun note(value:MemoryNoteEntity)=accept(ArchiveKind.Notes,value)
    final override fun proposal(value:MemoryProposalEntity)=accept(ArchiveKind.Proposals,value)
    final override fun schedule(value:ScheduledPrompt)=accept(ArchiveKind.Schedules,value)
    final override fun snapshot(value:FileSnapshotEntity)=accept(ArchiveKind.Snapshots,value)
    final override fun knowledge(value:KnowledgeArchiveDocument)=accept(ArchiveKind.Knowledge,value)
    final override fun usage(value:UsageAttemptRecord)=accept(ArchiveKind.Usage,value)
}
fun ArchiveRecords.visit(sink:ArchiveRecordVisitor) {
    fun <T:Any> emit(kind:ArchiveKind<T>){rows(kind).forEach{kind.deliver(sink,it)}}
    ArchiveKind.ALL.forEach{emit(it)}
}
class BundleArchiveRecords(private val bundle:ChatArchiveBundle):ArchiveRecords {
    private val lookups=mutableMapOf<ArchiveKind<*>,Map<String,Any>>()
    override val metadata=ArchiveManifestMetadata(bundle.formatVersion,bundle.exportedAt,bundle.attachmentPaths,bundle.missingAttachments,bundle.missingKnowledgeSources)
    @Suppress("UNCHECKED_CAST")
    override fun <T:Any> rows(kind:ArchiveKind<T>):Sequence<T> = when(kind) {
        ArchiveKind.Folders->bundle.folders;ArchiveKind.Sessions->bundle.sessions;ArchiveKind.Messages->bundle.messages
        ArchiveKind.Checkpoints->bundle.compactionCheckpoints;ArchiveKind.Assistants->bundle.assistants;ArchiveKind.Notes->bundle.memoryNotes
        ArchiveKind.Proposals->bundle.memoryProposals;ArchiveKind.Schedules->bundle.schedules;ArchiveKind.Snapshots->bundle.snapshots
        ArchiveKind.Knowledge->bundle.knowledgeDocuments;ArchiveKind.Usage->bundle.usageAttempts;else->error("Unknown archive family")
    }.asSequence() as Sequence<T>
    @Suppress("UNCHECKED_CAST")
    override fun <T:Any> get(kind:ArchiveKind<T>,id:String):T? = lookups.getOrPut(kind){rows(kind).associateBy(kind.id)}[id] as T?
}
/** Compatibility API only. App import/preview use ArchiveRecords and must never call this collector. */
fun ArchiveRecords.collectBundle()=ChatArchiveBundle(metadata.formatVersion,metadata.exportedAt,folders.toList(),sessions.toList(),
    messages.toList(),compactionCheckpoints.toList(),assistants.toList(),memoryNotes.toList(),memoryProposals.toList(),schedules.toList(),
    snapshots.toList(),metadata.attachmentPaths,metadata.missingAttachments,knowledgeDocuments.toList(),metadata.missingKnowledgeSources,usageAttempts.toList())

class TransformedArchiveRecords(private val original:ArchiveRecords,override val metadata:ArchiveManifestMetadata,
    private val transforms:Map<ArchiveKind<*>,Sequence<*>>):ArchiveRecords {
    @Suppress("UNCHECKED_CAST")
    override fun <T:Any> rows(kind:ArchiveKind<T>)=(transforms[kind] as? Sequence<T>)?:original.rows(kind)
}
