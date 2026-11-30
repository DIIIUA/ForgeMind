package com.forgemind.app

import com.forgemind.app.agent.AgentEngine
import com.forgemind.app.agent.ContextHistoryPolicy
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ToolCallInfo
import com.forgemind.app.llm.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class ContextControlsTests {
    private fun msg(index: Int, role: String, content: String = "message $index") = ChatMessageEntity("id$index", "test", index, role, content)
    @Test fun currentTurnDoesNotShiftTheHistoryPrefixAsToolsArrive() {
        val prefix=listOf(msg(0,"USER"),msg(1,"ASSISTANT"),msg(2,"USER"),msg(3,"ASSISTANT"),msg(4,"USER"))
        val before=ContextHistoryPolicy.select(prefix,3,false,8)
        val after=ContextHistoryPolicy.select(prefix+msg(5,"ASSISTANT")+msg(6,"TOOL"),3,false,8)
        assertEquals(before.omittedMessages,after.omittedMessages)
        assertEquals(before.messages,after.messages.take(before.messages.size))
    }
    @Test fun metadataDoesNotConsumeHistorySlotsOrBreakParentResolution() {
        val rows=listOf(msg(0,"USER"),msg(1,"SYSTEM").copy(toolName="agent_team_record"),msg(2,"ASSISTANT"),msg(3,"USER"))
        val result=ContextHistoryPolicy.select(rows,2,false,8)
        assertEquals(listOf("id2","id3"),result.messages.map { it.id })
        assertEquals(listOf("id0","id2","id3"),result.sourceMessages.map { it.id })
        assertEquals(1,result.omittedMessages)
    }
    @Test fun limitRetainsCurrentUserTurnAndToolBatch() {
        val messages = listOf(msg(0,"USER"),msg(1,"ASSISTANT"),msg(2,"USER"),msg(3,"ASSISTANT"),msg(4,"TOOL"),msg(5,"TOOL"))
        assertEquals(messages.drop(2), ContextHistoryPolicy.select(messages, 1, false, 8).messages)
        assertEquals(2, ContextHistoryPolicy.select(messages, 1, false, 8).omittedMessages)
        assertEquals(messages, ContextHistoryPolicy.select(messages, 0, false, 8).messages)
    }
    @Test fun foldedOutputsKeepOriginalAndRecentResult() {
        val messages = listOf(msg(0,"USER"), msg(1,"TOOL","a".repeat(9000)),msg(2,"TOOL","b".repeat(9000)))
        val result = ContextHistoryPolicy.select(messages,0,true,1)
        assertEquals(1,result.foldedToolResults)
        assertTrue(result.messages[1].content.contains("message_id=\"id1\""))
        assertEquals(9000,messages[1].content.length)
        assertEquals(messages[2],result.messages[2])
        assertEquals(9,ContextHistoryPolicy.effectiveLimit(-1,9)); assertEquals(0,ContextHistoryPolicy.effectiveLimit(0,9))
    }
    @Test fun compactionReadsEveryFragmentIncludingLongMessageTail() = runBlocking {
        val inputs = mutableListOf<String>()
        val compactor = ContextCompactor(LlmRouter()) { _, system, input ->
            assertTrue(system.contains("KEEP_SPECIAL")); inputs += input; Result.success("small memory")
        }
        val content = "A".repeat(150000) + "FINAL_TAIL_MARKER"
        val result = compactor.compactMessages(ProviderConfig("custom_test",contextWindow=8192),"old",listOf(msg(0,"USER",content)),"KEEP_SPECIAL")
        assertTrue(inputs.size > 2)
        val transcript = inputs.joinToString("") { it.substringAfter("=== NEXT TRANSCRIPT FRAGMENT ===\n") }
        assertTrue(transcript.contains(content)); assertTrue(result.usedLlm)
        assertEquals(1,result.compactedUpToOrder)
    }
    @Test fun failedLaterFragmentDoesNotYieldPartialMemory() = runBlocking {
        var calls=0
        val compactor=ContextCompactor(LlmRouter()) { _,_,_ -> if (++calls==1) Result.success("first memory") else Result.failure(IllegalStateException("offline")) }
        val result=runCatching { compactor.compactMessages(ProviderConfig("custom_test",contextWindow=8192),"",listOf(msg(0,"USER","X".repeat(40000)))) }
        assertTrue(result.isFailure); assertEquals(2,calls)
    }
    @Test fun cancellationPropagatesAndEmptySummaryFails() = runBlocking {
        val cfg=ProviderConfig("custom_test")
        val messages=listOf(msg(0,"USER","a".repeat(9000)))
        val cancelled=ContextCompactor(LlmRouter()) { _,_,_ -> throw CancellationException("stop") }
        assertTrue(runCatching { cancelled.compactMessages(cfg,"",messages) }.exceptionOrNull() is CancellationException)
        val empty=ContextCompactor(LlmRouter()) { _,_,_ -> Result.success("") }
        assertTrue(runCatching { empty.compactMessages(cfg,"",messages) }.isFailure)
    }
    @Test fun omittedHistoryNoticeAndPinnedUserTurnsAppearInWireHistory() {
        val active = listOf(
            msg(0, "USER", "First original goal"),
            msg(1, "ASSISTANT", "Acknowledged first"),
            msg(2, "USER", "Second constraint"),
            msg(3, "ASSISTANT", "Acknowledged second"),
            msg(4, "USER", "Latest follow-up")
        )
        val sel = ContextHistoryPolicy.select(active, limit = 2, foldOldTools = false, keepRecentTools = 8)
        assertEquals(3, sel.omittedMessages)
        val pinned = com.forgemind.app.agent.AgentEngine.recentOmittedUserTurns(active, sel.omittedMessages)
        assertEquals(listOf("First original goal", "Second constraint"), pinned)
        val wire = com.forgemind.app.agent.AgentEngine.buildWireHistory(
            systemPrompt = "SYS",
            compactedSummary = "",
            messages = sel.messages,
            pinnedUserTurns = pinned,
            omittedMessages = sel.omittedMessages
        )
        val sys = wire.first().content
        assertTrue(sys.contains("скрыто более ранних сообщений: 3"))
        assertTrue(sys.contains("First original goal"))
        assertTrue(sys.contains("Second constraint"))
    }

    @Test fun defaultSettingsPreserveFullHistoryPrefixAndDisableToolFolding() {
        val defaults = AgentSettings()
        assertTrue(defaults.preserveFullHistoryPrefix)
        assertFalse(defaults.collapseOldToolResults)

        val upgraded = LlmHttpFactory.json.decodeFromString<AgentSettings>("{}")
        assertTrue(upgraded.preserveFullHistoryPrefix)
        assertFalse(upgraded.collapseOldToolResults)
    }

    @Test fun safeCompactionSplitIndexSupportsZeroKeepTail() {
        val msgs = listOf(
            msg(0, "USER", "u0"),
            msg(1, "ASSISTANT", "a1"),
            msg(2, "USER", "u2"),
            msg(3, "ASSISTANT", "a3")
        )
        assertEquals(msgs.size, AgentEngine.safeCompactionSplitIndex(msgs, 0))
        assertEquals(0, AgentEngine.safeCompactionSplitIndex(msgs, 4))
        assertEquals(2, AgentEngine.safeCompactionSplitIndex(msgs, 2))
    }

    @Test fun fullHistoryModePreservesByteStableKvCachePrefixAcrossManyToolTurns() {
        val history = mutableListOf<ChatMessageEntity>()
        var order = 0
        history += msg(order++, "USER", "Analyze all 12 modules")

        var prevWire: List<LlmWireMessage>? = null
        for (step in 1..12) {
            val callId = "call_$step"
            val tc = ToolCallInfo(id = callId, name = "file_read", argumentsJson = "{\"path\":\"m$step.kt\"}")
            history += ChatMessageEntity(
                id = "a_$step",
                sessionId = "test",
                orderIndex = order++,
                role = "ASSISTANT",
                content = "",
                toolCallsJson = LlmHttpFactory.json.encodeToString(listOf(tc))
            )
            history += ChatMessageEntity(
                id = "t_$step",
                sessionId = "test",
                orderIndex = order++,
                role = "TOOL",
                content = "module_$step:" + "X".repeat(9000),
                toolCallId = callId,
                toolName = "file_read"
            )

            // preserveFullHistoryPrefix = true forces limit = 0 and foldOldTools = false
            val sel = ContextHistoryPolicy.select(history, limit = 0, foldOldTools = false, keepRecentTools = 8)
            assertEquals(0, sel.omittedMessages)
            assertEquals(0, sel.foldedToolResults)
            assertEquals(history, sel.messages)

            val wire = AgentEngine.buildWireHistory(
                systemPrompt = "STABLE_SYS_PROMPT",
                compactedSummary = "",
                messages = sel.messages,
                pinnedUserTurns = emptyList(),
                omittedMessages = sel.omittedMessages
            )
            if (prevWire != null) {
                assertTrue(wire.size > prevWire.size)
                assertEquals("KV-cache prefix mutated at tool turn $step", prevWire, wire.take(prevWire.size))
            }
            prevWire = wire
        }
    }

    @Test fun compactedHistoryReplacesOldTurnsWithStableSummaryAndPreservesPrefixAfterCompaction() {
        val fullBranch = mutableListOf(
            msg(0, "USER", "Old step 0"),
            msg(1, "ASSISTANT", "Old reply 1"),
            msg(2, "USER", "Old step 2"),
            msg(3, "ASSISTANT", "Old reply 3"),
            msg(4, "USER", "Post-compaction question 1"),
            msg(5, "ASSISTANT", "Post-compaction answer 1"),
            msg(6, "USER", "Post-compaction question 2")
        )
        val compactedUpToOrder = 4
        val summary = "Compacted summary covering orders 0..3."

        fun buildPostCompactionWire(branch: List<ChatMessageEntity>): List<LlmWireMessage> {
            val active = branch.filter { it.orderIndex >= compactedUpToOrder }
            val sel = ContextHistoryPolicy.select(active, limit = 0, foldOldTools = false, keepRecentTools = 8)
            val pinned = AgentEngine.recentCompactedUserTurns(branch, compactedUpToOrder)
            return AgentEngine.buildWireHistory(
                systemPrompt = "STABLE_SYS_PROMPT",
                compactedSummary = summary,
                messages = sel.messages,
                pinnedUserTurns = pinned,
                omittedMessages = sel.omittedMessages
            )
        }

        val wireTurn1 = buildPostCompactionWire(fullBranch)
        assertTrue(wireTurn1.first().content.contains("[СЖАТАЯ ПАМЯТЬ ПРЕДЫДУЩЕГО ДИАЛОГА]\n$summary"))
        assertFalse(wireTurn1.drop(1).any { it.content.contains("Old reply") })
        assertEquals("Post-compaction question 1", wireTurn1[1].content)

        fullBranch += msg(7, "ASSISTANT", "Post-compaction answer 2")
        fullBranch += msg(8, "USER", "Post-compaction question 3")
        val wireTurn2 = buildPostCompactionWire(fullBranch)

        assertTrue(wireTurn2.size > wireTurn1.size)
        assertEquals("Post-compaction KV-cache prefix must stay byte-stable across turns", wireTurn1, wireTurn2.take(wireTurn1.size))
    }
}
