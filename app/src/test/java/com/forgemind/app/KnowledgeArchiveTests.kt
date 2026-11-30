package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.knowledge.*
import com.forgemind.app.data.memory.MemoryScope
import com.forgemind.app.data.db.ChatSessionEntity
import java.io.ByteArrayOutputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class KnowledgeArchiveTests {
    private val original = "Exact original\nНастройка🚀".toByteArray()
    private fun saved() = KnowledgeFixtures.snapshot(String(original,Charsets.UTF_8), source = original)
    private fun bundle(snapshot: KnowledgeArchiveDocument = saved(), missing: Boolean = false) =
        ChatArchiveBundle(sessions=listOf(ChatSessionEntity("chat","Knowledge")), knowledgeDocuments=listOf(snapshot),
            missingKnowledgeSources=if(missing) listOf(snapshot.document.sourceHash) else emptyList())
    private fun zip(bundle: ChatArchiveBundle, files: Map<String,ByteArray> = mapOf(saved().document.sourceHash to original)): ByteArray =
        ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { stream -> ArchiveZipCodec.Writer(stream).apply {
            manifest(bundle)
            files.forEach { (hash,bytes) -> entry("knowledge_sources/$hash") { it.write(bytes) } }
            finish()
        } } }.toByteArray()
    @Test fun `ZIP8 restores complete extracted text citations and verified original`() {
        val restored = ArchivePreviewReader.inspectDetailed(zip(bundle().copy(formatVersion=8)).inputStream())
        assertTrue(restored.integrityVerified)
        assertEquals(8,restored.bundle.formatVersion)
        assertEquals(saved(),restored.bundle.knowledgeDocuments.single())
        assertEquals(String(original,Charsets.UTF_8),KnowledgePolicy.validateArchive(restored.bundle.knowledgeDocuments.single()))
    }
    @Test fun `missing original must be explicit while indexed text remains restorable`() {
        assertTrue(runCatching { ArchivePreviewReader.inspect(zip(bundle(),emptyMap()).inputStream()) }.isFailure)
        val restored = ArchivePreviewReader.inspectDetailed(zip(bundle(missing=true),emptyMap()).inputStream())
        assertTrue(restored.integrityVerified)
        assertEquals(listOf(saved().document.sourceHash),restored.bundle.missingKnowledgeSources)
    }
    @Test fun `original content hash is checked independently of archive integrity manifest`() {
        assertTrue(runCatching { ArchivePreviewReader.inspect(zip(bundle(),mapOf(saved().document.sourceHash to "wrong".toByteArray())).inputStream()) }.isFailure)
    }
    @Test fun `original source length mismatch is rejected`() {
        val wrong = saved().let { it.copy(document=it.document.copy(sourceBytes=it.document.sourceBytes+1)) }
        assertTrue(runCatching { ArchivePreviewReader.inspect(zip(bundle(wrong)).inputStream()) }.isFailure)
    }
    @Test fun `orphan original and false missing-source record are rejected`() {
        val unexpected=mapOf(saved().document.sourceHash to original,"0".repeat(64) to byteArrayOf(1))
        assertTrue(runCatching { ArchivePreviewReader.inspect(zip(bundle(),unexpected).inputStream()) }.isFailure)
        assertTrue(runCatching { ArchivePreviewReader.inspect(zip(bundle().copy(missingKnowledgeSources=listOf("0".repeat(64)))).inputStream()) }.isFailure)
    }
    @Test fun `corrupt fragment and foreign owner are rejected before import`() {
        val corrupt=saved().let { it.copy(chunks=it.chunks.map { chunk -> chunk.copy(text="wrong") }) }
        assertTrue(runCatching { ArchivePreviewReader.inspect(zip(bundle(corrupt)).inputStream()) }.isFailure)
        val foreign=KnowledgeFixtures.snapshot(scope=MemoryScope.FOLDER)
        assertTrue(runCatching { ArchivePreviewReader.inspect(zip(bundle(foreign),mapOf(foreign.document.sourceHash to foreign.chunks.single().text.toByteArray())).inputStream()) }.isFailure)
    }
    @Test fun `old formats cannot hide new knowledge data that old readers would discard`() {
        assertTrue(runCatching { ArchivePreviewReader.inspect(zip(bundle().copy(formatVersion=7)).inputStream()) }.isFailure)
        val old=ChatArchiveBundle(formatVersion=7,sessions=listOf(ChatSessionEntity("chat","Old")))
        assertEquals(7,ArchivePreviewReader.inspect(zip(old,emptyMap()).inputStream()).first.formatVersion)
    }
    @Test fun `preview reports source conflicts as preserving existing data`() {
        val current=bundle()
        val incoming=bundle(saved().let { it.copy(document=it.document.copy(title="Different"), chunks=it.chunks.map { c -> c.copy(title="Different") }) })
        val difference=ArchiveComparison.compare(current,incoming).single { it.kind=="База знаний" }
        assertEquals("Сохранить текущую запись",difference.action)
    }
}
