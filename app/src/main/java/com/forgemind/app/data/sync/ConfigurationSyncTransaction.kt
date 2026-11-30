package com.forgemind.app.data.sync

import com.forgemind.app.data.config.ConfigurationWriteGate
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable enum class ConfigurationSyncPhase {
    PREPARED,DATABASE_APPLIED,PROXY_APPLIED,SECRETS_APPLIED,PREFERENCES_APPLIED,SCHEDULES_APPLIED,LANGUAGE_APPLIED,COMPLETE,ABORTED;
    val pending get()=this !in setOf(COMPLETE,ABORTED)
}
enum class ConfigurationSyncPart { CONNECTIONS,PROXY,SECRETS,PREFERENCES,LANGUAGE }

@Serializable data class ConfigurationSyncIntent(val version:Int=1,val id:String,val workspace:String,val binding:String,
    val beforeDatabase:String,val afterDatabase:String,val expectedLocal:String,
    val before:ConfigurationSyncNativeValues,val after:ConfigurationSyncNativeValues,val selected:ConfigurationSyncState,
    val beforeSchedules:List<ScheduledPrompt>,val afterSchedules:List<ScheduledPrompt>,
    val beforeScheduleSessions:Set<String> = emptySet(),
    val phase:ConfigurationSyncPhase=ConfigurationSyncPhase.PREPARED) {
    fun validate(){
        require(version==1 && UUID.fromString(id).toString()==id && UUID.fromString(workspace).toString()==workspace)
        require(listOf(binding,beforeDatabase,afterDatabase,expectedLocal).all(HistorySyncMerge::hash))
        before.validate();after.validate();selected.validate()
        require(before.scopes==after.scopes && before.scopes==selected.scopes)
        HistorySyncSchedulePolicy.validateTransition(beforeSchedules,afterSchedules)
        require(beforeScheduleSessions.all{session->beforeSchedules.any{it.sessionId==session}})
    }
    suspend fun verifyProjection(){validate();check(ConfigurationSyncNativeProjection.project(before,selected).desired.fingerprint()==after.fingerprint()){
        "Retained native operation differs from its selected configuration"}}
    override fun toString()="ConfigurationSyncIntent(id=$id, phase=$phase, values=redacted)"
}

/** Database guard is a REAL transaction. Database fingerprint includes history AND MCP/SSH rows.
 * capture(cold=true) must never depend on loaded settings caches; startup runs before loadAll().
 */
interface ConfigurationSyncParticipant {
    val gate:ConfigurationWriteGate
    val schedules:HistorySyncScheduleStore
    fun binding():String
    suspend fun capture(scopes:Set<ConfigurationSyncScope>,cold:Boolean,providers:Set<String>,ssh:Set<String>):ConfigurationSyncNativeValues
    suspend fun databaseFingerprint():String
    suspend fun scheduleSessions(ids:Set<String>):Set<String>
    suspend fun <T> databaseGuard(action:suspend()->T):T
    suspend fun apply(part:ConfigurationSyncPart,before:ConfigurationSyncNativeValues,after:ConfigurationSyncNativeValues)
    suspend fun matches(part:ConfigurationSyncPart,expected:ConfigurationSyncNativeValues,other:ConfigurationSyncNativeValues):Boolean
    suspend fun refresh(cold:Boolean)
}

/** One authenticated operation owns the database, preferences, proxy/secret stores, schedules and locale.
 * No tool/command replay or permission changes. Unknown outcomes remain pending with both preimages.
 */
class ConfigurationSyncTransaction(private val files:ConfigurationSyncTransactionJournal,private val target:ConfigurationSyncParticipant,
    private val maintenance:suspend(suspend()->Unit)->Unit,private val mayMutate:()->Unit,private val blocked:()->Unit) {
    private val mutex=Mutex()
    private fun bound(record:ConfigurationSyncIntent){check(target.binding()==record.binding && record.workspace==files.workspace)}
    private fun ids(record:ConfigurationSyncIntent):Pair<Set<String>,Set<String>> {
        val providers=mutableSetOf<String>();val ssh=mutableSetOf<String>()
        for(value in listOf(record.before,record.after)) {
            value.settings.strings["provider_configs_json"]?.let{raw->providers+=ConfigurationSyncCodec.json.parseToJsonElement(raw).let{
                it as kotlinx.serialization.json.JsonObject}.keys}
            ssh+=value.ssh.map{it.id}
        }
        for(row in record.selected.rows)when(ConfigurationSyncBindings.target(row.key).kind) {
            ConfigurationSyncKind.PROVIDER->providers+=ConfigurationSyncBindings.target(row.key).id
            ConfigurationSyncKind.SSH->ssh+=ConfigurationSyncBindings.target(row.key).id
            else->Unit
        }
        return providers to ssh
    }
    private suspend fun scheduleReferences(record:ConfigurationSyncIntent) {
        val available=target.scheduleSessions(record.afterSchedules.map{it.sessionId}.toSet())
        for(task in record.afterSchedules)if(task.sessionId !in available)check(task in record.beforeSchedules && task.sessionId !in record.beforeScheduleSessions){
            "Synchronization would create a schedule with no chat"}
    }
    private suspend fun finish(input:ConfigurationSyncIntent,cold:Boolean):ConfigurationSyncIntent {
        var state=checkNotNull(files.current());check(state.id==input.id);bound(state);state.verifyProjection()
        check(target.databaseFingerprint()==state.afterDatabase){"Database differs from the authenticated synchronized outcome"}
        check(target.matches(ConfigurationSyncPart.CONNECTIONS,state.after,state.before))
        scheduleReferences(state)
        if(state.phase==ConfigurationSyncPhase.PREPARED)state=files.advance(state,ConfigurationSyncPhase.DATABASE_APPLIED)
        val steps=listOf(ConfigurationSyncPart.PROXY to ConfigurationSyncPhase.PROXY_APPLIED,
            ConfigurationSyncPart.SECRETS to ConfigurationSyncPhase.SECRETS_APPLIED,
            ConfigurationSyncPart.PREFERENCES to ConfigurationSyncPhase.PREFERENCES_APPLIED)
        for((part,phase) in steps) {
            check(target.matches(part,state.before,state.after) || target.matches(part,state.after,state.before)){
                "A native component changed outside the retained operation"}
            if(state.phase.ordinal<phase.ordinal || !target.matches(part,state.after,state.before)) {
                target.apply(part,state.before,state.after);check(target.matches(part,state.after,state.before))
            }
            if(state.phase.ordinal<phase.ordinal)state=files.advance(state,phase)
        }
        val schedules=target.schedules.capture().tasks
        check(schedules==state.beforeSchedules || schedules==state.afterSchedules)
        if(state.phase.ordinal<ConfigurationSyncPhase.SCHEDULES_APPLIED.ordinal) {
            target.schedules.replace(state.beforeSchedules,state.afterSchedules)
            check(target.schedules.capture().tasks==state.afterSchedules)
            state=files.advance(state,ConfigurationSyncPhase.SCHEDULES_APPLIED)
        }else check(schedules==state.afterSchedules)
        check(target.matches(ConfigurationSyncPart.LANGUAGE,state.before,state.after) || target.matches(ConfigurationSyncPart.LANGUAGE,state.after,state.before))
        if(state.phase.ordinal<ConfigurationSyncPhase.LANGUAGE_APPLIED.ordinal || !target.matches(ConfigurationSyncPart.LANGUAGE,state.after,state.before)) {
            target.apply(ConfigurationSyncPart.LANGUAGE,state.before,state.after)
            check(target.matches(ConfigurationSyncPart.LANGUAGE,state.after,state.before))
        }
        if(state.phase.ordinal<ConfigurationSyncPhase.LANGUAGE_APPLIED.ordinal)state=files.advance(state,ConfigurationSyncPhase.LANGUAGE_APPLIED)
        val (providers,ssh)=ids(state)
        val actual=target.capture(state.before.scopes,true,providers,ssh)
        check(actual.fingerprint()==state.after.fingerprint()){"Native synchronization readback differs; old cursor must remain"}
        bound(state);check(target.databaseFingerprint()==state.afterDatabase);check(target.schedules.capture().tasks==state.afterSchedules)
        target.refresh(cold)
        check(target.capture(state.before.scopes,true,providers,ssh).fingerprint()==state.after.fingerprint())
        check(target.databaseFingerprint()==state.afterDatabase && target.schedules.capture().tasks==state.afterSchedules)
        if(state.phase!=ConfigurationSyncPhase.COMPLETE)state=files.advance(state,ConfigurationSyncPhase.COMPLETE)
        files.barrier();return state
    }
    private suspend fun <T> owned(id:String,action:suspend()->T):T=target.gate.owned(id){target.schedules.gate.owned(id){action()}}
    private fun release(id:String){
        if(target.schedules.gate.currentOwner==id)target.schedules.gate.release(id)
        if(target.gate.currentOwner==id)target.gate.release(id)
    }
    private suspend fun failure(id:String)=withContext(NonCancellable) {
        try {
            val state=files.current()
            if(state==null || state.id!=id){release(id);return@withContext}
            if(!state.phase.pending){files.barrier();release(id);return@withContext}
            bound(state)
            owned(id){target.databaseGuard {
                val actual=target.databaseFingerprint()
                if(state.phase==ConfigurationSyncPhase.PREPARED && actual==state.beforeDatabase &&
                    ConfigurationSyncPart.entries.all{target.matches(it,state.before,state.after)} && target.schedules.capture().tasks==state.beforeSchedules) {
                    files.advance(state,ConfigurationSyncPhase.ABORTED);files.barrier();release(id)
                }else blocked()
            }}
        }catch(_:Throwable){blocked()}
    }
    suspend fun apply(scopes:Set<ConfigurationSyncScope>,expected:ConfigurationSyncState,merged:ConfigurationSyncState,
        desiredSchedules:List<ScheduledPrompt>,change:HistorySyncDatabaseChange,database:suspend()->Unit):ConfigurationSyncIntent=mutex.withLock {
        var result:ConfigurationSyncIntent?=null
        maintenance {
            mayMutate();require(scopes.isNotEmpty() && expected.scopes==scopes && merged.scopes.containsAll(scopes));change.validate()
            val retained=try{files.current()}catch(error:Throwable){blocked();throw error}
            if(retained?.phase?.pending==true){blocked();error("Finish retained configuration synchronization first")}
            val id=UUID.randomUUID().toString();target.gate.freeze(id)
            try {
                target.schedules.gate.freeze(id)
                owned(id) {
                    mayMutate();check(target.binding()==files.binding)
                    val selected=merged.copy(scopes=scopes,rows=merged.rows.filter{it.key.kind.scope in scopes})
                    val providers=selected.rows.mapNotNull{row->ConfigurationSyncBindings.target(row.key).takeIf{it.kind==ConfigurationSyncKind.PROVIDER}?.id}.toSet()
                    val ssh=selected.rows.mapNotNull{row->ConfigurationSyncBindings.target(row.key).takeIf{it.kind==ConfigurationSyncKind.SSH}?.id}.toSet()
                    val before=target.capture(scopes,false,providers,ssh)
                    check(before.wireState().index()==expected.index()){"Selected configuration changed during synchronization"}
                    val schedules=target.schedules.capture().tasks;val after=ConfigurationSyncNativeProjection.project(before,selected).desired
                    val record=ConfigurationSyncIntent(id=id,workspace=files.workspace,binding=files.binding,
                        beforeDatabase=change.before,afterDatabase=change.after,expectedLocal=change.expectedLocal,before=before,after=after,selected=selected,
                        beforeSchedules=schedules,afterSchedules=HistorySyncSchedulePolicy.after(schedules,desiredSchedules),
                        beforeScheduleSessions=target.scheduleSessions(schedules.map{it.sessionId}.toSet())).also{it.validate()}
                    check(target.databaseFingerprint()==change.before);files.prepare(record)
                    target.databaseGuard {
                        mayMutate();bound(record);check(target.databaseFingerprint()==record.beforeDatabase)
                        check(ConfigurationSyncPart.entries.all{target.matches(it,record.before,record.after)})
                        check(target.schedules.capture().tasks==record.beforeSchedules)
                        check(target.scheduleSessions(record.beforeSchedules.map{it.sessionId}.toSet())==record.beforeScheduleSessions)
                        database();target.apply(ConfigurationSyncPart.CONNECTIONS,record.before,record.after)
                        scheduleReferences(record)
                        check(target.databaseFingerprint()==record.afterDatabase)
                        check(target.matches(ConfigurationSyncPart.CONNECTIONS,record.after,record.before))
                    }
                    withContext(NonCancellable){result=target.databaseGuard{finish(record,false)}}
                    release(id)
                }
            }catch(error:Throwable){failure(id);throw error}
        }
        checkNotNull(result)
    }
    /** A startup retry finishes a verified committed database, or aborts a verified untouched one. It never repeats database(). */
    suspend fun startup()=mutex.withLock {
        val initial=try{files.current()}catch(error:Throwable){blocked();throw error}?:return@withLock
        if(!initial.phase.pending)return@withLock
        try {
            bound(initial);target.gate.freeze(initial.id)
            target.schedules.gate.freeze(initial.id)
            owned(initial.id){withContext(NonCancellable){target.databaseGuard {
                initial.verifyProjection();val actual=target.databaseFingerprint()
                if(actual==initial.afterDatabase)finish(initial,true)
                else if(initial.phase==ConfigurationSyncPhase.PREPARED && actual==initial.beforeDatabase &&
                    ConfigurationSyncPart.entries.all{target.matches(it,initial.before,initial.after)} && target.schedules.capture().tasks==initial.beforeSchedules)
                    files.advance(initial,ConfigurationSyncPhase.ABORTED)
                else error("Retained configuration needs owner recovery; no values were overwritten")
                files.barrier();release(initial.id)
            }}}
        }catch(error:Throwable){blocked();throw error}
    }
}
