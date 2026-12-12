package com.forgemind.app.ui.screens.chat

/** Shared by the classic and floating chat. Manual reading always wins over incoming rows. */
internal object ChatScrollPolicy {
    enum class Action { NONE, BOTTOM, ANSWER_START }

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
