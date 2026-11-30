package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import com.forgemind.app.data.config.*
import com.forgemind.app.data.credentials.*
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.data.skills.*
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID

/** Compiled native adapter scenario. Execution requires a separately authorized emulator-only pass. */
class ConfigurationRecoveryScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")){"Synthetic configuration: emulator only"}
            val id="qa-configuration-${UUID.randomUUID()}"
            val root=File(targetContext.noBackupFilesDir,id).apply{check(mkdirs())}
            val isolated=object:ContextWrapper(targetContext) {
                override fun getApplicationContext():Context=this
                override fun getFilesDir()=File(root,"files").apply{mkdirs()}
                override fun getNoBackupFilesDir()=File(root,"noBackup").apply{mkdirs()}
                override fun getDatabasePath(name:String)=File(root,"databases/$name").apply{parentFile?.mkdirs()}
                override fun getSharedPreferences(name:String,mode:Int)=targetContext.getSharedPreferences("$id-$name",mode)
            }
            runBlocking {
                val gate=AndroidConfigurationStore.gate(isolated);val files=AndroidConfigurationStore.files(isolated)
                val settings=SettingsRepository(isolated);settings.loadAll()
                val db=ForgeMindDatabase.build(isolated,"$id.db")
                try {
                    val vault=CredentialVault(AndroidCredentialBackend(isolated))
                    val skills=SkillRepository(FileSkillBackend(File(isolated.filesDir,"skills/library.json"),gate))
                    val target=RoomConfigurationTarget(isolated,db,settings,vault,skills)
                    val before=target.snapshot()
                    val desired=before.copy(settings=before.settings.copy(strings=before.settings.strings+mapOf("synthetic_long" to "世界🙂".repeat(40000)+"LONG_END"),
                        secrets=before.settings.secrets+mapOf("api_key_synthetic" to "SYNTHETIC_PRIVATE_END")),language="ru")
                    var fail=true
                    val interrupted=object:ConfigurationTarget by target {
                        override suspend fun apply(part:ConfigurationPart,document:ConfigurationDocument) {
                            target.apply(part,document)
                            if(fail && part==ConfigurationPart.PREFERENCES)error("Synthetic process interruption")
                        }
                    }
                    val binding={ConfigurationBinding("forgemind.db",0,"a".repeat(64))}
                    val portable=com.forgemind.app.data.archive.SettingsBackupCipher.encrypt(ConfigurationDocuments.encode(desired),"synthetic-password-123".toCharArray())
                    val coordinator=ConfigurationCoordinator(gate,files,binding,interrupted)
                    ConfigurationDocuments.preview(portable,"synthetic-password-123".toCharArray(),settings::validatePortableSettings).use{coordinator.prepare(it)}
                    try{coordinator.resume();error("Expected synthetic interruption")}catch(_:IllegalStateException){check(files.current()!!.pending)}
                    fail=false
                    ConfigurationCoordinator(gate,AndroidConfigurationStore.files(isolated),binding,target).startup()
                    check(files.current()!!.phase==ConfigurationPhase.COMPLETE)
                    // Application startup releases this lease before publishing READY.
                    gate.release(files.current()!!.id)
                    val expected=files.snapshots(files.current()!!).second
                    check(ConfigurationPart.entries.all{target.matches(it,expected)})
                    check(target.snapshot().settings.strings.getValue("synthetic_long").endsWith("LONG_END"))
                    check(files.original().contentEquals(portable))
                    val artifact=files.ownerFiles.list().single{it.token.role==ConfigurationOwnerRole.BEFORE}
                    val independent=java.io.ByteArrayOutputStream();files.ownerFiles.export(artifact.token,independent)
                    val ownerPlain=com.forgemind.app.data.archive.SettingsBackupCipher.decrypt(independent.toByteArray(),"synthetic-password-123".toCharArray())
                    try{check(ConfigurationDocuments.decode(ownerPlain)==before)}finally{ownerPlain.fill(0)}
                    check(artifact.recordVerified)

                    // Re-key a second pending import through real Android protected generation adapters.
                    // No alias is deleted: lost-key/process-death acceptance remains a separate runtime scenario.
                    val next=target.snapshot().let{it.copy(settings=it.settings.copy(strings=it.settings.strings+mapOf("synthetic_owner_rekey" to "REKEY_END")))}
                    val nextSource=com.forgemind.app.data.archive.SettingsBackupCipher.encrypt(ConfigurationDocuments.encode(next),"synthetic-password-123".toCharArray())
                    fail=true
                    val nextCoordinator=ConfigurationCoordinator(gate,files,binding,interrupted)
                    ConfigurationDocuments.preview(nextSource,"synthetic-password-123".toCharArray(),settings::validatePortableSettings).use{nextCoordinator.prepare(it)}
                    try{nextCoordinator.resume();error("Expected second interruption")}catch(_:IllegalStateException){check(files.current()!!.pending)}
                    fail=false
                    val pending=checkNotNull(files.current())
                    fun ownerBytes(role:ConfigurationOwnerRole):ByteArray {
                        val entry=files.ownerFiles.list().single{it.token.id==pending.id && it.token.role==role}
                        return java.io.ByteArrayOutputStream().use{out->files.ownerFiles.export(entry.token,out);out.toByteArray()}
                    }
                    val generations=AndroidProtectedStoreGenerations.get(isolated)
                    val owner=ConfigurationOwnerRestorer(AndroidConfigurationStore.ownerFiles(isolated),files,generations,binding){back->
                        ConfigurationCoordinator(gate,files,binding,target).resume(back)
                    }
                    val ownerBefore=ownerBytes(ConfigurationOwnerRole.BEFORE);val ownerAfter=ownerBytes(ConfigurationOwnerRole.AFTER)
                    val ownerIntent=try{gate.owned(pending.id){
                        ConfigurationOwnerReview.create(pending,ownerBefore,ownerAfter,nextSource,"synthetic-password-123".toCharArray(),false,settings::validatePortableSettings).use{review->
                            review.prepare({cipher->AndroidConfigurationStore.files(isolated,cipher)},generations).also{owner.commit(it)}
                        }
                    }}finally{ownerBefore.fill(0);ownerAfter.fill(0)}
                    gate.claimOwnerRecovery(ownerIntent)
                    gate.owned(ownerIntent.id){owner.finish()}
                    check(files.current()!!.phase==ConfigurationPhase.COMPLETE)
                    val rekeyed=files.snapshots(files.current()!!).second
                    check(ConfigurationPart.entries.all{target.matches(it,rekeyed)})
                    check(target.snapshot().settings.strings["synthetic_owner_rekey"]=="REKEY_END")
                    check(File(isolated.noBackupFilesDir,"configuration-recovery/${pending.id}/owner-before.fms").isFile)
                    gate.release(ownerIntent.id)
                    report.putBoolean("password_owner_rekey_native_components",true)

                    root.walkTopDown().filter{it.isFile && (it.extension=="bin" || it.extension=="json")}.forEach {
                        check(!it.readText(Charsets.ISO_8859_1).contains("SYNTHETIC_PRIVATE_END"))
                    }
                    report.putBoolean("durable_settings_resume",true);report.putBoolean("all_native_components_verified",true)
                    report.putString("isolated_evidence",root.path)
                }finally{db.close()}
            }
            // Retain isolated encrypted evidence; never remove the shared default master-key alias.
            finish(Activity.RESULT_OK,report)
        }catch(error:Throwable){report.putString("failure",error.javaClass.simpleName);finish(Activity.RESULT_CANCELED,report)}
    }
}
