package com.forgemind.app.data.recovery

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.*
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

@Serializable data class RecoveryDatabaseScope(val database:String,val revision:Long)
@Serializable data class VolatileRecoveryReceipt(val version:Int=1,val id:String,val scope:RecoveryDatabaseScope?,
    val episode:String,val bytes:Long,val sha256:String,val createdAt:Long,val claimedBy:String?=null)
@Serializable private data class RecoveryEpisode(val version:Int=1,val scope:RecoveryDatabaseScope,val id:String,val closed:Boolean=false)
data class VolatileRecoveryEntry(val id:String,val receipt:VolatileRecoveryReceipt?,val bytes:Long,val modifiedAt:Long)

/** Immutable payloads. A resolved failure episode is never reused by a later failure of the same DB. */
class VolatileRecoveryFiles(private val root:File,private val syncDirectory:(File)->Unit,
    private val now:()->Long=System::currentTimeMillis) {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val episodes get()=File(root,"episodes")
    private fun validScope(scope:RecoveryDatabaseScope)=DatabaseSelectionFiles.validName(scope.database) && scope.revision>=0
    private fun uuid(id:String)=runCatching{UUID.fromString(id).toString()==id}.getOrDefault(false)
    private fun directory(id:String):File {
        require(uuid(id));check(!Files.isSymbolicLink(root.toPath()))
        return File(root,id).also{check(!Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile==root.canonicalFile)}
    }
    private fun episodeFile(scope:RecoveryDatabaseScope):File {
        require(validScope(scope));check(!Files.isSymbolicLink(episodes.toPath()))
        val key=MessageDigest.getInstance("SHA-256").digest("${scope.database}\n${scope.revision}".toByteArray()).hex()
        return File(episodes,"$key.json")
    }
    private fun active(scope:RecoveryDatabaseScope):RecoveryEpisode?=runCatching {
        val file=episodeFile(scope);require(file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length() in 1..16_384)
        json.decodeFromString<RecoveryEpisode>(file.readText()).also{require(it.version==1 && it.scope==scope && uuid(it.id))}
    }.getOrNull()?.takeUnless{it.closed}
    private fun atomic(file:File,bytes:ByteArray) {
        check(file.parentFile.isDirectory || file.parentFile.mkdirs())
        val partial=File(file.parentFile,"${file.name}-${UUID.randomUUID()}.partial")
        try {
            FileOutputStream(partial).use{it.write(bytes);it.fd.sync()}
            Files.move(partial.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            syncDirectory(requireNotNull(file.parentFile))
        } finally {partial.delete()}
    }
    @Synchronized private fun episode(scope:RecoveryDatabaseScope?):String {
        if(scope==null)return UUID.randomUUID().toString()
        require(validScope(scope));active(scope)?.let{return it.id}
        val id=UUID.randomUUID().toString();val file=episodeFile(scope)
        // Keep an invalid previous pointer as evidence; it is never a payload and is never inferred as active.
        if(file.exists() && runCatching{
                require(file.length() in 1..16_384 && !Files.isSymbolicLink(file.toPath()))
                json.decodeFromString<RecoveryEpisode>(file.readText()).also{require(it.version==1 && it.scope==scope && uuid(it.id))}
            }.isFailure) {
            Files.move(file.toPath(),File(episodes,"unclassified-${UUID.randomUUID()}.json").toPath(),StandardCopyOption.ATOMIC_MOVE)
        }
        atomic(file,json.encodeToString(RecoveryEpisode(scope=scope,id=id)).toByteArray());return id
    }
    @Synchronized fun capture(scope:RecoveryDatabaseScope?,payload:String):VolatileRecoveryReceipt {
        if(scope!=null)require(validScope(scope))
        check(!Files.isSymbolicLink(root.toPath()) && (root.isDirectory || root.mkdirs()))
        val episode=runCatching{episode(scope)}.getOrElse{UUID.randomUUID().toString()}
        val id=UUID.randomUUID().toString();val folder=directory(id);check(folder.mkdir())
        val partial=File(folder,"payload.partial");val complete=File(folder,"payload.json")
        val sha=MessageDigest.getInstance("SHA-256");var bytes=0L
        // Failed partial payloads are retained too: metadata failure must not erase available user text.
        FileOutputStream(partial).use{file->
            val counted=object:FilterOutputStream(file) {
                override fun write(value:Int){out.write(value);sha.update(value.toByte());bytes++}
                override fun write(data:ByteArray,offset:Int,length:Int){out.write(data,offset,length);sha.update(data,offset,length);bytes+=length}
                override fun close(){flush()} // Finish the encoder before syncing the still-open file descriptor.
            }
            val encoder=Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            val writer=OutputStreamWriter(counted,encoder)
            var offset=0
            while(offset<payload.length){val count=minOf(8192,payload.length-offset);writer.write(payload,offset,count);offset+=count}
            writer.close();file.fd.sync()
        }
        Files.move(partial.toPath(),complete.toPath(),StandardCopyOption.ATOMIC_MOVE);syncDirectory(folder)
        val receipt=VolatileRecoveryReceipt(id=id,scope=scope,episode=episode,bytes=bytes,sha256=sha.digest().hex(),createdAt=now())
        atomic(File(folder,"receipt.json"),json.encodeToString(receipt).toByteArray());syncDirectory(root)
        return receipt
    }
    fun receipt(id:String):VolatileRecoveryReceipt {
        val folder=directory(id);val file=File(folder,"receipt.json")
        require(file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length() in 1..16_384)
        return json.decodeFromString<VolatileRecoveryReceipt>(file.readText()).also {
            require(it.version==1 && it.id==id && uuid(it.episode) && it.bytes>=0 && it.sha256.matches(Regex("[a-f0-9]{64}")))
            require(it.scope==null || validScope(it.scope));require(it.claimedBy==null || uuid(it.claimedBy))
        }
    }
    fun payload(id:String):File {
        val folder=directory(id)
        return listOf("payload.json","payload.partial").map{File(folder,it)}.firstOrNull {
            it.isFile && !Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile==folder.canonicalFile
        }?:error("Captured payload is unavailable")
    }
    fun list():List<VolatileRecoveryEntry> {
        if(!root.exists())return emptyList()
        check(!Files.isSymbolicLink(root.toPath()))
        return root.listFiles().orEmpty().filter{it.isDirectory && uuid(it.name) && !Files.isSymbolicLink(it.toPath())}.mapNotNull {folder->
            runCatching {val payload=payload(folder.name);VolatileRecoveryEntry(folder.name,runCatching{receipt(folder.name)}.getOrNull(),payload.length(),payload.lastModified())}.getOrNull()
        }.sortedByDescending{it.receipt?.createdAt?:it.modifiedAt}
    }
    fun eligible(scope:RecoveryDatabaseScope):List<VolatileRecoveryReceipt> {
        val episode=active(scope)?.id?:return emptyList()
        return list().mapNotNull{it.receipt}.filter{it.scope==scope && it.episode==episode && it.claimedBy==null}
    }
    fun copyVerified(id:String,output:OutputStream,cancelled:()->Unit = {}):VolatileRecoveryReceipt {
        val expected=receipt(id);val file=payload(id);require(file.name=="payload.json" && file.length()==expected.bytes)
        val sha=MessageDigest.getInstance("SHA-256");var bytes=0L
        file.inputStream().use{input->val buffer=ByteArray(65_536)
            while(true){cancelled();val n=input.read(buffer);if(n<0)break;output.write(buffer,0,n);sha.update(buffer,0,n);bytes+=n}}
        check(bytes==expected.bytes && sha.digest().hex()==expected.sha256 && receipt(id)==expected){"Captured payload changed"}
        return expected
    }
    @Synchronized fun claim(id:String,archive:String) {
        require(uuid(archive));val old=receipt(id);require(old.claimedBy==null || old.claimedBy==archive)
        atomic(File(directory(id),"receipt.json"),json.encodeToString(old.copy(claimedBy=archive)).toByteArray())
    }
    @Synchronized fun resolve(scope:RecoveryDatabaseScope) {
        val episode=active(scope)?:return
        atomic(episodeFile(scope),json.encodeToString(episode.copy(closed=true)).toByteArray())
    }
    private fun ByteArray.hex()=joinToString(""){"%02x".format(it)}
}
