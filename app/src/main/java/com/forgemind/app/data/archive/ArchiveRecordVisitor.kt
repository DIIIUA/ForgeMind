package com.forgemind.app.data.archive

import com.forgemind.app.data.db.*
import com.forgemind.app.data.knowledge.KnowledgeArchiveDocument
import com.forgemind.app.data.usage.UsageAttemptRecord
import com.forgemind.app.scheduling.ScheduledPrompt

/** Records arrive before the final integrity trailer. Consumers may stage them, never apply them directly. */
interface ArchiveRecordVisitor {
    fun folder(value: ChatFolderEntity) = Unit
    fun session(value: ChatSessionEntity) = Unit
    fun message(value: ChatMessageEntity) = Unit
    fun checkpoint(value: CompactionCheckpointEntity) = Unit
    fun assistant(value: AssistantProfileEntity) = Unit
    fun note(value: MemoryNoteEntity) = Unit
    fun proposal(value: MemoryProposalEntity) = Unit
    fun schedule(value: ScheduledPrompt) = Unit
    fun snapshot(value: FileSnapshotEntity) = Unit
    fun knowledge(value: KnowledgeArchiveDocument) = Unit
    fun usage(value: UsageAttemptRecord) = Unit
    companion object { val NONE: ArchiveRecordVisitor = object : ArchiveRecordVisitor {} }
}

data class ArchiveInspectionSummary(val formatVersion: Int, val recordCounts: Map<String, Int>,
    val schedules: List<ScheduledPrompt>, val attachments: Int, val integrityVerified: Boolean,
    val verifiedEntries: Int, val maxCapturedRecordChars: Int,
    val manifest: ArchiveManifestMetadata = ArchiveManifestMetadata(formatVersion)) {
    val sessions get() = recordCounts["sessions"] ?: 0
    val messages get() = recordCounts["messages"] ?: 0
    val missingAttachments get() = recordCounts["missingAttachments"] ?: 0
    val missingKnowledgeSources get() = recordCounts["missingKnowledgeSources"] ?: 0
    val hasUserData get() = recordCounts.any { (kind,count) -> count>0 && kind !in setOf("missingAttachments","missingKnowledgeSources") }
}
