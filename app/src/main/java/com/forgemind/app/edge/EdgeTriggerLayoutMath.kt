package com.forgemind.app.edge

import com.forgemind.app.data.model.EdgeAnchor
import com.forgemind.app.data.model.EdgeTriggerConfig
import com.forgemind.app.data.model.TriggerShape
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure, deterministic layout math for floating Edge triggers across portrait, landscape,
 * and split-screen viewports.
 *
 * Guarantees that triggers anchored to the same screen edge:
 * 1. Keep their relative order and proportional spacing where space permits;
 * 2. Never overlap visually when rotating into a shorter landscape edge (solved via
 *    bounded 1D Pool Adjacent Violators / isotonic projection that minimizes total shift
 *    from the user's preferred fractions);
 * 3. Stay strictly inside the safe display bounds without mutating persisted user fractions.
 */
object EdgeTriggerLayoutMath {

    data class SafeInsets(
        val left: Int = 0,
        val top: Int = 0,
        val right: Int = 0,
        val bottom: Int = 0
    )

    /**
     * Resolves display safe insets for draggable overlays (ticker & Edge buttons).
     *
     * In landscape mode the camera cutout sits on the left/right edge (cutout.top == 0) and the
     * system status bar is frequently hidden (games/video/fullscreen) or thin, so ignoring-visibility
     * status-bar insets must NOT block users from dragging the ticker or Edge buttons all the way
     * to the top of the screen. In portrait, only the visible status bar or physical top cutout is
     * reserved; in fullscreen portrait (visible bars == 0) only the physical cutout remains.
     */
    fun resolveOverlaySafeInsets(
        isLandscape: Boolean,
        cutout: SafeInsets,
        visibleSystemBars: SafeInsets
    ): SafeInsets = if (isLandscape) {
        SafeInsets(
            left = maxOf(cutout.left, visibleSystemBars.left),
            top = cutout.top.coerceAtLeast(0),
            right = maxOf(cutout.right, visibleSystemBars.right),
            bottom = maxOf(cutout.bottom, visibleSystemBars.bottom)
        )
    } else {
        SafeInsets(
            left = maxOf(cutout.left, visibleSystemBars.left),
            top = maxOf(cutout.top, visibleSystemBars.top),
            right = maxOf(cutout.right, visibleSystemBars.right),
            bottom = maxOf(cutout.bottom, visibleSystemBars.bottom)
        )
    }

    data class TriggerBox(
        val config: EdgeTriggerConfig,
        val viewW: Int,
        val viewH: Int,
        val visualW: Int,
        val visualH: Int
    )

    data class Placement(
        val id: String,
        val x: Int,
        val y: Int,
        val visualLeft: Int,
        val visualTop: Int,
        val visualRight: Int,
        val visualBottom: Int
    )

    data class VisualSize(val width: Int, val height: Int)

    /** The full envelope of the rotated view, also used by its native alignment container. */
    fun visualSize(shape: TriggerShape, width: Int, height: Int, cornerRadiusPx: Float = 0f): VisualSize =
        if (shape == TriggerShape.DIAMOND) {
            val w = width.coerceAtLeast(1)
            val h = height.coerceAtLeast(1)
            val radius = cornerRadiusPx.coerceIn(0f, minOf(w, h) / 2f)
            // Rounded tips stop short of the unrounded rotated rectangle's envelope.
            val extent = ceil((w + h) / kotlin.math.sqrt(2.0) -
                2 * radius * (kotlin.math.sqrt(2.0) - 1)).toInt()
            VisualSize(extent, extent)
        } else VisualSize(width.coerceAtLeast(1), height.coerceAtLeast(1))

    fun placementAt(box: TriggerBox, x: Int, y: Int): Placement = buildPlacement(box, x, y)

    /** Normal dragging stays on one edge. Only the layout editor may re-anchor a button. */
    fun constrainDrag(
        box: TriggerBox, requestedX: Int, requestedY: Int, screenW: Int, screenH: Int,
        insets: SafeInsets = SafeInsets(), nonFlushSidePadPx: Int = 0,
        editingLayout: Boolean = false
    ): Placement {
        val maxX = (screenW - box.viewW).coerceAtLeast(0)
        val maxY = (screenH - box.viewH).coerceAtLeast(0)
        val sidePad = if (box.config.isFlushEdgeShape() || editingLayout) 0 else nonFlushSidePadPx
        val minY = maxOf(insets.top, sidePad).coerceIn(0, maxY)
        val upperY = (screenH - maxOf(insets.bottom, sidePad) - box.viewH).coerceIn(minY, maxY)
        val minX = insets.left.coerceIn(0, maxX)
        val upperX = (screenW - insets.right - box.viewW).coerceIn(minX, maxX)
        val y = requestedY.coerceIn(minY, upperY)
        val x = requestedX.coerceIn(if (editingLayout) 0 else minX, if (editingLayout) maxX else upperX)
        if (editingLayout || box.config.anchor == EdgeAnchor.FREE) return buildPlacement(box, x, y)
        val (px, py) = when (box.config.anchor) {
            EdgeAnchor.LEFT -> 0 to y
            EdgeAnchor.RIGHT -> maxX to y
            EdgeAnchor.TOP -> x to insets.top.coerceIn(0, maxY)
            EdgeAnchor.BOTTOM -> x to (screenH - insets.bottom - box.viewH).coerceIn(0, maxY)
            EdgeAnchor.FREE -> x to y
        }
        return buildPlacement(box, px, py)
    }

    /** Preserve the dropped visual centre when a new edge changes hitbox size or alignment. */
    fun rebaseDrop(
        original: TriggerBox, updated: EdgeTriggerConfig, dropX: Int, dropY: Int,
        newViewW: Int, newViewH: Int, screenW: Int, screenH: Int,
        insets: SafeInsets = SafeInsets(), nonFlushSidePadPx: Int = 0
    ): EdgeTriggerConfig {
        val visible = buildPlacement(original, dropX, dropY)
        val x = ((visible.visualLeft + visible.visualRight - newViewW) / 2f).roundToInt()
        val y = ((visible.visualTop + visible.visualBottom - newViewH) / 2f).roundToInt()
        if (updated.anchor != EdgeAnchor.FREE) return updated.copy(
            edgeOffsetFraction = computeFractionForDrop(updated.anchor, updated.isFlushEdgeShape(),
                x, y, newViewW, newViewH, screenW, screenH, insets, nonFlushSidePadPx),
            snapToEdge = true
        ).normalized()
        val top = maxOf(insets.top, if (updated.isFlushEdgeShape()) 0 else nonFlushSidePadPx)
        val bottom = maxOf(insets.bottom, if (updated.isFlushEdgeShape()) 0 else nonFlushSidePadPx)
        val usableW = (screenW - insets.left - insets.right - newViewW).coerceAtLeast(1)
        val usableH = (screenH - top - bottom - newViewH).coerceAtLeast(1)
        return updated.copy(freeXFraction = ((x - insets.left).toFloat() / usableW).coerceIn(0f, 1f),
            freeYFraction = ((y - top).toFloat() / usableH).coerceIn(0f, 1f), snapToEdge = false).normalized()
    }

    fun resolvePlacements(
        boxes: List<TriggerBox>,
        screenW: Int,
        screenH: Int,
        insets: SafeInsets = SafeInsets(),
        nonFlushSidePadPx: Int = 0,
        nonFlushEdgeInsetPx: Int = 0,
        minCompactGapPx: Int = 0,
        preferredCompactGapPx: Int = minCompactGapPx,
        minNormalGapPx: Int = 0
    ): Map<String, Placement> {
        if (boxes.isEmpty() || screenW <= 0 || screenH <= 0) return emptyMap()
        val out = LinkedHashMap<String, Placement>(boxes.size)

        val byAnchor = boxes.withIndex().groupBy { it.value.config.anchor }
        for ((anchor, indexedGroup) in byAnchor) {
            when (anchor) {
                EdgeAnchor.LEFT, EdgeAnchor.RIGHT -> layoutEdgeAxis(
                    anchor = anchor,
                    indexedGroup = indexedGroup,
                    screenW = screenW,
                    screenH = screenH,
                    insets = insets,
                    nonFlushSidePadPx = nonFlushSidePadPx,
                    nonFlushEdgeInsetPx = nonFlushEdgeInsetPx,
                    minCompactGapPx = minCompactGapPx,
                    preferredCompactGapPx = preferredCompactGapPx,
                    minNormalGapPx = minNormalGapPx,
                    out = out
                )
                EdgeAnchor.TOP, EdgeAnchor.BOTTOM -> layoutEdgeAxis(
                    anchor = anchor,
                    indexedGroup = indexedGroup,
                    screenW = screenW,
                    screenH = screenH,
                    insets = insets,
                    nonFlushSidePadPx = nonFlushSidePadPx,
                    nonFlushEdgeInsetPx = nonFlushEdgeInsetPx,
                    minCompactGapPx = minCompactGapPx,
                    preferredCompactGapPx = preferredCompactGapPx,
                    minNormalGapPx = minNormalGapPx,
                    out = out
                )
                EdgeAnchor.FREE -> layoutFreeTriggers(
                    indexedGroup = indexedGroup,
                    screenW = screenW,
                    screenH = screenH,
                    insets = insets,
                    nonFlushSidePadPx = nonFlushSidePadPx,
                    minGapPx = minCompactGapPx,
                    out = out
                )
            }
        }
        return out
    }

    /**
     * Exact single-trigger position fallback (used when no sibling context exists).
     */
    fun resolveSingle(
        box: TriggerBox,
        screenW: Int,
        screenH: Int,
        insets: SafeInsets = SafeInsets(),
        nonFlushSidePadPx: Int = 0,
        nonFlushEdgeInsetPx: Int = 0
    ): Placement = resolvePlacements(
        boxes = listOf(box),
        screenW = screenW,
        screenH = screenH,
        insets = insets,
        nonFlushSidePadPx = nonFlushSidePadPx,
        nonFlushEdgeInsetPx = nonFlushEdgeInsetPx
    ).getValue(box.config.id)

    /**
     * Exact inverse of single-trigger positioning so dropping a dragged button on an edge
     * stores the exact fraction for its drop pixel without jumping after release.
     */
    fun computeFractionForDrop(
        anchor: EdgeAnchor,
        isFlushEdgeShape: Boolean,
        posX: Int,
        posY: Int,
        viewW: Int,
        viewH: Int,
        screenW: Int,
        screenH: Int,
        insets: SafeInsets = SafeInsets(),
        nonFlushSidePadPx: Int = 0
    ): Float {
        val topSafe = maxOf(insets.top, if (isFlushEdgeShape) 0 else nonFlushSidePadPx)
        val bottomSafe = maxOf(insets.bottom, if (isFlushEdgeShape) 0 else nonFlushSidePadPx)
        val usableH = (screenH - topSafe - bottomSafe - viewH).coerceAtLeast(1)
        val usableW = (screenW - insets.left - insets.right - viewW).coerceAtLeast(1)
        return when (anchor) {
            EdgeAnchor.LEFT, EdgeAnchor.RIGHT -> ((posY - topSafe).toFloat() / usableH.toFloat()).coerceIn(0f, 1f)
            EdgeAnchor.TOP, EdgeAnchor.BOTTOM -> ((posX - insets.left).toFloat() / usableW.toFloat()).coerceIn(0f, 1f)
            EdgeAnchor.FREE -> 0.5f
        }
    }

    private data class AxisItem(
        val box: TriggerBox,
        val originalIndex: Int,
        val visSize: Float,
        val viewSize: Float,
        val desiredCenter: Float,
        val lo: Float,
        val hi: Float
    )

    private data class PavaBlock(
        val start: Int,
        var end: Int,
        var sum: Float,
        var count: Int,
        var lo: Float,
        var hi: Float,
        var value: Float
    )

    private fun layoutEdgeAxis(
        anchor: EdgeAnchor,
        indexedGroup: List<IndexedValue<TriggerBox>>,
        screenW: Int,
        screenH: Int,
        insets: SafeInsets,
        nonFlushSidePadPx: Int,
        nonFlushEdgeInsetPx: Int,
        minCompactGapPx: Int,
        preferredCompactGapPx: Int,
        minNormalGapPx: Int,
        out: MutableMap<String, Placement>
    ) {
        val isVertical = anchor == EdgeAnchor.LEFT || anchor == EdgeAnchor.RIGHT
        val axisTotal = if (isVertical) screenH else screenW
        val longAxis = maxOf(screenW, screenH)
        val isCompactAxis = axisTotal < (longAxis * 0.80f)

        val ordered = indexedGroup.sortedWith(
            compareBy<IndexedValue<TriggerBox>> { it.value.config.edgeOffsetFraction }
                .thenBy { it.index }
        )

        val hasNonFlush = ordered.any { !it.value.config.isFlushEdgeShape() }
        val commonAxisMin = if (isVertical) {
            maxOf(insets.top, if (hasNonFlush) nonFlushSidePadPx else 0)
        } else {
            insets.left
        }.coerceIn(0, axisTotal)
        val commonAxisMax = if (isVertical) {
            screenH - maxOf(insets.bottom, if (hasNonFlush) nonFlushSidePadPx else 0)
        } else {
            screenW - insets.right
        }.coerceIn(commonAxisMin, axisTotal)

        val groupSpan = (commonAxisMax - commonAxisMin).toFloat().coerceAtLeast(1f)

        val items = ordered.map { (origIdx, box) ->
            val trig = box.config
            val visSize = (if (isVertical) box.visualH else box.visualW).coerceAtLeast(1).toFloat()
            val viewSize = (if (isVertical) box.viewH else box.viewW).coerceAtLeast(visSize.roundToInt()).toFloat()
            val itemAxisMin = if (isVertical) {
                maxOf(insets.top, if (trig.isFlushEdgeShape()) 0 else nonFlushSidePadPx)
            } else {
                insets.left
            }
            val itemAxisMax = if (isVertical) {
                screenH - maxOf(insets.bottom, if (trig.isFlushEdgeShape()) 0 else nonFlushSidePadPx)
            } else {
                screenW - insets.right
            }
            val usable = (itemAxisMax - itemAxisMin - viewSize).coerceAtLeast(0f)
            val rawCenter = itemAxisMin + usable * trig.edgeOffsetFraction + viewSize * 0.5f

            // Common group bounds keep PAVA feasible for mixed flush/non-flush sets.
            val lo = (commonAxisMin + visSize * 0.5f).coerceAtMost(axisTotal * 0.5f)
            val hi = (commonAxisMax - visSize * 0.5f).coerceAtLeast(lo)
            AxisItem(
                box = box,
                originalIndex = origIdx,
                visSize = visSize,
                viewSize = viewSize,
                desiredCenter = rawCenter.coerceIn(lo, hi),
                lo = lo,
                hi = hi
            )
        }

        val resolvedCenters = FloatArray(items.size)
        if (items.size == 1) {
            val single = items[0]
            val trig = single.box.config
            val itemMin = if (isVertical) maxOf(insets.top, if (trig.isFlushEdgeShape()) 0 else nonFlushSidePadPx) else insets.left
            val itemMax = if (isVertical) screenH - maxOf(insets.bottom, if (trig.isFlushEdgeShape()) 0 else nonFlushSidePadPx) else screenW - insets.right
            val usable = (itemMax - itemMin - single.viewSize).coerceAtLeast(0f)
            resolvedCenters[0] = itemMin + usable * trig.edgeOffsetFraction + single.viewSize * 0.5f
        } else {
            val totalVis = items.fold(0f) { acc, it -> acc + it.visSize }
            val desiredGaps = FloatArray(items.size - 1)
            val longUsable = (longAxis - nonFlushSidePadPx * 2).coerceAtLeast(axisTotal).toFloat()
            val minGap = (if (isCompactAxis) minCompactGapPx else minNormalGapPx).coerceAtLeast(0).toFloat()
            val maxGap = max(minGap, preferredCompactGapPx.toFloat())

            for (i in 0 until items.lastIndex) {
                val a = items[i]
                val b = items[i + 1]
                if (isCompactAxis) {
                    val fracDiff = (b.box.config.edgeOffsetFraction - a.box.config.edgeOffsetFraction).coerceAtLeast(0f)
                    val longCenterDelta = fracDiff * longUsable
                    val longVisualGap = longCenterDelta - (a.visSize + b.visSize) * 0.5f
                    desiredGaps[i] = if (longVisualGap > 0f) {
                        (longVisualGap * 0.55f).coerceIn(minGap, maxGap)
                    } else {
                        minGap
                    }
                } else {
                    desiredGaps[i] = minGap
                }
            }

            if (totalVis >= groupSpan) {
                // Extreme case: sum of trigger heights exceeds available axis length — distribute evenly.
                val startC = items.first().lo
                val endC = items.last().hi
                val step = if (items.size > 1) (endC - startC) / (items.size - 1) else 0f
                for (i in items.indices) {
                    resolvedCenters[i] = startC + step * i
                }
            } else {
                val totalDesiredGaps = desiredGaps.sum()
                val availableForGaps = (groupSpan - totalVis).coerceAtLeast(0f)
                if (totalDesiredGaps > availableForGaps && totalDesiredGaps > 0f) {
                    val scale = availableForGaps / totalDesiredGaps
                    for (i in desiredGaps.indices) {
                        desiredGaps[i] *= scale
                    }
                }

                // Prefix sums of minimum center-to-center distances P[i]
                val prefix = FloatArray(items.size)
                for (i in 1 until items.size) {
                    val minDist = (items[i - 1].visSize + items[i].visSize) * 0.5f + desiredGaps[i - 1]
                    prefix[i] = prefix[i - 1] + minDist
                }

                // Bounded Pool Adjacent Violators (minimizes sum((c_i - desired_i)^2) subject to
                // c_{i+1} - c_i >= minDist_i and lo_i <= c_i <= hi_i).
                val stack = ArrayList<PavaBlock>(items.size)
                for (i in items.indices) {
                    val uTarget = items[i].desiredCenter - prefix[i]
                    val uLo = items[i].lo - prefix[i]
                    val uHi = items[i].hi - prefix[i]
                    val clamped = clampInterval(uTarget, uLo, uHi)
                    stack.add(
                        PavaBlock(
                            start = i,
                            end = i,
                            sum = uTarget,
                            count = 1,
                            lo = uLo,
                            hi = uHi,
                            value = clamped
                        )
                    )
                    while (stack.size >= 2) {
                        val prev = stack[stack.size - 2]
                        val curr = stack[stack.size - 1]
                        if (prev.value <= curr.value) break
                        stack.removeAt(stack.lastIndex)
                        prev.end = curr.end
                        prev.sum += curr.sum
                        prev.count += curr.count
                        prev.lo = max(prev.lo, curr.lo)
                        prev.hi = min(prev.hi, curr.hi)
                        prev.value = clampInterval(prev.sum / prev.count, prev.lo, prev.hi)
                    }
                }

                for (block in stack) {
                    for (k in block.start..block.end) {
                        resolvedCenters[k] = block.value + prefix[k]
                    }
                }
            }
        }

        for (i in items.indices) {
            val box = items[i].box
            // Compatibility parameter is intentionally ignored: every anchored shape meets its edge.
            val edgeInset = 0
            val maxX = (screenW - box.viewW).coerceAtLeast(0)
            val maxY = (screenH - box.viewH).coerceAtLeast(0)

            val (px, py) = when (anchor) {
                EdgeAnchor.LEFT -> edgeInset.coerceIn(0, maxX) to
                    (resolvedCenters[i] - box.viewH * 0.5f).roundToInt().coerceIn(0, maxY)
                EdgeAnchor.RIGHT -> (screenW - box.viewW - edgeInset).coerceIn(0, maxX) to
                    (resolvedCenters[i] - box.viewH * 0.5f).roundToInt().coerceIn(0, maxY)
                EdgeAnchor.TOP -> (resolvedCenters[i] - box.viewW * 0.5f).roundToInt().coerceIn(0, maxX) to
                    insets.top.coerceIn(0, maxY)
                EdgeAnchor.BOTTOM -> (resolvedCenters[i] - box.viewW * 0.5f).roundToInt().coerceIn(0, maxX) to
                    (screenH - box.viewH - insets.bottom).coerceIn(0, maxY)
                EdgeAnchor.FREE -> 0 to 0
            }
            out[box.config.id] = buildPlacement(box, px, py)
        }
    }

    private fun layoutFreeTriggers(
        indexedGroup: List<IndexedValue<TriggerBox>>,
        screenW: Int,
        screenH: Int,
        insets: SafeInsets,
        nonFlushSidePadPx: Int,
        minGapPx: Int,
        out: MutableMap<String, Placement>
    ) {
        data class FreeNode(
            val box: TriggerBox,
            var cx: Float,
            var cy: Float,
            val minCx: Float,
            val maxCx: Float,
            val minCy: Float,
            val maxCy: Float
        )

        val nodes = indexedGroup.map { (_, box) ->
            val trig = box.config
            val topSafe = maxOf(insets.top, if (trig.isFlushEdgeShape()) 0 else nonFlushSidePadPx)
            val bottomSafe = maxOf(insets.bottom, if (trig.isFlushEdgeShape()) 0 else nonFlushSidePadPx)
            val usableW = (screenW - insets.left - insets.right - box.viewW).coerceAtLeast(0)
            val usableH = (screenH - topSafe - bottomSafe - box.viewH).coerceAtLeast(0)
            val rawX = (insets.left + usableW * trig.freeXFraction).coerceIn(0f, (screenW - box.viewW).coerceAtLeast(0).toFloat())
            val rawY = (topSafe + usableH * trig.freeYFraction).coerceIn(0f, (screenH - box.viewH).coerceAtLeast(0).toFloat())
            val minCx = (insets.left + box.visualW * 0.5f).coerceAtMost(screenW * 0.5f)
            val maxCx = (screenW - insets.right - box.visualW * 0.5f).coerceAtLeast(minCx)
            val minCy = (topSafe + box.visualH * 0.5f).coerceAtMost(screenH * 0.5f)
            val maxCy = (screenH - bottomSafe - box.visualH * 0.5f).coerceAtLeast(minCy)
            FreeNode(
                box = box,
                cx = rawX + box.viewW * 0.5f,
                cy = rawY + box.viewH * 0.5f,
                minCx = minCx,
                maxCx = maxCx,
                minCy = minCy,
                maxCy = maxCy
            )
        }

        if (nodes.size >= 2) {
            val gap = minGapPx.coerceAtLeast(0).toFloat()
            repeat(10) {
                var movedAny = false
                for (i in nodes.indices) {
                    for (j in i + 1 until nodes.size) {
                        val a = nodes[i]
                        val b = nodes[j]
                        val minDx = (a.box.visualW + b.box.visualW) * 0.5f + gap
                        val minDy = (a.box.visualH + b.box.visualH) * 0.5f + gap
                        val dx = b.cx - a.cx
                        val dy = b.cy - a.cy
                        val overlapX = minDx - abs(dx)
                        val overlapY = minDy - abs(dy)
                        if (overlapX > 0.5f && overlapY > 0.5f) {
                            movedAny = true
                            if (overlapY <= overlapX) {
                                val sign = if (dy >= 0f) 1f else -1f
                                val push = overlapY * 0.5f
                                a.cy = (a.cy - sign * push).coerceIn(a.minCy, a.maxCy)
                                b.cy = (b.cy + sign * push).coerceIn(b.minCy, b.maxCy)
                            } else {
                                val sign = if (dx >= 0f) 1f else -1f
                                val push = overlapX * 0.5f
                                a.cx = (a.cx - sign * push).coerceIn(a.minCx, a.maxCx)
                                b.cx = (b.cx + sign * push).coerceIn(b.minCx, b.maxCx)
                            }
                        }
                    }
                }
                if (!movedAny) return@repeat
            }
        }

        for (node in nodes) {
            val maxX = (screenW - node.box.viewW).coerceAtLeast(0)
            val maxY = (screenH - node.box.viewH).coerceAtLeast(0)
            val px = (node.cx - node.box.viewW * 0.5f).roundToInt().coerceIn(0, maxX)
            val py = (node.cy - node.box.viewH * 0.5f).roundToInt().coerceIn(0, maxY)
            out[node.box.config.id] = buildPlacement(node.box, px, py)
        }
    }

    private fun buildPlacement(box: TriggerBox, x: Int, y: Int): Placement {
        val visW = box.visualW.coerceIn(1, box.viewW.coerceAtLeast(1))
        val visH = box.visualH.coerceIn(1, box.viewH.coerceAtLeast(1))
        val visLeft = when (box.config.anchor) {
            EdgeAnchor.LEFT -> x
            EdgeAnchor.RIGHT -> x + box.viewW - visW
            else -> x + (box.viewW - visW) / 2
        }
        val visTop = when (box.config.anchor) {
            EdgeAnchor.TOP -> y
            EdgeAnchor.BOTTOM -> y + box.viewH - visH
            else -> y + (box.viewH - visH) / 2
        }
        return Placement(
            id = box.config.id,
            x = x,
            y = y,
            visualLeft = visLeft,
            visualTop = visTop,
            visualRight = visLeft + visW,
            visualBottom = visTop + visH
        )
    }

    private fun clampInterval(value: Float, lo: Float, hi: Float): Float =
        if (lo <= hi) value.coerceIn(lo, hi) else (lo + hi) * 0.5f

    /**
     * Exact ticker Y placement inside safe vertical display insets.
     */
    fun computeTickerYForFraction(
        fraction: Float,
        screenH: Int,
        stripHeightPx: Int,
        insetTop: Int,
        insetBottom: Int
    ): Int {
        val minTop = insetTop.coerceAtLeast(0)
        val maxTop = (screenH - insetBottom.coerceAtLeast(0) - stripHeightPx.coerceAtLeast(1)).coerceAtLeast(minTop)
        return (minTop + ((maxTop - minTop) * fraction.coerceIn(0f, 1f)).roundToInt()).coerceIn(minTop, maxTop)
    }

    /**
     * Exact inverse of [computeTickerYForFraction] so releasing a dragged ticker never springs downward.
     */
    fun computeTickerFractionForDrop(
        posY: Int,
        screenH: Int,
        stripHeightPx: Int,
        insetTop: Int,
        insetBottom: Int
    ): Float {
        val minTop = insetTop.coerceAtLeast(0)
        val maxTop = (screenH - insetBottom.coerceAtLeast(0) - stripHeightPx.coerceAtLeast(1)).coerceAtLeast(minTop)
        val span = maxTop - minTop
        if (span <= 0) return 0f
        return ((posY.coerceIn(minTop, maxTop) - minTop).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    }

    data class WindowGeometrySnapshot(
        val widthPercent: Int,
        val heightPercent: Int,
        val xFraction: Float,
        val yFraction: Float
    ) {
        fun matches(other: WindowGeometrySnapshot): Boolean =
            widthPercent == other.widthPercent &&
                heightPercent == other.heightPercent &&
                abs(xFraction - other.xFraction) < 0.0005f &&
                abs(yFraction - other.yFraction) < 0.0005f
    }

    data class WindowPixelBounds(
        val w: Float,
        val h: Float,
        val x: Float,
        val y: Float
    )

    fun computeWindowInitialBounds(
        widthPercent: Int,
        heightPercent: Int,
        xFraction: Float,
        yFraction: Float,
        stageWidthPx: Int,
        stageHeightPx: Int,
        minWPx: Float,
        minHPx: Float,
        maxHPx: Float
    ): WindowPixelBounds {
        val safeStageW = stageWidthPx.coerceAtLeast(1).toFloat()
        val safeStageH = stageHeightPx.coerceAtLeast(1).toFloat()
        val w = (safeStageW * widthPercent.coerceIn(30, 100) / 100f).coerceIn(minWPx, safeStageW)
        val h = (safeStageH * heightPercent.coerceIn(22, 98) / 100f).coerceIn(minHPx, maxHPx)
        val x = (safeStageW * xFraction.coerceIn(0f, 0.92f)).coerceIn(0f, (safeStageW - w).coerceAtLeast(0f))
        val y = (safeStageH * yFraction.coerceIn(0f, 0.88f)).coerceIn(0f, (safeStageH - h).coerceAtLeast(0f))
        return WindowPixelBounds(w = w, h = h, x = x, y = y)
    }

    /**
     * Exact persist snapshot matching [EdgeTriggerConfig.normalized] clamping so async save echoes
     * match pixel-for-pixel and never cause a floating window to jump on release.
     */
    fun computeWindowPersistSnapshot(
        boxW: Float,
        boxH: Float,
        boxX: Float,
        boxY: Float,
        stageWidthPx: Int,
        stageHeightPx: Int,
        fallbackWidthPercent: Int,
        fallbackHeightPercent: Int,
        sizeChanged: Boolean
    ): WindowGeometrySnapshot {
        val safeStageW = stageWidthPx.coerceAtLeast(1).toFloat()
        val safeStageH = stageHeightPx.coerceAtLeast(1).toFloat()
        val nextWPct = if (sizeChanged) {
            ((boxW / safeStageW) * 100f).roundToInt().coerceIn(30, 100)
        } else {
            fallbackWidthPercent.coerceIn(30, 100)
        }
        val nextHPct = if (sizeChanged) {
            ((boxH / safeStageH) * 100f).roundToInt().coerceIn(22, 98)
        } else {
            fallbackHeightPercent.coerceIn(22, 98)
        }
        val nextXFrac = (boxX / safeStageW).coerceIn(0f, 0.92f)
        val nextYFrac = (boxY / safeStageH).coerceIn(0f, 0.88f)
        return WindowGeometrySnapshot(
            widthPercent = nextWPct,
            heightPercent = nextHPct,
            xFraction = nextXFrac,
            yFraction = nextYFrac
        )
    }
}
