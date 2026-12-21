package com.forgemind.app

import com.forgemind.app.agent.*
import com.forgemind.app.agent.tasks.*
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.model.*
import com.forgemind.app.llm.*
import java.io.ByteArrayOutputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent

class ModelHandoffTests {
    private val session = ChatSessionEntity("chat", "Task", providerId = "new", modelId = "b")
    private val config = ProviderConfig("new", modelId = "b", contextWindow = 8192)
    private val from = HandoffModel("old", "a")
    private fun msg(id: String, order: Int, role: String = "ASSISTANT", text: String = id) =
        ChatMessageEntity(id, "chat", order, role, content = text, providerId = "old", modelId = "a")
    private fun packet(messages: List<ChatMessageEntity> = listOf(msg("user", 0, "USER"), msg("answer", 1)),
                       task: TaskPlanState? = null, cfg: ProviderConfig = config) =
        ModelHandoffPolicy.create(session, cfg, from, messages, task, listOf("codemode_search", "codemode_execute"), now = 10)
    private fun event(packet: ModelHandoffPacket = packet(), parent: String = "answer") =
        msg("handoff", 2, "SYSTEM", ModelHandoffPolicy.encode(packet)).copy(
            toolName = ModelHandoffPolicy.EVENT_TOOL_NAME, parentMessageId = parent)

    private fun previousFromBodiesAndHeaders(messages: List<ChatMessageEntity>): List<HandoffModel?> {
        val headers = messages.map { message -> com.forgemind.app.data.history.HistoryMessageHeader(
            graph = message.copy(content = ""), contentHash = "",
            handoffTarget = ModelHandoffPolicy.packet(message)?.to) }
        val byId = headers.associateBy { it.graph.id }
        return listOf(ModelHandoffPolicy.previousModel(messages),
            ModelHandoffPolicy.previousModel(headers.map { it.graph }) { byId[it.id]?.handoffTarget })
    }
    private fun voiceTask() = com.forgemind.app.voice.realtime.VoiceMessagePolicy.delegation(
        com.forgemind.app.voice.realtime.VoiceParticipant("owner", "chat", "gemini", "gemini-live"),
        "run-voice", "Ask the primary chat model to read the file")

    @Test fun `voice delegation captions and archived conversation do not switch the primary model`() {
        for (voice in listOf(voiceTask(), voiceTask().copy(id = "voice-caption-1"),
            voiceTask().copy(id = "voice-conversation-closed"))) {
            assertEquals(listOf(from, from), previousFromBodiesAndHeaders(listOf(msg("main", 1), voice)))
        }
    }
    @Test fun `voice in a new chat cannot invent a prior primary model`() {
        assertEquals(listOf(null, null), previousFromBodiesAndHeaders(listOf(voiceTask())))
    }
    @Test fun `real primary model change remains detectable after voice delegation`() {
        val actual = HandoffModel("third", "c")
        val reply = msg("new-main", 2).copy(providerId = actual.providerId, modelId = actual.modelId)
        assertEquals(listOf(actual, actual), previousFromBodiesAndHeaders(listOf(msg("old", 1), reply, voiceTask())))
    }
    @Test fun `saved primary handoff remains authoritative through a later voice message`() {
        val target = HandoffModel("new", "b")
        assertEquals(listOf(target, target), previousFromBodiesAndHeaders(listOf(msg("old", 1), event(), voiceTask())))
    }
    @Test fun `voice filtering preserves context exclusion for primary model identity`() {
        val excluded = msg("excluded", 2).copy(providerId = "excluded", modelId = "x", excludedFromContext = true)
        assertEquals(listOf(from, from), previousFromBodiesAndHeaders(listOf(msg("main", 1), excluded, voiceTask())))
    }

    @Test fun `empty and unknown legacy history do not invent a source model`() {
        assertNull(ModelHandoffPolicy.previousModel(emptyList()))
        assertNull(ModelHandoffPolicy.previousModel(listOf(msg("legacy", 0).copy(providerId = null))))
    }
    @Test fun `partial response keeps its actual model identity`() {
        assertEquals(from, ModelHandoffPolicy.previousModel(listOf(msg("partial", 1).copy(isStreaming = true, isError = true))))
    }
    @Test fun `saved handoff prevents duplicate switch after restart before first target answer`() {
        assertEquals(HandoffModel("new", "b"), ModelHandoffPolicy.previousModel(listOf(msg("answer", 1), event())))
    }
    @Test fun `later actual response supersedes prior handoff identity`() {
        assertEquals(HandoffModel("third", "c"), ModelHandoffPolicy.previousModel(listOf(event(), msg("next", 3).copy(providerId = "third", modelId = "c"))))
    }
    @Test fun `excluded handoff cannot reintroduce its content into prompt`() {
        assertNull(ModelHandoffPolicy.latest(listOf(event().copy(excludedFromContext = true)), HandoffModel("new", "b")))
    }
    @Test fun `other branch handoff does not leak into selected branch`() {
        val root = msg("root", 0, "USER").copy(parentMessageId = ConversationBranching.ROOT_KEY)
        val answer = msg("answer", 1).copy(parentMessageId = root.id)
        val sibling = msg("sibling", 3, "USER").copy(parentMessageId = answer.id)
        val branch = ConversationBranching.resolve(listOf(root, answer, event(), sibling),
            ConversationBranching.withSelection("{}", answer.id, sibling.id)).activeMessages
        assertNull(ModelHandoffPolicy.latest(branch, HandoffModel("new", "b")))
    }
    @Test fun `corrupt and future packet retained but never treated as instructions`() {
        assertNull(ModelHandoffPolicy.packet(event().copy(content = "broken")))
        assertNull(ModelHandoffPolicy.packet(event().copy(content = event().content.replace("\"version\":1", "\"version\":2"))))
        assertNull(ModelHandoffPolicy.packet(event().copy(sessionId = "other-chat")))
    }
    @Test fun `long unicode previews do not alter original messages`() {
        val text = "🚀世界".repeat(10000) + "ORIGINAL_END"
        val original = msg("long", 1, "USER", text)
        val result = packet(listOf(original))
        assertEquals(text.length, result.goalOriginalChars)
        assertEquals(text, original.content)
        assertFalse(result.goal.last().isHighSurrogate())
        assertEquals(text.length, result.references.single().originalChars)
    }
    @Test fun `tool results and unfinished calls are distinguished`() {
        val calls = msg("calls", 1).copy(toolCallsJson = """[{"id":"done","name":"run_command"},{"id":"unknown","name":"file_write"}]""")
        val reply = msg("reply", 2, "TOOL", "exit=0").copy(toolCallId = "done", toolName = "run_command")
        val result = packet(listOf(calls, reply))
        assertEquals(listOf("unknown"), result.unresolvedToolCalls)
        assertTrue("verify_external_actions_before_repeat" in result.concerns)
        assertEquals(listOf("calls", "reply"), result.references.map { it.messageId })
    }
    @Test fun `old unanswered calls retain source message pointer beyond recent result window`() {
        val old = msg("old-call", 1).copy(toolCallsJson = """[{"id":"uncertain","name":"run_command"}]""")
        val result = packet(listOf(old) + (2..90).map { msg("m$it", it) })
        assertTrue(result.references.any { it.messageId == old.id })
    }
    @Test fun `corrupt tool metadata is visible as uncertainty instead of success`() {
        assertTrue("tool_call_metadata_unreadable_verify_history" in packet(listOf(msg("bad", 1).copy(toolCallsJson = "broken"))).concerns)
    }
    @Test fun `task goal progress blockers and recovery guard travel together`() {
        val task = TaskPlanState(revision = 5, recoveryGuard = true, plan = PlanDefinition("Real goal", listOf(
            PlanStep("a", "Prepared", status = PlanStepStatus.DONE, note = "verified locally"),
            PlanStep("b", "Need owner", status = PlanStepStatus.BLOCKED, note = "waiting"))))
        val result = packet(task = task)
        assertEquals("Real goal", result.goal)
        assertEquals(5L, result.taskRevision)
        assertEquals(1, result.stepCounts["DONE"])
        assertEquals("waiting", result.planSteps.first { it.id == "b" }.note)
        assertTrue(result.recoveryGuard)
    }
    @Test fun `credentials and raw reasoning never copied into packet`() {
        val secret = "DO_NOT_COPY_PROVIDER_SECRET"
        val result = packet(listOf(msg("answer", 1).copy(thinking = "DO_NOT_COPY_THINKING")),
            cfg = config.copy(apiKeysRaw = secret, customHeadersJson = secret, baseUrl = "https://$secret.invalid"))
        val raw = ModelHandoffPolicy.encode(result)
        assertFalse(raw.contains(secret))
        assertFalse(raw.contains("DO_NOT_COPY_THINKING"))
    }
    @Test fun `unknown catalogue capabilities stay unknown even for familiar model name`() {
        val result = packet(cfg = config.copy(modelId = "gpt-4o"))
        assertNull(result.target.vision)
        assertNull(result.target.nativeTools)
        assertTrue("native_tools_unknown" in result.concerns)
    }
    @Test fun `catalogue observations cannot cross endpoints or model ids`() {
        val cache = ModelCapabilityObservations()
        cache.remember(config, listOf(ModelInfo("b", "B", capabilities = ModelCapabilities(false, true, false))), 42)
        assertEquals(42L, cache.get(config)!!.observedAt)
        assertNull(cache.get(config.copy(baseUrl = "https://other.invalid")))
        assertNull(cache.get(config.copy(modelId = "other")))
        cache.remember(config, emptyList())
        assertNull(cache.get(config))
    }
    @Test fun `image mismatch and small target context are reported before model request`() {
        val image = msg("image", 0, "USER").copy(attachmentsJson = """[{"mimeType":"image/png","kind":"IMAGE"}]""")
        val result = ModelHandoffPolicy.create(session.copy(estimatedContextTokens = 20_000), config, from,
            listOf(image), null, listOf("tool"), ModelCapabilityObservations.Observation(ModelCapabilities(false, false), 42))
        assertTrue("image_input_unsupported" in result.concerns)
        assertTrue("context_may_need_compaction" in result.concerns)
        assertTrue("native_tools_unsupported_use_xml_json" in result.concerns)
    }
    @Test fun `xml json mode does not claim native tool support is required`() {
        val result = packet(cfg = config.copy(toolCallingMode = ToolCallingMode.XML_JSON))
        assertFalse(result.concerns.any { it.startsWith("native_tools_") })
    }
    @Test fun `prompt is bounded recoverable and identifies snapshot precedence`() {
        val result = packet(listOf(msg("user", 0, "USER", "long".repeat(10000))))
        val text = ModelHandoffPolicy.prompt(event(result), result, 8192)
        assertTrue(text.length < 4300)
        assertTrue(text.contains("message_id=\"handoff\""))
        assertTrue(text.contains("newer user messages and current plan take precedence"))
    }
    @Test fun `raw packet never becomes additional wire system instructions`() {
        val record = event()
        val wire = AgentEngine.buildWireHistory("base", "", listOf(msg("user", 0, "USER"), record))
        assertFalse(wire.any { it.content.contains("\"version\":1") })
        assertEquals("base", wire.first().content)
    }
    @Test fun `compaction omits internal packet and keeps original transcript`() {
        val compactor = ContextCompactor(LlmRouter())
        val original = msg("user", 0, "USER", "KEEP_ORIGINAL")
        val text = compactor.transcript(listOf(original, event()))
        assertTrue(text.contains("KEEP_ORIGINAL"))
        assertFalse(text.contains("model_handoff"))
        assertEquals(compactor.estimateSessionTokens("", "", listOf(original)),
            compactor.estimateSessionTokens("", "", listOf(original, event())))
    }
    @Test fun `integrity checked chat archive preserves packet and all referenced originals`() {
        val original = msg("answer", 1, text = "История🚀".repeat(10000))
        val record = event(packet(listOf(original)))
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip -> ArchiveZipCodec.Writer(zip).apply {
            manifest(ChatArchiveBundle(sessions = listOf(session), messages = listOf(original, record)))
            finish()
        } }
        val restored = ArchivePreviewReader.inspectDetailed(out.toByteArray().inputStream())
        assertTrue(restored.integrityVerified)
        assertEquals(original, restored.bundle.messages[0])
        assertEquals(record, restored.bundle.messages[1])
        assertEquals("answer", ModelHandoffPolicy.packet(restored.bundle.messages[1])!!.references.single().messageId)
    }
    @Test fun `one character pages preserve emoji and always advance`() {
        val raw = "x🚀世界🚀END"
        val out = StringBuilder()
        var offset = 0
        do {
            val page = ModelHandoffPolicy.page(raw, offset, 1)
            assertEquals(offset, page.offset)
            out.append(page.text)
            val next = page.nextOffset ?: break
            assertTrue(next > offset)
            offset = next
        } while (true)
        assertEquals(raw, out.toString())
        assertEquals(1, ModelHandoffPolicy.page(raw, 2, 1).offset)
        assertEquals("", ModelHandoffPolicy.page(raw, Int.MAX_VALUE, Int.MAX_VALUE).text)
    }
    @Test fun `selection before fallback waiter publication cancels obsolete proposal`() = runTest {
        val gate = ModelFallbackApproval()
        val request = PendingModelFallback("old-question", "chat", ModelFallbackSequence(
            FallbackModel("old", "a"), listOf(FallbackModel("new", "b"))).afterFailure(true)!!)
        assertFalse(gate.await(request, stillRelevant = { false }))
        assertNull(gate.pending.value)
    }
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `selection during relevance check rejects old fallback without approving target`() = runTest {
        val gate = ModelFallbackApproval()
        val request = PendingModelFallback("old-question", "chat", ModelFallbackSequence(
            FallbackModel("old", "a"), listOf(FallbackModel("new", "b"))).afterFailure(true)!!)
        val release = CompletableDeferred<Unit>()
        val result = async { gate.await(request, stillRelevant = { release.await(); true }) }
        runCurrent()
        assertEquals(request, gate.pending.value)
        gate.resolve(request.id, false)
        release.complete(Unit)
        assertFalse(result.await())
        assertNull(gate.pending.value)
    }

}
