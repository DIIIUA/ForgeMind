package com.forgemind.app

import com.forgemind.app.ui.components.*
import org.junit.Assert.*
import org.junit.Test

class ComposerLayoutBehaviorTests {
    @Test fun `empty idle composer keeps a disabled send slot rather than removing it`() {
        val s = composerActions(false, false, false, false)
        assertEquals(ComposerPrimaryAction.SEND, s.primary); assertFalse(s.enabled)
        assertFalse(s.showAfter); assertFalse(s.showStop)
    }
    @Test fun `running with a draft preserves now after and stop as distinct actions`() {
        val s = composerActions(false, true, true, false)
        assertEquals(ComposerPrimaryAction.SEND_NOW, s.primary); assertTrue(s.enabled)
        assertTrue(s.showAfter); assertTrue(s.showStop)
    }
    @Test fun `running without a draft has one visible primary stop`() {
        val s = composerActions(false, true, false, false)
        assertEquals(ComposerPrimaryAction.STOP, s.primary); assertTrue(s.enabled)
        assertFalse(s.showAfter); assertFalse(s.showStop)
    }
    @Test fun `dictation always has explicit send before text arrives and preserves agent stop`() {
        for (draft in listOf(false, true)) {
            val s = composerActions(false, true, draft, true)
            assertEquals(ComposerPrimaryAction.SEND_DICTATION, s.primary); assertTrue(s.enabled)
            assertFalse(s.showAfter); assertTrue(s.showStop)
        }
    }
    @Test fun `terminal command keeps review semantics while a running agent can still be stopped`() {
        val s = composerActions(true, true, true, false)
        assertEquals(ComposerPrimaryAction.REVIEW_COMMAND, s.primary)
        assertTrue(s.enabled); assertFalse(s.showAfter); assertTrue(s.showStop)
    }
    @Test fun `short status never starts scrolling or duplicates the row`() {
        assertFalse(ConnectionMarqueePolicy.overflows(100, 100)); assertFalse(ConnectionMarqueePolicy.overflows(90, 100))
        assertFalse(ConnectionMarqueePolicy.overflows(120, 0)); assertTrue(ConnectionMarqueePolicy.overflows(101, 100))
    }
    @Test fun `loop reset preserves phase after a manual swipe into the second copy`() {
        val period = ConnectionMarqueePolicy.period(240, 28)
        assertEquals(268, period); assertEquals(0, ConnectionMarqueePolicy.normalize(period, period))
        assertEquals(53, ConnectionMarqueePolicy.normalize(period + 53, period))
        assertEquals(0, ConnectionMarqueePolicy.normalize(-5, period))
    }
    @Test fun `marquee has the same readable dp speed at different display densities`() {
        assertEquals(10000, ConnectionMarqueePolicy.duration(200, 1f))
        assertEquals(10000, ConnectionMarqueePolicy.duration(600, 3f))
        assertTrue(ConnectionMarqueePolicy.duration(0, 1f) > 0)
        assertTrue(ConnectionMarqueePolicy.duration(200, Float.NaN) > 0)
    }
    @Test fun `unusual sizes cannot create a zero period or overflow a duration`() {
        assertTrue(ConnectionMarqueePolicy.period(Int.MAX_VALUE, 28) > 0)
        assertTrue(ConnectionMarqueePolicy.duration(Int.MAX_VALUE, 0f) > 0)
        assertEquals(0, ConnectionMarqueePolicy.normalize(100, 0))
    }
}
