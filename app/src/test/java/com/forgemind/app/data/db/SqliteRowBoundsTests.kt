package com.forgemind.app.data.db

import org.junit.Assert.*
import org.junit.Test

/** Storage layout must never change the logical content submitted by the caller. */
class SqliteRowBoundsTests {
    @Test fun longResponseAndThinkingRemainExact() {
        val message = ChatMessageEntity(
            id = "m", sessionId = "s", orderIndex = 1, role = "ASSISTANT",
            content = "Ответ🚀世界\u0000".repeat(200_000) + "ANSWER_END",
            thinking = "Рассуждение🧠".repeat(200_000) + "THINKING_END",
            toolCallsJson = """[{"arguments":"${"A".repeat(400_000)}","thoughtSignature":"keep"}]""",
            toolCardsJson = """[{"diffText":"${"B".repeat(500_000)}"}]""",
            attachmentsJson = """[{"previewText":"${"C".repeat(300_000)}"}]"""
        )
        assertSame(message, SqliteRowBounds.sanitizeMessage(message))
        assertEquals(message.toolCallsJson, SqliteRowBounds.sanitizeToolCallsJson(message.toolCallsJson))
        assertEquals(message.toolCardsJson, SqliteRowBounds.sanitizeToolCardsJson(message.toolCardsJson))
        assertEquals(message.attachmentsJson, SqliteRowBounds.sanitizeAttachmentsJson(message.attachmentsJson))
    }

    @Test fun largeSnapshotKeepsBothFileVersionsAndFullDiff() {
        val snapshot = FileSnapshotEntity(
            id = "f", sessionId = "s", messageId = "m", envType = "internal",
            filePath = "large.kt", fileExistedBefore = true,
            previousContent = "old\n".repeat(400_000), newContent = "new\n".repeat(400_000),
            diffPreview = "+line\n".repeat(100_000)
        )
        assertSame(snapshot, SqliteRowBounds.sanitizeSnapshot(snapshot))
        assertNull(SqliteRowBounds.sanitizeSnapshot(snapshot.copy(previousContent = null)).previousContent)
    }

    @Test fun toolArgumentsAreNotReplacedWithTruncationMetadata() {
        val arguments = """{"content":"${"Данные".repeat(100_000)}","tail":"END"}"""
        assertEquals(arguments, SqliteRowBounds.compactArgumentsJson(arguments, 100, "file_write"))
    }

    @Test fun inlineThresholdChoosesLayoutWithoutCuttingText() {
        assertNull(LargeTextCodec.externalBytes(null))
        assertNull(LargeTextCodec.externalBytes(""))
        assertNull(LargeTextCodec.externalBytes("x".repeat(LargeTextCodec.INLINE_BYTES)))
        val text = "x".repeat(LargeTextCodec.INLINE_BYTES + 1)
        assertArrayEquals(text.toByteArray(Charsets.UTF_8), LargeTextCodec.externalBytes(text))
    }

    @Test fun shortTextContainingNulUsesExternalBlobStorage() {
        val text = "before\u0000after"
        val bytes = requireNotNull(LargeTextCodec.externalBytes(text))
        assertEquals(text, LargeTextCodec.decode(bytes))
        assertEquals(LargeTextCodec.hash(text.toByteArray(Charsets.UTF_8)), LargeTextCodec.hash(bytes))
    }

    @Test fun byteChunksCanSplitUnicodeWithoutLosingCharactersOrNul() {
        // A four-byte emoji crosses the first 64 KiB boundary.
        val text = "x".repeat(LargeTextCodec.CHUNK_BYTES - 1) + "🚀\u0000世界" + "Я".repeat(100_000)
        val bytes = requireNotNull(LargeTextCodec.externalBytes(text))
        val chunks = bytes.toList().chunked(LargeTextCodec.CHUNK_BYTES).map { it.toByteArray() }
        val joined = java.io.ByteArrayOutputStream().apply { chunks.forEach { write(it) } }.toByteArray()
        assertEquals(text, LargeTextCodec.decode(joined))
        assertEquals(LargeTextCodec.hash(bytes), LargeTextCodec.hash(joined))
        assertTrue(chunks.all { it.size <= LargeTextCodec.CHUNK_BYTES })
    }

    @Test(expected = java.nio.charset.CharacterCodingException::class)
    fun corruptUtf8FailsExplicitlyInsteadOfReplacingCharacters() {
        LargeTextCodec.decode(byteArrayOf(0xf0.toByte(), 0x9f.toByte()))
    }

    @Test fun cursorWindowFailureDetectionStillRecognizesWrappedErrors() {
        val exact = IllegalStateException("Couldn't read row 287, col 0 from CursorWindow")
        assertTrue(SqliteRowBounds.isCursorWindowOverflow(exact))
        assertTrue(SqliteRowBounds.isCursorWindowOverflow(RuntimeException("wrapped", exact)))
        assertTrue(SqliteRowBounds.isCursorWindowOverflow(RuntimeException("Row too big to fit into CursorWindow")))
        assertFalse(SqliteRowBounds.isCursorWindowOverflow(IllegalStateException("Unrelated state error")))
        assertFalse(SqliteRowBounds.isCursorWindowOverflow(null))
    }
}
