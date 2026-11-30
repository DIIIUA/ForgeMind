package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.forgemind.app.data.config.*
import com.forgemind.app.data.credentials.*
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.data.skills.*
import com.forgemind.app.data.sync.*
import com.forgemind.app.data.archive.RoomArchiveExportSource
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.prefs.ConversationFeatureStore
import com.forgemind.app.data.recovery.*
import com.forgemind.app.data.knowledge.*
import com.forgemind.app.scheduling.ScheduledPrompt
import androidx.room.withTransaction
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

/** Isolated actual Android Keystore adapter. Compiled only until explicit emulator acceptance. */
class HistorySyncJobKeyScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")){"Synthetic job-key scenario: emulator only"}
            val root=File(targetContext.noBackupFilesDir,"qa-sync-job-"+UUID.randomUUID()).apply{check(mkdirs())}
            val isolated=object:ContextWrapper(targetContext) {
                override fun getApplicationContext():Context=this
                override fun getApplicationInfo()=ApplicationInfo(super.getApplicationInfo()).apply{dataDir=root.absolutePath}
                override fun getFilesDir()=File(root,"files").apply{mkdirs()}
                override fun getNoBackupFilesDir()=File(root,"noBackup").apply{mkdirs()}
                override fun getCacheDir()=File(root,"cache").apply{mkdirs()}
                override fun getDatabasePath(name:String)=File(root,"databases/"+name).apply{parentFile!!.mkdirs()}
                override fun getSharedPreferences(name:String,mode:Int)=targetContext.getSharedPreferences(root.name+"-"+name,mode)
            }
            val remote=HistorySyncRemoteConfig("https://synthetic.invalid/history","synthetic",UUID.randomUUID().toString())
            HistorySyncKey.fromPassword(remote.workspace,"synthetic-owner-password".toCharArray()).use{owner->
                val profile=AndroidHistorySyncJobStore.create(isolated).configure(remote,owner,"SYNTHETIC_HTTP_PASSWORD",null)
                AndroidHistorySyncJobStore.create(isolated).credentials(profile).use{check(it.transportPassword=="SYNTHETIC_HTTP_PASSWORD")}
                val next=AndroidHistorySyncJobStore.create(isolated).scheduling(profile,false,false,true,60)
                check(!next.enabled && !next.background)
            }
            runBlocking{startupCase(isolated,remote)}
            report.putBoolean("actual_keystore_job_key_adapter",true);finish(Activity.RESULT_OK,report)
        }catch(error:Throwable){report.putString("failure",error.stackTraceToString());finish(Activity.RESULT_CANCELED,report)}
    }
    private suspend fun startupCase(context:Context,remote:HistorySyncRemoteConfig) {
        val db=ForgeMindDatabase.build(context);val features=ConversationFeatureStore(context)
        val dataScope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        val dataFile=File(context.filesDir,"datastore/sync-job.preferences_pb").apply{parentFile?.mkdirs()}
        val settings=SettingsRepository(context,PreferenceDataStoreFactory.create(scope=dataScope,produceFile={dataFile}))
        var blocks=0;var startupCalls=0
        lateinit var recovery:DatabaseRecoveryManager
        lateinit var manager:HistorySyncManager
        lateinit var configuration:ConfigurationRecoveryManager
        fun fresh() {
            recovery=DatabaseRecoveryManager(context,{db},{features},{"[]"},{},{blocks++},
                configurationStartup={configuration.startup()},configurationRecovery={configuration},
                historySyncStartup={startupCalls++;manager.startup()})
            configuration=ConfigurationRecoveryManager(context,{db},{recovery},{settings},
                {CredentialVault(AndroidCredentialBackend(context))},
                {SkillRepository(FileSkillBackend(File(context.filesDir,"skills/library.json"),AndroidConfigurationStore.gate(context)))},
                synchronizationPending={manager.blocksDatabaseReplacement()})
            manager=HistorySyncManager(context,{db},{recovery},{features},
                {KnowledgeRepository(db,KnowledgeSourceStore(File(context.filesDir,"knowledge_sources")))},
                maintenance={error("Startup must not initialize the agent")},reconcileSchedules={error("No worker restore before READY")},
                configurationRecovery={configuration},settings={settings})
        }
        try {
            fresh();check(recovery.awaitReady())
            db.sessionDao().upsert(ChatSessionEntity("s","Synthetic",createdAt=1,updatedAt=1))
            val selected=recovery.selection.read()
            val binding=HistorySyncHashes.bytes((selected.active+"\n"+selected.revision+"\n"+
                checkNotNull(recovery.selection.rawFingerprint())).toByteArray(Charsets.UTF_8))
            // Setup is local: the synthetic hostname is never contacted by a native startup scenario.
            val profile=checkNotNull(AndroidHistorySyncJobStore.create(context).active())
            check(manager.profile.value==profile)
            val clients=HistorySyncClients(File(context.noBackupFilesDir,"history-sync/clients"),
                File(context.filesDir,"history-sync/clients.json"),DatabaseRecoveryManager::syncDirectory)
            val client=HistorySyncClient(profile.slot,remote.workspace,binding);val directory=clients.register(client)
            val local=ScheduledPrompt("local","s","Owner task","OWNER_PROMPT","once","2099-01-01T00:00:00Z","UTC")
            features.saveSchedule(local)
            val fingerprint=db.withTransaction {
                val identity=HistorySyncNativeIdentity();RoomArchiveExportSource(db,completeState=true).capture(identity);identity.finish()
            }
            HistorySyncKey.fromPassword(remote.workspace,"synthetic-owner-password".toCharArray()).use{key->
                val journal=HistorySyncScheduleJournal(File(directory,"schedules"),remote.workspace,binding,key,DatabaseRecoveryManager::syncDirectory)
                fun prepare(prompt:String) {
                    val before=HistorySyncSchedulePolicy.capture(features.schedules.value).tasks
                    val desired=listOf(HistorySyncSchedulePolicy.wire(local.copy(prompt=prompt)))
                    journal.prepare(HistorySyncScheduleIntent(id=UUID.randomUUID().toString(),workspace=remote.workspace,
                        binding=binding,beforeDatabase=fingerprint,afterDatabase=fingerprint,expectedLocal="d".repeat(64),
                        before=before,after=HistorySyncSchedulePolicy.after(before,desired)))
                }
                prepare("REMOTE_DISABLED");fresh();check(recovery.awaitReady())
                check(features.schedules.value.single().prompt=="REMOTE_DISABLED" && !features.schedules.value.single().enabled)
                check(journal.status()!!.phase==HistorySyncSchedulePhase.COMPLETE && blocks==0)
                prepare("SECOND_REMOTE_DISABLED")
                val wrapped=File(context.noBackupFilesDir,"history-sync/job-keys/"+profile.generation+".job")
                wrapped.appendText("Synthetic wrapped-key corruption");val retained=wrapped.readBytes()
                fresh();check(!recovery.awaitReady())
                check(recovery.state.value.problem==StorageProblem.HISTORY_SYNC && blocks>0)
                val recoveredPassword="synthetic-owner-password".toCharArray()
                manager.restoreKey(profile,recoveredPassword,"SYNTHETIC_HTTP_PASSWORD")
                check(recoveredPassword.all{it=='\u0000'})
                check(wrapped.readBytes().contentEquals(retained))
                manager.resume();check(recovery.state.value.phase==StoragePhase.SWITCHED)
                check(journal.status()!!.phase==HistorySyncSchedulePhase.COMPLETE)
                check(features.schedules.value.single().prompt=="SECOND_REMOTE_DISABLED" && !features.schedules.value.single().enabled)
                check(startupCalls==3)
                settings.loadAll();settings.setLicenseToken("SYNTHETIC_CFG_STARTUP_LICENSE")
                val participant=RoomConfigurationSyncParticipant(context,db,settings,{
                    val selected=recovery.selection.read();ConfigurationBinding(selected.active,selected.revision,checkNotNull(recovery.selection.rawFingerprint()))
                },{binding},HistorySyncFeatureSchedules(features))
                val scopes=setOf(ConfigurationSyncScope.SETTINGS)
                val before=RoomConfigurationSyncCapture(context,{db},settings,{
                    val selected=recovery.selection.read();ConfigurationBinding(selected.active,selected.revision,checkNotNull(recovery.selection.rawFingerprint()))
                }).captureNative(scopes)
                val selected=before.copy(settings=before.settings.copy(strings=before.settings.strings+("editor_theme" to "ayu-light"))).wireState()
                val after=ConfigurationSyncNativeProjection.project(before,selected).desired
                val nativeHash=participant.databaseFingerprint();val tasks=HistorySyncSchedulePolicy.capture(features.schedules.value).tasks
                val location=ConfigurationSyncLocations.forClient(HistorySyncStoragePaths(null,File(context.filesDir,"history-sync"),File(context.noBackupFilesDir,"history-sync")),client)
                val unified=ConfigurationSyncTransactionJournal(location.ciphertext,location.metadata,remote.workspace,binding,key,DatabaseRecoveryManager::syncDirectory)
                unified.prepare(ConfigurationSyncIntent(id=UUID.randomUUID().toString(),workspace=remote.workspace,binding=binding,
                    beforeDatabase=nativeHash,afterDatabase=nativeHash,expectedLocal="e".repeat(64),before=before,after=after,selected=selected,
                    beforeSchedules=tasks,afterSchedules=tasks,beforeScheduleSessions=tasks.map{it.sessionId}.toSet()))
                check(manager.blocksDatabaseReplacement())
                configuration.withDatabaseRecovery{access->
                    var rejected=false;try{access.ensureCanStart()}catch(_:IllegalStateException){rejected=true};check(rejected)
                }
                fresh();check(recovery.awaitReady());check(startupCalls==4)
                check(unified.current()!!.phase==ConfigurationSyncPhase.COMPLETE && !manager.blocksDatabaseReplacement())
                check(settings.exportPortableSettings(includeProtectedSecrets=false).strings["editor_theme"]=="ayu-light")
                check(settings.getLicenseToken()=="SYNTHETIC_CFG_STARTUP_LICENSE")
                val readGate=AndroidConfigurationStore.gate(context);readGate.freeze("qa-read-only-export")
                try {
                    val current=checkNotNull(AndroidHistorySyncJobStore.create(context).active())
                    var busy=false
                    try{manager.scheduling(current,current.enabled,current.background,current.unmetered,current.intervalMinutes)}
                    catch(_:HistorySyncBusy){busy=true}
                    check(busy && recovery.state.value.phase==StoragePhase.READY)
                }finally{readGate.release("qa-read-only-export")}
                val old=checkNotNull(AndroidHistorySyncJobStore.create(context).active())
                val oldCipher=File(context.noBackupFilesDir,"history-sync/job-keys/"+old.generation+".job")
                oldCipher.appendText("Synthetic lost completed-journal key");val oldBytes=oldCipher.readBytes()
                fresh();check(!recovery.awaitReady());check(manager.blocksDatabaseReplacement())
                manager.disable() // Must still stop work when this completed journal cannot be decrypted.
                val disabled=checkNotNull(AndroidHistorySyncJobStore.create(context).active());check(!disabled.enabled)
                manager.restoreKey(disabled,"synthetic-owner-password".toCharArray(),"SYNTHETIC_HTTP_PASSWORD")
                manager.resume();check(recovery.state.value.phase==StoragePhase.SWITCHED)
                check(oldCipher.readBytes().contentEquals(oldBytes) && unified.current()!!.phase==ConfigurationSyncPhase.COMPLETE)
                check(!manager.blocksDatabaseReplacement())
            }
        }finally{db.close();dataScope.coroutineContext[Job]?.cancelAndJoin()}
    }
}
