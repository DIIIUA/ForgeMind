package com.forgemind.app.data.sync

import com.forgemind.app.data.config.ConfigurationDocuments
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

@Serializable data class HistorySyncClient(val slot:String,val workspace:String,val binding:String) {
    fun validate(){require(HistorySyncMerge.hash(slot) && HistorySyncMerge.hash(binding) && UUID.fromString(workspace).toString()==workspace)}
}
@Serializable private data class ClientList(val version:Int=1,val clients:List<HistorySyncClient> = emptyList())
@Serializable private data class ClientEnvelope(val payload:String,val sha256:String)

/** Regular-backup witness detects missing noBackup clients, including on an Android restore.
 * Metadata contains identities only, never history, passwords or master-key material.
 */
class HistorySyncClients(private val root:File,private val route:File,private val syncDirectory:(File)->Unit) {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val lock=locks.computeIfAbsent(route.canonicalPath){ReentrantLock()}
    private fun <T> locked(action:()->T):T=lock.withLock {
        historySyncDirectory(route.parentFile!!,syncDirectory)
        val file=File(route.parentFile,"clients.lock");check(!Files.isSymbolicLink(file.toPath()))
        FileOutputStream(file,true).channel.use{channel->channel.lock().use{action()}}
    }
    private fun list():ClientList {
        check(!Files.isSymbolicLink(root.toPath()))
        check(!Files.isSymbolicLink(route.toPath()))
        if(!route.exists()) {
            check(!root.exists() || root.walkTopDown().none{it.isFile}){"Retained sync clients lost their witness"}
            return ClientList()
        }
        check(route.isFile && route.length() in 1..2L*1024*1024)
        val envelope=json.decodeFromString<ClientEnvelope>(route.readText(Charsets.UTF_8))
        val bytes=ConfigurationDocuments.utf8(envelope.payload)
        try{check(HistorySyncHashes.bytes(bytes)==envelope.sha256)}finally{bytes.fill(0)}
        return json.decodeFromString<ClientList>(envelope.payload).also {
            require(it.version==1 && it.clients.size<=4096);it.clients.forEach(HistorySyncClient::validate)
            require(it.clients.map{c->c.slot to c.binding}.distinct().size==it.clients.size)
        }
    }
    fun directory(client:HistorySyncClient):File {
        client.validate();check(!Files.isSymbolicLink(root.toPath()))
        val slot=File(root,client.slot);check(!Files.isSymbolicLink(slot.toPath()))
        return File(slot,client.binding).also{check(!Files.isSymbolicLink(it.toPath()))}
    }
    private fun checked(client:HistorySyncClient):HistorySyncClient {
        val directory=directory(client)
        check(directory.isDirectory){"Retained synchronization client is missing"}
        for(name in listOf("cursor","schedules")) {
            val child=File(directory,name);check(child.isDirectory && !Files.isSymbolicLink(child.toPath())){"Retained synchronization state is missing"}
        }
        return client
    }
    fun all():List<HistorySyncClient> = locked{list().clients.map(::checked)}
    /** Read-only identity hints remain available when a retained noBackup subtree is missing. */
    internal fun identities():List<HistorySyncClient> = locked{list().clients.toList()}
    fun register(client:HistorySyncClient):File=locked {
        val before=list();before.clients.singleOrNull{it.slot==client.slot && it.binding==client.binding}?.let {
            check(it==client);checked(it);return@locked directory(it)
        }
        require(before.clients.size<4096)
        val directory=directory(client)
        check(!directory.exists() || directory.walkTopDown().none{it.isFile}){"Unregistered sync data needs owner review"}
        historySyncDirectory(directory,syncDirectory)
        for(name in listOf("cursor","schedules"))check(File(directory,name).mkdirs() || File(directory,name).isDirectory)
        syncDirectory(directory);syncDirectory(directory.parentFile);syncDirectory(root)
        val next=before.copy(clients=(before.clients+client).sortedWith(compareBy({it.slot},{it.binding})))
        val text=json.encodeToString(next);val raw=ConfigurationDocuments.utf8(text)
        val encoded=try{ConfigurationDocuments.utf8(json.encodeToString(ClientEnvelope(text,HistorySyncHashes.bytes(raw))))}finally{raw.fill(0)}
        val temporary=File(route.parentFile,"clients-"+UUID.randomUUID()+".partial")
        try {
            FileOutputStream(temporary).use{it.write(encoded);it.fd.sync()}
            Files.move(temporary.toPath(),route.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            syncDirectory(route.parentFile!!);check(list()==next);checked(client);directory
        }finally{encoded.fill(0);temporary.delete()}
    }
    companion object {private val locks=ConcurrentHashMap<String,ReentrantLock>()}
}
