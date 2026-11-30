package com.forgemind.app

import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class ArchiveIntegrityTests {
    @get:Rule val folder = TemporaryFolder()
    private fun message(content: String = "answer", thinking: String = "reasoning") =
        ChatMessageEntity("m", "s", 0, "ASSISTANT", content, thinking, createdAt = 0)
    private fun bundle(message: ChatMessageEntity = message()) = ChatArchiveBundle(exportedAt = 0,
        sessions = listOf(ChatSessionEntity("s", "test", createdAt = 0, updatedAt = 0)), messages = listOf(message))
    private fun archive(bundle: ChatArchiveBundle, attachments: Map<String, ByteArray> = emptyMap()): ByteArray =
        ByteArrayOutputStream().also { bytes -> ZipOutputStream(bytes).use { zip ->
            val writer = ArchiveZipCodec.Writer(zip)
            writer.manifest(bundle)
            attachments.forEach { (path, data) -> writer.entry(path) { it.write(data) } }
            writer.finish()
        } }.toByteArray()
    private fun entries(bytes: ByteArray): LinkedHashMap<String, ByteArray> = linkedMapOf<String, ByteArray>().also { result ->
        ZipInputStream(bytes.inputStream()).use { zip -> while(true) {
            val entry = zip.nextEntry ?: break
            result[entry.name] = zip.readBytes(); zip.closeEntry()
        } }
    }
    private fun repack(entries: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> entries.forEach { (name, data) ->
            zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry()
        } }
    }.toByteArray()

    @Test fun unicodeReasoningAndJsonRoundTripWithVerifiedEntries() {
        val original = bundle(message("Привет🚀世界\u0000".repeat(30_000) + "ANSWER_END", "Мысль🧠".repeat(30_000) + "THINKING_END"))
        val inspected = ArchivePreviewReader.inspectDetailed(archive(original).inputStream())
        assertEquals(original, inspected.bundle)
        assertTrue(inspected.integrityVerified)
        assertEquals(1, inspected.verifiedEntries)
    }

    @Test fun manifestOverTheOld32MiBLimitIsReadWithoutClipping() {
        val original = bundle(message("x".repeat(33 * 1024 * 1024) + "LONG_ANSWER_END"))
        val restored = ArchivePreviewReader.inspectDetailed(archive(original).inputStream())
        assertEquals(original.messages.single().content, restored.bundle.messages.single().content)
        assertTrue(restored.integrityVerified)
    }

    @Test fun alteredReasoningWithValidZipCrcStillFailsIntegrity() {
        val content = entries(archive(bundle()))
        content["manifest.json"] = content.getValue("manifest.json").toString(Charsets.UTF_8)
            .replace("reasoning", "different").toByteArray()
        assertThrows(IllegalArgumentException::class.java) { ArchivePreviewReader.inspectDetailed(repack(content).inputStream()) }
    }

    @Test fun missingAndUnexpectedEntriesAreNotSilentlyIgnored() {
        val bytes = archive(bundle(), mapOf("attachments/file.bin" to byteArrayOf(1, 2, 3)))
        val removed = entries(bytes).apply { remove("attachments/file.bin") }
        assertThrows(IllegalArgumentException::class.java) { ArchivePreviewReader.inspectDetailed(repack(removed).inputStream()) }
        val added = entries(bytes).apply { put("extra.bin", byteArrayOf(7)) }
        assertThrows(IllegalArgumentException::class.java) { ArchivePreviewReader.inspectDetailed(repack(added).inputStream()) }
    }

    @Test fun legacyVersionsRemainReadableWithoutInventingVerification() {
        for(version in 1..5) {
            val original = bundle().copy(formatVersion = version)
            val bytes = repack(mapOf("manifest.json" to Json.encodeToString(original).toByteArray()))
            val read = ArchivePreviewReader.inspectDetailed(bytes.inputStream())
            assertEquals(original, read.bundle)
            assertFalse(read.integrityVerified)
            assertEquals(0, read.verifiedEntries)
        }
    }

    @Test fun newFormatRequiresItsIntegrityIndex() {
        val bytes = repack(mapOf("manifest.json" to Json.encodeToString(bundle()).toByteArray()))
        assertThrows(IllegalArgumentException::class.java) { ArchivePreviewReader.inspectDetailed(bytes.inputStream()) }
    }

    @Test fun unsafePathsAndAliasesAreRejected() {
        for(path in listOf("../escape", "/absolute", "a/../b", "a//b", "./a", "C:/file", "a\\b", "a\u0000b")) {
            assertThrows(IllegalArgumentException::class.java) { ArchiveZipCodec.validatePath(path) }
        }
    }

    @Test fun sameNamedAttachmentsFromDifferentDirectoriesHaveDistinctPaths() {
        val first = folder.newFolder("first").resolve("same.txt").apply { writeText("first") }
        val second = folder.newFolder("second").resolve("same.txt").apply { writeText("second") }
        assertNotEquals(ArchiveAttachmentPaths.relative(first), ArchiveAttachmentPaths.relative(second))
        assertEquals(ArchiveAttachmentPaths.relative(first), ArchiveAttachmentPaths.relative(requireNotNull(first.parentFile).resolve("./same.txt")))
    }

    @Test fun danglingAttachmentMappingIsRejectedBeforeRestore() {
        val original = bundle().copy(attachmentPaths = mapOf("/original/file" to "absent.bin"))
        assertThrows(IllegalArgumentException::class.java) { ArchivePreviewReader.inspectDetailed(archive(original).inputStream()) }
    }

    @Test fun duplicateIdsAreRejectedEvenWithValidChecksums() {
        val original = bundle().let { it.copy(messages = it.messages + it.messages) }
        assertThrows(IllegalArgumentException::class.java) { ArchivePreviewReader.inspectDetailed(archive(original).inputStream()) }
    }

    @Test fun fullRestoreVerificationDetectsLossBeyondVisiblePreview() {
        val original = message("a".repeat(10_000) + "TAIL", "thought".repeat(10_000) + "TAIL")
        for(actual in listOf(original.copy(content = original.content.dropLast(1)), original.copy(thinking = ""),
            original.copy(toolCallsJson = "[{}]"), original.copy(attachmentsJson = "[{}]"), original.copy(promptTokens = 10))) {
            assertThrows(IllegalStateException::class.java) { ArchiveRestoreVerification.requireExact("message", original.id, original, actual) }
        }
        ArchiveRestoreVerification.requireExact("message", original.id, original, original.copy())
    }

    @Test fun comparisonShowsTailChangesAndSnapshotsInsteadOfIdenticalPreviews() {
        val old = bundle(message("x".repeat(1000) + "OLD", "thought"))
        val next = old.copy(messages = listOf(old.messages.single().copy(content = "x".repeat(1000) + "NEW")))
        val change = ArchiveComparison.compare(old, next).single { it.kind == "Сообщение" }
        assertNotEquals(change.before, change.after)
        assertEquals("Заменить", change.action)
    }

    @Test fun remappingAttachmentsPreservesUnknownProviderMetadata() {
        val original = """[{"localPath":"/old/a.png","provider_extra":{"opaque":"SIGNATURE_KEEP"},"unknownFutureFlag":true}]"""
        val remapped = ArchiveAttachmentPaths.remapMetadata(original) { "/new/a.png" }
        assertEquals(Json.parseToJsonElement(original.replace("/old/a.png", "/new/a.png")), Json.parseToJsonElement(remapped))
    }

    @Test fun unmodifiedAttachmentMetadataRetainsEvenItsOriginalFormatting() {
        val original = """[ { "localPath" : "/missing/a.png", "future" : [1,2,3] } ]"""
        assertEquals(original, ArchiveAttachmentPaths.remapMetadata(original) { null })
    }
}
