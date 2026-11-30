package com.forgemind.app.data.recovery

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.*
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@Serializable enum class RecoveryAttemptPhase { CREATING, PREPARED, SELECTED, COMPLETED }
@Serializable data class RecoveryAttemptRecord(val version:Int=1,val id:String,val original:String,
    val source:DatabaseChoice?,val sourceFingerprint:String?,val archiveSha256:String,val createdAt:Long,
    val phase:RecoveryAttemptPhase=RecoveryAttemptPhase.CREATING,val databaseVersion:Int=17,
    val targetFiles:List<PreservedDatabaseFile> = emptyList(),val forensicId:String?=null,val captures:List<String> = emptyList(),
    val configuration:RecoveryConfigurationCompanion?=null) {
    val target get()="forgemind-recovered-$id.db"
    val selectedRevision get()=source?.let{Math.addExact(it.revision,1)}?:0L
    fun matchesSelected(choice:DatabaseChoice)=choice.active==target && choice.revision==selectedRevision && choice.initialized &&
        (configuration==null || configuration.selection.selected==choice)
}
@Serializable private data class AttemptEnvelope(val payload:String,val sha256:String)
@Serializable data class RecoveryStorageBinding(val database:String,val revision:Long,val attempt:String)
@Serializable private data class RecoveryRouteMarker(val version:Int=1,val binding:RecoveryStorageBinding,val completed:Boolean)

/** The same routing operation is used by fresh and resumed recovery; post-selection work never runs first. */
class RecoveryAttemptCommit(private val selection:DatabaseSelectionFiles) {
    suspend fun publish(record:RecoveryAttemptRecord,verify:suspend ()->Unit,onSelected:(DatabaseChoice)->Unit,
        finish:suspend (DatabaseChoice)->Unit):DatabaseChoice {
        require(record.phase in setOf(RecoveryAttemptPhase.PREPARED,RecoveryAttemptPhase.SELECTED))
        require(record.version in 1..2 && (record.version==1)==(record.configuration==null))
        record.configuration?.validateFor(record)
        verify()
        val companion=record.configuration
        val existing=runCatching{selection.read()}.getOrNull()
        val selected=if(companion!=null) {
            companion.validateFor(record)
            try{selection.publishPlan(companion.selection)}catch(failure:Exception){
                val actual=runCatching{selection.read()}.getOrNull()
                if(actual==companion.selection.selected && selection.rawFingerprint()==companion.selection.selectedFingerprint)checkNotNull(actual)else throw failure
            }
        }else if(existing!=null && record.matchesSelected(existing))existing else {
            check(selection.rawFingerprint()==record.sourceFingerprint && existing==record.source){"The source database selection changed"}
            try {record.source?.let{selection.selectRestored(record.target,it.revision,requireNotNull(record.sourceFingerprint))}
                ?:selection.repairRestored(record.target,record.sourceFingerprint)
            }catch(failure:Exception) {
                val actual=runCatching{selection.read()}.getOrNull()
                if(actual!=null && record.matchesSelected(actual))actual else throw failure
            }
        }
        onSelected(selected);finish(selected);return selected
    }
}

/** Journal precedes native work. No failed input, staged DB or captured text is deleted here. */
class RecoveryAttemptFiles(private val root:File,private val databaseRoot:File,
    private val syncDirectory:(File)->Unit,private val routingRoot:File?=null,private val now:()->Long=System::currentTimeMillis) {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val suffixes=listOf("","-wal","-shm","-journal")
    private fun uuid(id:String)=runCatching{UUID.fromString(id).toString()==id}.getOrDefault(false)
    private fun sha(value:String)=value.matches(Regex("[a-f0-9]{64}"))
    private fun directory(id:String):File {
        require(uuid(id));check(!Files.isSymbolicLink(root.toPath()))
        return File(root,id).also{check(!Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile==root.canonicalFile)}
    }
    fun database(name:String):File {
        require(DatabaseSelectionFiles.validName(name));check(!Files.isSymbolicLink(databaseRoot.toPath()))
        return File(databaseRoot,name).also{check(!Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile==databaseRoot.canonicalFile)}
    }
    private fun validate(record:RecoveryAttemptRecord) {
        require(record.version in 1..2 && uuid(record.id) && DatabaseSelectionFiles.validName(record.original) && record.original!=record.target)
        require(record.databaseVersion==17 && sha(record.archiveSha256) && (record.sourceFingerprint==null || sha(record.sourceFingerprint)))
        record.source?.let{source->
            require(source.version==1 && source.active==record.original && source.revision in 0 until Long.MAX_VALUE)
            require(source.previous.size<=32 && source.previous.distinct().size==source.previous.size && source.previous.all(DatabaseSelectionFiles::validName) && source.active !in source.previous)
            require(record.sourceFingerprint!=null)
        }
        require(record.version in 1..2 && (record.version==1)==(record.configuration==null))
        record.configuration?.validateFor(record)
        if(record.phase==RecoveryAttemptPhase.CREATING)require(record.configuration==null)
        if(record.configuration!=null)require(record.targetFiles.filter{it.name.endsWith("-wal") || it.name.endsWith("-journal")}.all{it.bytes==0L})
        require(record.captures.distinct().size==record.captures.size && record.captures.all(::uuid))
        require(record.targetFiles.size<=4 && record.targetFiles.map{it.name}.distinct().size==record.targetFiles.size)
        require(record.targetFiles.all{it.name in suffixes.map{suffix->record.target+suffix} && it.bytes>=0 && sha(it.sha256)})
        if(record.phase==RecoveryAttemptPhase.CREATING)require(record.targetFiles.isEmpty() && record.forensicId==null && record.captures.isEmpty())
        else require(record.targetFiles.any{it.name==record.target} && record.forensicId?.let(::uuid)==true)
    }
    fun ids():List<String> {
        check(!Files.isSymbolicLink(root.toPath()))
        return root.listFiles().orEmpty().filter{it.isDirectory && uuid(it.name) && !Files.isSymbolicLink(it.toPath())}.map{it.name}.sorted()
    }
    fun files(id:String):List<File> = directory(id).listFiles().orEmpty().filter {
        it.name in setOf("attempt.json","input.zip","input.partial","queued-inputs.json","queued-inputs.partial","previous-feature-state.json","previous-feature-state.partial") &&
            it.isFile && !Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile==directory(id).canonicalFile
    }.sortedBy{it.name}
    fun file(id:String,name:String):File=files(id).singleOrNull{it.name==name}?:error("Recovery file is unavailable")
    fun read(id:String):RecoveryAttemptRecord {
        val file=file(id,"attempt.json");require(file.length() in 1..MAX_METADATA.toLong())
        val bytes=file.inputStream().use{input->val out=ByteArrayOutputStream();val buf=ByteArray(8192)
            while(true){val n=input.read(buf);if(n<0)break;require(out.size()+n<=MAX_METADATA);out.write(buf,0,n)};out.toByteArray()}
        val envelope=json.decodeFromString<AttemptEnvelope>(bytes.toString(Charsets.UTF_8))
        check(DatabaseSelectionFiles.hash(envelope.payload.toByteArray())==envelope.sha256){"Invalid recovery journal checksum"}
        return json.decodeFromString<RecoveryAttemptRecord>(envelope.payload).also{require(it.id==id);validate(it)}
    }
    fun fingerprint(id:String)=digest(file(id,"attempt.json"))
    fun forTarget(name:String):RecoveryAttemptRecord? {
        val id=targetId(name)?:return null
        if(!directory(id).exists())return null
        return read(id)
    }
    fun pending(name:String):Boolean {
        val id=targetId(name)?:return false
        if(requiresBinding(name))return runCatching{!route(id).completed}.getOrDefault(true)
        if(!directory(id).exists())return false
        return runCatching{read(id).phase!=RecoveryAttemptPhase.COMPLETED}.getOrDefault(true)
    }
    fun requiresBinding(name:String)=targetId(name)?.let{routingRoot?.let{root->File(root,"$it.json").exists()}}==true
    fun binding(name:String):RecoveryStorageBinding?=targetId(name)?.takeIf{requiresBinding(name)}?.let{route(it).binding}
    private fun route(id:String):RecoveryRouteMarker {
        val folder=requireNotNull(routingRoot);check(!Files.isSymbolicLink(folder.toPath()))
        val file=File(folder,"$id.json");require(uuid(id) && !Files.isSymbolicLink(file.toPath()) && file.isFile && file.length() in 1..4096)
        val envelope=json.decodeFromString<AttemptEnvelope>(file.readText())
        check(DatabaseSelectionFiles.hash(envelope.payload.toByteArray())==envelope.sha256)
        return json.decodeFromString<RecoveryRouteMarker>(envelope.payload).also {
            require(it.version==1 && it.binding.attempt==id && it.binding.database=="forgemind-recovered-$id.db" && it.binding.revision>=0)
        }
    }
    fun repairCompletion(record:RecoveryAttemptRecord) {
        check(record.phase==RecoveryAttemptPhase.COMPLETED && read(record.id)==record);saveRoute(record,true)
    }
    private fun saveRoute(record:RecoveryAttemptRecord,completed:Boolean) {
        val folder=routingRoot?:return
        check(!Files.isSymbolicLink(folder.toPath()) && (folder.isDirectory || folder.mkdirs()))
        val payload=json.encodeToString(RecoveryRouteMarker(binding=RecoveryStorageBinding(record.target,record.selectedRevision,record.id),completed=completed))
        val bytes=json.encodeToString(AttemptEnvelope(payload,DatabaseSelectionFiles.hash(payload.toByteArray()))).toByteArray()
        val partial=File(folder,"${record.id}-${UUID.randomUUID()}.partial")
        try{FileOutputStream(partial).use{it.write(bytes);it.fd.sync()}
            Files.move(partial.toPath(),File(folder,"${record.id}.json").toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            syncDirectory(folder);folder.parentFile?.let(syncDirectory)
        }finally{partial.delete()}
    }
    fun isLive(name:String)=live.containsKey(database(name).canonicalPath)
    fun lease(id:String):Closeable {
        val target="forgemind-recovered-$id.db";require(uuid(id))
        val key=database(target).canonicalPath;val token=Any();check(live.putIfAbsent(key,token)==null)
        return Closeable{live.remove(key,token)}
    }
    @Synchronized fun create(input:File,expectedDigest:String,original:String,source:DatabaseChoice?,sourceFingerprint:String?,
        queued:String,featureState:String,cancelled:()->Unit = {}):RecoveryAttemptRecord {
        val record=RecoveryAttemptRecord(id=UUID.randomUUID().toString(),original=original,source=source,
            sourceFingerprint=sourceFingerprint,archiveSha256=expectedDigest,createdAt=now());validate(record)
        check(suffixes.none{sourceFile(record.target,record.target+it).exists()}){"Recovery target already exists"}
        return lease(record.id).use {
        check(root.isDirectory || root.mkdirs());check(directory(record.id).mkdir());syncDirectory(root)
        val partial=File(directory(record.id),"input.partial")
        FileOutputStream(partial).use {out->input.inputStream().use{copy(it,out,cancelled)};out.fd.sync()}
        check(digest(partial,cancelled)==expectedDigest && digest(input,cancelled)==expectedDigest){"Recovery input changed"}
        Files.move(partial.toPath(),File(directory(record.id),"input.zip").toPath(),StandardCopyOption.ATOMIC_MOVE)
        writeText(record.id,"queued-inputs",queued);writeText(record.id,"previous-feature-state",featureState)
        save(record);saveRoute(record,false);syncDirectory(root);record
        }
    }
    /** Called only after native quick/FK checks, checkpoint, close and directory sync succeeded. */
    @Synchronized fun prepared(expected:RecoveryAttemptRecord,receipt:String,captures:List<String>,cancelled:()->Unit = {}):RecoveryAttemptRecord {
        return preparedWithConfiguration(expected,receipt,captures,null,cancelled)
    }
    @Synchronized internal fun preparedWithConfiguration(expected:RecoveryAttemptRecord,receipt:String,captures:List<String>,
        configuration:RecoveryConfigurationCompanion?,cancelled:()->Unit = {}):RecoveryAttemptRecord {
        check(read(expected.id)==expected && expected.phase==RecoveryAttemptPhase.CREATING)
        val files=targetFiles(expected.target,cancelled);check(files.any{it.name==expected.target})
        return expected.copy(version=if(configuration==null)1 else 2,phase=RecoveryAttemptPhase.PREPARED,
            targetFiles=files,forensicId=receipt,captures=captures,configuration=configuration).also(::save)
    }
    @Synchronized fun selected(expected:RecoveryAttemptRecord):RecoveryAttemptRecord {
        check(read(expected.id)==expected && expected.phase==RecoveryAttemptPhase.PREPARED)
        return expected.copy(phase=RecoveryAttemptPhase.SELECTED).also(::save)
    }
    @Synchronized fun completed(expected:RecoveryAttemptRecord):RecoveryAttemptRecord {
        check(read(expected.id)==expected && expected.phase==RecoveryAttemptPhase.SELECTED)
        return expected.copy(phase=RecoveryAttemptPhase.COMPLETED).also{save(it);saveRoute(it,true)}
    }
    fun verifyPrepared(record:RecoveryAttemptRecord,cancelled:()->Unit = {}) {
        require(record.phase in setOf(RecoveryAttemptPhase.PREPARED,RecoveryAttemptPhase.SELECTED))
        check(read(record.id)==record)
        check(digest(file(record.id,"input.zip"),cancelled)==record.archiveSha256){"Recovery archive changed"}
        val actual=targetFiles(record.target,cancelled)
        if(record.configuration!=null && record.phase==RecoveryAttemptPhase.SELECTED) {
            // SQLite's SHM is a reconstructible WAL index, not database content. Do not ignore persistent WAL.
            val expectedMain=record.targetFiles.single{it.name==record.target}
            check(actual.singleOrNull{it.name==record.target}==expectedMain){"Prepared database content changed"}
            check(actual.filter{it.name.endsWith("-wal") || it.name.endsWith("-journal")}.all{it.bytes==0L}){"Unexpected native writes after selection"}
        }else check(actual==record.targetFiles){"Prepared database files changed"}
        check(read(record.id)==record)
    }
    private fun targetFiles(name:String,cancelled:()->Unit)=observedFiles(name,cancelled)
    fun databaseNames():List<String> {
        check(!Files.isSymbolicLink(databaseRoot.toPath()))
        return databaseRoot.listFiles().orEmpty().filter{it.isFile && !Files.isSymbolicLink(it.toPath())}
            .map{it.name.removeSuffix("-wal").removeSuffix("-shm").removeSuffix("-journal")}
            .filter(DatabaseSelectionFiles::validName).distinct().sorted()
    }
    // Sidecar names are validated against an already validated base name, not accepted as a route.
    private fun databaseSetFile(base:String,suffix:String):File {
        val main=database(base)
        return File(main.parentFile,base+suffix).also{check(!Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile==main.canonicalFile.parentFile)}
    }
    fun observedFiles(name:String,cancelled:()->Unit = {}):List<PreservedDatabaseFile> {
        database(name)
        return suffixes.map{databaseSetFile(name,it)}.filter{it.exists()}.map{require(it.isFile);PreservedDatabaseFile(it.name,it.length(),digest(it,cancelled))}
    }
    fun sourceFile(name:String,entry:String):File {
        require(entry in suffixes.map{name+it});return databaseSetFile(name,entry.removePrefix(name))
    }
    private fun writeText(id:String,name:String,value:String) {
        val partial=File(directory(id),"$name.partial")
        FileOutputStream(partial).use {out->
            val borrowed=object:FilterOutputStream(out){override fun close(){flush()}}
            OutputStreamWriter(borrowed,Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)).use{it.write(value)};out.fd.sync()
        }
        Files.move(partial.toPath(),File(directory(id),"$name.json").toPath(),StandardCopyOption.ATOMIC_MOVE);syncDirectory(directory(id))
    }
    private fun save(record:RecoveryAttemptRecord) {
        validate(record)
        val element=json.parseToJsonElement(json.encodeToString(record)).jsonObject
        // Ordinary v1 journals retain their old wire shape, including strict readers in rollback builds.
        val payload=if(record.configuration==null)JsonObject(element-"configuration").toString()else element.toString()
        val bytes=json.encodeToString(AttemptEnvelope(payload,DatabaseSelectionFiles.hash(payload.toByteArray()))).toByteArray();require(bytes.size<=MAX_METADATA)
        val folder=directory(record.id);val partial=File(folder,"journal-${UUID.randomUUID()}.partial")
        try {FileOutputStream(partial).use{it.write(bytes);it.fd.sync()}
            Files.move(partial.toPath(),File(folder,"attempt.json").toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            syncDirectory(folder)
        }finally{partial.delete()}
    }
    fun digest(file:File,cancelled:()->Unit = {}):String {
        val sha=MessageDigest.getInstance("SHA-256");file.inputStream().use {input->val buf=ByteArray(65_536)
            while(true){cancelled();val n=input.read(buf);if(n<0)break;sha.update(buf,0,n)}}
        return sha.digest().joinToString(""){"%02x".format(it)}
    }
    private fun copy(input:InputStream,out:OutputStream,cancelled:()->Unit) {
        val buf=ByteArray(65_536);while(true){cancelled();val n=input.read(buf);if(n<0)break;out.write(buf,0,n)}
    }
    companion object {
        private const val MAX_METADATA=4*1024*1024
        private val live=ConcurrentHashMap<String,Any>()
        fun targetId(name:String):String?=name.takeIf{it!=DatabaseSelectionFiles.DEFAULT && DatabaseSelectionFiles.validName(it)}
            ?.removePrefix("forgemind-recovered-")?.removeSuffix(".db")
    }
}
