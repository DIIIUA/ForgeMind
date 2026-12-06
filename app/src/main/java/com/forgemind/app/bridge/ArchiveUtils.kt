package com.forgemind.app.bridge

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Pure JVM ZIP helpers used by the agent's archive tools (internal workspace).
 * Kept free of Android dependencies so it is directly unit-testable.
 */
object ArchiveUtils {

    private const val MAX_EXTRACT_ENTRIES = 10_000
    private const val MAX_EXTRACT_BYTES = 512L * 1024 * 1024

    /**
     * Create a .zip archive at [outZip] containing [sources] (files and/or directories).
     * Entry names are relative to each source's parent directory, so a directory source
     * keeps its own name as the leading path segment (extracting recreates the folder).
     * Writes via a staging file and excludes [outZip] itself so archiving a directory
     * into an output path inside itself never loops infinitely or corrupts the archive.
     * Returns the number of regular files written into the archive.
     */
    fun createZip(sources: List<File>, outZip: File): Result<Int> = runCatching {
        require(sources.isNotEmpty()) { "No source files specified for archiving" }
        outZip.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val outCanon = outZip.canonicalFile
        val stageFile = File.createTempFile("forgemind_zip_", ".tmp")
        val stageCanon = stageFile.canonicalFile
        var count = 0
        try {
            ZipOutputStream(FileOutputStream(stageFile)).use { zip ->
                val seenEntries = HashSet<String>()
                sources.forEach { src ->
                    require(src.exists()) { "Not found: ${src.absolutePath}" }
                    val baseDir = src.parentFile ?: File(".")
                    val baseCanon = baseDir.canonicalFile
                    val files = if (src.isDirectory) {
                        src.walkTopDown().filter { it.isFile }.toList()
                    } else {
                        listOf(src)
                    }
                    files.forEach { f ->
                        val fCanon = f.canonicalFile
                        if (fCanon == outCanon || fCanon == stageCanon) return@forEach
                        val relPath = runCatching { fCanon.relativeTo(baseCanon).invariantSeparatorsPath }.getOrNull()
                            ?: return@forEach
                        if (!seenEntries.add(relPath)) return@forEach
                        zip.putNextEntry(ZipEntry(relPath))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                        count++
                    }
                }
            }
            if (outZip.exists()) outZip.delete()
            if (!stageFile.renameTo(outZip)) {
                stageFile.inputStream().use { input ->
                    FileOutputStream(outZip).use { output -> input.copyTo(output) }
                }
                stageFile.delete()
            }
        } catch (e: Throwable) {
            stageFile.delete()
            throw e
        }
        count
    }

    /**
     * Extract [zipFile] into [targetDir] (created if missing).
     * Protects against zip-slip and zip-bomb payloads: entries resolving outside [targetDir]
     * are skipped, and total entry count / expanded bytes are bounded.
     * Returns the number of extracted regular files.
     */
    fun extractZip(zipFile: File, targetDir: File): Result<Int> = runCatching {
        require(zipFile.exists()) { "Archive not found: ${zipFile.absolutePath}" }
        if (!targetDir.exists()) targetDir.mkdirs()
        val targetCanon = targetDir.canonicalFile
        var count = 0
        var totalEntries = 0
        var totalBytes = 0L
        val buffer = ByteArray(16 * 1024)
        ZipInputStream(zipFile.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                totalEntries++
                require(totalEntries <= MAX_EXTRACT_ENTRIES) { "Archive exceeds maximum entry count ($MAX_EXTRACT_ENTRIES)" }
                val name = entry.name
                val hasParentSegment = name.split('/', '\\').any { it == ".." }
                if (name.isBlank() || hasParentSegment) {
                    zip.closeEntry()
                    continue
                }
                val out = File(targetDir, name)
                if (out.canonicalPath != targetCanon.canonicalPath &&
                    !out.canonicalPath.startsWith(targetCanon.canonicalPath + File.separator)
                ) {
                    zip.closeEntry()
                    continue
                }
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.let { if (!it.exists()) it.mkdirs() }
                    FileOutputStream(out).use { output ->
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            totalBytes += n
                            require(totalBytes <= MAX_EXTRACT_BYTES) { "Archive exceeds maximum extracted size (512 MiB)" }
                            output.write(buffer, 0, n)
                        }
                    }
                    count++
                }
                zip.closeEntry()
            }
        }
        count
    }
}
