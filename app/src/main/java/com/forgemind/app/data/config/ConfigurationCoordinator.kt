package com.forgemind.app.data.config

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

interface ConfigurationTarget {
    suspend fun snapshot():ConfigurationDocument
    fun validate(document:ConfigurationDocument)
    fun desired(imported:ConfigurationDocument,before:ConfigurationDocument)=ConfigurationDocuments.desired(imported,before)
    suspend fun apply(part:ConfigurationPart,document:ConfigurationDocument)
    /** Secret history may grow, but active values and every retained historical variant must match. */
    suspend fun matches(part:ConfigurationPart,document:ConfigurationDocument):Boolean
}

/** No best-effort pretend rollback: durable pending state is the outcome of an uncertain write. */
class ConfigurationCoordinator(private val gate:ConfigurationWriteGate,private val files:ConfigurationJournalFiles,
    private val binding:()->ConfigurationBinding,private val target:ConfigurationTarget,
    private val block:()->Unit={},private val completed:()->Unit={}) {
    private val mutex=Mutex()
    suspend fun prepare(preview:ConfigurationPreview):ConfigurationJournal=mutex.withLock {
        check(files.current()?.pending!=true)
        val id=UUID.randomUUID().toString();gate.freeze(id)
        try {gate.owned(id) {
            val bound=binding();bound.validate();val before=target.snapshot();target.validate(before)
            val after=target.desired(preview.value(),before);target.validate(after)
            val source=preview.encrypted()
            try{preview.ownerCopies(id,bound,before,after).use{copies->files.prepare(id,bound,before,after,source,copies)}}finally{source.fill(0)}
        }}catch(error:Throwable) {
            // A routing publish may have committed even when directory fsync reported an error.
            val current=runCatching{files.current()}
            if(current.isSuccess && current.getOrNull()?.id!=id)gate.release(id) else block()
            throw error
        }
    }
    suspend fun resume(rollback:Boolean=false)=mutex.withLock {withContext(NonCancellable) {
        var state=files.current()?:return@withContext
        check(state.binding==binding()){"Configuration belongs to another database selection"}
        if(!state.pending){completed();return@withContext}
        gate.freeze(state.id);block()
        gate.owned(state.id) {
            val (before,after)=files.snapshots(state);target.validate(before);target.validate(after)
            if(rollback && state.phase!=ConfigurationPhase.ROLLING_BACK) {
                val next=state.copy(phase=ConfigurationPhase.ROLLING_BACK,step=0);files.advance(state,next);state=next
            }
            val desired=if(state.phase==ConfigurationPhase.ROLLING_BACK)before else after
            val parts=if(state.phase==ConfigurationPhase.ROLLING_BACK)ConfigurationPart.entries.reversed() else ConfigurationPart.entries
            // Recheck completed components as well: interrupted recovery never authorizes unrelated edits.
            parts.forEachIndexed { index,part ->
                if(index>=state.step || !target.matches(part,desired)) {
                    check(target.matches(part,before) || target.matches(part,after)) {"Configuration component changed outside recovery"}
                    target.apply(part,desired)
                    check(target.matches(part,desired)){"Configuration verification failed"}
                }
                if(index>=state.step){val next=state.copy(step=index+1);files.advance(state,next);state=next}
            }
            check(ConfigurationPart.entries.all{target.matches(it,desired)})
            val final=state.copy(phase=if(state.phase==ConfigurationPhase.ROLLING_BACK)ConfigurationPhase.ROLLED_BACK else ConfigurationPhase.COMPLETE)
            files.advance(state,final)
        }
        // Keep the write gate closed until the app restarts; loaded repositories still have old caches.
        gate.markPermanentFreeze(state.id)
        completed()
    }}
    /** Called before repositories are initialized in a fresh process. Completed historical operations do not replay. */
    suspend fun startup() {
        val state=files.current()?:return
        if(!state.pending)return
        resume()
    }
}
