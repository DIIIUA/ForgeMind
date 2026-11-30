package com.forgemind.app.data.config

import com.forgemind.app.data.credentials.ProtectedGenerationCandidate
import com.forgemind.app.data.credentials.ProtectedStoreGenerations
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

@Serializable internal enum class ConfigurationOwnerRestorePhase { COMMITTED, COMPLETE }

/** Metadata only. Authenticated owner review and both unselected candidates must exist before commit. */
@Serializable internal data class ConfigurationOwnerRestoreIntent(
    val original:ConfigurationJournal,
    val configuration:ConfigurationCandidate,
    val protectedCandidate:ProtectedGenerationCandidate,
    val rollback:Boolean,
    val phase:ConfigurationOwnerRestorePhase=ConfigurationOwnerRestorePhase.COMMITTED
) {
    val id get()=configuration.journal.id
    val binding get()=configuration.journal.binding
    val pending get()=phase!=ConfigurationOwnerRestorePhase.COMPLETE
    fun validate() {
        original.validate();configuration.validate()
        require(original.pending && original.ownerBefore!=null && original.ownerAfter!=null)
        require(configuration.previous==original && configuration.journal.source==original.source)
        require(configuration.journal.ownerBefore!=null && configuration.journal.ownerAfter!=null)
        require(configuration.journal.phase==if(rollback)ConfigurationPhase.ROLLING_BACK else ConfigurationPhase.APPLYING)
        require(protectedCandidate.operation.binding==binding && protectedCandidate.operation.kind=="settings")
        require(protectedCandidate.operation.source==original.source && protectedCandidate.operation.initial.keys==ProtectedStoreGenerations.STORES)
        require(protectedCandidate.operation.id!=id && protectedCandidate.operation.id!=original.id)
    }
}

@Serializable private data class CheckedOwnerRestore(val payload:String,val sha256:String)

/** Durable decision linking both candidates. Old intent records and all ciphertext are retained. */
internal class ConfigurationOwnerRestoreFiles(private val root:File,private val route:File,
    private val syncDirectory:(File)->Unit={}) {
    private val json=ConfigurationDocuments.json
    private fun directory(id:String):File {
        require(UUID.fromString(id).toString()==id)
        return File(root,id).also{require(it.canonicalFile.parentFile==root.canonicalFile)}
    }
    private fun read(file:File):ByteArray {
        require(file.isFile && file.length() in 1..MAX_BYTES.toLong())
        return file.inputStream().use{input->
            val buffer=ByteArray(MAX_BYTES+1);var size=0
            while(size<buffer.size){val count=input.read(buffer,size,buffer.size-size);if(count<0)break;size+=count}
            require(size in 1..MAX_BYTES);buffer.copyOf(size)
        }
    }
    private fun decode(file:File):ConfigurationOwnerRestoreIntent {
        val wrapper=json.decodeFromString<CheckedOwnerRestore>(read(file).toString(Charsets.UTF_8))
        check(ConfigurationJournalFiles.hash(wrapper.payload.toByteArray())==wrapper.sha256)
        return json.decodeFromString<ConfigurationOwnerRestoreIntent>(wrapper.payload).also{it.validate()}
    }
    private fun atomic(file:File,intent:ConfigurationOwnerRestoreIntent,replace:Boolean) {
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs());check(replace || !file.exists())
        val payload=json.encodeToString(intent)
        val bytes=json.encodeToString(CheckedOwnerRestore(payload,ConfigurationJournalFiles.hash(payload.toByteArray()))).toByteArray()
        require(bytes.size<=MAX_BYTES)
        val temporary=File(file.parentFile,".${UUID.randomUUID()}.partial")
        try {
            FileOutputStream(temporary).use{it.write(bytes);it.fd.sync()}
            if(replace)Files.move(temporary.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            else Files.move(temporary.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE)
            syncDirectory(file.parentFile!!)
        }finally{temporary.delete()}
    }
    fun current():ConfigurationOwnerRestoreIntent? {
        if(!route.exists())return null
        val marker=decode(route);val record=File(directory(marker.id),"intent.json")
        if(!record.exists() && !marker.pending)return marker
        val actual=decode(record)
        check(actual.copy(phase=marker.phase)==marker && actual.phase.ordinal>=marker.phase.ordinal)
        return actual
    }
    fun commit(intent:ConfigurationOwnerRestoreIntent) {
        intent.validate();require(intent.pending);check(current()?.pending!=true)
        check(root.isDirectory || root.mkdirs());syncDirectory(root.parentFile!!)
        val folder=directory(intent.id);check(!folder.exists() && folder.mkdir());syncDirectory(root)
        atomic(File(folder,"intent.json"),intent,false)
        check(decode(File(folder,"intent.json"))==intent)
        atomic(route,intent,true)
        check(current()==intent)
    }
    fun complete(expected:ConfigurationOwnerRestoreIntent) {
        check(current()==expected && expected.pending)
        val terminal=expected.copy(phase=ConfigurationOwnerRestorePhase.COMPLETE)
        atomic(File(directory(expected.id),"intent.json"),terminal,true)
        atomic(route,terminal,true)
        check(current()==terminal)
    }
    companion object {private const val MAX_BYTES=256*1024}
}

/**
 * Application-owned coordinator; the caller owns the configuration write lease throughout.
 * This does not authenticate owner files or fabricate documents: its input comes from a separate
 * owner review/preparation step. It never publishes either candidate before the durable decision.
 */
internal class ConfigurationOwnerRestorer(private val files:ConfigurationOwnerRestoreFiles,
    private val configuration:ConfigurationJournalFiles,private val generations:ProtectedStoreGenerations,
    private val binding:()->ConfigurationBinding,private val resume:suspend (Boolean)->Unit) {
    fun commit(intent:ConfigurationOwnerRestoreIntent) {
        intent.validate();check(intent.binding==binding())
        check(configuration.current()==intent.original)
        check(configuration.candidate(intent.id)==intent.configuration)
        check(generations.candidate(intent.protectedCandidate.operation.id)==intent.protectedCandidate)
        check(generations.operation()==intent.protectedCandidate.previousOperation)
        files.commit(intent)
    }
    suspend fun finish()=withContext(NonCancellable) {
        val intent=files.current()?:return@withContext
        if(!intent.pending)return@withContext
        check(intent.binding==binding())
        check(configuration.candidate(intent.id)==intent.configuration)
        val selectedBefore=configuration.current()
        check(selectedBefore==intent.original || selectedBefore?.id==intent.id)
        check(generations.candidate(intent.protectedCandidate.operation.id)==intent.protectedCandidate)
        generations.activate(intent.protectedCandidate)
        generations.finish(intent.binding)
        configuration.activate(intent.configuration)
        resume(intent.rollback)
        val selected=checkNotNull(configuration.current())
        check(selected.id==intent.id && !selected.pending && selected.phase==
            if(intent.rollback)ConfigurationPhase.ROLLED_BACK else ConfigurationPhase.COMPLETE)
        files.complete(intent)
    }
}

/** Exact ownership transfer; a committed recovery never takes over an unrelated write lease. */
internal suspend fun ConfigurationWriteGate.claimOwnerRecovery(intent:ConfigurationOwnerRestoreIntent) {
    intent.validate()
    when(currentOwner){
        null,intent.id->freeze(intent.id)
        intent.original.id->handoff(intent.original.id,intent.id)
        else->error("Another configuration recovery owns the write gate")
    }
}
