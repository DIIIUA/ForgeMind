package com.forgemind.app.data.credentials

import android.content.Context
import com.forgemind.app.data.config.AndroidConfigurationStore
import com.forgemind.app.data.config.ConfigurationBinding
import com.forgemind.app.data.config.ConfigurationJournalFiles
import com.forgemind.app.data.recovery.DatabaseRecoveryManager
import com.forgemind.app.data.recovery.StoragePhase
import com.forgemind.app.data.recovery.StorageProblem
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.OutputStream
import java.util.UUID

data class ProtectedStoreRecoveryStatus(val pending:Boolean=false,val retained:Boolean=false,val unavailable:Boolean=false)
/** Application-owned, non-cancellable publication; no model command or chat object is constructed. */
class ProtectedStoreRecoveryManager(private val context:Context,private val recovery:()->DatabaseRecoveryManager) {
    private val mutex=Mutex();private val gate=AndroidConfigurationStore.gate(context)
    private val files=AndroidProtectedStoreGenerations.get(context)
    private fun binding():ConfigurationBinding {
        val selected=recovery().selection.read();check(selected.initialized && recovery().selection.database(selected.active).isFile)
        return ConfigurationBinding(selected.active,selected.revision,checkNotNull(recovery().selection.rawFingerprint()))
    }
    fun status()=try{files.operation()?.let{ProtectedStoreRecoveryStatus(it.pending,true)}?:ProtectedStoreRecoveryStatus()}
        catch(_:Exception){ProtectedStoreRecoveryStatus(unavailable=true)}
    suspend fun apply(preview:ProtectedStoreRecoveryPreview)=withContext(Dispatchers.IO+NonCancellable){mutex.withLock {
        var damaged=false
        var rebindingStale=false
        val prior=if(recovery().state.value.phase==StoragePhase.READY)null else {
            check(recovery().state.value.problem==StorageProblem.PROTECTED_STORAGE)
            val inspected=runCatching{files.operation()}
            if(inspected.isFailure){damaged=true;null}
            else {
                val op=inspected.getOrNull()
                if(op==null) null
                else {
                    check(op.pending)
                    if(op.binding!=binding()) rebindingStale=true
                    op
                }
            }
        }
        val operation=UUID.randomUUID().toString()
        val lease=ProtectedStoreRecovery.leaseId(operation,prior?.id,damaged,gate.currentOwner)
        gate.freeze(lease)
        try{gate.owned(lease) {
            val source=preview.original()
            try{
                val seeds=ProtectedStoreRecovery.retainWorkingLocalKey(preview.values()){
                    AndroidCredentialBackend(context,ProtectedStoreGenerations.CONFIGURATION_KEY).read()
                }
                files.prepare(operation,binding(),seeds,source,preview.review.kind,
                    supersede=if(damaged)"unavailable" else prior?.id,allowRebind=rebindingStale)
            }finally{source.fill(0)}
        };if(lease!=operation)gate.handoff(lease,operation)}catch(error:Throwable){
            val pending=runCatching{files.operation()}
            if(pending.isSuccess && pending.getOrNull()?.id!=operation && prior==null)gate.release(lease)
            else {if(pending.getOrNull()?.id==operation && lease!=operation)gate.handoff(lease,operation);recovery().blockProtectedStorage()}
            throw error
        }
        recovery().blockProtectedStorage()
        gate.owned(operation){files.finish(binding())}
        recovery().gate.switched(binding().database)
    }}
    suspend fun resume()=withContext(Dispatchers.IO+NonCancellable){mutex.withLock {
        check(recovery().state.value.problem==StorageProblem.PROTECTED_STORAGE)
        val operation=checkNotNull(files.operation());check(operation.binding==binding())
        gate.freeze(operation.id);gate.owned(operation.id){files.finish(binding())}
        recovery().gate.switched(binding().database)
    }}
    suspend fun startup()=withContext(Dispatchers.IO){mutex.withLock {
        val operation=files.operation()?:return@withLock
        if(!operation.pending)return@withLock
        check(operation.binding==binding());gate.freeze(operation.id)
        gate.owned(operation.id){files.finish(binding())};gate.release(operation.id)
    }}
    suspend fun exportOriginal(output:OutputStream)=withContext(Dispatchers.IO){mutex.withLock {
        val bytes=files.original();try{output.write(bytes);output.flush();ConfigurationJournalFiles.hash(bytes)}finally{bytes.fill(0)}
    }}
}
