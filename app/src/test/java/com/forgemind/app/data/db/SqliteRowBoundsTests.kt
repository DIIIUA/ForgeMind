package com.forgemind.app.data.db

import com.forgemind.app.data.model.AttachmentKind
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.ToolCallInfo
import com.forgemind.app.data.model.ToolExecutionCard
import com.forgemind.app.data.model.ToolExecutionStatus
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SqliteRowBoundsTests {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun truncateUtf8Bytes_preservesMultibyteAndSurrogatePairs() {
        val text = "Привет🚀世界".repeat(500)
        val truncated = SqliteRowBounds.truncateUtf8Bytes(text, 1000, "...[cut]")
        assertTrue(truncated.toByteArray(Charsets.UTF_8).size <= 1000)
        assertTrue(truncated.endsWith("...[cut]"))
        val prefix = truncated.removeSuffix("...[cut]")
        for (i in prefix.indices) {
            val ch = prefix[i]
            if (Character.isHighSurrogate(ch)) {
                assertTrue("Unpaired high surrogate at $i", i + 1 < prefix.length && Character.isLowSurrogate(prefix[i + 1]))
            }
        }
    }

    @Test
    fun sanitizeMessage_fastPathReturnsSameInstanceForNormalRow() {
        val msg = ChatMessageEntity(
            id = "m1",
            sessionId = "s1",
            orderIndex = 1,
            role = "ASSISTANT",
            content = "Обычный короткий ответ",
            thinking = "Короткое рассуждение"
        )
        assertSame(msg, SqliteRowBounds.sanitizeMessage(msg))
    }

    @Test
    fun sanitizeMessage_capsHugeContentThinkingCardsCallsAndAttachmentsWithinCursorWindow() {
        val hugeContent = "Я".repeat(1_500_000) // ~3 MB UTF-8
        val hugeThinking = "Д".repeat(1_000_000) // ~2 MB UTF-8
        val hugeCards = json.encodeToString(
            listOf(
                ToolExecutionCard(
                    callId = "c1",
                    toolName = "file_write",
                    status = ToolExecutionStatus.SUCCESS,
                    summary = "Wrote large file",
                    argumentsJson = """{"path":"big.txt","content":"${"A".repeat(400_000)}"}""",
                    resultPreview = "ok",
                    diffText = "+line\n".repeat(450_000) // > 2.5 MB
                )
            )
        )
        val hugeCalls = json.encodeToString(
            listOf(
                ToolCallInfo(
                    id = "c1",
                    name = "file_write",
                    argumentsJson = """{"path":"big.txt","content":"${"B".repeat(1_800_000)}"}""",
                    thoughtSignature = "sig_small_keep_me"
                )
            )
        )
        val hugeAttachments = json.encodeToString(
            listOf(
                ChatAttachment(
                    id = "a1",
                    name = "dump.txt",
                    mimeType = "text/plain",
                    localPath = "/data/user/0/com.forgemind.app/files/dump.txt",
                    sizeBytes = 1_200_000L,
                    kind = AttachmentKind.CODE_TEXT,
                    previewText = "X".repeat(1_000_000)
                )
            )
        )

        val msg = ChatMessageEntity(
            id = "row-287",
            sessionId = "s1",
            orderIndex = 287,
            role = "ASSISTANT",
            content = hugeContent,
            thinking = hugeThinking,
            toolCardsJson = hugeCards,
            toolCallsJson = hugeCalls,
            attachmentsJson = hugeAttachments
        )

        val sanitized = SqliteRowBounds.sanitizeMessage(msg)

        val contentBytes = sanitized.content.toByteArray(Charsets.UTF_8).size
        val thinkingBytes = sanitized.thinking.toByteArray(Charsets.UTF_8).size
        val cardsBytes = sanitized.toolCardsJson.toByteArray(Charsets.UTF_8).size
        val callsBytes = sanitized.toolCallsJson.toByteArray(Charsets.UTF_8).size
        val attBytes = sanitized.attachmentsJson.toByteArray(Charsets.UTF_8).size
        val totalBytes = contentBytes + thinkingBytes + cardsBytes + callsBytes + attBytes

        assertTrue("content=$contentBytes", contentBytes <= SqliteRowBounds.MAX_CONTENT_BYTES)
        assertTrue("thinking=$thinkingBytes", thinkingBytes <= SqliteRowBounds.MAX_THINKING_BYTES)
        assertTrue("cards=$cardsBytes", cardsBytes <= SqliteRowBounds.MAX_TOOL_CARDS_JSON_BYTES)
        assertTrue("calls=$callsBytes", callsBytes <= SqliteRowBounds.MAX_TOOL_CALLS_JSON_BYTES)
        assertTrue("attachments=$attBytes", attBytes <= SqliteRowBounds.MAX_ATTACHMENTS_JSON_BYTES)
        assertTrue("total=$totalBytes must stay far below 2 MB CursorWindow", totalBytes < 1_000_000)

        // All JSON columns must remain valid and preserve essential metadata.
        val decodedCards = json.decodeFromString<List<ToolExecutionCard>>(sanitized.toolCardsJson)
        assertEquals(1, decodedCards.size)
        assertEquals("file_write", decodedCards[0].toolName)
        assertTrue(decodedCards[0].diffText!!.toByteArray(Charsets.UTF_8).size <= SqliteRowBounds.MAX_CARD_DIFF_BYTES)
        assertTrue(json.parseToJsonElement(decodedCards[0].argumentsJson).jsonObject["_truncated"]?.jsonPrimitive?.content == "true")

        val decodedCalls = json.decodeFromString<List<ToolCallInfo>>(sanitized.toolCallsJson)
        assertEquals(1, decodedCalls.size)
        assertEquals("sig_small_keep_me", decodedCalls[0].thoughtSignature)
        assertTrue(json.parseToJsonElement(decodedCalls[0].argumentsJson).jsonObject["_truncated"]?.jsonPrimitive?.content == "true")

        val decodedAtts = json.decodeFromString<List<ChatAttachment>>(sanitized.attachmentsJson)
        assertEquals(1, decodedAtts.size)
        assertEquals("dump.txt", decodedAtts[0].name)
        assertEquals("/data/user/0/com.forgemind.app/files/dump.txt", decodedAtts[0].localPath)
        assertTrue((decodedAtts[0].previewText?.toByteArray(Charsets.UTF_8)?.size ?: 0) <= SqliteRowBounds.MAX_ATTACHMENT_PREVIEW_BYTES)
    }

    @Test
    fun sanitizeToolCardsJson_handlesHundredsOfCardsWithinBudget() {
        val manyCards = (1..250).map { i ->
            ToolExecutionCard(
                callId = "call-$i",
                toolName = "shell_exec",
                status = ToolExecutionStatus.SUCCESS,
                summary = "Step $i " + "s".repeat(500),
                argumentsJson = """{"cmd":"echo $i ${"x".repeat(2000)}"}""",
                resultPreview = "out ".repeat(500),
                diffText = "+diff ".repeat(1000)
            )
        }
        val safe = SqliteRowBounds.sanitizeToolCardsJson(json.encodeToString(manyCards))
        assertTrue(safe.toByteArray(Charsets.UTF_8).size <= SqliteRowBounds.MAX_TOOL_CARDS_JSON_BYTES)
        val decoded = json.decodeFromString<List<ToolExecutionCard>>(safe)
        assertTrue(decoded.isNotEmpty())
    }

    @Test
    fun sanitizeSnapshot_omitsOversizedContentInsteadOfStoringCorruptTruncatedFile() {
        val normal = FileSnapshotEntity(
            id = "snap1",
            sessionId = "s1",
            messageId = "m1",
            envType = "internal",
            filePath = "a.kt",
            fileExistedBefore = true,
            previousContent = "old",
            newContent = "new",
            diffPreview = "-old\n+new"
        )
        assertSame(normal, SqliteRowBounds.sanitizeSnapshot(normal))

        val huge = normal.copy(
            id = "snap2",
            previousContent = "P".repeat(1_500_000),
            newContent = "N".repeat(1_500_000),
            diffPreview = "+D\n".repeat(100_000)
        )
        val sanitized = SqliteRowBounds.sanitizeSnapshot(huge)
        assertNull(sanitized.previousContent)
        assertNull(sanitized.newContent)
        assertTrue(sanitized.diffPreview.toByteArray(Charsets.UTF_8).size <= SqliteRowBounds.MAX_SNAPSHOT_DIFF_BYTES)
    }

    @Test
    fun isCursorWindowOverflow_detectsAndroidCursorWindowCrash() {
        val exact = IllegalStateException(
            "Couldn't read row 287, col 0 from CursorWindow.  Make sure the Cursor is initialized correctly before accessing data from it."
        )
        assertTrue(SqliteRowBounds.isCursorWindowOverflow(exact))
        assertTrue(SqliteRowBounds.isCursorWindowOverflow(RuntimeException("wrapped", exact)))
        assertTrue(SqliteRowBounds.isCursorWindowOverflow(RuntimeException("Row too big to fit into CursorWindow requiredPos=287")))
        assertFalse(SqliteRowBounds.isCursorWindowOverflow(IllegalStateException("Unrelated state error")))
    }
}
