package com.forgemind.app.data.sync

import com.forgemind.app.data.config.ConfigurationDocuments
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

@Serializable enum class HistorySyncSchedulePhase {
    PREPARED,DATABASE_APPLIED,PREFERENCES_APPLIED,COMPLETE,ABORTED;
    val pending get()=this !in setOf(COMPLETE,ABORTED)
}
@Serializable data class HistorySyncScheduleIntent(val version:Int=1,val id:String,val workspace:String,val binding:String,
    val beforeDatabase:String,val afterDatabase:String,val expectedLocal:String,
    val before:List<ScheduledPrompt>,val after:List<ScheduledPrompt>,val phase:HistorySyncSchedulePhase=HistorySyncSchedulePhase.PREPARED) {
    fun validate() {
        require(version==1 && UUID.fromString(id).toString()==id && UUID.fromString(workspace).toString()==workspace)
        require(listOf(binding,beforeDatabase,afterDatabase,expectedLocal).all(HistorySyncMerge::hash))
        HistorySyncSchedulePolicy.validate(before);HistorySyncSchedulePolicy.validate(after)
        HistorySyncSchedulePolicy.validateTransition(before,after)
    }
    override fun toString()="HistorySyncScheduleIntent(id=$id, phase=$phase, values=redacted)"
}
data class HistorySyncScheduleStatus(val id:String,val phase:HistorySyncSchedulePhase,val binding:String) {
    val pending get()=phase.pending
}
@Serializable private data class SchedulePointer(val version:Int=1,val workspace:String,val binding:String,
    val id:String,val file:String,val sha256:String,val phase:HistorySyncSchedulePhase)
@Serializable private data class SchedulePointerEnvelope(val payload:String,val sha256:String)

/** Encrypted before/after plus immutable phase records. Metadata pointer contains no prompts or keys. */
class HistorySyncScheduleJournal(private val root:File,val workspace:String,val binding:String,
    private val key:HistorySyncKey?,private val syncDirectory:(File)->Unit) {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val pointer get()=File(root,"schedule-journal.json")
    init {
        require(UUID.fromString(workspace).toString()==workspace && HistorySyncMerge.hash(binding))
        check(root.isDirectory || root.mkdirs());check(!Files.isSymbolicLink(root.toPath()))
    }
    private fun bytes(file:File,limit:Long):ByteArray {
        check(!Files.isSymbolicLink(file.toPath()));require(file.isFile && file.length() in 1..limit);return file.readBytes()
    }
    private fun rawFingerprint():String?=if(pointer.exists())HistorySyncHashes.bytes(bytes(pointer,65536))else null
    private fun metadata():SchedulePointer? {
        check(!Files.isSymbolicLink(pointer.toPath()))
        if(!pointer.exists()) {
            val retained=checkNotNull(root.listFiles()).any{it.extension=="intent" || it.name.startsWith("pointer-")}
            check(!retained){"Retained schedule synchronization has lost its pointer; owner recovery is required"}
            return null
        }
        val envelope=json.decodeFromString<SchedulePointerEnvelope>(bytes(pointer,65536).toString(Charsets.UTF_8))
        val encoded=ConfigurationDocuments.utf8(envelope.payload)
        try{check(HistorySyncHashes.bytes(encoded)==envelope.sha256)}finally{encoded.fill(0)}
        return json.decodeFromString<SchedulePointer>(envelope.payload).also {
            require(it.version==1 && it.workspace==workspace && HistorySyncMerge.hash(it.binding) && HistorySyncMerge.hash(it.sha256))
            require(UUID.fromString(it.id).toString()==it.id && UUID.fromString(it.file).toString()==it.file)
        }
    }
    private fun file(id:String)=File(root,"$id.intent").also {
        require(UUID.fromString(id).toString()==id);check(!Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile==root.canonicalFile)
    }
    fun status():HistorySyncScheduleStatus?=metadata()?.let{HistorySyncScheduleStatus(it.id,it.phase,it.binding)}
    private fun read(meta:SchedulePointer):HistorySyncScheduleIntent {
        val ownerKey=checkNotNull(key){"A key is required to open a schedule synchronization intent"}
        val ciphertext=bytes(file(meta.file),MAX_BYTES.toLong()+65536)
        check(HistorySyncHashes.bytes(ciphertext)==meta.sha256)
        val plain=ByteArrayOutputStream()
        HistorySyncCipher.decrypt(ciphertext.inputStream(),plain,ownerKey,"$workspace/schedule-journal/"+meta.file)
        val payload=plain.toByteArray()
        return try {
            require(payload.size<=MAX_BYTES)
            json.decodeFromString<HistorySyncScheduleIntent>(payload.toString(Charsets.UTF_8)).also {
                it.validate();check(it.workspace==meta.workspace && it.binding==meta.binding && it.id==meta.id && it.phase==meta.phase)
            }
        }finally{payload.fill(0)}
    }
    fun current():HistorySyncScheduleIntent?=metadata()?.let{read(it)}
    private fun save(record:HistorySyncScheduleIntent,expectedPointer:String?) {
        val ownerKey=checkNotNull(key){"A key is required to write a schedule synchronization intent"}
        record.validate();require(record.workspace==workspace && record.binding==binding)
        val id=UUID.randomUUID().toString();val destination=file(id)
        val payload=ConfigurationDocuments.utf8(json.encodeToString(record));require(payload.size<=MAX_BYTES)
        try {
            check(destination.createNewFile())
            FileOutputStream(destination).use{out->HistorySyncCipher.encrypt(payload.inputStream(),out,ownerKey,"$workspace/schedule-journal/$id");out.fd.sync()}
        }finally{payload.fill(0)}
        syncDirectory(root)
        val meta=SchedulePointer(workspace=workspace,binding=binding,id=record.id,file=id,
            sha256=HistorySyncHashes.file(destination),phase=record.phase)
        check(read(meta)==record)
        val text=json.encodeToString(meta);val raw=ConfigurationDocuments.utf8(text)
        val envelope=try{json.encodeToString(SchedulePointerEnvelope(text,HistorySyncHashes.bytes(raw)))}finally{raw.fill(0)}
        val temporary=File(root,"pointer-"+UUID.randomUUID()+".partial")
        try {
            FileOutputStream(temporary).use{out->out.write(ConfigurationDocuments.utf8(envelope));out.fd.sync()}
            check(rawFingerprint()==expectedPointer){"Schedule synchronization journal changed"}
            Files.move(temporary.toPath(),pointer.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            syncDirectory(root)
        }finally{temporary.delete()}
    }
    fun prepare(record:HistorySyncScheduleIntent) {
        record.validate();require(record.phase==HistorySyncSchedulePhase.PREPARED)
        val stamp=rawFingerprint();check(status()?.pending!=true){"Another schedule synchronization is pending"}
        save(record,stamp)
    }
    fun advance(expected:HistorySyncScheduleIntent,phase:HistorySyncSchedulePhase):HistorySyncScheduleIntent {
        val stamp=rawFingerprint();check(current()==expected)
        val next=when(expected.phase) {
            HistorySyncSchedulePhase.PREPARED->phase in setOf(HistorySyncSchedulePhase.DATABASE_APPLIED,HistorySyncSchedulePhase.ABORTED)
            HistorySyncSchedulePhase.DATABASE_APPLIED->phase==HistorySyncSchedulePhase.PREFERENCES_APPLIED
            HistorySyncSchedulePhase.PREFERENCES_APPLIED->phase==HistorySyncSchedulePhase.COMPLETE
            else->false
        }
        require(next);return expected.copy(phase=phase).also{save(it,stamp)}
    }
    fun barrier(){syncDirectory(root)}
    companion object {private const val MAX_BYTES=32*1024*1024}
}
