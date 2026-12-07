package com.forgemind.app.agent.codemode

import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

data class ExpiredCodeModeApproval(
    val approvalId: String,
    val toolName: String,
    val status: String = "expired_on_timeout"
)

/**
 * CoroutineContext element scoped to a single `codemode_execute` invocation.
 * Tracks every inner tool [com.forgemind.app.data.model.PendingApproval] currently waiting on
 * owner confirmation so that a Code Mode timeout atomically cancels and removes all pending
 * approvals (guaranteeing a late tap can never trigger a hidden mutation) and reports structured
 * timeout diagnostics back to the model.
 */
class CodeModeApprovalTracker : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CodeModeApprovalTracker>

    private data class ActiveApproval(
        val approvalId: String,
        val toolName: String,
        val onExpire: (reason: String) -> Unit
    )

    private val active = ConcurrentHashMap<String, ActiveApproval>()
    private val expiredLock = Any()
    private val expired = mutableListOf<ExpiredCodeModeApproval>()

    fun register(approvalId: String, toolName: String, onExpire: (reason: String) -> Unit) {
        active[approvalId] = ActiveApproval(approvalId, toolName, onExpire)
    }

    fun unregister(approvalId: String) {
        active.remove(approvalId)
    }

    /**
     * Atomically cancels and clears all currently pending approvals associated with this Code Mode
     * execution. Idempotent: calling multiple times returns the accumulated list of expired items.
     */
    fun expireAllPending(reason: String = "expired_on_timeout"): List<ExpiredCodeModeApproval> {
        val snapshot = active.keys.toList()
        for (id in snapshot) {
            val entry = active.remove(id) ?: continue
            runCatching { entry.onExpire(reason) }
            synchronized(expiredLock) {
                if (expired.none { it.approvalId == entry.approvalId }) {
                    expired.add(
                        ExpiredCodeModeApproval(
                            approvalId = entry.approvalId,
                            toolName = entry.toolName,
                            status = reason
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
}
