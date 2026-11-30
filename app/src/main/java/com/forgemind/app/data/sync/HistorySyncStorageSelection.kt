package com.forgemind.app.data.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class HistorySyncStoragePaths(val epoch:String?,val metadata:File,val privateRoot:File) {
    val jobs get()=File(privateRoot,"job-keys")
    val jobRoute get()=File(metadata,"job-route.json")
    val clients get()=File(privateRoot,"clients")
    val clientRoute get()=File(metadata,"clients.json")
}
@Serializable data class HistorySyncReconnectReceipt(val version:Int=1,val epoch:String,val profile:HistorySyncJobProfile,
    val binding:String,val nativeFingerprint:String,val snapshotFingerprint:String,val preimage:HistorySyncOwnerToken,
    val jobRouteSha256:String,val clientRouteSha256:String,val remoteHead:HistorySyncRevisionRef?,val remoteEtag:String?) {
    fun validate() {
        require(version==1 && UUID.fromString(epoch).toString()==epoch);profile.validate();preimage.validate()
        require(profile.clientEpoch==epoch && !profile.background)
        require(listOf(binding,nativeFingerprint,snapshotFingerprint,jobRouteSha256,clientRouteSha256).all(HistorySyncMerge::hash))
        require(preimage.namespace==epoch && preimage.slot==profile.slot && preimage.binding==binding &&
            preimage.workspace==profile.remote.workspace && preimage.role==HistorySyncOwnerRole.BEFORE)
        require((remoteHead==null)==(remoteEtag==null));remoteHead?.validate();remoteEtag?.let{require(it.length in 2..8192)}
    }
}
data class HistorySyncReconnectDraft(val paths:HistorySyncStoragePaths,val expectedRouting:String)
@Serializable private data class SyncSelection(val version:Int=1,val epoch:String,val receiptSha256:String) {
    fun validate(){require(version==1 && UUID.fromString(epoch).toString()==epoch && HistorySyncMerge.hash(receiptSha256))}
}
@Serializable private data class SyncActivation(val version:Int=1,val expectedRouting:String,val selection:SyncSelection) {
    fun validate(){require(version==1 && HistorySyncMerge.hash(expectedRouting));selection.validate()}
}
@Serializable private data class SyncRoutingEnvelope(val payload:String,val sha256:String)
class HistorySyncSelectionPending:IllegalStateException("Synchronization reconnection needs completion; retained files were kept")

/** Selects a fully prepared namespace with one CAS pointer. Old namespaces, routes, keys, cursors,
 * pending intents and comparisons are NEVER moved, rewritten or deleted by a reconnect.
 * A durable activation intent permits exact crash completion, never fallback to an empty client.
 */
class HistorySyncStorageSelection(private val metadata:File,private val privateRoot:File,private val syncDirectory:(File)->Unit) {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val pointer get()=File(metadata,"connection-selection.json")
    private val intent get()=File(metadata,"connection-activation.json")
    private val lock=locks.computeIfAbsent(metadata.canonicalPath){ReentrantLock()}
    private fun <T> locked(block:()->T):T=lock.withLock {
        historySyncDirectory(metadata,syncDirectory)
        val file=File(metadata,"connection-selection.lock");check(!Files.isSymbolicLink(file.toPath()))
        FileOutputStream(file,true).channel.use{channel->channel.lock().use{block()}}
    }
    fun paths(epoch:String?):HistorySyncStoragePaths {
        if(epoch==null)return HistorySyncStoragePaths(null,metadata,privateRoot)
        require(UUID.fromString(epoch).toString()==epoch)
        val metaParent=File(metadata,"reconnects");val dataParent=File(privateRoot,"reconnects")
        for(file in listOf(metadata,privateRoot,metaParent,dataParent))check(!Files.isSymbolicLink(file.toPath()))
        return HistorySyncStoragePaths(epoch,File(metaParent,epoch),File(dataParent,epoch)).also {
            check(!Files.isSymbolicLink(it.metadata.toPath()) && !Files.isSymbolicLink(it.privateRoot.toPath()))}
    }
    private fun bytes(file:File):ByteArray {
        check(!Files.isSymbolicLink(file.toPath()) && file.isFile && file.length() in 1..2L*1024*1024)
        return file.readBytes()
    }
    private fun raw(file:File):ByteArray {
        check(!Files.isSymbolicLink(file.toPath()) && file.isFile && file.length() in 0..2L*1024*1024);return file.readBytes()
    }
    private fun stamp(file:File):String?=if(file.exists())HistorySyncHashes.bytes(raw(file))else null
    private fun optional(file:File):ByteArray?=if(file.exists())raw(file)else null
    private fun routingFrom(selected:ByteArray?,pending:ByteArray?):String {
        val seen=mutableListOf(selected?.let(HistorySyncHashes::bytes).orEmpty(),pending?.let(HistorySyncHashes::bytes).orEmpty())
        val active=runCatching{selected?.let{raw->
            val envelope=json.decodeFromString<SyncRoutingEnvelope>(raw.toString(Charsets.UTF_8))
            check(HistorySyncHashes.bytes(envelope.payload.toByteArray(Charsets.UTF_8))==envelope.sha256)
            json.decodeFromString<SyncSelection>(envelope.payload).also{it.validate()}.epoch}}
            .getOrNull()
        for(epoch in if(active==null)listOf<String?>(null)else listOf(null,active)) {
            val paths=paths(epoch);seen+=stamp(paths.jobRoute).orEmpty();seen+=stamp(paths.clientRoute).orEmpty()
        }
        return HistorySyncHashes.bytes(seen.joinToString("\n").toByteArray(Charsets.UTF_8))
    }
    private fun routing()=routingFrom(optional(pointer),optional(intent))
    private fun encode(payload:String)=json.encodeToString(SyncRoutingEnvelope(payload,HistorySyncHashes.bytes(payload.toByteArray(Charsets.UTF_8)))).toByteArray(Charsets.UTF_8)
    private fun payload(file:File):String {
        val envelope=json.decodeFromString<SyncRoutingEnvelope>(bytes(file).toString(Charsets.UTF_8))
        check(HistorySyncHashes.bytes(envelope.payload.toByteArray(Charsets.UTF_8))==envelope.sha256);return envelope.payload
    }
    private fun selection():SyncSelection?=if(!pointer.exists())null else json.decodeFromString<SyncSelection>(payload(pointer)).also{it.validate()}
    private fun activation():SyncActivation?=if(!intent.exists())null else json.decodeFromString<SyncActivation>(payload(intent)).also{it.validate()}
    private fun atomic(file:File,data:ByteArray) {
        val temp=File(file.parentFile,"selection-"+UUID.randomUUID()+".partial")
        try{check(temp.createNewFile());FileOutputStream(temp).use{it.write(data);it.fd.sync()}
            Files.move(temp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);syncDirectory(file.parentFile!!)
            check(bytes(file).contentEquals(data))}finally{temp.delete()}
    }
    private fun immutable(file:File,data:ByteArray) {
        check(!file.exists() && file.createNewFile());FileOutputStream(file).use{it.write(data);it.fd.sync()};syncDirectory(file.parentFile!!)
    }
    fun begin():HistorySyncReconnectDraft=locked {
        val epoch=UUID.randomUUID().toString();val paths=paths(epoch);val expected=routing()
        historySyncDirectory(paths.metadata,syncDirectory);historySyncDirectory(paths.privateRoot,syncDirectory)
        HistorySyncReconnectDraft(paths,expected)
    }
    private fun receiptFile(paths:HistorySyncStoragePaths)=File(paths.metadata,"reconnect-receipt.json")
    private fun privateReceipt(paths:HistorySyncStoragePaths)=File(paths.privateRoot,"reconnect-receipt.json")
    private fun receipt(selected:SyncSelection,prepared:Boolean=false,verifyCipher:Boolean=prepared):HistorySyncReconnectReceipt {
        selected.validate();val paths=paths(selected.epoch)
        check(paths.metadata.isDirectory && paths.privateRoot.isDirectory && paths.jobs.isDirectory && paths.clients.isDirectory)
        val raw=bytes(receiptFile(paths));check(HistorySyncHashes.bytes(raw)==selected.receiptSha256 && bytes(privateReceipt(paths)).contentEquals(raw))
        val receipt=json.decodeFromString<HistorySyncReconnectReceipt>(raw.toString(Charsets.UTF_8)).also{it.validate();check(it.epoch==selected.epoch)}
        val token=receipt.preimage;val preimage=File(paths.clients,"${token.slot}/${token.binding}/cursor/${token.id}.before")
        check(!Files.isSymbolicLink(preimage.toPath()) && preimage.isFile && preimage.length()==token.bytes)
        if(verifyCipher)check(HistorySyncHashes.file(preimage)==token.sha256)
        check(paths.jobRoute.isFile && paths.clientRoute.isFile)
        if(prepared) {
            check(HistorySyncHashes.file(paths.jobRoute)==receipt.jobRouteSha256 && HistorySyncHashes.file(paths.clientRoute)==receipt.clientRouteSha256)
            val wrapped=File(paths.jobs,receipt.profile.generation+".job")
            check(!Files.isSymbolicLink(wrapped.toPath()) && wrapped.isFile && HistorySyncHashes.file(wrapped)==receipt.profile.ciphertextSha256)
        }
        return receipt
    }
    fun seal(draft:HistorySyncReconnectDraft,record:HistorySyncReconnectReceipt) {
        record.validate();check(record.epoch==draft.paths.epoch && paths(record.epoch)==draft.paths)
        val raw=json.encodeToString(record).toByteArray(Charsets.UTF_8)
        immutable(receiptFile(draft.paths),raw);immutable(privateReceipt(draft.paths),raw)
        receipt(SyncSelection(epoch=record.epoch,receiptSha256=HistorySyncHashes.bytes(raw)),prepared=true)
    }
    /** Owner confirmation follows fresh native baseline/remote-head checks in the manager. */
    fun activate(draft:HistorySyncReconnectDraft)=locked {
        check(paths(checkNotNull(draft.paths.epoch))==draft.paths){"Recovery candidate belongs to another storage root"}
        check(routing()==draft.expectedRouting){"Synchronization routing changed after review"}
        val target=SyncSelection(epoch=checkNotNull(draft.paths.epoch),receiptSha256=HistorySyncHashes.bytes(bytes(receiptFile(draft.paths))))
        receipt(target,prepared=true)
        // Keep the exact old pointers inside the new private epoch; never edit old client/key roots.
        for((file,name) in listOf(pointer to "previous-selection.json",intent to "previous-activation.json"))
            if(file.exists())immutable(File(draft.paths.metadata,name),raw(file))
        immutable(File(draft.paths.metadata,"activation-requested"),encode(json.encodeToString(target)))
        val pending=SyncActivation(expectedRouting=draft.expectedRouting,selection=target)
        atomic(intent,encode(json.encodeToString(pending)))
        atomic(pointer,encode(json.encodeToString(target)));check(selection()==target)
    }
    private fun marked():Boolean {
        val parent=File(metadata,"reconnects");if(!parent.exists())return false
        check(parent.isDirectory && !Files.isSymbolicLink(parent.toPath()))
        return checkNotNull(parent.listFiles()).any{dir->dir.isDirectory && !Files.isSymbolicLink(dir.toPath()) && File(dir,"activation-requested").exists()}
    }
    fun current():HistorySyncStoragePaths=locked {
        val selected=selection();val pending=activation()
        if(pending!=null && selected!=pending.selection)throw HistorySyncSelectionPending()
        if(selected==null){check(!marked()){ "Synchronization selection is missing; retained state requires owner review" };return@locked paths(null)}
        receipt(selected);paths(selected.epoch)
    }
    /** Startup only, before normal work is admitted. Replays one durable activation, not old jobs. */
    fun resume()=locked {
        val pending=activation()?:return@locked
        val selected=runCatching{selection()}.getOrNull()
        if(selected==pending.selection){receipt(selected,verifyCipher=true);return@locked}
        receipt(pending.selection,prepared=true)
        // The intent itself changes routing(); bind the previous pointer separately using the saved original.
        val paths=paths(pending.selection.epoch);val previous=File(paths.metadata,"previous-selection.json")
        val expected=if(previous.exists())HistorySyncHashes.bytes(raw(previous))else null
        check(stamp(pointer)==expected){"Synchronization selection changed during crash recovery"}
        check(routingFrom(optional(pointer),optional(File(paths.metadata,"previous-activation.json")))==pending.expectedRouting)
        atomic(pointer,encode(json.encodeToString(pending.selection)))
    }
    fun ownerRoots():Map<String,File> {
        val parent=File(privateRoot,"reconnects");if(!parent.exists())return emptyMap()
        check(parent.isDirectory && !Files.isSymbolicLink(parent.toPath()))
        return checkNotNull(parent.listFiles()).filter{it.isDirectory && !Files.isSymbolicLink(it.toPath()) &&
            runCatching{UUID.fromString(it.name).toString()==it.name}.getOrDefault(false)}.associate{it.name to File(it,"clients")}
    }
    /** Current and retired namespaces. Unlike display hints, malformed retained roots are errors. */
    fun retainedPaths():List<HistorySyncStoragePaths> {
        check(!Files.isSymbolicLink(metadata.toPath()) && !Files.isSymbolicLink(privateRoot.toPath()))
        val ids=linkedSetOf<String>()
        for(parent in listOf(File(metadata,"reconnects"),File(privateRoot,"reconnects"))) {
            check(!Files.isSymbolicLink(parent.toPath()))
            if(!parent.exists())continue
            check(parent.isDirectory);val children=checkNotNull(parent.listFiles());require(children.size<=4096)
            for(child in children) {
                check(!Files.isSymbolicLink(child.toPath()))
                if(!child.isDirectory)continue
                require(UUID.fromString(child.name).toString()==child.name);ids+=child.name
            }
        }
        return listOf(paths(null))+ids.sorted().map(::paths)
    }
    /** Display hints only. No key is opened and a malformed route is not made authoritative. */
    fun retainedProfiles():List<HistorySyncJobProfile> {
        val metaParent=File(metadata,"reconnects")
        val roots=listOf(metadata)+if(metaParent.isDirectory && !Files.isSymbolicLink(metaParent.toPath()))
            checkNotNull(metaParent.listFiles()).filter{it.isDirectory && !Files.isSymbolicLink(it.toPath())}else emptyList()
        return roots.flatMap{dir->runCatching{
            val route=File(dir,"job-route.json");val fields=Json.parseToJsonElement(payload(route)).jsonObject
            require(fields["version"]?.jsonPrimitive?.int==1)
            fields.getValue("profiles").jsonArray.map{json.decodeFromJsonElement<HistorySyncJobProfile>(it).also{profile->profile.validate()}}
        }.getOrDefault(emptyList())}.distinctBy{it.remote}.take(4096)
    }
    companion object {private val locks=ConcurrentHashMap<String,ReentrantLock>()}
}
