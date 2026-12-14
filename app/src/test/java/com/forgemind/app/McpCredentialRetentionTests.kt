package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.data.credentials.*
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.ConfigurationMcpDao
import com.forgemind.app.data.config.ConfigurationWriteGate
import com.forgemind.app.mcp.McpClientManager
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class McpCredentialRetentionTests {
    @get:Rule val temp = TemporaryFolder()
    private class Backend : ProtectedSecretBackend {
        var values = emptyMap<String,String>(); var writes = 0
        override fun snapshot() = values.toMap()
        override fun replace(values: Map<String,String>) { this.values = values.toMap(); writes++ }
    }
    private fun store(backend: Backend) = ProtectedSecrets(backend, object : LegacySecretSource {
        override fun snapshot() = emptyMap<String,String>()
        override fun clearIfUnchanged(expected: Map<String,String>) = true
    })
    private val headers = """{"Authorization":"Bearer synthetic-mcp-no-network"}"""
    private fun environment(): Triple<McpClientManager, Backend, ProtectedSecrets> {
        val backend = Backend(); val protected = store(backend)
        protected.edit().putString("api_key_openrouter", "synthetic-provider").putString("mcp_headers_id", headers).commit()
        val dao = LiveMcpDao(listOf(McpServerEntity("id", "server", endpoint = "http://127.0.0.1:9/mcp", headersJson = "{}")))
        val manager = McpClientManager(dao, TermuxBridge(ContextWrapper(null)), temp.newFolder(),
            readSecretHeaders = { id, fallback -> com.forgemind.app.data.prefs.McpHeaderStoragePolicy.load(fallback) { protected.getString("mcp_headers_$id", null) } },
            writeSecretHeaders = { id, value -> com.forgemind.app.data.prefs.McpHeaderStoragePolicy.save(value) { clean -> protected.edit().putString("mcp_headers_$id", clean).commit() } },
            deleteSecretHeaders = { id -> protected.edit().remove("mcp_headers_$id").commit() }, stripRoomHeaders = true)
        return Triple(manager, backend, protected)
    }
    @Test fun `MCP toggle never sends redacted headers through secret saving or creates secret versions`() = runBlocking<Unit> {
        val (manager, backend, protected) = environment()
        val before = protected.all; val writes = backend.writes; val revision = protected.inspect().revision
        repeat(20) { manager.setServerEnabled("id", false); manager.setServerEnabled("id", true) }
        assertEquals(before, protected.all); assertEquals(writes, backend.writes); assertEquals(revision, protected.inspect().revision)
        assertEquals(headers, manager.getAllServers().single().headersJson)
        assertEquals("synthetic-provider", protected.getString("api_key_openrouter"))
    }
    @Test fun `concurrent toggle only updates enabled and keeps exact configuration and credentials`() = runBlocking<Unit> {
        val (manager, _, protected) = environment(); val original = manager.getAllServers().single(); val before = protected.all
        coroutineScope { repeat(40) { launch(Dispatchers.Default) { manager.setServerEnabled("id") } } }
        assertEquals(original, manager.getAllServers().single()); assertEquals(before, protected.all)
    }
    @Test fun `unknown server toggle fails without modifying any keys`() = runBlocking<Unit> {
        val (manager, _, protected) = environment(); val before = protected.all
        try { manager.setServerEnabled("missing"); fail("missing server") } catch (_: IllegalStateException) { }
        assertEquals(before, protected.all)
    }
    @Test fun `existing encrypted backup round trip retains keys and recoverable versions after toggles`() = runBlocking<Unit> {
        val (manager, _, protected) = environment()
        protected.edit().putString("api_key_openrouter", "synthetic-new-provider").commit()
        val before = protected.all
        manager.setServerEnabled("id", false)
        val password = "synthetic-backup-password".toCharArray()
        try {
            val backup = ProtectedSecretBackup.export(protected, password, false)
            val restored = store(Backend())
            ProtectedSecretBackup.preview(backup, password, restored).use { it.apply(restored) }
            assertEquals("synthetic-new-provider", restored.getString("api_key_openrouter"))
            assertEquals(headers, restored.getString("mcp_headers_id"))
            assertTrue(restored.inspect().versions.any { it.key == "api_key_openrouter" && it.origin == SecretVersionOrigin.PREVIOUS })
            assertEquals(before, protected.all)
        } finally { password.fill('\u0000') }
    }
    private suspend fun restoreWhileToggleWaits(delete: Boolean) = coroutineScope {
        val original = McpServerEntity("id", "before", endpoint = "http://127.0.0.1:9/before")
        val raw = LiveMcpDao(listOf(original)); val read = CompletableDeferred<Unit>()
        val observed = object : McpServerDao by raw {
            override suspend fun getById(id: String): McpServerEntity? {
                val value = raw.getById(id); read.complete(Unit); return value
            }
        }
        val gate = ConfigurationWriteGate()
        val manager = McpClientManager(ConfigurationMcpDao(observed, gate), TermuxBridge(ContextWrapper(null)), temp.newFolder())
        gate.freeze("restore")
        val pending = async(Dispatchers.Default) { runCatching { manager.setServerEnabled("id", false) } }
        read.await()
        try {
            gate.owned("restore") {
                if (delete) raw.deleteById("id") else raw.upsert(original.copy(name = "restored", endpoint = "http://127.0.0.1:9/restored", instructions = "restored instructions"))
            }
        } finally { gate.release("restore") }
        val outcome = pending.await()
        if (delete) { assertTrue(outcome.isFailure); assertNull(raw.getById("id")) }
        else {
            assertTrue(outcome.isSuccess)
            assertEquals(original.copy(name = "restored", endpoint = "http://127.0.0.1:9/restored", instructions = "restored instructions", enabled = false), raw.getById("id"))
        }
    }
    @Test fun `toggle waiting for restore never overwrites the restored server fields`() = runBlocking<Unit> { restoreWhileToggleWaits(false) }
    @Test fun `toggle waiting for restore never resurrects a server removed by restore`() = runBlocking<Unit> { restoreWhileToggleWaits(true) }
}
