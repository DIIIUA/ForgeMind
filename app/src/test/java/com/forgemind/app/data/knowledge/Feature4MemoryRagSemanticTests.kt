package com.forgemind.app.data.knowledge

import com.forgemind.app.KnowledgeFixtures
import com.forgemind.app.bridge.InAppDocumentParser
import com.forgemind.app.data.memory.MemoryContext
import com.forgemind.app.data.memory.MemoryPolicy
import com.forgemind.app.data.memory.MemoryScope
import com.forgemind.app.ui.screens.settings.SettingsSearchActionType
import com.forgemind.app.ui.screens.settings.SettingsSearchCatalog
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Feature4MemoryRagSemanticTests {

    @Test
    fun `XLSX sorts worksheets numerically and concatenates all inlineStr text runs`() {
        val xlsx = KnowledgeFixtures.office(
            "xl/worksheets/sheet10.xml" to """<worksheet><sheetData><row><c t="inlineStr"><is><r><t>Tenth</t></r></is></c></row></sheetData></worksheet>""",
            "xl/worksheets/sheet2.xml" to """<worksheet><sheetData><row><c t="inlineStr"><is><r><t>Hello </t></r><r><t>World</t></r></is></c></row></sheetData></worksheet>""",
            "xl/worksheets/sheet1.xml" to """<worksheet><sheetData><row><c t="inlineStr"><is><t>First</t></is></c></row></sheetData></worksheet>"""
        )
        val parsed = InAppDocumentParser.parseOfficeOrStructuredDocument("report.xlsx", xlsx).text
        val idx1 = parsed.indexOf("sheet1")
        val idx2 = parsed.indexOf("sheet2")
        val idx10 = parsed.indexOf("sheet10")
        assertTrue("sheet1 must precede sheet2: $parsed", idx1 in 0 until idx2)
        assertTrue("sheet2 must precede sheet10: $parsed", idx2 in 0 until idx10)
        assertTrue("All inlineStr <t> runs must be concatenated: $parsed", parsed.contains("Hello World"))
    }

    @Test
    fun `ODF preview parser preserves both headings and paragraphs in document order`() {
        val odt = KnowledgeFixtures.office(
            "content.xml" to """<office:document-content xmlns:office="urn:o" xmlns:text="urn:t"><office:body><text:h>Chapter 1</text:h><text:p>Intro paragraph</text:p><text:h>Chapter 2</text:h><text:p>Second body</text:p></office:body></office:document-content>"""
        )
        val parsed = InAppDocumentParser.parseOfficeOrStructuredDocument("notes.odt", odt).text
        assertTrue(parsed.contains("Chapter 1"))
        assertTrue(parsed.contains("Intro paragraph"))
        assertTrue(parsed.contains("Chapter 2"))
        assertTrue(parsed.contains("Second body"))
        assertTrue(parsed.indexOf("Chapter 1") < parsed.indexOf("Intro paragraph"))
        assertTrue(parsed.indexOf("Intro paragraph") < parsed.indexOf("Chapter 2"))
        assertTrue(parsed.indexOf("Chapter 2") < parsed.indexOf("Second body"))
    }

    @Test
    fun `InAppDocumentParser propagates cancellation and blocks oversized archive entry count`() {
        val docx = KnowledgeFixtures.office(
            "word/document.xml" to "<w:document xmlns:w='urn:word'><w:body><w:p><w:r><w:t>Data</w:t></w:r></w:p></w:body></w:document>"
        )
        val cancelFailure = runCatching {
            InAppDocumentParser.parseOfficeOrStructuredDocument("a.docx", docx) {
                throw CancellationException("User cancelled")
            }
        }.exceptionOrNull()
        assertTrue(cancelFailure is CancellationException)

        val manyEntries = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                repeat(2005) { i ->
                    zip.putNextEntry(ZipEntry("f$i.txt"))
                    zip.write("a".toByteArray())
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        val entryLimitError = runCatching {
            InAppDocumentParser.parseOfficeOrStructuredDocument("bomb.docx", manyEntries)
        }.exceptionOrNull()
        assertNotNull("Archives with >2000 entries must be rejected", entryLimitError)
    }

    @Test
    fun `SettingsSearchCatalog surfaces Knowledge Base RAG dialog for EN and RU queries`() {
        for (query in listOf("rag", "knowledge", "pdf", "база знаний", "документы")) {
            val hits = SettingsSearchCatalog.search(query, isPlayStoreBuild = false)
            assertTrue(
                "Query '$query' should match knowledge_rag entry, got: ${hits.map { it.id }}",
                hits.any { it.id == "knowledge_rag" && it.actionType == SettingsSearchActionType.OPEN_KNOWLEDGE_DIALOG }
            )
        }
    }

    @Test
    fun `MemoryPolicy only permits CHAT and GLOBAL scopes and flags legacy shared notes`() {
        val ctx = MemoryContext("c1", "f1", "openai", "gpt-4o", "a1")
        val chatNote = MemoryPolicy.note(ctx, MemoryScope.CHAT, "Chat fact", "Only here")
        val globalNote = MemoryPolicy.note(ctx, MemoryScope.GLOBAL, "Profile", "User prefers dark UI")
        assertFalse(MemoryPolicy.needsOwnerReview(chatNote))
        assertFalse(MemoryPolicy.needsOwnerReview(globalNote))
        assertTrue(ctx.allows(chatNote))
        assertTrue(ctx.allows(globalNote))
        assertTrue(runCatching { MemoryPolicy.requireWritableScope(MemoryScope.FOLDER) }.isFailure)
        assertTrue(runCatching { MemoryPolicy.requireWritableScope(MemoryScope.MODEL) }.isFailure)
        assertTrue(runCatching { MemoryPolicy.requireWritableScope(MemoryScope.ASSISTANT) }.isFailure)
    }
}
