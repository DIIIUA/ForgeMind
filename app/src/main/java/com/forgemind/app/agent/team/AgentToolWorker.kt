package com.forgemind.app.agent.team

import com.forgemind.app.agent.*
import com.forgemind.app.agent.tasks.TaskRunContext
import com.forgemind.app.agent.tasks.TaskPhase
import com.forgemind.app.data.model.*
import com.forgemind.app.llm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect

class AgentTeamBudgetExhausted : IllegalStateException("Shared team execution budget exhausted; no further action was started")

/** Tool-using workers retain every turn. The parent supplies the permission-aware dispatcher. */
class AgentToolWorker(private val store: AgentTeamToolStore,private val runtime: AgentTeamToolRuntime,
    private val stream: (AgentTeamCall,List<LlmWireMessage>,List<LlmToolSpec>) -> Flow<LlmStreamEvent>,
    private val clock: () -> Long = System::currentTimeMillis) {
    suspend fun run(call: AgentTeamCall,timeoutMs: Long): AgentTeamResult {
        val run=currentCoroutineContext()[TaskRunContext] ?: error("Missing parent run")
        check(currentCoroutineContext()[ModelRequestBudgetContext]!=null) { "Missing shared model budget" }
        var child: AgentTeamChild?=null
        var transcript=AgentTeamTranscript()
        var status=AgentTeamOutcome.FAILED
        var error: String?=null
        var persisted=false
        var calls=listOf<ToolCallInfo>()
        var prepared=false
        val started=java.util.concurrent.ConcurrentHashMap.newKeySet<String>();val stored=mutableSetOf<String>()
        try {
            child=store.create(call)
            val completed=withTimeoutOrNull(timeoutMs) {
                while(true) {
                    val owner=child!!
                    store.ensureOwned(owner)
                    run.gate.boundary(onPaused={store.paused(owner,true)},onResumed={store.paused(owner,false)})
                    currentCoroutineContext().ensureActive()
                    val settings=runtime.settings()
                    if(call.record.mode=="agent" && !settings.enableTools) throw AgentTeamWorkerFailure("Tools were disabled by the owner; no further action dispatched")
                    store.phase(owner,TaskPhase.MODEL)
                    val tools=if(call.record.mode=="agent") runtime.tools(call) else AgentTeamTools(emptyList(),emptySet())
                    val messages=runtime.request(call,owner,tools) { store.history(owner) }
                    store.ensureOwned(owner)
                    val text=StringBuilder();val thinking=StringBuilder();val ready=mutableListOf<ToolCallInfo>()
                    val drafts=StreamToolDrafts()
                    var input=0;var output=0;var finish: String?=null;var lastFlush=clock()
                    calls=emptyList();prepared=false;started.clear();stored.clear()
                    fun snapshot(interrupted:Boolean=true)=AgentTeamTranscript(text.toString(),thinking.toString(),input,output,finish,drafts.cardsJson(interrupted=interrupted))
                    try { stream(call.copy(record=owner.record),messages,tools.offered).collect { event ->
                        currentCoroutineContext().ensureActive()
                        when(event) {
                            is LlmStreamEvent.TextDelta -> text.append(event.text)
                            is LlmStreamEvent.ThinkingDelta -> thinking.append(event.text)
                            is LlmStreamEvent.ToolCallDraft -> drafts.accept(event)
                            is LlmStreamEvent.ToolCallReady -> {
                                drafts.completed(event)
                                // Retain the original batch so its duplicate-ID validator rejects it atomically.
                                ready+=event.toolCall
                                calls=ready.toList()
                            }
                            is LlmStreamEvent.Usage -> { input=event.promptTokens.coerceAtLeast(0);output=event.completionTokens.coerceAtLeast(0) }
                            is LlmStreamEvent.Done -> finish=event.finishReason
                            is LlmStreamEvent.Error -> throw AgentTeamWorkerFailure("Provider failed${event.httpCode?.let { " (HTTP $it)" }.orEmpty()}: "+
                                AgentTeamPolicy.errorDetail(event.message,call.config))
                            is LlmStreamEvent.ImageGenerated -> {
                                drafts.receivedArtifact("image",event.dataOrUrl,event.mimeType)
                                throw AgentTeamWorkerFailure("Choose a text/tool model for this worker; received image data was retained")
                            }
                            is LlmStreamEvent.StatusNote -> Unit
                        }
                        transcript=snapshot(false)
                        if(clock()-lastFlush>=500) { store.ensureOwned(owner);store.checkpoint(owner,transcript);lastFlush=clock() }
                    } } finally { transcript=snapshot() }
                    if(drafts.hasDrafts()) throw AgentTeamWorkerFailure("Incomplete tool draft retained; no action dispatched")
                    if(ready.isEmpty() && call.record.mode=="agent" && call.config.toolCallingMode!=ToolCallingMode.NATIVE) {
                        val parsed=TextToolProtocol.parse(transcript.text,tools.knownNames,
                            allowLegacy=call.config.toolCallingMode==ToolCallingMode.AUTO)
                        calls=parsed.toolCalls
                        // Original protocol text is retained in this turn; the next request uses native
                        // tool-call metadata, so the XML must not be emitted a second time as a command.
                    }
                    if(finish==null) { status=AgentTeamOutcome.INCOMPLETE;error="Stream ended without completion; no tools were dispatched";break }
                    if(finish!!.lowercase() in setOf("length","max_tokens")) {
                        status=AgentTeamOutcome.OUTPUT_LIMIT;error="Output limit reached; partial response retained; no tools dispatched";break
                    }
                    if(finish!!.lowercase() !in setOf("stop","end_turn","stop_sequence","completed","tool_calls","function_call")) {
                        status=AgentTeamOutcome.INCOMPLETE;error="Non-completion finish reason; no tools dispatched";break
                    }
                    if(calls.isEmpty()) {
                        status=if(transcript.text.isNotBlank()) AgentTeamOutcome.COMPLETED else AgentTeamOutcome.INCOMPLETE
                        error=if(status==AgentTeamOutcome.COMPLETED) null else "No visible final answer; thinking retained"
                        break
                    }
                    if(call.record.mode!="agent") {
                        status=AgentTeamOutcome.INCOMPLETE;error="This group participant is text-only; no tool was executed"
                        break
                    }
                    if(calls.size>100 || calls.any { it.id.isBlank() } || calls.map { it.id }.distinct().size!=calls.size) {
                        transcript=transcript.copy(text=transcript.text+"\n\n[Rejected tool-call payload; no action dispatched]\n"+
                            AgentTeamPolicy.json.encodeToString(kotlinx.serialization.builtins.ListSerializer(ToolCallInfo.serializer()),calls))
                        calls=emptyList()
                        throw AgentTeamWorkerFailure("Invalid or excessive tool-call batch; original payload retained as data")
                    }
                    store.prepareTools(owner,transcript,calls);prepared=true
                    store.phase(owner,TaskPhase.TOOLS)
                    for(tool in calls) {
                        store.ensureOwned(owner)
                        run.gate.boundary(onPaused={store.paused(owner,true)},onResumed={store.paused(owner,false)})
                        currentCoroutineContext().ensureActive()
                        withContext(AgentTeamDispatchContext { started+=tool.id }) {
                            val executed=if(tool.name !in tools.knownNames || tool.name=="agent_team")
                                AgentTeamToolExecution(tool,ToolRunOutput("Tool unavailable to this worker; recursive delegation is not enabled",isError=true))
                            else runtime.invoke(call,owner,tool)
                            // Persist before leaving the cancellable context: withContext may otherwise
                            // discard an already returned result when Stop races its return boundary.
                            withContext(NonCancellable) { store.saveToolResult(owner,executed.call,executed.output);stored+=tool.id }
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    child=store.nextAnswer(owner)
                    transcript=AgentTeamTranscript();calls=emptyList();prepared=false;started.clear();stored.clear()
                }
                true
            }
            if(completed==null) { status=AgentTeamOutcome.TIMED_OUT;error="Worker timeout; saved turns and tool outcomes retained" }
        } catch(cancelled: CancellationException) {
            status=AgentTeamOutcome.STOPPED;error="Stopped with parent; received output and known results retained"
            throw cancelled
        } catch(deleted: AgentTeamChatDeleted) { status=AgentTeamOutcome.DELETED;error=deleted.message } catch(superseded: AgentTeamSuperseded) { status=AgentTeamOutcome.SUPERSEDED;error=superseded.message } catch(limit: AgentTeamBudgetExhausted) { status=AgentTeamOutcome.BUDGET_LIMIT;error=limit.message } catch(failure: Exception) {
            status=AgentTeamOutcome.FAILED
            error=if(failure is AgentTeamWorkerFailure) failure.message else "Worker failed (${failure.javaClass.simpleName}); originals retained"
        } finally {
            val owner=child
            if(owner!=null) withContext(NonCancellable) {
                var outcomesSaved=true
                try {
                    if(calls.isNotEmpty()) {
                        if(!prepared) store.prepareTools(owner,transcript,calls)
                        for(tool in calls.filter { it.id !in stored }) store.saveToolResult(owner,tool,ToolRunOutput(
                            if(tool.id in started) "Outcome unknown after interruption. Inspect actual state before retrying. Owner permissions remain unchanged."
                            else "Not dispatched: the worker stopped before this action. No action was executed.",isError=true))
                    }
                } catch(deleted: AgentTeamChatDeleted) { outcomesSaved=false;status=AgentTeamOutcome.DELETED;error="Child deleted; not recreated" } catch(superseded: AgentTeamSuperseded) { outcomesSaved=false;status=AgentTeamOutcome.SUPERSEDED;error="Owner superseded this worker; newer run preserved" } catch(failure: Exception) { outcomesSaved=false;status=AgentTeamOutcome.FAILED;error="Tool outcome checkpoint failed; persistence is not confirmed" }
                // Finish releases live ownership even if a preceding result checkpoint failed.
                try { store.finish(owner,status,transcript,error);persisted=outcomesSaved } catch(deleted: AgentTeamChatDeleted) { status=AgentTeamOutcome.DELETED;error="Child deleted; not recreated" } catch(superseded: AgentTeamSuperseded) { status=AgentTeamOutcome.SUPERSEDED;error="Owner superseded this worker; newer run preserved" } catch(failure: Exception) { status=AgentTeamOutcome.FAILED;error="Final checkpoint failed; persistence is not confirmed" }
            }
        }
        return AgentTeamResult(call.record.role,child?.record?.childSessionId,status,
            if(status==AgentTeamOutcome.DELETED) AgentTeamTranscript() else transcript,error,persisted)
    }
}
