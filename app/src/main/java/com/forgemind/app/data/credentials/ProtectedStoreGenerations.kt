package com.forgemind.app.data.credentials

import com.forgemind.app.data.config.ConfigurationBinding
import com.forgemind.app.data.config.ConfigurationJournalFiles
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

@Serializable data class ProtectedStoreRoute(val revision:Long=0,val stores:Map<String,String> = emptyMap())
@Serializable enum class ProtectedGenerationPhase { PREPARED, PUBLISHED, COMPLETE }
@Serializable data class ProtectedGenerationOperation(val id:String,val binding:ConfigurationBinding,
    val previous:ProtectedStoreRoute,val expectedRoute:String?,val previousStores:Map<String,String?>,
    val source:String,val kind:String,val initial:Map<String,String>,val phase:ProtectedGenerationPhase=ProtectedGenerationPhase.PREPARED) {
    val pending get()=phase!=ProtectedGenerationPhase.COMPLETE
    val desired get()=ProtectedStoreRoute(Math.addExact(previous.revision,1),previous.stores+initial.keys.associateWith{id})
}
@Serializable internal data class ProtectedGenerationCandidate(val operation:ProtectedGenerationOperation,
    val previousOperation:ProtectedGenerationOperation?,val expectedPointer:String?)
@Serializable private data class ProtectedGenerationEnvelope(val payload:String,val sha256:String)
@Serializable private data class ProtectedGenerationValues(val version:Int=1,val revision:Long=0,val values:Map<String,String>) {
    override fun toString()="ProtectedGenerationValues(redacted)"
}
interface ProtectedGenerationCipher {
    /** Create a fresh alias only. Never replace an existing key. */
    fun create(id:String)
    fun encrypt(id:String,plain:ByteArray,aad:ByteArray):ByteArray
    fun decrypt(id:String,encrypted:ByteArray,aad:ByteArray):ByteArray
}

/** Files are private/noBackup. Only small checked routing and operation pointers enter regular backup. */
class ProtectedStoreGenerations(private val root:File,private val routing:File,private val cipher:ProtectedGenerationCipher,
    private val legacyFingerprint:(String)->String?,private val syncDirectory:(File)->Unit={},private val lock:Any=Any()) {
    private val json=Json{encodeDefaults=true;ignoreUnknownKeys=false}
    private val routeFile get()=File(routing,"protected-store-route.json")
    private val operationFile get()=File(routing,"protected-store-operation.json")
    private fun id(id:String){require(UUID.fromString(id).toString()==id)}
    private fun store(name:String){require(name in STORES)}
    private fun folder(id:String):File {id(id);return File(root,id).also{require(it.canonicalFile.parentFile==root.canonicalFile)}}
    private fun bytes(file:File):ByteArray {require(file.isFile && file.length() in 1..MAX_BYTES);return file.readBytes()}
    private fun fingerprint(file:File):String? {if(!file.exists())return null;require(file.isFile && file.length()<=MAX_BYTES);return ConfigurationJournalFiles.hash(file.readBytes())}
    private fun checked(text:String)=json.encodeToString(ProtectedGenerationEnvelope(text,ConfigurationJournalFiles.hash(text.toByteArray()))).toByteArray()
    private fun unpack(file:File):String {
        val wrapper=json.decodeFromString<ProtectedGenerationEnvelope>(bytes(file).toString(Charsets.UTF_8))
        check(ConfigurationJournalFiles.hash(wrapper.payload.toByteArray())==wrapper.sha256)
        return wrapper.payload
    }
    private fun atomic(file:File,value:ByteArray,replace:Boolean=true) {
        require(value.size<=MAX_BYTES);check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs());check(replace || !file.exists())
        val temporary=File(file.parentFile,".${UUID.randomUUID()}.partial")
        try{FileOutputStream(temporary).use{it.write(value);it.fd.sync()}
            if(replace)Files.move(temporary.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            else Files.move(temporary.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE)
            syncDirectory(file.parentFile!!)
        }finally{temporary.delete()}
    }
    private fun validate(route:ProtectedStoreRoute){require(route.revision>=0);route.stores.forEach{(name,value)->store(name);id(value)}}
    private fun validate(operation:ProtectedGenerationOperation){id(operation.id);operation.binding.validate();validate(operation.previous)
        require(operation.kind in setOf("keys","settings") && operation.initial.isNotEmpty())
        require(operation.initial.keys==operation.previousStores.keys && operation.initial.keys.all{it in STORES})
        require((operation.initial.values+listOfNotNull(operation.source,operation.expectedRoute)+operation.previousStores.values.filterNotNull()).all{it.matches(Regex("[a-f0-9]{64}"))})
        operation.desired.let(::validate)
    }
    private fun rawRoute():ProtectedStoreRoute = if(routeFile.exists())json.decodeFromString<ProtectedStoreRoute>(unpack(routeFile)).also(::validate)else ProtectedStoreRoute()
    private fun records():List<ProtectedGenerationOperation> = root.listFiles().orEmpty().filter{it.isDirectory}.mapNotNull{directory->runCatching{
        json.decodeFromString<ProtectedGenerationOperation>(unpack(File(directory,"operation.json"))).also{validate(it);check(folder(it.id)==directory)}
    }.getOrNull()}
    fun route():ProtectedStoreRoute=synchronized(lock) {
        if(!routeFile.exists() && operationFile.exists()) {
            val witness=json.decodeFromString<ProtectedGenerationOperation>(unpack(operationFile)).also(::validate)
            // A regular-backup witness survives loss of the entire noBackup tree. Never create legacy data then.
            if(witness.phase!=ProtectedGenerationPhase.PREPARED)return@synchronized witness.desired
            check(witness.expectedRoute==null && witness.previous==ProtectedStoreRoute()){"Protected store routing is missing"}
        }
        val result=rawRoute()
        if(!routeFile.exists())check(root.listFiles().orEmpty().none{File(it,"publish-intent.json").exists()}){"Protected store routing is missing"}
        result
    }
    fun operation():ProtectedGenerationOperation?=synchronized(lock) {
        if(!operationFile.exists() && root.listFiles().orEmpty().none{File(it,"publish-intent.json").exists()})return@synchronized null
        try {
        val marker=json.decodeFromString<ProtectedGenerationOperation>(unpack(operationFile)).also(::validate)
        val file=File(folder(marker.id),"operation.json")
        if(!file.exists() && !marker.pending)return@synchronized marker // Terminal record may travel without noBackup payload.
        val actual=runCatching{json.decodeFromString<ProtectedGenerationOperation>(unpack(file)).also(::validate)}.getOrNull()
            ?:return@synchronized marker
        check(actual.copy(phase=marker.phase)==marker)
        if(actual.phase.ordinal>=marker.phase.ordinal)actual else marker
        }catch(error:Exception) {
            // A valid current route identifies its exact immutable operation; never guess by mtime.
            val selected=runCatching{route()}.getOrNull()?:throw error
            val candidates=records().filter{it.desired==selected}
            candidates.singleOrNull()?:throw error
        }
    }
    private fun aad(id:String,name:String,side:String)="$id\n$name\n$side".toByteArray()
    private fun decode(id:String,name:String,side:String):ProtectedGenerationValues {
        val encrypted=bytes(File(folder(id),"$name-$side.bin"));val plain=cipher.decrypt(id,encrypted,aad(id,name,side))
        return try{json.decodeFromString<ProtectedGenerationValues>(plain.toString(Charsets.UTF_8)).also{
            require(it.version==1 && it.revision>=0);validateValues(it.values)
        }}finally{plain.fill(0)}
    }
    private fun encode(id:String,name:String,side:String,value:ProtectedGenerationValues):ByteArray {
        validateValues(value.values);val plain=json.encodeToString(value).toByteArray()
        return try{cipher.encrypt(id,plain,aad(id,name,side))}finally{plain.fill(0)}
    }
    /** Null means the legacy backend is still selected, never a missing selected generation. */
    fun read(name:String):Map<String,String>?=synchronized(lock){store(name);route().stores[name]?.let{decode(it,name,"active").values.toMap()}}
    fun replace(name:String,values:Map<String,String>):Boolean=synchronized(lock) {
        store(name);val selected=route().stores[name]?:return@synchronized false
        val active=File(folder(selected),"$name-active.bin");val beforeCipher=bytes(active)
        val before=decode(selected,name,"active");val after=before.copy(revision=Math.addExact(before.revision,1),values=values.toMap())
        // Retain the previous ciphertext before changing active data. Restoring it must not need a working key.
        atomic(File(folder(selected),"$name-before.bin"),beforeCipher)
        try {
            atomic(active,encode(selected,name,"active",after))
            check(decode(selected,name,"active")==after);true
        }catch(_:Throwable) {
            val previous=ConfigurationJournalFiles.hash(beforeCipher)
            val restored=runCatching {
                if(fingerprint(active)!=previous)atomic(active,beforeCipher)
                check(fingerprint(active)==previous)
            }.isSuccess
            throw IllegalStateException(if(restored)"Protected store write failed; previous value retained" else "Protected store write and rollback failed; encrypted previous image retained")
        }
    }
    private fun storeFingerprint(name:String,route:ProtectedStoreRoute):String? {
        val selected=route.stores[name]
        return if(selected==null)legacyFingerprint(name)else fingerprint(File(folder(selected),"$name-active.bin"))
    }
    fun prepare(id:String,binding:ConfigurationBinding,seeds:Map<String,Map<String,String>>,source:ByteArray,kind:String,supersede:String?=null,allowRebind:Boolean=false):ProtectedGenerationOperation=synchronized(lock) {
        prepareFiles(id,binding,seeds,source,kind,supersede,publish=true,allowRebind=allowRebind)
    }
    private fun prepareFiles(id:String,binding:ConfigurationBinding,seeds:Map<String,Map<String,String>>,source:ByteArray,
        kind:String,supersede:String?,publish:Boolean,allowRebind:Boolean=false):ProtectedGenerationOperation {
        id(id);binding.validate();val inspected=runCatching{operation()}
        var ownerPrevious:ProtectedStoreRoute?=null
        val prior=if(inspected.isSuccess)inspected.getOrNull()else {
            check(supersede=="unavailable")
            ownerPrevious=runCatching{route()}.getOrElse {
                check(!routeFile.exists() && root.listFiles().orEmpty().none{File(it,"publish-intent.json").exists()})
                val candidates=records();check(candidates.isNotEmpty() && candidates.all{it.phase==ProtectedGenerationPhase.PREPARED && it.binding==binding && it.expectedRoute==null})
                checkNotNull(candidates.map{it.previous}.distinct().singleOrNull())
            };null
        }
        if(prior?.pending==true)check(prior.id==supersede && (prior.binding==binding || allowRebind))else check(supersede==null || (inspected.isFailure && supersede=="unavailable"))
        require(seeds.isNotEmpty() && seeds.keys.all{it in STORES})
        seeds.values.forEach(::validateValues)
        // Owner repair can use the last completed map when the small pointer was lost. Ordinary reads cannot.
        val expected=fingerprint(routeFile)
        val previous=ownerPrevious?:try{route()}catch(error:Exception){operation()?.takeIf{!it.pending}?.desired?:throw error}
        val before=seeds.keys.associateWith{storeFingerprint(it,previous)}
        check(root.isDirectory || root.mkdirs());syncDirectory(root.parentFile!!)
        val directory=folder(id);check(!directory.exists() && directory.mkdir());syncDirectory(root)
        cipher.create(id)
        if(operationFile.isFile){require(operationFile.length()<=MAX_BYTES);val old=operationFile.readBytes();try{atomic(File(directory,"previous-operation-pointer.bin"),cipher.encrypt(id,old,aad(id,"routing","previous")),false)}finally{old.fill(0)}}
        val initial=seeds.mapValues{(name,values)->
            val first=encode(id,name,"initial",ProtectedGenerationValues(values=values.toMap()))
            atomic(File(directory,"$name-initial.bin"),first,false)
            atomic(File(directory,"$name-active.bin"),encode(id,name,"active",ProtectedGenerationValues(values=values.toMap())),false)
            check(decode(id,name,"initial").values==values && decode(id,name,"active").values==values)
            ConfigurationJournalFiles.hash(first)
        }
        atomic(File(directory,"source.bin"),source,false)
        val op=ProtectedGenerationOperation(id,binding,previous,expected,before,ConfigurationJournalFiles.hash(source),kind,initial).also(::validate)
        atomic(File(directory,"operation.json"),checked(json.encodeToString(op)),false)
        if(publish)atomic(operationFile,checked(json.encodeToString(op)))
        return op
    }
    /** Stage all ciphertext without changing either the active route or the startup operation pointer. */
    internal fun stageCandidate(id:String,binding:ConfigurationBinding,seeds:Map<String,Map<String,String>>,
        source:ByteArray,kind:String):ProtectedGenerationCandidate=synchronized(lock) {
        val previous=operation();check(previous?.pending!=true)
        val pointer=fingerprint(operationFile)
        val op=prepareFiles(id,binding,seeds,source,kind,null,publish=false)
        val result=ProtectedGenerationCandidate(op,previous,pointer)
        atomic(File(folder(id),"candidate.json"),checked(json.encodeToString(result)),false)
        check(operation()==previous && fingerprint(operationFile)==pointer)
        check(fingerprint(routeFile)==op.expectedRoute && op.initial.keys.all{storeFingerprint(it,op.previous)==op.previousStores[it]})
        check(this.candidate(id)==result);result
    }
    internal fun candidate(id:String):ProtectedGenerationCandidate=synchronized(lock) {
        val directory=folder(id)
        val candidate=json.decodeFromString<ProtectedGenerationCandidate>(unpack(File(directory,"candidate.json")))
        validate(candidate.operation);candidate.previousOperation?.let(::validate)
        require(candidate.operation.id==id && candidate.operation.phase==ProtectedGenerationPhase.PREPARED)
        require(candidate.previousOperation?.pending!=true && candidate.previousOperation?.id!=id)
        require(candidate.expectedPointer==null || candidate.expectedPointer.matches(Regex("[a-f0-9]{64}")))
        val recorded=json.decodeFromString<ProtectedGenerationOperation>(unpack(File(directory,"operation.json"))).also(::validate)
        check(recorded.copy(phase=candidate.operation.phase)==candidate.operation)
        check(fingerprint(File(directory,"source.bin"))==candidate.operation.source)
        candidate.operation.initial.forEach{(name,hash)->check(fingerprint(File(directory,"$name-initial.bin"))==hash)}
        candidate
    }
    /** Repeated activation retains terminal progress and later active values instead of replaying initial data. */
    internal fun activate(candidate:ProtectedGenerationCandidate):ProtectedGenerationOperation=synchronized(lock) {
        check(this.candidate(candidate.operation.id)==candidate)
        val selected=operation()
        if(selected?.id==candidate.operation.id){check(selected.copy(phase=candidate.operation.phase)==candidate.operation);return@synchronized selected}
        check(selected==candidate.previousOperation && fingerprint(operationFile)==candidate.expectedPointer)
        val op=candidate.operation
        check(fingerprint(routeFile)==op.expectedRoute && op.initial.keys.all{storeFingerprint(it,op.previous)==op.previousStores[it]})
        val recorded=json.decodeFromString<ProtectedGenerationOperation>(unpack(File(folder(op.id),"operation.json")))
        check(recorded==op)
        atomic(operationFile,checked(json.encodeToString(op)))
        checkNotNull(operation()).also{check(it==op)}
    }
    fun finish(expectedBinding:ConfigurationBinding)=synchronized(lock) {
        var op=operation()?:return@synchronized
        if(!op.pending)return@synchronized
        check(op.binding==expectedBinding)
        check(ConfigurationJournalFiles.hash(bytes(File(folder(op.id),"source.bin")))==op.source)
        op.initial.forEach{(name,hash)->
            check(fingerprint(File(folder(op.id),"$name-initial.bin"))==hash)
            check(decode(op.id,name,"initial").values==decode(op.id,name,"active").values)
        }
        fun progress(phase:ProtectedGenerationPhase) {
            op=op.copy(phase=phase)
            atomic(File(folder(op.id),"operation.json"),checked(json.encodeToString(op)))
            atomic(operationFile,checked(json.encodeToString(op)))
        }
        val selected=runCatching{rawRoute()}.getOrNull()
        if(selected!=op.desired) {
            if(op.phase==ProtectedGenerationPhase.PUBLISHED)check(!routeFile.exists() || selected==null)
            else {
                check(op.phase==ProtectedGenerationPhase.PREPARED && fingerprint(routeFile)==op.expectedRoute)
                check(op.initial.keys.all{storeFingerprint(it,op.previous)==op.previousStores[it]}){"Protected store changed during recovery"}
            }
            atomic(File(folder(op.id),"publish-intent.json"),checked(json.encodeToString(op)),replace=true)
            atomic(routeFile,checked(json.encodeToString(op.desired)))
        }
        check(rawRoute()==op.desired);syncDirectory(routing)
        progress(ProtectedGenerationPhase.PUBLISHED)
        check(op.initial.keys.all{decode(op.id,it,"initial").values==read(it)})
        progress(ProtectedGenerationPhase.COMPLETE)
    }
    fun original():ByteArray=synchronized(lock){val op=checkNotNull(operation());bytes(File(folder(op.id),"source.bin")).also{check(ConfigurationJournalFiles.hash(it)==op.source)}}
    companion object {
        const val PROVIDERS="forgemind_secrets";const val VAULT="forgemind_credentials";const val PROXY="forgemind_provider_proxy";const val CONFIGURATION_KEY="forgemind_configuration_key"
        val STORES=setOf(PROVIDERS,VAULT,PROXY,CONFIGURATION_KEY)
        private const val MAX_BYTES=64L*1024*1024
        private fun validateValues(values:Map<String,String>){require(values.size<=8192 && values.keys.all{it.isNotBlank() && it.length<=512});require(values.all{validUnicode(it.key) && validUnicode(it.value)})}
        private fun validUnicode(value:String):Boolean {var i=0;while(i<value.length){val c=value[i++];if(c.isHighSurrogate()){if(i==value.length || !value[i++].isLowSurrogate())return false}else if(c.isLowSurrogate())return false};return true}
    }
}
