package com.forgemind.app.data.recovery

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.*
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@Serializable data class PreservedDatabaseFile(val name: String, val bytes: Long, val sha256: String)
@Serializable data class DatabaseRecoveryReceipt(val id: String, val original: String, val restored: String,
    val previousRevision: Long, val files: List<PreservedDatabaseFile>, val retired: Boolean = false)

/** Only a closed, inactive file set can be retired. Every move retains the original bytes. */
class RecoveryArchiveFiles(private val databaseRoot: File, private val preservedRoot: File,
    private val syncDirectory: (File) -> Unit,
    private val move: (File, File) -> Unit = { from, to -> Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE); Unit }) {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    private val suffixes = listOf("", "-wal", "-shm", "-journal")
    private fun dir(id: String): File {
        require(runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false))
        check(!Files.isSymbolicLink(preservedRoot.toPath()))
        return File(preservedRoot, id).also { check(!Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile == preservedRoot.canonicalFile) }
    }
    private fun source(name: String): File = File(databaseRoot, name).also { check(it.canonicalFile.parentFile == databaseRoot.canonicalFile) }
    private fun digest(file: File, checkCancelled: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65_536)
            while (true) { checkCancelled(); val read = input.read(buffer); if (read < 0) break; digest.update(buffer, 0, read) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    private fun validate(receipt: DatabaseRecoveryReceipt) {
        require(DatabaseSelectionFiles.validName(receipt.original) && DatabaseSelectionFiles.validName(receipt.restored) && receipt.original != receipt.restored)
        require(receipt.files.size <= 4 && receipt.files.map { it.name }.distinct().size == receipt.files.size)
        require(receipt.previousRevision >= -1 && receipt.previousRevision < Long.MAX_VALUE)
        require(receipt.files.all { it.name in suffixes.map { suffix -> receipt.original + suffix } && it.bytes >= 0 && it.sha256.matches(Regex("[a-f0-9]{64}")) })
        dir(receipt.id)
    }
    fun prepare(original: String, restored: String, revision: Long, featureState: String,
        checkCancelled: () -> Unit = {}): DatabaseRecoveryReceipt {
        require(DatabaseSelectionFiles.validName(original) && DatabaseSelectionFiles.validName(restored) && original != restored)
        val id = UUID.randomUUID().toString(); val directory = dir(id)
        check(!Files.isSymbolicLink(preservedRoot.toPath()) && (preservedRoot.isDirectory || preservedRoot.mkdirs()))
        check(directory.mkdir())
        val files = suffixes.map { source(original + it) }.filter { it.exists() }.map { file ->
            require(file.isFile); PreservedDatabaseFile(file.name, file.length(), digest(file, checkCancelled))
        }
        val receipt = DatabaseRecoveryReceipt(id, original, restored, revision, files)
        // User prompts/grants are private app data; never included in public logs or route metadata.
        write(File(directory, "previous-feature-state.json"), featureState.toByteArray(Charsets.UTF_8))
        save(receipt)
        return receipt
    }
    fun read(id: String): DatabaseRecoveryReceipt {
        val file = File(dir(id), "receipt.json"); require(file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length() in 1..32_768)
        return json.decodeFromString<DatabaseRecoveryReceipt>(file.readText(Charsets.UTF_8)).also(::validate)
    }
    fun saveQueuedInputs(id: String, text: String) = write(File(dir(id), "queued-inputs.json"), text.toByteArray(Charsets.UTF_8))
    /** Copy only this failure episode. Source snapshots remain immutable and are not claimed here. */
    fun attachSnapshots(id:String, snapshots:VolatileRecoveryFiles, scope:RecoveryDatabaseScope,
        checkCancelled:()->Unit = {}):List<String> {
        val receipt=read(id)
        require(receipt.original==scope.database && receipt.previousRevision==scope.revision)
        return snapshots.eligible(scope).map { expected->
            checkCancelled()
            val target=File(dir(id),"captured-${expected.id}.json")
            if(target.exists())check(target.isFile && !Files.isSymbolicLink(target.toPath()) && target.length()==expected.bytes && digest(target,checkCancelled)==expected.sha256)
            else {
                val partial=File(dir(id),"captured-${expected.id}.json.partial")
                check(!partial.exists()) { "An earlier partial capture is retained" }
                FileOutputStream(partial).use { snapshots.copyVerified(expected.id,it,checkCancelled);it.fd.sync() }
                Files.move(partial.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE);syncDirectory(dir(id))
            }
            write(File(dir(id),"captured-${expected.id}.receipt.json"),json.encodeToString(expected).toByteArray())
            expected.id
        }
    }
    fun ids():List<String> {
        check(!Files.isSymbolicLink(preservedRoot.toPath()))
        return preservedRoot.listFiles().orEmpty().filter{it.isDirectory && !Files.isSymbolicLink(it.toPath()) &&
            runCatching{UUID.fromString(it.name).toString()==it.name}.getOrDefault(false)}.map{it.name}.sorted()
    }
    /** Saved directory only: this path never falls back to the currently open database or closes it. */
    fun savedFiles(id:String):List<File> = dir(id).listFiles().orEmpty().filter { file->
        val dbName=file.name.removeSuffix("-wal").removeSuffix("-shm").removeSuffix("-journal")
        val known=file.name in setOf("receipt.json","previous-feature-state.json","queued-inputs.json") ||
            file.name.matches(Regex("captured-[a-f0-9-]{36}(?:\\.receipt)?\\.json(?:\\.partial)?")) || DatabaseSelectionFiles.validName(dbName)
        known && file.isFile && !Files.isSymbolicLink(file.toPath()) && file.canonicalFile.parentFile==dir(id).canonicalFile
    }.sortedBy{it.name}
    fun savedFile(id:String,name:String):File = savedFiles(id).singleOrNull{it.name==name}?:error("Retained file is unavailable")
    fun exportPreserved(id:String,output:OutputStream,checkCancelled:()->Unit = {}) {
        val files=savedFiles(id);require(files.isNotEmpty())
        val expected=runCatching{read(id)}.getOrNull()
        val observed=files.map{PreservedDatabaseFile(it.name,it.length(),digest(it,checkCancelled))}
        val manifest=buildJsonObject {
            put("version",1);put("kind","preserved-database-files");put("receipt_valid",expected!=null)
            putJsonArray("files") { observed.forEach{entry->add(buildJsonObject {
                put("name",entry.name);put("bytes",entry.bytes);put("sha256",entry.sha256)
                expected?.files?.find{it.name==entry.name}?.let{put("matches_original",it==entry)}
            })} }
            putJsonArray("not_in_saved_directory") { expected?.files?.filter{e->files.none{it.name==e.name}}?.forEach{add(it.name)} }
        }
        ZipOutputStream(output).use {zip->
            zip.putNextEntry(ZipEntry("preserved-export.json"));zip.write(manifest.toString().toByteArray());zip.closeEntry()
            for((index,file) in files.withIndex()) {
                checkCancelled();val entry=observed[index]
                zip.putNextEntry(ZipEntry(entry.name));copyStable(file,entry,zip,checkCancelled);zip.closeEntry()
            }
        }
    }
    private fun copyStable(file:File,expected:PreservedDatabaseFile,output:OutputStream,cancelled:()->Unit) {
        val sha=MessageDigest.getInstance("SHA-256");var count=0L
        file.inputStream().use{input->val buffer=ByteArray(65_536);while(true){cancelled();val n=input.read(buffer);if(n<0)break
            output.write(buffer,0,n);sha.update(buffer,0,n);count+=n}}
        check(count==expected.bytes && sha.digest().joinToString(""){"%02x".format(it)}==expected.sha256 &&
            file.length()==expected.bytes && digest(file,cancelled)==expected.sha256) { "Retained file changed during export" }
    }
    fun retire(receipt: DatabaseRecoveryReceipt, selected: DatabaseChoice, checkCancelled: () -> Unit = {}): DatabaseRecoveryReceipt {
        validate(receipt)
        check(selected.active == receipt.restored && selected.revision == receipt.previousRevision + 1 && selected.initialized)
        check(source(selected.active).isFile) { "The selected restored database is missing; originals were not moved" }
        val directory = dir(receipt.id)
        for (entry in receipt.files) {
            checkCancelled()
            val old = source(entry.name); val target = File(directory, entry.name)
            if (target.exists()) {
                check(target.isFile && target.length() == entry.bytes && digest(target, checkCancelled) == entry.sha256)
                // A second file at the old location is retained too; never overwrite or delete uncertain bytes.
                continue
            }
            check(old.isFile && old.length() == entry.bytes && digest(old, checkCancelled) == entry.sha256) { "Original database files changed; nothing was removed" }
            move(old, target); syncDirectory(databaseRoot); syncDirectory(directory)
        }
        return receipt.copy(retired = true).also(::save)
    }
    fun export(receipt: DatabaseRecoveryReceipt, output: OutputStream, checkCancelled: () -> Unit = {}) {
        validate(receipt)
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("receipt.json")); zip.write(json.encodeToString(receipt).toByteArray(Charsets.UTF_8)); zip.closeEntry()
            for (entry in receipt.files) {
                val saved = File(dir(receipt.id), entry.name)
                val file = if (saved.isFile) saved else source(entry.name)
                check(file.isFile && file.length() == entry.bytes && digest(file, checkCancelled) == entry.sha256)
                zip.putNextEntry(ZipEntry(entry.name))
                file.inputStream().use { input ->
                    val buffer = ByteArray(65_536)
                    while (true) { checkCancelled(); val count = input.read(buffer); if (count < 0) break; zip.write(buffer, 0, count) }
                }
                check(digest(file, checkCancelled) == entry.sha256) { "Database files changed during export" }
                zip.closeEntry()
            }
            for(file in savedFiles(receipt.id).filter { it.name=="previous-feature-state.json" || it.name=="queued-inputs.json" || it.name.startsWith("captured-") }) {
                val entry=PreservedDatabaseFile(file.name,file.length(),digest(file,checkCancelled))
                zip.putNextEntry(ZipEntry(file.name));copyStable(file,entry,zip,checkCancelled);zip.closeEntry()
            }
        }
    }
    private fun save(value: DatabaseRecoveryReceipt) {
        validate(value); write(File(dir(value.id), "receipt.json"), json.encodeToString(value).toByteArray(Charsets.UTF_8))
    }
    private fun write(target: File, bytes: ByteArray) {
        val partial = File(target.parentFile, "${target.name}-${UUID.randomUUID()}.partial")
        check(partial.createNewFile())
        try {
            FileOutputStream(partial).use { it.write(bytes); it.flush(); it.fd.sync() }
            Files.move(partial.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            syncDirectory(target.parentFile!!)
        } finally { partial.delete() }
    }
}
