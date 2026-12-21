package com.forgemind.app.voice.realtime

import com.forgemind.app.data.db.ChatMessageEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** Durable mini-chat. Closing a turn or pausing is deliberately NOT closing this conversation. */
@Serializable
data class VoiceConversationRecord(val id: String, val sessionId: String, val providerId: String,
    val modelId: String, val startedAt: Long, val closedAt: Long? = null,
    val endReason: String = "", val imported: Boolean = false, val ownDialogue: Boolean = false)

class VoiceConversationStore(private val directory: File,
    private val fileFactory: (File) -> VoiceTranscriptJournalFile = { AtomicTranscriptFile(it) }) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun folder(id: String): File {
        require(id.matches(Regex("[a-zA-Z0-9-]+")))
        return File(directory, id)
    }
    private fun journal(id: String) = VoiceTranscriptJournal(File(folder(id), "messages"), fileFactory)
    private fun manifest(id: String) = fileFactory(File(folder(id), "conversation.json"))
    private fun read(id: String) = json.decodeFromString<VoiceConversationRecord>(manifest(id).read().toString(Charsets.UTF_8))
    private fun write(record: VoiceConversationRecord) {
        folder(record.id).mkdirs()
        manifest(record.id).write(json.encodeToString(record).toByteArray(Charsets.UTF_8))
    }
    @Synchronized fun begin(record: VoiceConversationRecord) {
        require(record.closedAt == null && !record.imported && record.sessionId.isNotBlank())
        require(!File(folder(record.id), "conversation.json").exists())
        write(record)
    }
    @Synchronized fun put(id: String, message: ChatMessageEntity) {
        val record = read(id)
        check(record.closedAt == null && !record.imported) { "voice_conversation_closed" }
        require(message.sessionId == record.sessionId && message.role in setOf("USER", "ASSISTANT"))
        journal(id).put(message)
    }
    @Synchronized fun messages(id: String): List<ChatMessageEntity> = journal(id).pending(strict = true)
    @Synchronized fun close(id: String, reason: String, now: Long = System.currentTimeMillis()) {
        val record = read(id)
        if (record.closedAt == null) write(record.copy(closedAt = now, endReason = reason))
    }
    /** The caller owns the sole process-wide controller. A previous process cannot still be recording. */
    @Synchronized fun recoverInterrupted(activeId: String?, now: Long = System.currentTimeMillis()) {
        records().filter { it.closedAt == null && it.id != activeId }.forEach { close(it.id, "interrupted", now) }
    }
    @Synchronized fun pending(): List<VoiceConversationRecord> = records()
        .filter { it.closedAt != null && !it.imported }.sortedBy { it.startedAt }
    private fun records(): List<VoiceConversationRecord> = directory.listFiles().orEmpty().filter { it.isDirectory }
        .mapNotNull { runCatching { read(it.name) }.getOrNull() }

    /** One stable ID gives atomic, idempotent DB import even after a crash before acknowledgment. */
    @Synchronized fun importMessage(record: VoiceConversationRecord): ChatMessageEntity? {
        check(record.closedAt != null && !record.imported)
        val turns = messages(record.id)
        require(turns.all { it.sessionId == record.sessionId })
        if (turns.isEmpty()) return null
        val text = buildString {
            appendLine("### Голосовой разговор · ${record.modelId}")
            appendLine(if (record.endReason == "stopped") "Разговор завершён." else "Разговор прерван; сохранён весь полученный текст.")
            appendLine("Запись для контекста. Анализ запускается только по вашему запросу.")
            turns.forEach { message ->
                appendLine(); appendLine(if (message.role == "USER") "**Вы:**" else "**${record.modelId}:**")
                appendLine(message.content)
            }
        }
        return ChatMessageEntity(id = "voice-conversation-${record.id}", sessionId = record.sessionId,
            orderIndex = 0, role = "ASSISTANT", content = text, providerId = record.providerId,
            modelId = record.modelId, createdAt = record.closedAt)
    }
    @Synchronized fun imported(record: VoiceConversationRecord) {
        if (read(record.id) != record) return
        write(record.copy(imported = true)) // DB has committed before this acknowledgment.
        journal(record.id).pending(strict = true).forEach { journal(record.id).imported(it) }
    }
}
