package com.forgemind.app.data.sync

import android.content.Context
import androidx.room.withTransaction
import com.forgemind.app.agent.AgentMaintenanceBusy
import com.forgemind.app.data.archive.RoomArchiveExportSource
import com.forgemind.app.data.config.AndroidConfigurationStore
import com.forgemind.app.data.config.ConfigurationBinding
import com.forgemind.app.data.config.ConfigurationRecoveryManager
import com.forgemind.app.data.config.DatabaseConfigurationRecovery
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.knowledge.KnowledgeRepository
import com.forgemind.app.data.prefs.ConversationFeatureStore
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.data.recovery.DatabaseRecoveryManager
import com.forgemind.app.data.recovery.StoragePhase
import com.forgemind.app.data.recovery.StorageProblem
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

enum class HistorySyncPhase { IDLE,QUEUED,RUNNING,WAITING,CANCELLED,CONFLICTS,FAILED,COMPLETE }
enum class HistorySyncIssue { NONE,BUSY,INVALID_SETTINGS,WRONG_PASSWORD,KEY_UNAVAILABLE,SERVER,LOCAL_STORAGE,OUTDATED,SCHEDULER,REVIEW_STALE,REVIEW_UNAVAILABLE,SELECTION_INVALID,INVALID_HISTORY }
data class HistorySyncState(val phase:HistorySyncPhase=HistorySyncPhase.IDLE,val conflicts:Int=0,val records:Int=0,
    val issue:HistorySyncIssue=HistorySyncIssue.NONE,val httpCode:Int=0)
data class HistorySyncReconnectPreview(val id:String,val remote:HistorySyncRemoteConfig,val localChats:Int,val localMessages:Int,
    val remoteChats:Int,val remoteMessages:Int,val committed:Boolean=false)

/** Application-owned admission boundary. No chat/ViewModel lifetime, credentials in WorkManager, or default-on sync. */
class HistorySyncManager(private val context:Context,private val database:()->ForgeMindDatabase,
    private val recovery:()->DatabaseRecoveryManager,private val features:()->ConversationFeatureStore,
    private val knowledge:()->KnowledgeRepository,private val maintenance:suspend (suspend ()->Unit)->Unit,
    private val reconcileSchedules:suspend ()->Unit,
    private val configurationRecovery:()->ConfigurationRecoveryManager,private val settings:()->SettingsRepository,
    private val cancelRequests:suspend ()->Unit={},private val restoreWork:suspend ()->Unit={},
    private val enqueueManual:suspend ()->Unit={},
    private val enqueueResolved:suspend (HistorySyncJobProfile,HistorySyncDecisionRef)->Unit={_,_->}) {
    private val admission=HistorySyncAdmission()
    private val uiScope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val settingsLock=Any()
    private var settingsCount=0
    private val mutableSettingsBusy=MutableStateFlow(false)
    val settingsBusy=mutableSettingsBusy.asStateFlow()
    private val storage=HistorySyncStorageSelection(File(context.filesDir,"history-sync"),File(context.noBackupFilesDir,"history-sync"),DatabaseRecoveryManager::syncDirectory)
    private fun jobs(paths:HistorySyncStoragePaths)=AndroidHistorySyncJobStore.create(context,paths)
    private val jobs get()=jobs(storage.current())
    private fun clients(paths:HistorySyncStoragePaths)=HistorySyncClients(paths.clients,paths.clientRoute,DatabaseRecoveryManager::syncDirectory)
    private val clients get()=clients(storage.current())
    private val configurationGate=AndroidConfigurationStore.gate(context)
    private val current=MutableStateFlow(HistorySyncState())
    val state=current.asStateFlow()
    private val metadata=MutableStateFlow<HistorySyncJobProfile?>(null)
    val profile=metadata.asStateFlow()
    private val savedMetadata=MutableStateFlow<List<HistorySyncJobProfile>>(emptyList())
    val savedProfiles=savedMetadata.asStateFlow()
    private val reviewMetadata=MutableStateFlow<HistorySyncReview?>(null)
    val comparison=reviewMetadata.asStateFlow()
    private var retainedReviewChoices:HistorySyncReviewChoices?=null
    fun reviewChoices(review:HistorySyncReview)=synchronized(settingsLock){HistorySyncReviewChoices.forReview(review,retainedReviewChoices)}
    fun retainReviewChoices(review:HistorySyncReview,choices:HistorySyncReviewChoices)=synchronized(settingsLock){
        retainedReviewChoices=choices.validated(review)
    }
    private data class ReconnectPlan(val draft:HistorySyncReconnectDraft,val receipt:HistorySyncReconnectReceipt,
        val head:HistorySyncObservedHead?,val preview:HistorySyncReconnectPreview)
    @Volatile private var reconnectPlan:ReconnectPlan?=null
    @Volatile private var reconnectTicket=0L
    @Volatile private var reconnectConfirming=false
    private val reconnectMetadata=MutableStateFlow<HistorySyncReconnectPreview?>(null)
    val reconnectPreview=reconnectMetadata.asStateFlow()
    fun reconnectHints()=storage.retainedProfiles()
    fun dismissReconnect(){synchronized(settingsLock){
        if(reconnectConfirming)return
        reconnectTicket=Math.addExact(reconnectTicket,1);reconnectPlan=null;reconnectMetadata.value=null}
        uiScope.launch{if(recovery().state.value.phase==StoragePhase.READY)runCatching{restoreWork()}}}
    fun profiles()=storage.retainedPaths().flatMap{paths->
        if(paths.jobRoute.isFile)jobs(paths).profiles() else emptyList()
    }
    private suspend fun <T> withConfiguration(action:suspend(DatabaseConfigurationRecovery)->T):T=
        configurationRecovery().withDatabaseRecovery{access->access.ensureSynchronizationInspection();action(access)}
    private fun configurationLocations()=storage.retainedPaths().flatMap{ConfigurationSyncLocations.list(it,DatabaseRecoveryManager::syncDirectory)}
    private fun configurationProfile(location:ConfigurationSyncLocation):Pair<HistorySyncJobStore,HistorySyncJobProfile> {
        val store=jobs(location.paths);val profile=store.profiles().singleOrNull{
            it.slot==location.client.slot && it.remote.workspace==location.client.workspace}?:throw HistorySyncJobUnavailable()
        return store to profile
    }
    private fun configurationJournal(location:ConfigurationSyncLocation,key:HistorySyncKey)=ConfigurationSyncTransactionJournal(
        location.ciphertext,location.metadata,location.client.workspace,location.client.binding,key,DatabaseRecoveryManager::syncDirectory)
    /** Used under the manual recovery operation mutex. An unreadable retained journal is not empty. */
    internal fun blocksDatabaseReplacement():Boolean=try {
        configurationLocations().any{location->val (store,profile)=configurationProfile(location)
            store.credentials(profile).use{configurationJournal(location,it.key).current()?.phase?.pending==true}}
    }catch(_:Exception){true}
    internal suspend fun <T> ownerBoundary(action:suspend ()->T):T=admission.change {
        cancelRequests();action()
    }
    internal fun ownerWorkspaces():Map<String,String> {
        val witnessed=runCatching{clients.identities().associate{it.slot to it.workspace}}.getOrDefault(emptyMap())
        return witnessed+storage.retainedProfiles().associate{it.slot to it.remote.workspace}
    }
    internal suspend fun ownerKey(source:HistorySyncOwnerToken,workspace:String,action:suspend (HistorySyncKey)->Unit)=withContext(Dispatchers.IO) {
        val paths=storage.paths(source.namespace);check(paths.jobs.isDirectory)
        val store=jobs(paths);val profile=store.profiles().singleOrNull{it.slot==source.slot && it.remote.workspace==workspace}?:throw HistorySyncJobUnavailable()
        store.credentials(profile).use{action(it.key)}
    }
    fun active()=jobs.active()
    private fun reviewScope(profile:HistorySyncJobProfile,binding:String)=
        HistorySyncReviewScope(profile.slot,profile.remote.workspace,binding,profile.revision)
    private fun reviewStore(profile:HistorySyncJobProfile,binding:String,create:Boolean=false):HistorySyncReviewStore? {
        val client=clients.all().singleOrNull{it.slot==profile.slot && it.binding==binding}?:return null
        val root=File(clients.directory(client),"reviews")
        if(!create && !root.exists())return null
        return HistorySyncReviewStore(root,File(context.cacheDir,"history-sync-review"),
            reviewScope(profile,binding),DatabaseRecoveryManager::syncDirectory,configurationSupported=true)
    }
    private fun reload() {
        savedMetadata.value=jobs.profiles();val profile=jobs.active();metadata.value=profile
        reviewMetadata.value=null
        if(profile!=null)try {
            val store=reviewStore(profile,binding())
            if(store?.pending()==true)jobs.credentials(profile).use{lease->
                reviewMetadata.value=store.current(lease.key)
                if(reviewMetadata.value!=null && current.value.phase !in setOf(HistorySyncPhase.RUNNING,HistorySyncPhase.QUEUED))
                    current.value=HistorySyncState(HistorySyncPhase.CONFLICTS,conflicts=reviewMetadata.value!!.count)
            }
        }catch(error:Exception) {
            // A read-only comparison must never block a healthy canonical DB startup.
            current.value=if(error is HistorySyncJobUnavailable)failure(error)
                else HistorySyncState(HistorySyncPhase.FAILED,issue=HistorySyncIssue.REVIEW_UNAVAILABLE)
        }
    }
    fun hasPendingReview(profile:HistorySyncJobProfile):Boolean=reviewStore(profile,binding())?.pending()==true
    private fun busy(delta:Int)=synchronized(settingsLock){settingsCount+=delta;check(settingsCount>=0);mutableSettingsBusy.value=settingsCount!=0}
    private fun failure(error:Throwable)=HistorySyncState(
        phase=if(error is HistorySyncBusy || error is AgentMaintenanceBusy)HistorySyncPhase.WAITING else HistorySyncPhase.FAILED,
        issue=when(error) {
            is HistorySyncBusy,is AgentMaintenanceBusy->HistorySyncIssue.BUSY
            is HistorySyncOwnerPasswordMismatch,is javax.crypto.BadPaddingException->HistorySyncIssue.WRONG_PASSWORD
            is HistorySyncJobUnavailable->HistorySyncIssue.KEY_UNAVAILABLE
            is HistorySyncOutdated->HistorySyncIssue.OUTDATED
            is HistorySyncStalePreview->HistorySyncIssue.REVIEW_STALE
            is HistorySyncReviewUnavailable->HistorySyncIssue.REVIEW_UNAVAILABLE
            is HistorySyncInvalidSelection->HistorySyncIssue.SELECTION_INVALID
            is HistorySyncGraphInvalid->HistorySyncIssue.INVALID_HISTORY
            is HistorySyncHttpFailure,is java.io.IOException->HistorySyncIssue.SERVER
            is IllegalArgumentException->HistorySyncIssue.INVALID_SETTINGS
            else->HistorySyncIssue.LOCAL_STORAGE
        },httpCode=(error as? HistorySyncHttpFailure)?.code?:0)
    fun reportWorkFailure(error:Throwable,retry:Boolean=false) {
        if(error is HistorySyncBusy && current.value.phase==HistorySyncPhase.RUNNING)return
        current.value=failure(error).let{if(retry)it.copy(phase=HistorySyncPhase.WAITING)else it}
    }
    private fun request(password:CharArray?=null,action:suspend ()->Unit):Job {
        busy(1)
        val job=uiScope.launch {
            try{action()}
            catch(_:HistorySyncSuperseded){} // A newer explicit action owns the UI result.
            catch(cancelled:CancellationException){throw cancelled}
            catch(error:Exception){current.value=failure(error)}
        }
        job.invokeOnCompletion{password?.fill('\u0000');busy(-1)}
        return job
    }
    fun refreshProfile()=request{reload()}
    fun requestConfigure(remote:HistorySyncRemoteConfig,password:CharArray,httpPassword:String,revision:Long?,
        enabled:Boolean,background:Boolean,unmetered:Boolean,intervalMinutes:Long,keepHttpIfBlank:Boolean=false,
        configurationScopes:Set<ConfigurationSyncScope>?=null)=request(password) {
        configure(remote,password,httpPassword,revision,enabled,background,unmetered,intervalMinutes,keepHttpIfBlank,configurationScopes)
    }
    fun requestScheduling(profile:HistorySyncJobProfile,enabled:Boolean,background:Boolean,unmetered:Boolean,intervalMinutes:Long,
        configurationScopes:Set<ConfigurationSyncScope> = profile.configurationScopes)=request {
        scheduling(profile,enabled,background,unmetered,intervalMinutes,configurationScopes)
    }
    fun requestManual()=request {
        recovery().gate.requireReady();val profile=checkNotNull(jobs.active());check(profile.enabled)
        current.value=HistorySyncState(HistorySyncPhase.QUEUED);enqueueManual()
    }
    fun requestResolve(review:HistorySyncReview,choices:Map<HistorySyncRecordKey,HistorySyncSide>,
        configurationChoices:Map<ConfigurationSyncKey,HistorySyncSide> = emptyMap())=request {
        val prepared=admission.change{withConfiguration {access->
            recovery().gate.requireReady();verifyRetained(access)
            val profile=checkNotNull(jobs.active())
            if(review.scope!=reviewScope(profile,binding()))throw HistorySyncOutdated()
            if(!profile.enabled)throw HistorySyncOutdated()
            val store=checkNotNull(reviewStore(profile,review.scope.binding))
            profile to jobs.credentials(profile).use{store.decisionsWithConfiguration(review,choices,configurationChoices,it.key)}
        }}
        current.value=HistorySyncState(HistorySyncPhase.QUEUED);enqueueResolved(prepared.first,prepared.second)
    }
    suspend fun openReview(review:HistorySyncReview):HistorySyncReviewReader {
        var opened:HistorySyncReviewReader?=null
        try{return withContext(Dispatchers.IO) {
            recovery().gate.requireReady();val profile=checkNotNull(jobs.active())
            if(profile.slot!=review.scope.slot || binding()!=review.scope.binding)throw HistorySyncOutdated()
            val store=checkNotNull(reviewStore(profile,review.scope.binding))
            jobs.credentials(profile).use{lease->
                val coroutine=currentCoroutineContext()
                store.open(review,lease.key){coroutine.ensureActive()}.also{opened=it;coroutine.ensureActive()}
            }
        }}catch(error:Throwable){opened?.close();throw error}
    }
    fun requestDisable()=request{disable()}
    fun requestReconnect(remote:HistorySyncRemoteConfig,password:CharArray,httpPassword:String):Job {
        val ticket=synchronized(settingsLock){reconnectTicket=Math.addExact(reconnectTicket,1);reconnectTicket}
        reconnectPlan=null;reconnectMetadata.value=null
        return request(password) {try{prepareReconnect(remote,password,httpPassword,ticket)}finally{
            if(reconnectPlan==null && recovery().state.value.phase==StoragePhase.READY)runCatching{restoreWork()}
        }}
    }
    fun requestConfirmReconnect(id:String):Job {
        synchronized(settingsLock){if(reconnectConfirming)return uiScope.launch{};reconnectConfirming=true}
        return request{confirmReconnect(id)}.also{it.invokeOnCompletion{synchronized(settingsLock){reconnectConfirming=false}}}
    }
    fun requestSelect(profile:HistorySyncJobProfile)=request{mutation {
        recovery().gate.requireReady();verifyRetained(it);jobs.select(profile)
        reload();current.value=HistorySyncState()
    }}
    fun requestStop()=request{mutation {
        // Bump the ticket too: even an uncancelled stale OS request cannot restart this occurrence.
        jobs.active()?.let{jobs.scheduling(it,it.enabled,it.background,it.unmetered,it.intervalMinutes)}
        reload();current.value=HistorySyncState(HistorySyncPhase.CANCELLED)
    }}
    /** Storage failure: cancel synchronously before maintenance can drain queued agent input. */
    fun invalidate(){admission.invalidate()}
    private suspend fun <T> mutation(action:suspend (DatabaseConfigurationRecovery)->T):T=admission.change {
        var schedulerFailed=false
        withContext(NonCancellable){try{cancelRequests()}catch(_:Exception){schedulerFailed=true}}
        try{withConfiguration{action(it)}}
        finally{withContext(NonCancellable) {
            runCatching{reload()}
            if(recovery().state.value.phase==StoragePhase.READY)try{restoreWork()}catch(_:Exception){schedulerFailed=true}
            if(schedulerFailed)current.value=HistorySyncState(HistorySyncPhase.FAILED,issue=HistorySyncIssue.SCHEDULER)
        }}
    }
    private fun binding():String {
        val manager=recovery();val selected=manager.selection.read()
        check(selected.initialized && manager.selection.database(selected.active).isFile)
        return HistorySyncHashes.bytes((selected.active+"\n"+selected.revision+"\n"+
            checkNotNull(manager.selection.rawFingerprint())).toByteArray(Charsets.UTF_8))
    }
    private fun requireCurrent(profile:HistorySyncJobProfile,expectedBinding:String) {
        recovery().gate.requireReady()
        check(jobs.active()==profile && binding()==expectedBinding){"Synchronization selection changed"}
    }
    private suspend fun fingerprint():String=database().withTransaction {
        val identity=HistorySyncNativeIdentity();RoomArchiveExportSource(database(),completeState=true).capture(identity);identity.finish()
    }
    internal suspend fun ownerIntentCurrent():HistorySyncIntentCurrent?=withContext(Dispatchers.IO) {
        suspend fun read():HistorySyncIntentCurrent {val before=binding();val value=fingerprint();check(binding()==before);return HistorySyncIntentCurrent(before,value)}
        val state=recovery().state.value
        when {
            state.phase==StoragePhase.READY->read()
            state.phase==StoragePhase.BLOCKED && state.problem==StorageProblem.HISTORY_SYNC->recovery().allowHistorySyncOpen{read()}
            else->null
        }
    }
    private fun participant(client:HistorySyncClient,key:HistorySyncKey):HistorySyncScheduleCoordinator {
        val journal=HistorySyncScheduleJournal(File(clients.directory(client),"schedules"),client.workspace,client.binding,key,
            DatabaseRecoveryManager::syncDirectory)
        return HistorySyncScheduleCoordinator(journal,HistorySyncFeatureSchedules(features()),::fingerprint,::binding,
            {action->database().withTransaction{action()}},{recovery().blockHistorySync()})
    }
    private fun configurationParticipant()=RoomConfigurationSyncParticipant(context,database(),settings(),{
        val selected=recovery().selection.read()
        ConfigurationBinding(selected.active,selected.revision,checkNotNull(recovery().selection.rawFingerprint()))
    },::binding,HistorySyncFeatureSchedules(features()))
    private fun configurationCommit(location:ConfigurationSyncLocation,key:HistorySyncKey,scopes:Set<ConfigurationSyncScope>,
        mayMutate:()->Unit={})=HistorySyncConfigurationCommit(configurationJournal(location,key),configurationParticipant(),scopes,
            maintenance={it()},mayMutate=mayMutate,blocked={recovery().blockHistorySync()})
    /** Invoked before storage READY. No engine/provider/tool/Termux is initialized here. */
    suspend fun startup()=withContext(Dispatchers.IO){admission.change {withConfiguration{access->storage.resume();verifyRetained(access);reload()}}}
    private suspend fun verifyRetained(access:DatabaseConfigurationRecovery) {
        try{startupLocked(access)}
        catch(cancelled:CancellationException){throw cancelled}
        catch(busy:HistorySyncBusy){throw busy}
        catch(error:Throwable){recovery().blockHistorySync();runCatching{reload()};throw error}
    }
    private suspend fun startupLocked(access:DatabaseConfigurationRecovery) {
        access.ensureSynchronizationInspection()
        val retained=clients.all();val profiles=jobs.profiles().associateBy{it.slot}
        for(client in retained) {
            val profile=checkNotNull(profiles[client.slot]);check(profile.remote.workspace==client.workspace)
            val journal=HistorySyncScheduleJournal(File(clients.directory(client),"schedules"),client.workspace,client.binding,null,
                DatabaseRecoveryManager::syncDirectory)
            if(journal.status()?.pending==true) {
                check(binding()==client.binding){"Pending synchronization belongs to a different database selection"}
                jobs.credentials(profile).use{participant(client,it.key).startup()}
            }
        }
        for(location in configurationLocations()) {
            val (store,profile)=configurationProfile(location)
            store.credentials(profile).use{lease->
                val journal=configurationJournal(location,lease.key)
                val record=journal.current()
                if(record?.phase?.pending==true) {
                    if(configurationGate.currentOwner?.let{it!=record.id}==true)throw HistorySyncBusy()
                    access.ensureSynchronizationRecovery(setOf(record.id))
                    check(binding()==location.client.binding){"Pending configuration belongs to another database selection"}
                    configurationCommit(location,lease.key,record.before.scopes).startup()
                }
            }
        }
        if(configurationGate.currentOwner!=null)throw HistorySyncBusy()
        access.ensureSynchronizationRecovery(emptySet())
    }
    suspend fun configure(remote:HistorySyncRemoteConfig,ownerPassword:CharArray,httpPassword:String,
        expectedRevision:Long?,enabled:Boolean=true,background:Boolean=false,unmetered:Boolean=true,intervalMinutes:Long=60,
        keepHttpIfBlank:Boolean=false,configurationScopes:Set<ConfigurationSyncScope>?=null):HistorySyncJobProfile {
        try{return withContext(Dispatchers.IO){mutation {access->
            recovery().gate.requireReady();verifyRetained(access)
            // Connection metadata does not mutate chat history and must not stop an active model.
            // admission.change already joined all old synchronization users of these credentials.
            HistorySyncKey.fromPassword(remote.workspace,ownerPassword).use{key->
                val previous=jobs.profiles().singleOrNull{it.slot==HistorySyncJobStore.slot(remote)}
                if(previous?.revision!=expectedRevision)throw HistorySyncOutdated()
                val password=if(keepHttpIfBlank && httpPassword.isEmpty() && previous!=null)
                    jobs.credentials(previous).use{it.transportPassword} else httpPassword
                val scratch=File(context.cacheDir,"history-sync-verify").apply{check(isDirectory || mkdirs())}
                HistorySyncRemoteVerification.read(HistorySyncProtocol(HistorySyncTransport(),remote,password,key,scratch,
                    previous?.writer?:java.util.UUID.randomUUID().toString()),remote.workspace,scratch,configurationSupported=true).close()
                jobs.configure(remote,key,password,expectedRevision,enabled,background,unmetered,intervalMinutes,
                    configurationScopes=configurationScopes)
            }.also{reload();current.value=HistorySyncState()}
        }}}finally{ownerPassword.fill('\u0000')}
    }
    suspend fun scheduling(profile:HistorySyncJobProfile,enabled:Boolean,background:Boolean,unmetered:Boolean,intervalMinutes:Long,
        configurationScopes:Set<ConfigurationSyncScope> = profile.configurationScopes)=
        withContext(Dispatchers.IO){mutation {access->
            recovery().gate.requireReady();verifyRetained(access)
            if(jobs.active()!=profile)throw HistorySyncOutdated()
            jobs.scheduling(profile,enabled,background,unmetered,intervalMinutes,configurationScopes).also{reload();current.value=HistorySyncState()}
        }}
    /** Ignores the edited form and works without decrypting an unavailable wrapping key. */
    suspend fun disable()=withContext(Dispatchers.IO){mutation {
        val active=jobs.active()?:return@mutation
        jobs.scheduling(active,false,false,active.unmetered,active.intervalMinutes)
        reload();current.value=HistorySyncState()
    }}
    /** Owner can rewrap an unavailable device key without opening chat DB or discarding encrypted state. */
    suspend fun restoreKey(profile:HistorySyncJobProfile,ownerPassword:CharArray,httpPassword:String) {
        try{withContext(Dispatchers.IO){admission.change {withConfiguration {
            check(recovery().state.value.problem==StorageProblem.HISTORY_SYNC)
            HistorySyncKey.fromPassword(profile.remote.workspace,ownerPassword).use{key->
                val store=jobs(storage.paths(profile.clientEpoch))
                check(profile in store.profiles()){"Retained profile changed before key recovery"}
                // Recover the key, not unauthenticated metadata consent. Re-enable transfer explicitly later.
                store.configure(profile.remote,key,httpPassword,profile.revision,profile.enabled,background=false,
                    unmetered=profile.unmetered,intervalMinutes=profile.intervalMinutes,select=false,configurationScopes=emptySet())
            }
        }}}}finally{ownerPassword.fill('\u0000')}
    }
    suspend fun resume()=withContext(Dispatchers.IO){admission.change {withConfiguration {access->
        recovery().allowHistorySyncOpen{storage.resume();verifyRetained(access)}
        recovery().gate.switched(recovery().selection.read().active)
    }}}
    private suspend fun reconnectBoundary(action:suspend ()->Unit)=admission.change {
        cancelRequests();withConfiguration {access->
        // A new namespace must not hide an unresolved operation from either side of the backup boundary.
        check(!blocksDatabaseReplacement()){"Finish retained configuration synchronization before reconnecting"}
        access.ensureSynchronizationRecovery(emptySet())
        val id="sync-reconnect-"+java.util.UUID.randomUUID();configurationGate.freeze(id)
        try{configurationGate.owned(id) {
            val schedules=features().historySyncScheduleGate;schedules.freeze(id)
            try{schedules.owned(id) {
                val manager=recovery()
                if(manager.state.value.phase==StoragePhase.READY)maintenance{action()}
                else {
                    check(manager.state.value.phase==StoragePhase.BLOCKED && manager.state.value.problem==StorageProblem.HISTORY_SYNC)
                    manager.allowHistorySyncOpen{manager.quiesceHistorySyncOwner();action()}
                }
            }}finally{schedules.release(id)}
        }}finally{configurationGate.release(id)}
        }
    }
    private suspend fun reconnectBaseline():String=if(recovery().state.value.phase==StoragePhase.READY)
        recovery().historyOwnerBaseline() else recovery().historySyncOwnerBaseline()
    private fun reconnectTarget(workspace:String,scratch:File):RoomHistorySyncTarget {
        val external=object:HistorySyncExternalCommit {
            override fun capture()=HistorySyncFeatureSchedules(features()).capture()
            override suspend fun apply(expected:HistorySyncScheduleCapture,desired:List<com.forgemind.app.scheduling.ScheduledPrompt>,
                change:HistorySyncDatabaseChange,database:suspend ()->Unit):Unit=error("Reconnect preview is read-only")
        }
        return RoomHistorySyncTarget(context,database(),knowledge(),workspace,scratch,external,{},maintenance={it()})
    }
    /** Stages a new namespace, authenticated server and encrypted local preimage. No old route is changed. */
    private suspend fun prepareReconnect(remote:HistorySyncRemoteConfig,password:CharArray,httpPassword:String,ticket:Long) {
        try{reconnectBoundary {
            if(ticket!=reconnectTicket)throw HistorySyncSuperseded()
            remote.validate();reconnectPlan=null;reconnectMetadata.value=null
            val scratch=File(context.cacheDir,"history-sync-reconnect").apply{check(isDirectory || mkdirs())}
            HistorySyncKey.fromPassword(remote.workspace,password).use{key->
                val writer=java.util.UUID.randomUUID().toString()
                val protocol=HistorySyncProtocol(HistorySyncTransport(),remote,httpPassword,key,scratch,writer)
                HistorySyncRemoteVerification.read(protocol,remote.workspace,scratch,configurationSupported=true).use{verified->
                    if(ticket!=reconnectTicket)throw HistorySyncSuperseded()
                    val before=reconnectBaseline();val binding=binding()
                    val target=reconnectTarget(remote.workspace,scratch)
                    target.availableSources(null,verified.snapshot)
                    target.capture().use{local->
                        HistorySyncNativeGraph.validate(local,scratch)
                        val draft=storage.begin();val store=jobs(draft.paths)
                        val profile=store.configure(remote,key,httpPassword,null,enabled=true,background=false)
                        val client=HistorySyncClient(profile.slot,remote.workspace,binding)
                        val directory=clients(draft.paths).register(client)
                        val cursor=HistorySyncFileCursor(File(directory,"cursor"),scratch,remote.workspace,binding,key,DatabaseRecoveryManager::syncDirectory)
                        check(cursor.load()==null)
                        val zip=File(scratch,"reconnect-local-"+java.util.UUID.randomUUID()+".zip")
                        try{local.write(zip);cursor.retainLocalSnapshot(zip)}finally{zip.delete()}
                        val file=checkNotNull(File(directory,"cursor").listFiles()).single{it.extension=="before"}
                        val token=HistorySyncOwnerToken(profile.slot,binding,file.nameWithoutExtension,HistorySyncOwnerRole.BEFORE,
                            HistorySyncHashes.file(file),file.length(),file.lastModified(),remote.workspace,draft.paths.epoch)
                        val record=HistorySyncReconnectReceipt(epoch=checkNotNull(draft.paths.epoch),profile=profile,binding=binding,
                            nativeFingerprint=before,snapshotFingerprint=local.fingerprint(),preimage=token,
                            jobRouteSha256=HistorySyncHashes.file(draft.paths.jobRoute),clientRouteSha256=HistorySyncHashes.file(draft.paths.clientRoute),
                            remoteHead=verified.head?.pointer?.current,remoteEtag=verified.head?.etag)
                        check(reconnectBaseline()==before);storage.seal(draft,record)
                        val preview=HistorySyncReconnectPreview(record.epoch,remote,local.count(com.forgemind.app.data.archive.ArchiveKind.Sessions),
                            local.count(com.forgemind.app.data.archive.ArchiveKind.Messages),verified.snapshot.count(com.forgemind.app.data.archive.ArchiveKind.Sessions),
                            verified.snapshot.count(com.forgemind.app.data.archive.ArchiveKind.Messages))
                        synchronized(settingsLock){
                            if(ticket!=reconnectTicket)throw HistorySyncSuperseded()
                            reconnectPlan=ReconnectPlan(draft,record,verified.head,preview);reconnectMetadata.value=preview
                        }
                    }
                }
            }
        }}finally{password.fill('\u0000')}
    }
    private suspend fun confirmReconnect(id:String)=reconnectBoundary {
        val plan=reconnectPlan?.takeIf{it.preview.id==id}?:throw HistorySyncOutdated()
        check(reconnectBaseline()==plan.receipt.nativeFingerprint && binding()==plan.receipt.binding){"Local data changed after reconnection review"}
        val scratch=File(context.cacheDir,"history-sync-reconnect").apply{check(isDirectory || mkdirs())}
        jobs(plan.draft.paths).credentials(plan.receipt.profile).use{lease->
            val protocol=HistorySyncProtocol(HistorySyncTransport(),plan.receipt.profile.remote,lease.transportPassword,lease.key,scratch,plan.receipt.profile.writer)
            HistorySyncRemoteVerification.requireSame(protocol,plan.head)
            val token=plan.receipt.preimage
            val directory=clients(plan.draft.paths).directory(HistorySyncClient(token.slot,checkNotNull(token.workspace),token.binding))
            HistorySyncFileCursor(File(directory,"cursor"),scratch,checkNotNull(token.workspace),token.binding,lease.key,DatabaseRecoveryManager::syncDirectory)
                .retainedBefore(token.id,token.sha256).use{before->
                    check(before.fingerprint()==plan.receipt.snapshotFingerprint)
                    val target=reconnectTarget(checkNotNull(token.workspace),scratch);target.availableSources(before,before)
                    target.capture().use{check(it.fingerprint()==plan.receipt.snapshotFingerprint){"History or attachment bytes changed after reconnection review"}}
                }
        }
        check(reconnectPlan===plan && reconnectBaseline()==plan.receipt.nativeFingerprint)
        withContext(NonCancellable) {
            storage.activate(plan.draft);reconnectPlan=null;reconnectMetadata.value=plan.preview.copy(committed=true)
            if(recovery().state.value.phase==StoragePhase.BLOCKED)recovery().gate.switched(recovery().selection.read().active)
            else {reload();current.value=HistorySyncState()}
        }
    }
    suspend fun synchronize(resolution:HistorySyncResolution?=null,expected:HistorySyncJobProfile?=null,
        decision:HistorySyncDecisionRef?=null):HistorySyncResult=withContext(Dispatchers.IO){admission.run {ticket->withConfiguration {access->
        recovery().gate.requireReady();verifyRetained(access)
        val selected=jobs.active()
        if(expected!=null && expected!=selected)throw HistorySyncOutdated()
        val profile=checkNotNull(selected){"Configure synchronization first"};check(profile.enabled)
        require(resolution==null || decision==null)
        admission.requireCurrent(ticket)
        val binding=binding();val client=HistorySyncClient(profile.slot,profile.remote.workspace,binding)
        val directory=clients.register(client);val scratch=File(context.cacheDir,"history-sync").apply{check(isDirectory || mkdirs())}
        current.value=HistorySyncState(HistorySyncPhase.RUNNING)
        try {
            jobs.credentials(profile).use{lease->
                val reviews=checkNotNull(reviewStore(profile,binding,create=true))
                val previous=try{reviews.current(lease.key)}catch(error:Exception) {
                    if(decision!=null)throw HistorySyncReviewUnavailable()
                    null // A fresh explicit manual comparison may replace UI routing, retaining old encrypted files.
                }
                val resolved=if(decision!=null)reviews.resolution(decision,lease.key)else resolution
                var completed:HistorySyncResult?=null
                maintenance {
                    admission.requireCurrent(ticket);requireCurrent(profile,binding)
                    // The real engine maintenance lease covers capture, upload, native apply AND cursor commit.
                    // The native adapter re-enters this already-owned boundary, never a second engine lease.
                    val local=RoomHistorySyncTarget(context,database(),knowledge(),client.workspace,scratch,participant(client,lease.key),
                        {admission.requireCurrent(ticket);requireCurrent(profile,binding)},
                        maintenance={action->admission.requireCurrent(ticket);requireCurrent(profile,binding);action()},
                        configuration=if(profile.configurationScopes.isEmpty())null else configurationCommit(
                            ConfigurationSyncLocations.forClient(storage.current(),client),lease.key,profile.configurationScopes){
                            admission.requireCurrent(ticket);requireCurrent(profile,binding)},allowUnobservedConfiguration=true)
                    val protocol=HistorySyncProtocol(HistorySyncTransport(),profile.remote,lease.transportPassword,lease.key,scratch,profile.writer)
                    val cursor=HistorySyncFileCursor(File(directory,"cursor"),scratch,client.workspace,binding,lease.key,
                        DatabaseRecoveryManager::syncDirectory,configurationSupported=true)
                    completed=HistorySyncEngine(client.workspace,protocol,local,cursor,scratch,configurationSupported=true,
                        configurationReview={token,history,configuration,a,b->
                            admission.requireCurrent(ticket);requireCurrent(profile,binding)
                            val coroutine=currentCoroutineContext()
                            reviewMetadata.value=reviews.saveWithConfiguration(token,history,configuration,a,b,lease.key){coroutine.ensureActive()}
                        },review={token,conflicts,a,b->
                        admission.requireCurrent(ticket);requireCurrent(profile,binding)
                        val coroutine=currentCoroutineContext()
                        reviewMetadata.value=reviews.save(token,conflicts,a,b,lease.key){coroutine.ensureActive()}
                    }).synchronize(resolved)
                    admission.requireCurrent(ticket);requireCurrent(profile,binding)
                    reviews.resolved(previous?.id);reviewMetadata.value=null
                    reconcileSchedules()
                }
                checkNotNull(completed).also{current.value=HistorySyncState(HistorySyncPhase.COMPLETE,records=it.records)}
            }
        }catch(error:HistorySyncConflicts){current.value=HistorySyncState(HistorySyncPhase.CONFLICTS,error.count);throw error}
        catch(error:HistorySyncStalePreview){current.value=HistorySyncState(HistorySyncPhase.CONFLICTS,
            conflicts=reviewMetadata.value?.count?:0,issue=HistorySyncIssue.REVIEW_STALE);throw error}
        catch(error:HistorySyncInvalidSelection){current.value=HistorySyncState(HistorySyncPhase.CONFLICTS,
            conflicts=reviewMetadata.value?.count?:0,issue=HistorySyncIssue.SELECTION_INVALID);throw error}
        catch(error:CancellationException){current.value=HistorySyncState(HistorySyncPhase.CANCELLED);throw error}
        catch(error:Throwable){current.value=failure(error);throw error}
    }}}
}
