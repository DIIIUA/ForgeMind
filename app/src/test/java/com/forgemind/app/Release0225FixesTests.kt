package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.agent.AppLeverTools
import com.forgemind.app.agent.ToolCatalog
import com.forgemind.app.agent.codemode.ApprovalWaitTimeoutException
import com.forgemind.app.agent.codemode.CodeModeApprovalTracker
import com.forgemind.app.agent.codemode.ExecutionBudgetTimeoutException
import com.forgemind.app.bridge.InAppDocumentParser
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.web.WebScraperEngine
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Discriminating regression tests for ForgeMind 0.2.25-alpha:
 * 1. Code Mode separates human approval wait time from JS execution timeout budget.
 * 2. PDF provenance (`extraction_method`, `text_layer_present`, `ocr_used`, `page_count`, `empty_pages`, `warning`)
 *    accurately distinguishes text-layer PDFs, scanned/empty PDFs, and mixed multi-page PDFs.
 * 3. `AppLeverTools.parseFileInfoStructured` parses unified `termux_ssh` file & directory metadata identically to internal.
 * 4. `capabilities_catalog` (81 tools / 12 areas) and `ForgeMindApp.PROCESS_STARTED_AT_MS` expose updated 0.2.25 contracts.
 */
class Release0225FixesTests {

    /**
     * Builds a minimal standards-compliant PDF 1.4 byte array with one page per entry in [pageTexts].
     * Empty/blank entries create pages with no text operators (modeling scanned/image-only pages).
     */
    private fun buildMinimalPdf(pageTexts: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))

        val offsets = mutableListOf<Int>()
        fun beginObj(num: Int) {
            offsets += out.size()
            writeAscii("$num 0 obj\n")
        }

        writeAscii("%PDF-1.4\n")
        // 1: Catalog, 2: Pages, 3: Helvetica Font, then per-page: Page obj + Content stream obj
        beginObj(1)
        writeAscii("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

        val pageObjNums = pageTexts.indices.map { 4 + it * 2 }
        beginObj(2)
        writeAscii("<< /Type /Pages /Kids [${pageObjNums.joinToString(" ") { "$it 0 R" }}] /Count ${pageTexts.size} >>\nendobj\n")

        beginObj(3)
        writeAscii("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n")

        pageTexts.forEachIndexed { idx, rawText ->
            val pageNum = 4 + idx * 2
            val streamNum = pageNum + 1
            beginObj(pageNum)
            writeAscii(
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] " +
                    "/Resources << /Font << /F1 3 0 R >> >> /Contents $streamNum 0 R >>\nendobj\n"
            )
            val content = if (rawText.isBlank()) {
                ""
            } else {
                val escaped = rawText.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
                "BT /F1 12 Tf 72 720 Td ($escaped) Tj ET\n"
            }
            val contentBytes = content.toByteArray(Charsets.ISO_8859_1)
            beginObj(streamNum)
            writeAscii("<< /Length ${contentBytes.size} >>\nstream\n")
            out.write(contentBytes)
            writeAscii("endstream\nendobj\n")
        }

        val xrefOffset = out.size()
        writeAscii("xref\n0 ${offsets.size + 1}\n")
        writeAscii("0000000000 65535 f \n")
        offsets.forEach { off ->
            writeAscii(String.format("%010d 00000 n \n", off))
        }
        writeAscii("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xrefOffset\n%%EOF\n")
        return out.toByteArray()
    }

    @Test
    fun `CodeModeApprovalTracker pauses execution timeout during human approval wait and enforces separate approval ceiling`() = runBlocking {
        // Case 1: Human approval wait (360ms) exceeds JS execution budget (220ms),
        // yet succeeds because approval wait does NOT burn the execution countdown.
        val tracker1 = CodeModeApprovalTracker(maxApprovalWaitMs = 1_500L)
        val deferred1 = CompletableDeferred<String>()
        val expiredReasons1 = mutableListOf<String>()

        val producer = launch {
            delay(40L)
            tracker1.register("appr-1", "file_write") { reason -> expiredReasons1 += reason }
            delay(360L)
            tracker1.unregister("appr-1")
            delay(40L)
            deferred1.complete("ok_after_approval")
        }

        val result1 = tracker1.awaitWithSeparateBudgets(
            deferred = deferred1,
            executionBudgetMs = 220L,
            tickMs = 20L
        )
        producer.join()
        assertEquals("ok_after_approval", result1)
        assertTrue("Approval completed normally and must not expire", expiredReasons1.isEmpty())
        assertTrue(
            "totalApprovalWaitMs should record >= 250ms wait, got ${tracker1.totalApprovalWaitMs()}",
            tracker1.totalApprovalWaitMs() >= 250L
        )

        // Case 2: Unanswered approval exceeds separate maxApprovalWaitMs (160ms) even with large execution budget (5000ms)
        val tracker2 = CodeModeApprovalTracker(maxApprovalWaitMs = 160L)
        val deferred2 = CompletableDeferred<String>()
        val expiredReasonRef = AtomicReference<String?>(null)
        tracker2.register("appr-timeout", "run_command") { reason -> expiredReasonRef.set(reason) }

        try {
            tracker2.awaitWithSeparateBudgets(
                deferred = deferred2,
                executionBudgetMs = 5_000L,
                tickMs = 20L
            )
            fail("Expected ApprovalWaitTimeoutException when approval stays unanswered past maxApprovalWaitMs")
        } catch (_: ApprovalWaitTimeoutException) {
            // expected
        }
        assertEquals("expired_on_approval_timeout", expiredReasonRef.get())
        val expiredSnap = tracker2.expiredSnapshot()
        assertEquals(1, expiredSnap.size)
        assertEquals("appr-timeout", expiredSnap[0].approvalId)
        assertEquals("run_command", expiredSnap[0].toolName)
        assertEquals("expired_on_approval_timeout", expiredSnap[0].status)
        assertTrue(expiredSnap[0].registeredAtMs > 0L)
        assertTrue(expiredSnap[0].expiresAtMs > expiredSnap[0].registeredAtMs)
        assertTrue(tracker2.totalApprovalWaitMs() >= 120L)

        // Case 3: Pure JS hang with no approval pending still triggers ExecutionBudgetTimeoutException
        val tracker3 = CodeModeApprovalTracker(maxApprovalWaitMs = 5_000L)
        val deferred3 = CompletableDeferred<String>()
        try {
            tracker3.awaitWithSeparateBudgets(
                deferred = deferred3,
                executionBudgetMs = 150L,
                tickMs = 20L
            )
            fail("Expected ExecutionBudgetTimeoutException when JS hangs without approval")
        } catch (_: ExecutionBudgetTimeoutException) {
            // expected
        }
        assertEquals(0L, tracker3.totalApprovalWaitMs())
    }

    @Test
    fun `PDF extraction reports provenance accurately for text-layer, scanned, and mixed PDFs`() {
        // Real binary PDF parsing via PDDocument.load(bytes) + real page content-stream extraction
        // (avoids Android AssetManager dependency of PDFBoxResourceLoader in plain JVM unit tests).
        val extractTjText: (com.tom_roush.pdfbox.pdmodel.PDDocument, Int) -> String = { doc, page ->
            val streamText = doc.getPage(page - 1).contents?.use { it.readBytes().toString(Charsets.ISO_8859_1) }.orEmpty()
            Regex("\\(([^)]*)\\)\\s*Tj").findAll(streamText).joinToString(" ") { it.groupValues[1] }
        }

        val textPdf = buildMinimalPdf(listOf("Hello ForgeMind 0225"))
        val parsedText = InAppDocumentParser.parsePdfWithPageExtractor(textPdf, extractTjText)
        assertEquals("pdfbox_text_layer", parsedText.extractionMethod)
        assertEquals(
            "PDF parse failed or wrong pages: text=${parsedText.text}, warning=${parsedText.warning}",
            1,
            parsedText.pageCount
        )
        assertEquals(0, parsedText.emptyPages)
        assertTrue("Expected text layer to be detected", parsedText.textLayerPresent)
        assertFalse("OCR must be explicitly reported as false", parsedText.ocrUsed)
        assertNull("Clean text-layer PDF must not emit warning", parsedText.warning)
        assertTrue("Expected extracted PDF text, got: ${parsedText.text}", parsedText.text.contains("Hello ForgeMind 0225"))

        val scannedPdf = buildMinimalPdf(listOf(""))
        val parsedScanned = InAppDocumentParser.parsePdfWithPageExtractor(scannedPdf, extractTjText)
        assertEquals("pdfbox_text_layer", parsedScanned.extractionMethod)
        assertEquals(1, parsedScanned.pageCount)
        assertEquals(1, parsedScanned.emptyPages)
        assertFalse("Blank/scanned PDF must report textLayerPresent=false", parsedScanned.textLayerPresent)
        assertFalse(parsedScanned.ocrUsed)
        assertNotNull(parsedScanned.warning)
        assertTrue(parsedScanned.warning!!.contains("OCR was not run"))

        val mixedPdf = buildMinimalPdf(listOf("Page one content", ""))
        val parsedMixed = InAppDocumentParser.parsePdfWithPageExtractor(mixedPdf, extractTjText)
        assertEquals(2, parsedMixed.pageCount)
        assertEquals(1, parsedMixed.emptyPages)
        assertTrue(parsedMixed.textLayerPresent)
        assertFalse(parsedMixed.ocrUsed)
        assertNotNull(parsedMixed.warning)
        assertTrue(parsedMixed.warning!!.contains("1 of 2 page(s)"))
        assertTrue(parsedMixed.text.contains("--- Page 1 ---"))

        val corruptParsed = InAppDocumentParser.parsePdfWithPageExtractor("not-a-pdf".toByteArray(), extractTjText)
        assertEquals(0, corruptParsed.pageCount)
        assertFalse(corruptParsed.textLayerPresent)
        assertFalse(corruptParsed.ocrUsed)
        assertNotNull(corruptParsed.warning)
        assertFalse("Error message must never render literal 'null'", corruptParsed.warning!!.endsWith(": null"))

        val tempDir = Files.createTempDirectory("fm_0225_pdf").toFile()
        try {
            val ctx = object : ContextWrapper(null) {
                override fun getFilesDir(): File = tempDir
                override fun getCacheDir(): File = File(tempDir, "cache").apply { mkdirs() }
            }
            val fakeSnapshotDao = object : FileSnapshotDao {
                private val flow = MutableStateFlow<List<FileSnapshotEntity>>(emptyList())
                override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> = flow
                override suspend fun getById(id: String): FileSnapshotEntity? = null
                override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> = emptyList()
                override suspend fun upsert(snapshot: FileSnapshotEntity) = Unit
                override suspend fun markRestored(id: String) = Unit
            }
            val wm = WorkspaceManager(ctx, TermuxBridge(ctx), fakeSnapshotDao)
            val (formatted, prov) = wm.formatPdfProvenance(parsedScanned, "docs/scan.pdf")
            assertEquals("pdfbox_text_layer", prov.extractionMethod)
            assertFalse(prov.textLayerPresent)
            assertFalse(prov.ocrUsed)
            assertEquals(1, prov.pageCount)
            assertEquals(1, prov.emptyPages)
            assertTrue(formatted.contains("extraction_method=pdfbox_text_layer"))
            assertTrue(formatted.contains("text_layer_present=false"))
            assertTrue(formatted.contains("ocr_used=false"))
            assertTrue(formatted.contains("Warning:"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `parseFileInfoStructured parses unified termux_ssh file and directory metadata identically to internal`() {
        val sampleSha = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        val termuxFileOut = """
            Environment: termux_ssh
            Path: notes/test.txt
            Absolute path: /data/data/com.termux/files/home/notes/test.txt
            Type: file
            Size: 128 bytes
            SHA-256: $sampleSha
            Lines: 7
            Modified: 2026-12-11T19:00:00Z
        """.trimIndent()
        val parsedFile = AppLeverTools.parseFileInfoStructured(termuxFileOut, "termux_ssh", "notes/test.txt")
        assertEquals("termux_ssh", parsedFile["env"]?.jsonPrimitive?.content)
        assertEquals("notes/test.txt", parsedFile["path"]?.jsonPrimitive?.content)
        assertEquals("/data/data/com.termux/files/home/notes/test.txt", parsedFile["absolute_path"]?.jsonPrimitive?.content)
        assertEquals("file", parsedFile["type"]?.jsonPrimitive?.content)
        assertEquals(128L, parsedFile["size_bytes"]?.jsonPrimitive?.long)
        assertEquals(sampleSha, parsedFile["sha256"]?.jsonPrimitive?.content)
        assertEquals(7, parsedFile["lines"]?.jsonPrimitive?.int)
        assertEquals("2026-12-11T19:00:00Z", parsedFile["modified"]?.jsonPrimitive?.content)

        val termuxDirOut = """
            Environment: termux_ssh
            Path: notes
            Absolute path: /data/data/com.termux/files/home/notes
            Type: directory
            Items inside: 4
            Modified: 2026-12-11T19:00:00Z
        """.trimIndent()
        val parsedDir = AppLeverTools.parseFileInfoStructured(termuxDirOut, "termux_ssh", "notes")
        assertEquals("directory", parsedDir["type"]?.jsonPrimitive?.content)
        assertEquals(4, parsedDir["items_inside"]?.jsonPrimitive?.int)
        assertNull(parsedDir["sha256"])
    }

    @Test
    fun `capabilities_catalog preserves 81 tools across 12 areas and advertises 0_2_25 runtime contracts`() = runBlocking {
        val tempDir = Files.createTempDirectory("fm_0225_catalog").toFile()
        try {
            val fakeCtx = object : ContextWrapper(null) {
                override fun getFilesDir(): File = tempDir
                override fun getApplicationContext() = this
            }
            val bridge = TermuxBridge(fakeCtx)
            val mcpDao = object : McpServerDao {
                private val flow = MutableStateFlow<List<McpServerEntity>>(emptyList())
                override fun observeAll(): Flow<List<McpServerEntity>> = flow
                override suspend fun getAll(): List<McpServerEntity> = emptyList()
                override suspend fun getEnabled(): List<McpServerEntity> = emptyList()
                override suspend fun getById(id: String): McpServerEntity? = null
                override suspend fun upsert(server: McpServerEntity) = Unit
                override suspend fun deleteById(id: String) = Unit
            }
            val snapDao = object : FileSnapshotDao {
                private val flow = MutableStateFlow<List<FileSnapshotEntity>>(emptyList())
                override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> = flow
                override suspend fun getById(id: String): FileSnapshotEntity? = null
                override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> = emptyList()
                override suspend fun upsert(snapshot: FileSnapshotEntity) = Unit
                override suspend fun markRestored(id: String) = Unit
            }
            val registry = AgentToolRegistry(
                workspaceManager = WorkspaceManager(fakeCtx, bridge, snapDao),
                termuxBridge = bridge,
                mcpManager = McpClientManager(mcpDao, bridge, File(tempDir, "chat_files").apply { mkdirs() }),
                webScraper = WebScraperEngine(fakeCtx)
            )
            val specs = registry.buildToolSpecs(AgentSettings(autoApproveAll = true))
            val distinctNames = specs.map { it.name }.distinct()
            assertEquals("ForgeMind 0.2.25 must preserve exactly 81 built-in tools", 81, distinctNames.size)
            val distinctAreas = distinctNames.map { AgentToolRegistry.toolArea(it) }.distinct()
            assertEquals("ForgeMind 0.2.25 must preserve exactly 12 tool areas", 12, distinctAreas.size)

            val fileReadJson = Json.parseToJsonElement(
                ToolCatalog.render(specs, emptyMap(), name = "file_read")
            ).jsonObject
            val fileReadContract = fileReadJson["result_contract"]!!.jsonPrimitive.content
            assertTrue(fileReadContract.contains("extraction_method"))
            assertTrue(fileReadContract.contains("text_layer_present"))
            assertTrue(fileReadContract.contains("ocr_used"))

            val wsStatusJson = Json.parseToJsonElement(
                ToolCatalog.render(specs, emptyMap(), name = "agent_workspace_status")
            ).jsonObject
            val wsContract = wsStatusJson["result_contract"]!!.jsonPrimitive.content
            assertTrue(wsContract.contains("app_pid"))
            assertTrue(wsContract.contains("app_started_at_ms"))

            val fileInfoSpec = specs.first { it.name == "file_info" }
            assertTrue(fileInfoSpec.description.contains("SHA-256"))
            assertTrue(fileInfoSpec.description.contains("termux_ssh"))

            val memProposeSpec = specs.first { it.name == "memory_propose" }
            assertTrue(memProposeSpec.description.contains("Предложения"))
            assertTrue(memProposeSpec.description.contains("баннером"))

            assertTrue(
                "ForgeMindApp.PROCESS_STARTED_AT_MS must be initialized at process start",
                ForgeMindApp.PROCESS_STARTED_AT_MS > 0L
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
