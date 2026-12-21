package com.forgemind.app.agent

import com.forgemind.app.data.model.PendingApproval
import com.forgemind.app.agent.codemode.CodeModeApprovalTracker
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/** Owns the existing approval state and waiters. It does not decide permissions or approve actions. */
class ApprovalLifecycle<D : Any>(private val lock:Any,private val waitLimitMs:Long=PendingApproval.DEFAULT_MAX_APPROVAL_WAIT_MS,
    private val clockMs:()->Long={System.currentTimeMillis()},private val record:(PendingApproval,String)->Unit={_,_->}) {
    val pending=MutableStateFlow<List<PendingApproval>>(emptyList())
    val waiters=ConcurrentHashMap<String,CompletableDeferred<D>>()
    val jobs=ConcurrentHashMap<String,Job>()
    private val expiryReasons=ConcurrentHashMap<String,String>()
    suspend fun register(p:PendingApproval,waiter:CompletableDeferred<D>,checkRun:()->Unit={}):PendingApproval {
        val tracker=currentCoroutineContext()[CodeModeApprovalTracker]
        currentCoroutineContext().ensureActive()
        return synchronized(lock) {
            checkRun();waiters[p.id]=waiter
            tracker?.register(p.id,p.toolName) {reason ->
                synchronized(lock) {
                    expiryReasons[p.id]=reason
                    waiters.remove(p.id)?.cancel(CancellationException("Approval expired"))
                    jobs.remove(p.id)?.cancel();pending.update {list->list.filterNot {it.id==p.id}}
                }
            }
            val posted=p.copy(expiresAtMs=tracker?.deadlineFor(p.id) ?: (p.requestedAtMs+waitLimitMs.coerceAtLeast(1)))
            record(posted,"requested");pending.update {it+posted};posted
        }
    }
    /** Check the absolute deadline even if the timeout coroutine has not run yet. */
    fun complete(id:String,onExpired:()->D,decision:()->D):Boolean = synchronized(lock) {
        val p=pending.value.firstOrNull {it.id==id} ?: return@synchronized false
        val waiter=waiters.remove(id) ?: return@synchronized false
        try {
            if(waiter.isCompleted) false else waiter.complete(if(clockMs()>=p.expiresAtMs) onExpired() else decision())
        } catch(failure:Throwable) {waiter.completeExceptionally(failure);throw failure}
        finally {jobs.remove(id)?.cancel();pending.update {list->list.filterNot {it.id==id}}}
    }
    suspend fun await(p:PendingApproval,wait:suspend()->D,onTimeout:()->D,outcome:(D)->String):D {
        val tracker=currentCoroutineContext()[CodeModeApprovalTracker]
        try {
            val result=if(tracker!=null) wait() else withTimeoutOrNull((p.expiresAtMs-clockMs()).coerceAtLeast(1)) {wait()}
                ?: synchronized(lock) {
                    waiters.remove(p.id)?.cancel(CancellationException("Owner approval deadline expired"))
                    jobs.remove(p.id)?.cancel();pending.update {list->list.filterNot {it.id==p.id}}
                    onTimeout()
                }
            record(p,outcome(result));return result
        } catch(cancelled:CancellationException) {
            record(p,if(expiryReasons[p.id]=="expired_on_approval_timeout") "expired" else "cancelled")
            throw cancelled
        } catch(failure:Throwable) {record(p,"failed");throw failure}
        finally {
            synchronized(lock) {
                waiters.remove(p.id);jobs.remove(p.id)?.cancel();pending.update {list->list.filterNot {it.id==p.id}}
            }
            tracker?.unregister(p.id);expiryReasons.remove(p.id)
        }
    }
}
