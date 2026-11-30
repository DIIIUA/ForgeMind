package com.forgemind.app

import com.forgemind.app.data.config.ConfigurationLocalKeyCipher
import org.junit.Assert.*
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class ConfigurationLocalKeyCipherTests {
    @Test fun localFormatCanBeReadByTheExistingNonceAndAadProtocol() {
        val key=ByteArray(32){it.toByte()};val plain="世界🙂LONG_END".repeat(1000).toByteArray();val aad="operation\nbinding\nbefore".toByteArray()
        ConfigurationLocalKeyCipher(key).use{local->
            val encrypted=local.encrypt(plain,aad)
            val standard=Cipher.getInstance("AES/GCM/NoPadding")
            standard.init(Cipher.DECRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,encrypted.copyOfRange(0,12)))
            standard.updateAAD(aad);assertArrayEquals(plain,standard.doFinal(encrypted,12,encrypted.size-12))
        }
    }
    @Test fun callerKeyIsNotRetainedAndClosedCipherCannotBeReused() {
        val key=ByteArray(32){7};val cipher=ConfigurationLocalKeyCipher(key);key.fill(0)
        val plain="SYNTHETIC_END".toByteArray();val encrypted=cipher.encrypt(plain,byteArrayOf(1))
        assertArrayEquals(plain,cipher.decrypt(encrypted,byteArrayOf(1)));cipher.close()
        assertThrows(IllegalStateException::class.java){cipher.encrypt(plain,byteArrayOf(1))}
        assertThrows(IllegalStateException::class.java){cipher.decrypt(encrypted,byteArrayOf(1))}
    }
    @Test fun tamperWrongKeyAndWrongBindingAreRejected() {
        ConfigurationLocalKeyCipher(ByteArray(32){1}).use{cipher->
            val encrypted=cipher.encrypt(byteArrayOf(1,2,3),byteArrayOf(4))
            assertThrows(javax.crypto.AEADBadTagException::class.java){cipher.decrypt(encrypted,byteArrayOf(5))}
            val changed=encrypted.copyOf();changed[changed.lastIndex]=(changed.last().toInt() xor 1).toByte()
            assertThrows(javax.crypto.AEADBadTagException::class.java){cipher.decrypt(changed,byteArrayOf(4))}
            ConfigurationLocalKeyCipher(ByteArray(32){2}).use{wrong->assertThrows(javax.crypto.AEADBadTagException::class.java){wrong.decrypt(encrypted,byteArrayOf(4))}}
            assertThrows(IllegalArgumentException::class.java){cipher.decrypt(ByteArray(27),byteArrayOf(4))}
        }
    }
    @Test fun everyFileGetsItsOwnNonce() {
        ConfigurationLocalKeyCipher(ByteArray(32){3}).use{cipher->
            val first=cipher.encrypt(byteArrayOf(1),byteArrayOf(2));val second=cipher.encrypt(byteArrayOf(1),byteArrayOf(2))
            assertFalse(first.copyOfRange(0,12).contentEquals(second.copyOfRange(0,12)))
            assertArrayEquals(byteArrayOf(1),cipher.decrypt(first,byteArrayOf(2)));assertArrayEquals(byteArrayOf(1),cipher.decrypt(second,byteArrayOf(2)))
        }
    }
    @Test fun invalidKeyLengthsAreNeverConvertedIntoANewKey() {
        for(size in listOf(0,16,31,33))assertThrows(IllegalArgumentException::class.java){ConfigurationLocalKeyCipher(ByteArray(size))}
    }
}
