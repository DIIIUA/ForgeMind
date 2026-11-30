package com.forgemind.app.data.credentials

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import com.forgemind.app.data.config.ConfigurationJournalFiles
import java.io.File
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object AndroidProtectedStoreGenerations {
    private val stores=ConcurrentHashMap<String,ProtectedStoreGenerations>()
    fun get(context:Context):ProtectedStoreGenerations=stores.computeIfAbsent(context.filesDir.canonicalPath) {
        val cipher=object:ProtectedGenerationCipher {
            private fun alias(id:String)="forgemind.protected.generation.$id"
            private fun keystore()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
            private fun key(id:String)=checkNotNull(keystore().getKey(alias(id),null) as? SecretKey){"Protected generation key unavailable"}
            override fun create(id:String) {
                check(!keystore().containsAlias(alias(id))){"Protected generation key already exists"}
                KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
                    init(KeyGenParameterSpec.Builder(alias(id),KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                }.generateKey()
            }
            override fun encrypt(id:String,plain:ByteArray,aad:ByteArray):ByteArray {
                val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key(id));cipher.updateAAD(aad)
                check(cipher.iv.size==12);return cipher.iv+cipher.doFinal(plain)
            }
            override fun decrypt(id:String,encrypted:ByteArray,aad:ByteArray):ByteArray {
                require(encrypted.size>=28);val cipher=Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE,key(id),GCMParameterSpec(128,encrypted.copyOfRange(0,12)));cipher.updateAAD(aad)
                return cipher.doFinal(encrypted,12,encrypted.size-12)
            }
        }
        ProtectedStoreGenerations(File(context.noBackupFilesDir,"protected-store-generations"),context.filesDir,cipher,
            legacyFingerprint={name->
                val files=listOf("$name.xml","$name.xml.bak").map{File(context.applicationInfo.dataDir,"shared_prefs/$it")}
                if(files.none{it.exists()})null else {
                    val digest=java.security.MessageDigest.getInstance("SHA-256")
                    files.forEach{file->digest.update(file.name.toByteArray());digest.update(if(file.exists())1.toByte() else 0.toByte())
                        if(file.exists()){check(file.isFile && file.length()<=64L*1024*1024);digest.update(file.readBytes())}}
                    digest.digest().joinToString(""){"%02x".format(it)}
                }
            },syncDirectory={directory->
                check(directory.isDirectory);val fd=Os.open(directory.path,OsConstants.O_RDONLY,0)
                try{Os.fsync(fd)}finally{Os.close(fd)}
            })
    }
}
