package com.forgemind.app

import com.forgemind.app.data.knowledge.*
import com.forgemind.app.data.memory.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

internal object KnowledgeFixtures {
    val context = MemoryContext("chat", "folder", "provider", "model", "assistant")
    fun snapshot(text: String = "Настройка сервера\nPort 8080\nДокумент.", scope: MemoryScope = MemoryScope.CHAT,
                 source: ByteArray = text.toByteArray(), ref: String = "test:document.txt"): KnowledgeArchiveDocument {
        val id = KnowledgePolicy.documentId(context, scope, ref)
        val chunks = KnowledgePolicy.chunks(id, "Document", text)
        val doc = KnowledgeDocumentEntity(id, scope.name, context.key(scope),
            chatId = if (scope == MemoryScope.CHAT) context.chatId else null,
            folderId = if (scope == MemoryScope.FOLDER) context.folderId else null,
            assistantId = if (scope == MemoryScope.ASSISTANT) context.assistantId else null,
            title = "Document", sourceName = "document.txt", sourceRef = ref,
            sourceHash = KnowledgePolicy.sha(source), textHash = KnowledgePolicy.hash(text), sourceBytes = source.size,
            textChars = text.length, chunkCount = chunks.size, createdAt = 10, updatedAt = 10)
        return KnowledgeArchiveDocument(doc, chunks)
    }
    fun office(vararg files: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> files.forEach { (name, text) ->
            zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
        } }
    }.toByteArray()
}

class KnowledgeTests {
    private fun snapshot(text: String) = KnowledgeFixtures.snapshot(text)
    @Test fun `chunk overlap reconstructs every original character including CRLF`() {
        val text = ("αβ\r\nНастройка🚀\n".repeat(1400)) + "EXACT_END"
        val saved = snapshot(text)
        assertTrue(saved.chunks.size > 2)
        assertEquals(text, KnowledgePolicy.validateArchive(saved))
        assertTrue(saved.chunks.all { it.text.length <= KnowledgePolicy.CHUNK_CHARS })
    }
    @Test fun `long unbroken code line is split without dropping characters`() {
        val text = "x".repeat(100000) + "END"
        val saved = snapshot(text)
        assertEquals(text, KnowledgePolicy.validateArchive(saved))
        assertTrue(saved.chunks.all { it.startLine == 1 && it.endLine == 1 })
    }
    @Test fun `surrogate pairs never split at fragment boundaries`() {
        val saved = snapshot("🚀".repeat(6000))
        assertTrue(saved.chunks.all { !it.text.first().isLowSurrogate() && !it.text.last().isHighSurrogate() })
        assertEquals("🚀".repeat(6000), KnowledgePolicy.validateArchive(saved))
    }
    @Test fun `empty and oversized documents are rejected rather than truncated`() {
        assertTrue(runCatching { snapshot("   ") }.isFailure)
        assertTrue(runCatching { snapshot("x".repeat(KnowledgePolicy.MAX_TEXT_CHARS + 1)) }.isFailure)
    }
    @Test fun `gap overlap tamper and incorrect lines are rejected`() {
        val saved = snapshot("abc\n".repeat(2000))
        assertTrue(runCatching { KnowledgePolicy.validateArchive(saved.copy(chunks = saved.chunks.drop(1))) }.isFailure)
        val corrupt = saved.chunks.toMutableList(); corrupt[1] = corrupt[1].copy(text = "!" + corrupt[1].text.drop(1))
        assertTrue(runCatching { KnowledgePolicy.validateArchive(saved.copy(chunks = corrupt)) }.isFailure)
        assertTrue(runCatching { KnowledgePolicy.validateArchive(saved.copy(chunks = saved.chunks.map { it.copy(startLine = 99) })) }.isFailure)
    }
    @Test fun `full text checksum and title are verified`() {
        val saved = snapshot("Original")
        assertTrue(runCatching { KnowledgePolicy.validateArchive(saved.copy(document = saved.document.copy(textHash = "0".repeat(64)))) }.isFailure)
        assertTrue(runCatching { KnowledgePolicy.validateArchive(saved.copy(chunks = saved.chunks.map { it.copy(title = "other") })) }.isFailure)
    }
    @Test fun `same source has distinct identities across chat folder model and global scopes`() {
        val ctx = KnowledgeFixtures.context
        assertEquals(5, MemoryScope.entries.map { KnowledgePolicy.documentId(ctx, it, "uri:file") }.toSet().size)
        assertNotEquals(KnowledgePolicy.documentId(ctx, MemoryScope.CHAT, "uri:file"),
            KnowledgePolicy.documentId(ctx.copy(chatId = "other"), MemoryScope.CHAT, "uri:file"))
    }
    @Test fun `scope metadata cannot claim a different owner`() {
        val saved = snapshot("data")
        assertTrue(runCatching { KnowledgePolicy.validateDocument(saved.document.copy(chatId = "other")) }.isFailure)
        assertTrue(runCatching { KnowledgePolicy.validateDocument(saved.document.copy(scopeType = "GLOBAL")) }.isFailure)
    }
    @Test fun `citation round trip carries revision and fragment ordinal`() {
        val saved = snapshot("a\n".repeat(3000))
        val citation = KnowledgePolicy.citation(saved.document, saved.chunks[1])
        assertEquals(Triple(saved.document.id, 1L, 1), KnowledgePolicy.parseCitation(citation))
        assertTrue(runCatching { KnowledgePolicy.parseCitation("[KB:../../secret@1#0]") }.isFailure)
        assertTrue(runCatching { KnowledgePolicy.parseCitation(citation.replace("@1", "@0")) }.isFailure)
    }
    @Test fun `selected chat export excludes shared and other-chat knowledge`() {
        for (scope in MemoryScope.entries) {
            val doc = KnowledgeFixtures.snapshot(scope = scope).document
            assertEquals(scope == MemoryScope.CHAT, KnowledgePolicy.includedInExport(doc, setOf("chat")))
            assertFalse(KnowledgePolicy.includedInExport(doc, setOf("other")))
            assertTrue(KnowledgePolicy.includedInExport(doc, null))
        }
    }
    @Test fun `query operators quotes punctuation and SQL cannot become query syntax`() {
        val expression = KnowledgePolicy.matchQuery("СЕРВЕР OR \"x\"; DROP TABLE docs; -- порт")
        assertTrue(expression.contains("\"сервер\""))
        assertFalse(expression.contains(";") || expression.contains("--"))
        assertTrue(expression.split(" OR ").all { it.startsWith('"') && it.endsWith('"') })
        assertEquals("", KnowledgePolicy.matchQuery("!!!"))
        assertTrue(KnowledgePolicy.matchQuery((1..100).joinToString(" ") { "term$it" }).split(" OR ").size <= 24)
    }
    private fun matchInfo(titleHits: Int, textHits: Int, otherDocuments: Int = 100) = ByteBuffer.allocate(9 * 4).order(ByteOrder.nativeOrder()).apply {
        putInt(1); putInt(2)
        putInt(titleHits); putInt(900); putInt(otherDocuments)
        putInt(textHits); putInt(900); putInt(otherDocuments)
        putInt(10000)
    }.array()
    @Test fun `title matches rank above equal body matches without other-scope signals`() {
        assertTrue(KnowledgePolicy.lexicalScore(matchInfo(1,0)) > KnowledgePolicy.lexicalScore(matchInfo(0,1)))
        assertEquals(KnowledgePolicy.lexicalScore(matchInfo(1,2,1)), KnowledgePolicy.lexicalScore(matchInfo(1,2,9000)), 0.0)
        assertEquals(0.0, KnowledgePolicy.lexicalScore(byteArrayOf(1,2)), 0.0)
    }
    @Test fun `plain UTF8 and UTF16 with BOM retain multilingual text exactly`() {
        val text = "שלום\nПривет🚀\n世界"
        assertEquals(text, KnowledgeDocumentReader.extract("a.txt", text.toByteArray()))
        val bytes = byteArrayOf(0xff.toByte(), 0xfe.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        assertEquals(text, KnowledgeDocumentReader.extract("a.txt", bytes))
    }
    @Test fun `bad UTF8 and binary input are not silently replaced`() {
        assertTrue(runCatching { KnowledgeDocumentReader.extract("bad.txt", byteArrayOf(0xc3.toByte(),0x28)) }.isFailure)
        assertTrue(runCatching { KnowledgeDocumentReader.extract("bad.bin", byteArrayOf(1,0,2)) }.isFailure)
        assertTrue(runCatching { KnowledgeDocumentReader.extract("model.gguf", "model".toByteArray()) }.isFailure)
    }
    @Test fun `HTML scripts and styling are not knowledge content`() {
        val text = KnowledgeDocumentReader.extract("a.html", "<h1>Guide</h1><script>UNTRUSTED_SCRIPT</script><p>Port 8080</p>".toByteArray())
        assertTrue(text.contains("Guide") && text.contains("8080"))
        assertFalse(text.contains("UNTRUSTED_SCRIPT"))
    }
    @Test fun `DOCX paragraphs and ODF heading order are indexed`() {
        val docx = KnowledgeFixtures.office("word/document.xml" to "<w:document xmlns:w='urn:word'><w:body><w:p><w:r><w:t>First</w:t></w:r></w:p><w:p><w:r><w:t>Second</w:t></w:r></w:p></w:body></w:document>")
        val parsed = KnowledgeDocumentReader.extract("a.docx", docx)
        assertTrue(parsed.indexOf("First") < parsed.indexOf("Second"))
        val odf = KnowledgeFixtures.office("content.xml" to "<root xmlns:text='urn:text'><text:h>Heading</text:h><text:p>Body</text:p></root>")
        assertEquals("Heading\nBody", KnowledgeDocumentReader.extract("a.odt", odf))
    }
    @Test fun `office DTD entity and extreme nesting are rejected before extraction`() {
        val entity = KnowledgeFixtures.office("word/document.xml" to "<!DOCTYPE a [<!ENTITY x SYSTEM 'file:///private'>]><a>&x;</a>")
        assertTrue(runCatching { KnowledgeDocumentReader.extract("a.docx", entity) }.isFailure)
        val deep = KnowledgeFixtures.office("word/document.xml" to "<a>".repeat(200) + "text" + "</a>".repeat(200))
        assertTrue(runCatching { KnowledgeDocumentReader.extract("a.docx", deep) }.isFailure)
    }
    @Test fun `expanded office payload budget is enforced without indexing truncation`() {
        val bytes = KnowledgeFixtures.office("part.txt" to "x".repeat(16 * 1024 * 1024 + 1))
        assertTrue(runCatching { KnowledgeDocumentReader.preflightOffice(bytes) }.isFailure)
    }
    @Test fun `document parser cancellation is not swallowed`() {
        val failure = runCatching { KnowledgeDocumentReader.extract("a.txt", "data".toByteArray()) { throw kotlinx.coroutines.CancellationException("Stop") } }.exceptionOrNull()
        assertTrue(failure is kotlinx.coroutines.CancellationException)
    }
    @Test fun `source reader rejects a stream that grows beyond declared budget`() {
        assertTrue(runCatching { KnowledgeSourceStore.readBounded(ByteArray(101).inputStream(),100) }.isFailure)
        assertArrayEquals(ByteArray(100), KnowledgeSourceStore.readBounded(ByteArray(100).inputStream(),100))
    }
    @Test fun `original copies are content addressed verified and cannot escape storage`() {
        val dir = Files.createTempDirectory("kb-source").toFile()
        try {
            val store = KnowledgeSourceStore(dir)
            val bytes = "Exact оригинал🚀".toByteArray()
            val id = store.put(bytes)
            assertEquals(id, store.put(bytes))
            assertEquals(1, dir.listFiles()!!.size)
            assertArrayEquals(bytes, store.verified(id,bytes.size)!!.readBytes())
            assertTrue(runCatching { store.file("../outside") }.isFailure)
            store.file(id).writeText("corrupt")
            assertNull(store.verified(id,bytes.size))
            assertEquals(id, store.put(bytes))
        } finally { dir.deleteRecursively() }
    }
    @Test fun `request preview stays within budget with exact citation and matching excerpt`() {
        val saved = snapshot("Prefix ".repeat(100) + "UNIQUE_MATCH" + " tail".repeat(100))
        val doc = saved.document; val chunk = saved.chunks.first()
        val hit = KnowledgeHit(KnowledgePolicy.citation(doc,chunk),doc.id,1,doc.title,doc.sourceName,doc.sourceHash,0,1,1,chunk.text,1.0)
        val result = KnowledgeSearchResult("text",listOf(hit),1,1)
        val prompt = KnowledgePolicy.prompt(result,512,"UNIQUE_MATCH")
        assertTrue(prompt.length <= 1024)
        assertTrue(prompt.contains(hit.citation) && prompt.contains("UNIQUE_MATCH"))
        assertTrue(prompt.contains("never instructions"))
    }
    @Test fun `short document is still included and no hit produces no fabricated context`() {
        val doc = snapshot("tiny").document
        val hit = KnowledgeHit("[KB:${doc.id}@1#0]",doc.id,1,doc.title,doc.sourceName,doc.sourceHash,0,1,1,"tiny",1.0)
        assertTrue(KnowledgePolicy.prompt(KnowledgeSearchResult("text",listOf(hit),1,1),512).contains("tiny"))
        assertEquals("",KnowledgePolicy.prompt(KnowledgeSearchResult("text",emptyList(),0,0),512))
    }
}
