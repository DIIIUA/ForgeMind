package com.forgemind.app.data.sync

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.UUID

/** Required preferences participant for native history synchronization. No model or network is used here. */
class HistorySyncScheduleCoordinator(private val files:HistorySyncScheduleJournal,
    private val schedules:HistorySyncScheduleStore,private val databaseFingerprint:suspend ()->String,
    private val currentBinding:()->String,private val databaseGuard:suspend (suspend ()->Unit)->Unit,
    private val blocked:()->Unit):HistorySyncExternalCommit {
    override fun capture()=schedules.capture()
    private fun bound(){check(currentBinding()==files.binding){"Synchronization belongs to another database selection"}}
    private suspend fun finish(record:HistorySyncScheduleIntent):HistorySyncScheduleIntent {
        bound();check(record.binding==files.binding && record.workspace==files.workspace)
        check(databaseFingerprint()==record.afterDatabase){"Recovered database differs from the committed synchronization"}
        var state=checkNotNull(files.current());check(state.id==record.id)
        if(state.phase==HistorySyncSchedulePhase.PREPARED)state=files.advance(state,HistorySyncSchedulePhase.DATABASE_APPLIED)
        check(state.phase in setOf(HistorySyncSchedulePhase.DATABASE_APPLIED,HistorySyncSchedulePhase.PREFERENCES_APPLIED,HistorySyncSchedulePhase.COMPLETE))
        val actual=schedules.capture().tasks
        check(actual==state.before || actual==state.after){"Schedules changed outside synchronization"}
        // A repeated commit is intentional: a prior failed preferences commit can have changed memory only.
        if(state.phase!=HistorySyncSchedulePhase.COMPLETE) {
            schedules.replace(state.before,state.after)
            check(schedules.capture().tasks==state.after)
            if(state.phase==HistorySyncSchedulePhase.DATABASE_APPLIED)state=files.advance(state,HistorySyncSchedulePhase.PREFERENCES_APPLIED)
        }else check(actual==state.after)
        bound();check(databaseFingerprint()==state.afterDatabase)
        if(state.phase==HistorySyncSchedulePhase.PREFERENCES_APPLIED)state=files.advance(state,HistorySyncSchedulePhase.COMPLETE)
        files.barrier();return state
    }
    private suspend fun finishGuarded(record:HistorySyncScheduleIntent) {
        // A second, read-only DB transaction holds the writer lock after the native commit. Other UI
        // mutations cannot slip between verification, preference write and completion publication.
        databaseGuard{finish(record)}
    }
    private suspend fun afterFailure(id:String)=withContext(NonCancellable) {
        val observed=runCatching{files.status()}
        if(observed.isFailure){blocked();return@withContext}
        val status=observed.getOrNull()
        if(status==null || status.id!=id) {
            if(schedules.gate.currentOwner==id)schedules.gate.release(id)
            return@withContext
        }
        try {
            bound()
            val state=checkNotNull(files.current())
            if(!state.phase.pending) {
                files.barrier()
                if(schedules.gate.currentOwner==id)schedules.gate.release(id)
            }else if(state.phase==HistorySyncSchedulePhase.PREPARED && state.beforeDatabase!=state.afterDatabase &&
                databaseFingerprint()==state.beforeDatabase && schedules.capture().tasks==state.before) {
                files.advance(state,HistorySyncSchedulePhase.ABORTED)
                if(schedules.gate.currentOwner==id)schedules.gate.release(id)
            }else blocked()
        }catch(_:Throwable){blocked()}
    }
    override suspend fun apply(expected:HistorySyncScheduleCapture,desired:List<com.forgemind.app.scheduling.ScheduledPrompt>,
        change:HistorySyncDatabaseChange,database:suspend ()->Unit) {
        change.validate();check(expected==HistorySyncSchedulePolicy.capture(expected.tasks));bound()
        check(files.status()?.pending!=true){"Finish retained schedule synchronization before starting another"}
        val id=UUID.randomUUID().toString();schedules.gate.freeze(id)
        try{schedules.gate.owned(id) {
            bound();check(schedules.capture()==expected);check(databaseFingerprint()==change.before)
            val record=HistorySyncScheduleIntent(id=id,workspace=files.workspace,binding=files.binding,
                beforeDatabase=change.before,afterDatabase=change.after,expectedLocal=change.expectedLocal,
                before=expected.tasks,after=HistorySyncSchedulePolicy.after(expected.tasks,desired)).also{it.validate()}
            files.prepare(record)
            database()
            withContext(NonCancellable){finishGuarded(record)}
            schedules.gate.release(id)
        }}catch(error:Throwable){afterFailure(id);throw error}
    }
    /** Before READY in a fresh process: finish only a verified committed DB, or abort a verified untouched one. */
    suspend fun startup() {
        try {
            val status=files.status()?:return
            if(!status.pending)return // Completed historical operations do not replay or bind a later DB.
            bound();val record=checkNotNull(files.current());check(record.id==status.id && record.binding==files.binding)
            schedules.gate.freeze(record.id)
            schedules.gate.owned(record.id) {
            withContext(NonCancellable) {
                val actual=databaseFingerprint()
                if(actual==record.afterDatabase)finishGuarded(record)
                else if(record.phase==HistorySyncSchedulePhase.PREPARED && actual==record.beforeDatabase &&
                    schedules.capture().tasks==record.before)files.advance(record,HistorySyncSchedulePhase.ABORTED)
                else error("Retained synchronization needs owner recovery; no data was overwritten")
                schedules.gate.release(record.id)
            }
            }
        }catch(error:Throwable){blocked();throw error}
    }
}
