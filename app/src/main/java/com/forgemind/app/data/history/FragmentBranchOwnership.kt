package com.forgemind.app.data.history

import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class FragmentBranchRequest(val id:String,val sessionId:String,val messageId:String,
    val text:String,val revision:Long)
data class FragmentBranchClaim(val request:FragmentBranchRequest,val text:String)

/** A dialog and its asynchronous completion belong to one navigation/selection intent. */
class FragmentBranchOwnership {
    private val lock=Any()
    private var owner:String?=null
    private var revision=0L
    private val mutablePending=MutableStateFlow<FragmentBranchRequest?>(null)
    val pending=mutablePending.asStateFlow()

    fun select(sessionId:String?)=synchronized(lock) {
        if(owner!=sessionId) {owner=sessionId;revision++;mutablePending.value=null}
    }
    fun prepare(sessionId:String,messageId:String,text:String)=synchronized(lock) {
        if(owner!=sessionId || messageId.isBlank() || text.isBlank()) return@synchronized
        revision++
        mutablePending.value=FragmentBranchRequest(UUID.randomUUID().toString(),sessionId,messageId,text,revision)
    }
    fun dismiss(request:FragmentBranchRequest)=synchronized(lock) {
        mutablePending.compareAndSet(request,null)
    }
    fun claim(request:FragmentBranchRequest,text:String):FragmentBranchClaim?=synchronized(lock) {
        if(text.isBlank() || owner!=request.sessionId || revision!=request.revision ||
            !mutablePending.compareAndSet(request,null)) null
        else FragmentBranchClaim(request,text)
    }
    fun maySelect(claim:FragmentBranchClaim):Boolean=synchronized(lock) {
        owner==claim.request.sessionId && revision==claim.request.revision && mutablePending.value==null
    }
}
