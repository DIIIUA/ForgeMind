package com.forgemind.app.data.config

import java.io.Closeable
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The existing local nonce+ciphertext format, with an explicitly owned temporary key for staging. */
internal class ConfigurationLocalKeyCipher(key:ByteArray):ConfigurationCipher,Closeable {
    private var keyBytes:ByteArray?=key.also{require(it.size==32)}.copyOf()
    @Synchronized override fun encrypt(plain:ByteArray,aad:ByteArray):ByteArray {
        val key=checkNotNull(keyBytes){"Local staging cipher was closed"}
        val nonce=ByteArray(12).also{SecureRandom().nextBytes(it)}
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,nonce));cipher.updateAAD(aad)
        return nonce+cipher.doFinal(plain)
    }
    @Synchronized override fun decrypt(encrypted:ByteArray,aad:ByteArray):ByteArray {
        val key=checkNotNull(keyBytes){"Local staging cipher was closed"};require(encrypted.size>=28)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,encrypted.copyOfRange(0,12)));cipher.updateAAD(aad)
        return cipher.doFinal(encrypted,12,encrypted.size-12)
    }
    @Synchronized override fun close(){keyBytes?.fill(0);keyBytes=null}
    override fun toString()="ConfigurationLocalKeyCipher(key=redacted)"
}
