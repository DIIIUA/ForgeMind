package com.forgemind.app.data.config

import com.forgemind.app.data.archive.SettingsBackupCipher
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

@Serializable internal data class ConfigurationOwnerRecord(val version:Int=1,val id:String,val binding:ConfigurationBinding,
    val createdAt:Long,val source:String,val before:String,val after:String) {
    fun validate(){require(version==1 && UUID.fromString(id).toString()==id && createdAt>=0);binding.validate()
        require(listOf(source,before,after).all{it.matches(Regex("[a-f0-9]{64}"))})}
}
@Serializable private data class CheckedOwnerRecord(val payload:String,val sha256:String)
data class ConfigurationOwnerToken(val id:String,val role:ConfigurationOwnerRole,val digest:String,val recordDigest:String?)
data class ConfigurationOwnerArtifact(val token:ConfigurationOwnerToken,val createdAt:Long,val bytes:Long,
    val recordVerified:Boolean,val encrypted:Boolean)

/** Owner-only retained cipher files. Read/export never opens the Keystore or the local operation journal. */
class ConfigurationOwnerFiles(private val root:File,private val syncDirectory:(File)->Unit={}) {
    private val json=ConfigurationDocuments.json
    private fun folder(id:String):File {require(UUID.fromString(id).toString()==id);return File(root,id).also{require(it.canonicalFile.parentFile==root.canonicalFile)}}
    private fun name(role:ConfigurationOwnerRole)=when(role){ConfigurationOwnerRole.SOURCE->"source.fms";ConfigurationOwnerRole.BEFORE->"owner-before.fms";ConfigurationOwnerRole.AFTER->"owner-after.fms"}
    private fun read(file:File):ByteArray {require(file.isFile && file.length()<=MAX_BYTES);return file.readBytes()}
    private fun recordBytes(file:File):ByteArray {
        require(file.isFile && file.length() in 1..MAX_RECORD_BYTES.toLong())
        return file.inputStream().use{input->
            val bounded=ByteArray(MAX_RECORD_BYTES+1);var size=0
            while(size<bounded.size){val count=input.read(bounded,size,bounded.size-size);if(count<0)break;size+=count}
            require(size in 1..MAX_RECORD_BYTES);bounded.copyOf(size)
        }
    }
    private fun atomic(file:File,value:ByteArray) {
        require(value.size<=MAX_BYTES);check(!file.exists());check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        val temporary=File(file.parentFile,".${UUID.randomUUID()}.partial")
        try{FileOutputStream(temporary).use{it.write(value);it.fd.sync()}
            Files.move(temporary.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE);syncDirectory(file.parentFile!!)
        }finally{temporary.delete()}
    }
    private fun record(directory:File,contents:ByteArray=recordBytes(File(directory,"owner-record.json"))):ConfigurationOwnerRecord {
        val wrapper=json.decodeFromString<CheckedOwnerRecord>(contents.toString(Charsets.UTF_8))
        check(ConfigurationJournalFiles.hash(wrapper.payload.toByteArray())==wrapper.sha256)
        return json.decodeFromString<ConfigurationOwnerRecord>(wrapper.payload).also{it.validate();check(folder(it.id)==directory)}
    }
    internal fun stage(copies:ConfigurationOwnerCopies,source:ByteArray):ConfigurationOwnerRecord {
        val directory=folder(copies.id);check(directory.isDirectory)
        // Source is already password-authenticated by review. Every copy is read back before publication.
        for((role,data) in listOf(ConfigurationOwnerRole.BEFORE to copies.before,ConfigurationOwnerRole.AFTER to copies.after,ConfigurationOwnerRole.SOURCE to source)) {
            val file=File(directory,name(role));atomic(file,data);check(read(file).contentEquals(data))
        }
        val value=ConfigurationOwnerRecord(id=copies.id,binding=copies.binding,createdAt=copies.createdAt,
            source=ConfigurationJournalFiles.hash(source),before=ConfigurationJournalFiles.hash(copies.before),after=ConfigurationJournalFiles.hash(copies.after)).also{it.validate()}
        val payload=json.encodeToString(value)
        atomic(File(directory,"owner-record.json"),json.encodeToString(CheckedOwnerRecord(payload,ConfigurationJournalFiles.hash(payload.toByteArray()))).toByteArray())
        check(record(directory)==value);return value
    }
    private fun entry(id:String,role:ConfigurationOwnerRole):ConfigurationOwnerArtifact? {
        val directory=folder(id);val file=File(directory,name(role));if(!file.isFile)return null
        val contents=read(file)
        val metadataBytes=runCatching{recordBytes(File(directory,"owner-record.json"))}.getOrNull()
        val metadataDigest=metadataBytes?.let{ConfigurationJournalFiles.hash(it)}
        val metadata=metadataBytes?.let{runCatching{record(directory,it)}.getOrNull()}
        val expected=metadata?.let{when(role){ConfigurationOwnerRole.SOURCE->it.source;ConfigurationOwnerRole.BEFORE->it.before;ConfigurationOwnerRole.AFTER->it.after}}
        val actual=ConfigurationJournalFiles.hash(contents)
        return ConfigurationOwnerArtifact(ConfigurationOwnerToken(id,role,actual,metadataDigest),metadata?.createdAt?:0,file.length(),
            recordVerified=expected==actual,encrypted=SettingsBackupCipher.isEnvelope(contents))
    }
    fun list():List<ConfigurationOwnerArtifact> = root.listFiles().orEmpty().filter{it.isDirectory}.flatMap{directory->
        if(runCatching{folder(directory.name)==directory}.getOrDefault(false))ConfigurationOwnerRole.entries.mapNotNull{role->
            runCatching{entry(directory.name,role)}.getOrNull()
        }else emptyList()
    }.sortedWith(compareByDescending<ConfigurationOwnerArtifact>{it.createdAt}.thenBy{it.token.id}.thenBy{it.token.role.ordinal})
    /** A stale picker or changed receipt cannot copy unrelated or newly replaced data. */
    fun export(token:ConfigurationOwnerToken,output:OutputStream):String {
        val current=checkNotNull(entry(token.id,token.role));check(current.token==token && current.encrypted)
        val data=read(File(folder(token.id),name(token.role)))
        try{check(ConfigurationJournalFiles.hash(data)==token.digest);output.write(data);output.flush()
            check(entry(token.id,token.role)?.token==token);return token.digest
        }finally{data.fill(0)}
    }
    companion object {private const val MAX_BYTES=64L*1024*1024;private const val MAX_RECORD_BYTES=64*1024}
}
