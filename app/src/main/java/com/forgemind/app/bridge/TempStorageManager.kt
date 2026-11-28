package com.forgemind.app.bridge

import android.content.Context
import java.io.File
import java.util.Locale

enum class TempStorageCategory {
    BROWSER,
    SCRAPED,
    IMAGES,
    DOWNLOADS_EXPORTS,
    APP_CACHE,
    ORPHAN_CHAT_FILES
}

data class TempCategoryStats(
    val category: TempStorageCategory,
    val pathDisplay: String,
    val fileCount: Int,
    val sizeBytes: Long
)

data class TempStorageReport(
    val tempRootAbsolutePath: String,
    val tempRootRelativePath: String,
    val categories: List<TempCategoryStats>,
    val totalFiles: Int,
    val totalBytes: Long
)

data class TempCleanupResult(
    val deletedFiles: Int,
    val freedBytes: Long,
    val skippedReferencedFiles: Int = 0
)

/**
 * Unified inventory and safe cleanup of ForgeMind's temporary files:
 * - Visible workspace folder `internal/_temp/` (`browser/`, `scraped/`, `images/`, `downloads/`, `exports/`)
 * - App cache (`cacheDir`: TTS/STT temp audio, document previews, tmux logs, WebView cache)
 * - Unreferenced (orphaned) temporary blobs inside `filesDir/chat_files/` (never deletes files
 *   still referenced by any saved chat message).
 */
class TempStorageManager(
    private val context: Context,
    private val workspaceManager: WorkspaceManager
) {
    fun inspect(
        referencedAttachmentPaths: Set<String> = emptySet(),
        internalProject: String = "default"
    ): TempStorageReport {
        val normalizedRefs = normalizePaths(referencedAttachmentPaths)
        val tempRoot = workspaceManager.tempRootDir(internalProject)
        val browserDir = workspaceManager.tempBrowserDir(internalProject)
        val scrapedDir = workspaceManager.tempScrapedDir(internalProject)
        val imagesDir = workspaceManager.tempImagesDir(internalProject)
        val downloadsDir = workspaceManager.tempDownloadsDir(internalProject)
        val exportsDir = workspaceManager.tempExportsDir(internalProject)
        val cacheDir = context.cacheDir
        val chatFilesDir = workspaceManager.chatFilesDir

        val browserStats = scanDirs(listOf(browserDir))
        val scrapedStats = scanDirs(listOf(scrapedDir))
        val imagesStats = scanDirs(listOf(imagesDir))
        val downloadsExportsStats = scanDirs(listOf(downloadsDir, exportsDir))
        val cacheStats = scanDirs(listOfNotNull(cacheDir))
        val orphanStats = scanOrphanChatFiles(chatFilesDir, normalizedRefs)

        val categories = listOf(
            TempCategoryStats(
                category = TempStorageCategory.BROWSER,
                pathDisplay = "${WorkspaceManager.TEMP_BROWSER_REL}/",
                fileCount = browserStats.first,
                sizeBytes = browserStats.second
            ),
            TempCategoryStats(
                category = TempStorageCategory.SCRAPED,
                pathDisplay = "${WorkspaceManager.TEMP_SCRAPED_REL}/",
                fileCount = scrapedStats.first,
                sizeBytes = scrapedStats.second
            ),
            TempCategoryStats(
                category = TempStorageCategory.IMAGES,
                pathDisplay = "${WorkspaceManager.TEMP_IMAGES_REL}/",
                fileCount = imagesStats.first,
                sizeBytes = imagesStats.second
            ),
            TempCategoryStats(
                category = TempStorageCategory.DOWNLOADS_EXPORTS,
                pathDisplay = "${WorkspaceManager.TEMP_DOWNLOADS_REL}/, ${WorkspaceManager.TEMP_EXPORTS_REL}/",
                fileCount = downloadsExportsStats.first,
                sizeBytes = downloadsExportsStats.second
            ),
            TempCategoryStats(
                category = TempStorageCategory.APP_CACHE,
                pathDisplay = cacheDir?.name ?: "cache",
                fileCount = cacheStats.first,
                sizeBytes = cacheStats.second
            ),
            TempCategoryStats(
                category = TempStorageCategory.ORPHAN_CHAT_FILES,
                pathDisplay = "chat_files/",
                fileCount = orphanStats.first,
                sizeBytes = orphanStats.second
            )
        )

        return TempStorageReport(
            tempRootAbsolutePath = tempRoot.absolutePath,
            tempRootRelativePath = "${WorkspaceManager.TEMP_ROOT_REL}/",
            categories = categories,
            totalFiles = categories.sumOf { it.fileCount },
            totalBytes = categories.sumOf { it.sizeBytes }
        )
    }

    fun clearCategory(
        category: TempStorageCategory,
        referencedAttachmentPaths: Set<String> = emptySet(),
        internalProject: String = "default"
    ): TempCleanupResult {
        val normalizedRefs = normalizePaths(referencedAttachmentPaths)
        return when (category) {
            TempStorageCategory.BROWSER -> clearDirContents(workspaceManager.tempBrowserDir(internalProject))
            TempStorageCategory.SCRAPED -> clearDirContents(workspaceManager.tempScrapedDir(internalProject))
            TempStorageCategory.IMAGES -> clearDirContents(workspaceManager.tempImagesDir(internalProject))
            TempStorageCategory.DOWNLOADS_EXPORTS -> {
                val r1 = clearDirContents(workspaceManager.tempDownloadsDir(internalProject))
                val r2 = clearDirContents(workspaceManager.tempExportsDir(internalProject))
                TempCleanupResult(
                    deletedFiles = r1.deletedFiles + r2.deletedFiles,
                    freedBytes = r1.freedBytes + r2.freedBytes
                )
            }
            TempStorageCategory.APP_CACHE -> {
                val dir = context.cacheDir ?: return TempCleanupResult(0, 0L)
                clearDirContents(dir)
            }
            TempStorageCategory.ORPHAN_CHAT_FILES -> {
                clearOrphanChatFiles(workspaceManager.chatFilesDir, normalizedRefs)
            }
        }
    }

    fun clearAll(
        referencedAttachmentPaths: Set<String> = emptySet(),
        internalProject: String = "default"
    ): TempCleanupResult {
        var totalDeleted = 0
        var totalFreed = 0L
        var totalSkipped = 0
        for (cat in TempStorageCategory.entries) {
            val r = clearCategory(cat, referencedAttachmentPaths, internalProject)
            totalDeleted += r.deletedFiles
            totalFreed += r.freedBytes
            totalSkipped += r.skippedReferencedFiles
        }
        return TempCleanupResult(totalDeleted, totalFreed, totalSkipped)
    }

    private fun normalizePaths(paths: Set<String>): Set<String> =
        paths.mapNotNull { raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) null
            else runCatching { File(trimmed).canonicalPath }.getOrElse { File(trimmed).absolutePath }
        }.toSet()

    private fun scanDirs(dirs: List<File>): Pair<Int, Long> {
        var count = 0
        var bytes = 0L
        for (dir in dirs) {
            if (!dir.exists()) continue
            dir.walkTopDown().forEach { f ->
                if (f.isFile) {
                    count++
                    bytes += f.length().coerceAtLeast(0L)
                }
            }
        }
        return count to bytes
    }

    private fun isSafeOrphanChatFile(file: File, normalizedRefs: Set<String>): Boolean {
        val canon = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        if (canon in normalizedRefs) return false
        return true
    }

    private fun scanOrphanChatFiles(chatFilesDir: File, normalizedRefs: Set<String>): Pair<Int, Long> {
        if (!chatFilesDir.exists()) return 0 to 0L
        var count = 0
        var bytes = 0L
        chatFilesDir.walkTopDown().forEach { f ->
            if (f.isFile && isSafeOrphanChatFile(f, normalizedRefs)) {
                count++
                bytes += f.length().coerceAtLeast(0L)
            }
        }
        return count to bytes
    }

    private fun clearOrphanChatFiles(chatFilesDir: File, normalizedRefs: Set<String>): TempCleanupResult {
        if (!chatFilesDir.exists()) return TempCleanupResult(0, 0L)
        var deleted = 0
        var freed = 0L
        var skipped = 0
        chatFilesDir.walkBottomUp().forEach { f ->
            if (f == chatFilesDir) return@forEach
            if (f.isFile) {
                if (isSafeOrphanChatFile(f, normalizedRefs)) {
                    val len = f.length().coerceAtLeast(0L)
                    if (runCatching { f.delete() }.getOrDefault(false)) {
                        deleted++
                        freed += len
                    }
                } else {
                    skipped++
                }
            } else if (f.isDirectory) {
                val children = f.listFiles()
                if (children != null && children.isEmpty()) {
                    runCatching { f.delete() }
                }
            }
        }
        return TempCleanupResult(deleted, freed, skipped)
    }

    private fun clearDirContents(dir: File): TempCleanupResult {
        if (!dir.exists()) {
            dir.mkdirs()
            return TempCleanupResult(0, 0L)
        }
        var deleted = 0
        var freed = 0L
        dir.walkBottomUp().forEach { f ->
            if (f == dir) return@forEach
            if (f.isFile) {
                val len = f.length().coerceAtLeast(0L)
                if (runCatching { f.delete() }.getOrDefault(false)) {
                    deleted++
                    freed += len
                }
            } else if (f.isDirectory) {
                runCatching { f.delete() }
            }
        }
        dir.mkdirs()
        return TempCleanupResult(deleted, freed)
    }

    companion object {
        fun formatBytes(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe < 1024L -> "$safe B"
                safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
                safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f MB", safe / (1024.0 * 1024.0))
                else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
            }
        }
    }
}
