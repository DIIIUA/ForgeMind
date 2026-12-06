package com.forgemind.app.data.config

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext

class ConfigurationWriteBlocked:IllegalStateException("Configuration recovery is pending")

/** A lease covers a semantic write, including compensation and dispatcher changes. */
class ConfigurationWriteGate(private val blocked:()->RuntimeException={ConfigurationWriteBlocked()}) {
    private val lock=Any()
    private val local=ThreadLocal<Any?>()
    private val leases=mutableSetOf<Any>()
    private var owner:String?=null
    private var permanentFreeze=false
    private var changed=CompletableDeferred<Unit>()
    private fun signal(){val previous=changed;changed=CompletableDeferred();previous.complete(Unit)}
    private fun inherited()=local.get()?.let{it in leases || it==owner}==true
    suspend fun <T> write(action:suspend ()->T):T {
        if(synchronized(lock){inherited()})return action()
        var token:Any?=null
        while(token==null) {
            val wait=synchronized(lock) {
                when {
                    owner==null->{token=Any().also{leases+=it};null}
                    permanentFreeze->throw blocked()
                    else->changed
                }
            }
            wait?.await()
        }
        return try{withContext(local.asContextElement(token)){action()}}
        finally{synchronized(lock){leases.remove(token);signal()}}
    }
    fun <T> writeNow(action:()->T):T {
        val token=synchronized(lock) {
            if(inherited())return action()
            if(owner!=null)throw blocked()
            Any().also{leases+=it}
        }
        val previous=local.get();local.set(token)
        return try{action()}finally{local.set(previous);synchronized(lock){leases.remove(token);signal()}}
    }
    /** Kept frozen after a failure. Only the recorded operation can resume or release it. */
    suspend fun freeze(id:String) {
        require(id.isNotBlank())
        var claimed=false
        try{while(true) {
            val wait=synchronized(lock) {
                check(local.get()?.let{it in leases}!=true){
                    "A shared configuration write cannot acquire an exclusive recovery lease"}
                check(owner==null || owner==id){"Another configuration recovery is pending"}
                if(owner==null){owner=id;claimed=true}
                if(leases.isEmpty())null else changed
            }
            if(wait==null)return
            wait.await()
        }}catch(error:Throwable){synchronized(lock){if(claimed && owner==id){owner=null;signal()}};throw error}
    }
    suspend fun <T> owned(id:String,action:suspend ()->T):T {
        synchronized(lock){check(owner==id && leases.isEmpty())}
        return withContext(local.asContextElement(id)){action()}
    }
    fun markPermanentFreeze(id:String)=synchronized(lock){check(owner==id && leases.isEmpty());permanentFreeze=true;signal()}
    fun release(id:String)=synchronized(lock){check(owner==id && leases.isEmpty());owner=null;permanentFreeze=false;signal()}
    fun handoff(previous:String,next:String)=synchronized(lock){require(next.isNotBlank());check(owner==previous && leases.isEmpty());owner=next}
    val frozen:Boolean get()=synchronized(lock){owner!=null}
    internal val currentOwner:String? get()=synchronized(lock){owner}
    internal fun requireOwnership()=synchronized(lock){check(owner!=null && local.get()==owner && leases.isEmpty()){
        "An owned configuration operation is required"}}
}
