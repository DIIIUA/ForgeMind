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
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.prefs.*
import com.forgemind.app.data.sync.*
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

/** Compile-only until an authorized emulator pass. Explicit DataStore prevents the global context delegate
 * from reusing the real application's preference file. QA files and ciphertext are retained for inspection.
 */
class ConfigurationSyncApplyScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")){"Synthetic native synchronization: emulator only"}
            runBlocking(Dispatchers.IO){runCase()}
            report.putBoolean("native_history_connections_settings_atomic",true)
            report.putBoolean("local_permissions_license_uri_preserved",true)
            report.putBoolean("explicit_isolated_datastore",true)
            report.putBoolean("schedule_import_disabled",true)
            finish(Activity.RESULT_OK,report)
        }catch(error:Throwable){report.putString("failure",error.stackTraceToString());finish(Activity.RESULT_CANCELED,report)}
    }
    private suspend fun runCase() {
        val id="qa-config-sync-"+UUID.randomUUID();val root=File(targetContext.noBackupFilesDir,id).apply{check(mkdirs())}
        val context=object:ContextWrapper(targetContext) {
            override fun getApplicationContext():Context=this
            override fun getApplicationInfo()=ApplicationInfo(super.getApplicationInfo()).apply{dataDir=root.absolutePath}
            override fun getFilesDir()=File(root,"files").apply{mkdirs()}
            override fun getCacheDir()=File(root,"cache").apply{mkdirs()}
            override fun getNoBackupFilesDir()=File(root,"noBackup").apply{mkdirs()}
            override fun getDatabasePath(name:String)=File(root,"databases/$name").apply{parentFile?.mkdirs()}
            override fun getSharedPreferences(name:String,mode:Int)=targetContext.getSharedPreferences("$id-$name",mode)
        }
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        val prefsFile=File(context.filesDir,"datastore/native-sync.preferences_pb").apply{parentFile?.mkdirs()}
        check(prefsFile.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()))
        val data=PreferenceDataStoreFactory.create(scope=scope,produceFile={prefsFile})
        val settings=SettingsRepository(context,data);val name="$id.db";val db=ForgeMindDatabase.build(context,name)
        try {
            data.edit {
                it[stringPreferencesKey("editor_theme")]="ayu-dark"
                it[stringPreferencesKey("saf_tree_uri")]="content://qa/local-grant"
                it[stringPreferencesKey("agent_settings_json")]="{\"autoApproveAll\":true,\"allowedTools\":[\"screen_act\"],\"permissionPolicyVersion\":2}"
                it[stringPreferencesKey("future_local")]="KEEP_NATIVE"
            }
            settings.loadAll();settings.setLicenseToken("SYNTHETIC-NATIVE-LICENSE")
            settings.saveProviderConfig(ProviderConfig("custom_qa",baseUrl="http://127.0.0.1:9000/v1",allowInsecureSsl=true))
            val session=ChatSessionEntity("session","Before",createdAt=1,updatedAt=1);db.sessionDao().upsertFromArchive(session)
            val mcp=McpServerEntity("mcp","Before",endpoint="https://example.test/mcp",enabled=true,cachedToolsJson="[]")
            db.mcpServerDao().upsert(mcp)
            val features=ConversationFeatureStore(context);val grant=ToolGrant("session","screen_act","qa-fingerprint")
            features.grant(grant)
            val schedules=HistorySyncFeatureSchedules(features);val selection={ConfigurationBinding(name,1,"f".repeat(64))}
            val binding="a".repeat(64);val participant=RoomConfigurationSyncParticipant(context,db,settings,selection,{binding},schedules)
            val scopes=setOf(ConfigurationSyncScope.SETTINGS,ConfigurationSyncScope.PROVIDERS,ConfigurationSyncScope.CONNECTIONS)
            val before=RoomConfigurationSyncCapture(context,{db},settings,selection).captureNative(scopes)
            val incoming=before.copy(settings=before.settings.copy(strings=before.settings.strings+("editor_theme" to "ayu-light")),mcp=listOf(mcp.copy(name="After")))
            val expected=before.wireState();val merged=incoming.wireState();val after=ConfigurationSyncNativeProjection.project(before,merged).desired
            val beforeDb=participant.databaseFingerprint();val identity=HistorySyncNativeIdentity()
            RoomArchiveExportSource(db,completeState=true).capture(object:ArchiveRecordSink(){
                override fun <T:Any> accept(kind:ArchiveKind<T>,value:T) {
                    @Suppress("UNCHECKED_CAST")
                    val row=if(kind==ArchiveKind.Sessions && (value as ChatSessionEntity).id==session.id)session.copy(title="After") as T else value
                    kind.deliver(identity,row)
                }
            })
            val afterDb=after.databaseFingerprint(identity.finish());val workspace=UUID.randomUUID().toString()
            val task=HistorySyncSchedulePolicy.wire(ScheduledPrompt("task","session","QA task","Never execute",dateTime="2030-01-01T10:00:00"))
            HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()}).use{key->
                val journal=ConfigurationSyncTransactionJournal(File(context.noBackupFilesDir,"transaction"),File(context.filesDir,"transaction-metadata"),workspace,binding,key,
                    com.forgemind.app.data.recovery.DatabaseRecoveryManager::syncDirectory)
                var calls=0
                val transaction=ConfigurationSyncTransaction(journal,participant,{action->action()},{},{error("Native operation unexpectedly blocked")})
                val result=transaction.apply(scopes,expected,merged,listOf(task),HistorySyncDatabaseChange(beforeDb,afterDb,"c".repeat(64))){
                    calls++;check(db.inTransaction());db.sessionDao().upsertFromArchive(session.copy(title="After"))}
                check(calls==1 && result.phase==ConfigurationSyncPhase.COMPLETE)
                check(participant.databaseFingerprint()==afterDb && db.mcpServerDao().getAll().single().name=="After")
                val actual=settings.exportPortableSettings(includeProtectedSecrets=false)
                check(actual.strings["editor_theme"]=="ayu-light" && actual.strings["future_local"]=="KEEP_NATIVE")
                check(actual.strings["saf_tree_uri"]=="content://qa/local-grant")
                check(actual.strings["agent_settings_json"]==before.settings.strings["agent_settings_json"])
                check(settings.getLicenseToken()=="SYNTHETIC-NATIVE-LICENSE" && features.grants.value==listOf(grant))
                check(!schedules.capture().tasks.single().enabled)
                transaction.startup();check(calls==1)
            }
        }finally{db.close();scope.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin()}
    }
}
