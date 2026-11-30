package com.forgemind.app

import com.forgemind.app.agent.ModelFallbackSequence
import com.forgemind.app.agent.team.*
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ToolCallInfo
import com.forgemind.app.llm.LlmStreamEvent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AgentTeamTests {
    private class Store : AgentTeamStore {
        val created=mutableListOf<AgentTeamCall>()
        val saved=mutableMapOf<String,AgentTeamTranscript>()
        val outcomes=mutableMapOf<String,AgentTeamOutcome>()
        var deleted=false
        var failFinal=false
        var superseded=false
        override suspend fun create(call: AgentTeamCall): AgentTeamChild {
            created+=call
            return AgentTeamChild(call.record)
        }
        override suspend fun checkpoint(child: AgentTeamChild, transcript: AgentTeamTranscript) {
            if(deleted) throw AgentTeamChatDeleted()
            if(superseded) throw AgentTeamSuperseded()
            saved[child.record.childSessionId]=transcript
        }
        override suspend fun finish(child: AgentTeamChild, status: AgentTeamOutcome, transcript: AgentTeamTranscript, error: String?) {
            if(deleted) throw AgentTeamChatDeleted()
            if(superseded) throw AgentTeamSuperseded()
            if(failFinal) throw IllegalStateException("Synthetic write failure")
            saved[child.record.childSessionId]=transcript
            outcomes[child.record.childSessionId]=status
        }
    }
    private fun call(role: String="Reviewer"): AgentTeamCall {
        val record=AgentTeamRecord(groupId="group",parentSessionId="parent",parentMessageId="parent-message",
            parentRunId="parent-run",childSessionId=AgentTeamPolicy.newId(),answerMessageId=AgentTeamPolicy.newId(),
            role=role,providerId="synthetic",modelId="model",createdAt=1)
        return AgentTeamCall(record,"Team",ProviderConfig(providerId="synthetic",modelId="model"),"Instructions","Task")
    }
    private fun answer(text: String="Answer") = flowOf(LlmStreamEvent.TextDelta(text),LlmStreamEvent.Done())

    @Test fun entireAnswerAndThinkingSurviveBeyondInlineAndToolPreviewLimits() = runTest {
        val store=Store();val text="Answer 🧠\n".repeat(120000);val thoughts="Reasoning 🔍\n".repeat(70000)
        val runner=AgentTeamRunner(store,{ flow {
            emit(LlmStreamEvent.ThinkingDelta(thoughts));emit(LlmStreamEvent.TextDelta(text));emit(LlmStreamEvent.Done())
        } })
        val result=runner.run(listOf(call()),AgentTeamRunBudget(),8,{2},{true}).single()
        assertEquals(AgentTeamOutcome.COMPLETED,result.status);assertTrue(result.persisted)
        assertEquals(text,store.saved.getValue(result.childSessionId!!).text)
        assertEquals(thoughts,store.saved.getValue(result.childSessionId!!).thinking)
    }

    @Test fun oneFailedWorkerDoesNotCancelAnotherAnswer() = runTest {
        val store=Store();val runner=AgentTeamRunner(store,{ job ->
            if(job.record.role=="bad") flowOf(LlmStreamEvent.Error("raw upstream error",502)) else answer("Good")
        })
        val results=runner.run(listOf(call("bad"),call("good")),AgentTeamRunBudget(),8,{2},{true})
        assertEquals(listOf(AgentTeamOutcome.FAILED,AgentTeamOutcome.COMPLETED),results.map { it.status })
        assertTrue(results.all { it.persisted });assertEquals("Good",results[1].transcript.text)
        assertTrue(results[0].error.orEmpty().contains("HTTP 502"))
        assertTrue(results[0].error.orEmpty().contains("raw upstream error"))
    }

    @Test fun providerErrorKeepsItsExplanationButRedactsTheConfiguredKey() = runTest {
        val credential="synthetic-api-key-marker"
        val job=call().copy(config=ProviderConfig(providerId="synthetic",modelId="model",apiKeysRaw=credential))
        val store=Store();val runner=AgentTeamRunner(store,{flowOf(
            LlmStreamEvent.Error("invalid model response; key=$credential",502))})
        val result=runner.run(listOf(job),AgentTeamRunBudget(),8,{2},{true}).single()
        assertTrue(result.error.orEmpty().contains("invalid model response"))
        assertTrue(result.error.orEmpty().contains("[redacted]"))
        assertFalse(result.error.orEmpty().contains(credential))
    }

    @Test fun outputLimitAndMissingCompletionAreNeverReportedCompleted() = runTest {
        val store=Store();val runner=AgentTeamRunner(store,{ job ->
            if(job.record.role=="limit") flowOf(LlmStreamEvent.TextDelta("Partial"),LlmStreamEvent.Done("length"))
            else flowOf(LlmStreamEvent.TextDelta("Interrupted text"))
        })
        val results=runner.run(listOf(call("limit"),call("cut")),AgentTeamRunBudget(),8,{2},{true})
        assertEquals(AgentTeamOutcome.OUTPUT_LIMIT,results[0].status)
        assertEquals(AgentTeamOutcome.FAILED,results[1].status)
        assertEquals("Partial",store.saved.getValue(results[0].childSessionId!!).text)
        assertEquals("Interrupted text",store.saved.getValue(results[1].childSessionId!!).text)
    }

    @Test fun anotherProviderStopReasonIsRetainedAndMarkedIncomplete() = runTest {
        val store=Store();val runner=AgentTeamRunner(store,{flowOf(
            LlmStreamEvent.TextDelta("Partial provider answer"),LlmStreamEvent.Done("content_filter"))})
        val result=runner.run(listOf(call()),AgentTeamRunBudget(),8,{2},{true}).single()
        assertEquals(AgentTeamOutcome.INCOMPLETE,result.status)
        assertEquals("content_filter",result.transcript.finishReason)
        assertTrue(result.persisted)
    }

    @Test fun thinkingOnlyResultIsRetainedAndClearlyIncomplete() = runTest {
        val store=Store();val runner=AgentTeamRunner(store,{flowOf(LlmStreamEvent.ThinkingDelta("Original thoughts"),LlmStreamEvent.Done())})
        val result=runner.run(listOf(call()),AgentTeamRunBudget(),8,{2},{true}).single()
        assertEquals(AgentTeamOutcome.FAILED,result.status);assertTrue(result.persisted)
        assertEquals("Original thoughts",store.saved.getValue(result.childSessionId!!).thinking)
    }

    @Test fun stopCancelsChildAndFlushesPartialTextAndThinking() = runTest {
        val store=Store();val job=call()
        val runner=AgentTeamRunner(store,{flow {
            emit(LlmStreamEvent.TextDelta("Before stop"));emit(LlmStreamEvent.ThinkingDelta("Thinking before stop"))
            awaitCancellation()
        }})
        val task=launch { runner.run(listOf(job),AgentTeamRunBudget(),8,{2},{true}) }
        runCurrent();task.cancelAndJoin()
        assertEquals(AgentTeamOutcome.STOPPED,store.outcomes[job.record.childSessionId])
        assertEquals("Before stop",store.saved.getValue(job.record.childSessionId).text)
        assertEquals("Thinking before stop",store.saved.getValue(job.record.childSessionId).thinking)
    }

    @Test fun timeoutKeepsPartialResultWithoutStartingARetry() = runTest {
        val store=Store();var starts=0
        val runner=AgentTeamRunner(store,{flow {
            starts++;emit(LlmStreamEvent.TextDelta("Partial"));delay(10000);emit(LlmStreamEvent.Done())
        }})
        val result=runner.run(listOf(call()),AgentTeamRunBudget(),8,{2},{true},timeoutMs=1000).single()
        assertEquals(1,starts);assertEquals(AgentTeamOutcome.TIMED_OUT,result.status)
        assertTrue(result.persisted);assertEquals("Partial",store.saved.getValue(result.childSessionId!!).text)
    }

    @Test fun queuedJobsDoNotStartAfterPauseRequest() = runTest {
        val store=Store();var mayStart=true;var starts=0
        val runner=AgentTeamRunner(store,{flow {
            starts++;mayStart=false;delay(20);emit(LlmStreamEvent.TextDelta("First"));emit(LlmStreamEvent.Done())
        }})
        val results=runner.run(listOf(call("first"),call("queued")),AgentTeamRunBudget(),8,{1},{mayStart})
        assertEquals(1,starts);assertEquals(1,store.created.size)
        assertEquals(listOf(AgentTeamOutcome.COMPLETED,AgentTeamOutcome.SKIPPED),results.map { it.status })
    }

    @Test fun parallelismIsBoundedAcrossMultipleBatchesSharingTheSameRun() = runTest {
        val store=Store();var active=0;var maximum=0
        val runner=AgentTeamRunner(store,{flow {
            active++;maximum=maxOf(maximum,active)
            try { delay(20);emit(LlmStreamEvent.TextDelta("Answer"));emit(LlmStreamEvent.Done()) }
            finally { active-- }
        }})
        val budget=AgentTeamRunBudget()
        coroutineScope {
            listOf(async { runner.run(List(4){call()},budget,8,{2},{true}) },
                async { runner.run(List(4){call()},budget,8,{2},{true}) }).awaitAll()
        }
        assertEquals(2,maximum);assertEquals(8,budget.used);assertEquals(8,store.outcomes.size)
        assertTrue(runCatching { runner.run(listOf(call()),budget,8,{2},{true}) }.isFailure)
        assertEquals(8,store.created.size)
    }

    @Test fun toolCallsFailWithoutDispatchAndXmlRemainsPlainText() = runTest {
        val store=Store();val xml="<tool_call>{\"name\":\"run_command\",\"arguments\":{\"command\":\"echo example\"}}</tool_call>"
        val runner=AgentTeamRunner(store,{job -> if(job.record.role=="native") flowOf(
            LlmStreamEvent.ToolCallReady(ToolCallInfo("call","run_command","{}"))) else answer(xml) })
        val results=runner.run(listOf(call("native"),call("text")),AgentTeamRunBudget(),8,{2},{true})
        assertEquals(AgentTeamOutcome.FAILED,results[0].status)
        assertTrue(results[0].error.orEmpty().contains("no tool was executed"))
        assertEquals(AgentTeamOutcome.COMPLETED,results[1].status)
        assertEquals(xml,store.saved.getValue(results[1].childSessionId!!).text)
    }

    @Test fun userDeletedChildIsNotRecreatedOrCopiedIntoParentResult() = runTest {
        val store=Store();val runner=AgentTeamRunner(store,{flow {
            emit(LlmStreamEvent.TextDelta("Deleted by owner"));store.deleted=true;emit(LlmStreamEvent.Done())
        }})
        val result=runner.run(listOf(call()),AgentTeamRunBudget(),8,{2},{true}).single()
        assertEquals(AgentTeamOutcome.DELETED,result.status);assertFalse(result.persisted)
        assertEquals("",result.transcript.text);assertTrue(store.saved.isEmpty());assertEquals(1,store.created.size)
    }

    @Test fun failedFinalCheckpointNeverClaimsTheResultWasSaved() = runTest {
        val store=Store().also { it.failFinal=true };val runner=AgentTeamRunner(store,{answer("Not confirmed saved")})
        val result=runner.run(listOf(call()),AgentTeamRunBudget(),8,{2},{true}).single()
        assertFalse(result.persisted);assertEquals(AgentTeamOutcome.FAILED,result.status)
        assertEquals("Not confirmed saved",result.transcript.text)
    }

    @Test fun newerOwnerRunIsNotOverwrittenOrReportedAsWorkerCompletion() = runTest {
        val store=Store();val runner=AgentTeamRunner(store,{flow {
            emit(LlmStreamEvent.TextDelta("Old worker result"));store.superseded=true;emit(LlmStreamEvent.Done())
        }})
        val result=runner.run(listOf(call()),AgentTeamRunBudget(),8,{2},{true}).single()
        assertEquals(AgentTeamOutcome.SUPERSEDED,result.status);assertFalse(result.persisted)
        assertTrue(store.saved.isEmpty())
    }

    @Test fun metadataLinksAreExactAndHiddenFromBothChatBannersAndModelPrompts() {
        val record=call().record
        assertTrue(AgentTeamPolicy.validLink(record,AgentTeamPolicy.metadataId(record.childSessionId),record.childSessionId,record.parentSessionId))
        assertFalse(AgentTeamPolicy.validLink(record,"different-row",record.childSessionId,record.parentSessionId))
        assertFalse(AgentTeamPolicy.validLink(record,AgentTeamPolicy.metadataId(record.childSessionId),record.childSessionId,"different-parent"))
        assertTrue(AgentTeamPolicy.RECORD_TOOL in ModelFallbackSequence.NON_PROMPT_EVENT_TOOL_NAMES)
        assertFalse(AgentTeamPolicy.RECORD_TOOL in ModelFallbackSequence.UI_EVENT_TOOL_NAMES)
        val encoded=AgentTeamPolicy.json.encodeToString(record)
        assertFalse(encoded.contains("apiKey"));assertFalse(encoded.contains("systemPrompt"));assertFalse(encoded.contains("userPrompt"))
    }

    @Test fun longTextPagesRoundTripWithoutSplittingSurrogatePairs() {
        val text="A🧠B".repeat(10000);var offset=0;val restored=StringBuilder()
        while(offset<text.length) {
            val part=AgentTeamPolicy.page(text,offset,101)
            assertFalse(part.second.first().isLowSurrogate());assertFalse(part.second.last().isHighSurrogate())
            restored.append(part.second);offset=part.first+part.second.length
        }
        assertEquals(text,restored.toString())
        assertTrue(runCatching { AgentTeamPolicy.page(text,text.length+1,10) }.isFailure)
    }

    @Test fun oversizedOrEmptyTasksFailBeforeModelRequestsArePrepared() {
        assertTrue(runCatching { AgentTeamPolicy.validate(emptyList()) }.isFailure)
        assertTrue(runCatching { AgentTeamPolicy.validate(List(5){AgentTeamTask("Role","Task")}) }.isFailure)
        assertTrue(runCatching { AgentTeamPolicy.validate(listOf(AgentTeamTask("Role","x".repeat(96001)))) }.isFailure)
        assertTrue(runCatching { AgentTeamPolicy.validate(listOf(AgentTeamTask(" ","Task"))) }.isFailure)
    }

    @Test fun codeModeBridgeInheritsTheSameRunBudgetAndPauseGate() = runTest {
        val run=com.forgemind.app.agent.tasks.TaskRunContext(com.forgemind.app.agent.tasks.TaskPauseGate("owner-run"))
        val bridge=com.forgemind.app.agent.codemode.CodeModeBridgeLifecycle.create(
            coroutineContext+run,StandardTestDispatcher(testScheduler))
        try {
            val inherited=CompletableDeferred<com.forgemind.app.agent.tasks.TaskRunContext?>()
            bridge.launch { inherited.complete(currentCoroutineContext()[com.forgemind.app.agent.tasks.TaskRunContext]) }
            runCurrent()
            assertSame(run,inherited.await())
            run.teamBudget.claim(4,8)
            inherited.await()!!.teamBudget.claim(4,8)
            assertEquals(8,run.teamBudget.used)
            run.gate.request()
            assertEquals(com.forgemind.app.agent.tasks.TaskPauseState.REQUESTED,inherited.await()!!.gate.state.value)
        } finally { com.forgemind.app.agent.codemode.CodeModeBridgeLifecycle.close(bridge) }
        assertTrue(currentCoroutineContext().isActive)
    }

    @Test fun stoppingParentCancelsBridgeChildrenAndFinishesTheirCheckpoints() = runTest {
        val parent=SupervisorJob(coroutineContext[Job])
        val bridge=com.forgemind.app.agent.codemode.CodeModeBridgeLifecycle.create(
            coroutineContext+parent,StandardTestDispatcher(testScheduler))
        var flushed=false
        try {
            val child=bridge.launch {
                try { awaitCancellation() }
                finally { withContext(NonCancellable) { delay(10);flushed=true } }
            }
            runCurrent();parent.cancel()
            com.forgemind.app.agent.codemode.CodeModeBridgeLifecycle.close(bridge)
            assertTrue(child.isCompleted);assertTrue(flushed)
        } finally { parent.cancelAndJoin() }
    }
}
