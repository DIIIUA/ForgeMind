package com.forgemind.app.accessibility

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OverlayCaptureRestorationTests {
    @Test fun `capture resets hidden state even when no overlay was visible during hide`() = runBlocking {
        var hidden = false
        var restored = 0
        val result = ForgeOverlayShield.withOverlaysHiddenForCapture(
            hide = { hidden = true; false },
            restore = { hidden = false; restored++ },
            dispatcher = Dispatchers.Default, settleDelayMs = 0L
        ) { "frame" }
        assertEquals("frame", result)
        assertFalse("An invisible stage must not stay hidden when the owner opens it later", hidden)
        assertEquals(1, restored)
    }

    @Test fun `partial hide failure restores overlays before propagating failure`() = runBlocking {
        var hidden = false
        var restored = 0
        val result = runCatching {
            ForgeOverlayShield.withOverlaysHiddenForCapture(
                hide = { hidden = true; error("synthetic partial hide failure") },
                restore = { hidden = false; restored++ },
                dispatcher = Dispatchers.Default, settleDelayMs = 0L
            ) { fail("capture must not execute after hide failure") }
        }
        assertTrue(result.isFailure)
        assertFalse("Earlier overlays must be restored if hiding a later one fails", hidden)
        assertEquals(1, restored)
    }

    @Test fun `cancellation while returning from hide dispatcher still restores visibility`() = runBlocking {
        var hidden = false
        var restored = 0
        var captured = false
        val task = launch {
            val owner = coroutineContext[Job]!!
            ForgeOverlayShield.withOverlaysHiddenForCapture(
                hide = { hidden = true; owner.cancel(); true },
                restore = { hidden = false; restored++ },
                dispatcher = Dispatchers.Default, settleDelayMs = 0L
            ) { captured = true }
        }
        task.join()
        assertTrue(task.isCancelled)
        assertFalse(captured)
        assertFalse("Dispatcher cancellation must not bypass the cleanup", hidden)
        assertEquals(1, restored)
    }
}
