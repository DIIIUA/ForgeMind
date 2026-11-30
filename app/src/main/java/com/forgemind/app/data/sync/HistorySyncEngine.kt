package com.forgemind.app.data.sync

import java.io.File
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Every native implementation must enforce one transaction, expected local preimage and exact readback. */
interface HistorySyncLocalTarget {
    /** Complete local observations; an unselected scope is never permission to import or delete it. */
    val configurationScopes:Set<ConfigurationSyncScope> get()=emptySet()
    /** Verified sources remain alive through apply/readback and may recover missing local blobs. */
    fun availableSources(base:HistorySyncSnapshot?,remote:HistorySyncSnapshot) {}
    suspend fun capture():HistorySyncSnapshot
    suspend fun validate(merged:HistorySyncSnapshot)
    suspend fun apply(expectedFingerprint:String,merged:HistorySyncSnapshot)
}
data class HistorySyncBase(val revision:HistorySyncRevisionRef,val snapshot:HistorySyncSnapshot)
interface HistorySyncCursor {
    suspend fun load():HistorySyncBase?
    /** Durable independent encrypted preimage, before any remote publication or local writes. */
    suspend fun retainLocalSnapshot(plainSnapshot:File)
    /** Only called after native apply and exact normalized readback. Must publish snapshot+ref atomically. */
    suspend fun commit(revision:HistorySyncRevisionRef,plainSnapshot:File)
}
data class HistorySyncResolution(val previewToken:String,val choices:Map<HistorySyncRecordKey,HistorySyncSide>,
    val configurationChoices:Map<ConfigurationSyncKey,HistorySyncSide> = emptyMap())
class HistorySyncConflicts(val previewToken:String,val conflicts:List<HistorySyncConflict>,
    val configurationConflicts:List<ConfigurationSyncConflict> = emptyList()):IllegalStateException("History synchronization requires conflict review") {
    val count get()=conflicts.size+configurationConflicts.size
}
class HistorySyncStalePreview:IllegalStateException("History synchronization changed after conflict review")
data class HistorySyncResult(val revision:HistorySyncRevisionRef,val records:Int,val published:Boolean)

/** Real three-way sync. A remote commit never advances the local base before verified local apply.
 * Crash/retry after remote CAS or SQLite commit therefore re-merges against the retained old base.
 * No model, schedule, tool call or approval is executed by this protocol.
 */
class HistorySyncEngine(private val workspace:String,private val protocol:HistorySyncProtocol,
    private val local:HistorySyncLocalTarget,private val cursor:HistorySyncCursor,private val scratch:File,
    private val configurationSupported:Boolean=false,
    private val configurationReview:(suspend (String,List<HistorySyncConflict>,List<ConfigurationSyncConflict>,HistorySyncSnapshot,HistorySyncSnapshot)->Unit)?=null,
    private val review:suspend (String,List<HistorySyncConflict>,HistorySyncSnapshot,HistorySyncSnapshot)->Unit={_,_,_,_->}) {
    private fun file(suffix:String)=File(scratch,"sync-engine-${UUID.randomUUID()}.$suffix")
    suspend fun synchronize(resolution:HistorySyncResolution?=null):HistorySyncResult {
        val scopes=local.configurationScopes.toSet();require(configurationSupported || scopes.isEmpty())
        val base=cursor.load();var remote:HistorySyncSnapshot?=null;var here:HistorySyncSnapshot?=null
        var merged:HistorySyncSnapshot?=null;var staged:HistorySyncStagedSnapshot?=null
        val before=file("before");val combined=file("merged")
        try {
            val observed=protocol.current()
            check(base==null || observed!=null){"Remote synchronization workspace disappeared; local data was retained"}
            if(observed!=null) {
                protocol.requireDescendant(base?.revision,observed.pointer.current)
                val plain=protocol.downloadSnapshot(observed.pointer.current)
                try{remote=if(configurationSupported)HistorySyncSnapshot.readWithConfiguration(plain,scratch,workspace,ConfigurationSyncScope.entries.toSet())
                    else HistorySyncSnapshot.read(plain,scratch,workspace)}finally{plain.delete()}
            }else remote=HistorySyncSnapshot.capture(workspace,scratch){}
            val remoteState=checkNotNull(remote);local.availableSources(base?.snapshot,remoteState);here=local.capture();val localState=checkNotNull(here)
            check(localState.workspace==workspace && (base==null || base.snapshot.workspace==workspace))
            check(localState.configuration?.scopes.orEmpty()==scopes){"Configuration observation changed during synchronization"}
            check(configurationSupported || listOf(base?.snapshot?.configuration,localState.configuration,remoteState.configuration).all{it==null})
            val b=base?.snapshot?.index().orEmpty()
            val protocolTag=if(configurationSupported)"graph-v1/configuration-v1" else "graph-v1"
            val token=HistorySyncHashes.bytes((base?.revision.toString().orEmpty()+"\n"+observed?.pointer?.current.toString().orEmpty()+
                "\n"+localState.fingerprint()+"\n"+remoteState.fingerprint()+"\n"+protocolTag).toByteArray(Charsets.UTF_8))
            val coroutine=currentCoroutineContext()
            val graph=HistorySyncGraphMerge.prepare(b,localState,remoteState){coroutine.ensureActive()}
            val original=graph.conflicts
            val configurationPlan=ConfigurationSyncMerge.plan(base?.snapshot?.configuration,localState.configuration,remoteState.configuration)
            val originalConfiguration=configurationPlan.conflicts
            suspend fun saveReview() {
                if(originalConfiguration.isEmpty())review(token,original,localState,remoteState)
                else checkNotNull(configurationReview){"A configuration conflict review owner is required"}(
                    token,original,originalConfiguration,localState,remoteState)
            }
            if(resolution!=null && resolution.previewToken!=token) {
                if(original.isNotEmpty() || originalConfiguration.isNotEmpty())saveReview()
                throw HistorySyncStalePreview()
            }
            val plan=graph.plan(resolution?.choices.orEmpty())
            val selectedConfiguration=if(resolution==null)configurationPlan else ConfigurationSyncMerge.plan(
                base?.snapshot?.configuration,localState.configuration,remoteState.configuration,
                ConfigurationSyncResolution(configurationPlan.previewToken,resolution.configurationChoices))
            if(plan.conflicts.isNotEmpty() || selectedConfiguration.conflicts.isNotEmpty()) {
                saveReview()
                throw HistorySyncConflicts(token,original,originalConfiguration)
            }
            try {
                graph.requireValid(plan){coroutine.ensureActive()}
                merged=if(configurationSupported)HistorySyncSnapshot.mergeWithConfiguration(scratch,localState,remoteState,plan,selectedConfiguration.requireResolved())
                    else HistorySyncSnapshot.merge(scratch,localState,remoteState,plan)
                local.validate(checkNotNull(merged))
            }
            catch(error:Exception) {
                if(error is kotlinx.coroutines.CancellationException)throw error
                if(resolution!=null && (original.isNotEmpty() || originalConfiguration.isNotEmpty())) {
                    saveReview()
                    throw HistorySyncInvalidSelection()
                }
                throw error
            }
            val desired=checkNotNull(merged)
            check(local.configurationScopes==scopes){"Configuration selection changed during synchronization"}
            localState.write(before);cursor.retainLocalSnapshot(before)
            desired.write(combined)
            val published=observed==null || desired.fingerprint()!=remoteState.fingerprint()
            val next=if(published) {
                staged=protocol.stageSnapshot(combined);protocol.publish(checkNotNull(staged),observed)
            }else checkNotNull(observed)
            // A concurrent local edit makes apply fail, leaving the old base and new remote revision intact.
            local.apply(localState.fingerprint(),desired)
            local.capture().use{actual->
                check(local.configurationScopes==scopes && actual.workspace==workspace && actual.index()==desired.index()){
                    "Local synchronization readback changed; retain the previous base"}
                val selected=desired.configuration?.rows.orEmpty().filter{it.key.kind.scope in scopes}
                    .associate{it.key to ConfigurationSyncCodec.hash(it)}
                check(actual.configuration?.scopes.orEmpty()==scopes && actual.configuration?.index().orEmpty()==selected){
                    "Selected configuration readback changed; retain the previous base"}
            }
            cursor.commit(next.pointer.current,combined)
            return HistorySyncResult(next.pointer.current,desired.index().size,published)
        }finally{
            merged?.close();here?.close();remote?.close();base?.snapshot?.close();staged?.file?.delete()
            before.delete();combined.delete()
        }
    }
}
