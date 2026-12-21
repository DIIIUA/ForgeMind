package com.forgemind.app.voice.realtime

import android.util.AtomicFile
import com.forgemind.app.data.db.ChatMessageEntity
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** Unimported captions survive a busy chat, call closure, process death, and a failed DB write. */
interface VoiceTranscriptJournalFile {
    fun read(): ByteArray
    fun write(data: ByteArray)
    fun delete()
}
internal class AtomicTranscriptFile(file: File) : VoiceTranscriptJournalFile {
    private val atomic = AtomicFile(file)
    override fun read(): ByteArray = atomic.readFully()
    override fun write(data: ByteArray) {
        val stream = atomic.startWrite()
        try { stream.write(data); atomic.finishWrite(stream) }
        catch (error: Throwable) { atomic.failWrite(stream); throw error }
    }
    override fun delete() = atomic.delete()
}

class VoiceTranscriptJournal(private val directory: File,
    private val fileFactory: (File) -> VoiceTranscriptJournalFile = { AtomicTranscriptFile(it) }) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    @Synchronized fun put(message: ChatMessageEntity) {
        require(message.id.matches(Regex("voice-[a-zA-Z0-9-]+")))
        directory.mkdirs()
        fileFactory(File(directory, "${message.id}.json")).write(json.encodeToString(message).toByteArray(Charsets.UTF_8))
    }
    @Synchronized fun pending(strict: Boolean = false): List<ChatMessageEntity> = directory.listFiles().orEmpty()
        .filter { it.name.endsWith(".json") || it.name.endsWith(".json.bak") }
        .map { File(directory, it.name.removeSuffix(".bak")) }.distinct().mapNotNull { file ->
            val read = runCatching { json.decodeFromString<ChatMessageEntity>(fileFactory(file).read().toString(Charsets.UTF_8)) }
            if (strict) read.getOrThrow() else read.getOrNull()
        }.sortedWith(compareBy({ it.createdAt }, { it.id }))
    @Deprecated("Acknowledge the exact imported snapshot to preserve late transcription updates")
    @Synchronized fun imported(id: String) { fileFactory(File(directory, "$id.json")).delete() }
    /** Do not acknowledge a stale snapshot over newer late-arriving transcription text. */
    @Synchronized fun imported(expected: ChatMessageEntity) {
        val atomic = fileFactory(File(directory, "${expected.id}.json"))
        val current = runCatching { json.decodeFromString<ChatMessageEntity>(atomic.read().toString(Charsets.UTF_8)) }.getOrNull()
        if (current == expected) atomic.delete()
    }
}
