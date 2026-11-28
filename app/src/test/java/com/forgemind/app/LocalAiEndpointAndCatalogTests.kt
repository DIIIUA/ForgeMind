package com.forgemind.app

import android.content.Context
import android.content.ContextWrapper
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.localai.LocalAiBackendPref
import com.forgemind.app.localai.LocalAiCatalog
import com.forgemind.app.localai.LocalAiModelManager
import com.forgemind.app.localai.LocalAiSettings
import com.forgemind.app.localai.LocalAiTaskKind
import com.forgemind.app.mcp.ForgeMcpHostServer
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.web.WebScraperEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LocalAiEndpointAndCatalogTests {

    private class EmptyMcpDao : McpServerDao {
        private val flow = MutableStateFlow<List<McpServerEntity>>(emptyList())
        override fun observeAll(): Flow<List<McpServerEntity>> = flow
        override suspend fun getAll(): List<McpServerEntity> = emptyList()
        override suspend fun getEnabled(): List<McpServerEntity> = emptyList()
        override suspend fun getById(id: String): McpServerEntity? = null
        override suspend fun upsert(server: McpServerEntity) = Unit
        override suspend fun deleteById(id: String) = Unit
    }

    private class EmptySnapshotDao : FileSnapshotDao {
        private val flow = MutableStateFlow<List<FileSnapshotEntity>>(emptyList())
        override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> = flow
        override suspend fun getById(id: String): FileSnapshotEntity? = null
        override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> = emptyList()
        override suspend fun upsert(snapshot: FileSnapshotEntity) = Unit
        override suspend fun markRestored(id: String) = Unit
    }

    private fun fakeContext(root: File): Context {
        val noBackup = File(root, "no_backup").apply { mkdirs() }
        val cache = File(root, "cache").apply { mkdirs() }
        return object : ContextWrapper(null) {
            override fun getFilesDir(): File = root
            override fun getNoBackupFilesDir(): File = noBackup
            override fun getCacheDir(): File = cache
            override fun getApplicationContext(): Context = this
        }
    }

    @Test
    fun `catalog contains valid public ungated LiteRT-LM vision and text models with SHA-256`() {
        val models = LocalAiCatalog.BUILTIN_MODELS
        val vision = models.filter { it.kind == LocalAiTaskKind.VISION && it.supportsVision }
        val text = models.filter { it.kind == LocalAiTaskKind.TEXT && it.supportsText }
        assertTrue("Expected at least 9 vision models", vision.size >= 9)
        assertTrue("Expected at least 11 text models", text.size >= 11)
        assertEquals("Model IDs must be unique", models.size, models.map { it.id }.distinct().size)
        assertEquals("Model filenames must be unique", models.size, models.map { it.fileName }.distinct().size)

        val oneGiB = 1024L * 1024L * 1024L
        val fourAndHalfGiB = (4.5 * 1024 * 1024 * 1024).toLong()
        val sixteenGiB = 16L * oneGiB
        assertTrue("Expected ultra-compact usable < 1 GiB vision model (internvl3.5-1b)", vision.any { it.id == "internvl3.5-1b" && it.sizeBytes < oneGiB && it.preferCpuVision })
        assertTrue("Expected compact <= 1.5 GiB vision model (qwen3.5-0.8b-vl)", vision.any { it.id == "qwen3.5-0.8b-vl" && it.sizeBytes <= (1.5 * oneGiB).toLong() })
        assertTrue("Expected Mali/8GB vision model (minicpm-v-4.7-1b)", vision.any { it.id == "minicpm-v-4.7-1b" && it.preferCpuVision })
        assertTrue("Expected a dense ~4 GB vision model (gemma4-e4b)", vision.any { it.id == "gemma4-e4b" && it.sizeBytes <= fourAndHalfGiB })
        assertTrue("Expected ultra-compact usable < 500 MiB text model (qwen3-0.6b-int4)", text.any { it.id == "qwen3-0.6b-int4" && it.sizeBytes < 500L * 1024L * 1024L })
        assertTrue("Expected compact < 1 GiB text model (qwen3-1.7b-int4)", text.any { it.id == "qwen3-1.7b-int4" && it.sizeBytes < oneGiB })
        assertTrue("Expected a dense ~4 GB text model (qwen3.5-4b-int8)", text.any { it.id == "qwen3.5-4b-int8" && it.sizeBytes <= fourAndHalfGiB })

        val shaRegex = Regex("^[a-f0-9]{64}$")
        for (m in models) {
            assertTrue("Expected HF litert-community URL for ${m.id}", m.downloadUrl.startsWith("https://huggingface.co/litert-community/"))
            assertTrue("Expected .litertlm file for ${m.id}", m.fileName.endsWith(".litertlm"))
            assertTrue("Expected size >= 300 MiB for ${m.id}", m.sizeBytes >= 300L * 1024L * 1024L)
            assertTrue("Expected size <= 16 GiB for ${m.id}", m.sizeBytes <= sixteenGiB)
            assertTrue("Expected 64-hex sha256 for ${m.id}", shaRegex.matches(m.sha256))
            assertTrue("Expected non-blank RU & EN summary for ${m.id}", m.summaryEn.isNotBlank() && m.summaryRu.isNotBlank())
        }
    }

    @Test
    fun `RAM guard blocks SystemUI-crashing models on 8 GB phones while allowing compact and dense 4 GB models`() {
        val gib = 1024L * 1024L * 1024L
        val xiaomi8GbTotal = (7.47 * gib).toLong()
        val xiaomiAvail = (3.10 * gib).toLong()

        // 2.41 GiB Gemma 4 E2B (Vision) -> allowed
        assertTrue(
            LocalAiModelManager.evaluateRamSafety(2_588_147_712L, visionEnabled = true, xiaomi8GbTotal, xiaomiAvail).allowed
        )
        // 3.41 GiB Gemma 4 E4B (Vision) -> allowed
        assertTrue(
            LocalAiModelManager.evaluateRamSafety(3_659_530_240L, visionEnabled = true, xiaomi8GbTotal, xiaomiAvail).allowed
        )
        // 4.12 GiB Qwen3.5 4B Int8 (Text) -> allowed
        assertTrue(
            LocalAiModelManager.evaluateRamSafety(4_418_863_104L, visionEnabled = false, xiaomi8GbTotal, xiaomiAvail).allowed
        )
        // 6.41 GiB Gemma 4 12B (Vision) -> BLOCKED on 8 GB phone (prevents LMK thrashing / SystemUI black screen)
        val blocked12b = LocalAiModelManager.evaluateRamSafety(6_883_278_368L, visionEnabled = true, xiaomi8GbTotal, xiaomiAvail)
        assertFalse(blocked12b.allowed)
        assertTrue(blocked12b.reason!!.contains("RAM", ignoreCase = true))

        // 8.06 GiB Qwen3 14B -> BLOCKED on 8 GB phone, ALLOWED on 16 GB flagship
        assertFalse(LocalAiModelManager.evaluateRamSafety(8_655_863_808L, visionEnabled = false, xiaomi8GbTotal, xiaomiAvail).allowed)
        assertTrue(LocalAiModelManager.evaluateRamSafety(8_655_863_808L, visionEnabled = false, 16L * gib, 9L * gib).allowed)

        // Adaptive maxTokens shrinks KV cache on 8 GB phones
        assertEquals(1536, LocalAiModelManager.resolveSafeMaxTokens(4096, 2048, xiaomi8GbTotal, visionEnabled = true))
        assertEquals(2048, LocalAiModelManager.resolveSafeMaxTokens(4096, 2048, xiaomi8GbTotal, visionEnabled = false))
        assertEquals(4096, LocalAiModelManager.resolveSafeMaxTokens(4096, 2048, 16L * gib, visionEnabled = true))
    }

    @Test
    fun `LocalAiSettings round-trips JSON cleanly and formats storage sizes`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacy = json.decodeFromString<LocalAiSettings>("{}")
        assertEquals(LocalAiBackendPref.AUTO_GPU, legacy.backendPref)
        assertEquals("", legacy.activeVisionModelId)

        val custom = LocalAiSettings(
            activeVisionModelId = "gemma4-e4b",
            activeTextModelId = "qwen3.5-9b-int4",
            backendPref = LocalAiBackendPref.CPU_ONLY,
            maxTokens = 2048
        )
        val decoded = json.decodeFromString<LocalAiSettings>(json.encodeToString(custom))
        assertEquals(custom, decoded)
        assertEquals("346 MB", LocalAiModelManager.formatSizeMb(363_085_824L))
        assertEquals("1.50 GB", LocalAiModelManager.formatSizeMb((1.5 * 1024 * 1024 * 1024).toLong()))
        assertEquals("15.27 GB", LocalAiModelManager.formatSizeMb(16_391_646_836L))
    }

    @Test
    fun `AgentToolRegistry registers local_ai area and tools`() {
        assertTrue(AgentToolRegistry.AREA_TITLES.containsKey("local_ai"))
        assertEquals("local_ai", AgentToolRegistry.toolArea("local_ai_status"))
        assertEquals("local_ai", AgentToolRegistry.toolArea("local_analyze_image"))
        assertEquals("local_ai", AgentToolRegistry.toolArea("local_analyze_images"))
        assertEquals("local_ai", AgentToolRegistry.toolArea("local_analyze_text"))
        assertEquals("frame_11", LocalAiModelManager.normalizeSessionId("  frame 11  "))
        assertEquals(null, LocalAiModelManager.normalizeSessionId("   "))
    }

    @Test
    fun `built-in HTTP server serves local-ai status, auth guard, validation, and OpenAI endpoints`() = runTest {
        val tempDir = Files.createTempDirectory("forgemind_local_ai_http").toFile()
        val ctx = fakeContext(tempDir)
        val settingsRepo = SettingsRepository(ctx)
        val localAi = LocalAiModelManager(ctx, settingsRepo)
        val bridge = TermuxBridge(ctx)
        val wm = WorkspaceManager(ctx, bridge, EmptySnapshotDao())
        val mcpClient = McpClientManager(EmptyMcpDao(), bridge, File(tempDir, "chat_files").apply { mkdirs() })
        val registry = AgentToolRegistry(
            workspaceManager = wm,
            termuxBridge = bridge,
            mcpManager = mcpClient,
            webScraper = WebScraperEngine(ctx),
            localAiManager = localAi
        )
        val host = ForgeMcpHostServer(
            toolRegistryProvider = { registry },
            localAiManagerProvider = { localAi },
            workspaceManagerProvider = { wm }
        )

        try {
            val token = "test-secret-token-123"
            val port = host.start(port = 0, requireAuth = true, authToken = token, exposeShellAndWrite = true).getOrThrow()
            val http = OkHttpClient()
            val jsonMime = "application/json; charset=utf-8".toMediaType()

            // 1. Unauthorized call to /api/local-ai/status must return 401
            http.newCall(Request.Builder().url("http://127.0.0.1:$port/api/local-ai/status").get().build()).execute().use { resp ->
                assertEquals(401, resp.code)
            }

            // 2. Authorized call to /api/local-ai/status returns 200 with endpoint directory
            http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/api/local-ai/status")
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
            ).execute().use { resp ->
                assertEquals(200, resp.code)
                val obj = Json.parseToJsonElement(resp.body!!.string()).jsonObject
                assertTrue(obj["ok"]!!.jsonPrimitive.boolean)
                assertFalse(obj["vision_ready"]!!.jsonPrimitive.boolean)
                assertFalse(obj["text_ready"]!!.jsonPrimitive.boolean)
                val endpoints = obj["endpoints"]!!.jsonObject
                assertEquals("http://127.0.0.1:$port/api/local-ai/analyze-image", endpoints["analyze_image"]!!.jsonPrimitive.content)
                assertEquals("http://127.0.0.1:$port/api/local-ai/analyze-images", endpoints["analyze_images"]!!.jsonPrimitive.content)
                assertEquals("http://127.0.0.1:$port/api/local-ai/analyze-text", endpoints["analyze_text"]!!.jsonPrimitive.content)
                assertEquals("http://127.0.0.1:$port/v1/chat/completions", endpoints["openai_chat_completions"]!!.jsonPrimitive.content)
                assertEquals(0, obj["active_sessions"]!!.jsonArray.size)
            }

            // 3. /api/local-ai/analyze-image without path or base64 returns 400
            http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/api/local-ai/analyze-image")
                    .header("Authorization", "Bearer $token")
                    .post("""{"prompt":"test"}""".toRequestBody(jsonMime))
                    .build()
            ).execute().use { resp ->
                assertEquals(400, resp.code)
            }

            // 3b. /api/local-ai/analyze-images validates empty paths (400) and missing vision model (503)
            http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/api/local-ai/analyze-images")
                    .header("Authorization", "Bearer $token")
                    .post("""{"paths":[]}""".toRequestBody(jsonMime))
                    .build()
            ).execute().use { resp ->
                assertEquals(400, resp.code)
            }
            http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/api/local-ai/analyze-images")
                    .header("Authorization", "Bearer $token")
                    .post("""{"paths":["/tmp/a.png","/tmp/b.png"],"mode":"compare_grid"}""".toRequestBody(jsonMime))
                    .build()
            ).execute().use { resp ->
                assertEquals(503, resp.code)
                val obj = Json.parseToJsonElement(resp.body!!.string()).jsonObject
                assertEquals("compare_grid", obj["mode"]!!.jsonPrimitive.content)
                assertFalse(obj["ok"]!!.jsonPrimitive.boolean)
            }

            // 3c. /api/local-ai/analyze-image follow-up on non-existent session_id returns 503 with clear session message
            http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/api/local-ai/analyze-image")
                    .header("Authorization", "Bearer $token")
                    .post("""{"session_id":"missing_s1","prompt":"check hands"}""".toRequestBody(jsonMime))
                    .build()
            ).execute().use { resp ->
                assertEquals(503, resp.code)
                val obj = Json.parseToJsonElement(resp.body!!.string()).jsonObject
                assertTrue(obj["error"]!!.jsonPrimitive.content.contains("session 'missing_s1'", ignoreCase = true))
            }

            // 4. /api/local-ai/analyze-text when no model is downloaded returns 503 with clear install hint
            http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/api/local-ai/analyze-text")
                    .header("Authorization", "Bearer $token")
                    .post("""{"text":"hello world","prompt":"summarize"}""".toRequestBody(jsonMime))
                    .build()
            ).execute().use { resp ->
                assertEquals(503, resp.code)
                val obj = Json.parseToJsonElement(resp.body!!.string()).jsonObject
                assertFalse(obj["ok"]!!.jsonPrimitive.boolean)
                assertTrue(obj["error"]!!.jsonPrimitive.content.contains("Local AI Models"))
            }

            // 5. /v1/models returns valid OpenAI list object
            http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/v1/models")
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
            ).execute().use { resp ->
                assertEquals(200, resp.code)
                val obj = Json.parseToJsonElement(resp.body!!.string()).jsonObject
                assertEquals("list", obj["object"]!!.jsonPrimitive.content)
                assertEquals(0, obj["data"]!!.jsonArray.size)
            }

            // 6. /v1/chat/completions rejects missing messages with 400
            http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/v1/chat/completions")
                    .header("Authorization", "Bearer $token")
                    .post("""{"model":"local-text"}""".toRequestBody(jsonMime))
                    .build()
            ).execute().use { resp ->
                assertEquals(400, resp.code)
            }
        } finally {
            host.stop()
            tempDir.deleteRecursively()
        }
    }
}
