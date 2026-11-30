package com.forgemind.app.data.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

@Serializable private data class SyncCursorRoute(val version:Int=1,val workspace:String,val binding:String,
    val epoch:Long=0,val id:String?=null,val sha256:String?=null)
@Serializable internal data class SyncCursorPayload(val version:Int=1,val workspace:String,val binding:String,
    val role:String,val epoch:Long,val revision:HistorySyncRevisionRef?,val snapshotSha256:String,val fingerprint:String)

/** Encrypted production cursor/preimages. Root belongs in noBackup; scratch in private cache.
 * Key is borrowed for this job. DB selection binding prevents restore/reset becoming cloud deletions.
 * Immutable files survive uncertain publication; previous cursors and preimages are never removed.
 */
class HistorySyncFileCursor(private val root:File,private val scratch:File,private val workspace:String,
    private val binding:String,private val key:HistorySyncKey,private val syncDirectory:(File)->Unit,
    private val configurationSupported:Boolean=false):HistorySyncCursor {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private var observed=false
    private var expectedRoute:String?=null
    private val routeFile get()=File(root,"cursor.json")
    init {
        require(UUID.fromString(workspace).toString()==workspace && HistorySyncMerge.hash(binding))
        check(root.isDirectory || root.mkdirs());check(scratch.isDirectory || scratch.mkdirs())
        check(!Files.isSymbolicLink(root.toPath()) && !Files.isSymbolicLink(scratch.toPath()))
    }
    companion object {private val locks=ConcurrentHashMap<String,ReentrantLock>()}
    private fun <T> locked(action:()->T):T=locks.computeIfAbsent(root.canonicalPath){ReentrantLock()}.withLock {
        val file=File(root,"cursor.lock");check(!Files.isSymbolicLink(file.toPath()))
        RandomAccessFile(file,"rw").channel.use{channel->channel.lock().use{action()}}
    }
    private fun owned(id:String,role:String):File {
        require(UUID.fromString(id).toString()==id && role in setOf("cursor","before"))
        return File(root,"$id.$role").also{check(!Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile==root.canonicalFile)}
    }
    private fun routeBytes():ByteArray? {
        check(!Files.isSymbolicLink(routeFile.toPath()))
        if(!routeFile.exists())return null
        require(routeFile.isFile && routeFile.length() in 1..16384);return routeFile.readBytes()
    }
    private fun checkedRoute():SyncCursorRoute?=routeBytes()?.let{bytes->
        json.decodeFromString<SyncCursorRoute>(bytes.toString(Charsets.UTF_8)).also {
            require(it.version==1 && it.workspace==workspace && it.binding==binding && it.epoch>=0)
            if(it.id==null)require(it.sha256==null && it.epoch==0L)
            else {owned(it.id,"cursor");require(it.epoch>0 && HistorySyncMerge.hash(requireNotNull(it.sha256)))}
        }
    }
    private fun atomicRoute(route:SyncCursorRoute,expected:String?) {
        val bytes=json.encodeToString(route).toByteArray(Charsets.UTF_8)
        val temp=File(root,"route-"+UUID.randomUUID()+".partial")
        try {
            FileOutputStream(temp).use{it.write(bytes);it.fd.sync()}
            check(routeBytes()?.let(HistorySyncHashes::bytes)==expected){"Synchronization cursor changed"}
            Files.move(temp.toPath(),routeFile.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            syncDirectory(root)
        }finally{temp.delete()}
    }
    private fun initialize():SyncCursorRoute {
        checkedRoute()?.let{return it}
        check(root.listFiles().orEmpty().none{it.isFile && (it.extension in setOf("cursor","before") || it.name=="cursor.json")}) {
            "Synchronization cursor is missing; retained data requires owner review"
        }
        val empty=SyncCursorRoute(workspace=workspace,binding=binding);atomicRoute(empty,null);return empty
    }
    private fun payloadFile()=File(scratch,"sync-cursor-"+UUID.randomUUID()+".plain")
    private fun readSnapshot(file:File)=if(configurationSupported)HistorySyncSnapshot.readWithConfiguration(
        file,scratch,workspace,ConfigurationSyncScope.entries.toSet()) else HistorySyncSnapshot.read(file,scratch,workspace)
    private fun read(id:String,role:String,expectedHash:String?,epoch:Long):Pair<SyncCursorPayload,HistorySyncSnapshot> {
        val encrypted=owned(id,role);require(encrypted.isFile && encrypted.length() in 1..HistorySyncCipher.MAX_CIPHER)
        if(expectedHash!=null)check(HistorySyncHashes.file(encrypted)==expectedHash)
        val payload=payloadFile();val snapshot=payloadFile()
        try {
            check(payload.createNewFile())
            FileOutputStream(payload).use{out->encrypted.inputStream().use{
                HistorySyncCipher.decrypt(it,out,key,"$workspace/local-$role/$id")
            };out.fd.sync()}
            val metadata=payload.inputStream().use{input->
                val data=DataInputStream(input);val length=data.readInt();require(length in 1..16384)
                val bytes=ByteArray(length)
                val meta=try{data.readFully(bytes);json.decodeFromString<SyncCursorPayload>(bytes.toString(Charsets.UTF_8))}finally{bytes.fill(0)}
                require(meta.version==1 && meta.workspace==workspace && meta.binding==binding && meta.role==role && meta.epoch==epoch)
                require(HistorySyncMerge.hash(meta.snapshotSha256) && HistorySyncMerge.hash(meta.fingerprint))
                if(role=="cursor")requireNotNull(meta.revision).validate() else require(meta.revision==null)
                check(snapshot.createNewFile());FileOutputStream(snapshot).use{out->data.copyTo(out,65536);out.fd.sync()}
                check(HistorySyncHashes.file(snapshot)==meta.snapshotSha256);meta
            }
            val parsed=readSnapshot(snapshot)
            try{check(parsed.fingerprint()==metadata.fingerprint)}catch(error:Throwable){parsed.close();throw error}
            return metadata to parsed
        }finally{payload.delete();snapshot.delete()}
    }
    private fun candidate(snapshot:File,role:String,epoch:Long,revision:HistorySyncRevisionRef?):Pair<String,String> {
        require(snapshot.isFile && snapshot.length()<=HistorySyncCipher.MAX_PLAIN-16388)
        val fingerprint=readSnapshot(snapshot).use{it.fingerprint()}
        val metadata=SyncCursorPayload(workspace=workspace,binding=binding,role=role,epoch=epoch,revision=revision,
            snapshotSha256=HistorySyncHashes.file(snapshot),fingerprint=fingerprint)
        val bytes=json.encodeToString(metadata).toByteArray(Charsets.UTF_8);require(bytes.size<=16384)
        val id=UUID.randomUUID().toString();val destination=owned(id,role)
        val header=ByteArrayOutputStream().use{out->DataOutputStream(out).apply{writeInt(bytes.size);write(bytes);flush()};out.toByteArray()}
        try {
            check(destination.createNewFile())
            FileOutputStream(destination).use{out->SequenceInputStream(ByteArrayInputStream(header),snapshot.inputStream()).use {
                HistorySyncCipher.encrypt(it,out,key,"$workspace/local-$role/$id")
            };out.fd.sync()}
            syncDirectory(root);val hash=HistorySyncHashes.file(destination)
            read(id,role,hash,epoch).second.close();return id to hash
        }finally{bytes.fill(0);header.fill(0)}
    }
    internal fun retainedBefore(id:String,expectedHash:String):HistorySyncSnapshot=locked {
        require(HistorySyncMerge.hash(expectedHash));read(id,"before",expectedHash,0).second
    }
    override suspend fun load():HistorySyncBase? = locked {
        observed=false;val route=initialize()
        val fingerprint=HistorySyncHashes.bytes(checkNotNull(routeBytes()))
        val loaded=route.id?.let{id->
            val (metadata,snapshot)=read(id,"cursor",route.sha256,route.epoch)
            HistorySyncBase(checkNotNull(metadata.revision),snapshot)
        }
        if(routeBytes()?.let(HistorySyncHashes::bytes)!=fingerprint){loaded?.snapshot?.close();error("Synchronization cursor changed during read")}
        expectedRoute=fingerprint;observed=true;loaded
    }
    override suspend fun retainLocalSnapshot(plainSnapshot:File):Unit = locked {
        check(observed && routeBytes()?.let(HistorySyncHashes::bytes)==expectedRoute)
        candidate(plainSnapshot,"before",0,null);Unit
    }
    override suspend fun commit(revision:HistorySyncRevisionRef,plainSnapshot:File):Unit = locked {
        revision.validate();check(observed);check(routeBytes()?.let(HistorySyncHashes::bytes)==expectedRoute)
        val previous=checkNotNull(checkedRoute())
        if(previous.id!=null) {
            val (meta,snapshot)=read(previous.id,"cursor",previous.sha256,previous.epoch);snapshot.close()
            if(meta.revision==revision) {
                check(readSnapshot(plainSnapshot).use{it.fingerprint()}==meta.fingerprint){"Same remote revision has different snapshot contents"}
                return@locked
            }
            check(revision.generation>=checkNotNull(meta.revision).generation){"Cannot move the local cursor backwards"}
            if(revision.generation==meta.revision.generation)check(revision==meta.revision){"Cannot replace a same-generation cursor with a fork"}
        }
        val epoch=Math.addExact(previous.epoch,1);val (id,hash)=candidate(plainSnapshot,"cursor",epoch,revision)
        atomicRoute(SyncCursorRoute(workspace=workspace,binding=binding,epoch=epoch,id=id,sha256=hash),expectedRoute)
        expectedRoute=checkNotNull(routeBytes()).let(HistorySyncHashes::bytes);Unit
    }
}
