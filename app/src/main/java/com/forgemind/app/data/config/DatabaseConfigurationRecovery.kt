package com.forgemind.app.data.config

import android.content.Context
import com.forgemind.app.data.credentials.CredentialVault
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.data.recovery.*
import com.forgemind.app.data.skills.SkillRepository

/** Only used while ConfigurationRecoveryManager holds its application-wide operation mutex. */
internal class DatabaseConfigurationRecovery(private val context:Context,private val selection:DatabaseSelectionFiles,
    private val files:ConfigurationJournalFiles,private val gate:ConfigurationWriteGate,
    private val settings:()->SettingsRepository,private val credentials:()->CredentialVault,
    private val skills:()->SkillRepository,private val ownerPending:()->Boolean,private val allowedOwner:String?=null,
    private val synchronizationPending:()->Boolean={false}) {
    private val controller=RecoveryCompanionConfiguration(selection,files,gate)
    fun ensureCanStart() {
        check(!ownerPending() && files.current()?.pending!=true && gate.currentOwner==allowedOwner && !synchronizationPending()) {
            "Finish the retained configuration recovery before replacing the database"
        }
    }
    fun ensureSynchronizationInspection(){check(!ownerPending() && files.current()?.pending!=true){
        "Finish manual configuration recovery before synchronization"}}
    fun ensureSynchronizationRecovery(owners:Set<String>) {
        ensureSynchronizationInspection()
        check(gate.currentOwner==null || gate.currentOwner in owners){"Another configuration operation owns recovery"}
    }
    fun forOwner(id:String):DatabaseConfigurationRecovery {
        check(gate.currentOwner==id)
        return DatabaseConfigurationRecovery(context,selection,files,gate,settings,credentials,skills,ownerPending,id,synchronizationPending)
    }
    suspend fun stage(preview:ConfigurationPreview,plan:DatabaseSelectionPlan,db:ForgeMindDatabase):RecoveryConfigurationCompanion {
        check(!ownerPending())
        return controller.stage(preview,plan,RoomConfigurationTarget(context,db,settings(),credentials(),skills()))
    }
    suspend fun verify(record:RecoveryAttemptRecord) {
        if(record.configuration==null)ensureCanStart()
        else {check(!ownerPending());controller.verify(record)}
    }
    suspend fun resume(record:RecoveryAttemptRecord,verifyDatabase:suspend ()->Unit) {
        val companion=record.configuration?:return
        check(!ownerPending());controller.verify(record);verifyDatabase()
        val candidate=files.checkedCandidate(companion.id,companion.candidateFingerprint)
        val prepared=files.candidateSnapshots(candidate).second
        // These rows were natively staged and verified before the prepared DB hash. The storage gate
        // prevents any open after selection. Hash checks before/after bind this view to those exact bytes.
        // Do not open SQLite here: a read connection can create/change sidecars during a pending attempt.
        val target=object:ApplicationConfigurationTarget(context,settings(),credentials(),skills()) {
            override suspend fun connections()=prepared.mcpServers to prepared.sshProfiles
            override suspend fun replaceConnections(document:ConfigurationDocument) {
                error("Prepared database connections are immutable during global recovery")
            }
        }
        controller.resume(record,target);verifyDatabase()
    }
    fun releaseIfUnselected(companion:RecoveryConfigurationCompanion) {
        val plan=companion.selection
        if(selection.rawFingerprint()==plan.sourceFingerprint && runCatching{selection.read()}.getOrNull()==plan.source &&
            files.current()?.id!=companion.id)controller.releaseUncommitted(companion)
    }
    fun releaseAfterStartup(record:RecoveryAttemptRecord) {if(record.configuration!=null)controller.releaseAfterStartup(record)}
}
