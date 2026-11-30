package com.forgemind.app.data.recovery

import kotlinx.serialization.json.*
import java.io.*
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class RecoveryDatabaseCandidate(val name:String,val fingerprint:String,val bytes:Long,val modifiedAt:Long,
    val phase:RecoveryAttemptPhase?,val classified:Boolean,val previous:Boolean,val canExport:Boolean,val canResume:Boolean)

/** Discovery uses file stats only. Export is forensic bytes, not a promise of SQLite consistency. */
class RecoveryDatabaseCandidates(private val attempts:RecoveryAttemptFiles,private val selection:DatabaseSelectionFiles,
    private val mayQuiesce:()->Boolean={false}) {
    private val suffixes=listOf("","-wal","-shm","-journal")
    private fun stamp(file:File)="${file.name}:${file.length()}:${file.lastModified()}"
    fun list():List<RecoveryDatabaseCandidate> {
        val selected=runCatching{selection.read()}.getOrNull()
        val sourceFingerprint=runCatching{selection.rawFingerprint()}.getOrNull()
        return attempts.databaseNames().filterNot{attempts.isLive(it)}.mapNotNull {name->
            val record=runCatching{attempts.forTarget(name)}.getOrNull()
            val active=selected?.active==name
            if(active && !(mayQuiesce() && attempts.pending(name)))return@mapNotNull null
            val files=suffixes.map{attempts.sourceFile(name,name+it)}.filter{it.isFile}
            if(files.isEmpty())return@mapNotNull null
            val id=RecoveryAttemptFiles.targetId(name)
            val auxiliary=id?.let{runCatching{attempts.files(it)}.getOrDefault(emptyList())}.orEmpty()
            val journal=id?.let{runCatching{attempts.fingerprint(it)}.getOrNull()}.orEmpty()
            val signature="$sourceFingerprint\n$selected\n$journal\n"+(files+auxiliary).joinToString("\n"){stamp(it)}
            val sourceMatches=record!=null && record.sourceFingerprint==sourceFingerprint && record.source==selected
            val selectedPending=record!=null && selected!=null && record.matchesSelected(selected)
            RecoveryDatabaseCandidate(name,DatabaseSelectionFiles.hash(signature.toByteArray()),files.sumOf{it.length()},
                files.maxOf{it.lastModified()},record?.phase,record!=null,name in selected?.previous.orEmpty(),
                (selected!=null && !active) || mayQuiesce(),record!=null && record.phase in setOf(RecoveryAttemptPhase.PREPARED,RecoveryAttemptPhase.SELECTED) && (sourceMatches || selectedPending))
        }
    }
    fun current(name:String,fingerprint:String)=list().singleOrNull{it.name==name && it.fingerprint==fingerprint}
        ?:error("Database candidate changed or is active")
    fun export(name:String,fingerprint:String,output:OutputStream,allowUnconfirmed:Boolean=false,cancelled:()->Unit = {}) {
        val candidate=current(name,fingerprint);check(candidate.canExport)
        val selected=runCatching{selection.read()}.getOrNull()
        if(selected==null || selected.active==name)check(allowUnconfirmed && mayQuiesce()) { "An unconfirmed database requires the blocked recovery workflow" }
        val observed=attempts.observedFiles(name,cancelled);require(observed.isNotEmpty())
        val id=RecoveryAttemptFiles.targetId(name)
        val extra=id?.let{attempts.files(it)}.orEmpty().map{file->file to PreservedDatabaseFile("recovery/${file.name}",file.length(),attempts.digest(file,cancelled))}
        val manifest=buildJsonObject {
            put("version",1);put("kind","retained-database-candidate");put("database",name)
            put("selection_confirmed",selected!=null);put("native_consistency_verified",false)
            candidate.phase?.let{put("journal_phase",it.name)}
            putJsonArray("files"){(observed+extra.map{it.second}).forEach{entry->add(buildJsonObject{
                put("name",entry.name);put("bytes",entry.bytes);put("sha256",entry.sha256)
            })}}
        }
        current(name,fingerprint)
        ZipOutputStream(output).use {zip->
            zip.putNextEntry(ZipEntry("database-candidate.json"));zip.write(manifest.toString().toByteArray());zip.closeEntry()
            for(entry in observed)copy(attempts.sourceFile(name,entry.name),entry,zip,cancelled)
            for((file,entry) in extra)copy(file,entry,zip,cancelled)
            check(attempts.observedFiles(name,cancelled)==observed){"Database candidate changed during export"}
            current(name,fingerprint)
        }
    }
    private fun copy(file:File,expected:PreservedDatabaseFile,zip:ZipOutputStream,cancelled:()->Unit) {
        check(file.isFile && file.length()==expected.bytes && attempts.digest(file,cancelled)==expected.sha256)
        zip.putNextEntry(ZipEntry(expected.name));file.inputStream().use{input->val buf=ByteArray(65_536)
            while(true){cancelled();val n=input.read(buf);if(n<0)break;zip.write(buf,0,n)}};zip.closeEntry()
        check(file.length()==expected.bytes && attempts.digest(file,cancelled)==expected.sha256){"Recovery file changed during export"}
    }
}
