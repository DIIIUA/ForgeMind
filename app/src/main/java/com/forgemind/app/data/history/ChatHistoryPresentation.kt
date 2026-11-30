package com.forgemind.app.data.history

import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.model.ConversationBranching
import com.forgemind.app.data.model.ResolvedBranchView

/** A single coherent UI snapshot. It must never be used as the outgoing model context. */
data class ChatHistoryPresentation(
    val page: HistoryPage = HistoryPage(),
    val branch: ResolvedBranchView = ResolvedBranchView(emptyList(), emptyMap(), emptyMap())
) {
    companion object {
        fun resolve(page: HistoryPage, selectedId: String?, session: ChatSessionEntity?,
                    live: ChatMessageEntity?): ChatHistoryPresentation {
            if (selectedId == null || page.sessionId != selectedId || session?.id != selectedId)
                return ChatHistoryPresentation()

            // Room emits session metadata and hydrated bodies independently. A changed selection
            // must not turn a valid same-chat page into an empty list while its replacement loads.
            var rows = page.messages.filter { it.sessionId == selectedId }
            if (live?.sessionId == selectedId && session.branchSelectionsJson == page.branchSelections &&
                ChatHistoryPaging.displayable(live)) {
                val index = rows.indexOfFirst { it.id == live.id }
                if (index >= 0) {
                    // The visible row already proves membership; avoid scanning the entire graph
                    // on every streaming fragment of a long chat.
                    if (rows[index].isStreaming) rows = rows.toMutableList().apply { set(index, live) }
                } else if (!page.hasNewer) {
                    val known = page.fullHeaders.map { it.graph }
                    val graph = if (known.any { it.id == live.id }) page.branch else
                        ConversationBranching.resolve(known + live, page.branchSelections)
                    if (graph.activeMessages.any { it.id == live.id }) rows = rows + live
                }
            }
            return ChatHistoryPresentation(page, page.branch.copy(activeMessages = rows))
        }
    }
}
