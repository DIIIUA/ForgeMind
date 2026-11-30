package com.forgemind.app.data.sync

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.*
import java.util.UUID

@Serializable
data class HistorySyncObjectRef(val name:String,val sha256:String,val bytes:Long) {
    fun validate(){require(validName(name) && HistorySyncMerge.hash(sha256) && bytes in 1..HistorySyncCipher.MAX_CIPHER)}
    companion object {
        internal fun validName(name:String):Boolean {
            val suffix=name.substringAfterLast('.',"");if(suffix !in setOf("snapshot","revision"))return false
            val id=name.substringBeforeLast('.');return runCatching{UUID.fromString(id).toString()==id}.getOrDefault(false)
        }
    }
}
@Serializable data class HistorySyncRevisionRef(val objectRef:HistorySyncObjectRef,val generation:Long) {
    fun validate(){objectRef.validate();require(objectRef.name.endsWith(".revision") && objectRef.bytes<=HistorySyncTransport.MAX_METADATA && generation>=0)}
}
@Serializable data class HistorySyncRevision(val version:Int=1,val workspace:String,val writer:String,
    val generation:Long,val snapshot:HistorySyncObjectRef,val parent:HistorySyncRevisionRef?) {
    fun validate(){require(version==1 && UUID.fromString(workspace).toString()==workspace && UUID.fromString(writer).toString()==writer)
        snapshot.validate();require(snapshot.name.endsWith(".snapshot") && generation>=0)
        if(generation==0L)require(parent==null) else {requireNotNull(parent).validate();require(parent.generation==generation-1)}}
}
@Serializable data class HistorySyncRootPointer(val version:Int=1,val workspace:String,val current:HistorySyncRevisionRef) {
    fun validate(){require(version==1 && UUID.fromString(workspace).toString()==workspace);current.validate()}
}
data class HistorySyncObservedHead(val pointer:HistorySyncRootPointer,val etag:String)
data class HistorySyncStagedSnapshot(val ref:HistorySyncObjectRef,val file:File)

/** Immutable authenticated ancestry precedes CAS publication. Local baseline is advanced only by the apply owner. */
class HistorySyncProtocol(private val transport:HistorySyncTransport,private val config:HistorySyncRemoteConfig,
    private val password:String,private val key:HistorySyncKey,private val scratch:File,private val writer:String) {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    init {require(UUID.fromString(writer).toString()==writer);check(scratch.isDirectory || scratch.mkdirs())}
    private fun context(kind:String,name:String)=config.workspace+"/"+kind+"/"+name
    private fun owned(suffix:String)=File(scratch,"sync-${UUID.randomUUID()}.$suffix")
    private fun encode(bytes:ByteArray,kind:String,name:String):ByteArray {
        require(bytes.size<=16384)
        return ByteArrayOutputStream().use{out->HistorySyncCipher.encrypt(ByteArrayInputStream(bytes),out,key,context(kind,name));out.toByteArray()}
    }
    private fun decode(bytes:ByteArray,kind:String,name:String):ByteArray {
        require(bytes.size<=HistorySyncTransport.MAX_METADATA)
        val out=ByteArrayOutputStream();HistorySyncCipher.decrypt(ByteArrayInputStream(bytes),out,key,context(kind,name))
        return out.toByteArray().also{require(it.size<=16384)}
    }
    suspend fun current():HistorySyncObservedHead? {
        val remote=transport.root(config,password)?:return null
        val plain=decode(remote.bytes,"head","index")
        val pointer=try{json.decodeFromString<HistorySyncRootPointer>(plain.toString(Charsets.UTF_8)).also{it.validate();check(it.workspace==config.workspace)}}finally{plain.fill(0)}
        return HistorySyncObservedHead(pointer,remote.etag)
    }
    suspend fun revision(ref:HistorySyncRevisionRef):HistorySyncRevision {
        ref.validate();val bytes=transport.metadata(config,password,ref.objectRef.name)
        check(bytes.size.toLong()==ref.objectRef.bytes && HistorySyncHashes.bytes(bytes)==ref.objectRef.sha256)
        val plain=decode(bytes,"revision",ref.objectRef.name)
        return try{json.decodeFromString<HistorySyncRevision>(plain.toString(Charsets.UTF_8)).also {
            it.validate();check(it.workspace==config.workspace && it.generation==ref.generation)
        }}finally{plain.fill(0)}
    }
    /** A same-generation fork or replay is never treated as a newer valid remote. */
    suspend fun requireDescendant(base:HistorySyncRevisionRef?,head:HistorySyncRevisionRef) {
        head.validate();base?.validate()
        if(base==null){revision(head);return}
        check(head.generation>=base.generation){"Remote synchronization history was rolled back"}
        var at=head;var traversed=0
        while(at.generation>base.generation) {
            currentCoroutineContext().ensureActive();check(traversed++<10000){"Synchronization ancestry requires explicit review"}
            at=requireNotNull(revision(at).parent)
        }
        check(at==base){"Remote synchronization history belongs to another branch"}
    }
    fun stageSnapshot(plain:File):HistorySyncStagedSnapshot {
        require(plain.isFile && plain.length()<=HistorySyncCipher.MAX_PLAIN)
        val name=UUID.randomUUID().toString()+".snapshot";val file=owned("cipher")
        try {
            check(file.createNewFile())
            FileOutputStream(file).use{out->plain.inputStream().use{HistorySyncCipher.encrypt(it,out,key,context("snapshot",name))};out.fd.sync()}
            return HistorySyncStagedSnapshot(HistorySyncObjectRef(name,HistorySyncHashes.file(file),file.length()).also{it.validate()},file)
        }catch(error:Throwable){file.delete();throw error}
    }
    suspend fun downloadSnapshot(ref:HistorySyncRevisionRef):File {
        val objectRef=revision(ref).snapshot;val encrypted=owned("incoming");val plain=owned("plain")
        try {
            transport.download(config,password,objectRef,encrypted);check(plain.createNewFile())
            val coroutine=currentCoroutineContext()
            FileOutputStream(plain).use{out->encrypted.inputStream().use{HistorySyncCipher.decrypt(it,out,key,context("snapshot",objectRef.name)){coroutine.ensureActive()}};out.fd.sync()}
            return plain
        }catch(error:Throwable){plain.delete();throw error}finally{encrypted.delete()}
    }
    suspend fun publish(snapshot:HistorySyncStagedSnapshot,parent:HistorySyncObservedHead?):HistorySyncObservedHead {
        snapshot.ref.validate();parent?.pointer?.let{it.validate();check(it.workspace==config.workspace)}
        transport.ensureCollection(config,password);transport.upload(config,password,snapshot.ref,snapshot.file)
        val next=HistorySyncRevision(workspace=config.workspace,writer=writer,generation=parent?.pointer?.current?.generation?.let{Math.addExact(it,1)}?:0,
            snapshot=snapshot.ref,parent=parent?.pointer?.current).also{it.validate()}
        val name=UUID.randomUUID().toString()+".revision"
        val payload=json.encodeToString(next).toByteArray(Charsets.UTF_8)
        val encrypted=try{encode(payload,"revision",name)}finally{payload.fill(0)}
        val ref=HistorySyncRevisionRef(HistorySyncObjectRef(name,HistorySyncHashes.bytes(encrypted),encrypted.size.toLong()),next.generation)
        val file=owned("revision")
        try{check(file.createNewFile());FileOutputStream(file).use{it.write(encrypted);it.fd.sync()};transport.upload(config,password,ref.objectRef,file)}
        finally{file.delete();encrypted.fill(0)}
        val pointer=HistorySyncRootPointer(workspace=config.workspace,current=ref)
        val bytes=json.encodeToString(pointer).toByteArray(Charsets.UTF_8)
        val root=try{encode(bytes,"head","index")}finally{bytes.fill(0)}
        val etag=try{transport.compareAndSetRoot(config,password,parent?.etag,root)}finally{root.fill(0)}
        return HistorySyncObservedHead(pointer,etag)
    }
    override fun toString()="HistorySyncProtocol(redacted)"
}
