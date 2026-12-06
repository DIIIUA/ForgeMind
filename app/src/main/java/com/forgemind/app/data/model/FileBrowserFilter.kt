package com.forgemind.app.data.model

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Explicit source / media categories available from the '+' picker in Chat and Files.
 */
enum class AttachmentPickSource {
    DOCUMENT,
    IMAGE,
    VIDEO,
    CAMERA_PHOTO,
    CAMERA_VIDEO,
    FOLDER,
    NETWORK_DRIVE
}

enum class FileSortField(val defaultAscending: Boolean) {
    NAME(defaultAscending = true),
    MODIFIED_AT(defaultAscending = false),
    CREATED_AT(defaultAscending = false),
    SIZE(defaultAscending = false),
    TYPE(defaultAscending = true)
}

enum class FileTypeFilter {
    ALL,
    FOLDERS,
    DOCUMENTS,
    IMAGES,
    VIDEO,
    AUDIO,
    CODE,
    ARCHIVES
}

enum class FileDateFilter {
    ALL,
    LAST_HOUR,
    TODAY,
    LAST_7_DAYS,
    LAST_30_DAYS
}

enum class FileSizeFilter {
    ALL,
    UNDER_1MB,
    FROM_1_TO_20MB,
    OVER_20MB
}

data class FileListFilterState(
    val query: String = "",
    val sortField: FileSortField = FileSortField.NAME,
    val ascending: Boolean = true,
    val foldersFirst: Boolean = true,
    val typeFilter: FileTypeFilter = FileTypeFilter.ALL,
    val dateFilter: FileDateFilter = FileDateFilter.ALL,
    val sizeFilter: FileSizeFilter = FileSizeFilter.ALL
) {
    fun withSortField(field: FileSortField): FileListFilterState =
        if (sortField == field) {
            copy(ascending = !ascending)
        } else {
            copy(sortField = field, ascending = field.defaultAscending)
        }

    fun toggleDirection(): FileListFilterState = copy(ascending = !ascending)

    fun activeFilterCount(): Int {
        var count = 0
        if (typeFilter != FileTypeFilter.ALL) count++
        if (dateFilter != FileDateFilter.ALL) count++
        if (sizeFilter != FileSizeFilter.ALL) count++
        return count
    }

    fun hasAnyFiltering(): Boolean = query.isNotBlank() || activeFilterCount() > 0

    fun clearFiltersOnly(): FileListFilterState = copy(
        query = "",
        typeFilter = FileTypeFilter.ALL,
        dateFilter = FileDateFilter.ALL,
        sizeFilter = FileSizeFilter.ALL
    )
}

object FileBrowserFilterEngine {
    private const val ONE_HOUR_MS = 60L * 60L * 1000L
    private const val ONE_DAY_MS = 24L * ONE_HOUR_MS
    private const val ONE_MIB = 1024L * 1024L
    private const val TWENTY_MIB = 20L * ONE_MIB

    private val DOCUMENT_EXT = setOf(
        "pdf", "doc", "docx", "odt", "rtf", "txt", "md", "markdown",
        "xls", "xlsx", "ods", "csv", "tsv", "ppt", "pptx", "odp",
        "epub", "fb2", "djvu", "pages", "numbers", "key", "log"
    )
    private val IMAGE_EXT = setOf(
        "png", "jpg", "jpeg", "webp", "gif", "bmp", "svg", "heic", "heif", "ico", "tiff", "tif", "avif", "dng", "raw"
    )
    private val VIDEO_EXT = setOf(
        "mp4", "mkv", "mov", "webm", "avi", "3gp", "m4v", "wmv", "flv", "m2ts", "mpeg", "mpg"
    )
    private val AUDIO_EXT = setOf(
        "mp3", "wav", "ogg", "m4a", "flac", "aac", "opus", "wma", "amr", "aiff", "mid", "midi"
    )
    private val CODE_EXT = setOf(
        "kt", "kts", "java", "py", "js", "jsx", "mjs", "cjs", "ts", "tsx",
        "c", "h", "cpp", "hpp", "cc", "cs", "go", "rs", "rb", "php", "swift", "dart",
        "html", "htm", "css", "scss", "less", "xml", "json", "yaml", "yml", "toml",
        "sql", "sh", "bash", "zsh", "ps1", "bat", "cmd", "gradle", "properties", "ini", "conf", "env", "dockerfile"
    )
    private val ARCHIVE_EXT = setOf(
        "zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "apk", "apks", "aab", "jar", "war", "iso", "zst"
    )

    fun extensionOf(name: String): String {
        val trimmed = name.trim()
        val dot = trimmed.lastIndexOf('.')
        if (dot <= 0 || dot >= trimmed.lastIndex) return ""
        return trimmed.substring(dot + 1).lowercase(Locale.ROOT)
    }

    fun classifyType(item: WorkspaceFileItem): FileTypeFilter {
        if (item.isDirectory) return FileTypeFilter.FOLDERS
        val lowerName = item.name.trim().lowercase(Locale.ROOT)
        if (lowerName == "dockerfile" || lowerName.startsWith("dockerfile.") ||
            lowerName == ".env" || lowerName.startsWith(".env.")
        ) {
            return FileTypeFilter.CODE
        }
        val ext = extensionOf(item.name)
        return when {
            ext in CODE_EXT -> FileTypeFilter.CODE
            ext in IMAGE_EXT -> FileTypeFilter.IMAGES
            ext in VIDEO_EXT -> FileTypeFilter.VIDEO
            ext in AUDIO_EXT -> FileTypeFilter.AUDIO
            ext in ARCHIVE_EXT -> FileTypeFilter.ARCHIVES
            ext in DOCUMENT_EXT -> FileTypeFilter.DOCUMENTS
            else -> FileTypeFilter.ALL
        }
    }

    fun isVideoFileName(name: String): Boolean = extensionOf(name) in VIDEO_EXT

    fun effectiveTimestamp(item: WorkspaceFileItem, sortField: FileSortField): Long =
        when (sortField) {
            FileSortField.CREATED_AT -> if (item.createdAt > 0L) item.createdAt else item.lastModified
            else -> if (item.lastModified > 0L) item.lastModified else item.createdAt
        }

    fun apply(
        items: List<WorkspaceFileItem>,
        state: FileListFilterState,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<WorkspaceFileItem> {
        val query = state.query.trim()
        val dateThresholdMs = when (state.dateFilter) {
            FileDateFilter.ALL -> null
            FileDateFilter.LAST_HOUR -> nowMs - ONE_HOUR_MS
            FileDateFilter.TODAY -> startOfDayMillis(nowMs, timeZone)
            FileDateFilter.LAST_7_DAYS -> nowMs - 7L * ONE_DAY_MS
            FileDateFilter.LAST_30_DAYS -> nowMs - 30L * ONE_DAY_MS
        }

        val filtered = items.filter { item ->
            if (query.isNotEmpty() && !item.name.contains(query, ignoreCase = true)) {
                return@filter false
            }
            if (state.typeFilter != FileTypeFilter.ALL) {
                val matched = when (state.typeFilter) {
                    FileTypeFilter.FOLDERS -> item.isDirectory
                    else -> !item.isDirectory && classifyType(item) == state.typeFilter
                }
                if (!matched) return@filter false
            }
            if (dateThresholdMs != null) {
                val ts = effectiveTimestamp(item, state.sortField)
                if (ts <= 0L || ts < dateThresholdMs) return@filter false
            }
            if (state.sizeFilter != FileSizeFilter.ALL) {
                if (item.isDirectory) return@filter false
                val sizeOk = when (state.sizeFilter) {
                    FileSizeFilter.ALL -> true
                    FileSizeFilter.UNDER_1MB -> item.sizeBytes < ONE_MIB
                    FileSizeFilter.FROM_1_TO_20MB -> item.sizeBytes in ONE_MIB..TWENTY_MIB
                    FileSizeFilter.OVER_20MB -> item.sizeBytes > TWENTY_MIB
                }
                if (!sizeOk) return@filter false
            }
            true
        }

        val fieldComparator = Comparator<WorkspaceFileItem> { a, b ->
            val cmp = when (state.sortField) {
                FileSortField.NAME -> a.name.lowercase(Locale.ROOT).compareTo(b.name.lowercase(Locale.ROOT))
                FileSortField.MODIFIED_AT -> a.lastModified.compareTo(b.lastModified)
                FileSortField.CREATED_AT -> effectiveTimestamp(a, FileSortField.CREATED_AT)
                    .compareTo(effectiveTimestamp(b, FileSortField.CREATED_AT))
                FileSortField.SIZE -> a.sizeBytes.compareTo(b.sizeBytes)
                FileSortField.TYPE -> {
                    val extA = if (a.isDirectory) "" else extensionOf(a.name)
                    val extB = if (b.isDirectory) "" else extensionOf(b.name)
                    extA.compareTo(extB)
                }
            }
            val directed = if (state.ascending) cmp else -cmp
            if (directed != 0) directed else a.name.lowercase(Locale.ROOT).compareTo(b.name.lowercase(Locale.ROOT))
        }

        val finalComparator = if (state.foldersFirst) {
            Comparator<WorkspaceFileItem> { a, b ->
                val dirCmp = b.isDirectory.compareTo(a.isDirectory)
                if (dirCmp != 0) dirCmp else fieldComparator.compare(a, b)
            }
        } else {
            fieldComparator
        }

        return filtered.sortedWith(finalComparator)
    }

    fun formatTimestamp(
        millis: Long,
        nowMs: Long = System.currentTimeMillis(),
        locale: Locale = Locale.getDefault(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        if (millis <= 0L) return ""
        val nowCal = Calendar.getInstance(timeZone, locale).apply { timeInMillis = nowMs }
        val itemCal = Calendar.getInstance(timeZone, locale).apply { timeInMillis = millis }
        val pattern = if (nowCal.get(Calendar.YEAR) == itemCal.get(Calendar.YEAR)) {
            "dd.MM HH:mm"
        } else {
            "dd.MM.yy HH:mm"
        }
        return SimpleDateFormat(pattern, locale).apply { this.timeZone = timeZone }.format(Date(millis))
    }

    private fun startOfDayMillis(nowMs: Long, timeZone: TimeZone): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }
}
