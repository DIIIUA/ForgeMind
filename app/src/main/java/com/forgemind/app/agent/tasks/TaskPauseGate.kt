package com.forgemind.app.agent.tasks

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

class TaskRunContext(val gate: TaskPauseGate, val streamingSpeech: Boolean = false,
    val teamBudget: com.forgemind.app.agent.team.AgentTeamRunBudget = com.forgemind.app.agent.team.AgentTeamRunBudget(),
    val speechSettings: com.forgemind.app.data.model.VoiceSettings? = null,
    val onSpeechStarted: ((Long) -> Unit)? = null) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<TaskRunContext>
}

enum class TaskPauseState { IDLE, REQUESTED, PAUSED }

/** Cooperative boundaries never cancel an in-flight paid response or replay a tool. */
class TaskPauseGate(val runId: String, private val onState: (TaskPauseState) -> Unit = {}) {
    private val lock = Any()
    private val _state = MutableStateFlow(TaskPauseState.IDLE)
    val state = _state.asStateFlow()
    private var waiter: CompletableDeferred<Unit>? = null
    private fun set(value: TaskPauseState) { _state.value = value; onState(value) }
    fun request() = synchronized(lock) {
        if (_state.value == TaskPauseState.IDLE) set(TaskPauseState.REQUESTED)
    }
    fun resume() = synchronized(lock) {
        set(TaskPauseState.IDLE)
        val signal=waiter;waiter=null
        signal?.complete(Unit)
    }
    fun shouldSkipPendingTool() = _state.value != TaskPauseState.IDLE

    /** An approval can be abandoned without parking before earlier batch results are durable. */
    suspend fun <T> awaitDecisionOrPause(decision: Deferred<T>, skipped: () -> T): T {
        if (shouldSkipPendingTool()) return skipped()
        return coroutineScope {
            val pause = async { state.first { it != TaskPauseState.IDLE } }
            try { select {
                decision.onAwait { it }
                pause.onAwait { skipped() }
            } } finally { pause.cancel() }
        }
    }
    suspend fun boundary(onPaused: suspend () -> Unit, onResumed: suspend () -> Unit) {
        while (true) {
        val signal = synchronized(lock) {
            if (_state.value == TaskPauseState.IDLE) null
            else (waiter ?: CompletableDeferred<Unit>().also { waiter=it }).also { set(TaskPauseState.PAUSED) }
        } ?: return
        // One cancelled participant must not resume or detach other child/script waiters.
        // Only the owner resume() releases the shared boundary.
        onPaused()
        signal.await()
        currentCoroutineContext().ensureActive()
        onResumed()
        }
    }
}
