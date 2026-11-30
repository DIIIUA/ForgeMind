package com.forgemind.app.data.sync

import com.forgemind.app.data.archive.ArchiveKind
import com.forgemind.app.data.archive.ArchiveRecordSink
import com.forgemind.app.data.config.ConfigurationDocuments
import com.forgemind.app.data.config.ConfigurationWriteGate
import com.forgemind.app.scheduling.SchedulePolicy
import com.forgemind.app.scheduling.ScheduledPrompt
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

class HistorySyncScheduleWriteBlocked:IllegalStateException("History synchronization is updating schedules")
data class HistorySyncScheduleCapture(val tasks:List<ScheduledPrompt>,val fingerprint:String)
data class HistorySyncDatabaseChange(val before:String,val after:String,val expectedLocal:String) {
    fun validate(){require(listOf(before,after,expectedLocal).all(HistorySyncMerge::hash))}
}
/** Must durably coordinate native preferences with the supplied database transaction. */
interface HistorySyncExternalCommit {
    fun capture():HistorySyncScheduleCapture
    suspend fun apply(expected:HistorySyncScheduleCapture,desired:List<ScheduledPrompt>,
        change:HistorySyncDatabaseChange,database:suspend ()->Unit)
}
interface HistorySyncScheduleStore {
    val gate:ConfigurationWriteGate
    fun capture():HistorySyncScheduleCapture
    /** Rewrites/commits even after an uncertain previous write; must preserve all unrelated feature state. */
    fun replace(before:List<ScheduledPrompt>,after:List<ScheduledPrompt>)
}
object HistorySyncSchedulePolicy {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    fun wire(task:ScheduledPrompt)=task.copy(enabled=false,nextRunAt=0,lastStatus="",lastError="",lastRunAt=0)
    fun validate(tasks:List<ScheduledPrompt>) {
        require(tasks.size<=100 && tasks.map{it.id}.distinct().size==tasks.size)
        tasks.forEach(SchedulePolicy::validate)
    }
    fun fingerprint(tasks:List<ScheduledPrompt>):String {
        validate(tasks);val bytes=ConfigurationDocuments.utf8(json.encodeToString(tasks.sortedBy{it.id}))
        return try{HistorySyncHashes.bytes(bytes)}finally{bytes.fill(0)}
    }
    fun capture(tasks:List<ScheduledPrompt>)=HistorySyncScheduleCapture(tasks.sortedBy{it.id},fingerprint(tasks))
    fun validateTransition(before:List<ScheduledPrompt>,after:List<ScheduledPrompt>) {
        validate(before);validate(after);require(before==before.sortedBy{it.id} && after==after.sortedBy{it.id})
        val previous=before.associateBy{it.id}
        for(task in after) {
            val old=previous[task.id]
            if(old!=null && wire(old)==wire(task))require(old==task){"Unchanged local activation was altered"}
            else require(!task.enabled && task.nextRunAt==0L && task.lastRunAt==0L && task.lastError.isEmpty()) {
                "Remote task acquired executable device state"
            }
        }
    }
    fun after(before:List<ScheduledPrompt>,desired:List<ScheduledPrompt>):List<ScheduledPrompt> {
        validate(before);validate(desired);require(desired.all{it==wire(it)}){"Synchronization contains executable schedule state"}
        val old=before.associateBy{it.id}
        return desired.sortedBy{it.id}.map{task->
            old[task.id]?.takeIf{wire(it)==task}?:task.copy(enabled=false,nextRunAt=0,
                lastStatus="Получено при синхронизации: отключено",lastError="",lastRunAt=0)
        }
    }
}

/** Local database-field identity only. No attachment bytes, preferences or remote paths are opened here. */
@OptIn(ExperimentalSerializationApi::class)
internal class HistorySyncNativeIdentity:ArchiveRecordSink() {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val rows=linkedMapOf<HistorySyncRecordKey,String>()
    override fun <T:Any> accept(kind:ArchiveKind<T>,value:T) {
        if(kind==ArchiveKind.Schedules)return
        val key=HistorySyncRecordKey(kind.name,kind.id(value)).also{it.validate()}
        check(key !in rows);val digest=MessageDigest.getInstance("SHA-256")
        val sink=object:OutputStream(){override fun write(value:Int)=Unit;override fun write(bytes:ByteArray,off:Int,len:Int)=Unit}
        json.encodeToStream(kind.serializer,value,DigestOutputStream(sink,digest))
        rows[key]=digest.digest().joinToString(""){"%02x".format(it)}
    }
    fun finish():String {
        val digest=MessageDigest.getInstance("SHA-256")
        for((key,hash) in rows.entries.sortedWith(compareBy({it.key.kind},{it.key.id}))) {
            digest.update(ConfigurationDocuments.utf8(json.encodeToString(key)));digest.update(0.toByte())
            digest.update(hash.toByteArray(Charsets.US_ASCII));digest.update(0.toByte())
        }
        return digest.digest().joinToString(""){"%02x".format(it)}
    }
}
