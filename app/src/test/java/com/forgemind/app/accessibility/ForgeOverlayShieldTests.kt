package com.forgemind.app.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForgeOverlayShieldTests {

    private val overlays = listOf(
        ProtectedOverlayRect(kind = "windowed_panel", label = "chat", left = 40, top = 100, right = 1040, bottom = 920),
        ProtectedOverlayRect(kind = "edge_button", label = "Чат", left = 1016, top = 1100, right = 1080, bottom = 1280),
        ProtectedOverlayRect(kind = "ai_ticker", label = "ticker", left = 0, top = 40, right = 1080, bottom = 92)
    )

    @Test
    fun hitAtPoint_blocksTapsInsideWindowedPanelAndEdgeButtonWithPadding() {
        val insidePanel = ForgeOverlayShield.hitAtPoint(540f, 500f, overlays)
        assertNotNull(insidePanel)
        assertEquals("windowed_panel", insidePanel!!.kind)

        val insideEdgeBtn = ForgeOverlayShield.hitAtPoint(1050f, 1180f, overlays)
        assertNotNull(insideEdgeBtn)
        assertEquals("edge_button", insideEdgeBtn!!.kind)

        // Within 6px guard margin of the edge button left border (1016 - 5 = 1011)
        val nearEdgeBtn = ForgeOverlayShield.hitAtPoint(1011f, 1180f, overlays)
        assertNotNull(nearEdgeBtn)
        assertEquals("edge_button", nearEdgeBtn!!.kind)

        // External app region well outside all ForgeMind windows & buttons
        assertNull(ForgeOverlayShield.hitAtPoint(500f, 1500f, overlays))
    }

    @Test
    fun hitAlongSegment_blocksSwipePassingThroughProtectedButtonOrWindow() {
        // Starts and ends outside the edge button, but crosses through it horizontally
        val crossBtn = ForgeOverlayShield.hitAlongSegment(960f, 1190f, 1075f, 1190f, overlays)
        assertNotNull(crossBtn)
        assertEquals("edge_button", crossBtn!!.kind)

        // Starts outside below panel, drags upward into the windowed panel
        val intoPanel = ForgeOverlayShield.hitAlongSegment(540f, 1600f, 540f, 700f, overlays)
        assertNotNull(intoPanel)
        assertEquals("windowed_panel", intoPanel!!.kind)

        // Vertical scroll strictly in lower half external app area -> allowed
        assertNull(ForgeOverlayShield.hitAlongSegment(450f, 1800f, 450f, 1200f, overlays))
    }

    @Test
    fun blockedMessages_describeProtectedTargetClearly() {
        val msg = ForgeOverlayShield.formatBlockedTapMessage(overlays[1], 1050f, 1180f)
        assertTrue(msg.contains("edge_button"))
        assertTrue(msg.contains("Чат"))
        assertTrue(msg.contains("1050"))

        val swipeMsg = ForgeOverlayShield.formatBlockedSwipeMessage(overlays[0], 540f, 1500f, 540f, 500f)
        assertTrue(swipeMsg.contains("windowed_panel"))
        assertTrue(swipeMsg.contains("chat"))
    }
}
