package com.forgemind.app.ui.screens.chat

/** Shared by the classic and floating chat. Manual reading always wins over incoming rows. */
internal object ChatScrollPolicy {
    enum class Action { NONE, BOTTOM, ANSWER_START }

    /** Reserve only the unfinished tail used to pin its beginning. Never leave a viewport-sized
     * hole in a completed row or between messages, including after a floating window shrinks. */
    fun pinnedMinimumHeight(enabled: Boolean, sameMessage: Boolean, lastRow: Boolean,
        streaming: Boolean, reservedPx: Int, viewportPx: Int): Int =
        if(enabled && sameMessage && lastRow && streaming)
            minOf(reservedPx.coerceAtLeast(0),(viewportPx-24).coerceAtLeast(0)) else 0

    fun onNewTail(
        initialized: Boolean, latestWindow: Boolean, suppressInitialBottom: Boolean,
        role: String, running: Boolean, pinStart: Boolean, autoFollow: Boolean,
        follow: Boolean, interacting: Boolean
    ): Action = when {
        !latestWindow || interacting -> Action.NONE
        !initialized -> if (suppressInitialBottom) Action.NONE else Action.BOTTOM
        role == "USER" -> Action.BOTTOM
        !follow -> Action.NONE
        running && pinStart && role == "ASSISTANT" -> Action.ANSWER_START
        autoFollow -> Action.BOTTOM
        else -> Action.NONE
    }
}
