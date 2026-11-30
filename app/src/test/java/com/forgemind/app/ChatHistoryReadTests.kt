package com.forgemind.app

import com.forgemind.app.agent.ChatHistoryReadPolicy
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.model.ConversationBranching
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ChatHistoryReadTests {
    private val chat = ChatSessionEntity("owner", "Original chat")
    private fun message(id: String, order: Int, content: String, thinking: String = "") =
        ChatMessageEntity(id, chat.id, order, "ASSISTANT", content = content, thinking = thinking)

    @Test fun omittedOrCurrentTargetUsesCallingChatOnly() {
        assertEquals("caller", ChatHistoryReadPolicy.target(null, "caller"))
        assertEquals("caller", ChatHistoryReadPolicy.target(" current ", "caller"))
        assertEquals("other", ChatHistoryReadPolicy.target("other", "caller"))
        assertTrue(runCatching { ChatHistoryReadPolicy.target(null, "") }.isFailure)
    }

    @Test fun originalsBeforeCompactionAndExcludedTurnsRemainReadable() {
        val original = message("old", 0, "Original before summary").copy(excludedFromContext = true)
        val result = ChatHistoryReadPolicy.read(chat.copy(compactedSummary = "Short summary", compactedUpToOrder = 10),
            listOf(original, message("new", 11, "New answer")), "owner")
        val rows = result.getValue("messages").jsonArray
        assertEquals(listOf("Original before summary", "New answer"), rows.map { it.jsonObject.getValue("content").jsonPrimitive.content })
        assertTrue(rows.first().jsonObject.getValue("excluded_from_context").jsonPrimitive.boolean)
    }

    @Test fun longContentAndThinkingRoundTripAcrossEveryPageWithoutLoss() {
        val content = "Long answer: 🧠 текст\n".repeat(60000)
        val thinking = "Reasoning: 🔍 проверка\n".repeat(20000)
        val originals = listOf(message("large", 0, content, thinking), message("tail", 1, "TAIL"))
        for ((field, expected) in listOf("content" to (content + "TAIL"), "thinking" to thinking)) {
            var cursor = buildJsonObject { put("field", field) }
            val reconstructed = StringBuilder()
            var pages = 0
            while (true) {
                val page = ChatHistoryReadPolicy.read(chat, originals, "caller",
                    field = cursor.getValue("field").jsonPrimitive.content,
                    offsetMessages = cursor["offset_messages"]?.jsonPrimitive?.int ?: 0,
                    offsetChar = cursor["offset_char"]?.jsonPrimitive?.int ?: 0, limitChars = 4097)
                for (row in page.getValue("messages").jsonArray) {
                    val text = row.jsonObject.getValue("content").jsonPrimitive.content
                    assertFalse(text.firstOrNull()?.isLowSurrogate() == true)
                    assertFalse(text.lastOrNull()?.isHighSurrogate() == true)
                    reconstructed.append(text)
                }
                assertTrue(++pages < 2000)
                if (page["next_cursor"] == JsonNull) break
                cursor = page.getValue("next_cursor").jsonObject
                assertEquals("owner", cursor.getValue("session_id").jsonPrimitive.content)
            }
            assertEquals(expected, reconstructed.toString())
        }
        assertEquals(content, originals.first().content)
        assertEquals(thinking, originals.first().thinking)
    }

    @Test fun continuationKeepsOtherChatAndAllBranchesInsteadOfReturningToCaller() {
        val a = message("a", 0, "A").copy(parentMessageId = ConversationBranching.ROOT_KEY)
        val b = message("b", 1, "B").copy(parentMessageId = ConversationBranching.ROOT_KEY)
        val first = ChatHistoryReadPolicy.read(chat, listOf(a, b), "different-caller", allBranches = true, limitMessages = 1)
        val cursor = first.getValue("next_cursor").jsonObject
        assertEquals(chat.id, ChatHistoryReadPolicy.target(cursor["session_id"]?.jsonPrimitive?.content, "different-caller"))
        assertTrue(cursor.getValue("all_branches").jsonPrimitive.boolean)
        val second = ChatHistoryReadPolicy.read(chat, listOf(a, b), "different-caller",
            offsetMessages = cursor.getValue("offset_messages").jsonPrimitive.int,
            allBranches = cursor.getValue("all_branches").jsonPrimitive.boolean)
        assertEquals("B", second.getValue("messages").jsonArray.single().jsonObject.getValue("content").jsonPrimitive.content)
    }

    @Test fun exactMessageMayReadUnselectedBranchButNeverAnotherChat() {
        val a = message("a", 0, "Unselected").copy(parentMessageId = ConversationBranching.ROOT_KEY)
        val b = message("b", 1, "Selected").copy(parentMessageId = ConversationBranching.ROOT_KEY)
        val other = message("foreign", 2, "Private").copy(sessionId = "other")
        val page = ChatHistoryReadPolicy.read(chat, listOf(a, b, other), "owner", messageId = "a")
        assertEquals("Unselected", page.getValue("messages").jsonArray.single().jsonObject.getValue("content").jsonPrimitive.content)
        assertTrue(runCatching { ChatHistoryReadPolicy.read(chat, listOf(a, b, other), "owner", messageId = "foreign") }.isFailure)
    }

    @Test fun thinkOnlyStreamingRowIsPresentInsteadOfBeingCalledEmptyHistory() {
        val page = ChatHistoryReadPolicy.read(chat, listOf(message("thinking", 0, "", "Thoughts").copy(isStreaming = true)), "owner")
        assertEquals(1, page.getValue("returned_messages").jsonPrimitive.int)
        val row = page.getValue("messages").jsonArray.single().jsonObject
        assertEquals(8, row.getValue("thinking_chars").jsonPrimitive.int)
        assertTrue(row.getValue("is_streaming").jsonPrimitive.boolean)
        assertFalse("empty_reason" in page)
    }

    @Test fun summaryPaginationKeepsFullTextAndOtherChatTarget() {
        val summary = "Summary 🧠\n".repeat(3000)
        val first = ChatHistoryReadPolicy.read(chat.copy(compactedSummary = summary), emptyList(), "caller", field = "summary", limitChars = 9000)
        val cursor = first.getValue("next_cursor").jsonObject
        assertEquals("owner", cursor.getValue("session_id").jsonPrimitive.content)
        val second = ChatHistoryReadPolicy.read(chat.copy(compactedSummary = summary), emptyList(), "caller",
            field = "summary", offsetChar = cursor.getValue("offset_char").jsonPrimitive.int)
        assertEquals(summary.take(9000) + summary.substring(9000, 21000),
            first.getValue("content").jsonPrimitive.content + second.getValue("content").jsonPrimitive.content)
        assertFalse(first.getValue("original_messages_deleted").jsonPrimitive.boolean)
    }

    @Test fun emptyAndInvalidCursorsAreExplicitAndDoNotChooseAnotherChat() {
        val empty = ChatHistoryReadPolicy.read(chat, emptyList(), "owner")
        assertEquals(0, empty.getValue("total_messages").jsonPrimitive.int)
        assertFalse(empty.getValue("has_more").jsonPrimitive.boolean)
        assertTrue("empty_reason" in empty)
        assertTrue(runCatching { ChatHistoryReadPolicy.read(chat, emptyList(), "owner", offsetMessages = 2) }.isFailure)
        assertTrue(runCatching { ChatHistoryReadPolicy.slice("abc", 4, 5) }.isFailure)
        assertTrue(runCatching { ChatHistoryReadPolicy.read(chat, emptyList(), "owner", field = "profile") }.isFailure)
    }
}
