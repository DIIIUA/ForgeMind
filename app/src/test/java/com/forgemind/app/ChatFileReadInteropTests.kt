package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.model.WorkspaceEnvType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ChatFileReadInteropTests {
    private suspend fun fixture(block: suspend (WorkspaceManager, File) -> Unit) {
        val root = Files.createTempDirectory("fm-chat-read-interop").toFile()
        val files = File(root, "files").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        val context = object : ContextWrapper(null) {
            override fun getFilesDir() = files
            override fun getCacheDir() = cache
        }
        val dao = object : FileSnapshotDao {
            override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> = flowOf(emptyList())
            override suspend fun getRecentForSession(sessionId: String, limit: Int) = emptyList<FileSnapshotEntity>()
            override suspend fun getById(id: String): FileSnapshotEntity? = null
            override suspend fun upsert(snapshot: FileSnapshotEntity) {}
            override suspend fun markRestored(id: String) {}
        }
        try { block(WorkspaceManager(context, TermuxBridge(context), dao), files) }
        finally { root.deleteRecursively() }
    }

    @Test fun `absolute attachment can be read and sent without a shell copy`() = runBlocking {
        fixture { wm, _ ->
            val content = "Test prompt\nunchanged source".toByteArray()
            val source = File(wm.chatFilesDir, "prompt.txt").apply { writeBytes(content) }
            // The app supplies Android slash paths, including when host JVM tests run on Windows.
            val path = source.invariantSeparatorsPath
            assertArrayEquals(content, wm.readRawBytes(WorkspaceEnvType.INTERNAL, path).getOrThrow())
            assertTrue(wm.readFile(WorkspaceEnvType.INTERNAL, path).getOrThrow().contains("Test prompt"))
            val outgoing = wm.prepareAssistantOutgoingFile(WorkspaceEnvType.INTERNAL, path).getOrThrow()
            assertEquals("prompt.txt", outgoing.name)
            assertArrayEquals(content, File(outgoing.localPath).readBytes())
            assertNotEquals(source.canonicalPath, File(outgoing.localPath).canonicalPath)
            assertArrayEquals(content, source.readBytes())
        }
    }

    @Test fun `attachment reader does not expose sibling private paths or traversal`() = runBlocking {
        fixture { wm, files ->
            val private = File(files, "private.txt").apply { writeText("fixture only") }
            val sibling = File(files, "chat_files_extra/file.txt").apply { parentFile!!.mkdirs(); writeText("sibling") }
            val outside = File(wm.chatFilesDir, "../private.txt")
            for (path in listOf(private.absolutePath, sibling.absolutePath, outside.absolutePath, wm.chatFilesDir.absolutePath))
                assertTrue(path, wm.readRawBytes(WorkspaceEnvType.INTERNAL, path).isFailure)
            val project = wm.getInternalProjectDir()
            File(project, "note.txt").writeText("project contents")
            assertEquals("project contents", wm.readRawBytes(WorkspaceEnvType.INTERNAL, "note.txt").getOrThrow().decodeToString())
        }
    }

    @Test fun `editing attachment path fails before preview or write and preserves source`() = runBlocking {
        fixture { wm, _ ->
            val source = File(wm.chatFilesDir, "prompt.txt").apply { writeText("original") }
            for (dryRun in listOf(false, true)) {
                val result = wm.writeFile(WorkspaceEnvType.INTERNAL, source.absolutePath, "replacement", dryRun = dryRun)
                assertTrue(result.isFailure)
                assertTrue(result.exceptionOrNull()!!.message!!.contains("read-only"))
            }
            assertTrue(wm.appendFile(WorkspaceEnvType.INTERNAL, source.absolutePath, "suffix").isFailure)
            assertEquals("original", source.readText())
        }
    }

    @Test fun `attachment reads retain caller byte budget`() = runBlocking {
        fixture { wm, _ ->
            val source = File(wm.chatFilesDir, "large.bin").apply { writeBytes(ByteArray(100)) }
            assertTrue(wm.readRawBytes(WorkspaceEnvType.INTERNAL, source.absolutePath, maxBytes = 16).isFailure)
        }
    }
}
