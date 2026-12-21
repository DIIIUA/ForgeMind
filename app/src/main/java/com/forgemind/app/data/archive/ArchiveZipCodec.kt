package com.forgemind.app.data.archive

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.DigestOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@Serializable
data class ArchiveEntryDigest(val path: String, val bytes: Long, val sha256: String)

@Serializable
data class ArchiveIntegrity(val version: Int = 1, val entries: List<ArchiveEntryDigest>)

data class ArchiveInspection(
    val bundle: ChatArchiveBundle,
    val attachments: Int,
    val integrityVerified: Boolean,
    val verifiedEntries: Int
)

/** Detects missing/altered entries. This is an integrity manifest, not a digital signature. */
@OptIn(ExperimentalSerializationApi::class)
object ArchiveZipCodec {
    internal const val MAX_ENTRIES = 20_000
    internal const val MAX_INTEGRITY_BYTES = 8L * 1024 * 1024
    internal const val MAX_INSPECT_MANIFEST_BYTES = 128L * 1024 * 1024
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val sink = object : OutputStream() {
        override fun write(value: Int) = Unit
        override fun write(buffer: ByteArray, offset: Int, length: Int) = Unit
    }
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    fun bundleHash(bundle: ChatArchiveBundle): String {
        val digest = MessageDigest.getInstance("SHA-256")
        json.encodeToStream(bundle, DigestOutputStream(sink, digest))
        return hex(digest.digest())
    }

    fun validatePath(path: String) {
        require(path.isNotBlank() && !path.startsWith('/') && !path.contains(':') &&
            !path.contains('\\') && !path.contains('\u0000') &&
            path.removeSuffix("/").split('/').none { it.isEmpty() || it == ".." || it == "." }) { "Небезопасный путь в архиве" }
    }

    class Writer(private val zip: ZipOutputStream) {
        private val entries = mutableListOf<ArchiveEntryDigest>()
        private val names = mutableSetOf<String>()
        private var expanded = 0L
        private var finished = false

        fun entry(path: String, write: (OutputStream) -> Unit) {
            check(!finished)
            validatePath(path)
            require(path != "integrity.json" && names.add(path)) { "Повторное имя файла в архиве" }
            require(names.size < MAX_ENTRIES) { "Слишком много файлов в архиве" }
            zip.putNextEntry(ZipEntry(path))
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            val stream = object : FilterOutputStream(zip) {
                override fun write(value: Int) { write(byteArrayOf(value.toByte()), 0, 1) }
                override fun write(buffer: ByteArray, offset: Int, length: Int) {
                    require(expanded + length <= ArchivePreviewReader.MAX_EXPANDED) { "Распакованный архив больше 512 МБ" }
                    out.write(buffer, offset, length)
                    digest.update(buffer, offset, length)
                    bytes += length; expanded += length
                }
                override fun close() { flush() }
            }
            write(stream)
            stream.flush()
            zip.closeEntry()
            entries += ArchiveEntryDigest(path, bytes, hex(digest.digest()))
        }

        fun manifest(bundle: ChatArchiveBundle) = entry("manifest.json") { json.encodeToStream(bundle, it) }

        fun finish() {
            check(!finished)
            require("manifest.json" in names)
            // Buffer only the small index so its size and the total expansion limit are known.
            val bytes = json.encodeToString(ArchiveIntegrity.serializer(), ArchiveIntegrity(entries = entries)).toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_INTEGRITY_BYTES && expanded + bytes.size <= ArchivePreviewReader.MAX_EXPANDED)
            zip.putNextEntry(ZipEntry("integrity.json")); zip.write(bytes); zip.closeEntry()
            finished = true
        }
    }

    fun inspect(input: InputStream): ArchiveInspection {
        val scanned = ArchiveZipScan.read(input) { manifestStream ->
            var manifestRead = 0L
            val bounded = object : java.io.FilterInputStream(manifestStream) {
                override fun read(): Int {
                    val v = `in`.read()
                    if (v >= 0) {
                        manifestRead++
                        require(manifestRead <= MAX_INSPECT_MANIFEST_BYTES) { "manifest.json слишком велик для загрузки в память" }
                    }
                    return v
                }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val n = `in`.read(b, off, len)
                    if (n > 0) {
                        manifestRead += n
                        require(manifestRead <= MAX_INSPECT_MANIFEST_BYTES) { "manifest.json слишком велик для загрузки в память" }
                    }
                    return n
                }
            }
            json.decodeFromStream<ChatArchiveBundle>(bounded)
        }
        val restored = scanned.manifest
        val observed = scanned.observed
        require(restored.formatVersion>=11 || restored.sessions.all { it.chatMode=="chat" && it.sparkConfigJson=="{}" }) { "Spark requires archive format 11" }
        require(restored.formatVersion in 1..11) { "Неподдерживаемая версия архива" }
        if (restored.formatVersion >= 6) require(scanned.verified) { "Нет индекса целостности архива" }
        fun unique(ids: List<String>) = require(ids.all { it.isNotBlank() } && ids.distinct().size == ids.size) { "Повторные или пустые ID в архиве" }
        unique(restored.sessions.map { it.id }); unique(restored.messages.map { it.id })
        com.forgemind.app.data.db.FolderHierarchy.validate(restored.folders)
        unique(restored.folders.map { it.id }); unique(restored.assistants.map { it.id })
        unique(restored.memoryNotes.map { it.id }); unique(restored.memoryProposals.map { it.id })
        unique(restored.compactionCheckpoints.map { it.id }); unique(restored.snapshots.map { it.id })
        val sessions = restored.sessions.mapTo(mutableSetOf()) { it.id }
        require(restored.messages.all { it.sessionId in sessions } && restored.snapshots.all { it.sessionId in sessions }) { "Сообщение или снимок без чата" }
        require(restored.compactionCheckpoints.all { it.sessionId in sessions }) { "Контрольная точка без чата" }
        restored.sessions.forEach { com.forgemind.app.agent.tasks.TaskPlanCodec.decode(it.agentTaskJson) }
        restored.assistants.forEach(com.forgemind.app.data.memory.AssistantPolicy::validate)
        require(restored.schedules.size <= 100 && restored.schedules.distinctBy { it.id }.size == restored.schedules.size) { "Некорректные расписания" }
        restored.schedules.forEach { require(it.sessionId in sessions); com.forgemind.app.scheduling.SchedulePolicy.validate(it) }
        for (relative in restored.attachmentPaths.values) {
            validatePath(relative)
            require("attachments/$relative" in observed) { "В архиве отсутствует вложение" }
        }
        if (restored.formatVersion >= 6) {
            val missing = restored.missingAttachments.toSet()
            for (message in restored.messages) {
                val attachments = json.decodeFromString<List<com.forgemind.app.data.model.ChatAttachment>>(message.attachmentsJson)
                for (attachment in attachments) {
                    require(attachment.localPath in restored.attachmentPaths ||
                        MissingArchiveAttachment(message.id, attachment.id, attachment.name) in missing) { "Нет файла или сведений об отсутствии вложения" }
                }
            }
        }
        require(restored.formatVersion>=10 || restored.usageAttempts.isEmpty())
        unique(restored.usageAttempts.map { it.id })
        restored.usageAttempts.forEach(ArchiveUsageRules::validate)
        require(restored.formatVersion >= 8 || restored.knowledgeDocuments.isEmpty() && restored.missingKnowledgeSources.isEmpty())
        unique(restored.knowledgeDocuments.map { it.document.id })
        val folders = restored.folders.map { it.id }.toSet()
        val assistants = restored.assistants.map { it.id }.toSet()
        val sourceHashes = restored.knowledgeDocuments.map { it.document.sourceHash }.toSet()
        require(restored.missingKnowledgeSources.distinct().size == restored.missingKnowledgeSources.size &&
            restored.missingKnowledgeSources.all { it in sourceHashes })
        for (snapshot in restored.knowledgeDocuments) {
            com.forgemind.app.data.knowledge.KnowledgePolicy.validateArchive(snapshot)
            val doc = snapshot.document
            require(doc.chatId == null || doc.chatId in sessions)
            require(doc.folderId == null || doc.folderId in folders)
            require(doc.assistantId == null || doc.assistantId in assistants)
            val original = observed["knowledge_sources/${doc.sourceHash}"]
            if (original != null) require(original.sha256 == doc.sourceHash && original.bytes == doc.sourceBytes.toLong())
            else require(doc.sourceHash in restored.missingKnowledgeSources) { "Missing knowledge source without a warning record" }
        }
        require(observed.keys.filter { it.startsWith("knowledge_sources/") }.all { it.removePrefix("knowledge_sources/") in sourceHashes })
        return ArchiveInspection(restored, observed.keys.count { it.startsWith("attachments/") }, scanned.verified, if(scanned.verified) observed.size else 0)
    }
}
