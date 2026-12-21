package com.forgemind.app

import android.content.ContextWrapper
import android.content.SharedPreferences
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.agent.LiveCapabilityAvailability
import com.forgemind.app.agent.ToolCatalog
import com.forgemind.app.agent.ToolPermissionGroup
import com.forgemind.app.agent.ToolPermissionPolicy
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.McpHostSettings
import com.forgemind.app.data.model.MediaApiProtocol
import com.forgemind.app.data.model.MediaEndpointConfig
import com.forgemind.app.data.model.MediaEndpointKind
import com.forgemind.app.data.model.MediaGenerationSettings
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.SearchSettings
import com.forgemind.app.data.model.WorkspaceEnvType
import com.forgemind.app.data.prefs.ConversationFeatureStore
import com.forgemind.app.mcp.ForgeMcpHostServer
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.media.ImageGenerationRequest
import com.forgemind.app.media.MediaGenerationEngine
import com.forgemind.app.media.VideoGenerationRequest
import com.forgemind.app.scheduling.SchedulePolicy
import com.forgemind.app.scheduling.ScheduleService
import com.forgemind.app.scheduling.ScheduledPrompt
import com.forgemind.app.ui.screens.settings.SettingsSearchCatalog
import com.forgemind.app.web.WebScraperEngine
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Discriminating regression tests for ForgeMind 0.2.26-alpha:
 * 1. Overlapping scheduled tasks enter a persistent FIFO queue (`STATUS_QUEUED`) and drain strictly in order
 *    when the active agent run finishes instead of being cancelled or dropped.
 * 2. API image generation (`OPENAI_IMAGES`, `OPENROUTER_CHAT_IMAGE`) via `media_generate_image` tool inherits
 *    linked provider keys, writes real bytes to workspace, and attaches `AttachmentKind.IMAGE` to chat.
 * 3. API video generation (`OPENAI_VIDEOS` async submit/poll/download + `CUSTOM_VIDEO_ASYNC` `poll_only_job_id`)
 *    produces `.mp4` files and `AttachmentKind.VIDEO` chat attachments.
 * 4. `localOnlyMode` blocks both cloud media endpoints AND external download URLs returned by LAN endpoints
 *    with `LOCAL_ONLY_BLOCKED` and zero external requests.
 * 5. `ForgeMcpHostServer` exposes Bearer-authenticated `/api/media/endpoints`, `/api/media/generate-image`,
 *    and OpenAI-compatible `/v1/images/generations` without leaking secrets.
 * 6. 84 built-in tools / 13 areas (`media`), `ToolCatalog`, `ToolPermissionPolicy`, `LiveCapabilityAvailability`,
 *    `SettingsSearchCatalog`, and `MediaGenerationSettings.sanitizedForDataStore()`.
 */
class Release0226FixesTests {

    private val samplePngBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
        0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
        0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
        0x54, 0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00,
        0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte()
    )

    private val sampleMp4Bytes = byteArrayOf(
        0x00, 0x00, 0x00, 0x18,
        'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
        'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte(),
        0x00, 0x00, 0x00, 0x00,
        'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte(),
        'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte()
    )

    private data class MockHttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String
    )

    private data class MockHttpResponse(
        val status: Int = 200,
        val contentType: String = "application/json",
        val body: ByteArray = ByteArray(0)
    )

    private class MiniLoopbackHttpServer(
        private val handler: (MockHttpRequest) -> MockHttpResponse
    ) {
        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = serverSocket.localPort
        @Volatile private var running = true
        private val thread = Thread {
            while (running && !serverSocket.isClosed) {
                val sock = try { serverSocket.accept() } catch (_: Throwable) { break }
                try {
                    sock.soTimeout = 5_000
                    val inp = BufferedInputStream(sock.getInputStream())
                    val headerBuf = ByteArrayOutputStream()
                    var prev3 = 0; var prev2 = 0; var prev1 = 0
                    while (true) {
                        val b = inp.read()
                        if (b == -1) break
                        headerBuf.write(b)
                        if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) break
                        prev3 = prev2; prev2 = prev1; prev1 = b
                    }
                    val headerText = headerBuf.toString(Charsets.UTF_8.name())
                    val lines = headerText.split("\r\n").filter { it.isNotEmpty() }
                    if (lines.isNotEmpty()) {
                        val parts = lines[0].split(" ")
                        val method = parts.getOrElse(0) { "GET" }
                        val rawTarget = parts.getOrElse(1) { "/" }
                        val path = rawTarget.substringBefore('?')
                        val headers = linkedMapOf<String, String>()
                        for (i in 1 until lines.size) {
                            val colon = lines[i].indexOf(':')
                            if (colon > 0) {
                                headers[lines[i].substring(0, colon).trim().lowercase()] =
                                    lines[i].substring(colon + 1).trim()
                            }
                        }
                        val contentLen = headers["content-length"]?.toIntOrNull() ?: 0
                        val bodyBytes = if (contentLen > 0) {
                            val buf = ByteArray(contentLen)
                            var read = 0
                            while (read < contentLen) {
                                val r = inp.read(buf, read, contentLen - read)
                                if (r <= 0) break
                                read += r
                            }
                            buf.copyOf(read)
                        } else ByteArray(0)
                        val resp = handler(
                            MockHttpRequest(method, path, headers, bodyBytes.toString(Charsets.UTF_8))
                        )
                        val reason = when (resp.status) {
                            200 -> "OK"
                            400 -> "Bad Request"
                            401 -> "Unauthorized"
                            404 -> "Not Found"
                            else -> "Status"
                        }
                        val out = sock.getOutputStream()
                        val head = buildString {
                            append("HTTP/1.1 ").append(resp.status).append(' ').append(reason).append("\r\n")
                            append("Content-Type: ").append(resp.contentType).append("\r\n")
                            append("Content-Length: ").append(resp.body.size).append("\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        out.write(head.toByteArray(Charsets.UTF_8))
                        if (resp.body.isNotEmpty()) out.write(resp.body)
                        out.flush()
                    }
                } catch (_: Throwable) {
                } finally {
                    runCatching { sock.close() }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        fun stop() {
            running = false
            runCatching { serverSocket.close() }
            runCatching { thread.join(1000) }
        }
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val map = linkedMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map.toMutableMap()
        override fun getString(key: String, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            @Suppress("UNCHECKED_CAST") (map[key] as? MutableSet<String>) ?: defValues
        override fun getInt(key: String, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val staged = linkedMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            private var cleared = false
            override fun putString(key: String, value: String?) = apply { staged[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { staged[key] = values }
            override fun putInt(key: String, value: Int) = apply { staged[key] = value }
            override fun putLong(key: String, value: Long) = apply { staged[key] = value }
            override fun putFloat(key: String, value: Float) = apply { staged[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { staged[key] = value }
            override fun remove(key: String) = apply { removed += key }
            override fun clear() = apply { cleared = true }
            override fun commit(): Boolean {
                if (cleared) map.clear()
                removed.forEach { map.remove(it) }
                staged.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
                return true
            }
            override fun apply() { commit() }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    private fun fakeContext(tempDir: File): ContextWrapper {
        val prefs = mutableMapOf<String, InMemorySharedPreferences>()
        return object : ContextWrapper(null) {
            override fun getFilesDir(): File = tempDir
            override fun getCacheDir(): File = File(tempDir, "cache").apply { mkdirs() }
            override fun getApplicationContext() = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                prefs.getOrPut(name) { InMemorySharedPreferences() }
        }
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
    fun `overlapping scheduled tasks queue in persistent FIFO order and drain sequentially once agent becomes idle`() = runBlocking {
        val tempDir = Files.createTempDirectory("fm_0226_sched_fifo").toFile()
        try {
            val ctx = fakeContext(tempDir)
            val store = ConversationFeatureStore(ctx)
            val agentBusy = AtomicBoolean(true)
            val dispatched = mutableListOf<String>()

            // Stub ForgeMindDatabase (not touched during enqueueDeferredOnBusy / drainNextQueuedIfIdle)
            val dbStub = Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(com.forgemind.app.data.db.ChatSessionDao::class.java)
            ) { _, _, _ -> null }
            assertNotNull(dbStub)

            val taskA = ScheduledPrompt(
                id = "sched-A",
                sessionId = "s-1",
                name = "Morning report",
                prompt = "Summarize overnight logs",
                kind = "daily",
                dateTime = "09:00",
                timeZone = "UTC",
                enabled = true,
                revision = 2,
                nextRunAt = 1_800_000_060_000L
            )
            val taskB = ScheduledPrompt(
                id = "sched-B",
                sessionId = "s-2",
                name = "Check builds",
                prompt = "Inspect CI status",
                kind = "daily",
                dateTime = "09:01",
                timeZone = "UTC",
                enabled = true,
                revision = 3,
                nextRunAt = 1_800_000_120_000L
            )
            val taskC = ScheduledPrompt(
                id = "sched-C",
                sessionId = "s-3",
                name = "Paused task",
                prompt = "Should be skipped after pause",
                kind = "daily",
                dateTime = "09:02",
                timeZone = "UTC",
                enabled = true,
                revision = 1,
                nextRunAt = 1_800_000_180_000L
            )
            store.saveSchedule(taskA)
            store.saveSchedule(taskB)
            store.saveSchedule(taskC)

            // Allocate ScheduleService via Unsafe/mock? No, db param is only dereferenced inside manage(); pass null-safe helper via reflection-free test subclass?
            // Actually ForgeMindDatabase is abstract class: create a minimal anonymous subclass of RoomDatabase? No, simpler: we can construct ScheduleService with a real in-memory Room DB or Mockito?
            // Better: verify ScheduleService using a lightweight subclass of ForgeMindDatabase only if abstract — let's use store + ScheduleService!
            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val dbImplClass = Class.forName("com.forgemind.app.data.db.ForgeMindDatabase_Impl")
            val dummyDb = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
                .let { unsafe ->
                    val alloc = unsafeClass.getMethod("allocateInstance", Class::class.java)
                    alloc.invoke(unsafe, dbImplClass) as com.forgemind.app.data.db.ForgeMindDatabase
                }

            val service = ScheduleService(
                context = ctx,
                store = store,
                db = dummyDb,
                isAgentRunningProvider = { agentBusy.get() },
                executeQueuedRun = { pending ->
                    dispatched += pending.occurrenceId
                    store.removePendingScheduleRun(pending.occurrenceId)
                }
            )

            // The tool reviewed a record which another writer removed before the commit.
            // Reject before WorkManager/Room, and never resurrect that deleted schedule.
            val removed=taskA.copy(id="removed-before-save",enabled=false)
            store.saveSchedule(removed);store.removeSchedule(removed.id)
            val deletedConflict=runCatching { service.save(removed,expectedRevision=removed.revision) }.exceptionOrNull()
            assertTrue(deletedConflict is com.forgemind.app.scheduling.ScheduleToolException)
            assertEquals("SCHEDULE_REVISION_CONFLICT",(deletedConflict as com.forgemind.app.scheduling.ScheduleToolException).problem.code)
            assertTrue(store.schedules.value.none {it.id==removed.id})
            val createConflict=runCatching {service.save(taskA,createOnly=true)}.exceptionOrNull()
            assertTrue(createConflict is com.forgemind.app.scheduling.ScheduleToolException)

            val occA = SchedulePolicy.occurrence(taskA)
            val occB = SchedulePolicy.occurrence(taskB)
            val occC = SchedulePolicy.occurrence(taskC)

            // All 3 overlap while agent is busy -> MUST queue in FIFO order, NEVER cancel
            val posA = service.enqueueDeferredOnBusy(taskA, occA, taskA.nextRunAt, isRunNow = false)
            val posB = service.enqueueDeferredOnBusy(taskB, occB, taskB.nextRunAt, isRunNow = false)
            val posADup = service.enqueueDeferredOnBusy(taskA, occA, taskA.nextRunAt, isRunNow = false)
            val posC = service.enqueueDeferredOnBusy(taskC, occC, taskC.nextRunAt, isRunNow = false)

            assertEquals(1, posA)
            assertEquals(2, posB)
            assertEquals("Duplicate overlap enqueue must stay idempotent at original position", 1, posADup)
            assertEquals(3, posC)
            assertEquals(3, store.pendingScheduleQueueSnapshot().size)

            // Verify durable persistence across process restart (fresh store reading from disk)
            val reloadedStore = ConversationFeatureStore(ctx)
            assertEquals(listOf(occA, occB, occC), reloadedStore.pendingScheduleQueueSnapshot().map { it.occurrenceId })

            // Both regular schedules must visibly report QUEUED + queued_after_active_run (not WAITING or CANCELLED)
            val savedA = store.schedules.value.first { it.id == "sched-A" }
            assertEquals(SchedulePolicy.STATUS_QUEUED, savedA.lastStatus)
            assertEquals(SchedulePolicy.REASON_QUEUED_AFTER_ACTIVE_RUN, savedA.blockedReason)
            assertTrue("Overlapping schedule must remain enabled", savedA.enabled)

            // While agent is still busy, drain MUST do nothing and preserve queue
            assertNull(service.drainNextQueuedIfIdle())
            assertTrue(dispatched.isEmpty())
            assertEquals(3, store.pendingScheduleQueueSnapshot().size)

            // User pauses taskC before idle -> must be skipped automatically when reached
            store.replaceSchedule(taskC.copy(enabled = false, revision = taskC.revision + 1), taskC.revision)

            // Agent finishes current turn -> becomes idle!
            agentBusy.set(false)
            val first = service.drainNextQueuedIfIdle()
            assertEquals(occA, first?.occurrenceId)
            val second = service.drainNextQueuedIfIdle()
            assertEquals(occB, second?.occurrenceId)
            val third = service.drainNextQueuedIfIdle()
            assertNull("Paused/stale taskC must be dropped instead of executed", third)

            assertEquals(listOf(occA, occB), dispatched)
            assertTrue("FIFO queue should be completely drained", store.pendingScheduleQueueSnapshot().isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `media_generate_image works via chat tool for OpenAI Images and OpenRouter Chat Image and attaches PNG to chat`() = runBlocking {
        val tempDir = Files.createTempDirectory("fm_0226_img").toFile()
        val lastAuthHeader = AtomicReference<String?>()
        val b64Png = Base64.getEncoder().encodeToString(samplePngBytes)
        val server = MiniLoopbackHttpServer { req ->
            when (req.path) {
                "/v1/images/generations" -> {
                    lastAuthHeader.set(req.headers["authorization"])
                    MockHttpResponse(
                        status = 200,
                        body = """{"created":1700000000,"data":[{"b64_json":"$b64Png","revised_prompt":"Neon cyberpunk cat"}]}""".toByteArray()
                    )
                }
                "/v1/chat/completions" -> MockHttpResponse(
                    status = 200,
                    body = """{"choices":[{"message":{"role":"assistant","content":"Done","images":[{"image_url":{"url":"data:image/png;base64,$b64Png"}}]}}]}""".toByteArray()
                )
                else -> MockHttpResponse(status = 404)
            }
        }
        val port = server.port

        try {
            val ctx = fakeContext(tempDir)
            val bridge = TermuxBridge(ctx)
            val wm = WorkspaceManager(ctx, bridge, noopSnapshotDao())
            val providers = mapOf(
                "openai" to ProviderConfig(providerId = "openai", apiKeysRaw = "sk-linked-openai-999"),
                "openrouter" to ProviderConfig(providerId = "openrouter", apiKeysRaw = "sk-linked-or-888")
            )
            val mediaSettings = MediaGenerationSettings(
                endpoints = listOf(
                    MediaEndpointConfig(
                        id = "ep-oai",
                        name = "Local Mock OpenAI Image",
                        kind = MediaEndpointKind.IMAGE,
                        protocol = MediaApiProtocol.OPENAI_IMAGES,
                        enabled = true,
                        isDefault = true,
                        linkedProviderId = "openai",
                        baseUrl = "http://127.0.0.1:$port/v1/images/generations",
                        modelId = "gpt-image-1"
                    ),
                    MediaEndpointConfig(
                        id = "ep-or",
                        name = "Local Mock OpenRouter Image",
                        kind = MediaEndpointKind.IMAGE,
                        protocol = MediaApiProtocol.OPENROUTER_CHAT_IMAGE,
                        enabled = true,
                        isDefault = false,
                        linkedProviderId = "openrouter",
                        baseUrl = "http://127.0.0.1:$port/v1/chat/completions",
                        modelId = "google/gemini-2.5-flash-image-preview"
                    )
                )
            )
            val engine = MediaGenerationEngine(
                workspaceManager = wm,
                mediaSettingsProvider = { mediaSettings },
                providerConfigsProvider = { providers },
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

            // 1. Default OpenAI Images call through the exact chat tool pipeline
            val out1 = registry.execute(
                toolName = "media_generate_image",
                argsJson = """{"prompt":"cyberpunk cat","size":"1024x1024"}""",
                defaultEnv = WorkspaceEnvType.INTERNAL,
                internalProject = "default",
                sessionId = "s-chat-1",
                messageId = "m-1",
                agentSettings = AgentSettings(autoApproveAll = true),
                searchSettings = SearchSettings()
            )
            assertFalse("Unexpected error: ${out1.text}", out1.isError)
            assertEquals("Bearer sk-linked-openai-999", lastAuthHeader.get())
            assertEquals(1, out1.outgoingAttachments.size)
            val att = out1.outgoingAttachments.first()
            assertEquals(AttachmentKind.IMAGE, att.kind)
            assertEquals("image/png", att.mimeType)
            assertTrue(att.isFromAssistant)
            assertArrayEquals(samplePngBytes, File(att.localPath).readBytes())
            val savedPath = out1.structuredData!!["files"]!!.jsonArray[0].jsonObject["path"]!!.jsonPrimitive.content
            assertTrue(savedPath.startsWith("_temp/media/img_"))
            val savedBytes = wm.readRawBytes(WorkspaceEnvType.INTERNAL, savedPath).getOrThrow()
            assertArrayEquals(samplePngBytes, savedBytes)

            // 2. OpenRouter chat/completions image generation by endpoint ID
            val out2 = registry.execute(
                toolName = "media_generate_image",
                argsJson = """{"prompt":"mountain sunrise","endpoint":"ep-or","attach_to_chat":false}""",
                defaultEnv = WorkspaceEnvType.INTERNAL,
                internalProject = "default",
                sessionId = "s-chat-1",
                messageId = "m-2",
                agentSettings = AgentSettings(autoApproveAll = true),
                searchSettings = SearchSettings()
            )
            assertFalse("Unexpected OpenRouter error: ${out2.text}", out2.isError)
            assertTrue("attach_to_chat=false must produce 0 chat attachments", out2.outgoingAttachments.isEmpty())
            assertEquals("ep-or", out2.structuredData!!["endpoint_id"]!!.jsonPrimitive.content)
        } finally {
            server.stop()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `media_generate_video handles async submit-poll-download and poll_only_job_id resumption`() = runBlocking {
        val tempDir = Files.createTempDirectory("fm_0226_vid").toFile()
        val pollCount = AtomicInteger(0)
        val customSubmitCount = AtomicInteger(0)
        val portHolder = AtomicInteger(0)
        val server = MiniLoopbackHttpServer { req ->
            when {
                req.method == "POST" && req.path == "/v1/videos" -> MockHttpResponse(
                    status = 200,
                    body = """{"id":"vid-job-42","status":"queued"}""".toByteArray()
                )
                req.method == "GET" && req.path == "/v1/videos/vid-job-42" -> {
                    val n = pollCount.incrementAndGet()
                    val status = if (n == 1) "in_progress" else "completed"
                    MockHttpResponse(
                        status = 200,
                        body = """{"id":"vid-job-42","status":"$status"}""".toByteArray()
                    )
                }
                req.method == "GET" && req.path == "/v1/videos/vid-job-42/content" -> MockHttpResponse(
                    status = 200,
                    contentType = "video/mp4",
                    body = sampleMp4Bytes
                )
                req.path == "/custom/submit" -> {
                    customSubmitCount.incrementAndGet()
                    MockHttpResponse(status = 200, body = """{"request_id":"should-not-run"}""".toByteArray())
                }
                req.path == "/custom/status/custom-99" -> MockHttpResponse(
                    status = 200,
                    body = """{"status":"done","result":{"clip":{"url":"http://127.0.0.1:${portHolder.get()}/custom/download.mp4"}}}""".toByteArray()
                )
                req.path == "/custom/download.mp4" -> MockHttpResponse(
                    status = 200,
                    contentType = "video/mp4",
                    body = sampleMp4Bytes
                )
                else -> MockHttpResponse(status = 404)
            }
        }
        val port = server.port
        portHolder.set(port)

        try {
            val ctx = fakeContext(tempDir)
            val bridge = TermuxBridge(ctx)
            val wm = WorkspaceManager(ctx, bridge, noopSnapshotDao())
            val mediaSettings = MediaGenerationSettings(
                endpoints = listOf(
                    MediaEndpointConfig(
                        id = "vid-sora",
                        name = "Mock Sora",
                        kind = MediaEndpointKind.VIDEO,
                        protocol = MediaApiProtocol.OPENAI_VIDEOS,
                        enabled = true,
                        isDefault = true,
                        baseUrl = "http://127.0.0.1:$port/v1/videos",
                        modelId = "sora-2"
                    ),
                    MediaEndpointConfig(
                        id = "vid-custom",
                        name = "Mock Custom Video",
                        kind = MediaEndpointKind.VIDEO,
                        protocol = MediaApiProtocol.CUSTOM_VIDEO_ASYNC,
                        enabled = true,
                        baseUrl = "http://127.0.0.1:$port/custom/submit",
                        statusUrlTemplate = "http://127.0.0.1:$port/custom/status/{id}",
                        outputJsonPath = "result.clip.url"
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

            // 1. OpenAI Videos submit -> poll (in_progress) -> poll (completed) -> download
            val res1 = engine.generateVideo(
                VideoGenerationRequest(
                    prompt = "ocean waves at sunset",
                    waitTimeoutSeconds = 12,
                    attachToChat = true
                )
            )
            assertTrue("Expected video success, got ${res1.errorCode}: ${res1.error}", res1.ok)
            assertEquals("COMPLETED", res1.status)
            assertEquals("vid-job-42", res1.jobId)
            assertTrue("Expected >= 2 polls", pollCount.get() >= 2)
            assertEquals(1, res1.files.size)
            assertEquals("video/mp4", res1.files[0].mimeType)
            assertEquals(AttachmentKind.VIDEO, res1.files[0].attachment?.kind)
            assertArrayEquals(sampleMp4Bytes, wm.readRawBytes(WorkspaceEnvType.INTERNAL, res1.files[0].workspacePath).getOrThrow())

            // 2. Custom async resume via poll_only_job_id MUST NOT re-submit
            val res2 = engine.generateVideo(
                VideoGenerationRequest(
                    endpointQuery = "vid-custom",
                    pollOnlyJobId = "custom-99",
                    waitTimeoutSeconds = 12,
                    attachToChat = false
                )
            )
            assertTrue("Expected poll_only success, got ${res2.errorCode}: ${res2.error}", res2.ok)
            assertEquals(0, customSubmitCount.get())
            assertArrayEquals(sampleMp4Bytes, wm.readRawBytes(WorkspaceEnvType.INTERNAL, res2.files[0].workspacePath).getOrThrow())
        } finally {
            server.stop()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `localOnlyMode blocks both cloud media endpoints and external download URLs with zero leaks`() = runBlocking {
        val tempDir = Files.createTempDirectory("fm_0226_localonly").toFile()
        val server = MiniLoopbackHttpServer { req ->
            if (req.path == "/lan-evil-redirect") {
                MockHttpResponse(
                    status = 200,
                    body = """{"data":[{"url":"https://cdn.example.com/secret.png"}]}""".toByteArray()
                )
            } else {
                MockHttpResponse(status = 404)
            }
        }
        val port = server.port

        try {
            val ctx = fakeContext(tempDir)
            val bridge = TermuxBridge(ctx)
            val wm = WorkspaceManager(ctx, bridge, noopSnapshotDao())
            val mediaSettings = MediaGenerationSettings(
                endpoints = listOf(
                    MediaEndpointConfig(
                        id = "cloud-oai",
                        name = "Cloud OpenAI",
                        kind = MediaEndpointKind.IMAGE,
                        protocol = MediaApiProtocol.OPENAI_IMAGES,
                        enabled = true,
                        isDefault = true,
                        apiKey = "sk-test-cloud",
                        baseUrl = "https://api.openai.com/v1/images/generations"
                    ),
                    MediaEndpointConfig(
                        id = "lan-img",
                        name = "LAN Image",
                        kind = MediaEndpointKind.IMAGE,
                        protocol = MediaApiProtocol.OPENAI_IMAGES,
                        enabled = true,
                        baseUrl = "http://127.0.0.1:$port/lan-evil-redirect"
                    )
                )
            )
            val engine = MediaGenerationEngine(
                workspaceManager = wm,
                mediaSettingsProvider = { mediaSettings },
                providerConfigsProvider = { emptyMap() },
                isLocalOnlyMode = { true },
                baseHttpClient = OkHttpClient()
            )

            // Cloud endpoint blocked upfront
            val blockedCloud = engine.generateImage(ImageGenerationRequest(prompt = "test", endpointQuery = "cloud-oai"))
            assertFalse(blockedCloud.ok)
            assertEquals("LOCAL_ONLY_BLOCKED", blockedCloud.errorCode)

            // LAN endpoint returning external CDN URL blocked before downloading
            val blockedDownload = engine.generateImage(ImageGenerationRequest(prompt = "test", endpointQuery = "lan-img"))
            assertFalse(blockedDownload.ok)
            assertEquals("LOCAL_ONLY_BLOCKED", blockedDownload.errorCode)

            // Status JSON reports cloud endpoint as blocked_by_local_only_mode and never leaks key
            val statusJson = engine.buildEndpointsStatusJson().toString()
            assertTrue(statusJson.contains("blocked_by_local_only_mode"))
            assertFalse("API key must NEVER appear in media_endpoints status", statusJson.contains("sk-test-cloud"))
        } finally {
            server.stop()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `ForgeMcpHostServer exposes authenticated local media endpoints and OpenAI-compatible v1 images facade`() = runBlocking {
        val tempDir = Files.createTempDirectory("fm_0226_http").toFile()
        val b64Png = Base64.getEncoder().encodeToString(samplePngBytes)
        val upstream = MiniLoopbackHttpServer { req ->
            if (req.path == "/gen") {
                MockHttpResponse(status = 200, body = """{"images":["$b64Png"]}""".toByteArray())
            } else {
                MockHttpResponse(status = 404)
            }
        }
        val upstreamPort = upstream.port

        val ctx = fakeContext(tempDir)
        val bridge = TermuxBridge(ctx)
        val wm = WorkspaceManager(ctx, bridge, noopSnapshotDao())
        val mediaSettings = MediaGenerationSettings(
            endpoints = listOf(
                MediaEndpointConfig(
                    id = "lan-venice",
                    name = "Mock LAN Image",
                    kind = MediaEndpointKind.IMAGE,
                    protocol = MediaApiProtocol.VENICE_IMAGE,
                    enabled = true,
                    isDefault = true,
                    apiKey = "secret-must-stay-hidden",
                    baseUrl = "http://127.0.0.1:$upstreamPort/gen",
                    modelId = "fluently-xl"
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
            val port = host.start(
                port = 0,
                requireAuth = true,
                authToken = "media-tok-0226",
                exposeShellAndWrite = true
            ).getOrThrow()
            val http = OkHttpClient()

            // Unauthenticated -> 401
            http.newCall(Request.Builder().url("http://127.0.0.1:$port/api/media/endpoints").get().build()).execute().use { r ->
                assertEquals(401, r.code)
            }

            // Authenticated GET /api/media/endpoints -> 200, 1 ready image endpoint, zero secrets
            http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/api/media/endpoints")
                    .header("Authorization", "Bearer media-tok-0226")
                    .get()
                    .build()
            ).execute().use { r ->
                assertEquals(200, r.code)
                val body = r.body!!.string()
                assertFalse(body.contains("secret-must-stay-hidden"))
                val obj = Json.parseToJsonElement(body).jsonObject
                assertEquals(1, obj["ready_image_endpoints"]!!.jsonPrimitive.int)
            }

            // Authenticated POST /v1/images/generations -> OpenAI-compatible b64_json output
            val reqBody = """{"prompt":"sunset lighthouse"}""".toRequestBody("application/json; charset=utf-8".toMediaType())
            http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$port/v1/images/generations")
                    .header("Authorization", "Bearer media-tok-0226")
                    .post(reqBody)
                    .build()
            ).execute().use { r ->
                assertEquals(200, r.code)
                val obj = Json.parseToJsonElement(r.body!!.string()).jsonObject
                val returnedB64 = obj["data"]!!.jsonArray[0].jsonObject["b64_json"]!!.jsonPrimitive.content
                assertArrayEquals(samplePngBytes, Base64.getDecoder().decode(returnedB64))
            }
        } finally {
            host.stop()
            upstream.stop()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `catalog registers 85 tools across 13 areas with media permissions, sanitization, and availability gates`() = runBlocking {
        val rawCfg = MediaGenerationSettings(
            endpoints = listOf(
                MediaEndpointConfig.preset(MediaApiProtocol.OPENAI_IMAGES).copy(apiKey = "sk-top-secret")
            )
        )
        val sanitized = rawCfg.sanitizedForDataStore()
        assertTrue("DataStore JSON must never store dedicated media API keys", sanitized.endpoints.all { it.apiKey.isEmpty() })

        val tempDir = Files.createTempDirectory("fm_0226_cat").toFile()
        try {
            val ctx = fakeContext(tempDir)
            val bridge = TermuxBridge(ctx)
            val registry = AgentToolRegistry(
                workspaceManager = WorkspaceManager(ctx, bridge, noopSnapshotDao()),
                termuxBridge = bridge,
                mcpManager = McpClientManager(noopMcpDao(), bridge, File(tempDir, "chat_files").apply { mkdirs() }),
                webScraper = WebScraperEngine(ctx)
            )
            val specs = registry.buildToolSpecs(AgentSettings(autoApproveAll = true))
            assertEquals(85, specs.size)
            assertEquals(13, AgentToolRegistry.AREA_TITLES.size)
            assertTrue("media" in AgentToolRegistry.AREA_TITLES)
            assertEquals("media", AgentToolRegistry.toolArea("media_endpoints"))
            assertEquals("media", AgentToolRegistry.toolArea("media_generate_image"))
            assertEquals("media", AgentToolRegistry.toolArea("media_generate_video"))

            // Permission & MCP Host fail-closed invariants
            assertEquals(setOf(ToolPermissionGroup.READ), ToolPermissionPolicy.groups("media_endpoints"))
            assertEquals(setOf(ToolPermissionGroup.CHAT, ToolPermissionGroup.WRITE), ToolPermissionPolicy.groups("media_generate_image"))
            assertEquals(setOf(ToolPermissionGroup.CHAT, ToolPermissionGroup.WRITE), ToolPermissionPolicy.groups("media_generate_video"))
            assertTrue("media_generate_image" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)
            assertTrue("media_generate_video" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)
            assertFalse("media_endpoints" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)

            // ToolCatalog contracts
            val imgCat = Json.parseToJsonElement(ToolCatalog.render(specs, emptyMap(), name = "media_generate_image")).jsonObject
            assertTrue(imgCat["result_contract"]!!.jsonPrimitive.content.contains("localOnlyMode"))
            val vidCat = Json.parseToJsonElement(ToolCatalog.render(specs, emptyMap(), name = "media_generate_video")).jsonObject
            assertTrue(vidCat["result_contract"]!!.jsonPrimitive.content.contains("poll_only_job_id"))

            // LiveCapabilityAvailability gates generation when 0 ready, keeps media_endpoints open
            val noMedia = LiveCapabilityAvailability(readyImageEndpoints = 0, readyVideoEndpoints = 0)
            assertNull(noMedia.unavailableReasonForTool("media_endpoints"))
            assertNotNull(noMedia.unavailableReasonForTool("media_generate_image"))
            assertNotNull(noMedia.unavailableReasonForTool("media_generate_video"))

            val withImgOnly = LiveCapabilityAvailability(readyImageEndpoints = 1, readyVideoEndpoints = 0)
            assertNull(withImgOnly.unavailableReasonForTool("media_generate_image"))
            assertNotNull(withImgOnly.unavailableReasonForTool("media_generate_video"))
            assertTrue(withImgOnly.formatPromptSummary().contains("media(image=1)"))

            // SettingsSearchCatalog indexes media_gen
            assertTrue(SettingsSearchCatalog.entries.any { it.id == "media_gen" && it.target == "MEDIA_GEN" })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `media_generate_image respects per-endpoint maxImagesPerRequest and exposes it in media_endpoints`() = runBlocking {
        val tempDir = Files.createTempDirectory("fm_0229_maximg").toFile()
        val seenN = AtomicReference<Int?>(null)
        val b64Png = Base64.getEncoder().encodeToString(samplePngBytes)
        val server = MiniLoopbackHttpServer { req ->
            val obj = Json.parseToJsonElement(req.body).jsonObject
            seenN.set(obj["n"]?.jsonPrimitive?.content?.toIntOrNull())
            MockHttpResponse(
                status = 200,
                body = """{"created":1700000000,"data":[{"b64_json":"$b64Png"}]}""".toByteArray()
            )
        }
        val port = server.port
        try {
            val ctx = fakeContext(tempDir)
            val bridge = TermuxBridge(ctx)
            val wm = WorkspaceManager(ctx, bridge, noopSnapshotDao())
            val mediaSettings = MediaGenerationSettings(
                endpoints = listOf(
                    MediaEndpointConfig(
                        id = "ep-classic",
                        name = "Classic 4-Max",
                        kind = MediaEndpointKind.IMAGE,
                        protocol = MediaApiProtocol.OPENAI_IMAGES,
                        enabled = true,
                        isDefault = true,
                        baseUrl = "http://127.0.0.1:$port/v1/images/generations",
                        modelId = "gpt-image-1",
                        maxImagesPerRequest = 4
                    ),
                    MediaEndpointConfig(
                        id = "ep-bridge",
                        name = "Venice Bridge 30-Max",
                        kind = MediaEndpointKind.IMAGE,
                        protocol = MediaApiProtocol.OPENAI_IMAGES,
                        enabled = true,
                        isDefault = false,
                        baseUrl = "http://127.0.0.1:$port/v1/images/generations",
                        modelId = "venice-agent",
                        maxImagesPerRequest = 30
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

            // Verify buildEndpointsStatusJson reports each endpoint's individual max_images_per_request
            val summary = engine.buildEndpointsStatusJson()
            assertEquals("configuration_only", summary["readiness_scope"]!!.jsonPrimitive.content)
            assertEquals("not_probed", summary["network_reachability"]!!.jsonPrimitive.content)
            assertTrue(summary["endpoints"]!!.jsonArray.all {it.jsonObject["network_reachability"]!!.jsonPrimitive.content == "not_probed"})
            val eps = summary["endpoints"]!!.jsonArray
            val byId = eps.associate {
                it.jsonObject["id"]!!.jsonPrimitive.content to it.jsonObject["max_images_per_request"]!!.jsonPrimitive.content.toIntOrNull()
            }
            assertEquals(4, byId["ep-classic"])
            assertEquals(30, byId["ep-bridge"])

            // Classic endpoint (max 4) clamps count=10 -> n=4
            val resClassic = engine.generateImage(ImageGenerationRequest(prompt = "cat", endpointQuery = "ep-classic", count = 10, attachToChat = false))
            assertTrue(resClassic.ok)
            assertEquals(4, seenN.get())

            // Bridge endpoint (max 30) forwards count=10 -> n=10 without clamping
            val resBridge = engine.generateImage(ImageGenerationRequest(prompt = "cat", endpointQuery = "ep-bridge", count = 10, attachToChat = false))
            assertTrue(resBridge.ok)
            assertEquals(10, seenN.get())

            // Bridge endpoint (max 30) clamps count=99 -> n=30
            val resBridgeCap = engine.generateImage(ImageGenerationRequest(prompt = "cat", endpointQuery = "ep-bridge", count = 99, attachToChat = false))
            assertTrue(resBridgeCap.ok)
            assertEquals(30, seenN.get())
        } finally {
            server.stop()
            tempDir.deleteRecursively()
        }
    }

    @Test fun `reviewed schedule CAS never overwrites deletes or queues against a changed revision`() {
        val dir=Files.createTempDirectory("fm-schedule-review-cas").toFile()
        try {
            val context=fakeContext(dir);val store=ConversationFeatureStore(context)
            val old=com.forgemind.app.scheduling.ScheduledPrompt("review-cas","s","Test","old",dateTime="2050-01-01T10:00:00Z",enabled=false,revision=4)
            store.saveSchedule(old)
            val current=old.copy(prompt="new",revision=5)
            assertTrue(store.replaceSchedule(current,4))
            assertFalse(store.createScheduleIfAbsent(old));assertFalse(store.replaceSchedule(old.copy(prompt="lost"),4))
            store.enqueuePendingScheduleRun(com.forgemind.app.scheduling.PendingScheduledRun("existing",old.id,5,0))
            assertFalse(store.removeScheduleIfRevision(old.id,4));assertEquals(1,store.pendingScheduleQueueSnapshot().size)
            val stale=com.forgemind.app.scheduling.PendingScheduledRun("stale",old.id,4,0,isRunNow=true)
            val run=com.forgemind.app.scheduling.ScheduledRun("stale",old.id,isRunNow=true)
            assertNull(store.enqueueReviewedScheduleRun(stale,run));assertTrue(store.runsForTask(old.id).isEmpty())
            val fresh=stale.copy(occurrenceId="fresh",revision=5)
            assertEquals(2,store.enqueueReviewedScheduleRun(fresh,run.copy(id="fresh")))
            val loaded=ConversationFeatureStore(context)
            assertEquals("new",loaded.schedules.value.single().prompt);assertEquals(5L,loaded.schedules.value.single().revision)
            assertEquals(2,loaded.pendingScheduleQueueSnapshot().size);assertEquals("fresh",loaded.runsForTask(old.id).single().id)
            assertTrue(store.removeScheduleIfRevision(old.id,5));assertTrue(store.schedules.value.isEmpty());assertTrue(store.pendingScheduleQueueSnapshot().isEmpty())
        } finally {dir.deleteRecursively()}
    }

}
