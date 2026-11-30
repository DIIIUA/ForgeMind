package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.config.*
import com.forgemind.app.data.credentials.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.prefs.*
import com.forgemind.app.data.recovery.*
import com.forgemind.app.data.skills.*
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

/** Real adapters, source compilation only. Run only in an explicitly authorized isolated emulator pass. */
class RecoveryCompanionScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")){"Synthetic recovery: emulator only"}
            runBlocking(Dispatchers.IO){runCase()}
            report.putBoolean("combined_database_settings_restore",true)
            report.putBoolean("prepared_connections_unchanged_after_selection",true)
            finish(Activity.RESULT_OK,report)
        }catch(error:Throwable){report.putString("failure",error.javaClass.simpleName);finish(Activity.RESULT_CANCELED,report)}
    }
    private suspend fun runCase() {
        val id="qa-companion-${UUID.randomUUID()}"
        val root=File(targetContext.noBackupFilesDir,id).apply{check(mkdirs())}
        val isolated=object:ContextWrapper(targetContext) {
            override fun getApplicationContext():Context=this
            override fun getFilesDir()=File(root,"files").apply{mkdirs()}
            override fun getNoBackupFilesDir()=File(root,"noBackup").apply{mkdirs()}
            override fun getCacheDir()=File(root,"cache").apply{mkdirs()}
            override fun getDatabasePath(name:String)=File(root,"databases/$name").apply{parentFile?.mkdirs()}
            override fun getSharedPreferences(name:String,mode:Int)=targetContext.getSharedPreferences("$id-$name",mode)
        }
        val settings=SettingsRepository(isolated);settings.loadAll()
        val gate=AndroidConfigurationStore.gate(isolated)
        val vault=CredentialVault(AndroidCredentialBackend(isolated))
        val skills=SkillRepository(FileSkillBackend(File(isolated.filesDir,"skills/library.json"),gate))
        val features=ConversationFeatureStore(isolated)
        var opened:ForgeMindDatabase?=ForgeMindDatabase.build(isolated)
        val seed=checkNotNull(opened)
        seed.sessionDao().upsert(ChatSessionEntity("s","Combined recovery"))
        val body="Ответ 世界🙂".repeat(40000)+"ANSWER_END";val thinking="Думаю🧠".repeat(40000)+"THINKING_END"
        seed.messageDao().upsert(ChatMessageEntity("m","s",0,"ASSISTANT",body,thinking))
        val before=RoomConfigurationTarget(isolated,seed,settings,vault,skills).snapshot()
        val imported=before.copy(settings=before.settings.copy(strings=before.settings.strings+mapOf("synthetic_companion" to "GLOBAL_END")),
            mcpServers=listOf(McpServerEntity("mcp","Synthetic",endpoint="https://example.invalid/mcp",enabled=false)),
            sshProfiles=listOf(SshProfileEntity("ssh","Synthetic",enabled=false)),language="ru")
        val encrypted=SettingsBackupCipher.encrypt(ConfigurationDocuments.encode(imported),"synthetic-password-123".toCharArray())
        val input=File(root,"chats.zip")
        input.outputStream().use{ChatArchiveManager(seed,File(isolated.filesDir,"chat_files"),features).exportFullZip(it)}
        seed.close();opened=null
        val corrupt="ORIGINAL_DAMAGED_END".repeat(200).toByteArray();isolated.getDatabasePath("forgemind.db").writeBytes(corrupt)
        lateinit var recovery:DatabaseRecoveryManager
        lateinit var configuration:ConfigurationRecoveryManager
        fun database():ForgeMindDatabase=opened?:recovery.choiceForOpen().active.let{name->
            ForgeMindDatabase.build(isolated,name,recovery.factory(name)).also{opened=it}}
        configuration=ConfigurationRecoveryManager(isolated,::database,{recovery},{settings},{vault},{skills})
        recovery=DatabaseRecoveryManager(isolated,::database,{features},{"[]"},{opened?.close();opened=null},{},
            configurationStartup={configuration.startup()},configurationRecovery={configuration})
        check(!recovery.awaitReady())
        val preview=input.inputStream().use { stream->
            // URI picker is covered by Activity integration; use the same retained local ZIP path here.
            val backups=File(isolated.noBackupFilesDir,"chat-backups").apply{mkdirs()}
            File(backups,"forgemind-synthetic.zip").outputStream().use{stream.copyTo(it)}
            recovery.localPreview("forgemind-synthetic.zip")
        }
        val receipt=ConfigurationDocuments.preview(encrypted,"synthetic-password-123".toCharArray(),settings::validatePortableSettings).use {
            try{recovery.restore(preview,it)}finally{preview.file.delete()}
        }
        check(recovery.state.value.phase==StoragePhase.SWITCHED)
        val chosen=recovery.selection.read();val dbFile=isolated.getDatabasePath(chosen.active)
        val hash=DatabaseSelectionFiles.hash(dbFile.readBytes())
        val files=AndroidConfigurationStore.files(isolated);val state=checkNotNull(files.current())
        check(state.phase==ConfigurationPhase.COMPLETE && state.binding.database==chosen.active)
        val desired=files.snapshots(state).second
        check(settings.exportPortableSettings().strings["synthetic_companion"]=="GLOBAL_END")
        check(hash==DatabaseSelectionFiles.hash(dbFile.readBytes()))
        check(File(isolated.noBackupFilesDir,"storage-recovery/preserved/$receipt/forgemind.db").readBytes().contentEquals(corrupt))
        // Model the fresh-process lease boundary after the completed parent, without opening SQLite early.
        gate.release(state.id)
        lateinit var restarted:DatabaseRecoveryManager
        val restartedConfiguration=ConfigurationRecoveryManager(isolated,{
            opened?:ForgeMindDatabase.build(isolated,restarted.choiceForOpen().active,restarted.factory(restarted.choiceForOpen().active)).also{opened=it}
        },{restarted},{settings},{vault},{skills})
        restarted=DatabaseRecoveryManager(isolated,db={opened?:ForgeMindDatabase.build(isolated,restarted.choiceForOpen().active,
            restarted.factory(restarted.choiceForOpen().active)).also{opened=it}},features={features},quiesce={"[]"},
            closeDatabase={opened?.close()},onBlocked={},configurationStartup={restartedConfiguration.startup()},configurationRecovery={restartedConfiguration})
        check(restarted.awaitReady())
        val actual=checkNotNull(opened);val message=checkNotNull(actual.messageDao().getMessage("s","m"))
        check(message.content==body && message.thinking==thinking)
        val target=RoomConfigurationTarget(isolated,actual,settings,vault,skills)
        check(ConfigurationPart.entries.all{target.matches(it,desired)})
        actual.close();opened=null
        // Retain encrypted isolated evidence. No real chat/Keystore alias or server is touched.
    }
}
