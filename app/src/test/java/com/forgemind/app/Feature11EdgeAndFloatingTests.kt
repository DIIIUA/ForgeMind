package com.forgemind.app

import com.forgemind.app.data.model.EdgeAnchor
import com.forgemind.app.data.model.EdgeTriggerConfig
import com.forgemind.app.data.model.TriggerShape
import com.forgemind.app.edge.AiMarqueeTickerView
import com.forgemind.app.edge.EdgeIconCatalog
import com.forgemind.app.edge.EdgeWorkspaceService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Feature11EdgeAndFloatingTests {

    @Test
    fun `FREE trigger dragged near an edge re-snaps to that edge cleanly`() {
        val freeTrigger = EdgeTriggerConfig(
            id = "t1",
            title = "Free",
            anchor = EdgeAnchor.FREE,
            snapToEdge = false,
            shape = TriggerShape.ROUNDED_SQUARE,
            widthDp = 36,
            heightDp = 36
        )
        // Dragged very close to left edge (posX = 4px < freeResnapBandPx = 24px)
        val snappedLeft = EdgeWorkspaceService.computeDraggedTriggerUpdate(
            trig = freeTrigger,
            posX = 4,
            posY = 500,
            viewW = 108,
            viewH = 108,
            screenW = 1080,
            screenH = 2400,
            edgeSnapBandPx = 156,
            freeResnapBandPx = 72
        )
        assertEquals(EdgeAnchor.LEFT, snappedLeft.anchor)
        assertTrue(snappedLeft.snapToEdge)

        // Dragged into center stays FREE
        val staysFree = EdgeWorkspaceService.computeDraggedTriggerUpdate(
            trig = freeTrigger,
            posX = 450,
            posY = 900,
            viewW = 108,
            viewH = 108,
            screenW = 1080,
            screenH = 2400,
            edgeSnapBandPx = 156,
            freeResnapBandPx = 72
        )
        assertEquals(EdgeAnchor.FREE, staysFree.anchor)
        assertFalse(staysFree.snapToEdge)
    }

    @Test
    fun `elongated vertical edge trigger swaps width and height when dragged to top or bottom edge`() {
        val rightTab = EdgeTriggerConfig(
            id = "t_tab",
            title = "Chat",
            anchor = EdgeAnchor.RIGHT,
            snapToEdge = true,
            shape = TriggerShape.EDGE_TAB,
            widthDp = 24,
            heightDp = 68
        )
        val movedToTop = EdgeWorkspaceService.computeDraggedTriggerUpdate(
            trig = rightTab,
            posX = 460,
            posY = 12,
            viewW = 72,
            viewH = 204,
            screenW = 1080,
            screenH = 2400,
            edgeSnapBandPx = 156,
            freeResnapBandPx = 72
        )
        assertEquals(EdgeAnchor.TOP, movedToTop.anchor)
        assertEquals(68, movedToTop.widthDp)
        assertEquals(24, movedToTop.heightDp)

        val movedBackToLeft = EdgeWorkspaceService.computeDraggedTriggerUpdate(
            trig = movedToTop,
            posX = 8,
            posY = 900,
            viewW = 204,
            viewH = 72,
            screenW = 1080,
            screenH = 2400,
            edgeSnapBandPx = 156,
            freeResnapBandPx = 72
        )
        assertEquals(EdgeAnchor.LEFT, movedBackToLeft.anchor)
        assertEquals(24, movedBackToLeft.widthDp)
        assertEquals(68, movedBackToLeft.heightDp)
    }

    @Test
    fun `AiMarqueeTickerView preserves all 7 private fields required by HistoryUsageTickerScenario reflection`() {
        val requiredFields = listOf(
            "scrollOffsetPx",
            "verticalScrollPx",
            "textWidthPx",
            "cachedMultiLayout",
            "isRunningFrames",
            "lastFrameNanos",
            "frameCallback"
        )
        for (name in requiredFields) {
            assertNotNull("Missing reflected field $name in AiMarqueeTickerView", AiMarqueeTickerView::class.java.getDeclaredField(name))
        }
    }

    @Test
    fun `EdgeIconCatalog provides localized labelRes for every minimal and semantic icon entry`() {
        val all = EdgeIconCatalog.minimalEntries + EdgeIconCatalog.semanticEntries
        assertEquals(34, all.size)
        all.forEach { entry ->
            assertTrue("Icon ${entry.id} is missing labelRes", entry.labelRes != 0)
        }
    }
}
