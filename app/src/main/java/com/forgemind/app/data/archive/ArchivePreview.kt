package com.forgemind.app.data.archive

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

data class ArchiveChange(val kind: String, val id: String, val action: String, val before: String, val after: String)
data class ArchivePreview(val file: File, val digest: String, val baseline: String, val changes: List<ArchiveChange>,
    val sessions: Int, val messages: Int, val attachments: Int, val preservedSessions: Int,
    val integrityVerified: Boolean = false, val verifiedEntries: Int = 0,
    val mode: ArchiveImportMode = ArchiveImportMode.RESTORE,
    val copyNamespace: String = java.util.UUID.randomUUID().toString(),
    val warnings: List<String> = emptyList(), val conflicts: List<String> = emptyList())

object ArchivePreviewReader {
    const val MAX_COMPRESSED = 256L * 1024 * 1024
    const val MAX_EXPANDED = 512L * 1024 * 1024
    fun hash(file: File): String = file.inputStream().use { stream ->
        val digest=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(65536)
        while(true){val n=stream.read(buffer);if(n<0)break;digest.update(buffer,0,n)}
        digest.digest().joinToString(""){"%02x".format(it)}
    }
    fun copyBounded(input: InputStream, file: File) {
        file.outputStream().use { out ->
            val buffer=ByteArray(65536);var total=0L
            while(true){val n=input.read(buffer);if(n<0)break;total+=n;require(total<=MAX_COMPRESSED){"Архив больше 256 МБ"};out.write(buffer,0,n)}
        }
    }
    fun inspectSummary(input: InputStream): ArchiveInspectionSummary = ArchiveStreamInspector.inspect(input)
    fun inspectSummary(input: InputStream, checkCancelled: () -> Unit): ArchiveInspectionSummary =
        ArchiveStreamInspector.inspect(input, checkCancelled = checkCancelled)
    fun inspectDetailed(input: InputStream): ArchiveInspection = ArchiveZipCodec.inspect(input)
    fun inspect(input: InputStream): Pair<ChatArchiveBundle, Int> = inspectDetailed(input).let { it.bundle to it.attachments }
}

object ArchiveComparison {
    private fun fingerprint(text: String): String = "${text.length} симв., SHA-256 " +
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(16)

    private fun messageLabel(message: com.forgemind.app.data.db.ChatMessageEntity): String = buildString {
        appendLine(message.content.take(240))
        appendLine("Текст: ${fingerprint(message.content)}")
        appendLine("Размышления: ${fingerprint(message.thinking)}")
        appendLine("Вызовы: ${fingerprint(message.toolCallsJson)}; карточки: ${fingerprint(message.toolCardsJson)}")
        append("Вложения: ${fingerprint(message.attachmentsJson)}")
    }

    fun compare(current:ChatArchiveBundle,incoming:ChatArchiveBundle):List<ArchiveChange> = kotlinx.coroutines.runBlocking {
        val records=BundleArchiveRecords(current)
        compareRows(object:ArchiveRecordLookup {
            override suspend fun <T:Any> get(kind:ArchiveKind<T>,id:String)=records.get(kind,id)
        },BundleArchiveRecords(incoming))
    }
    suspend fun compareRows(current:ArchiveRecordLookup,incoming:ArchiveRecords):List<ArchiveChange> {
        val changes=mutableListOf<ArchiveChange>()
        suspend fun <T:Any> compareKind(kind:String,family:ArchiveKind<T>,label:(T)->String,keepExisting:Boolean=false) {
            for(value in incoming.rows(family)) {
                val id=family.id(value);val previous=current.get(family,id)
                val action=when{previous==null->"Добавить";previous==value->"Без изменений";keepExisting->"Сохранить текущую запись";else->"Заменить"}
                changes+=ArchiveChange(kind,id,action,previous?.let(label).orEmpty(),label(value))
            }
        }
        compareKind("Чат",ArchiveKind.Sessions,{it.title})
        compareKind("Расходы",ArchiveKind.Usage,{"${it.providerId} / ${it.modelId}: ${fingerprint(com.forgemind.app.data.db.UsageAttemptEntity.from(it).payload)}"},true)
        compareKind("Сообщение",ArchiveKind.Messages,::messageLabel)
        compareKind("Папка",ArchiveKind.Folders,{it.name})
        compareKind("Ассистент",ArchiveKind.Assistants,{it.name},true)
        compareKind("Память",ArchiveKind.Notes,{it.title},true)
        compareKind("Предложение памяти",ArchiveKind.Proposals,{it.title},true)
        compareKind("Контрольная точка",ArchiveKind.Checkpoints,{"${it.sessionId}: ${fingerprint(it.appliedSummary)}"},true)
        compareKind("Снимок файла",ArchiveKind.Snapshots,{"${it.filePath}\nДо: ${it.previousContent?.let(::fingerprint) ?: "нет"}\nПосле: ${it.newContent?.let(::fingerprint) ?: "нет"}"})
        compareKind("База знаний",ArchiveKind.Knowledge,{"${it.document.title}: ${it.document.chunkCount} фрагментов, SHA-256 ${it.document.textHash}"},true)
        incoming.metadata.missingKnowledgeSources.forEach {changes+=ArchiveChange("Оригинал базы знаний",it,"Нет исходного файла","",it)}
        incoming.metadata.missingAttachments.forEach {changes+=ArchiveChange("Вложение",it.attachmentId,"Нет исходного файла","",it.name)}
        compareKind("Расписание (импорт отключённым)",ArchiveKind.Schedules,{it.name},true)
        return changes
    }
}
