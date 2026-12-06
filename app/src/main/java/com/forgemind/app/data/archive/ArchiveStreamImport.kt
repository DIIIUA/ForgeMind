package com.forgemind.app.data.archive

import com.forgemind.app.data.db.*
import com.forgemind.app.data.memory.*
import kotlinx.coroutines.*
import java.io.File
import java.io.InputStream
import java.io.FileOutputStream
import kotlinx.serialization.json.*

/** Whole input verified first. Native adapter supplies the transaction; no history-sized bundles are built. */
class ArchiveStreamImport(private val target:ArchiveImportTarget,private val staging:File,private val chatFiles:File,
    private val syncDirectory:(File)->Unit = {}) {
    private suspend fun baseline(cancelled:()->Unit):String {
        val digest=ArchiveStateDigest(cancelled);target.captureState(digest);return digest.finish()
    }
    private suspend fun copyConflicts(incoming:ArchiveRecords):List<String> {
        val conflicts=mutableListOf<String>()
        suspend fun <T:Any> check(label:String,kind:ArchiveKind<T>) {
            for(row in incoming.rows(kind))if(target.get(kind,kind.id(row))!=null) {
                conflicts+="ID копии уже занят: $label. Откройте новый предварительный просмотр.";break
            }
        }
        check("чаты",ArchiveKind.Sessions);check("расходы",ArchiveKind.Usage);check("сообщения",ArchiveKind.Messages)
        check("папки",ArchiveKind.Folders);check("ассистенты",ArchiveKind.Assistants)
        var noteCollision=false;var scopeCollision=false
        for(note in incoming.memoryNotes)target.get(ArchiveKind.Notes,note.id)?.let {old->
            if(note.scopeType!="GLOBAL")noteCollision=true
            else if(old.scopeType!=note.scopeType || old.scopeKey!=note.scopeKey)scopeCollision=true
        }
        if(noteCollision)conflicts+="ID копии уже занят: память чатов. Откройте новый предварительный просмотр."
        if(scopeCollision)conflicts+="ID глобальной заметки занят записью другой области памяти. Импорт остановлен."
        check("предложения памяти",ArchiveKind.Proposals);check("документы",ArchiveKind.Knowledge)
        check("контрольные точки",ArchiveKind.Checkpoints);check("снимки файлов",ArchiveKind.Snapshots);check("расписания",ArchiveKind.Schedules)
        return conflicts
    }
    suspend fun preview(file:File,mode:ArchiveImportMode,namespace:String):ArchivePreview {
        val coroutine=currentCoroutineContext();val cancelled={coroutine.ensureActive()}
        ArchiveStreamInput.open(file,staging,mode,namespace,cancelled=cancelled).use {input->
            val records=input.records
            val incomingSessions=records.ids(ArchiveKind.Sessions)
            val preview=target.transaction {
                val digest=ArchiveStateDigest(cancelled);val currentSessions=mutableSetOf<String>()
                target.captureState(object:ArchiveRecordSink() {
                    override fun <T:Any> accept(kind:ArchiveKind<T>,value:T){digest.accept(kind,value);if(kind==ArchiveKind.Sessions)currentSessions+=kind.id(value)}
                })
                val conflicts=if(mode==ArchiveImportMode.COPY)copyConflicts(records) else {
                    var collision=false
                    for(message in records.messages)if(target.get(ArchiveKind.Messages,message.id)?.sessionId?.let{it!=message.sessionId}==true)collision=true
                    if(collision)listOf("ID сообщения уже занят другим чатом. Выберите импорт копии с новыми ID.") else emptyList()
                }
                ArchivePreview(file,input.digest,digest.finish(),ArchiveComparison.compareRows(target,records),
                    records.count(ArchiveKind.Sessions),records.count(ArchiveKind.Messages),input.inspection.attachments,
                    currentSessions.count{it !in incomingSessions},input.inspection.integrityVerified,
                    input.inspection.verifiedEntries,mode,namespace,input.warnings,conflicts)
            }
            check(ArchiveStreamInput.digest(file,cancelled)==input.digest){"Архив изменился во время просмотра"}
            return preview
        }
    }
    suspend fun apply(source:InputStream,expectedBaseline:String?=null,mode:ArchiveImportMode=ArchiveImportMode.RESTORE,
        namespace:String=java.util.UUID.randomUUID().toString(),expectedDigest:String?=null):ArchiveImportStats {
        val coroutine=currentCoroutineContext();val cancelled={coroutine.ensureActive()}
        check(staging.isDirectory || staging.mkdirs())
        val zip=File.createTempFile("incoming-",".zip",staging)
        val activity=ArchiveImportActivity.begin(zip)
        var preserveInput=false
        try {
            FileOutputStream(zip).use{out->val buffer=ByteArray(65_536);var bytes=0L
                while(true){cancelled();val n=source.read(buffer);if(n<0)break;bytes+=n;require(bytes<=ArchivePreviewReader.MAX_COMPRESSED){"Архив больше 256 МБ"};out.write(buffer,0,n)};out.fd.sync()}
            syncDirectory(staging)
            ArchiveStreamInput.open(zip,staging,mode,namespace,expectedDigest,cancelled).use {input->
                val records=input.records;val warnings=input.warnings.toMutableList();val installed=mutableSetOf<String>()
                val schedules=records.schedules.toList() // Validated maximum: 100. Safe to finish disabled schedule writes after commit.
                if(!input.inspection.integrityVerified)warnings+="Старый архив: нет контрольного индекса; снимки файлов могли не входить в эту версию формата."
                warnings+=records.metadata.missingAttachments.map{"В исходной копии отсутствовало вложение: ${it.name}"}
                warnings+=records.metadata.missingKnowledgeSources.map{"В копии отсутствует оригинал документа $it; извлечённый текст сохранён"}
                ArchiveImportedFiles(chatFiles,syncDirectory,cancelled).use {files->
                    files.extract(input)
                    try {
                        for((hash,file) in files.originals){cancelled();if(target.installOriginal(hash,file))installed+=hash}
                        // Parent cancellation is checked during records; commit and the retained-files flag are inseparable.
                        return withContext(NonCancellable) {
                            cancelled()
                            var bodyCompleted=false
                            val stats=try {target.transaction {
                                if(expectedBaseline!=null)check(baseline(cancelled)==expectedBaseline){"Данные изменились. Повторно откройте предварительный просмотр."}
                                if(mode==ArchiveImportMode.COPY){val conflicts=copyConflicts(records);check(conflicts.isEmpty()){conflicts.joinToString("\n")}}
                                check(ArchiveStreamInput.digest(zip,cancelled)==input.digest){"Архив изменился перед импортом"}
                                val verified=applyRecords(records,files,warnings,cancelled)
                                check(ArchiveStreamInput.digest(zip,cancelled)==input.digest){"Архив изменился во время импорта"}
                                cancelled()
                                ArchiveImportStats(records.count(ArchiveKind.Folders),records.count(ArchiveKind.Sessions),
                                    records.count(ArchiveKind.Messages),files.count,integrityVerified=input.inspection.integrityVerified,verifiedEntities=verified)
                                    .also{bodyCompleted=true}
                            }} catch(error:Throwable) {
                                // A failed commit/rollback can have an uncertain native outcome. Never unlink possibly referenced files.
                                val retain=bodyCompleted || runCatching {
                                    var referenced=false
                                    suspend fun <T:Any> probe(kind:ArchiveKind<T>) {
                                        if(kind==ArchiveKind.Schedules)return
                                        for(id in records.ids(kind)) {
                                            val actual=target.get(kind,id)
                                            if(actual is ChatMessageEntity && files.referencedBy(actual))referenced=true
                                        }
                                    }
                                    ArchiveKind.ALL.forEach{probe(it)};referenced
                                }.getOrDefault(true)
                                if(retain) {
                                    preserveInput=true;files.commit()
                                    runCatching {
                                        val receipt=buildJsonObject{put("version",1);put("kind","uncertain-import");put("source_file",zip.name)
                                            put("sha256",input.digest);put("mode",mode.name);put("copy_namespace",namespace);put("body_completed",bodyCompleted)}
                                        FileOutputStream(File(staging,zip.name+".uncertain.json")).use{it.write(receipt.toString().toByteArray());it.fd.sync()}
                                        syncDirectory(staging)
                                    }.onFailure{error.addSuppressed(it)}
                                }
                                throw error
                            }
                            files.commit()
                            for(task in schedules)runCatching{target.importDisabledSchedule(task)}
                                .onFailure{warnings+="Расписание «${task.name}» не импортировано: ${it.message}"}
                            stats.copy(warnings=warnings.toList())
                        }
                    } finally {
                        withContext(NonCancellable){for(hash in installed)runCatching{target.removeUnreferencedOriginal(hash)}}
                    }
                }
            }
        } finally {try{if(!preserveInput)zip.delete()}finally{activity.close()}}
    }
    private suspend fun applyRecords(records:ArchiveRecords,files:ArchiveImportedFiles,warnings:MutableList<String>,cancelled:()->Unit):Int {
        var verified=0
        val assistants=records.ids(ArchiveKind.Assistants);val sessions=records.ids(ArchiveKind.Sessions);val folders=records.ids(ArchiveKind.Folders)
        suspend fun <T:Any> exact(kind:ArchiveKind<T>,row:T,previous:T?=null,keep:Boolean=false) {
            cancelled();if(!keep || previous==null)target.put(kind,row)
            ArchiveRestoreVerification.requireExact(kind.name,kind.id(row),if(keep)previous?:row else row,target.get(kind,kind.id(row)));verified++
        }
        for(profile in records.assistants) {
            AssistantPolicy.validate(profile);val old=target.get(ArchiveKind.Assistants,profile.id)
            exact(ArchiveKind.Assistants,profile,old,true)
            if(old!=null && old!=profile)warnings+="Сохранён существующий ассистент: ${profile.name}"
        }
        val parents=records.folders.associate{it.id to it.parentId}
        fun depth(id:String):Int {var at:String?=id;val seen=mutableSetOf<String>();while(at!=null && seen.add(at))at=parents[at];return seen.size}
        val orderedFolders=folders.sortedWith(compareBy<String>{depth(it)}.thenBy{it}).map{requireNotNull(records.get(ArchiveKind.Folders,it))}
        if(orderedFolders.isNotEmpty()) {
            cancelled()
            target.putFolders(orderedFolders)
            for(folder in orderedFolders) {
                ArchiveRestoreVerification.requireExact(ArchiveKind.Folders.name,folder.id,folder,target.get(ArchiveKind.Folders,folder.id))
                verified++
            }
        }
        for(session in records.sessions){require(session.assistantId==null || session.assistantId in assistants);exact(ArchiveKind.Sessions,session)}
        for(note in records.memoryNotes) {
            MemoryPolicy.validateStored(note)
            require(note.scopeType!="ASSISTANT" || note.scopeKey in assistants)
            require(note.chatId==null || note.chatId in sessions);require(note.folderId==null || note.folderId in folders)
            val old=target.get(ArchiveKind.Notes,note.id)
            require(old==null || old.scopeType==note.scopeType && old.scopeKey==note.scopeKey && old.chatId==note.chatId && old.folderId==note.folderId){"ID памяти занят другой областью. Выберите импорт копии."}
            val normalized=note.copy(searchText=MemoryPolicy.normalize(note.title+"\n"+note.content))
            exact(ArchiveKind.Notes,normalized,old,true)
            if(old!=null && old!=normalized)warnings+="Сохранена существующая запись памяти: ${note.title}"
        }
        for(proposal in records.memoryProposals) {
            require(proposal.sourceSessionId in sessions && proposal.action in setOf("create","update","delete"))
            val scope=if(proposal.scopeType in setOf("LEGACY_FOLDER","LEGACY_ASSISTANT"))null else MemoryScope.valueOf(proposal.scopeType)
            val proposed=MemoryNoteEntity(proposal.id,proposal.scopeType,proposal.scopeKey,if(scope==MemoryScope.CHAT)proposal.scopeKey else null,
                if(scope==MemoryScope.FOLDER)proposal.scopeKey else null,proposal.title,proposal.content,"")
            MemoryPolicy.validateStored(proposed)
            require(proposed.scopeType!="ASSISTANT" || proposed.scopeKey in assistants)
            require(proposed.chatId==null || proposed.chatId in sessions);require(proposed.folderId==null || proposed.folderId in folders)
            val targetNote=proposal.targetNoteId?.let{records.get(ArchiveKind.Notes,it)}
            require(if(proposal.action=="create")proposal.targetNoteId==null && proposal.expectedRevision==null
                else targetNote!=null && targetNote.scopeType==proposal.scopeType && targetNote.scopeKey==proposal.scopeKey && proposal.expectedRevision!=null)
            require(proposed.chatId==null || proposed.chatId==proposal.sourceSessionId)
            val old=target.get(ArchiveKind.Proposals,proposal.id)
            require(old==null || old.sourceSessionId==proposal.sourceSessionId && old.scopeType==proposal.scopeType && old.scopeKey==proposal.scopeKey){"ID предложения памяти занят другой областью"}
            exact(ArchiveKind.Proposals,proposal,old,true)
            if(old!=null && old!=proposal)warnings+="Сохранено существующее предложение памяти: ${proposal.title}"
        }
        for(document in records.knowledgeDocuments) {
            val old=target.get(ArchiveKind.Knowledge,document.document.id)
            require(old==null || old.document.scopeType==document.document.scopeType && old.document.scopeKey==document.document.scopeKey){"Knowledge ID belongs to another scope"}
            if(old==null)exact(ArchiveKind.Knowledge,document) else warnings+="Сохранён существующий документ базы знаний: ${document.document.title}"
        }
        for(checkpoint in records.compactionCheckpoints) {
            val old=target.get(ArchiveKind.Checkpoints,checkpoint.id)
            require(old==null || old.sessionId==checkpoint.sessionId){"ID контрольной точки занят другим чатом"}
            exact(ArchiveKind.Checkpoints,checkpoint,old,true)
            if(old!=null && old!=checkpoint)warnings+="Сохранена существующая контрольная точка: ${checkpoint.id}"
        }
        for(original in records.messages) {
            val row=files.remap(original,records.metadata);val old=target.get(ArchiveKind.Messages,row.id)
            require(old==null || old.sessionId==row.sessionId){"ID сообщения уже занят другим чатом"};exact(ArchiveKind.Messages,row)
        }
        for(row in records.usageAttempts) {
            val old=target.get(ArchiveKind.Usage,row.id)
            require(old==null || old.chargeId==row.chargeId && old.sessionId==row.sessionId && old.rootSessionId==row.rootSessionId && old.messageId==row.messageId){"Usage ID belongs to another request"}
            val expected=old?:if(row.outcome=="RUNNING")row.copy(outcome="INTERRUPTED") else row
            exact(ArchiveKind.Usage,expected,old,true)
            if(old!=null && old!=row)warnings+="Existing usage attempt preserved: ${row.id}"
        }
        for(row in records.snapshots) {
            val old=target.get(ArchiveKind.Snapshots,row.id);require(old==null || old.sessionId==row.sessionId){"ID снимка занят другим чатом"}
            exact(ArchiveKind.Snapshots,row)
        }
        return verified
    }
}
