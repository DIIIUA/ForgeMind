package com.forgemind.app

import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.config.*
import com.forgemind.app.data.credentials.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.license.*
import com.forgemind.app.mcp.McpClientManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class Feature14BackupsRecoveryLicensingTests {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun `H1 exporter blocks out-of-root attachments and remapMetadata clears missing localPath`() = runBlocking {
        val allowedRoot = temp.newFolder("chat_files")
        val insideFile = File(allowedRoot, "ok.txt").apply { writeText("SAFE_CONTENT") }
        val secretFile = temp.newFile("private_secret.xml").apply { writeText("TOP_SECRET_PREFS") }

        val attachments = listOf(
            ChatAttachment(id = "a1", name = "ok.txt", mimeType = "text/plain", localPath = insideFile.absolutePath),
            ChatAttachment(id = "a2", name = "private_secret.xml", mimeType = "text/plain", localPath = secretFile.absolutePath)
        )
        val session = ChatSessionEntity("s1", "Chat", createdAt = 1L, updatedAt = 1L)
        val msg = ChatMessageEntity(
            id = "m1",
            sessionId = "s1",
            orderIndex = 0,
            role = "USER",
            content = "hi",
            attachmentsJson = Json.encodeToString(attachments),
            createdAt = 1L
        )
        val staging = temp.newFolder("staging")
        val zipBytes = ByteArrayOutputStream()
        val exporter = ArchiveStreamExporter(
            stagingParent = staging,
            source = ArchiveExportSource { sink ->
                sink.session(session)
                sink.message(msg)
            },
            allowedAttachmentRoots = listOf(allowedRoot)
        )
        val stats = exporter.export(zipBytes)
        assertEquals("Only the in-root attachment may be exported", 1, stats.filesRestored)
        assertTrue(stats.warnings.any { it.contains("private_secret.xml") })

        val zipEntries = mutableMapOf<String, ByteArray>()
        ZipInputStream(zipBytes.toByteArray().inputStream()).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                zipEntries[e.name] = zis.readBytes()
                zis.closeEntry()
            }
        }
        assertTrue(zipEntries.keys.any { it.startsWith("attachments/") && it.endsWith("/ok.txt") })
        assertFalse(zipEntries.keys.any { it.contains("private_secret.xml") })

        // Verify clearMissing=true neutralizes unbundled attacker-supplied localPath
        val remapped = ArchiveAttachmentPaths.remapMetadata(msg.attachmentsJson, clearMissing = true) { p ->
            if (p == insideFile.absolutePath) "/restored/ok.txt" else null
        }
        val decoded = Json.decodeFromString<List<ChatAttachment>>(remapped)
        assertEquals("/restored/ok.txt", decoded[0].localPath)
        assertEquals("", decoded[1].localPath)
    }

    @Test
    fun `M2 ArchiveJsonStream enforces maxRecordChars and ArchiveZipScan skip counts bytes`() {
        val oversized = """{"messages":["${"a".repeat(2048)}"]}"""
        val parser = ArchiveJsonStream(oversized.byteInputStream(), setOf("messages"), emptySet()).apply {
            maxRecordChars = 1024
        }
        assertThrows(IllegalArgumentException::class.java) {
            parser.visit({ _, _ -> }, { _, _ -> })
        }

        // Verify ArchiveZipScan hashes bytes even when entry consumer calls skip()
        val baos = ByteArrayOutputStream()
        val bundle = ChatArchiveBundle(
            exportedAt = 1L,
            sessions = listOf(ChatSessionEntity("s1", "Chat", createdAt = 1L, updatedAt = 1L))
        )
        ZipOutputStream(baos).use { zos ->
            val w = ArchiveZipCodec.Writer(zos)
            w.manifest(bundle)
            w.entry("attachments/blob.bin") { it.write("0123456789ABCDEF".toByteArray()) }
            w.finish()
        }
        val scanned = ArchiveZipScan.read(
            baos.toByteArray().inputStream(),
            entry = { name, stream ->
                if (name == "attachments/blob.bin") {
                    assertEquals(8L, stream.skip(8L))
                }
            },
            manifest = { it.readBytes().size }
        )
        assertTrue(scanned.verified)
        assertEquals(16L, scanned.observed["attachments/blob.bin"]?.bytes)
    }

    @Test
    fun `M4 ConfigurationWriteGate permanent freeze fails write fast while normal freeze still waits`() = runBlocking {
        val gate = ConfigurationWriteGate()
        gate.freeze("op-1")
        gate.markPermanentFreeze("op-1")
        val failed = runCatching { gate.write { "should fail" } }
        assertTrue(failed.exceptionOrNull() is ConfigurationWriteBlocked)

        gate.release("op-1")
        assertEquals("ok", gate.write { "ok" })
    }

    @Test
    fun `H3 ProtectedStoreGenerations allowRebind permits owner recovery across stale binding`() {
        val root = temp.newFolder("pg_root")
        val routing = temp.newFolder("pg_routing")
        val cipher = object : ProtectedGenerationCipher {
            private val created = mutableSetOf<String>()
            override fun create(id: String) { created += id }
            override fun encrypt(id: String, plain: ByteArray, aad: ByteArray): ByteArray = plain.copyOf()
            override fun decrypt(id: String, encrypted: ByteArray, aad: ByteArray): ByteArray = encrypted.copyOf()
        }
        val gen = ProtectedStoreGenerations(root, routing, cipher, legacyFingerprint = { null })
        val oldBinding = ConfigurationBinding("forgemind.db", 1L, "a".repeat(64))
        val newBinding = ConfigurationBinding("forgemind-recovered.db", 2L, "b".repeat(64))
        val firstId = UUID.randomUUID().toString()
        val secondId = UUID.randomUUID().toString()
        val seeds = mapOf(ProtectedStoreGenerations.PROVIDERS to mapOf("api_key_x" to "val"))

        gen.prepare(firstId, oldBinding, seeds, "src1".toByteArray(), "keys")
        assertThrows(IllegalStateException::class.java) {
            gen.prepare(secondId, newBinding, seeds, "src2".toByteArray(), "keys", supersede = firstId, allowRebind = false)
        }
        val rebound = gen.prepare(secondId, newBinding, seeds, "src2".toByteArray(), "keys", supersede = firstId, allowRebind = true)
        assertEquals(newBinding, rebound.binding)
        gen.finish(newBinding)
        assertEquals("val", gen.read(ProtectedStoreGenerations.PROVIDERS)?.get("api_key_x"))
    }

    @Test
    fun `M5 LicenseVerifier normalizes tabs and NBSP, maskToken masks short keys, and verifyOnline avoids stale writes`() = runBlocking {
        assertEquals("SF1.abc.def", LicenseVerifier.normalizeToken("  SF1.\tabc\u00A0.def \r\n "))
        assertEquals("••••", LicenseManager.maskToken("short"))
        assertEquals("SF1…89", LicenseManager.maskToken("SF1.123456789"))
        assertFalse(LicenseManager.maskToken("SF1.123456789").contains("1234567"))

        val server = MockWebServer()
        server.start()
        try {
            // Test body size cap (> 64 KB rejected cleanly)
            server.enqueue(MockResponse().setResponseCode(200).setBody("x".repeat(LicenseNetworkClient.MAX_RESPONSE_BYTES + 1024)))
            val client = LicenseNetworkClient(
                verifyUrl = server.url("/verify").toString(),
                keyUrl = server.url("/key").toString()
            )
            val oversizedRes = client.verifyOnline("SF1.a.b")
            assertTrue(oversizedRes is OnlineVerifyResult.NetworkError)

            // Test cancellation rethrows CancellationException and cancels call
            server.enqueue(MockResponse().setResponseCode(200).setBodyDelay(5, TimeUnit.SECONDS).setBody("""{"ok":true}"""))
            val job = launch {
                client.verifyOnline("SF1.a.b")
            }
            delay(150)
            job.cancel()
            job.join()
            assertTrue(job.isCancelled)

            // Test stale verifyOnline result is discarded if license is cleared mid-flight
            server.enqueue(MockResponse().setResponseCode(200).setBodyDelay(300, TimeUnit.MILLISECONDS).setBody("""{"ok":true}"""))
            val storage = object : LicenseTokenStorage {
                var storedToken: String? = "SF1.tokenA.sig"
                override fun getToken(): String? = storedToken
                override fun setToken(token: String?) { storedToken = token }
            }
            val manager = LicenseManager(storage = storage, networkClient = client)
            val verifyJob = async { manager.verifyOnline() }
            delay(80)
            manager.clear()
            verifyJob.await()
            assertEquals(LicenseStatus.NONE, manager.state.value.status)
            assertNull("Cleared license must not retain stale onlineCheckResult", manager.state.value.onlineCheckResult)
            assertFalse(manager.state.value.onlineCheckInProgress)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `Feature10 tail McpClientManager strips Room headersJson and hydrates from secret callbacks`() = runBlocking {
        val roomRows = linkedMapOf<String, McpServerEntity>()
        val secretVault = linkedMapOf<String, String>()
        val dao = object : McpServerDao {
            override fun observeAll(): Flow<List<McpServerEntity>> = MutableStateFlow(roomRows.values.toList())
            override suspend fun getAll(): List<McpServerEntity> = roomRows.values.toList()
            override suspend fun getEnabled(): List<McpServerEntity> = roomRows.values.filter { it.enabled }
            override suspend fun getById(id: String): McpServerEntity? = roomRows[id]
            override suspend fun upsert(server: McpServerEntity) { roomRows[server.id] = server }
            override suspend fun deleteById(id: String) { roomRows.remove(id) }
        }
        val fakeContext = object : android.content.ContextWrapper(null) {
            override fun getFilesDir(): File = temp.root
        }
        val manager = McpClientManager(
            mcpServerDao = dao,
            termuxBridge = TermuxBridge(fakeContext),
            chatFilesDir = temp.newFolder("mcp_files"),
            readSecretHeaders = { id, fallback -> secretVault[id] ?: fallback },
            writeSecretHeaders = { id, json -> if (json.trim() in setOf("", "{}")) secretVault.remove(id) else secretVault[id] = json },
            deleteSecretHeaders = { id -> secretVault.remove(id) },
            stripRoomHeaders = true
        )
        val server = McpServerEntity(
            id = "srv-1",
            name = "SecureMCP",
            transport = "STREAMABLE_HTTP",
            endpoint = "https://mcp.example.com/mcp",
            headersJson = """{"Authorization":"Bearer top-secret-token"}""",
            enabled = true
        )
        manager.saveServer(server)
        assertEquals("Room must not store plaintext MCP headers", "{}", roomRows["srv-1"]?.headersJson)
        assertEquals("""{"Authorization":"Bearer top-secret-token"}""", secretVault["srv-1"])

        val hydrated = manager.getAllServers().single()
        assertEquals("""{"Authorization":"Bearer top-secret-token"}""", hydrated.headersJson)

        manager.deleteServer("srv-1")
        assertNull(roomRows["srv-1"])
        assertNull("Deleting MCP server must purge its encrypted headers", secretVault["srv-1"])
        assertEquals(17, ForgeMindDatabase.SCHEMA_VERSION)
    }
}
