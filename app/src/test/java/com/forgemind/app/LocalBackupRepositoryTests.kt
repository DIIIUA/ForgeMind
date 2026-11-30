package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.backup.*
import com.forgemind.app.data.db.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipOutputStream

class LocalBackupRepositoryTests {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = File(temp.root, "persistent")
    private val staging get() = File(temp.root, "cache")
    private fun bundle(text: String = "answer") = ChatArchiveBundle(exportedAt = 0,
        sessions = listOf(ChatSessionEntity("s", "chat", createdAt = 0, updatedAt = 0)),
        messages = listOf(ChatMessageEntity("m", "s", 0, "ASSISTANT", text, "reasoning🧠", createdAt = 0)))
    private fun write(output: OutputStream, value: ChatArchiveBundle): ArchiveImportStats {
        ZipOutputStream(output).use { zip -> ArchiveZipCodec.Writer(zip).apply { manifest(value); finish() } }
        return ArchiveImportStats(value.folders.size, value.sessions.size, value.messages.size, 0)
    }
    private fun repository(value: ChatArchiveBundle = bundle(), sync: (File) -> Unit = {},
        producer: suspend (OutputStream) -> ArchiveImportStats = { write(it, value) },
        move: (File, File) -> Unit = { from, to -> Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE); Unit },
        id: () -> String = { java.util.UUID.randomUUID().toString() }) =
        LocalBackupRepository(root, "owner", producer, sync, now = { 1234L }, newId = id, publish = move)
    private fun hashes() = root.listFiles().orEmpty().filter { it.extension == "zip" }
        .associate { it.name to ArchivePreviewReader.hash(it) }

    @Test fun completeUnicodeTextReasoningAndToolMetadataSurviveDiskAndRestoreStaging() = runBlocking {
        val original = bundle("Привет🚀世界\u0000".repeat(40_000) + "ANSWER_END").let { source ->
            source.copy(messages = source.messages.map { it.copy(thinking = "Думаю🧠".repeat(40_000) + "THINKING_END",
                toolCardsJson = "[{\"arguments\":\"long original arguments\"}]", toolCallsJson = "[{\"id\":\"original\"}]") })
        }
        val repo = repository(original); val snapshot = repo.create()
        assertEquals(original, snapshot.file.inputStream().use(ArchivePreviewReader::inspectDetailed).bundle)
        assertEquals(ArchivePreviewReader.hash(snapshot.file), snapshot.sha256)
        assertFalse(snapshot.incomplete)
        val staged = repo.stage(snapshot.file.name, staging)
        assertEquals(original, staged.inputStream().use(ArchivePreviewReader::inspectDetailed).bundle)
        staged.delete(); assertTrue(snapshot.file.isFile)
    }
    @Test fun publicationAndDirectoryBarrierPrecedeRetention() = runBlocking {
        val repo = repository(); repeat(3) { repo.create() }
        val old = hashes(); val observed = mutableListOf<Int>()
        val next = repository(sync = { observed += hashes().size; if (observed.size == 1) assertTrue(hashes().keys.containsAll(old.keys)) }).create()
        assertEquals(listOf(4, 3), observed)
        assertEquals(3, hashes().size); assertTrue(next.file.isFile)
    }
    @Test fun failedExportKeepsAllPreviousCopiesAndRemovesOnlyItsOwnPartial() = runBlocking {
        val repo = repository(); repeat(3) { repo.create() }; val before = hashes()
        val foreign = File(root, "forgemind-owner-old.zip.partial").apply { writeText("not this invocation") }
        val failure = runCatching { repository(producer = { it.write("partial".toByteArray()); throw IOException("synthetic full disk") }).create() }.exceptionOrNull()
        assertTrue(failure is IOException); assertEquals(before, hashes()); assertTrue(foreign.exists())
        assertEquals(listOf(foreign.name), root.listFiles()!!.filter { it.name.endsWith(".partial") }.map { it.name })
    }
    @Test fun invalidZipCannotBePublishedOrEvictValidCopies() = runBlocking {
        repository().create(); val before = hashes()
        assertTrue(runCatching { repository(producer = { it.write("not a ZIP".toByteArray()); ArchiveImportStats(0, 1, 1, 0) }).create() }.isFailure)
        assertEquals(before, hashes())
    }
    @Test fun failedAtomicMoveDoesNotRotateTheHistory() = runBlocking {
        repeat(3) { repository().create() }; val before = hashes()
        val error = runCatching { repository(move = { _, _ -> throw IOException("synthetic rename failure") }).create() }.exceptionOrNull()
        assertTrue(error is IOException); assertEquals(before, hashes())
        assertTrue(root.listFiles()!!.none { it.name.endsWith(".partial") })
    }
    @Test fun failedDirectorySyncLeavesEarlierCopiesUntouched() = runBlocking {
        repeat(3) { repository().create() }; val before = hashes()
        assertTrue(runCatching { repository(sync = { throw IOException("synthetic fsync failure") }).create() }.isFailure)
        assertTrue(hashes().entries.containsAll(before.entries)); assertEquals(4, hashes().size)
    }
    @Test fun strictIncompleteExportNeverReplacesAnEarlierGoodCopy() = runBlocking {
        repository().create(); val before = hashes()
        val incomplete = bundle().copy(missingAttachments = listOf(MissingArchiveAttachment("m", "a", "missing")))
        val error = runCatching { repository(incomplete).create() }.exceptionOrNull()
        assertTrue(error is IncompleteLocalSnapshot); assertEquals(before, hashes())
    }
    @Test fun explicitIncompleteCloudSnapshotCannotPruneEarlierGoodCopies() = runBlocking {
        repeat(3) { repository().create() }; val before = hashes()
        val snapshot = repository(producer = { write(it, bundle()).copy(warnings = listOf("synthetic missing source")) })
            .create(allowIncomplete = true)
        assertTrue(snapshot.incomplete); assertTrue(hashes().entries.containsAll(before.entries)); assertEquals(4, hashes().size)
    }
    @Test fun emptyAutomaticResetCannotEvictHistory() = runBlocking {
        repeat(3) { repository().create() }; val before = hashes()
        assertTrue(runCatching { repository(ChatArchiveBundle(exportedAt = 0)).create() }.exceptionOrNull() is EmptyLocalSnapshot)
        assertEquals(before, hashes())
    }
    @Test fun explicitEmptySnapshotPreservesEarlierDataToo() = runBlocking {
        repeat(3) { repository().create() }; val before = hashes()
        val copy = repository(ChatArchiveBundle(exportedAt = 0)).create(allowEmpty = true)
        assertFalse(copy.hasUserData); assertTrue(hashes().entries.containsAll(before.entries))
    }
    @Test fun savedFolderWithoutChatsStillCountsAsUserData() = runBlocking {
        val value = ChatArchiveBundle(exportedAt = 0, folders = listOf(ChatFolderEntity("f", "kept folder")))
        assertTrue(repository(value).create().hasUserData)
    }
    @Test fun cancellationDuringExportKeepsThePreviousVersion() = runBlocking {
        repository().create(); val before = hashes(); val started = CompletableDeferred<Unit>()
        val repo = repository(producer = { it.write("partial".toByteArray()); started.complete(Unit); awaitCancellation() })
        val job = launch { repo.create() }; started.await(); job.cancelAndJoin()
        assertEquals(before, hashes()); assertFalse(repo.busy.value)
        assertTrue(root.listFiles()!!.none { it.name.endsWith(".partial") })
    }
    @Test fun cancellationAfterPublicationDoesNotDeleteTheCommittedCopy() = runBlocking {
        val published = CompletableDeferred<LocalBackupSnapshot>(); val repo = repository()
        val job = launch { repo.withSnapshot { published.complete(it); awaitCancellation() } }
        val snapshot = published.await(); job.cancelAndJoin()
        assertTrue(snapshot.file.isFile); assertFalse(repo.busy.value)
    }
    @Test fun activeCloudReadPinsItsFileUntilTheLeaseEnds() = runBlocking {
        val repo = repository(); val started = CompletableDeferred<LocalBackupSnapshot>(); val release = CompletableDeferred<Unit>()
        val upload = launch { repo.withSnapshot { snapshot -> started.complete(snapshot); release.await(); assertTrue(snapshot.file.isFile) } }
        val snapshot = started.await(); val next = async { repo.create() }
        yield(); assertFalse(next.isCompleted); assertTrue(snapshot.file.exists())
        release.complete(Unit); upload.join(); next.await(); assertFalse(repo.busy.value)
    }
    @Test fun simultaneousManualAndAutomaticWritersAreSerialized() = runBlocking {
        val active = AtomicInteger(); val peak = AtomicInteger()
        val repo = repository(producer = { output ->
            val count = active.incrementAndGet(); peak.updateAndGet { maxOf(it, count) }
            try { delay(5); write(output, bundle()) } finally { active.decrementAndGet() }
        })
        coroutineScope { (1..6).map { async { repo.create() } }.awaitAll() }
        assertEquals(1, peak.get()); assertEquals(3, repo.copies.value.size)
    }
    @Test fun corruptStagedRestoreNeverMutatesTheStoredArchiveOrOtherCopies() = runBlocking {
        val repo = repository(); val snapshot = repo.create(); snapshot.file.appendText("trailing")
        // Corrupt bytes inside the ZIP, not merely tolerated trailing data.
        val bytes = snapshot.file.readBytes(); bytes[0] = 0; snapshot.file.writeBytes(bytes); val before = hashes()
        assertTrue(runCatching { repo.stage(snapshot.file.name, staging) }.isFailure)
        assertEquals(before, hashes()); assertTrue(staging.listFiles().orEmpty().isEmpty())
    }
    @Test fun anotherInstallationAndUnrelatedPartialFilesAreNeverRotated() = runBlocking {
        val repo = repository(); repo.refresh()
        val other = File(root, "forgemind-other-1.zip").apply { writeText("other installation") }
        val note = File(root, "notes.txt").apply { writeText("unrelated") }
        repeat(5) { repo.create() }
        assertEquals(3, repo.copies.value.size); assertTrue(other.exists() && note.exists())
    }
    @Test fun aCollidingNameNeverOverwritesTheExistingBackup() = runBlocking {
        val repo = repository(id = { "same" }); val snapshot = repo.create(); val digest = ArchivePreviewReader.hash(snapshot.file)
        assertTrue(runCatching { repo.create() }.isFailure)
        assertEquals(digest, ArchivePreviewReader.hash(snapshot.file))
    }
    @Test fun pathTraversalCannotChooseAnExternalRestoreSource() = runBlocking {
        repository().create(); val repo = repository()
        for (name in listOf("../outside.zip", "/absolute.zip", "forgemind-other-1.zip")) {
            assertTrue(runCatching { repo.stage(name, staging) }.isFailure)
        }
    }
    @Test fun aPreviouslyVerifiedCopyRemainsReadableAfterAReaderFailure() = runBlocking {
        val repo = repository(); val snapshot = repo.create()
        assertTrue(runCatching { repo.withSnapshot { throw IOException("synthetic cloud failure") } }.isFailure)
        assertTrue(snapshot.file.isFile)
        assertEquals(bundle(), snapshot.file.inputStream().use(ArchivePreviewReader::inspectDetailed).bundle)
    }
}
