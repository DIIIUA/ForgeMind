package com.forgemind.app.data.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.forgemind.app.data.recovery.DatabaseRecoveryManager
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object AndroidHistorySyncJobStore {
    fun create(context:Context,paths:HistorySyncStoragePaths=HistorySyncStorageSelection(
        File(context.filesDir,"history-sync"),File(context.noBackupFilesDir,"history-sync"),DatabaseRecoveryManager::syncDirectory).current()):HistorySyncJobStore {
        val cipher=object:HistorySyncJobCipher {
            private fun alias(id:String)="forgemind.history-sync.job.$id"
            private fun store()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
            private fun key(id:String)=checkNotNull(store().getKey(alias(id),null) as? SecretKey)
            override fun create(generation:String) {
                check(!store().containsAlias(alias(generation)))
                KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
                    init(KeyGenParameterSpec.Builder(alias(generation),KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                }.generateKey()
            }
            override fun encrypt(generation:String,plain:ByteArray,aad:ByteArray):ByteArray {
                val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key(generation));cipher.updateAAD(aad)
                check(cipher.iv.size==12);return cipher.iv+cipher.doFinal(plain)
            }
            override fun decrypt(generation:String,encrypted:ByteArray,aad:ByteArray):ByteArray {
                require(encrypted.size>=28);val cipher=Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE,key(generation),GCMParameterSpec(128,encrypted.copyOfRange(0,12)));cipher.updateAAD(aad)
                return cipher.doFinal(encrypted,12,encrypted.size-12)
            }
        }
        return HistorySyncJobStore(paths.jobs,paths.jobRoute,cipher,DatabaseRecoveryManager::syncDirectory,paths.epoch)
    }
}
