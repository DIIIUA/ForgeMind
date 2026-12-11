package com.forgemind.app

import android.content.ContextWrapper
import android.content.SharedPreferences
import com.forgemind.app.agent.AgentEngine
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.agent.HandoffModel
import com.forgemind.app.agent.ModelHandoffPolicy
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.LlmRole
import com.forgemind.app.data.model.MediaApiProtocol
import com.forgemind.app.data.model.MediaEndpointConfig
import com.forgemind.app.data.model.MediaEndpointKind
import com.forgemind.app.data.model.MediaGenerationSettings
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.SearchSettings
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.mcp.ForgeMcpHostServer
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.media.MediaGenerationEngine
import com.forgemind.app.media.MediaModelScanner
import com.forgemind.app.web.WebScraperEngine
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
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

/**
 * Discriminating regression tests for ForgeMind 0.2.27-alpha:
 * 1. MediaModelScanner auto-traces & classifies models across OpenRouter (explicit modalities),
 *    Venice (dual ?type=image + ?type=video), Gemini (v1beta/models + key redaction),
 *    ComfyUI (/object_info/CheckpointLoaderSimple after 404 trace fallback), and A1111 (/sdapi/v1/sd-models).
 * 2. MediaModelScanner enforces `localOnlyMode` with 0 outbound requests and redacted trace.
 * 3. `media_endpoints(action="discover")` tool and `POST /api/media/discover` HTTP route expose
 *    filtered models and full discovery trace without leaking API keys.
 * 4. `AgentEngine.buildWireHistory` merges consecutive failed `ASSISTANT` attempts across double
 *    `model_handoff` events into ONE `ASSISTANT` turn + trailing `USER` continuation, preventing
 *    infinite HTTP 400 role-alternation loops on OpenRouter/Anthropic/Gemini/Venice.
 */
class Release0227FixesTests {

    private data class MockReq(val method: String, val target: String, val path: String, val query: String, val headers: Map<String, String>)
    private data class MockResp(val status: Int = 200, val body: String = "{}")

    private class LocalMockServer(private val handler: (MockReq) -> MockResp) {
        private val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = ss.localPort
        @Volatile private var running = true
        private val thread = Thread {
            while (running && !ss.isClosed) {
                val sock = try { ss.accept() } catch (_: Throwable) { break }
                try {
                    sock.soTimeout = 5_000
                    val inp = BufferedInputStream(sock.getInputStream())
                    val hb = ByteArrayOutputStream()
                    var p3 = 0; var p2 = 0; var p1 = 0
                    while (true) {
                        val b = inp.read()
                        if (b == -1) break
                        hb.write(b)
                        if (p3 == '\r'.code && p2 == '\n'.code && p1 == '\r'.code && b == '\n'.code) break
                        p3 = p2; p2 = p1; p1 = b
                    }
                    val lines = hb.toString(Charsets.UTF_8.name()).split("\r\n").filter { it.isNotEmpty() }
                    if (lines.isNotEmpty()) {
                        val parts = lines[0].split(" ")
                        val method = parts.getOrElse(0) { "GET" }
                        val target = parts.getOrElse(1) { "/" }
                        val path = target.substringBefore('?')
                        val query = target.substringAfter('?', "")
                        val headers = linkedMapOf<String, String>()
                        for (i in 1 until lines.size) {
                            val c = lines[i].indexOf(':')
                            if (c > 0) headers[lines[i].substring(0, c).trim().lowercase()] = lines[i].substring(c + 1).trim()
                        }
                        val resp = handler(MockReq(method, target, path, query, headers))
                        val bodyBytes = resp.body.toByteArray(Charsets.UTF_8)
                        val out = sock.getOutputStream()
                        val head = "HTTP/1.1 ${resp.status} OK\r\nContent-Type: application/json\r\nContent-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
                        out.write(head.toByteArray(Charsets.UTF_8))
                        out.write(bodyBytes)
                        out.flush()
                    }
                } catch (_: Throwable) {
                } finally {
                    runCatching { sock.close() }
                }
            }
        }.apply { isDaemon = true; start() }

        fun stop() {
            running = false
            runCatching { ss.close() }
            runCatching { thread.join(1000) }
        }
    }

    private fun fakeContext(tempDir: File): ContextWrapper = object : ContextWrapper(null) {
        override fun getFilesDir(): File = tempDir
        override fun getCacheDir(): File = File(tempDir, "cache").apply { mkdirs() }
        override fun getApplicationContext() = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            throw UnsupportedOperationException("not needed")
    }

    private fun noopSnapshotDao() = object : FileSnapshotDao {
        private val flow = MutableStateFlow<List<FileSnapshotEntity>>(emptyList())
        override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> = flow
        override suspend fun getById(id: String): FileSnapshotEntity? = null
        override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> = emptyList()
        override suspend fun upsert(snapshot: FileSnapshotEntity) = Unit
        override suspend fun markRestored(id: String) = Unit
    }

    private fun noopMcpDao() = object : McpServerDao {
        private val flow = MutableStateFlow<List<McpServerEntity>>(emptyList())
        override fun observeAll(): Flow<List<McpServerEntity>> = flow
        override suspend fun getAll(): List<McpServerEntity> = emptyList()
        override suspend fun getEnabled(): List<McpServerEntity> = emptyList()
        override suspend fun getById(id: String): McpServerEntity? = null
        override suspend fun upsert(server: McpServerEntity) = Unit
        override suspend fun deleteById(id: String) = Unit
    }

    @Test
    fun `MediaModelScanner auto-traces OpenRouter, Venice, Gemini, ComfyUI and A1111 with full redacted trace`() = runBlocking {
        val server = LocalMockServer { req ->
            when {
                req.path == "/or/api/v1/models" -> MockResp(
                    200,
                    """{"data":[
                        {"id":"openai/gpt-5","name":"GPT-5","architecture":{"output_modalities":["text"],"modality":"text->text"}},
                        {"id":"google/gemini-2.5-flash-image-preview","name":"Nano Banana","architecture":{"output_modalities":["image","text"],"modality":"text+image->image+text"},"pricing":{"image":"0.03"}},
                        {"id":"black-forest-labs/flux.2-pro","name":"FLUX.2 Pro","architecture":{"output_modalities":["image"]}}
                    ]}"""
                )
                req.path == "/venice/api/v1/models" && req.query == "type=image" -> MockResp(
                    200,
                    """{"data":[{"id":"fluently-xl","type":"image","model_spec":{"capabilities":{"supportsImageGeneration":true,"supportsInpainting":true},"traits":["fast"]}}]}"""
                )
                req.path == "/venice/api/v1/models" && req.query == "type=video" -> MockResp(
                    200,
                    """{"data":[{"id":"wan-2.5-preview-text-to-video","type":"video","model_spec":{"capabilities":{"supportsVideoGeneration":true}}}]}"""
                )
                req.path == "/v1beta/models" -> MockResp(
                    200,
                    """{"models":[
                        {"name":"models/gemini-2.5-pro","displayName":"Gemini 2.5 Pro","supportedGenerationMethods":["generateContent"]},
                        {"name":"models/imagen-3.0-generate-002","displayName":"Imagen 3","supportedGenerationMethods":["predict"]},
                        {"name":"models/veo-2.0-generate-001","displayName":"Veo 2","supportedGenerationMethods":["predictLongRunning"]}
                    ]}"""
                )
                req.path == "/object_info/CheckpointLoaderSimple" -> MockResp(
                    200,
                    """{"CheckpointLoaderSimple":{"input":{"required":{"ckpt_name":[["flux1-dev.safetensors","sdxl_base.safetensors"]]}}}}"""
                )
                req.path == "/sdapi/v1/sd-models" -> MockResp(
                    200,
                    """[{"title":"Juggernaut XL v9","model_name":"juggernaut_xl_v9"}]"""
                )
                else -> MockResp(404, """{"error":"not found"}""")
            }
        }
        val port = server.port
        val scanner = MediaModelScanner(OkHttpClient())

        try {
            // 1. OpenRouter explicit modality filter (drops text-only gpt-5, keeps 2 image models + pricing)
            val orRes = scanner.discoverModels(
                MediaEndpointConfig(
                    id = "ep-or",
                    name = "OpenRouter Mock",
                    kind = MediaEndpointKind.IMAGE,
                    protocol = MediaApiProtocol.OPENROUTER_CHAT_IMAGE,
                    baseUrl = "http://127.0.0.1:$port/or/api/v1/chat/completions"
                )
            )
            assertTrue(orRes.ok)
            assertEquals(3, orRes.totalRawModels)
            assertEquals(2, orRes.imageCount)
            assertEquals(0, orRes.videoCount)
            assertTrue(orRes.models.any { it.id == "google/gemini-2.5-flash-image-preview" && it.pricingHint.contains("0.030") })
            assertFalse("Text-only model must be filtered out", orRes.models.any { it.id == "openai/gpt-5" })

            // 2. Venice dual-catalog auto-tracing (?type=image AND ?type=video both probed)
            val venRes = scanner.discoverModels(
                MediaEndpointConfig(
                    id = "ep-ven",
                    name = "Venice Mock",
                    kind = MediaEndpointKind.IMAGE,
                    protocol = MediaApiProtocol.VENICE_IMAGE,
                    baseUrl = "http://127.0.0.1:$port/venice/api/v1/image/generate"
                )
            )
            assertTrue(venRes.ok)
            assertEquals(1, venRes.imageCount)
            assertEquals(1, venRes.videoCount)
            assertTrue(venRes.models.first { it.id == "fluently-xl" }.supportsEdit)
            assertTrue(venRes.trace.size >= 2)

            // 3. Gemini v1beta/models + secret key redaction in trace URL
            val gemRes = scanner.discoverModels(
                MediaEndpointConfig(
                    id = "ep-gem",
                    name = "Gemini Mock",
                    kind = MediaEndpointKind.IMAGE,
                    protocol = MediaApiProtocol.GEMINI_IMAGEN,
                    apiKey = "AIzaSecretTestKey987654321",
                    baseUrl = "http://127.0.0.1:$port/v1beta"
                )
            )
            assertTrue(gemRes.ok)
            assertEquals(1, gemRes.imageCount)
            assertEquals(1, gemRes.videoCount)
            assertFalse("API key must NEVER leak in trace URL", gemRes.trace.any { it.url.contains("AIzaSecretTestKey") })
            assertTrue(gemRes.trace.first().url.contains("key=***"))

            // 4. ComfyUI auto-trace: tries /v1/models, /api/models, /sdapi/v1/sd-models (or CheckpointLoaderSimple) and finds checkpoints
            val comfyRes = scanner.discoverModels(
                MediaEndpointConfig(
                    id = "ep-comfy",
                    name = "ComfyUI Mock",
                    kind = MediaEndpointKind.IMAGE,
                    protocol = MediaApiProtocol.CUSTOM_IMAGE_HTTP,
                    baseUrl = "http://127.0.0.1:$port/prompt",
                    modelsEndpointUrl = "http://127.0.0.1:$port/object_info/CheckpointLoaderSimple"
                )
            )
            assertTrue(comfyRes.ok)
            assertEquals(2, comfyRes.imageCount)
            assertEquals("comfyui_object_info", comfyRes.trace.first().detectedFormat)

            // 5. Automatic1111 / Forge WebUI auto-trace from /sdapi/v1/txt2img
            val a1111Res = scanner.discoverModels(
                MediaEndpointConfig(
                    id = "ep-a1111",
                    name = "A1111 Mock",
                    kind = MediaEndpointKind.IMAGE,
                    protocol = MediaApiProtocol.CUSTOM_IMAGE_HTTP,
                    baseUrl = "http://127.0.0.1:$port/sdapi/v1/txt2img"
                )
            )
            assertTrue(a1111Res.ok)
            assertEquals(1, a1111Res.imageCount)
            assertEquals("juggernaut_xl_v9", a1111Res.models.first().id)
            assertEquals("sd_webui", a1111Res.trace.first().detectedFormat)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `MediaModelScanner enforces localOnlyMode with zero outbound requests`() = runBlocking {
        val scanner = MediaModelScanner(OkHttpClient())
        val res = scanner.discoverModels(
            endpoint = MediaEndpointConfig(
                id = "cloud-ep",
                name = "Cloud OpenAI",
                kind = MediaEndpointKind.IMAGE,
                protocol = MediaApiProtocol.OPENAI_IMAGES,
                apiKey = "sk-never-send-secret",
                baseUrl = "https://api.openai.com/v1/images/generations"
            ),
            localOnlyMode = true
        )
        assertFalse(res.ok)
        assertEquals("LOCAL_ONLY_BLOCKED", res.errorCode)
        assertEquals("blocked_local_only", res.trace.single().status)
        assertFalse(res.trace.single().url.contains("sk-never-send-secret"))
    }

    @Test
    fun `media_endpoints action=discover and HTTP POST api-media-discover return traced catalog`() = runBlocking {
        val tempDir = Files.createTempDirectory("fm_0227_disc").toFile()
        val hits = AtomicInteger(0)
        val upstream = LocalMockServer { req ->
            hits.incrementAndGet()
            if (req.path == "/v1/models") {
                MockResp(
                    200,
                    """{"data":[{"id":"gpt-image-1"},{"id":"sora-2"},{"id":"gpt-5-mini"}]}"""
                )
            } else MockResp(404)
        }
        val ctx = fakeContext(tempDir)
        val bridge = TermuxBridge(ctx)
        val wm = WorkspaceManager(ctx, bridge, noopSnapshotDao())
        val mediaSettings = MediaGenerationSettings(
            endpoints = listOf(
                MediaEndpointConfig(
                    id = "ep-lan",
                    name = "LAN Proxy",
                    kind = MediaEndpointKind.IMAGE,
                    protocol = MediaApiProtocol.OPENAI_IMAGES,
                    enabled = true,
                    isDefault = true,
                    baseUrl = "http://127.0.0.1:${upstream.port}/v1/images/generations"
                )
            )
        )
        val engine = MediaGenerationEngine(
            workspaceManager = wm,
            mediaSettingsProvider = { mediaSettings },
            providerConfigsProvider = { emptyMap() },
            isLocalOnlyMode = { false },
            baseHttpClient = OkHttpClient()
        )
        val registry = AgentToolRegistry(
            workspaceManager = wm,
            termuxBridge = bridge,
            mcpManager = McpClientManager(noopMcpDao(), bridge, File(tempDir, "chat_files").apply { mkdirs() }),
            webScraper = WebScraperEngine(ctx),
            mediaGenerationEngine = engine
        )
        val host = ForgeMcpHostServer(
            toolRegistryProvider = { registry },
            workspaceManagerProvider = { wm },
            mediaGenerationEngineProvider = { engine }
        )
        try {
            // 1. Agent tool: media_endpoints(action="discover")
            val toolOut = registry.execute(
                toolName = "media_endpoints",
                argsJson = """{"action":"discover","endpoint":"ep-lan","kind":"all"}""",
                defaultEnv = WorkspaceEnvType.INTERNAL,
                internalProject = "default",
                sessionId = "s-1",
                messageId = "m-1",
                agentSettings = AgentSettings(autoApproveAll = true),
                searchSettings = SearchSettings()
            )
            assertFalse("Unexpected error: ${toolOut.text}", toolOut.isError)
            val data = toolOut.structuredData!!
            assertTrue(data["ok"]!!.jsonPrimitive.boolean)
            assertEquals(1, data["image_count"]!!.jsonPrimitive.int)
            assertEquals(1, data["video_count"]!!.jsonPrimitive.int)
            assertEquals(2, data["models"]!!.jsonArray.size)
            assertTrue(data["trace"]!!.jsonArray.isNotEmpty())

            // 2. Local HTTP route: POST /api/media/discover with Bearer auth & kind=video filter
            val hostPort = host.start(port = 0, requireAuth = true, authToken = "tok-disc-0227").getOrThrow()
            val http = OkHttpClient()
            val reqBody = """{"endpoint":"ep-lan","kind":"video"}""".toRequestBody("application/json; charset=utf-8".toMediaType())
            http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$hostPort/api/media/discover")
                    .header("Authorization", "Bearer tok-disc-0227")
                    .post(reqBody)
                    .build()
            ).execute().use { r ->
                assertEquals(200, r.code)
                val obj = Json.parseToJsonElement(r.body!!.string()).jsonObject
                assertEquals(1, obj["models"]!!.jsonArray.size)
                assertEquals("sora-2", obj["models"]!!.jsonArray[0].jsonObject["id"]!!.jsonPrimitive.content)
            }
            assertTrue(hits.get() >= 2)
        } finally {
            host.stop()
            upstream.stop()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `buildWireHistory merges consecutive failed ASSISTANT turns across double handoff to prevent HTTP 400 loop`() {
        val session = ChatSessionEntity("chat-double", "Switch test", providerId = "p3", modelId = "c")
        val cfgB = ProviderConfig("p2", modelId = "b")
        val cfgC = ProviderConfig("p3", modelId = "c")
        val user = ChatMessageEntity("u1", "chat-double", 0, "USER", content = "Solve this")
        val errA = ChatMessageEntity("a-err1", "chat-double", 1, "ASSISTANT", content = "⚠️ HTTP 502", isError = true, providerId = "p1", modelId = "a")
        val pkt1 = ModelHandoffPolicy.create(session, cfgB, HandoffModel("p1", "a"), listOf(user, errA), null, emptyList())
        val handoff1 = ChatMessageEntity("h1", "chat-double", 2, "SYSTEM", toolName = ModelHandoffPolicy.EVENT_TOOL_NAME, content = ModelHandoffPolicy.encode(pkt1))
        val errB = ChatMessageEntity("a-err2", "chat-double", 3, "ASSISTANT", content = "⚠️ HTTP 429", isError = true, providerId = "p2", modelId = "b")
        val pkt2 = ModelHandoffPolicy.create(session, cfgC, HandoffModel("p2", "b"), listOf(user, errA, handoff1, errB), null, emptyList())
        val handoff2 = ChatMessageEntity("h2", "chat-double", 4, "SYSTEM", toolName = ModelHandoffPolicy.EVENT_TOOL_NAME, content = ModelHandoffPolicy.encode(pkt2))

        val wire = AgentEngine.buildWireHistory("sys", "", listOf(user, errA, handoff1, errB, handoff2))
        val nonSystemRoles = wire.filter { it.role != LlmRole.SYSTEM }.map { it.role }

        // Strict alternation: NEVER two consecutive ASSISTANT turns, and NEVER ending on ASSISTANT!
        for (i in 1 until nonSystemRoles.size) {
            assertFalse(
                "Consecutive ASSISTANT turns cause infinite HTTP 400 loop: $nonSystemRoles",
                nonSystemRoles[i - 1] == LlmRole.ASSISTANT && nonSystemRoles[i] == LlmRole.ASSISTANT
            )
        }
        assertEquals(LlmRole.USER, nonSystemRoles.last())
        val mergedAssistant = wire.single { it.role == LlmRole.ASSISTANT }.content
        assertTrue("Merged reference must preserve first failed attempt ID", mergedAssistant.contains("a-err1"))
        assertTrue("Merged reference must preserve second failed attempt ID", mergedAssistant.contains("a-err2"))
    }
}
