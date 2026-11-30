package com.forgemind.app.data.credentials

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.util.concurrent.ConcurrentHashMap

/** Keeps the existing encrypted layout and key alias. No error path opens plaintext for new writes. */
object AndroidProviderSecrets {
    private val locks=ConcurrentHashMap<String,Any>()
    fun create(context:Context):ProtectedSecrets {
        val gate=com.forgemind.app.data.config.AndroidConfigurationStore.gate(context)
        val lock=locks.computeIfAbsent(context.filesDir.canonicalPath+"/provider-secrets"){Any()}
        val generations=AndroidProtectedStoreGenerations.get(context)
        val protected by lazy {
            val key=MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            EncryptedSharedPreferences.create(context,"forgemind_secrets",key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
        }
        val old by lazy{context.getSharedPreferences("forgemind_secrets_fallback",Context.MODE_PRIVATE)}
        fun strings(prefs:SharedPreferences)=prefs.all.mapValues{(_,value)->value as? String?:throw SecretStorageUnavailable()}
        fun replace(prefs:SharedPreferences,values:Map<String,String>):Boolean {
            val editor=prefs.edit().clear();values.forEach{(key,value)->editor.putString(key,value)};return editor.commit()
        }
        return ProtectedSecrets(object:ProtectedSecretBackend {
            override fun snapshot()=gate.writeNow{generations.read(ProtectedStoreGenerations.PROVIDERS)?:strings(protected)}
            override fun replace(values:Map<String,String>)=gate.writeNow {
                if(generations.replace(ProtectedStoreGenerations.PROVIDERS,values))return@writeNow
                val before=strings(protected)
                if(!replace(protected,values)) {runCatching{replace(protected,before)};throw SecretStorageUnavailable()}
                check(strings(protected)==values)
            }
        },object:LegacySecretSource {
            override fun snapshot()=strings(old)
            override fun clearIfUnchanged(expected:Map<String,String>):Boolean=gate.writeNow {
                if(strings(old)!=expected)return@writeNow false
                old.edit().clear().commit()
            }
        },lock)
    }
}
