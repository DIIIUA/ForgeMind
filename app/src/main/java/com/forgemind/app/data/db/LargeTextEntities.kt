package com.forgemind.app.data.db

internal fun Map<String,String?>.required(field: String): String = requireNotNull(getValue(field))

internal fun ChatMessageEntity.texts() = mapOf("content" to content,"thinking" to thinking,"toolCallsJson" to toolCallsJson,"toolCardsJson" to toolCardsJson,"attachmentsJson" to attachmentsJson)
internal fun ChatMessageEntity.withTexts(v: Map<String,String?>) = copy(content=v.required("content"),thinking=v.required("thinking"),toolCallsJson=v.required("toolCallsJson"),toolCardsJson=v.required("toolCardsJson"),attachmentsJson=v.required("attachmentsJson"))
internal fun LargeTextStorage.restore(v: ChatMessageEntity) = v.withTexts(v.texts().mapValues { (f,s) -> text("chat_messages",v.id,f,s) })
internal fun LargeTextStorage.restore(v: ChatMessageEntity, externalKeys: Set<Pair<String, String>>) =
    if (externalKeys.isEmpty()) v else v.withTexts(v.texts().mapValues { (f, s) -> textIfExternal("chat_messages", v.id, f, s, externalKeys) })
internal fun LargeTextStorage.restoreAllMessages(rows: List<ChatMessageEntity>): List<ChatMessageEntity> {
    if (rows.isEmpty()) return rows
    val keys = externalFieldKeys("chat_messages")
    return if (keys.isEmpty()) rows else rows.map { restore(it, keys) }
}

internal fun ChatSessionEntity.texts() = mapOf("compactedSummary" to compactedSummary,"customSystemPrompt" to customSystemPrompt,"branchSelectionsJson" to branchSelectionsJson,"agentTaskJson" to agentTaskJson)
internal fun ChatSessionEntity.withTexts(v: Map<String,String?>) = copy(compactedSummary=v.required("compactedSummary"),customSystemPrompt=v.required("customSystemPrompt"),branchSelectionsJson=v.required("branchSelectionsJson"),agentTaskJson=v.required("agentTaskJson"))
internal fun LargeTextStorage.restore(v: ChatSessionEntity) = v.withTexts(v.texts().mapValues { (f,s) -> text("chat_sessions",v.id,f,s) })
internal fun LargeTextStorage.restore(v: ChatSessionEntity, externalKeys: Set<Pair<String, String>>) =
    if (externalKeys.isEmpty()) v else v.withTexts(v.texts().mapValues { (f, s) -> textIfExternal("chat_sessions", v.id, f, s, externalKeys) })
internal fun LargeTextStorage.restoreAllSessions(rows: List<ChatSessionEntity>): List<ChatSessionEntity> {
    if (rows.isEmpty()) return rows
    val keys = externalFieldKeys("chat_sessions")
    return if (keys.isEmpty()) rows else rows.map { restore(it, keys) }
}

internal fun FileSnapshotEntity.texts() = mapOf("previousContent" to previousContent,"newContent" to newContent,"diffPreview" to diffPreview)
internal fun FileSnapshotEntity.withTexts(v: Map<String,String?>) = copy(previousContent=v.getValue("previousContent"),newContent=v.getValue("newContent"),diffPreview=v.required("diffPreview"))
internal fun LargeTextStorage.restore(v: FileSnapshotEntity) = v.withTexts(v.texts().mapValues { (f,s) -> text("file_snapshots",v.id,f,s) })
internal fun LargeTextStorage.restore(v: FileSnapshotEntity, externalKeys: Set<Pair<String, String>>) =
    if (externalKeys.isEmpty()) v else v.withTexts(v.texts().mapValues { (f, s) -> textIfExternal("file_snapshots", v.id, f, s, externalKeys) })
internal fun LargeTextStorage.restoreAllSnapshots(rows: List<FileSnapshotEntity>): List<FileSnapshotEntity> {
    if (rows.isEmpty()) return rows
    val keys = externalFieldKeys("file_snapshots")
    return if (keys.isEmpty()) rows else rows.map { restore(it, keys) }
}

internal fun CompactionCheckpointEntity.texts() = mapOf("previousSummary" to previousSummary,"appliedSummary" to appliedSummary)
internal fun CompactionCheckpointEntity.withTexts(v: Map<String,String?>) = copy(previousSummary=v.required("previousSummary"),appliedSummary=v.required("appliedSummary"))
internal fun LargeTextStorage.restore(v: CompactionCheckpointEntity) = v.withTexts(v.texts().mapValues { (f,s) -> text("compaction_checkpoints",v.id,f,s) })
internal fun LargeTextStorage.restore(v: CompactionCheckpointEntity, externalKeys: Set<Pair<String, String>>) =
    if (externalKeys.isEmpty()) v else v.withTexts(v.texts().mapValues { (f, s) -> textIfExternal("compaction_checkpoints", v.id, f, s, externalKeys) })
internal fun LargeTextStorage.restoreAllCheckpoints(rows: List<CompactionCheckpointEntity>): List<CompactionCheckpointEntity> {
    if (rows.isEmpty()) return rows
    val keys = externalFieldKeys("compaction_checkpoints")
    return if (keys.isEmpty()) rows else rows.map { restore(it, keys) }
}

internal fun McpServerEntity.texts() = mapOf("cachedToolsJson" to cachedToolsJson,"instructions" to instructions,"headersJson" to headersJson)
internal fun McpServerEntity.withTexts(v: Map<String,String?>) = copy(cachedToolsJson=v.required("cachedToolsJson"),instructions=v.required("instructions"),headersJson=v.required("headersJson"))
internal fun LargeTextStorage.restore(v: McpServerEntity) = v.withTexts(v.texts().mapValues { (f,s) -> text("mcp_servers",v.id,f,s) })

internal fun MemoryNoteEntity.texts() = mapOf("content" to content,"searchText" to searchText)
internal fun MemoryNoteEntity.withTexts(v: Map<String,String?>) = copy(content=v.required("content"),searchText=v.required("searchText"))
internal fun LargeTextStorage.restore(v: MemoryNoteEntity) = v.withTexts(v.texts().mapValues { (f,s) -> text("memory_notes",v.id,f,s) })

internal fun MemoryProposalEntity.texts() = mapOf("previousContent" to previousContent,"content" to content)
internal fun MemoryProposalEntity.withTexts(v: Map<String,String?>) = copy(previousContent=v.required("previousContent"),content=v.required("content"))
internal fun LargeTextStorage.restore(v: MemoryProposalEntity) = v.withTexts(v.texts().mapValues { (f,s) -> text("memory_proposals",v.id,f,s) })

internal fun AssistantProfileEntity.texts() = mapOf("instructions" to instructions,"generationConfigJson" to generationConfigJson)
internal fun AssistantProfileEntity.withTexts(v: Map<String,String?>) = copy(instructions=v.required("instructions"),generationConfigJson=v.required("generationConfigJson"))
internal fun LargeTextStorage.restore(v: AssistantProfileEntity) = v.withTexts(v.texts().mapValues { (f,s) -> text("assistant_profiles",v.id,f,s) })
