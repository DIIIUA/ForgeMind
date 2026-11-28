package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.agent.codemode.*
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.*
import com.forgemind.app.data.model.*
import com.forgemind.app.license.*
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.setup.TermuxHelperSetup
import com.forgemind.app.web.AgentBrowserController
import com.forgemind.app.web.WebScraperEngine
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockWebServer
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.Assert.*
import org.junit.Test

class EditionAccessTests {
    private class MemoryStorage : LicenseTokenStorage {
        var saved: String? = null
        override fun getToken() = saved
        override fun setToken(token: String?) { this.saved = token }
    }
    private class Servers : McpServerDao {
        val rows = MutableStateFlow<List<McpServerEntity>>(emptyList())
        override fun observeAll(): Flow<List<McpServerEntity>> = rows
        override suspend fun getAll() = rows.value
        override suspend fun getEnabled() = rows.value.filter { it.enabled }
        override suspend fun getById(id: String) = rows.value.firstOrNull { it.id == id }
        override suspend fun upsert(server: McpServerEntity) { rows.value = rows.value.filterNot { it.id == server.id } + server }
        override suspend fun deleteById(id: String) { rows.value = rows.value.filterNot { it.id == id } }
    }
    private class Snapshots : FileSnapshotDao {
        override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> = flowOf(emptyList())
        override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> = emptyList()
        override suspend fun getById(id: String): FileSnapshotEntity? = null
        override suspend fun upsert(snapshot: FileSnapshotEntity) = Unit
        override suspend fun markRestored(id: String) = Unit
    }
    private fun context(dir: File) = object : ContextWrapper(null) { override fun getFilesDir() = dir }

    @Test fun `demo bounds every capacity but full builds do not require a license`() {
        val demo = EditionAccessPolicy(true)
        val full = EditionAccessPolicy(false)
        for (c in WorkspaceCapacity.entries) {
            demo.requireCapacity(c, c.demoLimit - 1)
            assertTrue(runCatching { demo.requireCapacity(c, c.demoLimit) }.exceptionOrNull() is EditionLimitException)
            full.requireCapacity(c, c.demoLimit + 100)
        }
        assertFalse(full.isLimited)
        assertTrue(demo.isLimited)
        assertTrue(runCatching { demo.requireCapacity(WorkspaceCapacity.TERMINALS, -1) }.isFailure)
    }

    @Test fun `partial verified grants unlock only their own capacity`() {
        val policy = EditionAccessPolicy(true) { it == "browser_tabs" }
        assertEquals(Int.MAX_VALUE, policy.limit(WorkspaceCapacity.BROWSER_TABS))
        assertEquals(1, policy.limit(WorkspaceCapacity.TERMINALS))
        assertTrue(policy.isLimited)
    }

    @Test fun `capacity reservations prevent concurrent callers taking the last slot and release on failure`() {
        val gate = CapacityAdmission(EditionAccessPolicy(true), WorkspaceCapacity.TERMINALS) { 0 }
        val held = ConcurrentLinkedQueue<AutoCloseable>()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val futures = (1..2).map { pool.submit(Callable {
                start.await()
                runCatching { held.add(gate.reserve()); true }.getOrDefault(false)
            }) }
            start.countDown()
            assertEquals(1, futures.count { it.get() })
            held.forEach { it.close(); it.close() }
            gate.reserve().use { }
            runCatching { gate.reserve().use { error("allocation failed") } }
            gate.reserve().use { }
        } finally { held.forEach { it.close() }; pool.shutdownNow() }
    }

    @Test fun `replacement retains capacity across remote work and permits replacing grandfathered work`() {
        var occupied = 2
        val gate = CapacityAdmission(EditionAccessPolicy(true), WorkspaceCapacity.TERMINALS) { occupied }
        gate.reserveReplacement { occupied == 2 }.use {
            occupied = 0 // UI clients close while the replacement RPC is in flight.
            assertTrue(runCatching { gate.reserve() }.exceptionOrNull() is EditionLimitException)
            occupied = 1 // The replacement publishes its client before releasing the reservation.
        }
        assertTrue(runCatching { gate.reserve() }.exceptionOrNull() is EditionLimitException)
        occupied = 0
        gate.reserve().use { }
    }

    @Test fun `closed original workspace cannot authorize a replacement or remote side effects`() {
        val gate = CapacityAdmission(EditionAccessPolicy(true), WorkspaceCapacity.TERMINALS) { 1 }
        var calls = 0
        assertTrue(runCatching { gate.reserveReplacement { false }.use { calls++ } }.isFailure)
        assertEquals(0, calls)
        assertTrue(runCatching { gate.reserve().use { calls++ } }.exceptionOrNull() is EditionLimitException)
        assertEquals(0, calls)
    }

    @Test fun `signed activation unlocks in place while expiry preserves existing browser work`() {
        val privateKey = Ed25519PrivateKeyParameters(SecureRandom())
        val publicKey = Base64.getUrlEncoder().withoutPadding().encodeToString(privateKey.generatePublicKey().encoded)
        var now = 1000L
        val storage = MemoryStorage()
        val manager = LicenseManager(storage, LicenseVerifier(mapOf("qa" to publicKey)), clockEpochSeconds = { now })
        val policy = EditionAccessPolicy(true, manager::hasFeature)
        val dir = Files.createTempDirectory("fm-edition-unlock").toFile()
        try {
            val browser = AgentBrowserController(context(dir), policy)
            browser.createOrSelectTab("second", initialUrl = "https://example.test/keep")
            assertTrue(runCatching { browser.createOrSelectTab("third") }.exceptionOrNull() is EditionLimitException)
            val payload = """{"v":1,"kid":"qa","id":"qa-activation","email":"qa@example.test","product":"forgemind","sku":"alpha","seats":3,"features":["*"],"iat":900,"exp":1010}"""
            val mid = Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray())
            val signer = Ed25519Signer().apply { init(true, privateKey); update(mid.toByteArray(), 0, mid.length) }
            val token = "SF1.$mid.${Base64.getUrlEncoder().withoutPadding().encodeToString(signer.generateSignature())}"
            assertTrue(manager.activate(token) is LicenseVerificationResult.Valid)
            assertFalse(policy.isLimited)
            assertTrue(manager.activate("SF1.bad.bad") is LicenseVerificationResult.Invalid)
            assertEquals(token, storage.saved)
            browser.createOrSelectTab("third")
            val beforeExpiry = browser.agentTabs.value
            now = 1010
            assertTrue(runCatching { browser.createOrSelectTab("fourth") }.exceptionOrNull() is EditionLimitException)
            assertEquals(beforeExpiry, browser.agentTabs.value)
            assertTrue(browser.switchAgentTab("second"))
            assertEquals(LicenseStatus.EXPIRED, manager.state.value.status)
        } finally { dir.deleteRecursively() }
    }

    @Test fun `browser denial keeps tabs intact and closing a tab makes room`() {
        val dir = Files.createTempDirectory("fm-demo-browser").toFile()
        try {
            val browser = AgentBrowserController(context(dir), EditionAccessPolicy(true))
            browser.createOrSelectTab("second")
            val before = browser.agentTabs.value
            assertTrue(runCatching { browser.createOrSelectTab("third") }.isFailure)
            assertEquals(before, browser.agentTabs.value)
            browser.closeAgentTab("second").getOrThrow()
            assertEquals("third", browser.createOrSelectTab("third"))
            browser.createOrSelectUserTab("user_second")
            assertTrue(runCatching { browser.createOrSelectUserTab("user_third") }.isFailure)
        } finally { dir.deleteRecursively() }
    }

    @Test fun `native tool and Code Mode dispatch share browser capacity admission`() = runTest {
        val dir = Files.createTempDirectory("fm-demo-tool-entry").toFile()
        try {
            val ctx = context(dir)
            val policy = EditionAccessPolicy(true)
            val browser = AgentBrowserController(ctx, policy)
            browser.createOrSelectTab("second")
            val bridge = TermuxBridge(ctx)
            val runtime = object : CodeModeJsRuntime {
                override suspend fun execute(code: String, serverSlugs: Map<String,String>, timeoutMs: Long, maxCalls: Int, dispatcher: CodeModeHostDispatcher): CodeModeRunResult {
                    val out = dispatcher.dispatch("tools.browser_agent_tabs", """{"action":"new","tab_id":"code-third"}""")
                    return CodeModeRunResult(ok = out.ok, errorMessage = out.text.takeIf { out.isError })
                }
            }
            val registry = AgentToolRegistry(WorkspaceManager(ctx, bridge, Snapshots()), bridge,
                McpClientManager(Servers(), bridge, dir, policy), WebScraperEngine(ctx), browserController = browser, codeModeJsRuntime = runtime)
            val direct = registry.execute("browser_agent_tabs", """{"action":"new","tab_id":"native-third"}""", WorkspaceEnvType.INTERNAL,"demo","chat","message",AgentSettings(),SearchSettings(),true)
            assertTrue(direct.isError)
            assertTrue(direct.text.contains("edition_limit"))
            val code = registry.execute("codemode_execute", """{"code":"await tools.browser_agent_tabs({action:'new'})"}""",WorkspaceEnvType.INTERNAL,"demo","chat","message",AgentSettings(),SearchSettings(),true)
            assertTrue(code.isError)
            assertEquals(2, browser.agentTabs.value.size)
        } finally { dir.deleteRecursively() }
    }

    @Test fun `MCP capacity rejects extra activation before persistence and restored servers before network`() = runTest {
        val dir = Files.createTempDirectory("fm-demo-mcp").toFile()
        val endpoint = MockWebServer().apply { start() }
        try {
            val dao = Servers()
            val policy = EditionAccessPolicy(true)
            val manager = McpClientManager(dao,TermuxBridge(context(dir)),dir,policy)
            val one = McpServerEntity(id="a",name="First",endpoint=endpoint.url("/mcp").toString())
            val two = one.copy(id="b",name="Second")
            manager.saveServer(one)
            assertTrue(runCatching { manager.saveServer(two) }.exceptionOrNull() is EditionLimitException)
            assertNull(dao.getById("b"))
            // Archive restore retains data, but does not create another executable connection.
            dao.upsert(two)
            assertTrue(manager.callTool("b","anything","{}").isError)
            assertTrue(manager.readResource("b","resource://test").isFailure)
            assertEquals(0,endpoint.requestCount)
            assertEquals(listOf("a"),manager.getEnabledToolsMap().keys.map { it.id })
            manager.saveServer(one.copy(enabled=false))
            manager.saveServer(two)
            assertEquals(listOf("b"),dao.getEnabled().map { it.id })
            manager.saveServer(two.copy(enabled=false))
            assertTrue(manager.callTool("b","anything","{}").isError)
            assertEquals(0,endpoint.requestCount)
        } finally { endpoint.shutdown(); dir.deleteRecursively() }
    }

    @Test fun `demo helper has separate root while retaining the helper protocol basename`() {
        val full = TermuxHelperSetup.helperRoot(false)
        val demo = TermuxHelperSetup.helperRoot(true)
        assertNotEquals(full,demo)
        assertTrue(full.endsWith("/.local/share/forgemind-helper"))
        assertTrue(demo.endsWith("/forgemind-demo/forgemind-helper"))
        assertFalse(demo.startsWith(full+"/"))
    }
}
