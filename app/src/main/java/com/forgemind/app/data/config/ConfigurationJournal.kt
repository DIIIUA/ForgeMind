package com.forgemind.app.data.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

@Serializable data class ConfigurationBinding(val database:String,val revision:Long,val selection:String) {
    fun validate(){require(database.matches(Regex("[A-Za-z0-9_.-]+")) && revision>=0 && selection.matches(Regex("[a-f0-9]{64}")))}
}
@Serializable enum class ConfigurationPhase { APPLYING, ROLLING_BACK, COMPLETE, ROLLED_BACK }
enum class ConfigurationPart { CONNECTIONS, PROXY, SECRETS, PREFERENCES, EDGE_MIRROR, CREDENTIALS, SKILLS, LANGUAGE }
@Serializable data class ConfigurationJournal(val id:String,val binding:ConfigurationBinding,
    val before:String,val after:String,val source:String,val phase:ConfigurationPhase=ConfigurationPhase.APPLYING,val step:Int=0,
    val ownerBefore:String?=null,val ownerAfter:String?=null) {
    val pending get()=phase in setOf(ConfigurationPhase.APPLYING,ConfigurationPhase.ROLLING_BACK)
    fun validate(){require(UUID.fromString(id).toString()==id);binding.validate()
        require((ownerBefore==null)==(ownerAfter==null))
        require((listOf(before,after,source)+listOfNotNull(ownerBefore,ownerAfter)).all{it.matches(Regex("[a-f0-9]{64}"))} && step in 0..ConfigurationPart.entries.size)}
}
@Serializable internal data class ConfigurationCandidate(val journal:ConfigurationJournal,
    val previous:ConfigurationJournal?,val expectedRoute:String?) {
    fun validate(){journal.validate();previous?.validate()
        require(journal.step==0 && journal.pending && journal.id!=previous?.id)
        require(previous==null || !previous.pending || previous.binding==journal.binding)
        require(expectedRoute==null || expectedRoute.matches(Regex("[a-f0-9]{64}")))
        require((previous==null)==(expectedRoute==null))}
}
@Serializable private data class CheckedConfiguration(val payload:String,val sha256:String)
interface ConfigurationCipher {
    fun encrypt(plain:ByteArray,aad:ByteArray):ByteArray
    fun decrypt(encrypted:ByteArray,aad:ByteArray):ByteArray
}

/** Before/after/source are immutable. The route marker lives outside noBackup so lost stages fail closed. */
class ConfigurationJournalFiles(private val root:File,private val route:File,private val cipher:ConfigurationCipher,
    private val syncDirectory:(File)->Unit={}) {
    private val json=ConfigurationDocuments.json
    val ownerFiles=ConfigurationOwnerFiles(root,syncDirectory)
    private fun checked(bytes:ByteArray):ByteArray=json.encodeToString(CheckedConfiguration(bytes.toString(Charsets.UTF_8),hash(bytes))).toByteArray()
    private fun uncheck(bytes:ByteArray):ByteArray {
        val value=json.decodeFromString<CheckedConfiguration>(bytes.toString(Charsets.UTF_8))
        return value.payload.toByteArray(Charsets.UTF_8).also{check(hash(it)==value.sha256)}
    }
    private fun read(file:File):ByteArray {require(file.isFile && file.length()<=MAX_FILE);return file.readBytes()}
    private fun atomic(file:File,bytes:ByteArray,replace:Boolean) {
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        check(replace || !file.exists())
        val temp=File(file.parentFile,".${UUID.randomUUID()}.partial")
        try {
            FileOutputStream(temp).use{it.write(bytes);it.fd.sync()}
            if(replace)Files.move(temp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            else Files.move(temp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE)
            syncDirectory(file.parentFile!!)
        }finally{temp.delete()}
    }
    private fun folder(id:String):File {require(UUID.fromString(id).toString()==id);return File(root,id).also{require(it.canonicalFile.parentFile==root.canonicalFile)}}
    private fun aad(id:String,binding:ConfigurationBinding,part:String)="$id\n${binding.database}\n${binding.revision}\n${binding.selection}\n$part".toByteArray(Charsets.UTF_8)
    fun current():ConfigurationJournal? {
        if(!route.exists())return null
        val marker=json.decodeFromString<ConfigurationJournal>(uncheck(read(route)).toString(Charsets.UTF_8)).also{it.validate()}
        val recorded=json.decodeFromString<ConfigurationJournal>(uncheck(read(File(folder(marker.id),"journal.json"))).toString(Charsets.UTF_8)).also{it.validate()}
        // Only a progress update may be newer than the route marker after an interrupted atomic publish.
        check(recorded.copy(phase=marker.phase,step=marker.step)==marker)
        return recorded
    }
    internal fun prepare(id:String,binding:ConfigurationBinding,before:ConfigurationDocument,after:ConfigurationDocument,source:ByteArray,
        ownerCopies:ConfigurationOwnerCopies?=null):ConfigurationJournal {
        val previous=current();check(previous?.pending!=true)
        return activate(stageCandidate(id,binding,before,after,source,previous,ownerCopies))
    }
    /** Preparing a candidate does not change the selected operation, even if the old operation is pending. */
    internal fun stageCandidate(id:String,binding:ConfigurationBinding,before:ConfigurationDocument,after:ConfigurationDocument,
        source:ByteArray,previous:ConfigurationJournal?,ownerCopies:ConfigurationOwnerCopies?=null,
        phase:ConfigurationPhase=ConfigurationPhase.APPLYING):ConfigurationCandidate {
        check(current()==previous);binding.validate();require(previous==null || !previous.pending || previous.binding==binding)
        require(phase==ConfigurationPhase.APPLYING || phase==ConfigurationPhase.ROLLING_BACK)
        val expectedRoute=if(route.exists())hash(read(route))else null
        check(root.isDirectory || root.mkdirs());syncDirectory(root.parentFile!!)
        val directory=folder(id);check(!directory.exists());check(directory.mkdir());syncDirectory(root)
        val portable=ownerCopies?.let{check(it.id==id && it.binding==binding);ownerFiles.stage(it,source)}
        fun snapshot(part:String,value:ConfigurationDocument):String {
            val plain=ConfigurationDocuments.encode(value)
            val encrypted=try{cipher.encrypt(plain,aad(id,binding,part))}finally{plain.fill(0)}
            require(encrypted.size<=MAX_FILE);val file=File(directory,"$part.bin");atomic(file,encrypted,false)
            val stored=read(file);check(stored.contentEquals(encrypted))
            val restored=cipher.decrypt(stored,aad(id,binding,part))
            try{check(ConfigurationDocuments.decode(restored)==value)}finally{restored.fill(0)}
            return hash(encrypted)
        }
        val first=snapshot("before",before);val second=snapshot("after",after)
        require(source.size<=MAX_FILE);if(portable==null)atomic(File(directory,"source.fms"),source,false)
        val state=ConfigurationJournal(id,binding,first,second,hash(source),phase=phase,
            ownerBefore=portable?.before,ownerAfter=portable?.after).also{it.validate()}
        atomic(File(directory,"journal.json"),checked(json.encodeToString(state).toByteArray()),false)
        val candidate=ConfigurationCandidate(state,previous,expectedRoute).also{it.validate()}
        atomic(File(directory,"candidate.json"),checked(json.encodeToString(candidate).toByteArray()),false)
        check(current()==previous && (if(route.exists())hash(read(route))else null)==expectedRoute)
        check(this.candidate(id)==candidate);return candidate
    }
    /** Checked immutable metadata and ciphertext can be verified before selecting a new local key. */
    internal fun candidate(id:String):ConfigurationCandidate {
        val directory=folder(id)
        val candidate=json.decodeFromString<ConfigurationCandidate>(uncheck(read(File(directory,"candidate.json"))).toString(Charsets.UTF_8))
            .also{it.validate();check(it.journal.id==id)}
        val state=candidate.journal
        val recorded=json.decodeFromString<ConfigurationJournal>(uncheck(read(File(directory,"journal.json"))).toString(Charsets.UTF_8)).also{it.validate()}
        check(recorded.copy(phase=state.phase,step=state.step)==state)
        for((name,digest) in listOf("before.bin" to state.before,"after.bin" to state.after,"source.fms" to state.source)+
            listOfNotNull(state.ownerBefore?.let{"owner-before.fms" to it},state.ownerAfter?.let{"owner-after.fms" to it}))
            check(hash(read(File(directory,name)))==digest)
        return candidate
    }
    /** Compare-and-set activation. Repeated activation never resets an already selected candidate's progress. */
    internal fun activate(candidate:ConfigurationCandidate):ConfigurationJournal {
        check(this.candidate(candidate.journal.id)==candidate)
        val selected=current()
        if(selected?.id==candidate.journal.id){check(selected.copy(phase=candidate.journal.phase,step=0)==candidate.journal);return selected}
        check(selected==candidate.previous && (if(route.exists())hash(read(route))else null)==candidate.expectedRoute)
        val recorded=json.decodeFromString<ConfigurationJournal>(uncheck(read(File(folder(candidate.journal.id),"journal.json"))).toString(Charsets.UTF_8))
        check(recorded==candidate.journal)
        atomic(route,checked(json.encodeToString(candidate.journal).toByteArray()),true)
        return checkNotNull(current()).also{check(it==candidate.journal)}
    }
    fun advance(expected:ConfigurationJournal,next:ConfigurationJournal) {
        check(current()==expected);check(next.copy(phase=expected.phase,step=expected.step)==expected);next.validate()
        atomic(File(folder(next.id),"journal.json"),checked(json.encodeToString(next).toByteArray()),true)
        atomic(route,checked(json.encodeToString(next).toByteArray()),true)
    }
    internal fun candidateFingerprint(id:String):String {
        candidate(id);return hash(read(File(folder(id),"candidate.json")))
    }
    internal fun checkedCandidate(id:String,fingerprint:String):ConfigurationCandidate {
        require(fingerprint.matches(Regex("[a-f0-9]{64}")))
        val file=File(folder(id),"candidate.json");check(hash(read(file))==fingerprint)
        return candidate(id).also{check(hash(read(file))==fingerprint)}
    }
    internal fun candidateSnapshots(candidate:ConfigurationCandidate):Pair<ConfigurationDocument,ConfigurationDocument> {
        check(this.candidate(candidate.journal.id)==candidate);return readSnapshots(candidate.journal)
    }
    fun snapshots(state:ConfigurationJournal):Pair<ConfigurationDocument,ConfigurationDocument> {
        check(current()==state);return readSnapshots(state)
    }
    private fun readSnapshots(state:ConfigurationJournal):Pair<ConfigurationDocument,ConfigurationDocument> {
        check(hash(read(File(folder(state.id),"source.fms")))==state.source)
        fun snapshot(part:String,digest:String):ConfigurationDocument {
            val encrypted=read(File(folder(state.id),"$part.bin"));check(hash(encrypted)==digest)
            val plain=cipher.decrypt(encrypted,aad(state.id,state.binding,part))
            return try{ConfigurationDocuments.decode(plain)}finally{plain.fill(0)}
        }
        return snapshot("before",state.before) to snapshot("after",state.after)
    }
    fun original():ByteArray {val state=checkNotNull(current());return read(File(folder(state.id),"source.fms")).also{check(hash(it)==state.source)}}
    companion object {
        private const val MAX_FILE=64L*1024*1024
        fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    }
}
