package com.forgemind.app.data.backup

import com.forgemind.app.data.archive.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

data class LocalBackupSnapshot(val file: File, val stats: ArchiveImportStats, val sha256: String,
    val hasUserData: Boolean, val incomplete: Boolean)
class EmptyLocalSnapshot : Exception("Нет данных для автоматической копии")
class IncompleteLocalSnapshot : Exception("Копия неполна: предыдущие копии сохранены")

/** One owner and lock for local checkpoints, cloud uploads and restore staging. Never stores credentials. */
class LocalBackupRepository(
    private val root: File,
    private val installationId: String,
    private val export: suspend (OutputStream) -> ArchiveImportStats,
    private val syncDirectory: (File) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val publish: (File, File) -> Unit = { partial, target ->
        Files.move(partial.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE); Unit
    }
) {
    private val mutex = Mutex()
    private val files = LocalBackupFiles(root, installationId)
    private val copiesState = MutableStateFlow<List<LocalBackupCopy>>(emptyList())
    val copies = copiesState.asStateFlow()
    private val busyState = MutableStateFlow(false)
    val busy = busyState.asStateFlow()
    companion object { const val KEEP_LOCAL = 3 }

    private fun prepareRoot() {
        check(!Files.isSymbolicLink(root.toPath()) && (root.isDirectory || root.mkdirs())) { "Недоступна папка резервных копий" }
    }
    fun refresh() { prepareRoot(); copiesState.value = files.list() }

    suspend fun create(allowIncomplete: Boolean = false, allowEmpty: Boolean = false): LocalBackupSnapshot =
        withSnapshot(allowIncomplete, allowEmpty) { it }

    /** Keep the file pinned while the cloud transport reads it; retention cannot unlink an active upload. */
    suspend fun <T> withSnapshot(allowIncomplete: Boolean = false, allowEmpty: Boolean = false,
        beforeCreate: () -> Unit = {}, onFailure: (Throwable) -> Unit = {},
        use: suspend (LocalBackupSnapshot) -> T): T = mutex.withLock {
        busyState.value = true
        try { beforeCreate(); use(createLocked(allowIncomplete, allowEmpty)) }
        catch (failure: Throwable) {
            try { onFailure(failure) } catch (reportFailure: Throwable) { failure.addSuppressed(reportFailure) }
            throw failure
        }
        finally { busyState.value = false }
    }

    private suspend fun createLocked(allowIncomplete: Boolean, allowEmpty: Boolean): LocalBackupSnapshot {
        prepareRoot()
        val id = newId(); require(id.matches(Regex("[A-Za-z0-9_-]+")))
        val name = "forgemind-$installationId-${now().coerceAtLeast(0)}-$id.zip"
        val target = files.resolve(name)
        check(!target.exists()) { "Резервная копия уже существует" }
        val partial = File(root, "$name.partial")
        check(partial.createNewFile()) { "Временная копия уже существует" }
        val context = currentCoroutineContext()
        try {
            lateinit var stats: ArchiveImportStats
            FileOutputStream(partial).use { file ->
                var bytes = 0L
                val stream = object : FilterOutputStream(file) {
                    override fun write(value: Int) { write(byteArrayOf(value.toByte()), 0, 1) }
                    override fun write(buffer: ByteArray, offset: Int, length: Int) {
                        context.ensureActive()
                        require(length >= 0 && bytes <= ArchivePreviewReader.MAX_COMPRESSED - length) { "Копия превышает поддерживаемый размер импорта" }
                        out.write(buffer, offset, length); bytes += length
                    }
                    // The ZIP writer closes its stream; retain the descriptor for the durability barrier.
                    override fun close() { flush() }
                }
                stats = export(stream)
                stream.flush(); context.ensureActive(); file.fd.sync()
            }
            require(partial.length() in 1..ArchivePreviewReader.MAX_COMPRESSED) { "Некорректный размер копии" }
            val inspection = partial.inputStream().use { ArchivePreviewReader.inspectSummary(it) { context.ensureActive() } }
            check(inspection.integrityVerified) { "Не удалось проверить целостность копии" }
            val incomplete = stats.warnings.isNotEmpty() || inspection.missingAttachments > 0 || inspection.missingKnowledgeSources > 0
            if (!allowIncomplete && incomplete) throw IncompleteLocalSnapshot()
            val hasData = inspection.hasUserData
            if (!allowEmpty && !hasData) throw EmptyLocalSnapshot()
            val digest = ArchivePreviewReader.hash(partial)
            context.ensureActive()
            // No suspension between publication, directory fsync and retention. A failed publication never prunes.
            publish(partial, target)
            syncDirectory(root)
            // An empty reset or an incomplete manual cloud export cannot evict the last good data.
            if (!incomplete && hasData) { files.prune(KEEP_LOCAL, name); syncDirectory(root) }
            copiesState.value = files.list()
            return LocalBackupSnapshot(target, stats, digest, hasData, incomplete)
        } finally {
            partial.delete() // Only this invocation's uncommitted file; never any previous copy.
            copiesState.value = files.list()
        }
    }

    suspend fun stage(name: String, stagingRoot: File): File = mutex.withLock {
        val original = files.resolve(name)
        require(original.isFile && original.length() in 1..ArchivePreviewReader.MAX_COMPRESSED)
        check(stagingRoot.isDirectory || stagingRoot.mkdirs())
        val staged = File.createTempFile("local-backup-restore-", ".zip", stagingRoot)
        val context = currentCoroutineContext()
        try {
            original.inputStream().use { input -> staged.outputStream().use { output ->
                val buffer = ByteArray(65_536); var total = 0L
                while (true) {
                    context.ensureActive()
                    val count = input.read(buffer); if (count < 0) break
                    total += count; require(total <= ArchivePreviewReader.MAX_COMPRESSED)
                    output.write(buffer, 0, count)
                }
            } }
            check(staged.inputStream().use { ArchivePreviewReader.inspectSummary(it) { context.ensureActive() } }.integrityVerified)
            staged
        } catch (failure: Throwable) { staged.delete(); throw failure }
    }
}
