package com.forgemind.app.data.sync

import java.io.*
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Portable owner password derives a workspace key. Android storage of this key is a separate adapter. */
class HistorySyncKey private constructor(private val material:ByteArray):Closeable {
    private var closed=false
    @Synchronized internal fun objectKey(salt:ByteArray):ByteArray {
        check(!closed);val mac=Mac.getInstance("HmacSHA256");mac.init(SecretKeySpec(material,"HmacSHA256"))
        mac.update("ForgeMind/history-sync/object/v1".toByteArray(Charsets.UTF_8));return mac.doFinal(salt)
    }
    @Synchronized override fun close(){material.fill(0);closed=true}
    /** Only the dedicated local job-key adapter may persist this copy, under Android Keystore encryption. */
    @Synchronized internal fun copyMaterial():ByteArray {check(!closed);return material.copyOf()}
    override fun toString()="HistorySyncKey(redacted)"
    companion object {
        fun fromPassword(workspace:String,password:CharArray):HistorySyncKey {
            require(UUID.fromString(workspace).toString()==workspace && password.size>=12)
            val spec=PBEKeySpec(password,("ForgeMind/history-sync/password/v1/"+workspace).toByteArray(Charsets.UTF_8),210000,256)
            return try{HistorySyncKey(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded)}finally{spec.clearPassword()}
        }
        internal fun fromMaterial(bytes:ByteArray):HistorySyncKey {require(bytes.size==32);return HistorySyncKey(bytes.copyOf())}
    }
}

/** Bounded authenticated frames, including a required final frame. Streams remain owned by the caller.
 * Decryption output is provisional until this method returns: publish only a private staging file afterwards.
 * CipherInputStream is deliberately avoided: it may suppress authentication errors.
 */
object HistorySyncCipher {
    const val CHUNK=65536
    const val MAX_PLAIN=512L*1024*1024
    const val MAX_CIPHER=MAX_PLAIN+(MAX_PLAIN/CHUNK+1)*20+28
    private val magic="FMSYNC01".toByteArray(Charsets.US_ASCII)
    private val random=SecureRandom()
    private fun aad(header:ByteArray,context:String,index:Long,length:Int):ByteArray {
        val text=context.toByteArray(Charsets.UTF_8);require(text.size in 1..512)
        return header+ByteBuffer.allocate(4).putInt(text.size).array()+text+
            ByteBuffer.allocate(13).putLong(index).putInt(length).put(if(length==0)1.toByte() else 0.toByte()).array()
    }
    private fun cipher(mode:Int,key:ByteArray,header:ByteArray,context:String,index:Long,length:Int):Cipher {
        val iv=header.copyOfRange(24,28)+ByteBuffer.allocate(8).putLong(index).array()
        return Cipher.getInstance("AES/GCM/NoPadding").also {
            it.init(mode,SecretKeySpec(key,"AES"),GCMParameterSpec(128,iv));it.updateAAD(aad(header,context,index,length))
        }
    }
    fun encrypt(input:InputStream,output:OutputStream,key:HistorySyncKey,context:String,cancelled:()->Unit={}):Long {
        require(context.toByteArray(Charsets.UTF_8).size in 1..512)
        val salt=ByteArray(16).also(random::nextBytes);val header=magic+salt+ByteArray(4).also(random::nextBytes)
        val secret=key.objectKey(salt);val buffer=ByteArray(CHUNK);val out=DataOutputStream(output)
        try {
            out.write(header);var index=0L;var total=0L
            while(true) {
                cancelled();var used=0
                while(used<buffer.size) {val n=input.read(buffer,used,buffer.size-used);if(n<0)break
                    if(n==0){val one=input.read();if(one<0)break;buffer[used++]=one.toByte()}else used+=n
                    cancelled()}
                if(used==0)break
                total+=used;require(total<=MAX_PLAIN)
                val encrypted=cipher(Cipher.ENCRYPT_MODE,secret,header,context,index++,used).doFinal(buffer,0,used)
                try{out.writeInt(used);out.write(encrypted)}finally{encrypted.fill(0);buffer.fill(0)}
            }
            cancelled();val end=cipher(Cipher.ENCRYPT_MODE,secret,header,context,index,0).doFinal()
            try{out.writeInt(0);out.write(end);out.flush()}finally{end.fill(0)}
            return total
        }finally{secret.fill(0);buffer.fill(0);salt.fill(0)}
    }
    fun decrypt(input:InputStream,output:OutputStream,key:HistorySyncKey,context:String,cancelled:()->Unit={}):Long {
        require(context.toByteArray(Charsets.UTF_8).size in 1..512)
        val stream=DataInputStream(input);val header=ByteArray(28);stream.readFully(header)
        require(header.copyOfRange(0,8).contentEquals(magic)){"Unsupported history synchronization encryption"}
        val salt=header.copyOfRange(8,24);val secret=key.objectKey(salt)
        try {
            var total=0L;var index=0L
            while(true) {
                cancelled();val length=stream.readInt();require(length in 0..CHUNK)
                val encrypted=ByteArray(length+16)
                val plain=try{stream.readFully(encrypted);cipher(Cipher.DECRYPT_MODE,secret,header,context,index++,length).doFinal(encrypted)}
                    finally{encrypted.fill(0)}
                try {
                    require(plain.size==length);total+=length;require(total<=MAX_PLAIN)
                    if(length==0){require(stream.read()==-1){"Trailing synchronization ciphertext"};output.flush();return total}
                    output.write(plain)
                }finally{plain.fill(0)}
            }
        }finally{secret.fill(0);salt.fill(0)}
    }
}
