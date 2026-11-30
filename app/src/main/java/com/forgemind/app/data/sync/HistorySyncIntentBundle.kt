package com.forgemind.app.data.sync

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.*
import java.security.MessageDigest
import java.util.UUID

@Serializable data class HistorySyncIntentHeader(val version:Int=1,val source:HistorySyncOwnerToken) {
    fun validate(){
        source.validate()
        when(source.role) {
            HistorySyncOwnerRole.INTENT->require(version==1 && source.bytes<=HistorySyncIntentBundle.MAX_CIPHER)
            HistorySyncOwnerRole.CONFIGURATION_INTENT->require(version==2 && source.bytes<=HistorySyncIntentBundle.MAX_CONFIGURATION_CIPHER)
            else->throw IllegalArgumentException("A history snapshot is not an operation artifact")
        }
    }
}
class HistorySyncIntentPackage internal constructor(val header:HistorySyncIntentHeader,val ciphertext:File):Closeable {
    override fun close(){ciphertext.delete()}
}

/** Portable ORIGINAL operation cipher, with a distinct magic/type from full-history .fmsync.
 * Copy checksum is not authorization. Only inner GCM + typed scope validation permit inspection.
 * A physical file UUID is NOT the operation ID in its decrypted payload.
 */
@OptIn(ExperimentalSerializationApi::class)
object HistorySyncIntentBundle {
    const val MAX_PLAIN=32L*1024*1024
    const val MAX_CIPHER=MAX_PLAIN+65536
    const val MAX_CONFIGURATION_PLAIN=128L*1024*1024
    const val MAX_CONFIGURATION_CIPHER=MAX_CONFIGURATION_PLAIN+(MAX_CONFIGURATION_PLAIN/HistorySyncCipher.CHUNK+1)*20+28L
    const val MAX_BYTES=MAX_CONFIGURATION_CIPHER+32768
    private val magic="FMSINT01".toByteArray(Charsets.US_ASCII)
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    fun header(input:InputStream):HistorySyncIntentHeader {
        val stream=DataInputStream(input);val seen=ByteArray(8);stream.readFully(seen);require(seen.contentEquals(magic))
        val size=stream.readInt();require(size in 1..16384);val raw=ByteArray(size);stream.readFully(raw)
        return json.decodeFromString<HistorySyncIntentHeader>(raw.toString(Charsets.UTF_8)).also{it.validate()}
    }
    private fun temporary(parent:File,suffix:String)=File(parent,"intent-owner-"+UUID.randomUUID()+suffix).also{check(it.createNewFile())}
    fun write(source:HistorySyncOwnerSource,output:OutputStream,cancelled:()->Unit={}) {
        val header=HistorySyncIntentHeader(version=if(source.token.role==HistorySyncOwnerRole.CONFIGURATION_INTENT)2 else 1,
            source=source.token).also{it.validate()}
        val encoded=json.encodeToString(header).toByteArray(Charsets.UTF_8);require(encoded.size in 1..16384)
        val digest=MessageDigest.getInstance("SHA-256");val out=DataOutputStream(java.security.DigestOutputStream(output,digest))
        out.write(magic);out.writeInt(encoded.size);out.write(encoded)
        val cipherHash=MessageDigest.getInstance("SHA-256");var bytes=0L;val buffer=ByteArray(65536)
        source.file.inputStream().use{input->while(true){cancelled();val n=input.read(buffer);if(n<0)break
            bytes+=n;require(bytes<=header.source.bytes);cipherHash.update(buffer,0,n);out.write(buffer,0,n)}}
        check(bytes==header.source.bytes && cipherHash.digest().joinToString(""){"%02x".format(it)}==header.source.sha256)
        cancelled();out.flush();output.write(digest.digest());output.flush()
    }
    fun read(input:InputStream,scratch:File,cancelled:()->Unit={}):HistorySyncIntentPackage {
        check(scratch.isDirectory || scratch.mkdirs())
        val digest=MessageDigest.getInstance("SHA-256");val stream=DataInputStream(java.security.DigestInputStream(input,digest))
        val header=header(stream);val file=temporary(scratch,".cipher")
        try {
            val hash=MessageDigest.getInstance("SHA-256");var left=header.source.bytes;val buffer=ByteArray(65536)
            FileOutputStream(file).use{out->while(left>0){cancelled();val n=stream.read(buffer,0,minOf(left,buffer.size.toLong()).toInt())
                if(n<0)throw EOFException();if(n==0)continue;left-=n;hash.update(buffer,0,n);out.write(buffer,0,n)};out.fd.sync()}
            check(hash.digest().joinToString(""){"%02x".format(it)}==header.source.sha256)
            val expected=digest.digest();val footer=ByteArray(32);DataInputStream(input).readFully(footer)
            require(MessageDigest.isEqual(expected,footer) && input.read()==-1);cancelled()
            return HistorySyncIntentPackage(header,file)
        }catch(error:Throwable){file.delete();throw error}
    }
    fun open(pack:HistorySyncIntentPackage,workspace:String,key:HistorySyncKey,scratch:File,
        cancelled:()->Unit={}):HistorySyncScheduleIntent {
        require(pack.header.source.role==HistorySyncOwnerRole.INTENT)
        require(UUID.fromString(workspace).toString()==workspace);pack.header.validate()
        check(scratch.isDirectory || scratch.mkdirs());val plain=temporary(scratch,".plain")
        try {
            val source=pack.header.source
            FileOutputStream(plain).use{out->pack.ciphertext.inputStream().use{
                HistorySyncCipher.decrypt(it,out,key,workspace+"/schedule-journal/"+source.id,cancelled)};out.fd.sync()}
            require(plain.length() in 1..MAX_PLAIN)
            cancelled();val record=plain.inputStream().use{json.decodeFromStream<HistorySyncScheduleIntent>(it)}
            record.validate();require(record.workspace==workspace && record.binding==source.binding)
            cancelled();return record
        }finally{plain.delete()}
    }
    internal suspend fun openConfiguration(pack:HistorySyncIntentPackage,workspace:String,key:HistorySyncKey,scratch:File,
        cancelled:()->Unit={}):ConfigurationSyncEnvelope {
        require(pack.header.source.role==HistorySyncOwnerRole.CONFIGURATION_INTENT)
        require(UUID.fromString(workspace).toString()==workspace);pack.header.validate()
        check(scratch.isDirectory || scratch.mkdirs());val plain=temporary(scratch,".plain")
        try {
            val source=pack.header.source
            FileOutputStream(plain).use{out->pack.ciphertext.inputStream().use{
                HistorySyncCipher.decrypt(it,out,key,workspace+"/configuration-journal/"+source.id,cancelled)};out.fd.sync()}
            require(plain.length() in 1..MAX_CONFIGURATION_PLAIN);cancelled()
            val retained=plain.inputStream().use{json.decodeFromStream<ConfigurationSyncEnvelope>(it)}
            retained.validate();val record=retained.intent
            require(record.workspace==workspace && record.binding==source.binding)
            record.verifyProjection();cancelled();return retained
        }finally{plain.delete()}
    }
}
