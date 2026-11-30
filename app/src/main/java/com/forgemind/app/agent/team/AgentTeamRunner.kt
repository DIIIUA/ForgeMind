package com.forgemind.app.agent.team

import com.forgemind.app.llm.LlmStreamEvent
import com.forgemind.app.llm.ModelRequestBudgetContext
import com.forgemind.app.llm.RequestSessionContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One bounded scheduler for inert text reviews and explicitly selected tool-using workers. */
class AgentTeamRunner(private val store: AgentTeamStore,
    private val stream: (AgentTeamCall) -> Flow<LlmStreamEvent>,
    private val clock: () -> Long = System::currentTimeMillis,
    private val agentWorker: (suspend (AgentTeamCall,Long) -> AgentTeamResult)? = null) {
    suspend fun run(calls: List<AgentTeamCall>, budget: AgentTeamRunBudget,
        maxJobs: Int, parallelism: () -> Int, mayStart: () -> Boolean,
        timeoutMs: Long = 180_000L,maxModelTurns: Int = 40,
        beforeStart: suspend () -> Unit = {},modelTurnLimit: () -> Int = { maxModelTurns }): List<AgentTeamResult> = supervisorScope {
        require(calls.size in 1..AgentTeamPolicy.MAX_BATCH)
        budget.claim(calls.size,maxJobs)
        calls.map { call -> async {
            beforeStart()
            budget.withSlot(parallelism,mayStart) {
                beforeStart()
                if(call.record.mode=="agent" || call.groupRevision!=null) withContext(RequestSessionContext(call.record.childSessionId)+
                    ModelRequestBudgetContext({budget.claimModelTurn(modelTurnLimit())},{AgentTeamBudgetExhausted()})) {
                    agentWorker?.invoke(call,timeoutMs.coerceIn(1000,600000))
                        ?: AgentTeamResult(call.record.role,null,AgentTeamOutcome.FAILED,error="Tool-worker runtime unavailable")
                }
                else if(!budget.claimModelTurn(modelTurnLimit())) AgentTeamResult(call.record.role,null,AgentTeamOutcome.BUDGET_LIMIT,
                    error="Shared model-request budget exhausted; no request started")
                else runOne(call,timeoutMs.coerceIn(1000,600000))
            }
                ?: AgentTeamResult(call.record.role,null,AgentTeamOutcome.SKIPPED,
                    error="Not started: parent paused; no model request was sent")
        } }.awaitAll()
    }

    private suspend fun runOne(call: AgentTeamCall, timeoutMs: Long): AgentTeamResult {
        var child: AgentTeamChild? = null
        val text = StringBuilder(); val thinking = StringBuilder()
        var inputTokens = 0; var outputTokens = 0; var finishReason: String? = null
        var status = AgentTeamOutcome.FAILED; var error: String? = null; var saved = false
        var lastCheckpoint = clock()
        val drafts=com.forgemind.app.agent.StreamToolDrafts()
        fun snapshot(interrupted:Boolean=true) = AgentTeamTranscript(text.toString(),thinking.toString(),inputTokens,outputTokens,finishReason,drafts.cardsJson(interrupted=interrupted))
        try {
            currentCoroutineContext().ensureActive()
            val owner = store.create(call)
            child = owner
            val completed = withTimeoutOrNull(timeoutMs) {
                stream(call).collect { event ->
                    currentCoroutineContext().ensureActive()
                    when (event) {
                        is LlmStreamEvent.TextDelta -> text.append(event.text)
                        is LlmStreamEvent.ThinkingDelta -> thinking.append(event.text)
                        is LlmStreamEvent.Usage -> { inputTokens=event.promptTokens.coerceAtLeast(0); outputTokens=event.completionTokens.coerceAtLeast(0) }
                        is LlmStreamEvent.Done -> finishReason=event.finishReason
                        is LlmStreamEvent.Error -> throw AgentTeamWorkerFailure("Provider request failed${event.httpCode?.let { " (HTTP $it)" }.orEmpty()}: " +
                            AgentTeamPolicy.errorDetail(event.message,call.config))
                        is LlmStreamEvent.ToolCallDraft -> drafts.accept(event)
                        is LlmStreamEvent.ToolCallReady -> {
                            drafts.accept(LlmStreamEvent.ToolCallDraft(event.draftKey ?: event.toolCall.id,event.toolCall.id,event.toolCall.name,event.toolCall.argumentsJson,true))
                            throw AgentTeamWorkerFailure("Worker requested a tool; no tool was executed. The coordinator must perform external actions.")
                        }
                        is LlmStreamEvent.ImageGenerated -> {
                            drafts.receivedArtifact("image",event.dataOrUrl,event.mimeType)
                            throw AgentTeamWorkerFailure("Choose a text model for review/compare workers; received image data was retained")
                        }
                        is LlmStreamEvent.StatusNote -> Unit
                    }
                    if (clock()-lastCheckpoint >= 500L) { store.checkpoint(owner,snapshot(false)); lastCheckpoint=clock() }
                }
                if(drafts.hasDrafts()) throw AgentTeamWorkerFailure("Incomplete tool draft retained; no tool was executed")
                true
            }
            status = when {
                completed == null -> AgentTeamOutcome.TIMED_OUT
                text.isBlank() || finishReason == null -> AgentTeamOutcome.FAILED
                finishReason?.lowercase() in setOf("length","max_tokens") -> AgentTeamOutcome.OUTPUT_LIMIT
                finishReason?.lowercase() !in setOf("stop","end_turn","stop_sequence","completed") -> AgentTeamOutcome.INCOMPLETE
                else -> AgentTeamOutcome.COMPLETED
            }
            error = when (status) {
                AgentTeamOutcome.TIMED_OUT -> "Worker timed out; partial answer and thinking were kept"
                AgentTeamOutcome.OUTPUT_LIMIT -> "Model output limit reached; partial answer was kept, completion is not claimed"
                AgentTeamOutcome.INCOMPLETE -> "Model stopped for a non-completion reason; inspect finish_reason; partial text was kept"
                AgentTeamOutcome.FAILED -> if (text.isBlank()) "The model returned no text answer; stored thinking remains readable"
                    else "Stream ended without a completion event; partial output was kept"
                else -> null
            }
        } catch (cancelled: CancellationException) {
            status=AgentTeamOutcome.STOPPED; error="Stopped with parent; partial answer and thinking were kept"
            throw cancelled
        } catch (deleted: AgentTeamChatDeleted) {
            status=AgentTeamOutcome.DELETED; error="Child chat was deleted; it was not recreated"
        } catch (superseded: AgentTeamSuperseded) {
            status=AgentTeamOutcome.SUPERSEDED; error="A new owner run superseded this worker"
        } catch (failure: Exception) {
            status=AgentTeamOutcome.FAILED
            // Network exception messages can contain URLs or credentials. Keep their detail in diagnostics.
            error=if (failure is AgentTeamWorkerFailure) failure.message else "Worker failed (${failure.javaClass.simpleName})"
        } finally {
            val owner = child
            if (owner != null) {
                withContext(NonCancellable) {
                    try {
                        store.finish(owner,status,snapshot(),error)
                        saved=true
                    } catch (deleted: AgentTeamChatDeleted) {
                        status=AgentTeamOutcome.DELETED
                        error="Child chat was deleted; it was not recreated"
                    } catch (superseded: AgentTeamSuperseded) {
                        status=AgentTeamOutcome.SUPERSEDED
                        error="A new owner run superseded this worker; the newer run was not changed"
                    } catch (saveFailure: Exception) {
                        status=AgentTeamOutcome.FAILED
                        error="Final database checkpoint failed; result is not confirmed saved"
                    }
                }
            }
        }
        return AgentTeamResult(call.record.role,child?.record?.childSessionId,status,
            if (status==AgentTeamOutcome.DELETED) AgentTeamTranscript() else snapshot(),error,saved)
    }
}
