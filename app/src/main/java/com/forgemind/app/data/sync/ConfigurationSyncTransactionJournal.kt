package com.forgemind.app.data.sync

import com.forgemind.app.data.config.ConfigurationDocuments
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

@Serializable internal data class ConfigurationSyncHeadRef(val name:String,val sha256:String,val sequence:Long)
@Serializable private data class ConfigurationSyncHead(val version:Int=1,val workspace:String,val binding:String,val operation:String,
    val cipher:String,val sha256:String,val bytes:Long,val sequence:Long,val previous:ConfigurationSyncHeadRef?,val phase:ConfigurationSyncPhase)
@Serializable private data class ConfigurationSyncChecked(val payload:String,val sha256:String)
@Serializable internal data class ConfigurationSyncEnvelope(val sequence:Long,val previous:ConfigurationSyncHeadRef?,val intent:ConfigurationSyncIntent) {
    fun validate() {
        require(sequence>=0)
        if(sequence==0L)require(previous==null) else {
            val parent=checkNotNull(previous)
            require(parent.sequence==sequence-1 && HistorySyncMerge.hash(parent.sha256))
            require(UUID.fromString(parent.name).toString()==parent.name)
        }
        intent.validate()
    }
}

/** Ciphertexts live in noBackup, metadata/witnesses in regular files. Every published head is retained.
 * A durable immutable head is the commit point; the selector is a cache which may lag after an interrupted
 * publish. A rolled-back selector cannot hide newer retained heads. Lost/forked metadata never means empty.
 */
class ConfigurationSyncTransactionJournal(private val root:File,private val metadata:File,val workspace:String,val binding:String,
    private val key:HistorySyncKey,private val syncDirectory:(File)->Unit) {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val lock=locks.computeIfAbsent(root.canonicalPath+"\n"+metadata.canonicalPath){ReentrantLock()}
    private val pointer get()=File(metadata,"transaction.json")
    init {require(UUID.fromString(workspace).toString()==workspace && HistorySyncMerge.hash(binding))
        require(root.canonicalFile!=metadata.canonicalFile)
        historySyncDirectory(root,syncDirectory);historySyncDirectory(metadata,syncDirectory)}
    private fun <T> locked(action:()->T):T=lock.withLock {
        check(!Files.isSymbolicLink(root.toPath()) && !Files.isSymbolicLink(metadata.toPath()))
        val file=File(root,"transaction.lock");check(!Files.isSymbolicLink(file.toPath()))
        FileOutputStream(file,true).channel.use{channel->channel.lock().use{action()}}
    }
    private fun bytes(file:File,limit:Long):ByteArray {
        check(!Files.isSymbolicLink(file.toPath()) && file.isFile && file.length() in 1..limit)
        return file.readBytes()
    }
    private fun file(parent:File,id:String,suffix:String):File {
        require(UUID.fromString(id).toString()==id)
        return File(parent,id+suffix).also{check(!Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile==parent.canonicalFile)}
    }
    private fun checked(value:String):ByteArray {
        val raw=ConfigurationDocuments.utf8(value)
        return try{ConfigurationDocuments.utf8(json.encodeToString(ConfigurationSyncChecked(value,HistorySyncHashes.bytes(raw))))}finally{raw.fill(0)}
    }
    private fun unchecked(raw:ByteArray):String {
        val envelope=json.decodeFromString<ConfigurationSyncChecked>(raw.toString(Charsets.UTF_8));val payload=ConfigurationDocuments.utf8(envelope.payload)
        try{check(HistorySyncHashes.bytes(payload)==envelope.sha256)}finally{payload.fill(0)};return envelope.payload
    }
    private fun atomic(destination:File,payload:ByteArray,replace:Boolean) {
        check(!Files.isSymbolicLink(destination.toPath()) && (replace || !destination.exists()))
        val temporary=File(destination.parentFile,"."+UUID.randomUUID()+".partial")
        try {
            FileOutputStream(temporary).use{it.write(payload);it.fd.sync()}
            if(replace)Files.move(temporary.toPath(),destination.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            else Files.move(temporary.toPath(),destination.toPath(),StandardCopyOption.ATOMIC_MOVE)
            syncDirectory(destination.parentFile!!)
        }finally{temporary.delete()}
    }
    private fun head(ref:ConfigurationSyncHeadRef):ConfigurationSyncHead {
        require(HistorySyncMerge.hash(ref.sha256) && ref.sequence>=0)
        val raw=bytes(file(metadata,ref.name,".head"),MAX_META)
        check(HistorySyncHashes.bytes(raw)==ref.sha256)
        return json.decodeFromString<ConfigurationSyncHead>(unchecked(raw)).also{h->
            require(h.version==1 && h.workspace==workspace && HistorySyncMerge.hash(h.binding) && HistorySyncMerge.hash(h.sha256))
            require(UUID.fromString(h.operation).toString()==h.operation && UUID.fromString(h.cipher).toString()==h.cipher)
            require(h.sequence==ref.sequence && h.bytes in 1..MAX_CIPHER)
            if(h.sequence==0L)require(h.previous==null) else require(h.previous?.sequence==h.sequence-1)
        }
    }
    private fun latest():Pair<ConfigurationSyncHeadRef,ConfigurationSyncHead>? {
        val files=checkNotNull(metadata.listFiles()).filter{it.extension=="head"};require(files.size<=100000)
        if(files.isEmpty()) {
            check(!pointer.exists() && checkNotNull(root.listFiles()).none{it.extension=="cfgintent"}){"Retained configuration lost its metadata"}
            return null
        }
        val all=files.associate{f->val raw=bytes(f,MAX_META)
            val decoded=json.decodeFromString<ConfigurationSyncHead>(unchecked(raw))
            val ref=ConfigurationSyncHeadRef(f.nameWithoutExtension,HistorySyncHashes.bytes(raw),decoded.sequence)
            ref.name to (ref to head(ref))}
        require(all.size==files.size && all.values.count{it.second.previous==null}==1)
        val used=mutableSetOf<String>()
        for((ref,h) in all.values)h.previous?.let{previous->
            check(all[previous.name]?.first==previous && used.add(previous.name)){"Configuration journal fork or missing ancestor"}
            check(previous.sequence<ref.sequence)
        }
        val tip=all.values.single{it.first.name !in used}
        if(pointer.exists()) {
            val selected=json.decodeFromString<ConfigurationSyncHeadRef>(unchecked(bytes(pointer,MAX_META)))
            check(all[selected.name]?.first==selected){"Configuration selector is not a retained ancestor"}
        }
        return tip
    }
    private fun read(ref:ConfigurationSyncHeadRef,head:ConfigurationSyncHead):ConfigurationSyncIntent {
        val encrypted=bytes(file(root,head.cipher,".cfgintent"),MAX_CIPHER)
        check(encrypted.size.toLong()==head.bytes && HistorySyncHashes.bytes(encrypted)==head.sha256)
        val output=ByteArrayOutputStream()
        HistorySyncCipher.decrypt(encrypted.inputStream(),output,key,"$workspace/configuration-journal/${head.cipher}")
        val plain=output.toByteArray()
        return try {
            require(plain.size<=MAX_PLAIN)
            json.decodeFromString<ConfigurationSyncEnvelope>(plain.toString(Charsets.UTF_8)).also{
                check(it.sequence==ref.sequence && it.previous==head.previous)
                it.validate();check(it.intent.id==head.operation && it.intent.workspace==workspace && it.intent.binding==head.binding && it.intent.phase==head.phase)
            }.intent
        }finally{plain.fill(0)}
    }
    fun current():ConfigurationSyncIntent?=locked{latest()?.let{read(it.first,it.second)}}
    private fun metadataStamp():Map<String,String> = checkNotNull(metadata.listFiles()).filter{it.extension=="head" || it==pointer}
        .associate{it.name to HistorySyncHashes.bytes(bytes(it,MAX_META))}
    private fun save(record:ConfigurationSyncIntent,previous:ConfigurationSyncHeadRef?) {
        record.validate();require(record.workspace==workspace && record.binding==binding)
        check(latest()?.first==previous){"Configuration journal changed before publication"}
        val witness=metadataStamp()
        val sequence=previous?.sequence?.let{Math.addExact(it,1)}?:0L
        val plain=ConfigurationDocuments.utf8(json.encodeToString(ConfigurationSyncEnvelope(sequence,previous,record)))
        require(plain.size<=MAX_PLAIN)
        val cipherId=UUID.randomUUID().toString();val destination=file(root,cipherId,".cfgintent")
        try{check(destination.createNewFile());FileOutputStream(destination).use{out->
            HistorySyncCipher.encrypt(plain.inputStream(),out,key,"$workspace/configuration-journal/$cipherId");out.fd.sync()}}
        finally{plain.fill(0)}
        syncDirectory(root)
        val next=ConfigurationSyncHead(workspace=workspace,binding=binding,operation=record.id,cipher=cipherId,
            sha256=HistorySyncHashes.file(destination),bytes=destination.length(),sequence=sequence,previous=previous,phase=record.phase)
        val name=UUID.randomUUID().toString();val encoded=checked(json.encodeToString(next))
        val ref=ConfigurationSyncHeadRef(name,HistorySyncHashes.bytes(encoded),sequence)
        check(read(ref,next)==record)
        check(metadataStamp()==witness){"Configuration journal changed before publication"}
        atomic(file(metadata,name,".head"),encoded,false)
        check(latest()?.first==ref)
        atomic(pointer,checked(json.encodeToString(ref)),true)
        check(latest()?.let{read(it.first,it.second)}==record)
    }
    fun prepare(record:ConfigurationSyncIntent)=locked {
        require(record.phase==ConfigurationSyncPhase.PREPARED)
        val latest=latest();check(latest?.let{read(it.first,it.second)}?.phase?.pending!=true)
        save(record,latest?.first)
    }
    fun advance(expected:ConfigurationSyncIntent,phase:ConfigurationSyncPhase):ConfigurationSyncIntent=locked {
        val at=checkNotNull(latest());check(read(at.first,at.second)==expected)
        require(expected.phase.pending)
        val allowed=if(expected.phase==ConfigurationSyncPhase.PREPARED)setOf(ConfigurationSyncPhase.DATABASE_APPLIED,ConfigurationSyncPhase.ABORTED)
            else setOf(ConfigurationSyncPhase.entries[expected.phase.ordinal+1])
        require(phase in allowed)
        expected.copy(phase=phase).also{save(it,at.first)}
    }
    fun barrier(){syncDirectory(root);syncDirectory(metadata)}
    companion object {
        private const val MAX_META=65536L
        private const val MAX_PLAIN=128*1024*1024
        private const val MAX_CIPHER=MAX_PLAIN+(MAX_PLAIN/HistorySyncCipher.CHUNK+1)*20+28L
        private val locks=ConcurrentHashMap<String,ReentrantLock>()
    }
}
