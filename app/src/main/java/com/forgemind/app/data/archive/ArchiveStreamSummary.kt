package com.forgemind.app.data.archive

import com.forgemind.app.data.db.*
import com.forgemind.app.data.knowledge.*
import com.forgemind.app.data.memory.AssistantPolicy
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.usage.UsageAttemptRecord
import com.forgemind.app.scheduling.*
import kotlinx.serialization.json.Json
import java.io.InputStream

internal object ArchiveUsageRules {
    fun validate(row: UsageAttemptRecord) {
        require(row.id.isNotBlank() && row.chargeId.isNotBlank() &&
            listOf(row.id,row.chargeId,row.sessionId,row.rootSessionId,row.messageId,row.turnId,row.providerId,row.modelId,row.purpose)
                .all { it.length<=512 && it.none(Char::isISOControl) })
        require(row.startedAt>=0 && row.updatedAt>=0 && row.estimatedInput>=0 && row.estimatedOutput>=0 && row.usage.valid())
        require(row.outcome in setOf("RUNNING","SUCCEEDED","FAILED","INCOMPLETE","INTERRUPTED","CANCELLED"))
        row.pricing?.validate()
        require(row.usage.providerCost==null || row.usage.providerCost.length<=64 && runCatching {
            val amount=java.math.BigDecimal(row.usage.providerCost);amount.signum()>=0 && amount.scale() in -20..30 && amount.precision()<=40
        }.getOrDefault(false))
        require(row.usage.costCurrency==null || row.usage.costCurrency.isNotBlank() && row.usage.costCurrency.length<=12 && row.usage.costCurrency.none(Char::isISOControl))
    }
}

/** Bodies are validated and released record by record. IDs/reference metadata scale with record count. */
object ArchiveStreamInspector {
    fun inspect(input: InputStream, visitor: ArchiveRecordVisitor = ArchiveRecordVisitor.NONE,
        checkCancelled: () -> Unit = {}): ArchiveInspectionSummary {
        val state=SummaryState(visitor)
        val zip=ArchiveZipScan.read(input,checkCancelled) { stream -> state.read(stream,checkCancelled);state }
        return state.finish(zip.observed,zip.verified)
    }
    private data class AttachmentNeed(val message: String,val id: String,val name: String,val path: String)
    private data class KnowledgeNeed(val hash: String,val bytes: Int,val chat: String?,val folder: String?,val assistant: String?)
    private class SummaryState(private val visitor: ArchiveRecordVisitor) {
        private val json=Json { ignoreUnknownKeys=true;encodeDefaults=true }
        private val arrays=setOf("folders","sessions","messages","compactionCheckpoints","assistants","memoryNotes","memoryProposals",
            "schedules","snapshots","missingAttachments","knowledgeDocuments","missingKnowledgeSources","usageAttempts")
        private val counts=linkedMapOf<String,Int>()
        private val identifiers=mutableMapOf<String,MutableSet<String>>()
        private val requiredSessions=mutableSetOf<String>()
        private val folders=mutableListOf<ChatFolderEntity>()
        private val schedules=mutableListOf<ScheduledPrompt>()
        private val attachmentNeeds=mutableListOf<AttachmentNeed>()
        private val missingAttachments=mutableSetOf<MissingArchiveAttachment>()
        private val missingAttachmentRows=mutableListOf<MissingArchiveAttachment>()
        private val knowledgeNeeds=mutableListOf<KnowledgeNeed>()
        private val missingKnowledge=mutableSetOf<String>()
        private var attachmentPaths=emptyMap<String,String>()
        private var invalidAttachmentMetadata=false
        private var version=11
        private var hasSparkMetadata=false
        private var exportedAt=0L // An absent legacy timestamp is unknown, not a new wall-clock value on each read.
        private var maxCaptured=0
        private fun unique(kind:String,id:String) {
            require(id.isNotBlank() && identifiers.getOrPut(kind){mutableSetOf()}.add(id)) {"Повторные или пустые ID в архиве"}
        }
        fun read(input:InputStream,checkCancelled:()->Unit) {
            val reader=ArchiveJsonStream(input,arrays,setOf("formatVersion","exportedAt","attachmentPaths"),checkCancelled)
            reader.visit(field={name,raw -> when(name) {
                "formatVersion" -> version=json.decodeFromString<Int>(raw)
                "exportedAt" -> exportedAt=json.decodeFromString<Long>(raw)
                "attachmentPaths" -> attachmentPaths=json.decodeFromString<Map<String,String>>(raw)
            } }, record={name,raw ->
                counts[name]=(counts[name]?:0)+1
                when(name) {
                    "folders" -> json.decodeFromString<ChatFolderEntity>(raw).let {
                        unique(name,it.id);folders+=it.copy(name="");visitor.folder(it)
                    }
                    "sessions" -> json.decodeFromString<ChatSessionEntity>(raw).let {
                        if(it.chatMode!="chat" || it.sparkConfigJson!="{}") hasSparkMetadata=true
                        unique(name,it.id);com.forgemind.app.agent.tasks.TaskPlanCodec.decode(it.agentTaskJson);visitor.session(it)
                    }
                    "messages" -> json.decodeFromString<ChatMessageEntity>(raw).let { message ->
                        unique(name,message.id);requiredSessions+=message.sessionId
                        val attachments=try { json.decodeFromString<List<ChatAttachment>>(message.attachmentsJson) }
                            catch(_:Exception){invalidAttachmentMetadata=true;emptyList()}
                        attachments.forEach { attachment -> attachmentNeeds+=AttachmentNeed(message.id,attachment.id,attachment.name,attachment.localPath) }
                        visitor.message(message)
                    }
                    "compactionCheckpoints" -> json.decodeFromString<CompactionCheckpointEntity>(raw).let {
                        unique(name,it.id);requiredSessions+=it.sessionId;visitor.checkpoint(it)
                    }
                    "assistants" -> json.decodeFromString<AssistantProfileEntity>(raw).let {
                        unique(name,it.id);AssistantPolicy.validate(it);visitor.assistant(it)
                    }
                    "memoryNotes" -> json.decodeFromString<MemoryNoteEntity>(raw).let { unique(name,it.id);visitor.note(it) }
                    "memoryProposals" -> json.decodeFromString<MemoryProposalEntity>(raw).let { unique(name,it.id);visitor.proposal(it) }
                    "schedules" -> json.decodeFromString<ScheduledPrompt>(raw).let {
                        require(counts.getValue(name)<=100){"Некорректные расписания"};unique(name,it.id)
                        requiredSessions+=it.sessionId;SchedulePolicy.validate(it);schedules+=it;visitor.schedule(it)
                    }
                    "snapshots" -> json.decodeFromString<FileSnapshotEntity>(raw).let {
                        unique(name,it.id);requiredSessions+=it.sessionId;visitor.snapshot(it)
                    }
                    "missingAttachments" -> json.decodeFromString<MissingArchiveAttachment>(raw).let {missingAttachments+=it;missingAttachmentRows+=it}
                    "missingKnowledgeSources" -> json.decodeFromString<String>(raw).let {
                        require(missingKnowledge.add(it)){"Повторный отсутствующий источник базы знаний"}
                    }
                    "knowledgeDocuments" -> json.decodeFromString<KnowledgeArchiveDocument>(raw).let { snapshot ->
                        unique(name,snapshot.document.id);KnowledgePolicy.validateArchive(snapshot)
                        val doc=snapshot.document
                        knowledgeNeeds+=KnowledgeNeed(doc.sourceHash,doc.sourceBytes,doc.chatId,doc.folderId,doc.assistantId)
                        visitor.knowledge(snapshot)
                    }
                    "usageAttempts" -> json.decodeFromString<UsageAttemptRecord>(raw).let {
                        unique(name,it.id);ArchiveUsageRules.validate(it);visitor.usage(it)
                    }
                }
            })
            maxCaptured=reader.maxCapturedChars
        }
        fun finish(observed:Map<String,ArchiveEntryDigest>,verified:Boolean):ArchiveInspectionSummary {
            require(version>=11 || !hasSparkMetadata) {"Spark requires archive format 11"}
            require(version in 1..11){"Неподдерживаемая версия архива"}
            if(version>=6)require(verified){"Нет индекса целостности архива"}
            FolderHierarchy.validate(folders)
            val sessions=identifiers["sessions"].orEmpty()
            require(requiredSessions.all{it in sessions}){"Сообщение, снимок, контрольная точка или расписание без чата"}
            attachmentPaths.values.forEach {
                ArchiveZipCodec.validatePath(it);require("attachments/$it" in observed){"В архиве отсутствует вложение"}
            }
            if(version>=6) {
                require(!invalidAttachmentMetadata){"Некорректные метаданные вложений"}
                for(need in attachmentNeeds)require(need.path in attachmentPaths ||
                    MissingArchiveAttachment(need.message,need.id,need.name) in missingAttachments){"Нет файла или сведений об отсутствии вложения"}
            }
            require(version>=10 || counts["usageAttempts"].let{it==null || it==0})
            require(version>=8 || knowledgeNeeds.isEmpty() && missingKnowledge.isEmpty())
            val folderIds=identifiers["folders"].orEmpty();val assistantIds=identifiers["assistants"].orEmpty()
            val sourceHashes=knowledgeNeeds.mapTo(mutableSetOf()){it.hash}
            require(missingKnowledge.all{it in sourceHashes})
            for(need in knowledgeNeeds) {
                require(need.chat==null || need.chat in sessions)
                require(need.folder==null || need.folder in folderIds)
                require(need.assistant==null || need.assistant in assistantIds)
                val original=observed["knowledge_sources/${need.hash}"]
                if(original!=null)require(original.sha256==need.hash && original.bytes==need.bytes.toLong())
                else require(need.hash in missingKnowledge){"Missing knowledge source without a warning record"}
            }
            require(observed.keys.filter{it.startsWith("knowledge_sources/")}.all{it.removePrefix("knowledge_sources/") in sourceHashes})
            return ArchiveInspectionSummary(version,counts.toMap(),schedules.toList(),observed.keys.count{it.startsWith("attachments/")},
                verified,if(verified)observed.size else 0,maxCaptured,
                ArchiveManifestMetadata(version,exportedAt,attachmentPaths,missingAttachmentRows.toList(),missingKnowledge.toList()))
        }
    }
}
