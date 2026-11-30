package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.forgemind.app.data.credentials.*
import java.io.File
import java.util.UUID

/** Isolated native migration/cipher compatibility scenario; compiled only until explicitly accepted. */
class ProtectedSecretsScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")){"Synthetic data: emulator only"}
            val id="qa-protected-keys-${UUID.randomUUID()}"
            val root=File(targetContext.noBackupFilesDir,id).apply{check(mkdirs())};val preferences=mutableSetOf<String>()
            val isolated=object:ContextWrapper(targetContext) {
                override fun getApplicationContext():Context=this
                override fun getFilesDir()=File(root,"files").apply{mkdirs()}
                override fun getSharedPreferences(name:String,mode:Int):android.content.SharedPreferences {
                    val own="$id-$name";preferences+=own;return targetContext.getSharedPreferences(own,mode)
                }
            }
            try {
                val legacy="synthetic-legacy-世界-"+"x".repeat(8000)+"LEGACY_END"
                val old=isolated.getSharedPreferences("forgemind_secrets_fallback",Context.MODE_PRIVATE)
                check(old.edit().putString("api_key_synthetic",legacy).putString("voice_stt_key","VOICE_END").commit())
                val key=MasterKey.Builder(isolated).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
                val encrypted=EncryptedSharedPreferences.create(isolated,"forgemind_secrets",key,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
                check(encrypted.edit().putString("api_key_synthetic","synthetic-current-protected").commit())
                val store=AndroidProviderSecrets.create(isolated)
                check(store.getString("api_key_synthetic")=="synthetic-current-protected")
                check(store.getString("voice_stt_key")=="VOICE_END" && old.all.isEmpty())
                val info=store.inspect();val version=info.versions.single{it.key=="api_key_synthetic" && it.origin==SecretVersionOrigin.LEGACY}
                store.select(version.id,info.revision)
                check(AndroidProviderSecrets.create(isolated).getString("api_key_synthetic")==legacy)
                val xml=File(targetContext.applicationInfo.dataDir,"shared_prefs/$id-forgemind_secrets.xml")
                check(xml.isFile && !xml.readText().contains(legacy) && !xml.readText().contains("synthetic-current-protected"))
                val password="synthetic-password-123".toCharArray()
                try {
                    val bytes=ProtectedSecretBackup.export(store,password,false)
                    check(!bytes.toString(Charsets.ISO_8859_1).contains("VOICE_END"))
                    ProtectedSecretBackup.preview(bytes,password,store).use{check(it.keys.contains("api_key_synthetic"))}
                }finally{password.fill('\u0000')}
                report.putBoolean("legacy_copied_then_cleared",true);report.putBoolean("protected_conflict_preserved",true)
            }finally {
                // Do not delete the shared AndroidX master-key alias: other encrypted preferences may use it.
                preferences.forEach{targetContext.deleteSharedPreferences(it)}
                check(root.canonicalFile.parentFile==targetContext.noBackupFilesDir.canonicalFile);root.deleteRecursively()
            }
            finish(Activity.RESULT_OK,report)
        }catch(error:Throwable){report.putString("failure",error.javaClass.simpleName);finish(Activity.RESULT_CANCELED,report)}
    }
}
