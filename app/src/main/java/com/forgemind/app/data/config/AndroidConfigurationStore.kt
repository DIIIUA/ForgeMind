package com.forgemind.app.data.config

import android.content.Context
import android.system.Os
import android.system.OsConstants
import com.forgemind.app.data.credentials.AndroidCredentialBackend
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object AndroidConfigurationStore {
    private val gates=ConcurrentHashMap<String,ConfigurationWriteGate>()
    fun gate(context:Context)=gates.computeIfAbsent(context.filesDir.canonicalPath){ConfigurationWriteGate()}
    internal fun ownerFiles(context:Context)=ConfigurationOwnerRestoreFiles(
        File(context.noBackupFilesDir,"configuration-owner-recovery"),File(context.filesDir,"configuration-owner-recovery.json")){directory->
        check(directory.isDirectory);val descriptor=Os.open(directory.path,OsConstants.O_RDONLY,0)
        try{Os.fsync(descriptor)}finally{Os.close(descriptor)}
    }
    fun files(context:Context):ConfigurationJournalFiles=files(context,null)
    internal fun files(context:Context,cipherOverride:ConfigurationCipher?):ConfigurationJournalFiles {
        val root=File(context.noBackupFilesDir,"configuration-recovery")
        val backend=AndroidCredentialBackend(context,"forgemind_configuration_key")
        val cipher=object:ConfigurationCipher {
            private val lock=Any()
            private fun key():ByteArray=synchronized(lock) {
                val previous=backend.read()
                if(previous!=null)Base64.getDecoder().decode(previous).also{check(it.size==32)}
                else {
                    check(!root.walkTopDown().any{it.isFile && it.name in setOf("before.bin","after.bin")}) {"Configuration recovery key unavailable"}
                    val created=ByteArray(32).also{SecureRandom().nextBytes(it)}
                    try{backend.write(Base64.getEncoder().encodeToString(created));check(backend.read()==Base64.getEncoder().encodeToString(created));created.copyOf()}
                    finally{created.fill(0)}
                }
            }
            override fun encrypt(plain:ByteArray,aad:ByteArray):ByteArray {
                val key=key()
                try {
                    val nonce=ByteArray(12).also{SecureRandom().nextBytes(it)}
                    val cipher=Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,nonce));cipher.updateAAD(aad)
                    return nonce+cipher.doFinal(plain)
                }finally{key.fill(0)}
            }
            override fun decrypt(encrypted:ByteArray,aad:ByteArray):ByteArray {
                require(encrypted.size>=28);val key=key()
                try {
                    val cipher=Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.DECRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,encrypted.copyOfRange(0,12)));cipher.updateAAD(aad)
                    return cipher.doFinal(encrypted,12,encrypted.size-12)
                }finally{key.fill(0)}
            }
        }
        return ConfigurationJournalFiles(root,File(context.filesDir,"configuration-recovery-route.json"),cipherOverride?:cipher) {directory->
            check(directory.isDirectory)
            val descriptor=Os.open(directory.path,OsConstants.O_RDONLY,0)
            try{Os.fsync(descriptor)}finally{Os.close(descriptor)}
        }
    }
}
