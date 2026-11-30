package com.forgemind.app.data.recovery

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

@Serializable
data class DatabaseChoice(val version: Int = 1, val active: String = "forgemind.db", val revision: Long = 0,
    val initialized: Boolean = true, val previous: List<String> = emptyList())
@Serializable
data class DatabaseSelectionPlan(val source:DatabaseChoice?,val sourceFingerprint:String?,
    val selected:DatabaseChoice,val selectedFingerprint:String,val repair:Boolean=false) {
    fun validate()=DatabaseSelectionFiles.validatePlan(this)
}
@Serializable private data class ChoiceEnvelope(val payload: String, val sha256: String)
class DatabaseSelectionUnavailable : IllegalStateException("Database selection is missing or invalid; no empty database was created")

/** Atomic, checksummed routing only. Never stores or replaces database contents. Included with normal app files. */
class DatabaseSelectionFiles(private val stateRoot: File, private val databaseRoot: File,
    private val syncDirectory: (File) -> Unit,
    private val publish: (File, File) -> Unit = { from, to ->
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); Unit
    }) {
    private val json = choiceJson
    private val selection get() = File(stateRoot, "database-choice.json")
    companion object {
        const val DEFAULT = "forgemind.db"
        fun validName(name: String): Boolean = name == DEFAULT ||
            name.matches(Regex("forgemind-recovered-[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}\\.db"))
        fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        private val choiceJson=Json{encodeDefaults=true;ignoreUnknownKeys=false}
        private fun validChoice(value:DatabaseChoice):DatabaseChoice {
            require(value.version==1 && value.revision>=0 && validName(value.active))
            require(value.previous.size<=32 && value.previous.distinct().size==value.previous.size && value.previous.all(::validName))
            require(value.active !in value.previous);return value
        }
        private fun encodedChoice(value:DatabaseChoice):ByteArray {
            validChoice(value);val payload=choiceJson.encodeToString(value)
            return choiceJson.encodeToString(ChoiceEnvelope(payload,hash(payload.toByteArray(Charsets.UTF_8)))).toByteArray(Charsets.UTF_8)
        }
        internal fun validatePlan(plan:DatabaseSelectionPlan) {
            validChoice(plan.selected);plan.source?.let(::validChoice)
            require(plan.selected.initialized && plan.selected.active!=DEFAULT)
            require(plan.sourceFingerprint==null || plan.sourceFingerprint.matches(Regex("[a-f0-9]{64}")))
            require(plan.source==null || plan.sourceFingerprint!=null)
            require(plan.selectedFingerprint==hash(encodedChoice(plan.selected)))
            val source=plan.source
            if(!plan.repair)require(source!=null && source.active!=plan.selected.active)
            require(plan.selected.revision==(source?.let{Math.addExact(it.revision,1)}?:0L))
            if(source!=null)require(plan.selected.previous==(listOf(source.active)+source.previous).distinct().filter{it!=plan.selected.active}.take(32))
        }
    }
    fun database(name: String): File {
        require(validName(name)) { "Invalid database name" }
        return File(databaseRoot, name).also { check(it.canonicalFile.parentFile == databaseRoot.canonicalFile) }
    }
    private fun validate(value:DatabaseChoice)=validChoice(value)
    @Synchronized fun read(): DatabaseChoice {
        try {
            require(selection.isFile && selection.length() in 1..65_536)
            val bytes = selection.inputStream().use { input ->
                val buffer = ByteArray(65_537); var offset = 0
                while (offset < buffer.size) {
                    val count = input.read(buffer, offset, buffer.size - offset); if (count < 0) break
                    offset += count
                }
                require(offset <= 65_536); buffer.copyOf(offset)
            }
            val envelope = json.decodeFromString<ChoiceEnvelope>(bytes.toString(Charsets.UTF_8))
            require(envelope.sha256 == hash(envelope.payload.toByteArray(Charsets.UTF_8)))
            return validate(json.decodeFromString(envelope.payload))
        } catch (_: Exception) { throw DatabaseSelectionUnavailable() }
    }
    /** A legacy canonical DB is adopted; evidence of missing/ambiguous existing data never becomes a fresh install. */
    @Synchronized fun initialize(hasHistoryEvidence: Boolean): DatabaseChoice {
        if (selection.exists()) return read()
        if (File(stateRoot, "database-choice.previous.json").exists() ||
            databaseRoot.listFiles().orEmpty().any { it.name.startsWith("forgemind-recovered-") }) throw DatabaseSelectionUnavailable()
        val canonical = database(DEFAULT)
        val sidecars = listOf("-wal", "-shm", "-journal").any { File(databaseRoot, DEFAULT + it).exists() }
        if (!canonical.isFile && (hasHistoryEvidence || sidecars)) throw DatabaseSelectionUnavailable()
        return DatabaseChoice(initialized = canonical.isFile).also(::write)
    }
    @Synchronized fun markInitialized(expected: DatabaseChoice): DatabaseChoice {
        val current = read(); check(current == expected) { "Database selection changed during startup" }
        if (current.initialized) return current
        check(database(current.active).isFile)
        return current.copy(initialized = true).also(::write)
    }
    @Synchronized fun selectRestored(name:String,expectedRevision:Long,expectedFingerprint:String?=null):DatabaseChoice =
        publishPlan(planRestored(name,expectedRevision,expectedFingerprint))
    /** A read-only plan uses the exact same checked bytes as publication; no route or backup is written. */
    @Synchronized fun planRestored(name:String,expectedRevision:Long,expectedFingerprint:String?=null):DatabaseSelectionPlan {
        require(validName(name) && name!=DEFAULT)
        val current=read();check(current.revision==expectedRevision){"Database selection changed during recovery"}
        val fingerprint=rawFingerprint()
        if(expectedFingerprint!=null)check(fingerprint==expectedFingerprint){"Database selection changed during recovery"}
        check(name!=current.active && database(name).isFile)
        val selected=DatabaseChoice(active=name,revision=Math.addExact(current.revision,1),initialized=true,
            previous=(listOf(current.active)+current.previous).distinct().filter{it!=name}.take(32))
        return DatabaseSelectionPlan(current,fingerprint,selected,hash(encodedChoice(selected))).also{it.validate()}
    }
    /** A previously selected exact plan resumes without changing its revision or history again. */
    @Synchronized fun publishPlan(plan:DatabaseSelectionPlan):DatabaseChoice {
        plan.validate();check(database(plan.selected.active).isFile)
        val current=runCatching{read()}.getOrNull();val fingerprint=rawFingerprint()
        if(current==plan.selected && fingerprint==plan.selectedFingerprint){syncDirectory(stateRoot);return checkNotNull(current)}
        check(current==plan.source && fingerprint==plan.sourceFingerprint){"The source database selection changed"}
        write(plan.selected);check(rawFingerprint()==plan.selectedFingerprint)
        return plan.selected
    }
    fun rawFingerprint(): String? {
        if (!selection.exists()) return null
        require(selection.isFile)
        val digest = MessageDigest.getInstance("SHA-256")
        selection.inputStream().use { input ->
            val buffer = ByteArray(65_536)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    /** Only the explicit recovery workflow may repair a damaged route, after verifying a new database. */
    @Synchronized fun repairRestored(name:String,expectedFingerprint:String?):DatabaseChoice =
        publishPlan(planRepairRestored(name,expectedFingerprint))
    @Synchronized fun planRepairRestored(name:String,expectedFingerprint:String?):DatabaseSelectionPlan {
        require(validName(name) && name!=DEFAULT && database(name).isFile)
        check(rawFingerprint()==expectedFingerprint){"Database selection changed during recovery"}
        val old=runCatching{read()}.getOrNull()
        val previous=(old?.let{listOf(it.active)+it.previous}?:databaseRoot.listFiles().orEmpty()
            .filter{it.isFile && validName(it.name)}.map{it.name}).distinct().filter{it!=name}.take(32)
        val selected=DatabaseChoice(active=name,revision=old?.let{Math.addExact(it.revision,1)}?:0,previous=previous)
        return DatabaseSelectionPlan(old,expectedFingerprint,selected,hash(encodedChoice(selected)),repair=true).also{it.validate()}
    }
    private fun write(value: DatabaseChoice) {
        validate(value)
        check(!Files.isSymbolicLink(stateRoot.toPath()) && (stateRoot.isDirectory || stateRoot.mkdirs()))
        val bytes=encodedChoice(value)
        require(bytes.size <= 65_536)
        if (selection.isFile) {
            // Preserve the prior route for inspection; never silently fall back to an older route.
            atomicFrom(File(stateRoot, "database-choice.previous.json")) { output -> selection.inputStream().use { it.copyTo(output) } }
        }
        atomic(selection, bytes)
        check(read() == value)
    }
    private fun atomic(target: File, bytes: ByteArray) {
        atomicFrom(target) { it.write(bytes) }
    }
    private fun atomicFrom(target: File, write: (FileOutputStream) -> Unit) {
        val temporary = File(stateRoot, "choice-${UUID.randomUUID()}.partial")
        check(temporary.createNewFile())
        try {
            FileOutputStream(temporary).use { write(it); it.flush(); it.fd.sync() }
            publish(temporary, target); syncDirectory(stateRoot)
        } finally { temporary.delete() }
    }
}
