package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.config.*
import com.forgemind.app.data.credentials.*
import com.forgemind.app.data.prefs.SettingsRepository
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID

/** Compiled only: native owner restoration without deleting or replacing any previous alias/keyset. */
class ProtectedStoreGenerationScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")){"Synthetic secrets: emulator only"}
            val id="qa-generations-${UUID.randomUUID()}";val root=File(targetContext.noBackupFilesDir,id).apply{check(mkdirs())}
            val isolated=object:ContextWrapper(targetContext) {
                override fun getApplicationContext():Context=this
                override fun getFilesDir()=File(root,"files").apply{mkdirs()}
                override fun getNoBackupFilesDir()=File(root,"noBackup").apply{mkdirs()}
                override fun getSharedPreferences(name:String,mode:Int)=targetContext.getSharedPreferences("$id-$name",mode)
            }
            // A different original alias makes the old layout unreadable to the ordinary backend.
            // The alias remains present; no global/default or other application's key is deleted.
            val originalAlias="$id.original"
            val originalKey=MasterKey.Builder(isolated,originalAlias).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            val old=EncryptedSharedPreferences.create(isolated,"forgemind_secrets",originalKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
            check(old.edit().putString("api_key_synthetic","SYNTHETIC_OLD_END").commit())
            val originalXml=File(targetContext.applicationInfo.dataDir,"shared_prefs/$id-forgemind_secrets.xml")
            val before=ConfigurationJournalFiles.hash(originalXml.readBytes())
            val ordinary=AndroidProviderSecrets.create(isolated);check(!ordinary.inspect().available)
            check(ConfigurationJournalFiles.hash(originalXml.readBytes())==before)
            val repository=SettingsRepository(isolated)
            val document=ConfigurationDocument(settings=PortableSettings(secrets=mapOf("api_key_synthetic" to "SYNTHETIC_RECOVERED_END"),proxySecrets=emptyMap()),
                mcpServers=emptyList(),sshProfiles=emptyList(),language="ru",credentials=emptyList(),skills=emptyList())
            val password="synthetic-password-123".toCharArray()
            try {
                val source=SettingsBackupCipher.encrypt(ConfigurationDocuments.encode(document),password)
                ProtectedStoreRecovery.preview(source,password,repository::validatePortableSettings).use{preview->runBlocking {
                    val files=AndroidProtectedStoreGenerations.get(isolated);val operation=UUID.randomUUID().toString()
                    val gate=AndroidConfigurationStore.gate(isolated);gate.freeze(operation)
                    gate.owned(operation){files.prepare(operation,ConfigurationBinding("forgemind.db",0,"a".repeat(64)),preview.values(),preview.original(),preview.review.kind)
                        files.finish(ConfigurationBinding("forgemind.db",0,"a".repeat(64)))}
                    gate.release(operation)
                    check(ordinary.getString("api_key_synthetic")=="SYNTHETIC_RECOVERED_END")
                    check(CredentialVault(AndroidCredentialBackend(isolated)).ownerExport().isEmpty())
                    check(files.original().contentEquals(source));check(ConfigurationJournalFiles.hash(originalXml.readBytes())==before)
                    check(java.security.KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.containsAlias(originalAlias))
                    root.walkTopDown().filter{it.isFile}.forEach{check(!it.readText(Charsets.ISO_8859_1).contains("SYNTHETIC_RECOVERED_END"))}
                }}
            }finally{password.fill('\u0000')}
            report.putBoolean("old_ciphertext_and_alias_preserved",true);report.putBoolean("restored_store_selected",true)
            report.putString("isolated_encrypted_evidence",root.path)
            finish(Activity.RESULT_OK,report)
        }catch(error:Throwable){report.putString("failure",error.javaClass.simpleName);finish(Activity.RESULT_CANCELED,report)}
    }
}
