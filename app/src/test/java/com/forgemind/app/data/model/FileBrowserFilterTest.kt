package com.forgemind.app.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class FileBrowserFilterTest {

    private val utc = TimeZone.getTimeZone("UTC")

    private fun utcMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance(utc).apply {
            set(year, month - 1, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun item(
        name: String,
        isDir: Boolean = false,
        size: Long = 0L,
        modified: Long = 0L,
        created: Long = modified
    ) = WorkspaceFileItem(
        name = name,
        path = name,
        isDirectory = isDir,
        sizeBytes = size,
        lastModified = modified,
        envType = WorkspaceEnvType.INTERNAL,
        createdAt = created
    )

    @Test
    fun sortByNameAndFoldersFirstToggle() {
        val list = listOf(
            item("zeta.txt", size = 100),
            item("alpha_dir", isDir = true),
            item("beta.kt", size = 200),
            item("omega_dir", isDir = true)
        )

        val defaultSorted = FileBrowserFilterEngine.apply(list, FileListFilterState())
        assertEquals(listOf("alpha_dir", "omega_dir", "beta.kt", "zeta.txt"), defaultSorted.map { it.name })

        val descending = FileBrowserFilterEngine.apply(
            list,
            FileListFilterState(sortField = FileSortField.NAME, ascending = false, foldersFirst = true)
        )
        assertEquals(listOf("omega_dir", "alpha_dir", "zeta.txt", "beta.kt"), descending.map { it.name })

        val mixedOrder = FileBrowserFilterEngine.apply(
            list,
            FileListFilterState(sortField = FileSortField.NAME, ascending = true, foldersFirst = false)
        )
        assertEquals(listOf("alpha_dir", "beta.kt", "omega_dir", "zeta.txt"), mixedOrder.map { it.name })
    }

    @Test
    fun sortByModifiedAndCreatedDatesDifferCorrectly() {
        val t1 = utcMillis(2026, 11, 1, 10, 0)
        val t2 = utcMillis(2026, 11, 10, 12, 30)
        val t3 = utcMillis(2026, 11, 22, 18, 45)
        val list = listOf(
            // Created earliest, modified latest
            item("edited_old.md", size = 50, modified = t3, created = t1),
            // Created latest, modified mid
            item("brand_new.pdf", size = 50, modified = t2, created = t3),
            // Created mid, modified earliest (with createdAt fallback test via 0L)
            item("legacy.txt", size = 50, modified = t1, created = 0L)
        )

        val modState = FileListFilterState().withSortField(FileSortField.MODIFIED_AT)
        assertFalse(modState.ascending)
        assertEquals(
            listOf("edited_old.md", "brand_new.pdf", "legacy.txt"),
            FileBrowserFilterEngine.apply(list, modState).map { it.name }
        )

        val createdState = FileListFilterState().withSortField(FileSortField.CREATED_AT)
        assertFalse(createdState.ascending)
        assertEquals(
            listOf("brand_new.pdf", "edited_old.md", "legacy.txt"),
            FileBrowserFilterEngine.apply(list, createdState).map { it.name }
        )

        // Flip direction on second tap
        val createdAsc = createdState.withSortField(FileSortField.CREATED_AT)
        assertTrue(createdAsc.ascending)
        assertEquals(
            listOf("edited_old.md", "legacy.txt", "brand_new.pdf"),
            FileBrowserFilterEngine.apply(list, createdAsc).map { it.name }
        )
    }

    @Test
    fun sortBySizeAndType() {
        val list = listOf(
            item("movie.mp4", size = 50_000_000L),
            item("note.md", size = 1_024L),
            item("archive.zip", size = 5_000_000L),
            item("app.apk", size = 12_000_000L)
        )

        val bySize = FileBrowserFilterEngine.apply(
            list,
            FileListFilterState().withSortField(FileSortField.SIZE)
        )
        assertEquals(listOf("movie.mp4", "app.apk", "archive.zip", "note.md"), bySize.map { it.name })

        val byType = FileBrowserFilterEngine.apply(
            list,
            FileListFilterState().withSortField(FileSortField.TYPE)
        )
        assertEquals(listOf("app.apk", "note.md", "movie.mp4", "archive.zip"), byType.map { it.name })
    }

    @Test
    fun filterByAllFileTypesAndSearchQuery() {
        val list = listOf(
            item("docs_dir", isDir = true),
            item("report.pdf", size = 100),
            item("photo.JPG", size = 100),
            item("clip.mp4", size = 100),
            item("song.flac", size = 100),
            item("Main.kt", size = 100),
            item("backup.tar.gz", size = 100)
        )

        assertEquals(listOf("docs_dir"), FileBrowserFilterEngine.apply(list, FileListFilterState(typeFilter = FileTypeFilter.FOLDERS)).map { it.name })
        assertEquals(listOf("report.pdf"), FileBrowserFilterEngine.apply(list, FileListFilterState(typeFilter = FileTypeFilter.DOCUMENTS)).map { it.name })
        assertEquals(listOf("photo.JPG"), FileBrowserFilterEngine.apply(list, FileListFilterState(typeFilter = FileTypeFilter.IMAGES)).map { it.name })
        assertEquals(listOf("clip.mp4"), FileBrowserFilterEngine.apply(list, FileListFilterState(typeFilter = FileTypeFilter.VIDEO)).map { it.name })
        assertEquals(listOf("song.flac"), FileBrowserFilterEngine.apply(list, FileListFilterState(typeFilter = FileTypeFilter.AUDIO)).map { it.name })
        assertEquals(listOf("Main.kt"), FileBrowserFilterEngine.apply(list, FileListFilterState(typeFilter = FileTypeFilter.CODE)).map { it.name })
        assertEquals(listOf("backup.tar.gz"), FileBrowserFilterEngine.apply(list, FileListFilterState(typeFilter = FileTypeFilter.ARCHIVES)).map { it.name })

        assertEquals(listOf("photo.JPG"), FileBrowserFilterEngine.apply(list, FileListFilterState(query = "PHO")).map { it.name })
    }

    @Test
    fun filterByTimeAndDateRangesAndSize() {
        val now = utcMillis(2026, 11, 22, 20, 0)
        val thirtyMinAgo = utcMillis(2026, 11, 22, 19, 30)
        val morningToday = utcMillis(2026, 11, 22, 8, 0)
        val threeDaysAgo = utcMillis(2026, 11, 19, 15, 0)
        val twentyDaysAgo = utcMillis(2026, 11, 2, 12, 0)
        val twoMonthsAgo = utcMillis(2026, 9, 15, 12, 0)

        val list = listOf(
            item("fresh.png", size = 200_000L, modified = thirtyMinAgo),
            item("today.pdf", size = 5_000_000L, modified = morningToday),
            item("week.mp4", size = 35_000_000L, modified = threeDaysAgo),
            item("month.zip", size = 2_000_000L, modified = twentyDaysAgo),
            item("old.txt", size = 500L, modified = twoMonthsAgo),
            item("folder_recent", isDir = true, modified = thirtyMinAgo)
        )

        assertEquals(
            listOf("folder_recent", "fresh.png"),
            FileBrowserFilterEngine.apply(list, FileListFilterState(dateFilter = FileDateFilter.LAST_HOUR), nowMs = now, timeZone = utc).map { it.name }
        )
        assertEquals(
            listOf("folder_recent", "fresh.png", "today.pdf"),
            FileBrowserFilterEngine.apply(list, FileListFilterState(dateFilter = FileDateFilter.TODAY), nowMs = now, timeZone = utc).map { it.name }
        )
        assertEquals(
            listOf("folder_recent", "fresh.png", "today.pdf", "week.mp4"),
            FileBrowserFilterEngine.apply(list, FileListFilterState(dateFilter = FileDateFilter.LAST_7_DAYS), nowMs = now, timeZone = utc).map { it.name }
        )
        assertEquals(
            listOf("folder_recent", "fresh.png", "month.zip", "today.pdf", "week.mp4"),
            FileBrowserFilterEngine.apply(list, FileListFilterState(dateFilter = FileDateFilter.LAST_30_DAYS), nowMs = now, timeZone = utc).map { it.name }
        )

        // Size filters exclude directories cleanly
        assertEquals(
            listOf("fresh.png", "old.txt"),
            FileBrowserFilterEngine.apply(list, FileListFilterState(sizeFilter = FileSizeFilter.UNDER_1MB), nowMs = now, timeZone = utc).map { it.name }
        )
        assertEquals(
            listOf("month.zip", "today.pdf"),
            FileBrowserFilterEngine.apply(list, FileListFilterState(sizeFilter = FileSizeFilter.FROM_1_TO_20MB), nowMs = now, timeZone = utc).map { it.name }
        )
        assertEquals(
            listOf("week.mp4"),
            FileBrowserFilterEngine.apply(list, FileListFilterState(sizeFilter = FileSizeFilter.OVER_20MB), nowMs = now, timeZone = utc).map { it.name }
        )
    }

    @Test
    fun formatTimestampAndFilterCountReset() {
        val now = utcMillis(2026, 11, 22, 21, 55)
        val sameYear = utcMillis(2026, 11, 22, 9, 7)
        val prevYear = utcMillis(2025, 4, 5, 14, 30)

        assertEquals("", FileBrowserFilterEngine.formatTimestamp(0L, nowMs = now, locale = Locale.US, timeZone = utc))
        assertEquals("22.11 09:07", FileBrowserFilterEngine.formatTimestamp(sameYear, nowMs = now, locale = Locale.US, timeZone = utc))
        assertEquals("05.04.25 14:30", FileBrowserFilterEngine.formatTimestamp(prevYear, nowMs = now, locale = Locale.US, timeZone = utc))

        val state = FileListFilterState(
            query = "abc",
            sortField = FileSortField.SIZE,
            ascending = false,
            typeFilter = FileTypeFilter.VIDEO,
            dateFilter = FileDateFilter.TODAY,
            sizeFilter = FileSizeFilter.OVER_20MB
        )
        assertEquals(3, state.activeFilterCount())
        assertTrue(state.hasAnyFiltering())

        val cleared = state.clearFiltersOnly()
        assertEquals(0, cleared.activeFilterCount())
        assertFalse(cleared.hasAnyFiltering())
        assertEquals(FileSortField.SIZE, cleared.sortField)
        assertFalse(cleared.ascending)
    }
}
