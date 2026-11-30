package com.forgemind.app.data.sync

import com.forgemind.app.scheduling.ScheduledPrompt
import java.util.UUID

/** Connects the streamed history target to the existing native configuration transaction.
 * History CRUD remains owned by RoomHistorySyncTarget and runs once inside that same DB transaction.
 */
class HistorySyncConfigurationCommit(private val files:ConfigurationSyncTransactionJournal,
    private val target:ConfigurationSyncParticipant,scopes:Set<ConfigurationSyncScope>,
    maintenance:suspend(suspend()->Unit)->Unit,private val mayMutate:()->Unit,blocked:()->Unit) {
    val scopes:Set<ConfigurationSyncScope> = java.util.Collections.unmodifiableSet(scopes.toSet())
    private val transaction=ConfigurationSyncTransaction(files,target,maintenance,mayMutate,blocked)
    private var captured:ConfigurationSyncState?=null
    init{require(this.scopes.isNotEmpty())}
    private suspend fun <T> read(action:suspend()->T):T {
        mayMutate();val id="sync-capture-"+UUID.randomUUID();target.gate.freeze(id)
        try {
            target.schedules.gate.freeze(id)
            return target.gate.owned(id){target.schedules.gate.owned(id){target.databaseGuard {
                mayMutate();check(target.binding()==files.binding);action()
            }}}
        }finally {
            if(target.schedules.gate.currentOwner==id)target.schedules.gate.release(id)
            if(target.gate.currentOwner==id)target.gate.release(id)
        }
    }
    suspend fun capture(history:suspend(ConfigurationSyncState)->HistorySyncSnapshot):HistorySyncSnapshot=read {
        val observed=target.capture(scopes,false,emptySet(),emptySet()).wireState()
        history(observed).also{captured=observed}
    }
    private fun selected(merged:ConfigurationSyncState):ConfigurationSyncState {
        merged.validate();check(merged.scopes.containsAll(scopes))
        return merged.copy(scopes=scopes,rows=merged.rows.filter{it.key.kind.scope in scopes})
    }
    private suspend fun projection(merged:ConfigurationSyncState):Pair<ConfigurationSyncNativeValues,ConfigurationSyncNativeValues> {
        val selected=selected(merged);val expected=checkNotNull(captured){"Capture local configuration first"}
        val targets=selected.rows.map{ConfigurationSyncBindings.target(it.key)}
        val before=target.capture(scopes,false,targets.filter{it.kind==ConfigurationSyncKind.PROVIDER}.map{it.id}.toSet(),
            targets.filter{it.kind==ConfigurationSyncKind.SSH}.map{it.id}.toSet())
        check(before.wireState().index()==expected.index()){"Selected configuration changed during synchronization"}
        return before to ConfigurationSyncNativeProjection.project(before,selected).desired
    }
    suspend fun validate(merged:ConfigurationSyncState)=read{projection(merged);Unit}
    /** Called only from the already-owned history DB callback, never acquires a second exclusive lease. */
    suspend fun currentOwned():ConfigurationSyncState {
        target.gate.requireOwnership();target.schedules.gate.requireOwnership()
        return target.capture(scopes,false,emptySet(),emptySet()).wireState()
    }
    suspend fun apply(merged:ConfigurationSyncState,desiredSchedules:List<ScheduledPrompt>,change:HistorySyncDatabaseChange,
        database:suspend()->Unit) {
        val (before,after)=read{projection(merged)}
        val combined=HistorySyncDatabaseChange(before.databaseFingerprint(change.before),after.databaseFingerprint(change.after),change.expectedLocal)
        transaction.apply(scopes,checkNotNull(captured),merged,desiredSchedules,combined,database)
    }
    suspend fun startup()=transaction.startup()
}
