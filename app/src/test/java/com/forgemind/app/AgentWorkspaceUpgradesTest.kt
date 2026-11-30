package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.agent.AgentEngine
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.bridge.TempStorageCategory
import com.forgemind.app.bridge.TempStorageManager
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.ToolCallInfo
import com.forgemind.app.llm.LlmHttpFactory
import com.forgemind.app.voice.MicrosoftEdgeTtsClient
import com.forgemind.app.web.AgentBrowserController
import com.forgemind.app.web.BrowserNetworkEntry
import com.forgemind.app.web.LocalPreviewServer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class AgentWorkspaceUpgradesTest {

    @Test
    fun previewServerProxyValidationRestrictsToLoopbackAndSubpath() {
        assertEquals("/api", LocalPreviewServer.normalizeProxyPrefix("api/"))
        assertEquals("/v1/rpc", LocalPreviewServer.normalizeProxyPrefix(" /v1/rpc/ "))
        assertEquals("http://127.0.0.1:3000", LocalPreviewServer.validateLoopbackTarget("http://127.0.0.1:3000/"))
        assertEquals("http://localhost:8080", LocalPreviewServer.validateLoopbackTarget("http://localhost:8080"))

        assertTrue(runCatching { LocalPreviewServer.normalizeProxyPrefix("/") }.isFailure)
        assertTrue(runCatching { LocalPreviewServer.normalizeProxyPrefix("/../etc") }.isFailure)
        assertTrue(runCatching { LocalPreviewServer.validateLoopbackTarget("https://example.com") }.isFailure)
        assertTrue(runCatching { LocalPreviewServer.validateLoopbackTarget("http://192.168.1.50:3000") }.isFailure)
    }

    @Test
    fun previewServerServesStaticFilesAndProxiesLoopbackApi() {
        val tempRoot = java.nio.file.Files.createTempDirectory("fm_preview_test_").toFile()
        val backend = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val preview = LocalPreviewServer()
        val backendThread = thread(isDaemon = true) {
            while (!backend.isClosed) {
                val sock = runCatching { backend.accept() }.getOrNull() ?: break
                sock.use { s ->
                    val input = s.getInputStream().bufferedReader()
                    val reqLine = input.readLine().orEmpty()
                    var contentLength = 0
                    while (true) {
                        val h = input.readLine() ?: break
                        if (h.isEmpty()) break
                        if (h.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = h.substringAfter(':').trim().toIntOrNull() ?: 0
                        }
                    }
                    val bodyChars = CharArray(contentLength)
                    if (contentLength > 0) input.read(bodyChars, 0, contentLength)
                    val respBody = "REQ=$reqLine|BODY=${String(bodyChars)}"
                    val bytes = respBody.toByteArray(Charsets.UTF_8)
                    val out = s.getOutputStream()
                    val hdr = "HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    out.write(hdr.toByteArray(Charsets.US_ASCII))
                    out.write(bytes)
                    out.flush()
                }
            }
        }
        try {
            File(tempRoot, "index.html").writeText("<h1>Static OK</h1>")
            val previewPort = preview.start(tempRoot)
            preview.setProxyRoute("/api", "http://127.0.0.1:${backend.localPort}", stripPrefix = false)
            preview.setProxyRoute("/stripped", "http://127.0.0.1:${backend.localPort}", stripPrefix = true)

            val http = OkHttpClient()

            // 1. Static file
            http.newCall(Request.Builder().url("http://127.0.0.1:$previewPort/").build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("<h1>Static OK</h1>", resp.body?.string())
            }

            // 2. Proxied GET with query string
            http.newCall(Request.Builder().url("http://127.0.0.1:$previewPort/api/ping?a=1").build()).execute().use { resp ->
                assertEquals(200, resp.code)
                val body = resp.body?.string().orEmpty()
                assertTrue("Expected proxied GET path, got: $body", body.contains("GET /api/ping?a=1"))
            }

            // 3. Proxied POST with body + stripPrefix=true
            val req = Request.Builder()
                .url("http://127.0.0.1:$previewPort/stripped/submit")
                .post("{\"ok\":true}".toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                assertEquals(200, resp.code)
                val body = resp.body?.string().orEmpty()
                assertTrue("Expected stripped path /submit, got: $body", body.contains("POST /submit"))
                assertTrue("Expected JSON body forwarded, got: $body", body.contains("{\"ok\":true}"))
            }
        } finally {
            preview.stop()
            runCatching { backend.close() }
            backendThread.interrupt()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun browserNetworkLogFormatsFiltersAndFlagsErrors() {
        val entries = listOf(
            BrowserNetworkEntry(1000L, "tab_1", "GET", "https://app.test/", isMainFrame = true),
            BrowserNetworkEntry(1100L, "tab_1", "GET", "https://ads.tracker/pixel.js", isMainFrame = false, blockedByTurbo = true, statusCode = 204),
            BrowserNetworkEntry(1200L, "tab_1", "POST", "https://app.test/api/login", isMainFrame = false, statusCode = 500, error = "HTTP 500 Internal Server Error"),
            BrowserNetworkEntry(1300L, "tab_1", "GET", "https://app.test/api/profile", isMainFrame = false)
        )

        val allText = AgentBrowserController.formatNetworkEntries(entries, "tab_1")
        assertTrue(allText.contains("showing 4/4"))
        assertTrue(allText.contains("TURBO_BLOCKED"))
        assertTrue(allText.contains("HTTP_500"))

        val filteredApi = AgentBrowserController.formatNetworkEntries(entries, "tab_1", filter = "/api/")
        assertTrue(filteredApi.contains("showing 2/2"))
        assertTrue(filteredApi.contains("/api/login"))
        assertTrue(filteredApi.contains("/api/profile"))
        assertFalse(filteredApi.contains("ads.tracker"))

        val onlyErr = AgentBrowserController.formatNetworkEntries(entries, "tab_1", onlyErrorsOrBlocked = true, cleared = true)
        assertTrue(onlyErr.contains("showing 2/2"))
        assertTrue(onlyErr.contains("[cleared]"))
        assertTrue(onlyErr.contains("ads.tracker"))
        assertTrue(onlyErr.contains("/api/login"))
        assertFalse(onlyErr.contains("/api/profile"))
    }

    @Test
    fun hiddenFromChatUiAttachmentReachesModelWireHistoryAndStaysBackwardCompatible() {
        val legacyJson = """{"id":"a1","name":"old.png","mimeType":"image/png","localPath":"/tmp/old.png","kind":"IMAGE"}"""
        val decodedLegacy = LlmHttpFactory.json.decodeFromString<ChatAttachment>(legacyJson)
        assertFalse(decodedLegacy.hiddenFromChatUi)

        val privateImg = ChatAttachment(
            id = "a2",
            name = "chart.png",
            mimeType = "image/png",
            localPath = "/tmp/chart.png",
            sizeBytes = 1234L,
            kind = AttachmentKind.IMAGE,
            isFromAssistant = true,
            hiddenFromChatUi = true
        )
        val tc = ToolCallInfo(id = "tc1", name = "file_inspect_image", argumentsJson = """{"path":"chart.png"}""")
        val msgs = listOf(
            ChatMessageEntity("m0", "s1", 0, "USER", "Check the generated chart"),
            ChatMessageEntity(
                id = "m1",
                sessionId = "s1",
                orderIndex = 1,
                role = "ASSISTANT",
                content = "",
                toolCallsJson = LlmHttpFactory.json.encodeToString(listOf(tc)),
                attachmentsJson = LlmHttpFactory.json.encodeToString(listOf(privateImg))
            ),
            ChatMessageEntity("m2", "s1", 2, "TOOL", "Image loaded privately", toolCallId = "tc1", toolName = "file_inspect_image")
        )

        val wire = AgentEngine.buildWireHistory("SYS", "", msgs)
        val mediaMsg = wire.last()
        assertEquals(1, mediaMsg.attachments.size)
        assertEquals("chart.png", mediaMsg.attachments.first().name)
        assertTrue(mediaMsg.attachments.first().hiddenFromChatUi)
    }

    @Test
    fun newToolsAreCategorizedAndDocumentedInSystemPrompt() {
        assertEquals("files", AgentToolRegistry.toolArea("file_inspect_image"))
        assertEquals("environment", AgentToolRegistry.toolArea("agent_workspace_status"))
        assertEquals("chat", AgentToolRegistry.toolArea("session_audit_log"))
        assertEquals("schedules", AgentToolRegistry.toolArea("schedule_manage"))
        assertTrue("schedules" in AgentToolRegistry.AREA_TITLES)

        val guide = AgentEngine.buildEcosystemAndOuterContourGuide()
        val manual = AgentEngine.buildAppLeversManual()
        assertTrue(guide.contains("Edge Workspace"))
        assertTrue(guide.contains("file_inspect_image"))
        assertTrue(guide.contains("agent_workspace_status"))
        assertTrue(guide.contains("session_audit_log"))
        assertTrue(manual.contains("action='network'"))
        assertTrue(manual.contains("proxy_prefix"))
        assertTrue(manual.contains("127.0.0.1"))
        assertTrue(manual.contains("_temp/browser"))
        assertTrue(manual.contains("_temp/scraped"))
        assertTrue(manual.contains("_temp/images"))
        assertTrue(manual.contains("_temp/downloads"))
        assertTrue(manual.contains("_temp/exports"))
        // Wave C operational clarifications across all 11 areas
        assertTrue(manual.contains("НЕ атомарно"))
        assertTrue(manual.contains("до **100**"))
        assertTrue(manual.contains("#HttpOnly_"))
        assertTrue(manual.contains("robots.txt"))
        assertTrue(manual.contains("16 000"))
        assertTrue(manual.contains("split-screen"))
        assertTrue(manual.contains("WorkManager"))
        assertTrue(manual.contains("stdin`/`stdout`"))
        assertTrue(manual.contains("НЕ кэшируется"))
    }

    @Test
    fun capabilitiesCatalogCoversAllAreasWithinBudgetAndPreservesMultiSentenceDetails() {
        val sampleSpecs = listOf(
            com.forgemind.app.llm.LlmToolSpec(
                name = "transfer_file",
                description = "Перенести файл между средами. move=true из termux_ssh всегда требует подтверждения владельца.",
                parametersSchema = kotlinx.serialization.json.buildJsonObject {
                    put("type", kotlinx.serialization.json.JsonPrimitive("object"))
                    put("properties", kotlinx.serialization.json.buildJsonObject {})
                }
            )
        )
        val areaJson = com.forgemind.app.agent.ToolCatalog.render(sampleSpecs, emptyMap(), area = "files")
        assertTrue("Area detail view must keep multi-sentence clarifications", areaJson.contains("подтверждения владельца"))
        val overviewJson = com.forgemind.app.agent.ToolCatalog.render(sampleSpecs, emptyMap())
        assertTrue(overviewJson.length <= com.forgemind.app.agent.ToolCatalog.OVERVIEW_BUDGET)
    }

    @Test
    fun tempStorageManagerTracksAndCleansCategoriesWithoutTouchingProjectsOrActiveAttachments() {
        val root = java.nio.file.Files.createTempDirectory("fm_temp_storage_test_").toFile()
        val filesRoot = File(root, "files").apply { mkdirs() }
        val cacheRoot = File(root, "cache").apply { mkdirs() }
        val fakeCtx = object : ContextWrapper(null) {
            override fun getFilesDir(): File = filesRoot
            override fun getCacheDir(): File = cacheRoot
        }
        val noopSnapshotDao = object : FileSnapshotDao {
            override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> = flowOf(emptyList())
            override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> = emptyList()
            override suspend fun getById(id: String): FileSnapshotEntity? = null
            override suspend fun upsert(snapshot: FileSnapshotEntity) {}
            override suspend fun markRestored(id: String) {}
        }
        try {
            val bridge = TermuxBridge(fakeCtx)
            val wm = WorkspaceManager(fakeCtx, bridge, noopSnapshotDao)
            val mgr = TempStorageManager(fakeCtx, wm)

            // User project file outside _temp must never be deleted
            val projectFile = File(wm.getInternalProjectDir(), "my_script.py").apply { writeText("print('keep')") }

            // Populate each temp category
            File(wm.tempBrowserDir(), "shot1.png").writeBytes(ByteArray(1200))
            File(wm.tempScrapedDir(), "site.md").writeText("# Scraped docs")
            File(wm.tempImagesDir(), "inspect_1.jpg").writeBytes(ByteArray(2400))
            File(wm.tempDownloadsDir(), "file.bin").writeBytes(ByteArray(800))
            File(wm.tempExportsDir(), "chat_1.md").writeText("# Export")
            File(cacheRoot, "edge_tts_1.mp3").writeBytes(ByteArray(500))

            // Chat files: one referenced by an active chat, one orphan
            val activeAttachment = File(wm.chatFilesDir, "active_photo.png").apply { writeBytes(ByteArray(900)) }
            val orphanAttachment = File(wm.chatFilesDir, "orphan_old.png").apply { writeBytes(ByteArray(700)) }
            val refs = setOf(activeAttachment.absolutePath)

            val before = mgr.inspect(refs)
            assertEquals(7, before.totalFiles)
            assertEquals(1, before.categories.single { it.category == TempStorageCategory.BROWSER }.fileCount)
            assertEquals(1, before.categories.single { it.category == TempStorageCategory.SCRAPED }.fileCount)
            assertEquals(1, before.categories.single { it.category == TempStorageCategory.IMAGES }.fileCount)
            assertEquals(2, before.categories.single { it.category == TempStorageCategory.DOWNLOADS_EXPORTS }.fileCount)
            assertEquals(1, before.categories.single { it.category == TempStorageCategory.APP_CACHE }.fileCount)
            assertEquals(1, before.categories.single { it.category == TempStorageCategory.ORPHAN_CHAT_FILES }.fileCount)

            // Clear only browser category first
            val browserCleared = mgr.clearCategory(TempStorageCategory.BROWSER, refs)
            assertEquals(1, browserCleared.deletedFiles)
            assertEquals(1200L, browserCleared.freedBytes)
            assertTrue(File(wm.tempScrapedDir(), "site.md").exists())

            // Clear everything else
            val allCleared = mgr.clearAll(refs)
            assertEquals(6, allCleared.deletedFiles)
            assertEquals(1, allCleared.skippedReferencedFiles)

            val after = mgr.inspect(refs)
            assertEquals(0, after.totalFiles)
            assertEquals(0L, after.totalBytes)

            // Protected files must survive
            assertTrue("Project file outside _temp must stay intact", projectFile.exists())
            assertTrue("Active chat attachment must stay intact", activeAttachment.exists())
            assertFalse("Orphan chat file should be deleted", orphanAttachment.exists())

            assertEquals("512 B", TempStorageManager.formatBytes(512))
            assertEquals("2.0 KB", TempStorageManager.formatBytes(2048))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun edgeTtsSkipsNonSpeakableChunksAndStripsProblematicSymbols() = runBlocking {
        assertFalse(MicrosoftEdgeTtsClient.hasSpeakableContent(""))
        assertFalse(MicrosoftEdgeTtsClient.hasSpeakableContent("   ---  • → 🎉 "))
        assertTrue(MicrosoftEdgeTtsClient.hasSpeakableContent("Привет, мир!"))
        assertTrue(MicrosoftEdgeTtsClient.hasSpeakableContent("42"))

        assertEquals(
            "Привет, мир!",
            MicrosoftEdgeTtsClient.stripNonSpeakableSymbols("🔥 Привет, мир! 🚀")
        )

        // Unpronounceable text returns empty immediately without hitting the network
        val bytes = MicrosoftEdgeTtsClient.synthesizeMp3(
            httpClient = OkHttpClient(),
            text = "--- 🎉 ---",
            voice = "ru-RU-SvetlanaNeural"
        )
        assertEquals(0, bytes.size)
    }

    @Test
    fun fmMcpScriptAvoidsPosixNestedBraceBugAndUpgradesStaleCopy() {
        val dir = java.nio.file.Files.createTempDirectory("fm_mcp_script_test_").toFile()
        try {
            val staleBin = File(dir, ".forgemind/bin").apply { mkdirs() }
            val staleFile = File(staleBin, "fm-mcp").apply { writeText("old broken script") }
            com.forgemind.app.bridge.EmbeddedAiShell.ensureHelperBinInstalled(dir)
            val script = staleFile.readText(Charsets.UTF_8)
            assertFalse("POSIX sh parses \${2:-{}} with a trailing extra }", script.contains(":-{}}"))
            assertTrue(script.contains("args='{}'"))
            assertTrue(script.contains("steps='[]'"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
