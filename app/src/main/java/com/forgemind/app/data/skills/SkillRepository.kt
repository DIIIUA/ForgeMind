package com.forgemind.app.data.skills

import android.util.AtomicFile
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString

interface SkillBackend { fun read(): String?;fun write(value: String) }
class FileSkillBackend(file: File,private val gate:com.forgemind.app.data.config.ConfigurationWriteGate?=null): SkillBackend {
    private val file=AtomicFile(file)
    override fun read(): String?=if(!file.baseFile.exists() && !File(file.baseFile.path+".bak").exists()) null
        else file.openRead().use { input ->
            val data=SkillPackageReader.readBounded(input,20*1024*1024);data.toString(Charsets.UTF_8)
        }
    override fun write(value:String) {
        if(gate!=null)gate.writeNow{writeFile(value)} else writeFile(value)
    }
    private fun writeFile(value:String) {
        file.baseFile.parentFile?.mkdirs()
        val out=file.startWrite()
        try { out.write(value.toByteArray(Charsets.UTF_8));file.finishWrite(out) }
        catch(error: Throwable) { file.failWrite(out);throw error }
    }
}
/** Installed content is immutable per revision. Remote sources are never loaded at invocation time. */
class SkillRepository(private val backend: SkillBackend) {
    private val mutex=Mutex()
    private val _records=MutableStateFlow<List<SkillRecord>>(emptyList())
    val records=_records.asStateFlow()
    private val _error=MutableStateFlow(false);val error=_error.asStateFlow()
    private fun load(): List<SkillRecord> = try {
        backend.read()?.let { SkillPolicy.json.decodeFromString<List<SkillRecord>>(it) }.orEmpty().also(SkillPolicy::validateAll)
    } catch(_: Exception) { _error.value=true;error("Skill library unavailable; do not replace existing data") }
    private fun publish(records: List<SkillRecord>) { _records.value=records;_error.value=false }
    private fun write(records: List<SkillRecord>) {
        SkillPolicy.validateAll(records)
        try { backend.write(SkillPolicy.json.encodeToString(records)) }
        catch(_: Exception) { _error.value=true;error("Skill library write failed") }
        publish(records)
    }
    suspend fun refresh() = withContext(Dispatchers.IO) { mutex.withLock { publish(load()) } }
    suspend fun stage(bundle: SkillBundle,source: String,id: String?=null,expectedRevision: Long?=null): SkillRecord = withContext(Dispatchers.IO) { mutex.withLock {
        SkillPolicy.validate(bundle);val all=load()
        val old=id?.let { selected -> all.singleOrNull { it.id==selected } ?: error("Skill removed") }
        check(old?.revision==expectedRevision) { "Skill changed; reopen preview" }
        val record=SkillRecord(old?.id ?: UUID.randomUUID().toString(),bundle,SkillPolicy.digest(bundle),source,
            revision=(old?.revision ?: 0)+1)
        write(all.filterNot { it.id==record.id }+record)
        record
    } }
    suspend fun approve(id: String,revision: Long,digest: String,granted: List<SkillCapability>,knownTools: Set<String>) = withContext(Dispatchers.IO) { mutex.withLock {
        val all=load();val record=all.single { it.id==id }
        check(record.revision==revision && record.digest==digest) { "Preview changed; review again" }
        require(granted.distinct().size==granted.size && granted.all { it in record.bundle.capabilities && it.tool in knownTools })
        write(all.map { if(it.id==id) it.copy(approvedDigest=digest,enabled=true,granted=granted,revision=it.revision+1,updatedAt=System.currentTimeMillis()) else it })
    } }
    suspend fun disable(id: String,revision: Long) = change(id,revision,false)
    suspend fun delete(id: String,revision: Long) = change(id,revision,true)
    private suspend fun change(id: String,revision: Long,delete: Boolean) = withContext(Dispatchers.IO) { mutex.withLock {
        val all=load();val record=all.singleOrNull { it.id==id } ?: return@withLock
        check(record.revision==revision) { "Skill changed; reopen preview" }
        write(if(delete) all.filterNot { it.id==id } else all.map { if(it.id==id) it.copy(enabled=false,approvedDigest=null,granted=emptyList(),revision=it.revision+1) else it })
    } }
    suspend fun read(id: String): SkillRecord = withContext(Dispatchers.IO) { mutex.withLock {
        val all=load();publish(all);all.singleOrNull { it.id==id } ?: error("Skill not found")
    } }
    suspend fun requireCurrent(snapshot: SkillRecord) {
        val current=read(snapshot.id)
        check(current.approved && current.digest==snapshot.digest && current.revision==snapshot.revision && current.granted==snapshot.granted) {
            "Skill was disabled, updated or removed; invocation stopped"
        }
    }
    internal suspend fun ownerExport(): List<SkillRecord> = withContext(Dispatchers.IO) { mutex.withLock { load() } }
    internal suspend fun ownerRestore(records: List<SkillRecord>,restoreTrust: Boolean=false) = withContext(Dispatchers.IO) { mutex.withLock {
        SkillPolicy.validateAll(records)
        write(if(restoreTrust) records else records.map { it.copy(approvedDigest=null,enabled=false,granted=emptyList(),revision=it.revision+1) })
    } }
}
