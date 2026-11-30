package com.forgemind.app.data.sync

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

class HistorySyncBusy:IllegalStateException("History synchronization is busy")
class HistorySyncSuperseded:CancellationException("History synchronization selection changed")
class HistorySyncOutdated:IllegalStateException("History synchronization request is outdated")

/** Mutations close admission BEFORE cancellation, join all old work, then hold the same serial lease.
 * No lock is held while awaiting cancellation. New/queued runs cannot enter the cancel/change gap.
 */
class HistorySyncAdmission {
    private class Owner(val admission:HistorySyncAdmission):AbstractCoroutineContextElement(Key) {
        companion object Key:CoroutineContext.Key<Owner>
    }
    private val lock=Any()
    private val serial=Mutex()
    private var epoch=0L
    private var changing=0
    private var active:Job?=null
    fun requireCurrent(ticket:Long)=synchronized(lock) {
        if(ticket!=epoch || changing!=0)throw HistorySyncSuperseded()
    }
    suspend fun <T> run(action:suspend (Long)->T):T {
        val ticket=synchronized(lock) {
            if(changing!=0 || active!=null)throw HistorySyncBusy()
            epoch
        }
        return serial.withLock {
            currentCoroutineContext().ensureActive()
            var owned:Job?=null
            try {
                coroutineScope {
                    synchronized(lock) {
                        if(ticket!=epoch || changing!=0)throw HistorySyncSuperseded()
                        check(active==null)
                        owned=coroutineContext.job;active=owned
                    }
                    withContext(Owner(this@HistorySyncAdmission)){action(ticket)}
                }
            }finally{synchronized(lock){if(active===owned)active=null}}
        }
    }
    suspend fun <T> change(action:suspend ()->T):T {
        check(currentCoroutineContext()[Owner]?.admission!==this){"A running synchronization cannot change its own selection"}
        val (ticket,previous)=synchronized(lock) {
            epoch=Math.addExact(epoch,1);changing++;epoch to active
        }
        try {
            previous?.cancel(HistorySyncSuperseded());previous?.join()
            return serial.withLock {
                currentCoroutineContext().ensureActive()
                synchronized(lock){if(ticket!=epoch)throw HistorySyncSuperseded()}
                action()
            }
        }finally{synchronized(lock){changing--;check(changing>=0)}}
    }
    /** Synchronous storage-failure path. Cleanup remains owned by run and is awaited by any later change. */
    fun invalidate() {
        val previous=synchronized(lock){epoch=Math.addExact(epoch,1);active}
        previous?.cancel(HistorySyncSuperseded())
    }
}
