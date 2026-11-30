package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.config.ConfigurationBinding
import com.forgemind.app.data.db.*
import com.forgemind.app.data.knowledge.*
import com.forgemind.app.data.prefs.*
import com.forgemind.app.data.recovery.DatabaseRecoveryManager
import com.forgemind.app.data.sync.*
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

/** Actual RoomHistorySyncTarget -> configuration transaction, with an explicitly isolated DataStore.
 * This source is compiled only until authorized emulator acceptance. No network/services/tools/agent.
 */
class UnifiedHistorySyncScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")){"Unified native scenario: emulator only"}
            runBlocking(Dispatchers.IO){runCase()}
            report.putBoolean("real_history_target_unified_native_commit",true)
            report.putBoolean("encrypted_complete_history_before_image",true)
            report.putBoolean("history_settings_connections_schedules_readback",true)
            finish(Activity.RESULT_OK,report)
        }catch(error:Throwable){report.putString("failure",error.stackTraceToString());finish(Activity.RESULT_CANCELED,report)}
    }
    private suspend fun runCase() {
        val id="qa-unified-sync-"+UUID.randomUUID();val root=File(targetContext.noBackupFilesDir,id).apply{check(mkdirs())}
        val context=object:ContextWrapper(targetContext) {
            override fun getApplicationContext():Context=this
            override fun getApplicationInfo()=ApplicationInfo(super.getApplicationInfo()).apply{dataDir=root.absolutePath}
            override fun getFilesDir()=File(root,"files").apply{mkdirs()}
            override fun getNoBackupFilesDir()=File(root,"noBackup").apply{mkdirs()}
            override fun getCacheDir()=File(root,"cache").apply{mkdirs()}
            override fun getDatabasePath(name:String)=File(root,"databases/$name").apply{parentFile?.mkdirs()}
            override fun getSharedPreferences(name:String,mode:Int)=targetContext.getSharedPreferences("$id-$name",mode)
        }
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        val file=File(context.filesDir,"datastore/unified.preferences_pb").apply{parentFile?.mkdirs()}
        check(file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()))
        val data=PreferenceDataStoreFactory.create(scope=scope,produceFile={file});val settings=SettingsRepository(context,data)
        val name="$id.db";val db=ForgeMindDatabase.build(context,name)
        try {
            data.edit {it[stringPreferencesKey("editor_theme")]="ayu-dark";it[stringPreferencesKey("future_local")]="KEEP_LOCAL"
                it[stringPreferencesKey("saf_tree_uri")]="content://qa/retained-local-uri"}
            settings.loadAll();settings.setLicenseToken("SYNTHETIC_UNIFIED_LICENSE")
            val features=ConversationFeatureStore(context);val schedules=HistorySyncFeatureSchedules(features)
            val session=ChatSessionEntity("s","Before",createdAt=1,updatedAt=1)
            db.sessionDao().upsertFromArchive(session)
            val full="Полный ответ🙂".repeat(10000)+"RESPONSE_END";val thinking="Размышления🧠".repeat(4000)+"THINKING_END"
            db.messageDao().upsert(ChatMessageEntity("m","s",0,"ASSISTANT",full,thinking,createdAt=1))
            db.mcpServerDao().upsert(McpServerEntity("mcp","Before",endpoint="https://example.test/mcp",enabled=true))
            val grant=ToolGrant("s","screen_act","qa-local-grant");features.grant(grant)
            val binding="a".repeat(64);val workspace=UUID.randomUUID().toString();val scratch=context.cacheDir
            val participant=RoomConfigurationSyncParticipant(context,db,settings,{ConfigurationBinding(name,1,"f".repeat(64))},{binding},schedules)
            HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()}).use{key->
                val journal=ConfigurationSyncTransactionJournal(File(context.noBackupFilesDir,"configuration"),File(context.filesDir,"configuration-metadata"),
                    workspace,binding,key,DatabaseRecoveryManager::syncDirectory)
                val configuration=HistorySyncConfigurationCommit(journal,participant,setOf(ConfigurationSyncScope.SETTINGS,ConfigurationSyncScope.CONNECTIONS),
                    {it()},{},{error("Unexpected retained native operation")})
                var legacyApply=0
                val external=object:HistorySyncExternalCommit {
                    override fun capture()=schedules.capture()
                    override suspend fun apply(expected:HistorySyncScheduleCapture,desired:List<ScheduledPrompt>,change:HistorySyncDatabaseChange,database:suspend()->Unit) {
                        legacyApply++;error("Hybrid commit must use the unified transaction")
                    }
                }
                val knowledge=KnowledgeRepository(db,KnowledgeSourceStore(File(context.filesDir,"knowledge_sources")))
                val local=RoomHistorySyncTarget(context,db,knowledge,workspace,scratch,external,{},maintenance={it()},configuration=configuration)
                local.capture().use{before->
                    val observed=checkNotNull(before.configuration)
                    val incoming=observed.copy(rows=observed.rows.map{row->when {
                        row.key==ConfigurationSyncKey(ConfigurationSyncKind.PREFERENCE,"editor_theme")->row.copy(value=JsonPrimitive("ayu-light"))
                        row.key==ConfigurationSyncKey(ConfigurationSyncKind.MCP,"mcp")->row.copy(value=JsonObject(row.value.jsonObject+("name" to JsonPrimitive("After"))))
                        else->row
                    }})
                    val task=HistorySyncSchedulePolicy.wire(ScheduledPrompt("task","s","Imported disabled","Never run",dateTime="2030-01-01T10:00:00"))
                    HistorySyncSnapshot.captureWithConfiguration(workspace,scratch,configuration=incoming){sink->
                        fun <T:Any> copy(kind:ArchiveKind<T>) {for(row in before.rows(kind)) {
                            @Suppress("UNCHECKED_CAST") val value=if(kind==ArchiveKind.Sessions)session.copy(title="After") as T else row
                            kind.deliver(sink,value)
                        }}
                        ArchiveKind.ALL.forEach{copy(it)};sink.accept(ArchiveKind.Schedules,task)
                    }.use{desired->
                        val cursor=HistorySyncFileCursor(File(context.noBackupFilesDir,"cursor"),scratch,workspace,binding,key,DatabaseRecoveryManager::syncDirectory,true)
                        check(cursor.load()==null);val original=File(scratch,"before.zip")
                        try{before.write(original);cursor.retainLocalSnapshot(original)}finally{original.delete()}
                        local.validate(desired);local.apply(before.fingerprint(),desired)
                        local.capture().use{actual->check(actual.fingerprint()==desired.fingerprint())}
                    }
                }
                check(legacyApply==0 && journal.current()!!.phase==ConfigurationSyncPhase.COMPLETE)
                configuration.startup();check(legacyApply==0)
                check(db.sessionDao().getById("s")!!.title=="After" && db.mcpServerDao().getAll().single().name=="After")
                check(db.messageDao().getMessage("s","m")!!.content==full && db.messageDao().getMessage("s","m")!!.thinking==thinking)
                val actual=settings.exportPortableSettings(includeProtectedSecrets=false)
                check(actual.strings["editor_theme"]=="ayu-light" && actual.strings["future_local"]=="KEEP_LOCAL")
                check(actual.strings["saf_tree_uri"]=="content://qa/retained-local-uri")
                check(settings.getLicenseToken()=="SYNTHETIC_UNIFIED_LICENSE" && features.grants.value==listOf(grant))
                check(schedules.capture().tasks.single().enabled==false)
            }
        }finally{db.close();scope.coroutineContext[Job]?.cancelAndJoin()}
    }
}
