package com.forgemind.app

import com.forgemind.app.agent.ModelFallbackSequence
import com.forgemind.app.agent.ToolRunOutput
import com.forgemind.app.agent.team.*
import com.forgemind.app.agent.tasks.*
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.model.ConversationBranching
import com.forgemind.app.data.model.*
import com.forgemind.app.llm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class GroupConversationTests {
    private val members = listOf(GroupParticipant("alice", "Reviewer", "provider-a", "model-a"),
        GroupParticipant("bob", "Critic", "provider-b", "model-b", profileId = "profile"))
    private fun state() = GroupConversationState(sessionId = "group-chat", groupId = "group", participants = members)
    private fun row(id: String, text: String, role: String = "USER", parent: String? = null) =
        ChatMessageEntity(id, "group-chat", 1, role, content = text, parentMessageId = parent, createdAt = 10)
    private fun result(member: GroupParticipant, text: String) = AgentTeamResult(member.role, member.childSessionId,
        AgentTeamOutcome.COMPLETED, AgentTeamTranscript(text = text), persisted = true)

    @Test fun `next participant sees the published peer reply in the same round`() = runBlocking {
        val shared = mutableListOf(row("q", "Compare the designs"))
        val received = mutableMapOf<String, List<String>>()
        val trace = mutableListOf<String>()
        GroupRoundRunner.run(members, { trace += "before:${it.childSessionId}" }, { member ->
            trace += "request:${member.childSessionId}"
            received[member.childSessionId] = GroupConversationPolicy.delta(shared, member).rows.map { it.content }
            result(member, "reply:${member.childSessionId}")
        }, { member, reply ->
            trace += "publish:${member.childSessionId}"
            shared += row("reply:${member.childSessionId}", reply!!.transcript.text, "ASSISTANT").copy(
                toolName = GroupConversationPolicy.REPLY, toolCallId = member.childSessionId)
        })
        assertEquals(listOf("Compare the designs"), received["alice"])
        assertEquals(listOf("Compare the designs", "reply:alice"), received["bob"])
        assertEquals(listOf("before:alice", "request:alice", "publish:alice", "before:bob", "request:bob", "publish:bob"), trace)
    }

    @Test fun `later round keeps participant identity and shares only unseen peer data`() {
        val firstQuestion = row("q1", "First")
        val ownReply = row("a1", "Own reply", "ASSISTANT").copy(toolName = GroupConversationPolicy.REPLY, toolCallId = "alice")
        val peerReply = row("b1", "Peer reply", "ASSISTANT").copy(toolName = GroupConversationPolicy.REPLY, toolCallId = "bob")
        val secondQuestion = row("q2", "Second")
        val continuing = members.first().copy(started = true, seenThroughMessageId = "q1")
        val delta = GroupConversationPolicy.delta(listOf(firstQuestion, ownReply, peerReply, secondQuestion), continuing)
        assertEquals(listOf("b1", "q2"), delta.rows.map { it.id })
        assertEquals("q2", delta.throughMessageId)
        assertEquals("alice", continuing.childSessionId)
    }

    @Test fun `peer thinking tools system records and excluded rows never become shared instructions`() {
        val peer = row("peer", "Visible", "ASSISTANT").copy(thinking = "PRIVATE_THINKING", toolCallsJson = "PRIVATE_CALLS")
        val rows = listOf(peer, row("sys", "PRIVATE_SYSTEM", "SYSTEM"), row("tool", "PRIVATE_TOOL", "TOOL"),
            row("excluded", "PRIVATE_EXCLUDED").copy(excludedFromContext = true),
            row("round", "Round marker", "ASSISTANT").copy(toolName = GroupConversationPolicy.ROUND))
        val delta = GroupConversationPolicy.delta(rows, members.first())
        assertEquals(listOf("peer"), delta.rows.map { it.id })
        val references = GroupConversationPolicy.referenceParts(delta.rows.single()).joinToString()
        assertTrue(references.contains("Visible"))
        assertFalse(references.contains("PRIVATE_"))
    }

    @Test fun `branch changes fail instead of silently replaying all previous messages`() {
        val member = members.first().copy(started = true, seenThroughMessageId = "missing-branch-message")
        assertThrows(IllegalArgumentException::class.java) { GroupConversationPolicy.delta(listOf(row("new", "New branch")), member) }
    }

    @Test fun `reference chunking preserves every Unicode code unit and trailing whitespace`() {
        val text = "α🚀\r\n世界".repeat(12_000) + "END  \n"
        val source = row("unicode", text, "ASSISTANT")
        val parts = GroupConversationPolicy.referenceParts(source)
        assertTrue(parts.size > 1)
        assertEquals(text, parts.joinToString("") { it.substringAfter('\n') })
        parts.forEach { part ->
            val payload = part.substringAfter('\n')
            assertFalse(payload.first().isLowSurrogate())
            assertFalse(payload.last().isHighSurrogate())
        }
    }

    @Test fun `stop publishes the current partial result then never starts another participant`() = runBlocking {
        val trace = mutableListOf<String>()
        val job = launch {
            GroupRoundRunner.run(members, { trace += "before:${it.childSessionId}" }, { member ->
                trace += "started:${member.childSessionId}"
                throw CancellationException("owner stop after checkpoint")
            }, { member, result ->
                assertNull(result)
                assertTrue(currentCoroutineContext().isActive)
                trace += "partial:${member.childSessionId}"
            })
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(listOf("before:alice", "started:alice", "partial:alice"), trace)
    }

    @Test fun `one provider failure is retained while the next participant still answers`() = runBlocking {
        val published = mutableListOf<AgentTeamResult>()
        val results = GroupRoundRunner.run(members, {}, { member ->
            if (member.childSessionId == "alice") throw IllegalArgumentException("not a detail to leak")
            result(member, "Answer")
        }, { _, reply -> published += reply!! })
        assertEquals(listOf(AgentTeamOutcome.FAILED, AgentTeamOutcome.COMPLETED), results.map { it.status })
        assertEquals(results, published)
        assertFalse(results.first().persisted)
        assertFalse(results.first().error.orEmpty().contains("not a detail to leak"))
    }

    @Test fun `failure to publish prevents starting the next participant`() = runBlocking {
        val trace = mutableListOf<String>()
        try {
            GroupRoundRunner.run(members, {}, { member -> trace += member.childSessionId;result(member, "Answer") },
                { _, _ -> error("database write failed") })
            fail("Expected publication failure")
        } catch (failure: IllegalStateException) { assertEquals("database write failed", failure.message) }
        assertEquals(listOf("alice"), trace)
    }

    @Test fun `group state is detached from the visible branch and prompt bookkeeping`() {
        val metadata = GroupConversationPolicy.row(state(), 10)
        val question = row("q", "Owner question", parent = ConversationBranching.ROOT_KEY)
        assertEquals(state(), GroupConversationPolicy.decode(metadata))
        assertEquals(listOf("q"), ConversationBranching.resolve(listOf(metadata, question)).activeMessages.map { it.id })
        assertTrue(GroupConversationPolicy.TOOL in ModelFallbackSequence.NON_PROMPT_EVENT_TOOL_NAMES)
    }

    @Test fun `group validation rejects duplicate self missing and excessive participants`() {
        val invalid = listOf(state().copy(participants = listOf(members.first())),
            state().copy(participants = members + members + members), state().copy(participants = listOf(members.first(), members.first())),
            state().copy(participants = members.map { it.copy(childSessionId = "group-chat") }),
            state().copy(participants = listOf(members.first().copy(providerId = ""), members.last())),
            state().copy(participants = listOf(members.first().copy(seenThroughMessageId = "q", started = false), members.last())))
        invalid.forEach { assertThrows(IllegalArgumentException::class.java) { GroupConversationPolicy.validate(it) } }
    }

    @Test fun `one model can take different group roles without bypassing comparison target rules`() {
        val targets = listOf(TeamComparisonTarget("Reviewer", "p", "m"), TeamComparisonTarget("Critic", "p", "m"))
        val tasks = GroupConversationPolicy.tasks("Find the tradeoffs", targets, false)
        assertEquals(listOf("Reviewer", "Critic"), tasks.map { it.role })
        assertTrue(tasks.all { it.mode == "review" })
        assertThrows(IllegalArgumentException::class.java) { TeamWorkspacePolicy.tasks("Find the tradeoffs", targets) }
    }

    @Test fun `disabling a group preserves its participants cursors and original metadata`() {
        val original = state().copy(participants = members.map { it.copy(started = true, seenThroughMessageId = "q") })
        val disabled = original.copy(enabled = false, revision = original.revision + 1)
        val restored = GroupConversationPolicy.decode(GroupConversationPolicy.row(disabled, 10))
        assertFalse(restored.enabled)
        assertEquals(original.participants, restored.participants)
        assertEquals(2L, restored.revision)
        assertTrue(original.enabled)
    }

    @Test fun `unique worker runs cannot deactivate or overwrite another round`() {
        fun record(run: String) = AgentTeamRecord(groupId = "g", parentSessionId = "s", parentMessageId = "m", parentRunId = "parent",
            childSessionId = "child", answerMessageId = "answer", role = "r", providerId = "p", modelId = "m", createdAt = 10, workerRunId = run)
        val one = AgentTeamPolicy.runId(record("round-one"));val two = AgentTeamPolicy.runId(record("round-two"))
        TaskProcessIdentity.activate(one, "process");TaskProcessIdentity.activate(two, "process")
        try {
            TaskProcessIdentity.deactivate(one)
            assertFalse(TaskProcessIdentity.isLive(one, "process"))
            assertTrue(TaskProcessIdentity.isLive(two, "process"))
            assertEquals(AgentTeamPolicy.runId("child"), AgentTeamPolicy.runId(record("")))
        } finally { TaskProcessIdentity.deactivate(one);TaskProcessIdentity.deactivate(two) }
    }

    @Test fun `copy import keeps roster cursors root replies profile and actual worker run coherent`() {
        val group = state().copy(participants = members.map { it.copy(started = true, seenThroughMessageId = "q") })
        val plan = TaskPlanState(runId = "worker-run", processId = "old", status = TaskRunStatus.RUNNING)
        val record = AgentTeamRecord(groupId = "group", parentSessionId = "group-chat", parentMessageId = "invoke", parentRunId = "root-run",
            childSessionId = "alice", answerMessageId = "a", role = "Reviewer", providerId = "provider-a", modelId = "model-a",
            createdAt = 10, workerRunId = "worker-run")
        val metadata = ChatMessageEntity(AgentTeamPolicy.metadataId("alice"), "alice", 0, "SYSTEM",
            content = AgentTeamPolicy.json.encodeToString(record), toolName = AgentTeamPolicy.RECORD_TOOL,
            toolCallId = "group-chat", parentMessageId = ConversationBranching.ROOT_KEY)
        val source = ChatArchiveBundle(exportedAt = 20, sessions = listOf(ChatSessionEntity("group-chat", "Group"),
            ChatSessionEntity("alice", "Alice", agentTaskJson = TaskPlanCodec.encode(plan)), ChatSessionEntity("bob", "Bob", assistantId = "profile")),
            assistants = listOf(AssistantProfileEntity("profile", "Critic")),
            messages = listOf(GroupConversationPolicy.row(group, 10), row("q", "Exact question"), row("invoke", "Round", "ASSISTANT"), metadata,
                ChatMessageEntity("a", "alice", 1, "ASSISTANT", "Exact answer"),
                row("root-answer", "Exact shared answer", "ASSISTANT").copy(toolName = GroupConversationPolicy.REPLY, toolCallId = "alice")))
        val copy = ArchiveCopyPlanner.plan(source, "123e4567-e89b-12d3-a456-426614174000").bundle
        val copiedGroup = GroupConversationPolicy.decode(copy.messages.single { it.toolName == GroupConversationPolicy.TOOL })
        val copiedRecord = copy.messages.mapNotNull(ArchiveSelection::record).single()
        assertEquals(copy.sessions.first().id, copiedGroup.sessionId)
        assertEquals(copiedRecord.groupId, copiedGroup.groupId)
        assertEquals(copiedRecord.childSessionId, copiedGroup.participants.first().childSessionId)
        assertEquals(copy.messages.single { it.content == "Exact question" }.id, copiedGroup.participants.first().seenThroughMessageId)
        assertEquals(copy.assistants.single().id, copiedGroup.participants.last().profileId)
        assertEquals(copiedRecord.workerRunId, TaskPlanCodec.decode(copy.sessions.single { it.id == copiedRecord.childSessionId }.agentTaskJson).runId)
        assertEquals(copiedRecord.childSessionId, copy.messages.single { it.toolName == GroupConversationPolicy.REPLY }.toolCallId)
        assertEquals("Exact shared answer", copy.messages.single { it.toolName == GroupConversationPolicy.REPLY }.content)
    }

    @Test fun `unstarted participant keeps its copied profile without requiring a preexisting child chat`() {
        val source = ChatArchiveBundle(sessions = listOf(ChatSessionEntity("group-chat", "Group")),
            assistants = listOf(AssistantProfileEntity("profile", "Critic")), messages = listOf(GroupConversationPolicy.row(state(), 10)))
        val copy = ArchiveCopyPlanner.plan(source, "123e4567-e89b-12d3-a456-426614174000").bundle
        val group = GroupConversationPolicy.decode(copy.messages.single())
        assertEquals(copy.assistants.single().id, group.participants.last().profileId)
        assertFalse(group.participants.any { it.started })
        assertTrue(group.participants.none { member -> copy.sessions.any { it.id == member.childSessionId } })
    }

    @Test fun `future group metadata remains known and blocked after copy rather than falling into ordinary chat`() {
        val metadata = GroupConversationPolicy.row(state(), 10).copy(content = """{"version":99,"future":"opaque"}""")
        val copy = ArchiveCopyPlanner.plan(ChatArchiveBundle(sessions = listOf(ChatSessionEntity("group-chat", "Group")),
            messages = listOf(metadata)), "123e4567-e89b-12d3-a456-426614174000")
        val restored = copy.bundle.messages.single()
        assertEquals(GroupConversationPolicy.rowId(copy.bundle.sessions.single().id), restored.id)
        assertEquals(metadata.content, restored.content)
        assertThrows(IllegalArgumentException::class.java) { GroupConversationPolicy.decode(restored) }
        assertTrue(copy.warnings.isNotEmpty())
    }

    private data class ReviewTrace(val result: AgentTeamResult, val invoked: Int, val offered: Int,
        val storedOutcomes: List<ToolRunOutput>)
    private suspend fun review(events: Flow<LlmStreamEvent>): ReviewTrace {
        val record = AgentTeamRecord(groupId = "g", parentSessionId = "p", parentMessageId = "m", parentRunId = "parent",
            childSessionId = "child", answerMessageId = "a", role = "Reviewer", providerId = "test", modelId = "model", createdAt = 10)
        val call = AgentTeamCall(record, "Group", ProviderConfig("test", modelId = "model", toolCallingMode = ToolCallingMode.AUTO),
            "Review only", "Owner question", groupRevision = 1)
        var invoked = 0;var offered = -1;val outcomes = mutableListOf<ToolRunOutput>()
        val store = object : AgentTeamToolStore {
            override suspend fun create(call: AgentTeamCall) = AgentTeamChild(call.record)
            override suspend fun ensureOwned(child: AgentTeamChild) {}
            override suspend fun checkpoint(child: AgentTeamChild, transcript: AgentTeamTranscript) {}
            override suspend fun finish(child: AgentTeamChild, status: AgentTeamOutcome, transcript: AgentTeamTranscript, error: String?) {}
            override suspend fun history(child: AgentTeamChild) = listOf(ChatMessageEntity("u", "child", 0, "USER", "Owner question"))
            override suspend fun prepareTools(child: AgentTeamChild, transcript: AgentTeamTranscript, calls: List<ToolCallInfo>) {}
            override suspend fun saveToolResult(child: AgentTeamChild, call: ToolCallInfo, output: ToolRunOutput) { outcomes += output }
            override suspend fun nextAnswer(child: AgentTeamChild): AgentTeamChild = error("A text reviewer must not enter another tool turn")
            override suspend fun paused(child: AgentTeamChild, value: Boolean) {}
        }
        val runtime = object : AgentTeamToolRuntime {
            override fun settings() = AgentSettings(enableTools = false)
            override suspend fun tools(call: AgentTeamCall): AgentTeamTools = error("A reviewer has no tool catalogue")
            override suspend fun systemPrompt(call: AgentTeamCall, tools: AgentTeamTools) = "Review only"
            override suspend fun invoke(call: AgentTeamCall, child: AgentTeamChild, tool: ToolCallInfo): AgentTeamToolExecution {
                invoked++;error("A reviewer must never dispatch tools")
            }
        }
        val budget = AgentTeamRunBudget()
        val result = withContext(TaskRunContext(TaskPauseGate("parent"),teamBudget = budget) +
            ModelRequestBudgetContext({ budget.claimModelTurn(10) }, { AgentTeamBudgetExhausted() })) {
            AgentToolWorker(store, runtime, { _, _, specs -> offered = specs.size;budgetedModelRequest { events } }).run(call, 30_000)
        }
        return ReviewTrace(result, invoked, offered, outcomes)
    }

    @Test fun `group reviewer answers with global tool execution disabled`() = runBlocking {
        val trace = review(flowOf(LlmStreamEvent.TextDelta("A text answer"), LlmStreamEvent.Done()))
        assertEquals(AgentTeamOutcome.COMPLETED, trace.result.status)
        assertTrue(trace.result.persisted)
        assertEquals("A text answer", trace.result.transcript.text)
        assertEquals(0, trace.offered)
        assertEquals(0, trace.invoked)
    }

    @Test fun `XML from a group reviewer stays prose rather than becoming a tool call`() = runBlocking {
        val xml = """<tool_call>{"name":"run_command","arguments":{"command":"echo example"}}</tool_call>"""
        val trace = review(flowOf(LlmStreamEvent.TextDelta(xml), LlmStreamEvent.Done()))
        assertEquals(AgentTeamOutcome.COMPLETED, trace.result.status)
        assertEquals(xml, trace.result.transcript.text)
        assertEquals(0, trace.invoked)
        assertTrue(trace.storedOutcomes.isEmpty())
    }

    @Test fun `unexpected native tool request from a reviewer gets an inert outcome and no dispatch`() = runBlocking {
        val trace = review(flowOf(LlmStreamEvent.ToolCallReady(ToolCallInfo("call", "run_command", "{}")), LlmStreamEvent.Done("tool_calls")))
        assertEquals(AgentTeamOutcome.INCOMPLETE, trace.result.status)
        assertEquals(0, trace.invoked)
        assertEquals(1, trace.storedOutcomes.size)
        assertTrue(trace.storedOutcomes.single().text.contains("Not dispatched"))
    }
}
