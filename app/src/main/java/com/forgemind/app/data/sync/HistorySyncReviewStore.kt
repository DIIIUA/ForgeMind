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

class HistorySyncReviewUnavailable:IllegalStateException("The retained comparison needs rebuilding; history was kept")
class HistorySyncInvalidSelection:IllegalStateException("Selected records are inconsistent; no history was replaced")

@Serializable data class HistorySyncReviewScope(val slot:String,val workspace:String,val binding:String,val revision:Long) {
    fun validate(){require(HistorySyncMerge.hash(slot) && HistorySyncMerge.hash(binding) && revision>0);uuid(workspace)}
}
@Serializable data class HistorySyncReviewCipherRef(val sha256:String,val bytes:Long) {
    fun validate(){require(HistorySyncMerge.hash(sha256) && bytes in 1..HistorySyncCipher.MAX_CIPHER)}
}
@Serializable data class HistorySyncReview(val version:Int=1,val id:String,val scope:HistorySyncReviewScope,
    val token:String,val conflicts:List<HistorySyncConflict>,val local:HistorySyncReviewCipherRef,
    val remote:HistorySyncReviewCipherRef,val configurationConflicts:List<ConfigurationSyncConflict> = emptyList()) {
    val count get()=conflicts.size+configurationConflicts.size
    fun validate() {
        require(version==1);uuid(id);scope.validate();require(HistorySyncMerge.hash(token))
        require(count>0 && conflicts.map{it.key}.distinct().size==conflicts.size)
        require(configurationConflicts.map{it.key}.distinct().size==configurationConflicts.size)
        configurationConflicts.forEach {
            it.key.validate();listOfNotNull(it.base,it.local,it.remote).forEach{hash->require(HistorySyncMerge.hash(hash))}
            require(it.local!=it.remote && it.local!=it.base && it.remote!=it.base)
        }
        conflicts.forEach {
            it.key.validate();listOfNotNull(it.base,it.local,it.remote).forEach{hash->require(HistorySyncMerge.hash(hash))}
            require(it.local!=it.remote)
            require(it.related.distinct().size==it.related.size && it.key !in it.related);it.related.forEach{key->key.validate()}
            if(it.reason==HistorySyncConflictReason.ROW)require(it.local!=it.base && it.remote!=it.base)
            else require(it.related.isNotEmpty() || it.reason==HistorySyncConflictReason.HIERARCHY)
        }
        local.validate();remote.validate()
    }
    override fun toString()="HistorySyncReview(id=$id, conflicts="+count+", content=redacted)"
}
@Serializable data class HistorySyncDecisionRef(val id:String,val sha256:String) {
    fun validate(){uuid(id);require(HistorySyncMerge.hash(sha256))}
}
@Serializable private data class ReviewSelection(val key:HistorySyncRecordKey,val side:HistorySyncSide)
@Serializable private data class ConfigurationReviewSelection(val key:ConfigurationSyncKey,val side:HistorySyncSide)
@Serializable private data class ReviewDecision(val version:Int=1,val id:String,val review:String,
    val scope:HistorySyncReviewScope,val token:String,val choices:List<ReviewSelection>,
    val configurationChoices:List<ConfigurationReviewSelection> = emptyList())
@Serializable private data class ReviewPointer(val version:Int=1,val id:String,val metadata:HistorySyncReviewCipherRef,val resolved:Boolean=false)
@Serializable private data class ReviewEnvelope(val payload:String,val sha256:String)
private fun uuid(id:String){require(UUID.fromString(id).toString()==id)}

/** Both complete normalized snapshots and decisions are immutable, owner-encrypted noBackup files.
 * The replaceable pointer is UI state only; it cannot authorize apply without the fresh engine token.
 */
class HistorySyncReviewStore(private val root:File,private val scratch:File,val scope:HistorySyncReviewScope,
    private val syncDirectory:(File)->Unit,private val configurationSupported:Boolean=false) {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val lock=locks.computeIfAbsent(root.canonicalPath){ReentrantLock()}
    private val route get()=File(root,"comparison.json")
    init {scope.validate();historySyncDirectory(root,syncDirectory);historySyncDirectory(scratch,syncDirectory)}
    private fun <T> locked(action:()->T):T=lock.withLock {
        val file=File(root,"comparison.lock");check(!Files.isSymbolicLink(file.toPath()))
        FileOutputStream(file,true).channel.use{channel->channel.lock().use{action()}}
    }
    private fun file(id:String,role:String):File {
        uuid(id);require(role in setOf("local","remote","review","choice"))
        return File(root,"$id.$role").also{check(!Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile==root.canonicalFile)}
    }
    private fun context(id:String,role:String)=scope.workspace+"/comparison/"+id+"/"+role
    private fun bytes(file:File,max:Long):ByteArray {
        check(file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length() in 1..max);return file.readBytes()
    }
    private fun pointer():ReviewPointer? {
        check(!Files.isSymbolicLink(route.toPath()))
        if(!route.exists()) {
            check(checkNotNull(root.listFiles()).none{it.extension=="review"}){"Retained comparison pointer is missing"}
            return null
        }
        val envelope=json.decodeFromString<ReviewEnvelope>(bytes(route,65536).toString(Charsets.UTF_8))
        val raw=ConfigurationDocuments.utf8(envelope.payload)
        try{check(HistorySyncHashes.bytes(raw)==envelope.sha256)}finally{raw.fill(0)}
        return json.decodeFromString<ReviewPointer>(envelope.payload).also{require(it.version==1);uuid(it.id);it.metadata.validate()}
    }
    private fun publish(pointer:ReviewPointer) {
        val text=json.encodeToString(pointer);val raw=ConfigurationDocuments.utf8(text)
        val envelope=try{ConfigurationDocuments.utf8(json.encodeToString(ReviewEnvelope(text,HistorySyncHashes.bytes(raw))))}finally{raw.fill(0)}
        val temp=File(root,"comparison-"+UUID.randomUUID()+".partial")
        try {
            check(temp.createNewFile());FileOutputStream(temp).use{it.write(envelope);it.fd.sync()}
            Files.move(temp.toPath(),route.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);syncDirectory(root)
            check(this.pointer()==pointer)
        }finally{envelope.fill(0);temp.delete()}
    }
    private fun encrypted(id:String,role:String,plain:File,key:HistorySyncKey,cancelled:()->Unit):HistorySyncReviewCipherRef {
        val target=file(id,role);check(target.createNewFile())
        FileOutputStream(target).use{out->plain.inputStream().use{HistorySyncCipher.encrypt(it,out,key,context(id,role),cancelled)};out.fd.sync()}
        syncDirectory(root)
        return HistorySyncReviewCipherRef(HistorySyncHashes.file(target,cancelled),target.length()).also{it.validate()}
    }
    private fun decrypted(id:String,role:String,ref:HistorySyncReviewCipherRef,key:HistorySyncKey,cancelled:()->Unit):File {
        ref.validate();val source=file(id,role)
        check(source.isFile && source.length()==ref.bytes && HistorySyncHashes.file(source,cancelled)==ref.sha256)
        val plain=File(scratch,"comparison-"+UUID.randomUUID()+".plain")
        try {
            check(plain.createNewFile())
            FileOutputStream(plain).use{out->source.inputStream().use{HistorySyncCipher.decrypt(it,out,key,context(id,role),cancelled)};out.fd.sync()}
            return plain
        }catch(error:Throwable){plain.delete();throw error}
    }
    private fun metadata(pointer:ReviewPointer,key:HistorySyncKey):HistorySyncReview {
        require(pointer.metadata.bytes<=MAX_META+65536)
        val plain=decrypted(pointer.id,"review",pointer.metadata,key,{})
        return try{json.decodeFromString<HistorySyncReview>(bytes(plain,MAX_META).toString(Charsets.UTF_8)).also {
            it.validate();check(it.id==pointer.id && it.scope.slot==scope.slot && it.scope.workspace==scope.workspace && it.scope.binding==scope.binding)
            check(configurationSupported || it.configurationConflicts.isEmpty()){"Configuration conflict review is not supported by this history-only owner"}
        }}finally{plain.delete()}
    }
    fun pending():Boolean=locked{pointer()?.resolved==false}
    private fun latest(key:HistorySyncKey):HistorySyncReview? {
        val pointer=pointer()?:return null
        if(pointer.resolved)return null
        return metadata(pointer,key)
    }
    fun current(key:HistorySyncKey):HistorySyncReview?=locked{latest(key)}
    fun save(token:String,conflicts:List<HistorySyncConflict>,local:HistorySyncSnapshot,remote:HistorySyncSnapshot,
        key:HistorySyncKey,cancelled:()->Unit={}):HistorySyncReview =
        saveWithConfiguration(token,conflicts,emptyList(),local,remote,key,cancelled)
    fun saveWithConfiguration(token:String,conflicts:List<HistorySyncConflict>,configurationConflicts:List<ConfigurationSyncConflict>,
        local:HistorySyncSnapshot,remote:HistorySyncSnapshot,key:HistorySyncKey,cancelled:()->Unit={}):HistorySyncReview=locked {
        require(local.workspace==scope.workspace && remote.workspace==scope.workspace)
        check(configurationSupported || local.configuration==null && remote.configuration==null && configurationConflicts.isEmpty())
        val id=UUID.randomUUID().toString();val a=File(scratch,"comparison-"+UUID.randomUUID()+".zip")
        val b=File(scratch,"comparison-"+UUID.randomUUID()+".zip")
        try {
            local.write(a,cancelled);remote.write(b,cancelled)
            val left=encrypted(id,"local",a,key,cancelled);val right=encrypted(id,"remote",b,key,cancelled)
            val value=HistorySyncReview(id=id,scope=scope,token=token,conflicts=conflicts.toList(),local=left,remote=right,
                configurationConflicts=configurationConflicts.toList()).also{it.validate()}
            val encoded=ConfigurationDocuments.utf8(json.encodeToString(value));require(encoded.size<=MAX_META)
            val meta=File(scratch,"comparison-"+UUID.randomUUID()+".json")
            val ref=try{FileOutputStream(meta).use{it.write(encoded);it.fd.sync()};encrypted(id,"review",meta,key,cancelled)}
                finally{encoded.fill(0);meta.delete()}
            val next=ReviewPointer(id=id,metadata=ref)
            check(metadata(next,key)==value)
            // Full decrypt/readback verifies both snapshot footers, fields and blobs before UI publication.
            open(value,key,cancelled).use{reader->
                check(reader.localFingerprint==local.fingerprint() && reader.remoteFingerprint==remote.fingerprint())
            }
            cancelled();publish(next);value
        }finally{a.delete();b.delete()}
    }
    fun open(review:HistorySyncReview,key:HistorySyncKey,cancelled:()->Unit={}):HistorySyncReviewReader {
        review.validate();check(review.scope.slot==scope.slot && review.scope.workspace==scope.workspace && review.scope.binding==scope.binding)
        check(configurationSupported || review.configurationConflicts.isEmpty()){"Configuration conflict review is not supported by this history-only owner"}
        var local:HistorySyncSnapshot?=null;var remote:HistorySyncSnapshot?=null
        try {
            val a=decrypted(review.id,"local",review.local,key,cancelled)
            try{local=readSnapshot(a,cancelled)}finally{a.delete()}
            val b=decrypted(review.id,"remote",review.remote,key,cancelled)
            try{remote=readSnapshot(b,cancelled)}finally{b.delete()}
            val left=checkNotNull(local);val right=checkNotNull(remote)
            for(conflict in review.conflicts) {
                check(left.index()[conflict.key]==conflict.local && right.index()[conflict.key]==conflict.remote)
            }
            for(conflict in review.configurationConflicts) {
                check(left.configuration?.index()?.get(conflict.key)==conflict.local && right.configuration?.index()?.get(conflict.key)==conflict.remote)
            }
            cancelled()
            return HistorySyncReviewReader(review,left,right,scratch)
        }catch(error:Throwable){local?.close();remote?.close();throw error}
    }
    private fun readSnapshot(file:File,cancelled:()->Unit)=if(configurationSupported)HistorySyncSnapshot.readWithConfiguration(
        file,scratch,scope.workspace,ConfigurationSyncScope.entries.toSet(),cancelled) else HistorySyncSnapshot.read(file,scratch,scope.workspace,cancelled)
    fun decisions(review:HistorySyncReview,choices:Map<HistorySyncRecordKey,HistorySyncSide>,key:HistorySyncKey):HistorySyncDecisionRef =
        decisionsWithConfiguration(review,choices,emptyMap(),key)
    fun decisionsWithConfiguration(review:HistorySyncReview,choices:Map<HistorySyncRecordKey,HistorySyncSide>,
        configurationChoices:Map<ConfigurationSyncKey,HistorySyncSide>,key:HistorySyncKey):HistorySyncDecisionRef=locked {
        if(latest(key)!=review || review.scope!=scope)throw HistorySyncStalePreview()
        require(choices.keys==review.conflicts.map{it.key}.toSet()){"Every conflict needs an explicit decision"}
        require(configurationChoices.keys==review.configurationConflicts.map{it.key}.toSet()){"Every configuration conflict needs an explicit decision"}
        val id=UUID.randomUUID().toString()
        val value=ReviewDecision(id=id,review=review.id,scope=scope,token=review.token,
            choices=choices.entries.sortedWith(compareBy({it.key.kind},{it.key.id})).map{ReviewSelection(it.key,it.value)},
            configurationChoices=configurationChoices.entries.sortedWith(compareBy({it.key.kind.name},{it.key.id})).map{ConfigurationReviewSelection(it.key,it.value)})
        val encoded=ConfigurationDocuments.utf8(json.encodeToString(value));require(encoded.size<=MAX_META)
        val plain=File(scratch,"comparison-"+UUID.randomUUID()+".choice")
        try {
            FileOutputStream(plain).use{it.write(encoded);it.fd.sync()}
            val ref=encrypted(id,"choice",plain,key,{})
            HistorySyncDecisionRef(id,ref.sha256).also{decision->check(readResolution(decision,key)==HistorySyncResolution(review.token,choices,configurationChoices))}
        }finally{encoded.fill(0);plain.delete()}
    }
    fun resolution(ref:HistorySyncDecisionRef,key:HistorySyncKey):HistorySyncResolution=locked{readResolution(ref,key)}
    private fun readResolution(ref:HistorySyncDecisionRef,key:HistorySyncKey):HistorySyncResolution {
        ref.validate();val source=file(ref.id,"choice");require(source.length()<=MAX_META+65536)
        val plain=decrypted(ref.id,"choice",HistorySyncReviewCipherRef(ref.sha256,source.length()),key,{})
        try {
            val value=json.decodeFromString<ReviewDecision>(bytes(plain,MAX_META).toString(Charsets.UTF_8))
            require(value.version==1 && value.id==ref.id && HistorySyncMerge.hash(value.token));uuid(value.review)
            if(value.scope!=scope)throw HistorySyncStalePreview()
            val current=latest(key)?:throw HistorySyncStalePreview()
            if(current.id!=value.review || current.token!=value.token || current.scope!=scope)throw HistorySyncStalePreview()
            require(value.choices.map{it.key}.distinct().size==value.choices.size)
            require(value.choices.map{it.key}.toSet()==current.conflicts.map{it.key}.toSet())
            require(value.configurationChoices.map{it.key}.distinct().size==value.configurationChoices.size)
            require(value.configurationChoices.map{it.key}.toSet()==current.configurationConflicts.map{it.key}.toSet())
            return HistorySyncResolution(value.token,value.choices.associate{it.key to it.side},value.configurationChoices.associate{it.key to it.side})
        }finally{plain.delete()}
    }
    fun resolved(expected:String?)=locked {
        if(expected==null)return@locked
        val pointer=pointer()?:return@locked
        if(pointer.id==expected && !pointer.resolved)publish(pointer.copy(resolved=true))
    }
    companion object {private const val MAX_META=64L*1024*1024;private val locks=ConcurrentHashMap<String,ReentrantLock>()}
}
