package com.forgemind.app.data.config



import android.content.Context

import com.forgemind.app.data.credentials.AndroidProtectedStoreGenerations

import com.forgemind.app.data.credentials.CredentialVault

import com.forgemind.app.data.db.ForgeMindDatabase

import com.forgemind.app.data.prefs.SettingsRepository

import com.forgemind.app.data.recovery.DatabaseRecoveryManager

import com.forgemind.app.data.recovery.StoragePhase

import com.forgemind.app.data.recovery.StorageProblem

import com.forgemind.app.data.skills.SkillRepository

import kotlinx.coroutines.Dispatchers

import kotlinx.coroutines.NonCancellable

import kotlinx.coroutines.sync.Mutex

import kotlinx.coroutines.sync.withLock

import kotlinx.coroutines.withContext

import java.io.ByteArrayOutputStream

import java.io.OutputStream



data class ConfigurationRecoveryStatus(val pending:Boolean=false,val rollback:Boolean=false,val retained:Boolean=false,

    val unavailable:Boolean=false,val ownerRecoverable:Boolean=false,val ownerPending:Boolean=false,val operation:String?=null)



/** Owned by the application, never a chat, and usable without a MainViewModel. */

class ConfigurationRecoveryManager(private val context:Context,private val database:()->ForgeMindDatabase,

    private val recovery:()->DatabaseRecoveryManager,private val settings:()->SettingsRepository,

    private val credentials:()->CredentialVault,private val skills:()->SkillRepository,
    private val synchronizationPending:()->Boolean={false}) {

    private val mutex=Mutex()

    private val files by lazy{AndroidConfigurationStore.files(context)}

    private val ownerFiles by lazy{AndroidConfigurationStore.ownerFiles(context)}

    private val generations by lazy{AndroidProtectedStoreGenerations.get(context)}

    private val gate=AndroidConfigurationStore.gate(context)

    private fun binding():ConfigurationBinding {

        val selected=recovery().selection.read()

        check(selected.initialized && recovery().selection.database(selected.active).isFile)

        return ConfigurationBinding(selected.active,selected.revision,checkNotNull(recovery().selection.rawFingerprint()))

    }

    private fun coordinator(startup:Boolean)=ConfigurationCoordinator(gate,files,::binding,

        RoomConfigurationTarget(context,database(),settings(),credentials(),skills()),

        block={if(!startup)recovery().blockConfiguration()},

        completed={if(!startup)recovery().gate.switched(binding().database)})

    private fun ownerRestorer(startup:Boolean)=ConfigurationOwnerRestorer(ownerFiles,files,generations,::binding){rollback->

        coordinator(startup).resume(rollback)

    }

    private suspend fun claimOwner(intent:ConfigurationOwnerRestoreIntent)=gate.claimOwnerRecovery(intent)
    /** Owner-only review; never opens the canonical chat database or retains the password. */
    suspend fun previewForDatabaseRecovery(uri:android.net.Uri,password:CharArray):ConfigurationPreview {
        var opened:ConfigurationPreview?=null
        try{return withContext(Dispatchers.IO) {
            require(uri.scheme=="content")
            val source=requireNotNull(context.contentResolver.openInputStream(uri)).use {
                com.forgemind.app.data.archive.SettingsBackupCipher.readBounded(it)
            }
            try{ConfigurationDocuments.preview(source,password,settings()::validatePortableSettings).also{opened=it}}
            finally{source.fill(0)}
        }}catch(error:Throwable){opened?.close();throw error}
        finally{password.fill('\u0000')}
    }

    /** Serialize database/settings recovery with imports and password-based owner recovery. */
    internal suspend fun <T> withDatabaseRecovery(action:suspend (DatabaseConfigurationRecovery)->T):T=
        withContext(Dispatchers.IO){mutex.withLock {
            action(DatabaseConfigurationRecovery(context,recovery().selection,files,gate,settings,credentials,skills,ownerPending={
                ownerFiles.current()?.pending==true
            },synchronizationPending=synchronizationPending))
        }}

    /** Serialize sync with configuration/database recovery without holding a shared write lease.
     * The native commit must acquire its own exclusive gate after network capture and planning.
     */
    internal suspend fun <T> withHistorySynchronization(action:suspend ()->T):T=
        withDatabaseRecovery{access->access.ensureCanStart();action()}

    internal suspend fun <T> withOwnerDatabaseRecovery(id:String,action:suspend (DatabaseConfigurationRecovery)->T):T=
        withContext(Dispatchers.IO){mutex.withLock {
            val access=DatabaseConfigurationRecovery(context,recovery().selection,files,gate,settings,credentials,skills,ownerPending={
                ownerFiles.current()?.pending==true
            },synchronizationPending=synchronizationPending)
            access.ensureCanStart();gate.freeze(id)
            try{gate.owned(id){action(access.forOwner(id))}}finally{gate.release(id)}
        }}

    suspend fun startup()=withContext(Dispatchers.IO){mutex.withLock {

        // Protected startup runs first. Both candidates were durable before this decision was committed.

        ownerFiles.current()?.takeIf{it.pending}?.let{intent->

            check(intent.binding==binding());claimOwner(intent)

            gate.owned(intent.id){ownerRestorer(startup=true).finish()}

            gate.release(intent.id)

        }

        val state=files.current()?:return@withLock

        if(!state.pending)return@withLock

        check(state.binding==binding())

        coordinator(startup=true).startup()

        // Startup has not published any caches or actions yet.

        gate.release(state.id)

    }}

    fun status():ConfigurationRecoveryStatus=try {

        val owner=ownerFiles.current()

        files.current()?.let{state->ConfigurationRecoveryStatus(

            pending=state.pending || owner?.pending==true,

            rollback=if(owner?.pending==true)owner.rollback else state.phase==ConfigurationPhase.ROLLING_BACK,

            retained=true,ownerRecoverable=state.pending && owner?.pending!=true && state.ownerBefore!=null && state.ownerAfter!=null,

            ownerPending=owner?.pending==true,operation=if(owner?.pending==true)owner.id else state.id)

        }?:ConfigurationRecoveryStatus(unavailable=owner?.pending==true)

    }catch(_:Exception){ConfigurationRecoveryStatus(unavailable=true)}

    suspend fun apply(preview:ConfigurationPreview)=withContext(Dispatchers.IO+NonCancellable){mutex.withLock {

        check(recovery().state.value.phase==StoragePhase.READY && ownerFiles.current()?.pending!=true)

        val coordinator=coordinator(false)

        coordinator.prepare(preview)

        recovery().blockConfiguration()

        coordinator.resume()

    }}

    suspend fun resume(rollback:Boolean)=withContext(Dispatchers.IO+NonCancellable){mutex.withLock {

        check(recovery().state.value.problem==StorageProblem.CONFIGURATION)

        val owner=ownerFiles.current()?.takeIf{it.pending}

        if(owner!=null) {

            check(!rollback || owner.rollback){"Owner recovery direction is already committed"}

            check(owner.binding==binding());claimOwner(owner)

            recovery().allowConfigurationOpen {gate.owned(owner.id){ownerRestorer(startup=false).finish()}}

        }else {

            // While CONFIGURATION is blocked the canonical DB may only be used by its owning recovery.

            recovery().allowConfigurationOpen {coordinator(false).resume(rollback)}

        }

    }}

    /** Password is borrowed only for this call; its mutable buffer is wiped on every exit. */

    suspend fun restoreWithPassword(rollback:Boolean,password:CharArray) {

        try{withContext(Dispatchers.IO+NonCancellable){mutex.withLock {

            check(recovery().state.value.problem==StorageProblem.CONFIGURATION && ownerFiles.current()?.pending!=true)

            val original=checkNotNull(files.current());check(original.pending && original.binding==binding())

            fun retained(role:ConfigurationOwnerRole,digest:String?):ByteArray {

                requireNotNull(digest)

                val entry=files.ownerFiles.list().single{it.token.id==original.id && it.token.role==role && it.token.digest==digest}

                return ByteArrayOutputStream().use{output->files.ownerFiles.export(entry.token,output);output.toByteArray()}

            }

            var before:ByteArray?=null;var after:ByteArray?=null;var source:ByteArray?=null

            try {

                before=retained(ConfigurationOwnerRole.BEFORE,original.ownerBefore)

                after=retained(ConfigurationOwnerRole.AFTER,original.ownerAfter);source=files.original()

                ConfigurationOwnerReview.create(original,before,after,source,password,rollback){settings().validatePortableSettings(it)}.use{review->

                    gate.freeze(original.id)

                    var intent:ConfigurationOwnerRestoreIntent?=null

                    try {

                        gate.owned(original.id) {

                            intent=review.prepare({cipher->AndroidConfigurationStore.files(context,cipher)},generations)

                            ownerRestorer(startup=false).commit(checkNotNull(intent))

                        }

                        val committed=checkNotNull(intent);claimOwner(committed)

                        recovery().allowConfigurationOpen {gate.owned(committed.id){ownerRestorer(startup=false).finish()}}

                    }catch(error:Throwable) {

                        // Fsync failure does not prove that the durable decision was not published.

                        val observed=runCatching{ownerFiles.current()}.getOrNull()

                        if(observed!=null && observed.id==intent?.id && gate.currentOwner==original.id)claimOwner(observed)

                        recovery().blockConfiguration();throw error

                    }

                }

            }finally{before?.fill(0);after?.fill(0);source?.fill(0)}

        }}}finally{password.fill('\u0000')}

    }

    suspend fun exportOriginal(output:OutputStream)=withContext(Dispatchers.IO){mutex.withLock {

        val bytes=files.original();try{output.write(bytes);output.flush();ConfigurationJournalFiles.hash(bytes)}finally{bytes.fill(0)}

    }}

    suspend fun ownerArtifacts():List<ConfigurationOwnerArtifact> = withContext(Dispatchers.IO){files.ownerFiles.list()}

    suspend fun exportOwnerArtifact(token:ConfigurationOwnerToken,output:OutputStream)=withContext(Dispatchers.IO){files.ownerFiles.export(token,output)}

}

