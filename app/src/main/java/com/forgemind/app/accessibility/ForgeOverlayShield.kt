package com.forgemind.app.accessibility

import com.forgemind.app.edge.EdgeWorkspaceBridge
import com.forgemind.app.edge.EdgeWorkspaceService
import com.forgemind.app.floating.FloatingChatService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Pure screen-coordinate rectangle representing a visible ForgeMind windowed-mode card,
 * edge trigger button, marquee ticker, or floating chat overlay that AI screen tools
 * must never perceive or tap.
 */
data class ProtectedOverlayRect(
    val kind: String,
    val label: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val isValid: Boolean get() = right > left && bottom > top

    fun contains(x: Float, y: Float, padPx: Int = 0): Boolean {
        if (!isValid) return false
        return x >= (left - padPx) && x <= (right + padPx) &&
            y >= (top - padPx) && y <= (bottom + padPx)
    }
}

object ForgeOverlayShield {
    const val DEFAULT_GUARD_PAD_PX = 6
    private val captureHideMutex = Mutex()

    fun hitAtPoint(
        x: Float,
        y: Float,
        rects: List<ProtectedOverlayRect>,
        padPx: Int = DEFAULT_GUARD_PAD_PX
    ): ProtectedOverlayRect? = rects.firstOrNull { it.contains(x, y, padPx) }

    fun hitAlongSegment(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        rects: List<ProtectedOverlayRect>,
        padPx: Int = DEFAULT_GUARD_PAD_PX
    ): ProtectedOverlayRect? {
        if (rects.isEmpty()) return null
        hitAtPoint(x1, y1, rects, padPx)?.let { return it }
        hitAtPoint(x2, y2, rects, padPx)?.let { return it }
        val dist = hypot((x2 - x1).toDouble(), (y2 - y1).toDouble())
        val steps = ceil(dist / 24.0).toInt().coerceIn(2, 64)
        for (i in 1 until steps) {
            val t = i.toFloat() / steps.toFloat()
            val px = x1 + (x2 - x1) * t
            val py = y1 + (y2 - y1) * t
            hitAtPoint(px, py, rects, padPx)?.let { return it }
        }
        return null
    }

    fun formatBlockedTapMessage(hit: ProtectedOverlayRect, x: Float, y: Float): String =
        "Действие заблокировано: координаты (${x.roundToInt()}, ${y.roundToInt()}) попадают в защищённый элемент ForgeMind " +
            "(${hit.kind}: ${hit.label}, bounds=${hit.left},${hit.top}-${hit.right},${hit.bottom}). " +
            "Окна оконного режима и кнопки ForgeMind недоступны для нажатия моделью."

    fun formatBlockedSwipeMessage(hit: ProtectedOverlayRect, x1: Float, y1: Float, x2: Float, y2: Float): String =
        "Свайп (${x1.roundToInt()},${y1.roundToInt()})->(${x2.roundToInt()},${y2.roundToInt()}) заблокирован: " +
            "траектория пересекает защищённый элемент ForgeMind (${hit.kind}: ${hit.label}). " +
            "Окна оконного режима и кнопки ForgeMind недоступны для нажатия моделью."

    fun collectActiveProtectedRects(): List<ProtectedOverlayRect> {
        val out = ArrayList<ProtectedOverlayRect>(12)
        runCatching { out += EdgeWorkspaceService.collectVisibleOverlayBounds() }
        runCatching { out += EdgeWorkspaceBridge.snapshotOpenWindowProtectedRects() }
        runCatching { out += FloatingChatService.collectVisibleOverlayBounds() }
        return out.filter { it.isValid }
    }

    /** Main-thread safe snapshot of visible overlay rects (avoids off-UI View reads). */
    suspend fun collectActiveProtectedRectsOnMain(): List<ProtectedOverlayRect> =
        withContext(Dispatchers.Main) { collectActiveProtectedRects() }

    /**
     * Temporarily hides ForgeMind edge buttons, marquee ticker, windowed-mode cards, and
     * floating chat overlays for a single hardware screenshot frame so the model never sees
     * ForgeMind's own UI when inspecting the underlying Android screen.
     */
    suspend fun <T> withOverlaysHiddenForCapture(block: suspend () -> T): T =
        withOverlaysHiddenForCapture(
            hide = {
                var hid = false
                if (EdgeWorkspaceService.setTemporarilyHiddenForScreenCapture(true)) hid = true
                if (EdgeWorkspaceBridge.setHiddenForScreenCapture(true)) hid = true
                if (FloatingChatService.setTemporarilyHiddenForScreenCapture(true)) hid = true
                hid
            },
            restore = {
                runCatching { EdgeWorkspaceService.setTemporarilyHiddenForScreenCapture(false) }
                runCatching { EdgeWorkspaceBridge.setHiddenForScreenCapture(false) }
                runCatching { FloatingChatService.setTemporarilyHiddenForScreenCapture(false) }
            },
            settleDelayMs = 95L,
            dispatcher = Dispatchers.Main,
            block = block
        )

    internal suspend fun <T> withOverlaysHiddenForCapture(
        hide: () -> Boolean,
        restore: () -> Unit,
        settleDelayMs: Long = 95L,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Main,
        block: suspend () -> T
    ): T = captureHideMutex.withLock {
        var hideAttempted = false
        try {
            // Include the dispatch boundary in try/finally: cancellation may be delivered after
            // the UI was hidden but before withContext returns to the capture coroutine.
            val hadAnyOverlay = withContext(dispatcher) {
                hideAttempted = true
                hide()
            }
            if (hadAnyOverlay && settleDelayMs > 0L) {
                // Allow 2-3 SurfaceFlinger frames to composite cleanly without ForgeMind overlays.
                delay(settleDelayMs)
            }
            block()
        } finally {
            // Even a false result can have set a hidden flag for a currently invisible stage.
            // A partial hide failure must restore the surfaces it already changed as well.
            if (hideAttempted) {
                withContext(NonCancellable + dispatcher) {
                    runCatching { restore() }
                }
            }
        }
    }
}
