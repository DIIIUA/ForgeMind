package com.forgemind.app

import com.forgemind.app.data.db.*
import com.forgemind.app.data.history.*
import com.forgemind.app.data.model.ConversationBranching
import org.junit.Assert.*
import org.junit.Test

class ChatHistoryPresentationTests {
    private val session = ChatSessionEntity("chat", "Title")
    private val question = ChatMessageEntity("u", "chat", 0, "USER", content = "Question")
    private val first = ChatMessageEntity("a", "chat", 1, "ASSISTANT", content = "First answer", parentMessageId = "u")
    private val second = first.copy(id = "b", orderIndex = 2, content = "Second answer")
    private val branchA = ConversationBranching.withSelection("{}", "u", "a")
    private val branchB = ConversationBranching.withSelection("{}", "u", "b")
    private fun page(selection: String = branchA, rows: List<ChatMessageEntity> = listOf(question, first, second)): HistoryPage {
        val snapshot = ChatHistorySnapshot(session.copy(branchSelectionsJson = selection), rows.map { HistoryMessageHeader(it, "synthetic") })
        val page = ChatHistoryPaging.select(snapshot, HistoryWindow("chat"))
        val ids = page.headers.map { it.graph.id }.toSet()
        return page.copy(messages = rows.filter { it.id in ids })
    }
    private fun present(page: HistoryPage, selection: String = branchA, live: ChatMessageEntity? = null) =
        ChatHistoryPresentation.resolve(page, "chat", session.copy(branchSelectionsJson = selection), live)

    @Test fun metadataAheadOfBodiesNeverEmitsAnEmptyChatOrChangesTheExistingMessageKeys() {
        val old = page()
        val before = present(old)
        repeat(100) {
            val waiting = present(old.copy(loading = true), branchB)
            assertEquals(before.branch.activeMessages, waiting.branch.activeMessages)
            assertEquals(before.branch.switchInfoByMessageId, waiting.branch.switchInfoByMessageId)
        }
        assertEquals(listOf("u", "b"), present(page(branchB), branchB).branch.activeMessages.map { it.id })
    }
    @Test fun bodiesAheadOfMetadataAreStillOneCoherentSnapshot() {
        val result = present(page(branchB), branchA)
        assertEquals(branchB, result.page.branchSelections)
        assertEquals(listOf("u", "b"), result.branch.activeMessages.map { it.id })
        assertEquals(2, result.branch.switchInfoByMessageId.getValue("b").totalCount)
    }
    @Test fun loadingAndFailureKeepTheCoherentPageButRealEmptyHistoryDoesNot() {
        assertEquals(2, present(page().copy(error = true)).branch.activeMessages.size)
        assertTrue(present(page(rows = emptyList())).branch.activeMessages.isEmpty())
    }
    @Test fun aSwitchOrDeletionNeverReusesAnotherOwnersPage() {
        assertTrue(ChatHistoryPresentation.resolve(page(), "other", session.copy(id = "other"), null).branch.activeMessages.isEmpty())
        assertTrue(ChatHistoryPresentation.resolve(page(), "chat", null, first).branch.activeMessages.isEmpty())
        assertTrue(ChatHistoryPresentation.resolve(page(), null, session, null).branch.activeMessages.isEmpty())
    }
    @Test fun aLiveUpdateCannotContaminateAPendingBranchSwitch() {
        val live = first.copy(content = "New live text", isStreaming = true)
        val oldPage = page(rows = listOf(question, first.copy(isStreaming = true), second))
        assertEquals("First answer", present(oldPage, branchB, live).branch.activeMessages.last().content)
        assertEquals("New live text", present(oldPage, branchA, live).branch.activeMessages.last().content)
    }
    @Test fun foreignOrInactiveLiveRowsAreNotShown() {
        assertEquals(listOf("u", "a"), present(page(), live = second.copy(isStreaming = true)).branch.activeMessages.map { it.id })
        assertEquals(listOf("u", "a"), present(page(), live = first.copy(sessionId = "other")).branch.activeMessages.map { it.id })
    }
    @Test fun aFinalDatabaseAnswerIsNotReplacedWithAnOlderStreamingFrame() {
        assertEquals("First answer", present(page(), live = first.copy(content = "First", isStreaming = true)).branch.activeMessages.last().content)
    }
    @Test fun anOlderPageDoesNotGetAnUnrelatedNewTailAppended() {
        val tail = ChatMessageEntity("tail", "chat", 3, "ASSISTANT", content = "Live", parentMessageId = "a", isStreaming = true)
        val full = page(rows = listOf(question, first, second, tail))
        val old = full.copy(messages = listOf(question), start = 0, end = 1)
        assertTrue(old.hasNewer)
        assertEquals(listOf("u"), present(old, live = tail).branch.activeMessages.map { it.id })
    }
}
