package com.forgemind.app.agent.codemode

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

data class ExpiredCodeModeApproval(
    val approvalId: String,
    val toolName: String,
    val status: String = "expired_on_timeout",
    val registeredAtMs: Long = 0L,
    val expiresAtMs: Long = 0L
)

/**
 * CoroutineContext element scoped to a single `codemode_execute` invocation.
 * Tracks every inner tool [com.forgemind.app.data.model.PendingApproval] currently waiting on
 * owner confirmation so that:
 * 1. Human review time is accounted separately from the JS script execution timeout budget.
 * 2. When either the execution budget or the separate approval wait ceiling expires, every
 *    pending approval is atomically cancelled and removed (guaranteeing a late tap can never
 *    trigger a hidden mutation) with full structured diagnostics (`approval_id`, `expires_at_ms`,
 *    `approval_wait_ms`).
 */
class CodeModeApprovalTracker(
    val maxApprovalWaitMs: Long = DEFAULT_MAX_APPROVAL_WAIT_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CodeModeApprovalTracker> {
        const val DEFAULT_MAX_APPROVAL_WAIT_MS = com.forgemind.app.data.model.PendingApproval.DEFAULT_MAX_APPROVAL_WAIT_MS
    }

    private data class ActiveApproval(
        val approvalId: String,
        val toolName: String,
        val registeredAtMs: Long,
        val expiresAtMs: Long,
        val onExpire: (reason: String) -> Unit
    )

    private val active = ConcurrentHashMap<String, ActiveApproval>()
    private val timingLock = Any()
    private var waitStartedAtMs: Long? = null
    private var accumulatedWaitMs: Long = 0L

    private val expiredLock = Any()
    private val expired = mutableListOf<ExpiredCodeModeApproval>()

    fun register(approvalId: String, toolName: String, onExpire: (reason: String) -> Unit) {
        val now = clockMs()
        val remainingApprovalBudget = (maxApprovalWaitMs - totalApprovalWaitMs()).coerceAtLeast(1_000L)
        val entry = ActiveApproval(
            approvalId = approvalId,
            toolName = toolName,
            registeredAtMs = now,
            expiresAtMs = now + remainingApprovalBudget,
            onExpire = onExpire
        )
        synchronized(timingLock) {
            val wasEmpty = active.isEmpty()
            active[approvalId] = entry
            if (wasEmpty && waitStartedAtMs == null) {
                waitStartedAtMs = now
            }
        }
    }

    fun deadlineFor(approvalId: String): Long? = active[approvalId]?.expiresAtMs

    fun unregister(approvalId: String) {
        val now = clockMs()
        synchronized(timingLock) {
            active.remove(approvalId)
            if (active.isEmpty()) {
                val started = waitStartedAtMs
                if (started != null) {
                    accumulatedWaitMs += (now - started).coerceAtLeast(0L)
                    waitStartedAtMs = null
                }
            }
        }
    }

    fun isWaitingForApproval(): Boolean = synchronized(timingLock) { active.isNotEmpty() }

    fun totalApprovalWaitMs(): Long = synchronized(timingLock) {
        val live = waitStartedAtMs?.let { (clockMs() - it).coerceAtLeast(0L) } ?: 0L
        accumulatedWaitMs + live
    }

    /**
     * Atomically cancels and clears all currently pending approvals associated with this Code Mode
     * execution. Idempotent: calling multiple times returns the accumulated list of expired items.
     */
    fun expireAllPending(reason: String = "expired_on_timeout"): List<ExpiredCodeModeApproval> {
        val now = clockMs()
        val removed = mutableListOf<ActiveApproval>()
        synchronized(timingLock) {
            val snapshot = active.keys.toList()
            for (id in snapshot) {
                active.remove(id)?.let { removed += it }
            }
            val started = waitStartedAtMs
            if (started != null) {
                accumulatedWaitMs += (now - started).coerceAtLeast(0L)
                waitStartedAtMs = null
            }
        }
        for (entry in removed) {
            runCatching { entry.onExpire(reason) }
            synchronized(expiredLock) {
                if (expired.none { it.approvalId == entry.approvalId }) {
                    expired.add(
                        ExpiredCodeModeApproval(
                            approvalId = entry.approvalId,
                            toolName = entry.toolName,
                            status = reason,
                            registeredAtMs = entry.registeredAtMs,
                            expiresAtMs = entry.expiresAtMs
                        )
                    )
                }
            }
        }
        return expiredSnapshot()
    }

    fun expiredSnapshot(): List<ExpiredCodeModeApproval> = synchronized(expiredLock) {
        expired.toList()
    }

    /**
     * Awaits [deferred] while pausing the [executionBudgetMs] countdown whenever an owner approval
     * is currently pending, enforcing [maxApprovalWaitMs] independently for human confirmation wait.
     */
    suspend fun <T> awaitWithSeparateBudgets(
        deferred: CompletableDeferred<T>,
        executionBudgetMs: Long,
        tickMs: Long = 50L
    ): T = coroutineScope {
        val safeExecBudget = executionBudgetMs.coerceAtLeast(50L)
        val safeApprovalBudget = maxApprovalWaitMs.coerceAtLeast(50L)
        var execElapsedMs = 0L
        var lastTickMs = clockMs()

        val watchdog = launch {
            while (!deferred.isCompleted) {
                delay(tickMs.coerceIn(10L, 250L))
                val now = clockMs()
                val delta = (now - lastTickMs).coerceAtLeast(0L)
                lastTickMs = now
                if (isWaitingForApproval()) {
                    if (totalApprovalWaitMs() >= safeApprovalBudget) {
                        expireAllPending("expired_on_approval_timeout")
                        deferred.cancel(ApprovalWaitTimeoutException(safeApprovalBudget))
                        return@launch
                    }
                } else {
                    execElapsedMs += delta
                    if (execElapsedMs >= safeExecBudget) {
                        expireAllPending("expired_on_timeout")
                        deferred.cancel(ExecutionBudgetTimeoutException(safeExecBudget))
                        return@launch
                    }
                }
            }
        }
        try {
            deferred.await()
        } finally {
            watchdog.cancel()
        }
    }
}

class ApprovalWaitTimeoutException(val waitLimitMs: Long) :
    kotlinx.coroutines.CancellationException("Code Mode approval wait timed out after ${waitLimitMs / 1000}s.")

class ExecutionBudgetTimeoutException(val budgetMs: Long) :
    kotlinx.coroutines.CancellationException("Code Mode execution timed out after ${budgetMs / 1000}s.")
