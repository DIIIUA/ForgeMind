package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.TermuxPackageInventoryManager
import com.forgemind.app.bridge.TermuxPackageRawCapture
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class TermuxPackageInventoryTests {

    private class EmptySnapshotDao : FileSnapshotDao {
        private val flow = MutableStateFlow<List<FileSnapshotEntity>>(emptyList())
        override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> = flow
        override suspend fun getById(id: String): FileSnapshotEntity? = null
        override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> = emptyList()
        override suspend fun upsert(snapshot: FileSnapshotEntity) = Unit
        override suspend fun markRestored(id: String) = Unit
    }

    private fun makeWorkspace(dir: File): Pair<WorkspaceManager, TermuxBridge> {
        val ctx = object : ContextWrapper(null) {
            override fun getFilesDir(): File = dir
            override fun getApplicationContext() = this
        }
        val bridge = TermuxBridge(ctx)
        val wm = WorkspaceManager(ctx, bridge, EmptySnapshotDao())
        return wm to bridge
    }

    @Test
    fun `parses dpkg, pip, npm, and bin sections and writes fresh snapshot to _temp termux_packages txt`() = runTest {
        val dir = Files.createTempDirectory("forgemind_termux_pkg_test").toFile()
        try {
            val (wm, bridge) = makeWorkspace(dir)
            val nowMs = AtomicLong(1_795_788_000_000L)
            val calls = AtomicInteger(0)

            val sampleStdout = """
                ===SECTION:META===
                prefix=/data/data/com.termux/files/usr
                home=/data/data/com.termux/files/home
                uid=10311
                arch=aarch64
                ===SECTION:APT===
                WARNING: apt does not have a stable CLI interface
                bash	5.2.37
                curl	8.12.1
                python	3.12.8
                ===SECTION:PIP===
                fastapi==0.115.6
                requests==2.32.3
                ===SECTION:NPM===
                typescript
                ===SECTION:BIN===
                bash
                curl
                python3
                python3
            """.trimIndent()

            val mgr = TermuxPackageInventoryManager(
                workspaceManager = wm,
                termuxBridge = bridge,
                clockMs = { nowMs.get() },
                commandRunner = {
                    calls.incrementAndGet()
                    TermuxPackageRawCapture(route = "termux_bridge", stdout = sampleStdout)
                }
            )

            val snap1 = mgr.refresh(reason = "app_launch", force = true)
            assertTrue(snap1.ok)
            assertEquals("termux_bridge", snap1.route)
            assertEquals(3, snap1.aptCount)
            assertEquals(2, snap1.pipCount)
            assertEquals(1, snap1.npmCount)
            assertEquals(3, snap1.binCount)
            assertEquals(1, calls.get())

            val file = wm.termuxPackagesFile()
            assertTrue(file.isFile)
            assertEquals(WorkspaceManager.TEMP_TERMUX_PACKAGES_REL, snap1.relativePath)
            val content = file.readText()
            assertTrue(content.contains("python\t3.12.8"))
            assertTrue(content.contains("fastapi==0.115.6"))
            assertTrue(content.contains("typescript"))
            assertTrue(content.contains("counts: apt=3, pip=2, npm=1, bin=3"))
            assertFalse(content.contains("WARNING:"))

            // Within 15s cooldown with force=false -> reuses snapshot without re-polling Termux
            nowMs.addAndGet(5_000L)
            val snap2 = mgr.refresh(reason = "periodic", force = false)
            assertEquals(1, calls.get())
            assertEquals(snap1.updatedAtMs, snap2.updatedAtMs)

            // With force=true -> polls Termux immediately even within cooldown
            nowMs.addAndGet(1_000L)
            val snap3 = mgr.refresh(reason = "termux_setup", force = true)
            assertEquals(2, calls.get())
            assertEquals("termux_setup", snap3.reason)
            assertTrue(mgr.formatStatusLine().contains("apt=3, pip=2, npm=1, bin=3"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `preserves last valid snapshot file when Termux is temporarily unavailable`() = runTest {
        val dir = Files.createTempDirectory("forgemind_termux_pkg_fallback").toFile()
        try {
            val (wm, bridge) = makeWorkspace(dir)
            var available = false
            val mgr = TermuxPackageInventoryManager(
                workspaceManager = wm,
                termuxBridge = bridge,
                commandRunner = {
                    if (!available) null
                    else TermuxPackageRawCapture(
                        route = "termux_ssh:default_termux",
                        stdout = "===SECTION:APT===\ngit\t2.47.0\n"
                    )
                }
            )

            // First launch with Termux offline creates an explanatory marker file
            val offlineSnap = mgr.refresh(reason = "app_launch", force = true)
            assertFalse(offlineSnap.ok)
            val file = wm.termuxPackagesFile()
            assertTrue(file.isFile)
            assertTrue(file.readText().contains("status: unavailable"))

            // Termux connects -> writes real package list
            available = true
            val onlineSnap = mgr.refresh(reason = "termux_setup", force = true)
            assertTrue(onlineSnap.ok)
            assertEquals(1, onlineSnap.aptCount)
            assertTrue(file.readText().contains("git\t2.47.0"))

            // Termux goes offline again -> keeps last valid package list intact on disk!
            available = false
            val afterOffline = mgr.refresh(reason = "connection_refresh", force = true)
            assertFalse(afterOffline.ok)
            assertTrue(file.readText().contains("git\t2.47.0"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `throttles repeated retries after failure via error cooldown and uses fast non-blocking script`() = runTest {
        val dir = Files.createTempDirectory("forgemind_termux_pkg_cooldown").toFile()
        try {
            val (wm, bridge) = makeWorkspace(dir)
            val nowMs = AtomicLong(1_795_788_000_000L)
            val calls = AtomicInteger(0)
            val mgr = TermuxPackageInventoryManager(
                workspaceManager = wm,
                termuxBridge = bridge,
                clockMs = { nowMs.get() },
                commandRunner = {
                    calls.incrementAndGet()
                    TermuxPackageRawCapture(route = "termux_bridge", stdout = "", error = "Read timed out", exitCode = -1)
                }
            )

            // First attempt fails
            val r1 = mgr.refresh(reason = "app_launch", force = false)
            assertFalse(r1.ok)
            assertEquals(1, calls.get())

            // Retry 20s later (inside 90s error cooldown) with force=false must NOT hammer the bridge
            nowMs.addAndGet(20_000L)
            val r2 = mgr.refresh(reason = "connection_refresh", force = false)
            assertFalse(r2.ok)
            assertEquals(1, calls.get())

            // After 90s error cooldown elapses, automatic retry is allowed again
            nowMs.addAndGet(TermuxPackageInventoryManager.ERROR_COOLDOWN_MS)
            mgr.refresh(reason = "connection_refresh", force = false)
            assertEquals(2, calls.get())

            // Fast script uses importlib.metadata + node_modules instead of slow npm list -g / pip list
            assertTrue(TermuxPackageInventoryManager.COLLECT_SCRIPT.contains("importlib.metadata"))
            assertTrue(TermuxPackageInventoryManager.COLLECT_SCRIPT.contains("node_modules"))
            assertFalse(TermuxPackageInventoryManager.COLLECT_SCRIPT.contains("npm list -g"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
