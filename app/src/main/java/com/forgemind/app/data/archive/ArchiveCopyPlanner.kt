package com.forgemind.app.data.archive

import com.forgemind.app.agent.tasks.TaskPlanCodec
import com.forgemind.app.agent.tasks.TaskRunStatus
import com.forgemind.app.agent.team.AgentTeamPolicy
import com.forgemind.app.agent.team.GroupConversationPolicy
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.knowledge.KnowledgeArchiveDocument
import com.forgemind.app.data.model.ConversationBranching
import kotlinx.serialization.json.*
import java.security.MessageDigest
import java.util.UUID

enum class ArchiveImportMode { RESTORE, COPY }
data class ArchiveCopyPlan(val bundle: ChatArchiveBundle, val warnings: List<String>)
class ArchiveRecordCopyPlan(val records:ArchiveRecords,private val warningSource:()->List<String>) {
    val warnings get()=warningSource()
}

/** Pure deterministic plan: preview and apply use the same namespace and verified ZIP bytes. */
object ArchiveCopyPlanner {
    /** A copy never overwrites current entities, even if a caller reuses an old namespace. */
    fun conflicts(current:ChatArchiveBundle,incoming:ChatArchiveBundle):List<String> =
        conflicts(BundleArchiveRecords(current),BundleArchiveRecords(incoming))
    fun conflicts(current: ArchiveRecords, incoming: ArchiveRecords): List<String> {
        val result = mutableListOf<String>()
        fun check(kind: String, old: Sequence<String>, next: Sequence<String>) {
            val existing = old.toSet()
            if (next.any { it in existing }) result += "ID копии уже занят: $kind. Откройте новый предварительный просмотр."
        }
        check("чаты", current.sessions.map { it.id }, incoming.sessions.map { it.id })
        check("расходы", current.usageAttempts.map { it.id }, incoming.usageAttempts.map { it.id })
        check("сообщения", current.messages.map { it.id }, incoming.messages.map { it.id })
        check("папки", current.folders.map { it.id }, incoming.folders.map { it.id })
        check("ассистенты", current.assistants.map { it.id }, incoming.assistants.map { it.id })
        check("память чатов", current.memoryNotes.map { it.id }, incoming.memoryNotes.filter { it.scopeType != "GLOBAL" }.map { it.id })
        if (incoming.memoryNotes.any { note -> note.scopeType == "GLOBAL" && current.get(ArchiveKind.Notes,note.id)?.let {
                it.scopeType != note.scopeType || it.scopeKey != note.scopeKey
            } == true }) result += "ID глобальной заметки занят записью другой области памяти. Импорт остановлен."
        check("предложения памяти", current.memoryProposals.map { it.id }, incoming.memoryProposals.map { it.id })
        check("документы", current.knowledgeDocuments.map { it.document.id }, incoming.knowledgeDocuments.map { it.document.id })
        check("контрольные точки", current.compactionCheckpoints.map { it.id }, incoming.compactionCheckpoints.map { it.id })
        check("снимки файлов", current.snapshots.map { it.id }, incoming.snapshots.map { it.id })
        check("расписания", current.schedules.map { it.id }, incoming.schedules.map { it.id })
        return result
    }

    fun plan(bundle:ChatArchiveBundle,namespace:String):ArchiveCopyPlan {
        val plan=planRecords(BundleArchiveRecords(bundle),namespace)
        val copied=plan.records.collectBundle()
        require(copied.messages.map{it.id}.distinct().size==copied.messages.size){"Copy metadata ID collision"}
        return ArchiveCopyPlan(copied,plan.warnings)
    }
    /** Lazy projection. Consumers must fully stage and check duplicate IDs before canonical writes. */
    fun planRecords(bundle: ArchiveRecords, namespace: String): ArchiveRecordCopyPlan {
        require(runCatching { UUID.fromString(namespace) }.isSuccess) { "Invalid copy namespace" }
        fun key(kind: String, old: String): String {
            val bytes = JsonArray(listOf("forgemind-archive-copy-v1", namespace, kind, old).map(::JsonPrimitive))
                .toString().toByteArray(Charsets.UTF_8)
            return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.take(32)
        }
        val sessions = bundle.sessions.associate { it.id to key("session", it.id) }
        val documents = bundle.knowledgeDocuments.associate { it.document.id to key("document", it.document.id) }
        val profiles = bundle.assistants.associate { it.id to key("assistant", it.id) }
        val folders = bundle.folders.associate { it.id to key("folder", it.id) }.toMutableMap()
        val messages = bundle.messages.associate { it.id to key("message", it.id) }.toMutableMap()
        val runs = mutableMapOf<String, String>()
        val groupRows=mutableSetOf<String>()
        val originRows=mutableSetOf<String>()
        val records=mutableSetOf<String>()
        bundle.messages.forEach { row ->
            if(row.role=="SYSTEM" && row.toolName==GroupConversationPolicy.TOOL && row.id==GroupConversationPolicy.rowId(row.sessionId)) {
                groupRows+=row.id;messages[row.id]=GroupConversationPolicy.rowId(sessions.getValue(row.sessionId))
                runCatching{GroupConversationPolicy.decode(row)}.getOrNull()?.let {group->
                    val id=AgentTeamPolicy.folderId(group.groupId)
                    if(id in folders)folders[id]=AgentTeamPolicy.folderId(key("group",group.groupId))
                }
            }
            if(row.role=="SYSTEM" && row.toolName==com.forgemind.app.data.history.ChatLineagePolicy.ORIGIN_TOOL &&
                row.id==com.forgemind.app.data.history.ChatLineagePolicy.originRowId(row.sessionId)) {
                originRows+=row.id
                messages[row.id]=com.forgemind.app.data.history.ChatLineagePolicy.originRowId(sessions.getValue(row.sessionId))
            }
            ArchiveSelection.record(row)?.let {record->
                records+=row.id
                val child=sessions.getValue(record.childSessionId)
                messages[AgentTeamPolicy.metadataId(record.childSessionId)]=AgentTeamPolicy.metadataId(child)
                val oldFolder=AgentTeamPolicy.folderId(record.groupId)
                if(oldFolder in folders)folders[oldFolder]=AgentTeamPolicy.folderId(key("group",record.groupId))
            }
        }
        bundle.sessions.forEach { chat ->
            val run = TaskPlanCodec.decode(chat.agentTaskJson).runId
            if (run == AgentTeamPolicy.runId(chat.id)) runs[run] = AgentTeamPolicy.runId(sessions.getValue(chat.id))
        }
        fun session(id: String) = sessions[id] ?: key("session", id)
        fun message(id: String) = if (id.isBlank() || id == ConversationBranching.ROOT_KEY) id else messages[id] ?: key("message", id)
        fun folder(id: String) = folders[id] ?: key("folder", id)
        fun profile(id: String) = profiles[id] ?: key("assistant", id)
        fun document(id: String) = documents[id] ?: key("document", id)
        fun run(id: String) = if (id.isBlank()) id else runs[id] ?: key("run", id)
        val notes = bundle.memoryNotes.associate { it.id to if (it.scopeType == "GLOBAL") it.id else key("memory", it.id) }
        fun scope(type: String, id: String) = when (type) {
            "CHAT" -> session(id)
            "FOLDER", "LEGACY_FOLDER" -> folder(id)
            "ASSISTANT", "LEGACY_ASSISTANT" -> profile(id)
            else -> id // Global user profile and provider/model keys are not chat identities.
        }
        val warnings = linkedSetOf<String>()
        fun objectJson(raw: String, transform: (JsonObject) -> JsonObject): String =
            transform(Json.parseToJsonElement(raw).jsonObject).toString()
        fun rewriteObject(obj: JsonObject, fields: Map<String, (String) -> String>): JsonObject = JsonObject(
            obj.mapValues { (name, value) ->
                if (name in fields && value is JsonPrimitive && value.isString)
                    JsonPrimitive(fields.getValue(name)(value.content)) else value
            })
        fun teamMetadata(row: ChatMessageEntity): String {
            if (row.id !in records) {
                warnings += "Неизвестные или повреждённые метаданные команды сохранены как исходные данные без новых связей."
                return row.content
            }
            return objectJson(row.content) { original ->
                val mapped = rewriteObject(original, mapOf(
                    "groupId" to { id: String -> key("group", id) }, "parentSessionId" to ::session,
                    "parentMessageId" to ::message, "parentRunId" to ::run, "childSessionId" to ::session,
                    "answerMessageId" to ::message, "profileId" to ::profile, "workerRunId" to ::run)).toMutableMap()
                if ((original["status"] as? JsonPrimitive)?.content in setOf("RUNNING", "PAUSED")) {
                    mapped["status"] = JsonPrimitive("INCOMPLETE")
                    warnings += "Незавершённые запуски импортированы как прерванные; команды автоматически не повторяются."
                }
                JsonObject(mapped)
            }
        }
        fun handoff(row: ChatMessageEntity): String = runCatching {
            objectJson(row.content) { original ->
                require((original["version"]?.jsonPrimitive?.intOrNull ?: 1) == 1)
                val mapped = rewriteObject(original, mapOf("sessionId" to ::session, "historyThroughId" to ::message)).toMutableMap()
                (original["references"] as? JsonArray)?.let { refs ->
                    mapped["references"] = JsonArray(refs.map { rewriteObject(it.jsonObject, mapOf("messageId" to ::message)) })
                }
                JsonObject(mapped)
            }
        }.getOrElse {
            warnings += "Неизвестные метаданные передачи модели сохранены без изменения."
            row.content
        }
        fun teamResult(row: ChatMessageEntity): String = runCatching {
            objectJson(row.content) { original ->
                val mapped = rewriteObject(original, mapOf("group_id" to { id: String -> key("group", id) }, "parent_session_id" to ::session)).toMutableMap()
                (original["results"] as? JsonArray)?.let { results ->
                    mapped["results"] = JsonArray(results.map { rewriteObject(it.jsonObject, mapOf("child_session_id" to ::session)) })
                }
                JsonObject(mapped)
            }
        }.getOrElse { row.content }
        fun cards(raw: String): String = JsonArray(Json.parseToJsonElement(raw).jsonArray.map { element ->
            val original = element.jsonObject
            val mapped = rewriteObject(original, mapOf("snapshotId" to { id: String -> key("snapshot", id) })).toMutableMap()
            if ((original["status"] as? JsonPrimitive)?.content in setOf("RUNNING", "NEEDS_APPROVAL")) {
                mapped["status"] = JsonPrimitive("ERROR")
                mapped["summary"] = JsonPrimitive("Прервано до экспорта; фактический исход действия неизвестен. " +
                    (original["summary"] as? JsonPrimitive)?.content.orEmpty())
            }
            JsonObject(mapped)
        }).toString()
        fun groupMetadata(row: ChatMessageEntity): String = runCatching {
            val group = GroupConversationPolicy.decode(row)
            GroupConversationPolicy.json.encodeToString(com.forgemind.app.agent.team.GroupConversationState.serializer(),
                group.copy(sessionId = session(group.sessionId), groupId = key("group", group.groupId),
                    participants = group.participants.map { member -> member.copy(childSessionId = session(member.childSessionId),
                        profileId = member.profileId?.let(::profile), seenThroughMessageId = member.seenThroughMessageId?.let(::message)) }))
        }.getOrElse {
            warnings += "Неизвестные метаданные группы сохранены дословно; автоматический переход в обычный чат отключён."
            row.content
        }

        fun originMetadata(row: ChatMessageEntity): String = runCatching {
            val meta = com.forgemind.app.data.history.ChatLineagePolicy.decodeOrigin(row) ?: return row.content
            com.forgemind.app.data.history.ChatLineagePolicy.encodeOrigin(
                meta.copy(
                    parentSessionId = session(meta.parentSessionId),
                    sourceMessageId = meta.sourceMessageId?.let(::message),
                    mergedIntoSessionId = meta.mergedIntoSessionId?.let(::session)
                )
            )
        }.getOrElse { row.content }

        // Never replace ID-looking substrings in user/model prose, thinking, commands or file contents.
        val oldAliases = bundle.messages.mapNotNull { row -> ArchiveCopyLinks.decode(row) }.associateBy { it.sessionId }
        val aliases = mutableMapOf<String, MutableMap<String, Map<String, String>>>()
        val citations = Regex("\\[KB:([a-f0-9]{32})@[0-9]+#[0-9]+]")
        for (row in bundle.messages) {
            if (row.role !in setOf("USER", "ASSISTANT", "TOOL")) continue
            val ids = citations.findAll(row.content).map { it.groupValues[1] }.toSet() +
                citations.findAll(row.thinking).map { it.groupValues[1] }.toSet()
            if (ids.isNotEmpty()) {
                val prior = oldAliases[row.sessionId]?.byMessage?.get(row.id).orEmpty()
                aliases.getOrPut(session(row.sessionId)) { mutableMapOf() }[message(row.id)] =
                    ids.associateWith { document(prior[it] ?: it) }
            }
        }
        val maxOrders=mutableMapOf<String,Int>()
        bundle.messages.filterNot{ArchiveCopyLinks.decode(it)!=null}.forEach {row->
            val sid=session(row.sessionId);maxOrders[sid]=maxOf(maxOrders[sid]?:Int.MIN_VALUE,row.orderIndex)
        }
        val copiedMessages = bundle.messages.filterNot { ArchiveCopyLinks.decode(it) != null }.map { row ->
            val content = when {
                row.role == "SYSTEM" && row.toolName == AgentTeamPolicy.RECORD_TOOL -> teamMetadata(row)
                row.role == "SYSTEM" && row.toolName == "model_handoff" -> handoff(row)
                row.id in groupRows -> groupMetadata(row)
                row.id in originRows -> originMetadata(row)
                row.role == "TOOL" && row.toolName == "agent_team" -> teamResult(row)
                else -> row.content
            }
            val mappedParent = when {
                row.id in groupRows -> "group-detached:${session(row.sessionId)}"
                row.id in originRows -> com.forgemind.app.data.history.ChatLineagePolicy.originParentKey(session(row.sessionId))
                else -> row.parentMessageId?.let(::message)
            }
            val mappedToolCallId = when {
                row.role == "SYSTEM" && row.toolName == AgentTeamPolicy.RECORD_TOOL -> row.toolCallId?.let(::session)
                row.id in originRows -> row.toolCallId?.let(::session)
                row.role == "ASSISTANT" && row.toolName == GroupConversationPolicy.REPLY -> row.toolCallId?.let(::session)
                com.forgemind.app.data.history.ChatLineagePolicy.isHandoffContextMessage(row) -> row.toolCallId?.let(::session)
                else -> row.toolCallId
            }
            row.copy(id = message(row.id), sessionId = session(row.sessionId),
                parentMessageId = mappedParent, content = content,
                toolCallId = mappedToolCallId,
                assistantId = row.assistantId?.let(::profile), toolCardsJson = cards(row.toolCardsJson), isStreaming = false)
        }
        val aliasRows=mutableListOf<ChatMessageEntity>()
        aliases.forEach { (sid, byMessage) ->
            aliasRows += ArchiveCopyLinks.row(ArchiveCitationLinks(sessionId = sid, byMessage = byMessage),
                maxOrders[sid] ?: 0, bundle.metadata.exportedAt)
        }
        if (aliases.isNotEmpty()) warnings += "Тексты и размышления сохранены дословно. Для старой ссылки [KB:…] используйте source_message_id исходного сообщения; отсутствующий в архиве документ не подменяется местным."
        if (bundle.knowledgeDocuments.any { it.document.scopeType == "GLOBAL" })
            warnings += "Глобальные документы базы знаний будут добавлены как отдельные копии; глобальные заметки пользователя сохраняются при совпадении ID."
        val copied=TransformedArchiveRecords(bundle,bundle.metadata.copy(missingAttachments=bundle.metadata.missingAttachments.map { it.copy(messageId = message(it.messageId)) }),mapOf(
            ArchiveKind.Usage to bundle.usageAttempts.map { it.copy(id=key("usage",it.id),
                sessionId=if(it.sessionId.isBlank()) "" else session(it.sessionId),
                rootSessionId=if(it.rootSessionId.isBlank()) "" else session(it.rootSessionId),
                messageId=message(it.messageId),turnId=run(it.turnId),countInGlobal=false,
                outcome=if(it.outcome=="RUNNING") "INTERRUPTED" else it.outcome) },
            ArchiveKind.Folders to bundle.folders.map { it.copy(id = folder(it.id), parentId = it.parentId?.let(::folder)) },
            ArchiveKind.Assistants to bundle.assistants.map { it.copy(id = profile(it.id)) },
            ArchiveKind.Sessions to bundle.sessions.map { chat ->
                val plan = TaskPlanCodec.decode(chat.agentTaskJson)
                val interrupted = plan.status in setOf(TaskRunStatus.RUNNING, TaskRunStatus.PAUSED)
                if (interrupted) warnings += "Незавершённые запуски импортированы как прерванные; команды автоматически не повторяются."
                val selections = if (chat.branchSelectionsJson.isBlank()) chat.branchSelectionsJson else objectJson(chat.branchSelectionsJson) { obj -> JsonObject(obj.map { (parent, child) ->
                    message(parent) to JsonPrimitive(message(child.jsonPrimitive.content))
                }.toMap()) }
                chat.copy(id = session(chat.id), title = chat.title + " (копия)", folderId = chat.folderId?.let(::folder),
                    assistantId = chat.assistantId?.let(::profile), branchSelectionsJson = selections,
                    compactedSummary = com.forgemind.app.agent.ChatContextArchivePolicy.remap(chat.compactedSummary,{key("checkpoint",it)},::message),
                    agentTaskJson = TaskPlanCodec.encode(plan.copy(runId = run(plan.runId), processId = "",
                        checkpointMessageId = plan.checkpointMessageId?.let(::message), recoveryGuard = false,
                        status = if (interrupted) TaskRunStatus.INTERRUPTED else plan.status)))
            },
            ArchiveKind.Messages to copiedMessages + aliasRows.asSequence(),
            ArchiveKind.Checkpoints to bundle.compactionCheckpoints.map { it.copy(id = key("checkpoint", it.id), sessionId = session(it.sessionId),
                previousSummary=com.forgemind.app.agent.ChatContextArchivePolicy.remap(it.previousSummary,{id->key("checkpoint",id)},::message),
                appliedSummary=com.forgemind.app.agent.ChatContextArchivePolicy.remap(it.appliedSummary,{id->key("checkpoint",id)},::message)) },
            ArchiveKind.Snapshots to bundle.snapshots.map { it.copy(id = key("snapshot", it.id), sessionId = session(it.sessionId), messageId = message(it.messageId)) },
            ArchiveKind.Schedules to bundle.schedules.map { it.copy(id = key("schedule", it.id), sessionId = session(it.sessionId), enabled = false,
                nextRunAt = 0, lastStatus = "Импортировано: отключено", lastError = "") },
            ArchiveKind.Notes to bundle.memoryNotes.map { it.copy(id = notes.getValue(it.id), scopeKey = scope(it.scopeType, it.scopeKey),
                chatId = it.chatId?.let(::session), folderId = it.folderId?.let(::folder)) },
            ArchiveKind.Proposals to bundle.memoryProposals.map { it.copy(id = key("proposal", it.id), sourceSessionId = session(it.sourceSessionId),
                scopeKey = scope(it.scopeType, it.scopeKey), targetNoteId = it.targetNoteId?.let { id -> notes[id] ?: key("memory", id) }) },
            ArchiveKind.Knowledge to bundle.knowledgeDocuments.map { source ->
                val doc = source.document
                val id = document(doc.id)
                KnowledgeArchiveDocument(doc.copy(id = id, scopeKey = scope(doc.scopeType, doc.scopeKey),
                    chatId = doc.chatId?.let(::session), folderId = doc.folderId?.let(::folder), assistantId = doc.assistantId?.let(::profile)),
                    source.chunks.map { it.copy(rowid = 0, documentId = id) })
            }))
        return ArchiveRecordCopyPlan(copied){warnings.toList()}
    }
}
