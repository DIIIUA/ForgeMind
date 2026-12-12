package com.forgemind.app

import com.forgemind.app.data.model.EdgeAnchor
import com.forgemind.app.data.model.EdgeTriggerConfig
import com.forgemind.app.data.model.EdgeWorkspaceConfig
import com.forgemind.app.data.model.TriggerShape
import com.forgemind.app.edge.AiMarqueeTickerView
import com.forgemind.app.edge.EdgeIconCatalog
import com.forgemind.app.edge.EdgeTriggerLayoutMath
import com.forgemind.app.edge.EdgeWorkspaceService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Feature11EdgeAndFloatingTests {

    @Test
    fun `layout editor FREE trigger dragged near an edge re-snaps to that edge cleanly`() {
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
            freeResnapBandPx = 72,
            allowReanchor = true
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
            freeResnapBandPx = 72,
            allowReanchor = true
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
            freeResnapBandPx = 72,
            allowReanchor = true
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
            freeResnapBandPx = 72,
            allowReanchor = true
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

    @Test
    fun `EdgeTriggerLayoutMath keeps landscape right-edge triggers evenly spaced with zero visual overlap`() {
        // Phone 384dp x 850dp @ 2.8125 density -> landscape 2392 x 1080 px
        val density = 2.8125f
        fun dp(v: Int) = (v * density).toInt()
        val rightDefaults = EdgeWorkspaceConfig.defaultTriggers()
            .filter { it.anchor == EdgeAnchor.RIGHT }
        assertEquals(4, rightDefaults.size)

        val boxes = rightDefaults.map { t ->
            val visW = dp(t.widthDp)
            val visH = dp(t.heightDp)
            EdgeTriggerLayoutMath.TriggerBox(
                config = t,
                viewW = maxOf(visW, dp(38)),
                viewH = maxOf(visH, dp(56)),
                visualW = visW,
                visualH = visH
            )
        }
        val placements = EdgeTriggerLayoutMath.resolvePlacements(
            boxes = boxes,
            screenW = 2392,
            screenH = 1080,
            insets = EdgeTriggerLayoutMath.SafeInsets(left = 96, top = 72, right = 0, bottom = 72),
            nonFlushSidePadPx = dp(20),
            nonFlushEdgeInsetPx = dp(2),
            minCompactGapPx = dp(8),
            preferredCompactGapPx = dp(14),
            minNormalGapPx = dp(4)
        )
        val sortedByFraction = rightDefaults.sortedBy { it.edgeOffsetFraction }
            .map { placements.getValue(it.id) }
        for (i in 0 until sortedByFraction.lastIndex) {
            val a = sortedByFraction[i]
            val b = sortedByFraction[i + 1]
            val gap = b.visualTop - a.visualBottom
            assertTrue("Expected positive non-overlapping gap in landscape between ${a.id} and ${b.id}, got ${gap}px", gap >= dp(7))
        }
        sortedByFraction.forEach { p ->
            assertTrue("Top ${p.visualTop} must respect safe inset", p.visualTop >= 70)
            assertTrue("Bottom ${p.visualBottom} must respect safe inset", p.visualBottom <= 1080 - 70)
        }
    }

    @Test
    fun `EdgeTriggerLayoutMath separates densely packed portrait cluster cleanly in landscape without altering portrait positions`() {
        val density = 2.8125f
        fun dp(v: Int) = (v * density).toInt()
        val denseLeft = listOf(0.30f, 0.345f, 0.39f, 0.435f).mapIndexed { idx, frac ->
            EdgeTriggerConfig(
                id = "left_$idx",
                title = "L$idx",
                anchor = EdgeAnchor.LEFT,
                edgeOffsetFraction = frac,
                shape = TriggerShape.ROUNDED_SQUARE,
                widthDp = 28,
                heightDp = 28
            )
        }
        val boxes = denseLeft.map { t ->
            EdgeTriggerLayoutMath.TriggerBox(t, viewW = dp(38), viewH = dp(56), visualW = dp(28), visualH = dp(28))
        }

        // Portrait: 1080 x 2392 — plenty of space, no overlap
        val portrait = EdgeTriggerLayoutMath.resolvePlacements(
            boxes = boxes,
            screenW = 1080,
            screenH = 2392,
            insets = EdgeTriggerLayoutMath.SafeInsets(top = 96, bottom = 72),
            nonFlushSidePadPx = dp(20),
            nonFlushEdgeInsetPx = dp(2),
            minCompactGapPx = dp(8),
            preferredCompactGapPx = dp(14),
            minNormalGapPx = dp(4)
        )
        for (i in 0 until denseLeft.lastIndex) {
            val a = portrait.getValue(denseLeft[i].id)
            val b = portrait.getValue(denseLeft[i + 1].id)
            assertTrue("Portrait buttons must not overlap", b.visualTop - a.visualBottom >= dp(4))
        }

        // Landscape: 2392 x 1080 — fractions alone would collapse gaps below button size; PAVA keeps clean spacing
        val landscape = EdgeTriggerLayoutMath.resolvePlacements(
            boxes = boxes,
            screenW = 2392,
            screenH = 1080,
            insets = EdgeTriggerLayoutMath.SafeInsets(left = 96, top = 72, bottom = 72),
            nonFlushSidePadPx = dp(20),
            nonFlushEdgeInsetPx = dp(2),
            minCompactGapPx = dp(8),
            preferredCompactGapPx = dp(14),
            minNormalGapPx = dp(4)
        )
        for (i in 0 until denseLeft.lastIndex) {
            val a = landscape.getValue(denseLeft[i].id)
            val b = landscape.getValue(denseLeft[i + 1].id)
            assertTrue("Landscape dense cluster must keep at least 7dp visual gap, got ${b.visualTop - a.visualBottom}px", b.visualTop - a.visualBottom >= dp(7))
        }
    }

    @Test
    fun `computeDraggedTriggerUpdate is exact inverse of single placement with safe insets`() {
        val trig = EdgeTriggerConfig(
            id = "right_tab",
            title = "Chat",
            anchor = EdgeAnchor.RIGHT,
            edgeOffsetFraction = 0.40f,
            shape = TriggerShape.EDGE_TAB,
            widthDp = 24,
            heightDp = 64
        )
        val insets = EdgeTriggerLayoutMath.SafeInsets(left = 0, top = 110, right = 0, bottom = 84)
        val dropY = 740
        val updated = EdgeWorkspaceService.computeDraggedTriggerUpdate(
            trig = trig,
            posX = 960,
            posY = dropY,
            viewW = 107,
            viewH = 180,
            screenW = 1080,
            screenH = 2392,
            edgeSnapBandPx = 90,
            freeResnapBandPx = 56,
            safeTop = insets.top,
            safeBottom = insets.bottom,
            safeLeft = insets.left,
            safeRight = insets.right,
            nonFlushSidePadPx = 56
        )
        val resolved = EdgeTriggerLayoutMath.resolveSingle(
            box = EdgeTriggerLayoutMath.TriggerBox(updated, viewW = 107, viewH = 180, visualW = 68, visualH = 180),
            screenW = 1080,
            screenH = 2392,
            insets = insets,
            nonFlushSidePadPx = 56,
            nonFlushEdgeInsetPx = 6
        )
        assertTrue("Dropped button should stay within 1px of dropY=$dropY, was ${resolved.y}", abs(resolved.y - dropY) <= 1)
    }

    @Test
    fun `EdgeTriggerLayoutMath separates overlapping FREE triggers on compact landscape screen`() {
        val freeA = EdgeTriggerConfig(id = "f1", anchor = EdgeAnchor.FREE, freeXFraction = 0.50f, freeYFraction = 0.45f, shape = TriggerShape.ROUNDED_SQUARE, widthDp = 36, heightDp = 36)
        val freeB = EdgeTriggerConfig(id = "f2", anchor = EdgeAnchor.FREE, freeXFraction = 0.51f, freeYFraction = 0.47f, shape = TriggerShape.ROUNDED_SQUARE, widthDp = 36, heightDp = 36)
        val boxes = listOf(freeA, freeB).map { EdgeTriggerLayoutMath.TriggerBox(it, 120, 120, 100, 100) }
        val res = EdgeTriggerLayoutMath.resolvePlacements(boxes, screenW = 2000, screenH = 900, minCompactGapPx = 20)
        val a = res.getValue("f1")
        val b = res.getValue("f2")
        val separatedX = a.visualRight <= b.visualLeft || b.visualRight <= a.visualLeft
        val separatedY = a.visualBottom <= b.visualTop || b.visualBottom <= a.visualTop
        assertTrue("FREE triggers should not visually overlap after separation", separatedX || separatedY)
    }
}
