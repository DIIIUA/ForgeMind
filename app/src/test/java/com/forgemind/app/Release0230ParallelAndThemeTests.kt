package com.forgemind.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.forgemind.app.agent.AgentEngine
import com.forgemind.app.agent.codemode.CodeModeDeadlineContext
import com.forgemind.app.agent.codemode.CodeModeEngine
import com.forgemind.app.agent.tasks.TaskPauseGate
import com.forgemind.app.agent.tasks.TaskRunContext
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.MediaApiProtocol
import com.forgemind.app.data.model.MediaEndpointConfig
import com.forgemind.app.data.model.MediaEndpointKind
import com.forgemind.app.data.model.MediaGenerationSettings
import com.forgemind.app.data.model.ThemePalettes
import com.forgemind.app.data.model.ToolCallInfo
import com.forgemind.app.data.model.UiThemeSettings
import com.forgemind.app.media.ImageGenerationRequest
import com.forgemind.app.media.MediaGenerationEngine
import com.forgemind.app.media.VideoGenerationRequest
import com.forgemind.app.ui.screens.settings.UI_THEME_PRESETS
import com.forgemind.app.ui.theme.ForgeColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.File
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.pow

class Release0230ParallelAndThemeTests {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private class TinyLoopbackServer(
        private val handler: (method: String, path: String) -> Pair<Int, ByteArray>
    ) {
        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = serverSocket.localPort
        private val running = AtomicBoolean(true)
        private val acceptThread = Thread {
            while (running.get()) {
                val sock = try { serverSocket.accept() } catch (_: Exception) { break }
                Thread {
                    sock.use { s ->
                        s.soTimeout = 10_000
                        val input = BufferedInputStream(s.getInputStream())
                        val sb = StringBuilder()
                        while (true) {
                            val b = input.read()
                            if (b < 0) break
                            sb.append(b.toChar())
                            if (sb.endsWith("\r\n\r\n")) break
                        }
                        val firstLine = sb.toString().lineSequence().firstOrNull().orEmpty()
                        val parts = firstLine.split(" ")
                        val method = parts.getOrNull(0).orEmpty()
                        val path = parts.getOrNull(1).orEmpty().substringBefore("?")
                        val contentLen = sb.toString().lineSequence()
                            .firstOrNull { it.lowercase().startsWith("content-length:") }
                            ?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
                        if (contentLen > 0) {
                            val skipBuf = ByteArray(contentLen)
                            var read = 0
                            while (read < contentLen) {
                                val r = input.read(skipBuf, read, contentLen - read)
                                if (r <= 0) break
                                read += r
                            }
                        }
                        val (code, body) = handler(method, path)
                        val header = "HTTP/1.1 $code OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                        runCatching {
                            s.getOutputStream().write(header.toByteArray(Charsets.ISO_8859_1))
                            s.getOutputStream().write(body)
                            s.getOutputStream().flush()
                        }
                    }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }

        fun stop() {
            running.set(false)
            runCatching { serverSocket.close() }
        }
    }

    private fun fakeContext(rootDir: File): Context {
        val filesDir = File(rootDir, "files").apply { mkdirs() }
        val cacheDir = File(rootDir, "cache").apply { mkdirs() }
        val prefs = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getString" -> args?.getOrNull(1)
                "getBoolean" -> args?.getOrNull(1) ?: false
                "getInt" -> args?.getOrNull(1) ?: 0
                "getLong" -> args?.getOrNull(1) ?: 0L
                "getAll" -> emptyMap<String, Any>()
                else -> null
            }
        } as SharedPreferences
        return object : ContextWrapper(null) {
            override fun getFilesDir(): File = filesDir
            override fun getCacheDir(): File = cacheDir
            override fun getApplicationContext(): Context = this
            override fun getPackageName(): String = "com.forgemind.app.test"
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
        }
    }

    private fun noopSnapshotDao(): FileSnapshotDao = object : FileSnapshotDao {
        override fun observeForSession(sessionId: String): kotlinx.coroutines.flow.Flow<List<FileSnapshotEntity>> =
            kotlinx.coroutines.flow.MutableStateFlow(emptyList())
        override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> = emptyList()
        override suspend fun getById(id: String): FileSnapshotEntity? = null
        override suspend fun upsert(snapshot: FileSnapshotEntity) {}
        override suspend fun markRestored(id: String) {}
    }

    private fun luminance(hex: String): Double {
        val clean = hex.removePrefix("#")
        fun channel(i: Int): Double {
            val c = clean.substring(i, i + 2).toInt(16) / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(0) + 0.7152 * channel(2) + 0.0722 * channel(4)
    }

    private fun contrast(a: String, b: String): Double {
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test
    fun `legacy AgentSettings JSON defaults maxParallelChats to 3 and preserves custom values`() {
        val legacy = json.decodeFromString(AgentSettings.serializer(), """{"maxTurns":20}""")
        assertEquals(3, legacy.maxParallelChats)

        val custom = json.encodeToString(AgentSettings.serializer(), AgentSettings(maxParallelChats = 6))
        val decoded = json.decodeFromString(AgentSettings.serializer(), custom)
        assertEquals(6, decoded.maxParallelChats)
    }

    @Test
    fun `all curated 0_2_30 studio theme presets resolve palettes with readable contrast and secondary accent`() {
        val expectedIds = setOf(
            ThemePalettes.SOFT_GRAPHITE_ID,
            ThemePalettes.OBSIDIAN_INDIGO_ID,
            ThemePalettes.MIDNIGHT_EMERALD_ID,
            ThemePalettes.ROYAL_AMETHYST_ID,
            ThemePalettes.COPPER_ESPRESSO_ID,
            ThemePalettes.NORDIC_FROST_ID,
            ThemePalettes.ROSE_QUARTZ_ID,
            ThemePalettes.OLED_BLACK_ID,
            ThemePalettes.SAGE_ID,
            ThemePalettes.WARM_DUSK_ID
        )
        val presetIds = UI_THEME_PRESETS.map { it.id }.toSet()
        expectedIds.forEach { id ->
            assertTrue("Missing preset $id in UI_THEME_PRESETS", id in presetIds)
        }

        val newThemeIds = setOf(
            ThemePalettes.OBSIDIAN_INDIGO_ID,
            ThemePalettes.MIDNIGHT_EMERALD_ID,
            ThemePalettes.ROYAL_AMETHYST_ID,
            ThemePalettes.COPPER_ESPRESSO_ID,
            ThemePalettes.NORDIC_FROST_ID,
            ThemePalettes.ROSE_QUARTZ_ID,
            ThemePalettes.OLED_BLACK_ID
        )
        UI_THEME_PRESETS.filter { it.id in newThemeIds }.forEach { preset ->
            val theme = UiThemeSettings(
                presetId = preset.id,
                bgDeepHex = preset.bgDeepHex,
                surfaceDarkHex = preset.surfaceDarkHex,
                surfaceCardHex = preset.surfaceCardHex,
                userBubbleHex = preset.userBubbleHex,
                aiBubbleHex = preset.aiBubbleHex,
                accentHex = preset.accentHex,
                borderHex = preset.borderHex
            )
            val palette = ThemePalettes.resolve(theme)
            assertNotNull("Expected secondaryAccent for ${preset.id}", palette.secondaryAccent)
            assertTrue("primary contrast ${preset.id}", contrast(palette.textPrimary, preset.surfaceCardHex) >= 7.0)
            assertTrue("secondary contrast ${preset.id}", contrast(palette.textSecondary, preset.surfaceCardHex) >= 4.5)
            assertTrue("tertiary contrast ${preset.id}", contrast(palette.textTertiary, preset.surfaceCardHex) >= 4.0)
            listOf(palette.success, palette.warning, palette.danger).forEach { statusHex ->
                assertTrue("status $statusHex contrast ${preset.id}", contrast(statusHex, preset.surfaceCardHex) >= 4.5)
            }

            ForgeColors.applyTheme(theme)
            assertTrue("AccentGlow alpha > 0", ForgeColors.AccentGlow.alpha > 0f)
        }
        ForgeColors.applyTheme(UiThemeSettings())
    }

    @Test
    fun `code mode max timeout supports 10 minute renders and video default supports long renders`() {
        assertEquals(600_000L, CodeModeEngine.MAX_TIMEOUT_MS)
        assertEquals(180, VideoGenerationRequest.DEFAULT_VIDEO_WAIT_TIMEOUT_SECONDS)
    }

    @Test
    fun `expected media poll turn exempts repeated poll_only_job_id calls from loop warning`() {
        val pollTurn = listOf(
            ToolCallInfo(
                id = "tc1",
                name = "media_generate_video",
                argumentsJson = """{"poll_only_job_id":"job-123","endpoint":"vid-1"}"""
            )
        )
        assertTrue(AgentEngine.isExpectedMediaPollTurn(pollTurn))

        val freshSubmitTurn = listOf(
            ToolCallInfo(
                id = "tc2",
                name = "media_generate_video",
                argumentsJson = """{"prompt":"sunset waves","endpoint":"vid-1"}"""
            )
        )
        assertFalse(AgentEngine.isExpectedMediaPollTurn(freshSubmitTurn))

        val mixedTurn = pollTurn + ToolCallInfo(id = "tc3", name = "list_files", argumentsJson = "{}")
        assertFalse(AgentEngine.isExpectedMediaPollTurn(mixedTurn))
        assertFalse(AgentEngine.isExpectedMediaPollTurn(emptyList()))
    }

    @Test
    fun `video generation inside CodeModeDeadlineContext yields IN_PROGRESS with job_id before script timeout`() = runBlocking {
        val tempDir = Files.createTempDirectory("fm_0230_cm_deadline").toFile()
        val server = TinyLoopbackServer { method, path ->
            if (method == "POST" && path == "/v1/videos") {
                200 to """{"id":"vid-cm-88","status":"queued"}""".toByteArray()
            } else {
                200 to """{"id":"vid-cm-88","status":"in_progress"}""".toByteArray()
            }
        }
        try {
            val ctx = fakeContext(tempDir)
            val wm = WorkspaceManager(ctx, TermuxBridge(ctx), noopSnapshotDao())
            val ep = MediaEndpointConfig(
                id = "vid-openai",
                name = "Loopback Video",
                kind = MediaEndpointKind.VIDEO,
                protocol = MediaApiProtocol.OPENAI_VIDEOS,
                enabled = true,
                isDefault = true,
                baseUrl = "http://127.0.0.1:${server.port}/v1/videos",
                modelId = "sora-2"
            )
            val engine = MediaGenerationEngine(
                workspaceManager = wm,
                mediaSettingsProvider = { MediaGenerationSettings(endpoints = listOf(ep)) },
                providerConfigsProvider = { emptyMap() },
                isLocalOnlyMode = { false },
                baseHttpClient = OkHttpClient()
            )
            val t0 = System.currentTimeMillis()
            val result = withContext(CodeModeDeadlineContext(t0 + 11_200L)) {
                engine.generateVideo(
                    VideoGenerationRequest(
                        prompt = "aurora borealis over mountains",
                        waitTimeoutSeconds = 300,
                        attachToChat = false
                    )
                )
            }
            val elapsed = System.currentTimeMillis() - t0
            assertTrue("Expected ok=true IN_PROGRESS before Code Mode timeout, got ${result.error}", result.ok)
            assertEquals("IN_PROGRESS", result.status)
            assertEquals("vid-cm-88", result.jobId)
            assertTrue("Should yield well before 300s (and before 11.2s Code Mode deadline), took ${elapsed}ms", elapsed < 5_000L)
        } finally {
            server.stop()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `requesting Goal pause during video polling returns IN_PROGRESS promptly and preserves job_id`() = runBlocking {
        val tempDir = Files.createTempDirectory("fm_0230_goal_video_pause").toFile()
        val pollCount = AtomicInteger(0)
        val pauseGate = TaskPauseGate(runId = "run-video-1")

        val server = TinyLoopbackServer { method, path ->
            if (method == "POST" && path == "/v1/videos") {
                200 to """{"id":"vid-pause-77","status":"queued"}""".toByteArray()
            } else {
                if (pollCount.incrementAndGet() == 1) pauseGate.request()
                200 to """{"id":"vid-pause-77","status":"in_progress"}""".toByteArray()
            }
        }
        try {
            val ctx = fakeContext(tempDir)
            val wm = WorkspaceManager(ctx, TermuxBridge(ctx), noopSnapshotDao())
            val ep = MediaEndpointConfig(
                id = "vid-openai",
                name = "Loopback Video",
                kind = MediaEndpointKind.VIDEO,
                protocol = MediaApiProtocol.OPENAI_VIDEOS,
                enabled = true,
                isDefault = true,
                baseUrl = "http://127.0.0.1:${server.port}/v1/videos",
                modelId = "sora-2"
            )
            val engine = MediaGenerationEngine(
                workspaceManager = wm,
                mediaSettingsProvider = { MediaGenerationSettings(endpoints = listOf(ep)) },
                providerConfigsProvider = { emptyMap() },
                isLocalOnlyMode = { false },
                baseHttpClient = OkHttpClient()
            )
            val t0 = System.currentTimeMillis()
            val result = withContext(TaskRunContext(pauseGate, streamingSpeech = false)) {
                engine.generateVideo(
                    VideoGenerationRequest(
                        prompt = "robot assembling drone",
                        waitTimeoutSeconds = 30,
                        attachToChat = false
                    )
                )
            }
            val elapsed = System.currentTimeMillis() - t0
            assertTrue("Expected ok=true on paused IN_PROGRESS, got ${result.error}", result.ok)
            assertEquals("IN_PROGRESS", result.status)
            assertEquals("vid-pause-77", result.jobId)
            assertTrue("Expected pause message mentioning poll_only_job_id", result.error.orEmpty().contains("poll_only_job_id='vid-pause-77'"))
            assertTrue("Should return promptly on Goal pause, took ${elapsed}ms", elapsed < 4_000L)
        } finally {
            server.stop()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `cancelling coroutine cancels in-flight image generation HTTP call promptly`() = runBlocking {
        val tempDir = Files.createTempDirectory("fm_0230_img_cancel").toFile()
        val requestArrived = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)

        val server = TinyLoopbackServer { _, _ ->
            requestArrived.countDown()
            releaseServer.await(15, TimeUnit.SECONDS)
            200 to """{"data":[]}""".toByteArray()
        }
        try {
            val ctx = fakeContext(tempDir)
            val wm = WorkspaceManager(ctx, TermuxBridge(ctx), noopSnapshotDao())
            val ep = MediaEndpointConfig(
                id = "img-slow",
                name = "Slow Image Server",
                kind = MediaEndpointKind.IMAGE,
                protocol = MediaApiProtocol.OPENAI_IMAGES,
                enabled = true,
                isDefault = true,
                baseUrl = "http://127.0.0.1:${server.port}/v1/images/generations",
                modelId = "gpt-image-1",
                timeoutSeconds = 60
            )
            val engine = MediaGenerationEngine(
                workspaceManager = wm,
                mediaSettingsProvider = { MediaGenerationSettings(endpoints = listOf(ep)) },
                providerConfigsProvider = { emptyMap() },
                isLocalOnlyMode = { false },
                baseHttpClient = OkHttpClient()
            )
            val cancelledSeen = AtomicBoolean(false)
            val job = launch(Dispatchers.IO) {
                try {
                    engine.generateImage(ImageGenerationRequest(prompt = "slow render", attachToChat = false))
                } catch (ce: CancellationException) {
                    cancelledSeen.set(true)
                    throw ce
                }
            }
            assertTrue("Server did not receive image request", requestArrived.await(5, TimeUnit.SECONDS))
            val cancelStart = System.currentTimeMillis()
            job.cancel()
            job.join()
            val cancelElapsed = System.currentTimeMillis() - cancelStart
            assertTrue("Expected CancellationException to propagate", cancelledSeen.get())
            assertTrue("Expected immediate HTTP cancellation (<3000ms), took ${cancelElapsed}ms", cancelElapsed < 3_000L)
        } finally {
            releaseServer.countDown()
            server.stop()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `local LAN Qwen3_5 compaction disables thinking cleanly and falls back on strict HTTP 400`() {
        val cfg = com.forgemind.app.data.model.ProviderConfig(
            providerId = "lan_test_fixture",
            baseUrl = "http://192.168.50.10:8787/v1",
            modelId = "Huihui-Qwen3.5-9B-abliterated",
            contextWindow = 32768,
            maxTokens = 8192
        )
        assertTrue(com.forgemind.app.llm.AuxiliaryCompletionPolicy.isLocalOrCustomServer(cfg))
        assertTrue(com.forgemind.app.llm.AuxiliaryCompletionPolicy.isQwenThinkingFamily(cfg.modelId))

        val disabled = com.forgemind.app.llm.AuxiliaryCompletionPolicy.request(
            cfg,
            "compaction",
            com.forgemind.app.llm.AuxiliaryCompletionPolicy.Reasoning.DISABLED
        )
        assertTrue(disabled.extraBodyJson.contains("chat_template_kwargs"))
        assertTrue(disabled.extraBodyJson.contains("\"enable_thinking\":false"))

        val fallback = com.forgemind.app.llm.AuxiliaryCompletionPolicy.nextMode(
            purpose = "compaction",
            config = cfg,
            current = com.forgemind.app.llm.AuxiliaryCompletionPolicy.Reasoning.DISABLED,
            error = com.forgemind.app.llm.AuxiliaryCompletionException("unknown field chat_template_kwargs", 400, false),
            visited = setOf(com.forgemind.app.llm.AuxiliaryCompletionPolicy.Reasoning.DISABLED)
        )
        assertEquals(com.forgemind.app.llm.AuxiliaryCompletionPolicy.Reasoning.PROVIDER_DEFAULT, fallback)

        val clean = com.forgemind.app.llm.AuxiliaryCompletionPolicy.request(
            cfg,
            "compaction",
            com.forgemind.app.llm.AuxiliaryCompletionPolicy.Reasoning.PROVIDER_DEFAULT
        )
        assertFalse(clean.extraBodyJson.contains("chat_template_kwargs"))
    }

    @Test
    fun `map-reduce compaction never feeds growing summary back into chunk inputs and honors chunk size`() = runBlocking {
        val inputs = mutableListOf<String>()
        val compactor = com.forgemind.app.llm.ContextCompactor(com.forgemind.app.llm.LlmRouter()) { _, _, input ->
            inputs += input
            Result.success("SUMMARY_TOKEN_${inputs.size}")
        }
        val cfg = com.forgemind.app.data.model.ProviderConfig(
            providerId = "lan_test",
            contextWindow = 65_536,
            maxTokens = 8_192
        )
        val msgs = listOf(
            com.forgemind.app.data.db.ChatMessageEntity("m1", "c1", 1, "USER", content = "A".repeat(25_000)),
            com.forgemind.app.data.db.ChatMessageEntity("m2", "c1", 2, "ASSISTANT", content = "B".repeat(25_000)),
            com.forgemind.app.data.db.ChatMessageEntity(
                "sys-loop",
                "c1",
                3,
                "SYSTEM",
                content = "[СЖАТАЯ ПАМЯТЬ ПРЕДЫДУЩЕГО ДИАЛОГА]\nDO_NOT_RECOMPACT_THIS\n[/СЖАТАЯ ПАМЯТЬ]"
            )
        )
        // Explicit 8K chunk size (~22,400 chars) splits ~50,000 chars into 3 map chunks + 1 merge call
        val outcome = compactor.compactMessages(cfg, "", msgs, chunkTokensOverride = 8_000)
        assertTrue(outcome.usedLlm)
        assertEquals(4, inputs.size)
        // Map chunks 1..3 must NEVER contain the synthetic compacted memory block OR previous map summaries
        val mapInputs = inputs.take(3)
        assertTrue(mapInputs.none { it.contains("DO_NOT_RECOMPACT_THIS") })
        assertTrue(mapInputs[1].contains("FRAGMENT 2/3"))
        assertFalse(mapInputs[1].contains("SUMMARY_TOKEN_1"))
        assertFalse(mapInputs[2].contains("SUMMARY_TOKEN_1"))
        // Only the final reduce step merges partial summaries
        assertTrue(inputs[3].contains("SUMMARY_TOKEN_1"))
        assertTrue(inputs[3].contains("SUMMARY_TOKEN_2"))
        assertTrue(inputs[3].contains("SUMMARY_TOKEN_3"))

        // Explicit custom chunk size MUST NOT be silently clamped down by smaller provider contextWindow
        val smallWindowCfg = com.forgemind.app.data.model.ProviderConfig(
            providerId = "lan_test",
            contextWindow = 16_384,
            maxTokens = 4_096
        )
        assertEquals(
            (64_000L * 2.8).toInt(),
            compactor.resolveChunkChars(smallWindowCfg, "", chunkTokensOverride = 64_000)
        )
    }

    @Test
    fun `incremental compaction never re-feeds existing summary or database note back into the model`() = runBlocking {
        val inputs = mutableListOf<String>()
        val compactor = com.forgemind.app.llm.ContextCompactor(com.forgemind.app.llm.LlmRouter()) { _, _, input ->
            inputs += input
            Result.success("NEW_DELTA_SUMMARY")
        }
        val cfg = com.forgemind.app.data.model.ProviderConfig(
            providerId = "lan_test",
            contextWindow = 65_536,
            maxTokens = 8_192
        )
        val priorWithDbNote = com.forgemind.app.agent.ChatContextArchivePolicy.withPreservedDatabaseNote(
            "PRIOR_COMPACTED_FACTS_DO_NOT_RECOMPACT",
            archivedUpToOrder = 50
        )
        val newMsgs = listOf(
            com.forgemind.app.data.db.ChatMessageEntity("m50", "c1", 50, "USER", content = "Fresh user turn " + "U".repeat(3_000)),
            com.forgemind.app.data.db.ChatMessageEntity("m51", "c1", 51, "ASSISTANT", content = "Fresh assistant turn " + "A".repeat(3_000))
        )

        val outcome = compactor.compactMessages(cfg, priorWithDbNote, newMsgs, chunkTokensOverride = 16_000)
        assertTrue(outcome.usedLlm)
        assertEquals(1, inputs.size)
        // Neither prior compacted summary nor database archive header may be fed back into the LLM!
        assertFalse(inputs.single().contains("PRIOR_COMPACTED_FACTS_DO_NOT_RECOMPACT"))
        assertFalse(inputs.single().contains("Архив базы чата"))
        assertTrue(inputs.single().contains("Fresh user turn"))
        // Final summary keeps the database header, the untouched prior summary, and appends the new summary.
        assertTrue(com.forgemind.app.agent.ChatContextArchivePolicy.hasPreservedDatabaseNote(outcome.newSummary))
        assertTrue(outcome.newSummary.contains("PRIOR_COMPACTED_FACTS_DO_NOT_RECOMPACT"))
        assertTrue(outcome.newSummary.contains("NEW_DELTA_SUMMARY"))
    }

    @Test
    fun `empty transcript of only UI events never re-compacts existing summary`() = runBlocking {
        var llmCalls = 0
        val compactor = com.forgemind.app.llm.ContextCompactor(com.forgemind.app.llm.LlmRouter()) { _, _, _ ->
            llmCalls++
            Result.success("SHOULD_NOT_RUN")
        }
        val cfg = com.forgemind.app.data.model.ProviderConfig("lan_test", contextWindow = 32_768, maxTokens = 4_096)
        val uiOnly = listOf(
            com.forgemind.app.data.db.ChatMessageEntity(
                "ev1", "c1", 10, "SYSTEM",
                content = """{"version":1}""",
                toolName = com.forgemind.app.agent.ModelHandoffPolicy.EVENT_TOOL_NAME
            ),
            com.forgemind.app.data.db.ChatMessageEntity(
                "ev2", "c1", 11, "SYSTEM",
                content = "Notice",
                toolName = com.forgemind.app.agent.ModelFallbackSequence.CONTEXT_NOTICE_TOOL_NAME
            )
        )
        val outcome = compactor.compactMessages(cfg, "EXISTING_STABLE_SUMMARY", uiOnly)
        assertEquals(0, llmCalls)
        assertFalse(outcome.usedLlm)
        assertEquals("EXISTING_STABLE_SUMMARY", outcome.newSummary)
    }

    @Test
    fun `reduce phase carries odd trailing partial summary untouched without self-merging it`() = runBlocking {
        val inputs = mutableListOf<String>()
        var mapCount = 0
        val compactor = com.forgemind.app.llm.ContextCompactor(com.forgemind.app.llm.LlmRouter()) { _, _, input ->
            inputs += input
            if (input.contains("FRAGMENT ")) {
                mapCount++
                // Each map summary is ~1,100 chars (~40% of a 1,000-token / 2,800-char chunk):
                // Part 1 + Part 2 fit in 1 batch (~2,250 <= 2,800), leaving Part 3 as a trailing single part!
                Result.success("P${mapCount}_" + "S".repeat(1_100))
            } else {
                Result.success("MERGED_" + inputs.size)
            }
        }
        val cfg = com.forgemind.app.data.model.ProviderConfig("lan_test", contextWindow = 32_768, maxTokens = 4_096)
        // ~7,800 chars with 1,000-token (2,800-char) chunks => 3 map chunks => 3 partials [P1, P2, P3]
        val msgs = listOf(
            com.forgemind.app.data.db.ChatMessageEntity("m1", "c1", 1, "USER", content = "X".repeat(7_800))
        )
        val outcome = compactor.compactMessages(cfg, "", msgs, chunkTokensOverride = 1_000)
        assertTrue(outcome.usedLlm)
        val mergeCalls = inputs.filter { it.contains("MERGE MEMORY PARTS") || it.contains("CONDENSE OVERSIZED") }
        // Every merge call must combine >= 2 parts (P1+P2, then M12+P3); P3 must NEVER be merged alone!
        assertEquals(2, mergeCalls.size)
        assertTrue(mergeCalls.all { it.contains("=== PART 1 ===") && it.contains("=== PART 2 ===") })
        assertTrue(mergeCalls[1].contains("P3_"))
    }
}
