package com.forgemind.app

import com.forgemind.app.agent.*
import com.forgemind.app.agent.team.*
import com.forgemind.app.agent.tasks.*
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.model.*
import com.forgemind.app.llm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AgentToolWorkerTests {
    private class Store: AgentTeamToolStore {
        val rows=mutableListOf<ChatMessageEntity>()
        val results=mutableListOf<Pair<ToolCallInfo,ToolRunOutput>>()
        var deleted=false;var superseded=false;var failResult=false;var finishCalled=false
        var status: AgentTeamOutcome?=null
        override suspend fun create(call: AgentTeamCall): AgentTeamChild {
            rows+=ChatMessageEntity("question",call.record.childSessionId,0,"USER",call.userPrompt)
            rows+=ChatMessageEntity(call.record.answerMessageId,call.record.childSessionId,1,"ASSISTANT",isStreaming=true)
            return AgentTeamChild(call.record)
        }
        override suspend fun ensureOwned(child: AgentTeamChild) {
            if(deleted) throw AgentTeamChatDeleted()
            if(superseded) throw AgentTeamSuperseded()
        }
        private fun index(child: AgentTeamChild)=rows.indexOfFirst { it.id==child.record.answerMessageId }.also { check(it>=0) }
        override suspend fun checkpoint(child: AgentTeamChild,transcript: AgentTeamTranscript) {
            ensureOwned(child);val i=index(child)
            rows[i]=rows[i].copy(content=transcript.text,thinking=transcript.thinking)
        }
        override suspend fun finish(child: AgentTeamChild,status: AgentTeamOutcome,transcript: AgentTeamTranscript,error: String?) {
            finishCalled=true;ensureOwned(child);checkpoint(child,transcript)
            val i=index(child);rows[i]=rows[i].copy(isStreaming=false);this.status=status
        }
        override suspend fun history(child: AgentTeamChild)=rows.take(index(child))
        override suspend fun prepareTools(child: AgentTeamChild,transcript: AgentTeamTranscript,calls: List<ToolCallInfo>) {
            checkpoint(child,transcript);val i=index(child)
            rows[i]=rows[i].copy(toolCallsJson=AgentTeamPolicy.json.encodeToString(calls),isStreaming=false)
        }
        override suspend fun saveToolResult(child: AgentTeamChild,call: ToolCallInfo,output: ToolRunOutput) {
            ensureOwned(child);if(failResult) error("Synthetic full disk")
            results+=call to output
            rows+=ChatMessageEntity("r${rows.size}",child.record.childSessionId,rows.size,"TOOL",
                ToolResultFormatter.forHistory(call.name,output),toolCallId=call.id,toolName=call.name,isError=output.isError)
        }
        override suspend fun nextAnswer(child: AgentTeamChild): AgentTeamChild {
            ensureOwned(child);val next=child.copy(record=child.record.copy(answerMessageId="a${rows.size}"))
            rows+=ChatMessageEntity(next.record.answerMessageId,next.record.childSessionId,rows.size,"ASSISTANT",isStreaming=true)
            return next
        }
        override suspend fun paused(child: AgentTeamChild,value: Boolean) { ensureOwned(child) }
    }
    private class Runtime: AgentTeamToolRuntime {
        var config=AgentSettings()
        var invoked=0
        var beforeDispatch: suspend () -> Unit = {}
        var afterDispatch: suspend () -> Unit = {}
        var result=ToolRunOutput("known result")
        var edited: String?=null
        override fun settings()=config
        override suspend fun tools(call: AgentTeamCall)=AgentTeamTools(listOf(LlmToolSpec("file_read","read",buildJsonObject {})),setOf("file_read"))
        override suspend fun systemPrompt(call: AgentTeamCall,tools: AgentTeamTools)="system"
        override suspend fun invoke(call: AgentTeamCall,child: AgentTeamChild,tool: ToolCallInfo): AgentTeamToolExecution {
            beforeDispatch()
            val run=currentCoroutineContext()[TaskRunContext]!!
            if(!run.teamBudget.claimToolCall(config.teamMaxToolCallsPerRun)) throw AgentTeamBudgetExhausted()
            currentCoroutineContext()[AgentTeamDispatchContext]?.markStarted()
            invoked++;afterDispatch()
            return AgentTeamToolExecution(tool.copy(argumentsJson=edited ?: tool.argumentsJson),result)
        }
    }
    private fun call(mode: ToolCallingMode=ToolCallingMode.NATIVE)=AgentTeamCall(AgentTeamRecord(groupId="g",parentSessionId="p",
        parentMessageId="pm",parentRunId="run",childSessionId="child",answerMessageId="answer",role="worker",
        providerId="test",modelId="model",createdAt=0,mode="agent"),"folder",ProviderConfig("test",modelId="model",toolCallingMode=mode),"system","explicit task")
    private fun tool(id: String="t")=ToolCallInfo(id,"file_read","""{"path":"original"}""")
    private fun tools(vararg calls: ToolCallInfo)=flow { calls.forEach { emit(LlmStreamEvent.ToolCallReady(it)) };emit(LlmStreamEvent.Done("tool_calls")) }
    private fun answer(text: String="finished")=flowOf(LlmStreamEvent.TextDelta(text),LlmStreamEvent.Done())
    private suspend fun execute(store: Store,runtime: Runtime,call: AgentTeamCall=call(),
        response: (Int) -> Flow<LlmStreamEvent>): AgentTeamResult {
        val budget=AgentTeamRunBudget()
        return withContext(TaskRunContext(TaskPauseGate("run"),teamBudget=budget)+
            ModelRequestBudgetContext({budget.claimModelTurn(runtime.config.teamMaxModelTurnsPerRun)},{AgentTeamBudgetExhausted()})) {
            var turns=0
            AgentToolWorker(store,runtime,{ _,_,_ -> budgetedModelRequest { response(turns++) } }).run(call,30000)
        }
    }

    @Test fun nativeLoopRetainsIntermediateThinkingFullToolResultAndFinalAnswer() = runTest {
        val store=Store();val runtime=Runtime();val full="x".repeat(80000)+"TAIL  \n"
        runtime.result=ToolRunOutput(full)
        val result=execute(store,runtime) { n -> if(n==0) flow {
            emit(LlmStreamEvent.ThinkingDelta("original thinking"));emit(LlmStreamEvent.TextDelta("checking"))
            emit(LlmStreamEvent.ToolCallReady(tool()));emit(LlmStreamEvent.Done("tool_calls"))
        } else answer() }
        assertEquals(AgentTeamOutcome.COMPLETED,result.status);assertTrue(result.persisted)
        assertEquals(1,runtime.invoked);assertEquals(full,store.rows.single { it.role=="TOOL" }.content)
        assertEquals("original thinking",store.rows.first { it.role=="ASSISTANT" }.thinking)
        assertEquals("finished",store.rows.last().content)
    }
    @Test fun explicitClosedXmlCallExecutesInAgentMode() = runTest {
        val store=Store();val runtime=Runtime()
        val result=execute(store,runtime,call(ToolCallingMode.XML_JSON)) { n -> if(n==0) answer("""<tool_call>
{"name":"file_read","arguments":{"path":"input"}}
</tool_call>""") else answer() }
        assertEquals(1,runtime.invoked);assertEquals(AgentTeamOutcome.COMPLETED,result.status)
    }
    @Test fun fencedExampleAndReasoningCannotExecuteTools() = runTest {
        val store=Store();val runtime=Runtime()
        execute(store,runtime,call(ToolCallingMode.XML_JSON)) { flowOf(
            LlmStreamEvent.ThinkingDelta("<tool_call>{\"name\":\"file_read\",\"arguments\":{}}</tool_call>"),
            LlmStreamEvent.TextDelta("```xml\n<tool_call>{\"name\":\"file_read\",\"arguments\":{}}</tool_call>\n```"),LlmStreamEvent.Done()) }
        assertEquals(0,runtime.invoked)
    }
    @Test fun partialUpstreamResponseDoesNotDispatchReadyToolCalls() = runTest {
        val store=Store();val runtime=Runtime()
        val result=execute(store,runtime) { flowOf(LlmStreamEvent.TextDelta("partial"),LlmStreamEvent.ToolCallReady(tool()),LlmStreamEvent.Error("upstream",502)) }
        assertEquals(AgentTeamOutcome.FAILED,result.status);assertEquals(0,runtime.invoked)
        assertTrue(store.results.single().second.text.contains("Not dispatched"));assertEquals("partial",store.rows.first { it.role=="ASSISTANT" }.content)
    }
    @Test fun outputLimitDoesNotExecuteAPartialToolBatch() = runTest {
        val store=Store();val runtime=Runtime()
        val result=execute(store,runtime) { flowOf(LlmStreamEvent.ToolCallReady(tool()),LlmStreamEvent.Done("length")) }
        assertEquals(AgentTeamOutcome.OUTPUT_LIMIT,result.status);assertEquals(0,runtime.invoked)
    }
    @Test fun modelBudgetEndsTheLoopWithoutDeletingCompletedToolWork() = runTest {
        val store=Store();val runtime=Runtime();runtime.config=runtime.config.copy(teamMaxModelTurnsPerRun=1)
        val result=execute(store,runtime) { tools(tool()) }
        assertEquals(AgentTeamOutcome.BUDGET_LIMIT,result.status);assertEquals(1,runtime.invoked)
        assertEquals("known result",store.results.single().second.text)
    }
    @Test fun sharedToolBudgetDenialIsKnownNotDispatched() = runTest {
        val store=Store();val runtime=Runtime();runtime.config=runtime.config.copy(teamMaxToolCallsPerRun=1)
        val result=execute(store,runtime) { tools(tool("one"),tool("two")) }
        assertEquals(AgentTeamOutcome.BUDGET_LIMIT,result.status);assertEquals(1,runtime.invoked)
        assertTrue(store.results.last().second.text.contains("Not dispatched"))
    }
    @Test fun cancellationDuringActionRecordsUnknownOutcomeAndRetainsThinking() = runTest {
        val store=Store();val runtime=Runtime();runtime.afterDispatch={awaitCancellation()}
        val job=launch { execute(store,runtime) { flowOf(LlmStreamEvent.ThinkingDelta("retained"),LlmStreamEvent.ToolCallReady(tool()),LlmStreamEvent.Done("tool_calls")) } }
        runCurrent();job.cancelAndJoin()
        assertEquals(AgentTeamOutcome.STOPPED,store.status)
        assertTrue(store.results.single().second.text.contains("Outcome unknown"))
        assertEquals("retained",store.rows.first { it.role=="ASSISTANT" }.thinking)
    }
    @Test fun cancellationDuringApprovalIsNotDescribedAsAnExecutedAction() = runTest {
        val store=Store();val runtime=Runtime();runtime.beforeDispatch={awaitCancellation()}
        val job=launch { execute(store,runtime) { tools(tool()) } };runCurrent();job.cancelAndJoin()
        assertEquals(0,runtime.invoked);assertTrue(store.results.single().second.text.contains("Not dispatched"))
    }
    @Test fun stopImmediatelyAfterReturnedResultStillSavesKnownOutput() = runTest {
        val store=Store();val runtime=Runtime()
        runtime.afterDispatch={currentCoroutineContext().job.cancel()}
        val job=launch { execute(store,runtime) { tools(tool()) } };runCurrent();job.join()
        assertEquals("known result",store.results.single().second.text)
    }
    @Test fun resultCheckpointFailureStillFinishesLiveOwnership() = runTest {
        val store=Store();store.failResult=true;val runtime=Runtime()
        val result=execute(store,runtime) { tools(tool()) }
        assertFalse(result.persisted);assertTrue(store.finishCalled);assertEquals(AgentTeamOutcome.FAILED,result.status)
    }
    @Test fun invalidDuplicateCallIdsAreRetainedAsDataAndNeverDispatched() = runTest {
        val store=Store();val runtime=Runtime()
        val result=execute(store,runtime) { tools(tool(),tool()) }
        assertEquals(0,runtime.invoked);assertEquals(AgentTeamOutcome.FAILED,result.status)
        assertTrue(store.rows.first { it.role=="ASSISTANT" }.content.contains("Rejected tool-call payload"))
    }
    @Test fun ownerEditedArgumentsAreTheArgumentsSavedWithTheResult() = runTest {
        val store=Store();val runtime=Runtime();runtime.edited="""{"path":"edited"}"""
        execute(store,runtime) { n -> if(n==0) tools(tool()) else answer() }
        assertEquals(runtime.edited,store.results.single().first.argumentsJson)
    }
    @Test fun sourceFormatterPreservesLongTailAndTrailingWhitespace() {
        val original="z".repeat(50000)+"TAIL \n\t"
        assertEquals(original,ToolResultFormatter.forHistory("file_read",ToolRunOutput(original)))
        assertFalse(ToolResultFormatter.forModel("file_read",ToolRunOutput(original)).contains("TAIL"))
    }
    @Test fun concurrentClaimsCannotExceedTheSharedParentBudget() = runTest {
        val budget=AgentTeamRunBudget()
        val tools=(1..200).map { async(Dispatchers.Default) { budget.claimToolCall(60) } }.awaitAll()
        val models=(1..200).map { async(Dispatchers.Default) { budget.claimModelTurn(40) } }.awaitAll()
        assertEquals(60,tools.count { it });assertEquals(60,budget.toolCallsUsed)
        assertEquals(40,models.count { it });assertEquals(40,budget.modelTurnsUsed)
    }
    @Test fun metadataFromTheTextOnlyVersionDefaultsToReview() {
        val record=call().record.copy(mode="review")
        val raw=AgentTeamPolicy.json.encodeToJsonElement(record).jsonObject
        val old=JsonObject(raw.filterKeys { it!="mode" })
        assertEquals("review",AgentTeamPolicy.json.decodeFromJsonElement<AgentTeamRecord>(old).mode)
    }
    @Test fun reviewModeStillTreatsXmlAsTextAndDoesNotEnterTheAgentWorker() = runTest {
        val store=Store();var entered=false
        val runner=AgentTeamRunner(store,{ answer("<tool_call>{\"name\":\"file_read\",\"arguments\":{}}</tool_call>") },
            agentWorker={ _,_ -> entered=true;error("Not a tool worker") })
        val result=runner.run(listOf(call().copy(record=call().record.copy(mode="review"))),AgentTeamRunBudget(),8,{1},{true}).single()
        assertFalse(entered);assertEquals(AgentTeamOutcome.COMPLETED,result.status)
        assertTrue(result.transcript.text.startsWith("<tool_call>"))
    }
    @Test fun deletedChildDoesNotReachTheToolDispatcher() = runTest {
        val store=Store();val runtime=Runtime()
        val result=execute(store,runtime) { flow { emit(LlmStreamEvent.ToolCallReady(tool()));store.deleted=true;emit(LlmStreamEvent.Done("tool_calls")) } }
        assertEquals(AgentTeamOutcome.DELETED,result.status);assertFalse(result.persisted);assertEquals(0,runtime.invoked)
    }
    @Test fun newerOwnerRunSupersedesTheWorkerBeforeDispatch() = runTest {
        val store=Store();val runtime=Runtime()
        val result=execute(store,runtime) { flow { emit(LlmStreamEvent.ToolCallReady(tool()));store.superseded=true;emit(LlmStreamEvent.Done("tool_calls")) } }
        assertEquals(AgentTeamOutcome.SUPERSEDED,result.status);assertFalse(result.persisted);assertEquals(0,runtime.invoked)
    }
}
