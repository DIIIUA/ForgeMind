package com.forgemind.app

import com.forgemind.app.agent.ModelFallbackSequence
import com.forgemind.app.agent.tasks.*
import com.forgemind.app.agent.team.*
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.knowledge.KnowledgePolicy
import com.forgemind.app.data.memory.MemoryPolicy
import com.forgemind.app.data.model.ConversationBranching
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipOutputStream

class LinkedArchiveTests {
    private val namespace = "123e4567-e89b-12d3-a456-426614174000"
    private fun copied(bundle: ChatArchiveBundle) = ArchiveCopyPlanner.plan(bundle, namespace).bundle
    private fun chat(id: String) = ChatSessionEntity(id, id, createdAt = 10, updatedAt = 10)
    private fun row(id: String, sid: String, parent: String? = null, role: String = "ASSISTANT", text: String = id) =
        ChatMessageEntity(id, sid, 1, role, text, parentMessageId = parent, createdAt = 10)
    private fun record(parent: String = "root", child: String = "child", origin: String = "invoke") =
        AgentTeamRecord(groupId = "group", parentSessionId = parent, parentMessageId = origin,
            parentRunId = "root-run", childSessionId = child, answerMessageId = "answer:$child", role = "Reviewer",
            providerId = "provider", modelId = "model", createdAt = 10)
    private fun meta(record: AgentTeamRecord) = ChatMessageEntity(
        AgentTeamPolicy.metadataId(record.childSessionId), record.childSessionId, 0, "SYSTEM",
        AgentTeamPolicy.json.encodeToString(record), toolName = AgentTeamPolicy.RECORD_TOOL,
        toolCallId = record.parentSessionId, parentMessageId = ConversationBranching.ROOT_KEY, createdAt = 10)
    private fun graph(): ChatArchiveBundle {
        val chats = listOf(chat("root"), chat("child"), chat("grandchild"), chat("sibling"), chat("unrelated"))
        val messages = listOf(row("invoke", "root"), row("invoke-child", "child"),
            meta(record()), meta(record("child", "grandchild", "invoke-child")), meta(record(child = "sibling")))
        return ChatArchiveBundle(exportedAt = 20, sessions = chats, messages = messages)
    }
    private fun select(bundle: ChatArchiveBundle, id: String) = ArchiveSelection.descendants(
        setOf(id), bundle.sessions.map { it.id }.toSet(), bundle.messages) { mid ->
        bundle.messages.find { it.id == mid }?.let { it.sessionId to it.role }
    }

    @Test fun `parent export includes descendants but a child excludes ancestors and siblings`() {
        assertEquals(setOf("root", "child", "sibling", "grandchild"), select(graph(), "root"))
        assertEquals(setOf("child", "grandchild"), select(graph(), "child"))
        assertEquals(setOf("unrelated"), select(graph(), "unrelated"))
    }

    @Test fun `forged links with another owner role or mismatched metadata row are ignored`() {
        val source = graph()
        val wrong = source.copy(messages = source.messages.map { if (it.id == "invoke") it.copy(role = "USER") else it })
        assertEquals(setOf("root"), select(wrong, "root"))
        val malformed = source.copy(messages = source.messages.map {
            if (it.toolName == AgentTeamPolicy.RECORD_TOOL) it.copy(toolCallId = "wrong-parent") else it
        })
        assertEquals(setOf("root"), select(malformed, "root"))
    }

    @Test fun `cyclic imported metadata cannot loop export selection`() {
        val source = graph().let { it.copy(messages = it.messages + row("grand-invoke", "grandchild") +
            meta(record("grandchild", "root", "grand-invoke"))) }
        assertEquals(setOf("root", "child", "sibling", "grandchild"), select(source, "root"))
    }

    @Test fun `selected folder set contains ancestors without unrelated names`() {
        val folders = listOf(ChatFolderEntity("a", "A"), ChatFolderEntity("b", "B", parentId = "a"),
            ChatFolderEntity("c", "Private unrelated"))
        assertEquals(listOf("a", "b"), ArchiveSelection.folders(folders, setOf("b")).map { it.id })
    }

    @Test fun `same namespace makes a stable preview plan and another namespace makes distinct IDs`() {
        val source = graph()
        assertEquals(copied(source), copied(source))
        val other = ArchiveCopyPlanner.plan(source, "123e4567-e89b-12d3-a456-426614174001").bundle
        assertTrue(copied(source).sessions.map { it.id }.toSet().intersect(other.sessions.map { it.id }.toSet()).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { ArchiveCopyPlanner.plan(source, "bad") }
    }

    @Test fun `copies never overwrite current identities and reuse of namespace is blocked`() {
        val source = graph()
        val copy = copied(source)
        assertTrue(ArchiveCopyPlanner.conflicts(source, copy).isEmpty())
        assertFalse(ArchiveCopyPlanner.conflicts(copy, copied(source)).isEmpty())
    }

    @Test fun `team record IDs parent and answer pointers stay coherent after copying`() {
        val source = graph().let { it.copy(messages = it.messages + row("answer:child", "child")) }
        val copy = copied(source)
        val newRecord = copy.messages.mapNotNull(ArchiveSelection::record).single { it.role == "Reviewer" &&
            it.childSessionId == copy.sessions.single { chat -> chat.title == "child (копия)" }.id }
        assertTrue(copy.messages.any { it.id == newRecord.parentMessageId && it.sessionId == newRecord.parentSessionId })
        assertTrue(copy.messages.any { it.id == newRecord.answerMessageId && it.sessionId == newRecord.childSessionId })
        assertEquals(select(source, "root").size, select(copy, newRecord.parentSessionId).size)
    }

    @Test fun `running worker imports as incomplete and cannot regain its old live run`() {
        val plan = TaskPlanState(runId = AgentTeamPolicy.runId("child"), processId = "old-process", status = TaskRunStatus.RUNNING)
        val source = ChatArchiveBundle(sessions = listOf(chat("root"), chat("child").copy(agentTaskJson = TaskPlanCodec.encode(plan))),
            messages = listOf(row("invoke", "root"), meta(record()), row("answer:child", "child").copy(isStreaming = true)))
        val copy = copied(source)
        val child = copy.sessions.single { it.title == "child (копия)" }
        val restored = TaskPlanCodec.decode(child.agentTaskJson)
        assertEquals(TaskRunStatus.INTERRUPTED, restored.status)
        assertEquals(AgentTeamPolicy.runId(child.id), restored.runId)
        assertEquals("", restored.processId)
        assertFalse(copy.messages.any { it.isStreaming })
        assertEquals("INCOMPLETE", copy.messages.mapNotNull(ArchiveSelection::record).single().status)
    }

    @Test fun `branch choices and compaction stay on the same original messages`() {
        val source = ChatArchiveBundle(sessions = listOf(chat("s").copy(
            branchSelectionsJson = """{"__root__":"u","u":"a2"}""", compactedSummary = "Exact summary", compactedUpToOrder = 2)),
            messages = listOf(row("u", "s", ConversationBranching.ROOT_KEY, "USER"), row("a1", "s", "u"), row("a2", "s", "u")))
        val copy = copied(source)
        val active = ConversationBranching.resolve(copy.messages, copy.sessions.single().branchSelectionsJson).activeMessages
        assertEquals(listOf("u", "a2"), active.map { it.content })
        assertEquals("Exact summary", copy.sessions.single().compactedSummary)
        assertEquals(2, copy.sessions.single().compactedUpToOrder)
    }

    @Test fun `native tool call IDs arguments prose thinking and unknown fields remain literal`() {
        val original = row("a", "s", text = "Use s or a literally").copy(thinking = "s a\r\n🚀  ",
            toolCallsJson = """[{"id":"call:a","function":{"name":"read","arguments":"{\"id\":\"s\"}"}}]""",
            toolCallId = "call:a", toolCardsJson = """[{"callId":"call:a","toolName":"read","status":"SUCCESS","argumentsJson":"s","future":{"id":"s"}}]""")
        val result = copied(ChatArchiveBundle(sessions = listOf(chat("s")), messages = listOf(original))).messages.single()
        assertEquals(original.content, result.content)
        assertEquals(original.thinking, result.thinking)
        assertEquals(original.toolCallsJson, result.toolCallsJson)
        assertEquals(original.toolCallId, result.toolCallId)
        assertEquals(Json.parseToJsonElement(original.toolCardsJson), Json.parseToJsonElement(result.toolCardsJson))
    }

    @Test fun `snapshot IDs change in both entity and card but file bytes and paths do not`() {
        val snapshot = FileSnapshotEntity("snap", "s", "a", "termux_ssh", "/server/file", true, "old s", "new s", "diff")
        val message = row("a", "s").copy(toolCardsJson = """[{"snapshotId":"snap","status":"SUCCESS","callId":"call","toolName":"write"}]""")
        val copy = copied(ChatArchiveBundle(sessions = listOf(chat("s")), messages = listOf(message), snapshots = listOf(snapshot)))
        val saved = copy.snapshots.single()
        assertEquals(saved.id, Json.parseToJsonElement(copy.messages.single().toolCardsJson).jsonArray.single().jsonObject["snapshotId"]?.jsonPrimitive?.content)
        assertEquals(copy.messages.single().id, saved.messageId)
        assertEquals(snapshot.filePath, saved.filePath)
        assertEquals(snapshot.previousContent, saved.previousContent)
        assertEquals(snapshot.newContent, saved.newContent)
    }

    @Test fun `chat memory follows its copy while global profile IDs stay shared and proposals stay pending`() {
        val local = MemoryNoteEntity("note", "CHAT", "s", "s", null, "Title", "private exact", "private exact")
        val global = local.copy(id = "global", scopeType = "GLOBAL", scopeKey = MemoryPolicy.USER_PROFILE_KEY, chatId = null)
        val proposal = MemoryProposalEntity("proposal", "s", "update", "CHAT", "s", "note", 1, title = "Next", content = "Pending")
        val copy = copied(ChatArchiveBundle(sessions = listOf(chat("s")), memoryNotes = listOf(local, global), memoryProposals = listOf(proposal)))
        val note = copy.memoryNotes.single { it.scopeType == "CHAT" }
        assertEquals(copy.sessions.single().id, note.chatId)
        assertEquals(note.chatId, note.scopeKey)
        assertEquals("global", copy.memoryNotes.single { it.scopeType == "GLOBAL" }.id)
        assertEquals(note.id, copy.memoryProposals.single().targetNoteId)
        assertEquals("Pending", copy.memoryProposals.single().content)
        assertEquals("private exact", note.content)
    }

    @Test fun `schedules cannot run as a side effect of copy`() {
        val schedule = ScheduledPrompt("task", "s", "Task", "exact command s", dateTime = "2099-01-01T10:00:00Z", nextRunAt = 100)
        val copy = copied(ChatArchiveBundle(sessions = listOf(chat("s")), schedules = listOf(schedule)))
        assertFalse(copy.schedules.single().enabled)
        assertEquals(0L, copy.schedules.single().nextRunAt)
        assertEquals("exact command s", copy.schedules.single().prompt)
        assertNotEquals(schedule.id, copy.schedules.single().id)
    }

    @Test fun `copied knowledge uses source-message aliases without altering the old answer`() {
        val document = KnowledgeFixtures.snapshot()
        val citation = KnowledgePolicy.citation(document.document, document.chunks.first())
        val original = row("a", "chat", text = "Exact $citation")
        val source = ChatArchiveBundle(sessions = listOf(chat("chat")), messages = listOf(original), knowledgeDocuments = listOf(document))
        val copy = copied(source)
        val answer = copy.messages.single { it.role == "ASSISTANT" }
        val links = copy.messages.single { it.toolName == ArchiveCopyLinks.TOOL }
        assertEquals(original.content, answer.content)
        assertEquals(copy.knowledgeDocuments.single().document.id,
            ArchiveCopyLinks.resolve(links, answer, answer.sessionId, document.document.id))
        assertEquals(listOf(answer.id), ConversationBranching.resolve(copy.messages).activeMessages.map { it.id })
        assertTrue(ArchiveCopyLinks.TOOL in ModelFallbackSequence.NON_PROMPT_EVENT_TOOL_NAMES)
        val newAnswer = row("new", answer.sessionId, text = citation)
        assertEquals(document.document.id, ArchiveCopyLinks.resolve(links, newAnswer, answer.sessionId, document.document.id))
    }

    @Test fun `copying an imported copy composes citation aliases and keeps exact text`() {
        val doc = KnowledgeFixtures.snapshot()
        val citation = KnowledgePolicy.citation(doc.document, doc.chunks.first())
        val source = ChatArchiveBundle(sessions = listOf(chat("chat")), messages = listOf(row("a", "chat", text = citation)),
            knowledgeDocuments = listOf(doc))
        val twice = ArchiveCopyPlanner.plan(copied(source), "123e4567-e89b-12d3-a456-426614174001").bundle
        val answer = twice.messages.single { it.role == "ASSISTANT" }
        val links = twice.messages.single { it.toolName == ArchiveCopyLinks.TOOL }
        assertEquals(citation, answer.content)
        assertEquals(twice.knowledgeDocuments.single().document.id, ArchiveCopyLinks.resolve(links, answer, answer.sessionId, doc.document.id))
    }

    @Test fun `missing knowledge and external team parents never bind to existing IDs`() {
        val oldId = "a".repeat(32)
        val source = ChatArchiveBundle(sessions = listOf(chat("child")),
            messages = listOf(meta(record()), row("a", "child", text = "[KB:$oldId@1#0]")))
        val copy = copied(source)
        val record = copy.messages.mapNotNull(ArchiveSelection::record).single()
        assertNotEquals("root", record.parentSessionId)
        assertFalse(copy.sessions.any { it.id == record.parentSessionId })
        val answer = copy.messages.single { it.id != AgentTeamPolicy.metadataId(record.childSessionId) && it.role == "ASSISTANT" }
        val links = copy.messages.single { it.toolName == ArchiveCopyLinks.TOOL }
        assertNotEquals(oldId, ArchiveCopyLinks.resolve(links, answer, answer.sessionId, oldId))
        assertThrows(IllegalArgumentException::class.java) { ArchiveCopyLinks.resolve(links, answer.copy(sessionId = "other"), answer.sessionId, oldId) }
    }

    @Test fun `handoff remaps owned references while preserving previews and unresolved call IDs`() {
        val packet = """{"version":1,"sessionId":"s","historyThroughId":"a","references":[{"messageId":"a","preview":"a literal"}],"unresolvedToolCalls":["call:a"],"future":{"sessionId":"s"}}"""
        val source = ChatArchiveBundle(sessions = listOf(chat("s")), messages = listOf(row("a", "s"),
            row("handoff", "s", role = "SYSTEM", text = packet).copy(toolName = "model_handoff")))
        val copy = copied(source)
        val mapped = Json.parseToJsonElement(copy.messages.single { it.toolName == "model_handoff" }.content).jsonObject
        val answer = copy.messages.single { it.role == "ASSISTANT" }
        assertEquals(answer.id, mapped["historyThroughId"]?.jsonPrimitive?.content)
        assertEquals(answer.sessionId, mapped["sessionId"]?.jsonPrimitive?.content)
        assertEquals("a literal", mapped["references"]?.jsonArray?.single()?.jsonObject?.get("preview")?.jsonPrimitive?.content)
        assertEquals("call:a", mapped["unresolvedToolCalls"]?.jsonArray?.single()?.jsonPrimitive?.content)
        assertEquals("s", mapped["future"]?.jsonObject?.get("sessionId")?.jsonPrimitive?.content)
    }

    @Test fun `unknown team metadata retains original JSON rather than fabricating current schema`() {
        val row = meta(record()).copy(content = """{"version":99,"future":"opaque original"}""")
        val result = ArchiveCopyPlanner.plan(ChatArchiveBundle(sessions = listOf(chat("child")), messages = listOf(row)), namespace)
        assertEquals(row.content, result.bundle.messages.single().content)
        assertTrue(result.warnings.isNotEmpty())
        assertNull(ArchiveSelection.record(result.bundle.messages.single()))
    }

    @Test fun `long copied answer and reasoning survive verified ZIP roundtrip without truncation`() {
        val original = row("a", "s", text = "Текст🚀\r\n".repeat(30_000) + "END_TEXT").copy(
            thinking = "Мысль🧠\n".repeat(30_000) + "END_THINKING  ")
        val copy = copied(ChatArchiveBundle(sessions = listOf(chat("s")), messages = listOf(original)))
        val bytes = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { zip ->
            ArchiveZipCodec.Writer(zip).apply { manifest(copy); finish() }
        } }.toByteArray()
        val restored = ArchivePreviewReader.inspectDetailed(bytes.inputStream())
        assertTrue(restored.integrityVerified)
        assertEquals(copy, restored.bundle)
        assertEquals(original.content, restored.bundle.messages.single().content)
        assertEquals(original.thinking, restored.bundle.messages.single().thinking)
    }

    @Test fun `legacy blank parents and blank branch maps keep their active conversation`() {
        val source = ChatArchiveBundle(sessions = listOf(chat("s").copy(branchSelectionsJson = "")),
            messages = listOf(row("u", "s", "", "USER"), row("a", "s", "").copy(orderIndex = 2)))
        val copy = copied(source)
        assertEquals(listOf("u", "a"), ConversationBranching.resolve(copy.messages, copy.sessions.single().branchSelectionsJson)
            .activeMessages.map { it.content })
    }

    @Test fun `global note collision cannot bind a proposal to another memory scope`() {
        val local = MemoryNoteEntity("n", "CHAT", "s", "s", null, "Local", "Local", "local")
        val global = local.copy(scopeType = "GLOBAL", scopeKey = MemoryPolicy.USER_PROFILE_KEY, chatId = null)
        assertFalse(ArchiveCopyPlanner.conflicts(ChatArchiveBundle(memoryNotes = listOf(local)),
            ChatArchiveBundle(memoryNotes = listOf(global))).isEmpty())
        assertTrue(ArchiveCopyPlanner.conflicts(ChatArchiveBundle(memoryNotes = listOf(global)),
            ChatArchiveBundle(memoryNotes = listOf(global.copy(content = "Other archive")))).isEmpty())
    }

    @Test fun `missing attachment warning follows copied message while original file metadata stays literal`() {
        val message = row("a", "s").copy(attachmentsJson = """[{"id":"file","localPath":"/original/server.txt","name":"server.txt","mimeType":"text/plain"}]""")
        val source = ChatArchiveBundle(sessions = listOf(chat("s")), messages = listOf(message),
            missingAttachments = listOf(MissingArchiveAttachment("a", "file", "server.txt")))
        val copy = copied(source)
        assertEquals(copy.messages.single().id, copy.missingAttachments.single().messageId)
        assertEquals(message.attachmentsJson, copy.messages.single().attachmentsJson)
        assertEquals("file", copy.missingAttachments.single().attachmentId)
    }
}
