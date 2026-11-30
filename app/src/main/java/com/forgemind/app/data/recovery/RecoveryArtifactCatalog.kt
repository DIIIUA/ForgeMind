package com.forgemind.app.data.recovery

import com.forgemind.app.data.archive.ArchiveImportActivity
import kotlinx.serialization.json.*
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest

enum class RecoveryArtifactKind { DATABASE, SAVED_TEXT, VOLATILE, LEGACY, IMPORT, IMPORT_RECEIPT, RECOVERY_DATABASE, RECOVERY_INPUT, RECOVERY_TEXT }
data class RecoveryArtifactToken(val kind:RecoveryArtifactKind,val id:String,val child:String="",val fingerprint:String)
data class RecoveryArtifact(val token:RecoveryArtifactToken,val bytes:Long,val modifiedAt:Long,
    val database:String?=null,val revision:Long?=null,val classified:Boolean=false,val partial:Boolean=false,
    val canExport:Boolean=true,val canResume:Boolean=false,val recoveryPhase:RecoveryAttemptPhase?=null) {
    val isZip get()=token.kind in setOf(RecoveryArtifactKind.DATABASE,RecoveryArtifactKind.IMPORT,RecoveryArtifactKind.RECOVERY_DATABASE,RecoveryArtifactKind.RECOVERY_INPUT)
    val canPreviewImport get()=token.kind==RecoveryArtifactKind.IMPORT || (token.kind==RecoveryArtifactKind.RECOVERY_INPUT && token.child=="input.zip")
}

/** Metadata discovery only. Selection revalidates identity; reading never opens the active Room database. */
class RecoveryArtifactCatalog(private val archives:RecoveryArchiveFiles,private val snapshots:VolatileRecoveryFiles,
    private val legacy:File,private val imports:File,private val attempts:RecoveryAttemptFiles?=null,
    private val candidates:RecoveryDatabaseCandidates?=null) {
    private fun stamp(file:File)="${file.name}:${file.length()}:${file.lastModified()}"
    private fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).hex()
    private fun safe(file:File,root:File)=file.isFile && !Files.isSymbolicLink(root.toPath()) &&
        !Files.isSymbolicLink(file.toPath()) && file.canonicalFile.parentFile==root.canonicalFile
    private fun importFiles():List<File> {
        check(!Files.isSymbolicLink(imports.toPath()))
        return imports.listFiles().orEmpty().filter{it.name.matches(Regex("incoming-[A-Za-z0-9_-]+\\.zip")) && safe(it,imports) && !ArchiveImportActivity.isActive(it)}
    }
    private fun receipt(file:File):File=File(imports,file.name+".uncertain.json")
    private fun importReceipts():List<File> = imports.listFiles().orEmpty().filter {
        it.name.matches(Regex("incoming-[A-Za-z0-9_-]+\\.zip\\.uncertain\\.json")) && safe(it,imports) &&
            !ArchiveImportActivity.isActive(File(imports,it.name.removeSuffix(".uncertain.json")))
    }
    private fun receiptStamp(file:File):String {
        val meta=receipt(file)
        return if(safe(meta,imports) && meta.length() in 1..16_384)hash(meta.readBytes()) else "unclassified"
    }
    private fun expectedImportHash(file:File):String?=runCatching {
        val meta=receipt(file);require(safe(meta,imports) && meta.length() in 1..16_384)
        val obj=Json.parseToJsonElement(meta.readText()).jsonObject
        require(obj["version"]?.jsonPrimitive?.int==1 && obj["kind"]?.jsonPrimitive?.content=="uncertain-import" &&
            obj["source_file"]?.jsonPrimitive?.content==file.name)
        obj.getValue("sha256").jsonPrimitive.content.also{require(it.matches(Regex("[a-f0-9]{64}")))}
    }.getOrNull()
    fun list():List<RecoveryArtifact> = buildList {
        for(id in archives.ids()) {
            val files=archives.savedFiles(id);if(files.isEmpty())continue
            val receipt=runCatching{archives.read(id)}.getOrNull()
            fun token(kind:RecoveryArtifactKind,child:String,signature:String)=RecoveryArtifactToken(kind,id,child,hash(signature.toByteArray()))
            add(RecoveryArtifact(token(RecoveryArtifactKind.DATABASE,"",files.joinToString("\n"){stamp(it)}),
                files.sumOf{it.length()},files.maxOf{it.lastModified()},receipt?.original,receipt?.previousRevision,receipt!=null,receipt?.retired!=true))
            for(file in files.filter{it.name=="queued-inputs.json" || it.name=="previous-feature-state.json" || it.name.startsWith("captured-")}) {
                add(RecoveryArtifact(token(RecoveryArtifactKind.SAVED_TEXT,file.name,stamp(file)),file.length(),file.lastModified(),
                    receipt?.original,receipt?.previousRevision,receipt!=null,file.name.endsWith(".partial")))
            }
        }
        snapshots.list().forEach { entry->
            val file=snapshots.payload(entry.id);val meta=entry.receipt
            val signature=stamp(file)+"\n"+(meta?.toString()?:"unclassified")
            add(RecoveryArtifact(RecoveryArtifactToken(RecoveryArtifactKind.VOLATILE,entry.id,fingerprint=hash(signature.toByteArray())),
                entry.bytes,entry.modifiedAt,meta?.scope?.database,meta?.scope?.revision,meta!=null,file.name.endsWith(".partial")))
        }
        if(safe(legacy,requireNotNull(legacy.parentFile)))add(RecoveryArtifact(
            RecoveryArtifactToken(RecoveryArtifactKind.LEGACY,"legacy",fingerprint=hash(stamp(legacy).toByteArray())),legacy.length(),legacy.lastModified()))
        importFiles().forEach { file->
            add(RecoveryArtifact(RecoveryArtifactToken(RecoveryArtifactKind.IMPORT,file.name,
                fingerprint=hash((stamp(file)+"\n"+receiptStamp(file)).toByteArray())),file.length(),file.lastModified(),classified=expectedImportHash(file)!=null))
        }
        importReceipts().forEach { file->
            val source=File(imports,file.name.removeSuffix(".uncertain.json"))
            add(RecoveryArtifact(RecoveryArtifactToken(RecoveryArtifactKind.IMPORT_RECEIPT,file.name,
                fingerprint=hash((stamp(file)+"\n"+receiptStamp(source)).toByteArray())),file.length(),file.lastModified(),
                classified=expectedImportHash(source)!=null))
        }
        candidates?.list()?.forEach { candidate->
            add(RecoveryArtifact(RecoveryArtifactToken(RecoveryArtifactKind.RECOVERY_DATABASE,candidate.name,fingerprint=candidate.fingerprint),
                candidate.bytes,candidate.modifiedAt,database=candidate.name,classified=candidate.classified,
                partial=candidate.phase==null || candidate.phase==RecoveryAttemptPhase.CREATING,canExport=candidate.canExport,canResume=candidate.canResume,recoveryPhase=candidate.phase))
        }
        attempts?.let {store->store.ids().forEach {id->
            val target="forgemind-recovered-$id.db"
            if(!store.isLive(target)) {
                val record=runCatching{store.read(id)}.getOrNull()
                store.files(id).forEach {file->
                    val kind=if(file.name=="input.zip" || file.name=="input.partial")RecoveryArtifactKind.RECOVERY_INPUT else RecoveryArtifactKind.RECOVERY_TEXT
                    val signature=stamp(file)+"\n"+runCatching{store.fingerprint(id)}.getOrNull()
                    add(RecoveryArtifact(RecoveryArtifactToken(kind,id,file.name,hash(signature.toByteArray())),file.length(),file.lastModified(),
                        record?.original,record?.source?.revision,record!=null,file.name.endsWith(".partial"),recoveryPhase=record?.phase))
                }
            }
        }}
    }.sortedByDescending{it.modifiedAt}
    fun current(token:RecoveryArtifactToken):RecoveryArtifact=list().singleOrNull{it.token==token}
        ?:error("Retained data changed; refresh the list")
    private fun source(token:RecoveryArtifactToken):File=when(token.kind) {
        RecoveryArtifactKind.SAVED_TEXT->archives.savedFile(token.id,token.child)
        RecoveryArtifactKind.VOLATILE->snapshots.payload(token.id)
        RecoveryArtifactKind.LEGACY->legacy
        RecoveryArtifactKind.IMPORT->importFiles().singleOrNull{it.name==token.id}?:error("Import is active or unavailable")
        RecoveryArtifactKind.IMPORT_RECEIPT->importReceipts().singleOrNull{it.name==token.id}?:error("Import receipt is active or unavailable")
        RecoveryArtifactKind.RECOVERY_INPUT,RecoveryArtifactKind.RECOVERY_TEXT->requireNotNull(attempts).file(token.id,token.child)
        RecoveryArtifactKind.RECOVERY_DATABASE->error("Use the inactive database exporter")
        RecoveryArtifactKind.DATABASE->error("Use the saved-directory exporter")
    }
    private fun digest(file:File,cancelled:()->Unit):String {
        val sha=MessageDigest.getInstance("SHA-256")
        file.inputStream().use {input->val buf=ByteArray(65_536);while(true){cancelled();val n=input.read(buf);if(n<0)break;sha.update(buf,0,n)}}
        return sha.digest().hex()
    }
    /** Export exact source bytes, including unclassified/partial files; it never replays queued commands. */
    fun export(token:RecoveryArtifactToken,output:OutputStream,verifyProvenance:Boolean=false,allowUnconfirmedDatabase:Boolean=false,cancelled:()->Unit = {}) {
        current(token)
        if(token.kind==RecoveryArtifactKind.DATABASE) {
            archives.exportPreserved(token.id,output,cancelled);current(token);return
        }
        if(token.kind==RecoveryArtifactKind.RECOVERY_DATABASE) {
            requireNotNull(candidates).export(token.id,token.fingerprint,output,allowUnconfirmedDatabase,cancelled);return
        }
        val file=source(token);val expected=digest(file,cancelled)
        if(verifyProvenance && token.kind==RecoveryArtifactKind.IMPORT)
            expectedImportHash(file)?.let{check(it==expected){"Import checksum changed"}}
        if(verifyProvenance && token.kind==RecoveryArtifactKind.RECOVERY_INPUT)
            runCatching{requireNotNull(attempts).read(token.id)}.getOrNull()?.let{check(it.archiveSha256==expected){"Recovery input checksum changed"}}
        current(token)
        val copied=MessageDigest.getInstance("SHA-256")
        file.inputStream().use {input->val buf=ByteArray(65_536);while(true){cancelled();val n=input.read(buf);if(n<0)break
            output.write(buf,0,n);copied.update(buf,0,n)}}
        check(copied.digest().hex()==expected && digest(file,cancelled)==expected){"Retained data changed during export"}
        current(token)
    }
    private fun ByteArray.hex()=joinToString(""){"%02x".format(it)}
}
