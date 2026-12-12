package com.forgemind.app

import com.forgemind.app.data.model.EdgeAnchor
import com.forgemind.app.data.model.EdgeTriggerConfig
import com.forgemind.app.data.model.TriggerShape
import com.forgemind.app.edge.EdgeTriggerLayoutMath as Layout
import com.forgemind.app.edge.EdgeWorkspaceService
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class EdgeAnchorContractTest {
    private val insets = Layout.SafeInsets(left = 12, top = 30, right = 12, bottom = 20)
    private fun box(anchor: EdgeAnchor, shape: TriggerShape = TriggerShape.DOT): Layout.TriggerBox {
        val c = EdgeTriggerConfig(id = "$anchor-$shape", anchor = anchor, shape = shape,
            widthDp = 24, heightDp = 34)
        val v = Layout.visualSize(shape, 24, 34, cornerRadiusPx = 6f)
        return Layout.TriggerBox(c, maxOf(56, v.width), maxOf(56, v.height), v.width, v.height)
    }
    private fun drop(c: EdgeTriggerConfig, x: Int, y: Int, editing: Boolean = false) =
        EdgeWorkspaceService.computeDraggedTriggerUpdate(c, x, y, 56, 56, 480, 960,
            32, 20, safeTop = 30, safeBottom = 20, safeLeft = 12, safeRight = 12,
            nonFlushSidePadPx = 20, allowReanchor = editing)

    @Test fun `all shapes meet all four edges in portrait and landscape`() {
        for ((w, h) in listOf(480 to 960, 960 to 480)) for (shape in TriggerShape.entries) {
            for (anchor in EdgeAnchor.entries.filter { it != EdgeAnchor.FREE }) {
                val p = Layout.resolveSingle(box(anchor, shape), w, h, insets,
                    nonFlushSidePadPx = 20, nonFlushEdgeInsetPx = 9)
                val label = "$shape $anchor ${w}x$h"
                when (anchor) {
                    EdgeAnchor.LEFT -> assertEquals(label, 0, p.visualLeft)
                    EdgeAnchor.RIGHT -> assertEquals(label, w, p.visualRight)
                    EdgeAnchor.TOP -> assertEquals(label, insets.top, p.visualTop)
                    EdgeAnchor.BOTTOM -> assertEquals(label, h - insets.bottom, p.visualBottom)
                    else -> error("unreachable")
                }
                assertTrue(label, p.visualTop >= insets.top && p.visualBottom <= h - insets.bottom)
            }
        }
    }

    @Test fun `group spacing never detaches ordinary shapes from their edge`() {
        for (anchor in EdgeAnchor.entries.filter { it != EdgeAnchor.FREE }) {
            val boxes = TriggerShape.entries.take(5).mapIndexed { i, shape ->
                box(anchor, shape).let { it.copy(config = it.config.copy(edgeOffsetFraction = 0.2f + i * 0.1f)) }
            }
            val positions = Layout.resolvePlacements(boxes, 960, 480, insets, 20, 8)
            for (p in positions.values) when (anchor) {
                EdgeAnchor.LEFT -> assertEquals(0, p.visualLeft)
                EdgeAnchor.RIGHT -> assertEquals(960, p.visualRight)
                EdgeAnchor.TOP -> assertEquals(30, p.visualTop)
                EdgeAnchor.BOTTOM -> assertEquals(460, p.visualBottom)
                else -> error("unreachable")
            }
        }
    }

    @Test fun `normal dragging projects onto the original edge for every shape`() {
        for (shape in TriggerShape.entries) for (anchor in EdgeAnchor.entries.filter { it != EdgeAnchor.FREE }) {
            val b = box(anchor, shape)
            val start = Layout.resolveSingle(b, 480, 960, insets, 20)
            val p = Layout.constrainDrag(b, 200, 400, 480, 960, insets, 20)
            if (anchor == EdgeAnchor.LEFT || anchor == EdgeAnchor.RIGHT) {
                assertEquals(start.x, p.x)
                assertEquals(400, p.y)
            } else {
                assertEquals(200, p.x)
                assertEquals(start.y, p.y)
            }
        }
    }

    @Test fun `normal drops preserve explicit placement even with a stale snap flag`() {
        for (anchor in EdgeAnchor.entries) {
            val c = box(anchor).config.copy(snapToEdge = anchor == EdgeAnchor.FREE)
            val result = drop(c, 0, 30)
            assertEquals(anchor, result.anchor)
            assertEquals(anchor != EdgeAnchor.FREE, result.snapToEdge)
        }
    }

    @Test fun `full editor can detach and attach to every safe edge`() {
        val c = box(EdgeAnchor.RIGHT).config
        val expected = listOf(Triple(0, 400, EdgeAnchor.LEFT), Triple(424, 400, EdgeAnchor.RIGHT),
            Triple(200, 30, EdgeAnchor.TOP), Triple(200, 884, EdgeAnchor.BOTTOM),
            Triple(200, 400, EdgeAnchor.FREE))
        for ((x, y, anchor) in expected) {
            val p = Layout.constrainDrag(box(EdgeAnchor.RIGHT), x, y, 480, 960, insets, 20, true)
            assertEquals(x, p.x)
            assertEquals(y, p.y)
            val result = drop(c, p.x, p.y, true)
            assertEquals(anchor, result.anchor)
            assertEquals(anchor != EdgeAnchor.FREE, result.snapToEdge)
            val loaded = Json.decodeFromString<EdgeTriggerConfig>(Json.encodeToString(result)).normalized()
            assertEquals(result, loaded)
        }
        assertEquals(EdgeAnchor.LEFT, drop(c.copy(anchor = EdgeAnchor.FREE), 1, 400, true).anchor)
    }

    @Test fun `editor keeps the existing edge in a corner tie`() {
        assertEquals(EdgeAnchor.TOP, drop(box(EdgeAnchor.TOP).config, 0, 30, true).anchor)
        assertEquals(EdgeAnchor.LEFT, drop(box(EdgeAnchor.LEFT).config, 0, 30, true).anchor)
    }

    @Test fun `detaching preserves the visible centre when the hitbox changes`() {
        val old = Layout.TriggerBox(box(EdgeAnchor.RIGHT).config, 38, 56, 24, 34)
        val before = Layout.placementAt(old, 200, 400)
        val updated = Layout.rebaseDrop(old, old.config.copy(anchor = EdgeAnchor.FREE),
            200, 400, 44, 44, 480, 960, insets, 20)
        val after = Layout.resolveSingle(old.copy(config = updated, viewW = 44, viewH = 44),
            480, 960, insets, 20)
        assertEquals(before.visualLeft + before.visualRight, after.visualLeft + after.visualRight)
        assertEquals(before.visualTop + before.visualBottom, after.visualTop + after.visualBottom)
    }

    @Test fun `reanchoring preserves the dropped along-edge centre after orientation swap`() {
        val old = Layout.TriggerBox(box(EdgeAnchor.RIGHT).config.copy(shape = TriggerShape.EDGE_TAB),
            38, 68, 24, 68)
        val before = Layout.placementAt(old, 200, 30)
        val updated = Layout.rebaseDrop(old, old.config.copy(anchor = EdgeAnchor.TOP, widthDp = 68, heightDp = 24),
            200, 30, 68, 38, 480, 960, insets, 20)
        val after = Layout.resolveSingle(Layout.TriggerBox(updated, 68, 38, 68, 24), 480, 960, insets, 20)
        assertEquals(30, after.visualTop)
        assertEquals(before.visualLeft + before.visualRight, after.visualLeft + after.visualRight)
    }

    @Test fun `diamond envelope uses both sides of a rectangular rotated view`() {
        assertEquals(Layout.VisualSize(49, 49), Layout.visualSize(TriggerShape.DIAMOND, 34, 34))
        assertEquals(Layout.VisualSize(60, 60), Layout.visualSize(TriggerShape.DIAMOND, 24, 60))
        assertEquals(Layout.VisualSize(44, 44), Layout.visualSize(TriggerShape.DIAMOND, 34, 34, 6f))
        assertEquals(Layout.VisualSize(55, 55), Layout.visualSize(TriggerShape.DIAMOND, 24, 60, 6f))
    }
}
