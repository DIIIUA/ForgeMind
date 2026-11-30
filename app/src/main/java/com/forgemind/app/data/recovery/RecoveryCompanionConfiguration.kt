package com.forgemind.app.data.recovery

import com.forgemind.app.data.config.*
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.UUID

/** Settings half of an explicit DB recovery. The caller serializes the owning configuration manager. */
internal class RecoveryCompanionConfiguration(private val selection:DatabaseSelectionFiles,
    private val files:ConfigurationJournalFiles,private val gate:ConfigurationWriteGate) {
    private fun sourceMatches(plan:DatabaseSelectionPlan)=selection.rawFingerprint()==plan.sourceFingerprint &&
        runCatching{selection.read()}.getOrNull()==plan.source
    private fun selectedMatches(plan:DatabaseSelectionPlan)=selection.rawFingerprint()==plan.selectedFingerprint &&
        runCatching{selection.read()}.getOrNull()==plan.selected
    private fun checked(companion:RecoveryConfigurationCompanion):ConfigurationCandidate {
        companion.validate()
        return files.checkedCandidate(companion.id,companion.candidateFingerprint).also{candidate->
            check(candidate.journal.binding==companion.binding)
            check(candidate.journal.phase==ConfigurationPhase.APPLYING && candidate.journal.step==0)
        }
    }
    /** This only changes rows in the caller's unselected candidate DB; active globals and CFG routing stay intact. */
    suspend fun stage(preview:ConfigurationPreview,plan:DatabaseSelectionPlan,target:ConfigurationTarget):RecoveryConfigurationCompanion {
        plan.validate();check(sourceMatches(plan));check(files.current()?.pending!=true)
        val id=UUID.randomUUID().toString();gate.freeze(id)
        try{return gate.owned(id){
            check(sourceMatches(plan));val previous=files.current();check(previous?.pending!=true)
            val before=target.snapshot();target.validate(before)
            val after=target.desired(preview.value(),before);target.validate(after)
            val binding=ConfigurationBinding(plan.selected.active,plan.selected.revision,plan.selectedFingerprint)
            val source=preview.encrypted()
            val candidate=try{preview.ownerCopies(id,binding,before,after).use{copies->
                files.stageCandidate(id,binding,before,after,source,previous,copies)
            }}finally{source.fill(0)}
            // Native quick/FK checks, checkpoint and prepared DB hashes must follow this row change.
            target.apply(ConfigurationPart.CONNECTIONS,after)
            check(target.matches(ConfigurationPart.CONNECTIONS,after));check(sourceMatches(plan))
            RecoveryConfigurationCompanion(id,files.candidateFingerprint(candidate.journal.id),plan).also{it.validate()}
        }}catch(error:Throwable){
            val observed=runCatching{files.current()}
            if(observed.isSuccess && observed.getOrNull()?.id!=id)gate.release(id)
            throw error
        }
    }
    /** Preview verification does not acquire a new persistent lease or select an orphan configuration. */
    suspend fun verify(record:RecoveryAttemptRecord) {
        require(record.version==2 && record.phase in setOf(RecoveryAttemptPhase.PREPARED,RecoveryAttemptPhase.SELECTED))
        val companion=checkNotNull(record.configuration);companion.validateFor(record)
        suspend fun read() {
            check(sourceMatches(companion.selection) || selectedMatches(companion.selection))
            val candidate=checked(companion)
            files.candidateSnapshots(candidate) // authenticate both local snapshots before routing publication
            val current=files.current()
            if(current?.id==companion.id)check(current.phase in setOf(ConfigurationPhase.APPLYING,ConfigurationPhase.COMPLETE))
            else check(current==candidate.previous)
        }
        when(gate.currentOwner){null->read();companion.id->gate.owned(companion.id){read()};else->error("Another configuration recovery owns the write gate")}
    }
    /** Parent must mark SELECTED first. No persistent native DB rows are written in this phase. */
    suspend fun resume(record:RecoveryAttemptRecord,target:ConfigurationTarget)=withContext(NonCancellable) {
        require(record.phase==RecoveryAttemptPhase.SELECTED)
        val companion=checkNotNull(record.configuration);companion.validateFor(record)
        check(selectedMatches(companion.selection));gate.freeze(companion.id)
        gate.owned(companion.id) {
            verify(record);val candidate=checked(companion)
            val desired=files.candidateSnapshots(candidate).second
            files.activate(candidate)
            val readOnlyConnections=object:ConfigurationTarget by target {
                override suspend fun apply(part:ConfigurationPart,document:ConfigurationDocument) {
                    if(part==ConfigurationPart.CONNECTIONS)check(target.matches(part,document)){"Prepared connections changed after selection"}
                    else target.apply(part,document)
                }
            }
            val binding={check(selectedMatches(companion.selection));companion.binding}
            ConfigurationCoordinator(gate,files,binding,readOnlyConnections).resume()
            check(files.current()?.phase==ConfigurationPhase.COMPLETE)
            // A complete CFG journal may precede an interrupted parent completion. Recheck its outcome.
            check(ConfigurationPart.entries.all{target.matches(it,desired)}){"Recovered settings changed before database recovery completed"}
        }
        // The parent completes feature/queue binding next. Live processes restart before normal writes resume.
    }
    fun releaseUncommitted(companion:RecoveryConfigurationCompanion) {
        check(sourceMatches(companion.selection) && files.current()?.id!=companion.id)
        if(gate.currentOwner==companion.id)gate.release(companion.id)
    }
    fun releaseAfterStartup(record:RecoveryAttemptRecord) {
        require(record.phase==RecoveryAttemptPhase.COMPLETED)
        val companion=checkNotNull(record.configuration)
        if(gate.currentOwner!=companion.id)return
        check(selectedMatches(companion.selection))
        val current=checkNotNull(files.current());check(current.id==companion.id && current.binding==companion.binding && current.phase==ConfigurationPhase.COMPLETE)
        gate.release(companion.id)
    }
}
