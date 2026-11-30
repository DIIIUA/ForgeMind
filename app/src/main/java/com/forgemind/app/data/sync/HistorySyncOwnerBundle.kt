package com.forgemind.app.data.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.*
import java.security.MessageDigest
import java.util.UUID

@Serializable data class HistorySyncOwnerPackageHeader(val version:Int=1,val source:HistorySyncOwnerToken,
    val reviewBytes:Long=0,val reviewSha256:String?=null) {
    fun validate() {
        require(version==1);source.validate();require(source.role.isHistory)
        require(reviewBytes in 0..HistorySyncOwnerBundle.MAX_REVIEW)
        if(reviewBytes==0L)require(reviewSha256==null) else require(reviewSha256?.let(HistorySyncMerge::hash)==true)
    }
}
class HistorySyncOwnerPackage internal constructor(val header:HistorySyncOwnerPackageHeader,val ciphertext:File,
    val metadata:File?):Closeable {
    override fun close(){ciphertext.delete();metadata?.delete()}
}
class HistorySyncOwnerOpened(val snapshot:HistorySyncSnapshot,val originVerified:Boolean):Closeable {
    override fun close()=snapshot.close()
}

/** Portable wrapper around the ORIGINAL ciphertext. It does not require an Android key to export.
 * The outer checksum proves a complete copy, not authorization. Only authenticated inner content
 * can become a preview/restore source. No header value ever selects a local filesystem path.
 */
object HistorySyncOwnerBundle {
    const val MAX_REVIEW=64L*1024*1024+65536
    const val MAX_BYTES=HistorySyncCipher.MAX_CIPHER+MAX_REVIEW+32768
    private val magic="FMSOWN01".toByteArray(Charsets.US_ASCII)
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    /** Metadata hint only; callers must not treat this as a verified preview. */
    fun header(input:InputStream):HistorySyncOwnerPackageHeader {
        val stream=DataInputStream(input);val seen=ByteArray(8);stream.readFully(seen);require(seen.contentEquals(magic))
        val size=stream.readInt();require(size in 1..16384);val raw=ByteArray(size);stream.readFully(raw)
        return json.decodeFromString<HistorySyncOwnerPackageHeader>(raw.toString(Charsets.UTF_8)).also{it.validate()}
    }
    private fun temporary(root:File,suffix:String)=File(root,"history-owner-"+UUID.randomUUID()+suffix).also{check(it.createNewFile())}
    fun write(source:HistorySyncOwnerSource,output:OutputStream,cancelled:()->Unit={}) {
        source.token.validate()
        val metadata=source.review;val header=HistorySyncOwnerPackageHeader(source=source.token,
            reviewBytes=metadata?.length()?:0,reviewSha256=metadata?.let{HistorySyncHashes.file(it,cancelled)}).also{it.validate()}
        val encoded=json.encodeToString(header).toByteArray(Charsets.UTF_8);require(encoded.size in 1..16384)
        val digest=MessageDigest.getInstance("SHA-256")
        val observed=java.security.DigestOutputStream(output,digest);val out=DataOutputStream(observed)
        out.write(magic);out.writeInt(encoded.size);out.write(encoded)
        fun copy(file:File,expectedBytes:Long,expectedHash:String) {
            val hash=MessageDigest.getInstance("SHA-256");var bytes=0L;val buffer=ByteArray(65536)
            file.inputStream().use{input->while(true){cancelled();val n=input.read(buffer);if(n<0)break
                bytes+=n;require(bytes<=expectedBytes);hash.update(buffer,0,n);out.write(buffer,0,n)}}
            check(bytes==expectedBytes && hash.digest().joinToString(""){"%02x".format(it)}==expectedHash){"Retained history changed during export"}
        }
        copy(source.file,header.source.bytes,header.source.sha256)
        metadata?.let{copy(it,header.reviewBytes,checkNotNull(header.reviewSha256))}
        cancelled();out.flush();val footer=digest.digest();output.write(footer);output.flush()
    }
    fun read(input:InputStream,scratch:File,cancelled:()->Unit={}):HistorySyncOwnerPackage {
        check(scratch.isDirectory || scratch.mkdirs())
        val hash=MessageDigest.getInstance("SHA-256");val stream=DataInputStream(java.security.DigestInputStream(input,hash))
        val header=header(stream)
        var cipher:File?=null;var metadata:File?=null
        try {
            fun receive(bytes:Long,expected:String,suffix:String):File {
                val file=temporary(scratch,suffix)
                try{val digest=MessageDigest.getInstance("SHA-256");var left=bytes;val buffer=ByteArray(65536)
                    FileOutputStream(file).use{out->while(left>0){cancelled();val n=stream.read(buffer,0,minOf(left,buffer.size.toLong()).toInt())
                        if(n<0)throw EOFException();if(n==0)continue
                        left-=n;digest.update(buffer,0,n);out.write(buffer,0,n)};out.fd.sync()}
                    check(digest.digest().joinToString(""){"%02x".format(it)}==expected);return file
                }catch(error:Throwable){file.delete();throw error}
            }
            cipher=receive(header.source.bytes,header.source.sha256,".cipher")
            if(header.reviewBytes>0)metadata=receive(header.reviewBytes,checkNotNull(header.reviewSha256),".metadata")
            val actual=hash.digest();val footer=ByteArray(32)
            // Read footer directly: it is not part of its own digest.
            DataInputStream(input).readFully(footer);require(MessageDigest.isEqual(actual,footer) && input.read()==-1)
            cancelled();return HistorySyncOwnerPackage(header,checkNotNull(cipher),metadata)
        }catch(error:Throwable){cipher?.delete();metadata?.delete();throw error}
    }
    fun open(bundle:HistorySyncOwnerPackage,workspace:String,key:HistorySyncKey,scratch:File,
        cancelled:()->Unit={}):HistorySyncOwnerOpened=openInternal(bundle,workspace,key,scratch,false,cancelled)
    fun openWithConfiguration(bundle:HistorySyncOwnerPackage,workspace:String,key:HistorySyncKey,scratch:File,
        cancelled:()->Unit={}):HistorySyncOwnerOpened=openInternal(bundle,workspace,key,scratch,true,cancelled)
    private fun openInternal(bundle:HistorySyncOwnerPackage,workspace:String,key:HistorySyncKey,scratch:File,
        configurationSupported:Boolean,cancelled:()->Unit):HistorySyncOwnerOpened {
        require(UUID.fromString(workspace).toString()==workspace);bundle.header.validate()
        val token=bundle.header.source
        val context=if(token.role in setOf(HistorySyncOwnerRole.CURSOR,HistorySyncOwnerRole.BEFORE))
            workspace+"/local-"+token.role.suffix+"/"+token.id else workspace+"/comparison/"+token.id+"/"+token.role.suffix
        check(scratch.isDirectory || scratch.mkdirs())
        val plain=temporary(scratch,".plain");val zip=File(scratch,"history-owner-"+UUID.randomUUID()+".zip")
        var expectedFingerprint:String?=null;var originVerified=false
        try {
            check(zip.createNewFile())
            FileOutputStream(plain).use{out->bundle.ciphertext.inputStream().use{HistorySyncCipher.decrypt(it,out,key,context,cancelled)};out.fd.sync()}
            if(token.role in setOf(HistorySyncOwnerRole.CURSOR,HistorySyncOwnerRole.BEFORE)) {
                DataInputStream(plain.inputStream()).use{input->
                    val size=input.readInt();require(size in 1..16384);val raw=ByteArray(size);input.readFully(raw)
                    val meta=json.decodeFromString<SyncCursorPayload>(raw.toString(Charsets.UTF_8))
                    require(meta.version==1 && meta.workspace==workspace && meta.binding==token.binding && meta.role==token.role.suffix)
                    if(token.role==HistorySyncOwnerRole.CURSOR){require(meta.epoch>0);checkNotNull(meta.revision).validate()}
                    else require(meta.epoch==0L && meta.revision==null)
                    require(HistorySyncMerge.hash(meta.snapshotSha256) && HistorySyncMerge.hash(meta.fingerprint))
                    FileOutputStream(zip).use{out->val buffer=ByteArray(65536);while(true){cancelled();val n=input.read(buffer);if(n<0)break;out.write(buffer,0,n)};out.fd.sync()}
                    check(HistorySyncHashes.file(zip,cancelled)==meta.snapshotSha256)
                    expectedFingerprint=meta.fingerprint;originVerified=true
                }
            }else {
                plain.inputStream().use{input->FileOutputStream(zip).use{out->val buffer=ByteArray(65536)
                    while(true){cancelled();val n=input.read(buffer);if(n<0)break;out.write(buffer,0,n)};out.fd.sync()}}
                val metadata=bundle.metadata
                if(metadata!=null) {
                    val decoded=temporary(scratch,".review")
                    try {
                        FileOutputStream(decoded).use{out->metadata.inputStream().use{
                            HistorySyncCipher.decrypt(it,out,key,workspace+"/comparison/"+token.id+"/review",cancelled)};out.fd.sync()}
                        require(decoded.length() in 1..64L*1024*1024)
                        val review=json.decodeFromString<HistorySyncReview>(decoded.readText(Charsets.UTF_8)).also{it.validate()}
                        val ref=if(token.role==HistorySyncOwnerRole.LOCAL)review.local else review.remote
                        require(review.id==token.id && review.scope.workspace==workspace && review.scope.binding==token.binding && review.scope.slot==token.slot)
                        require(ref.sha256==token.sha256 && ref.bytes==token.bytes);originVerified=true
                    }catch(cancelledError:java.util.concurrent.CancellationException){throw cancelledError}
                    catch(_:Exception){originVerified=false} // Content is independently GCM-authenticated; origin is reported as unverified.
                    finally{decoded.delete()}
                }
            }
            val snapshot=if(configurationSupported)HistorySyncSnapshot.readWithConfiguration(zip,scratch,workspace,ConfigurationSyncScope.entries.toSet(),cancelled)
                else HistorySyncSnapshot.read(zip,scratch,workspace,cancelled)
            try {val actual=snapshot.fingerprint();if(expectedFingerprint!=null)check(actual==expectedFingerprint);cancelled()
                return HistorySyncOwnerOpened(snapshot,originVerified)}catch(error:Throwable){snapshot.close();throw error}
        }finally{plain.delete();zip.delete()}
    }
}
