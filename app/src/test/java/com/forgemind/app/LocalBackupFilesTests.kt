package com.forgemind.app

import com.forgemind.app.data.backup.LocalBackupFiles
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalBackupFilesTests {
    @get:Rule val folder = TemporaryFolder()
    private fun file(name: String, time: Long) = folder.root.resolve(name).apply { writeText("synthetic copy"); setLastModified(time) }

    @Test fun pruningLeavesOtherInstallationsPartialFilesAndUnrelatedDataAlone() {
        val files = LocalBackupFiles(folder.root, "owner")
        (1..5).forEach { file("forgemind-owner-$it.zip", it * 1000L) }
        val other = file("forgemind-other-1.zip", 1)
        val partial = file("forgemind-owner-6.zip.partial", 1)
        val unrelated = file("notes.txt", 1)
        val unknown = file("forgemind-owner-keep.note.zip", 1)
        files.prune(3, "forgemind-owner-5.zip")
        assertEquals(setOf("forgemind-owner-3.zip", "forgemind-owner-4.zip", "forgemind-owner-5.zip"), files.list().map { it.name }.toSet())
        assertTrue(other.exists() && partial.exists() && unrelated.exists() && unknown.exists())
    }

    @Test fun newestCopySurvivesClockRollback() {
        val files = LocalBackupFiles(folder.root, "owner")
        (1..4).forEach { file("forgemind-owner-$it.zip", it * 1000L) }
        val newest = file("forgemind-owner-new.zip", 1)
        files.prune(3, newest.name)
        assertTrue(newest.exists())
        assertEquals(3, files.list().size)
    }

    @Test fun unsafeOrForeignPathsCannotBeResolved() {
        val files = LocalBackupFiles(folder.root, "owner")
        for(name in listOf("../file.zip", "/absolute.zip", "forgemind-other-file.zip", "forgemind-owner-../file.zip")) {
            assertThrows(IllegalArgumentException::class.java) { files.resolve(name) }
        }
    }

    @Test fun invalidRetentionDoesNotDeleteAnything() {
        val files = LocalBackupFiles(folder.root, "owner")
        val copy = file("forgemind-owner-one.zip", 1)
        assertThrows(IllegalArgumentException::class.java) { files.prune(0, copy.name) }
        assertTrue(copy.exists())
        assertThrows(IllegalArgumentException::class.java) { files.prune(1, "forgemind-owner-absent.zip") }
        assertTrue(copy.exists())
    }
}
