package com.forgemind.app

import com.forgemind.app.ui.screens.chat.ChatScrollPolicy
import com.forgemind.app.ui.screens.chat.ChatScrollPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatScrollPolicyTest {
    @Test fun `pinned answer never leaves a viewport sized gap after completion or before another row`() {
        assertEquals(776,ChatScrollPolicy.pinnedMinimumHeight(true,true,true,true,900,800))
        assertEquals(0,ChatScrollPolicy.pinnedMinimumHeight(true,true,true,false,900,800))
        assertEquals(0,ChatScrollPolicy.pinnedMinimumHeight(true,true,false,true,900,800))
        assertEquals(0,ChatScrollPolicy.pinnedMinimumHeight(true,false,true,true,900,800))
    }
    @Test fun `resizing the floating viewport cannot keep an obsolete larger reserve`() {
        assertEquals(276,ChatScrollPolicy.pinnedMinimumHeight(true,true,true,true,900,300))
        assertEquals(0,ChatScrollPolicy.pinnedMinimumHeight(true,true,true,true,900,0))
        assertEquals(0,ChatScrollPolicy.pinnedMinimumHeight(false,true,true,true,900,800))
    }

    private fun arrival(role: String = "ASSISTANT", interacting: Boolean = false,
        follow: Boolean = true, pin: Boolean = true, initialized: Boolean = true,
        latest: Boolean = true, search: Boolean = false, running: Boolean = true,
        auto: Boolean = true) = ChatScrollPolicy.onNewTail(initialized, latest, search,
            role, running, pin, auto, follow, interacting)

    @Test fun `finger or fling prevents every automatic jump including answer start`() {
        for (role in listOf("USER", "ASSISTANT", "SYSTEM")) for (initialized in listOf(false, true))
            assertEquals(Action.NONE, arrival(role, interacting = true, initialized = initialized))
    }

    @Test fun `incoming assistant does not take over after the reader scrolled away`() {
        assertEquals(Action.NONE, arrival(follow = false))
        assertEquals(Action.NONE, arrival(follow = false, pin = false))
    }

    @Test fun `answer pins only once because pinning disengages following`() {
        assertEquals(Action.ANSWER_START, arrival())
        assertEquals(Action.NONE, arrival(follow = false))
    }

    @Test fun `reading a historical page is preserved even when the run adds new messages`() {
        for (role in listOf("USER", "ASSISTANT"))
            assertEquals(Action.NONE, arrival(role, latest = false))
    }

    @Test fun `opening a search result does not jump to the end`() {
        assertEquals(Action.NONE, arrival(initialized = false, search = true))
        assertEquals(Action.BOTTOM, arrival(initialized = false))
    }

    @Test fun `normal following and sending a message still reach the latest content`() {
        assertEquals(Action.BOTTOM, arrival(pin = false))
        assertEquals(Action.NONE, arrival(pin = false, auto = false))
        assertEquals(Action.BOTTOM, arrival(role = "USER", follow = false))
        assertEquals(Action.BOTTOM, arrival(running = false))
    }
}
