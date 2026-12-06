package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.bridge.ArchiveUtils
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.model.FileBrowserFilterEngine
import com.forgemind.app.data.model.FileTypeFilter
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.data.model.WorkspaceFileItem
import com.forgemind.app.ui.formatByteCount
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Feature7FilesAndEditorTests {

    private class MemorySnapshotDao : FileSnapshotDao {
        val rows = MutableStateFlow<List<FileSnapshotEntity>>(emptyList())
        override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> =
            rows.map { list -> list.filter { it.sessionId == sessionId } }
        override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> =
            rows.value.filter { it.sessionId == sessionId }.take(limit)
        override suspend fun getById(id: String): FileSnapshotEntity? =
            rows.value.firstOrNull { it.id == id }
        override suspend fun upsert(snapshot: FileSnapshotEntity) {
            rows.value = rows.value.filterNot { it.id == snapshot.id } + snapshot
        }
        override suspend fun markRestored(id: String) {
            rows.value = rows.value.map { if (it.id == id) it.copy(restored = true) else it }
        }
    }

    @Test
    fun `FileBrowserFilter classifies ts, Dockerfile and dot-env as CODE, not VIDEO`() {
        val tsFile = WorkspaceFileItem("index.ts", "src/index.ts", false, 120L, 1L, WorkspaceEnvType.INTERNAL)
        val dockerFile = WorkspaceFileItem("Dockerfile", "Dockerfile", false, 200L, 1L, WorkspaceEnvType.INTERNAL)
        val dockerProd = WorkspaceFileItem("Dockerfile.prod", "Dockerfile.prod", false, 200L, 1L, WorkspaceEnvType.INTERNAL)
        val envFile = WorkspaceFileItem(".env", ".env", false, 50L, 1L, WorkspaceEnvType.INTERNAL)
        val envLocal = WorkspaceFileItem(".env.local", ".env.local", false, 50L, 1L, WorkspaceEnvType.INTERNAL)
        val mp4File = WorkspaceFileItem("clip.mp4", "clip.mp4", false, 1000L, 1L, WorkspaceEnvType.INTERNAL)

        assertEquals(FileTypeFilter.CODE, FileBrowserFilterEngine.classifyType(tsFile))
        assertFalse(FileBrowserFilterEngine.isVideoFileName("index.ts"))
        assertEquals(FileTypeFilter.CODE, FileBrowserFilterEngine.classifyType(dockerFile))
        assertEquals(FileTypeFilter.CODE, FileBrowserFilterEngine.classifyType(dockerProd))
        assertEquals(FileTypeFilter.CODE, FileBrowserFilterEngine.classifyType(envFile))
        assertEquals(FileTypeFilter.CODE, FileBrowserFilterEngine.classifyType(envLocal))
        assertEquals(FileTypeFilter.VIDEO, FileBrowserFilterEngine.classifyType(mp4File))
    }

    @Test
    fun `ArchiveUtils createZip avoids self-inclusion and extractZip allows double-dot filenames while blocking traversal`() {
        val dir = Files.createTempDirectory("fm_f7_zip").toFile()
        try {
            File(dir, "hello.txt").writeText("hello")
            val outZipInsideSrc = File(dir, "self.zip")
            val count = ArchiveUtils.createZip(listOf(dir), outZipInsideSrc).getOrThrow()
            assertEquals(1, count)
            assertTrue(outZipInsideSrc.exists() && outZipInsideSrc.length() > 0)

            val trickyZip = File(dir, "tricky.zip")
            ZipOutputStream(FileOutputStream(trickyZip)).use { zos ->
                zos.putNextEntry(ZipEntry("safe/a..b.txt"))
                zos.write("valid-dots".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("../evil.txt"))
                zos.write("nope".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("sub/../../escape.txt"))
                zos.write("nope2".toByteArray())
                zos.closeEntry()
            }
            val extractDir = File(dir, "out")
            val extracted = ArchiveUtils.extractZip(trickyZip, extractDir).getOrThrow()
            assertEquals(1, extracted)
            assertTrue(File(extractDir, "safe/a..b.txt").exists())
            assertEquals("valid-dots", File(extractDir, "safe/a..b.txt").readText())
            assertFalse(File(dir, "evil.txt").exists())
            assertFalse(File(dir, "escape.txt").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `WorkspaceManager snapshot env encoding preserves sshServerId without changing enum resolution`() {
        val encodedExt = WorkspaceManager.encodeSnapshotEnv(WorkspaceEnvType.TERMUX_SSH, "external_vps")
        assertEquals("termux_ssh@external_vps", encodedExt)
        assertEquals(WorkspaceEnvType.TERMUX_SSH, WorkspaceEnvType.fromId(encodedExt))
        assertEquals(WorkspaceEnvType.TERMUX_SSH to "external_vps", WorkspaceManager.decodeSnapshotEnv(encodedExt))

        val encodedLocal = WorkspaceManager.encodeSnapshotEnv(WorkspaceEnvType.TERMUX_SSH, null)
        assertEquals("termux_ssh", encodedLocal)
        assertEquals(WorkspaceEnvType.TERMUX_SSH to null, WorkspaceManager.decodeSnapshotEnv(encodedLocal))

        val encodedInternal = WorkspaceManager.encodeSnapshotEnv(WorkspaceEnvType.INTERNAL, "ignored")
        assertEquals("internal", encodedInternal)
        assertEquals(WorkspaceEnvType.INTERNAL to null, WorkspaceManager.decodeSnapshotEnv(encodedInternal))
    }

    @Test
    fun `WorkspaceManager POSIX lexical normalization, SFTP glob escaping and upload filename sanitization work`() {
        assertEquals("/data/data/com.termux/files/home", WorkspaceManager.normalizePosixLexicalPath("/data/data/com.termux/files/home/sub/.."))
        assertEquals("/", WorkspaceManager.normalizePosixLexicalPath("/."))
        assertEquals("/", WorkspaceManager.normalizePosixLexicalPath("/a/b/../../.."))
        assertEquals("/home/user/a\\*b\\?c\\\\d.txt", WorkspaceManager.escapeSftpGlob("/home/user/a*b?c\\d.txt"))
        assertEquals("evil.txt", WorkspaceManager.sanitizeUploadFileName("../../evil.txt", "fallback"))
        assertEquals("secret.sh", WorkspaceManager.sanitizeUploadFileName("dir\\sub\\secret.sh", "fallback"))
        assertEquals("fallback", WorkspaceManager.sanitizeUploadFileName("..", "fallback"))
    }

    @Test
    fun `WorkspaceManager snapshot restore enforces session ownership and self-move alias guard prevents data loss`() = runTest {
        val dir = Files.createTempDirectory("fm_f7_wm").toFile()
        try {
            val ctx = object : ContextWrapper(null) {
                override fun getFilesDir(): File = dir
                override fun getCacheDir(): File = File(dir, "cache").apply { mkdirs() }
            }
            val dao = MemorySnapshotDao()
            val bridge = TermuxBridge(ctx)
            val wm = WorkspaceManager(ctx, bridge, dao)

            wm.writeFile(WorkspaceEnvType.INTERNAL, "notes.txt", "v1", sessionId = "s1", messageId = "m1", saveSnapshot = true).getOrThrow()
            val edit = wm.writeFile(WorkspaceEnvType.INTERNAL, "notes.txt", "v2", sessionId = "s1", messageId = "m2", saveSnapshot = true).getOrThrow()
            val snapId = edit.snapshotId!!

            // Wrong session must be rejected
            val wrongSession = wm.restoreSnapshot(snapId, requiredSessionId = "s2")
            assertTrue(wrongSession.isFailure)
            assertEquals("v2", wm.readRawBytes(WorkspaceEnvType.INTERNAL, "notes.txt").getOrThrow().toString(Charsets.UTF_8))

            // Matching session restores v1
            val rightSession = wm.restoreSnapshot(snapId, requiredSessionId = "s1")
            assertTrue(rightSession.isSuccess)
            assertEquals("v1", wm.readRawBytes(WorkspaceEnvType.INTERNAL, "notes.txt").getOrThrow().toString(Charsets.UTF_8))

            // Self-move alias (`./notes.txt` -> `notes.txt`) must fail without deleting file
            val selfMove = wm.transferFile(
                sourceEnv = WorkspaceEnvType.INTERNAL,
                sourcePath = "./notes.txt",
                targetEnv = WorkspaceEnvType.INTERNAL,
                targetPath = "notes.txt",
                move = true
            )
            assertTrue(selfMove.isFailure)
            assertTrue(wm.existsInEnv(WorkspaceEnvType.INTERNAL, "notes.txt"))
            assertEquals("v1", wm.readRawBytes(WorkspaceEnvType.INTERNAL, "notes.txt").getOrThrow().toString(Charsets.UTF_8))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `formatByteCount formats B, KB, MB and GB tiers cleanly`() {
        assertEquals("512 B", formatByteCount(512L))
        assertEquals("1.5 KB", formatByteCount(1536L))
        assertEquals("2.50 MB", formatByteCount((2.5 * 1024 * 1024).toLong()))
        assertEquals("2.00 GB", formatByteCount(2L * 1024 * 1024 * 1024))
    }
}
