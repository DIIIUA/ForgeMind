package com.forgemind.app.edge

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import com.forgemind.app.data.model.EdgeAnchor
import com.forgemind.app.data.model.EdgeQuickAction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared in-process state bridge between the always-on [EdgeWorkspaceService] (flush edge triggers
 * and full-width AI marquee ticker) and the transparent frameless [EdgeWorkspaceActivity] (full
 * Compose multi-window & split-screen workspace).
 */
object EdgeWorkspaceBridge {

    private val _openTriggerIds = MutableStateFlow<List<String>>(emptyList())
    val openTriggerIds: StateFlow<List<String>> = _openTriggerIds.asStateFlow()

    private val _isStageVisible = MutableStateFlow(false)
    val isStageVisible: StateFlow<Boolean> = _isStageVisible.asStateFlow()

    @Volatile
    private var classicForeground: Boolean = false
    val isClassicForeground: Boolean get() = classicForeground
    fun setClassicForeground(visible: Boolean) {
        classicForeground = visible
    }

    private val _pendingEditTriggerId = MutableStateFlow<String?>(null)
    val pendingEditTriggerId: StateFlow<String?> = _pendingEditTriggerId.asStateFlow()

    private val _pendingControl = MutableStateFlow<com.forgemind.app.data.model.QuickControlBinding?>(null)
    val pendingControl = _pendingControl.asStateFlow()
    fun requestControl(context: Context, binding: com.forgemind.app.data.model.QuickControlBinding) {
        _pendingControl.value = binding
        launchStage(context)
    }
    fun consumePendingControl(): com.forgemind.app.data.model.QuickControlBinding? {
        val value = _pendingControl.value
        _pendingControl.value = null
        return value
    }

    private val _pendingQuickAction = MutableStateFlow<EdgeQuickAction?>(null)
    val pendingQuickAction: StateFlow<EdgeQuickAction?> = _pendingQuickAction.asStateFlow()

    private val _showButtonsTutorial = MutableStateFlow(false)
    val showButtonsTutorial: StateFlow<Boolean> = _showButtonsTutorial.asStateFlow()

    @Volatile
    private var reopenClassicAfterTutorial: Boolean = false

    fun armReopenClassicAfterTutorial() {
        reopenClassicAfterTutorial = true
    }

    fun consumeReopenClassicAfterTutorial(): Boolean {
        val v = reopenClassicAfterTutorial
        reopenClassicAfterTutorial = false
        return v
    }

    /** Live on-screen pixel centers (x, y) of each currently rendered edge button from [EdgeWorkspaceService]. */
    private val _liveButtonCenters = MutableStateFlow<Map<String, Pair<Float, Float>>>(emptyMap())
    val liveButtonCenters: StateFlow<Map<String, Pair<Float, Float>>> = _liveButtonCenters.asStateFlow()

    fun updateLiveButtonCenters(centers: Map<String, Pair<Float, Float>>) {
        if (_liveButtonCenters.value != centers) {
            _liveButtonCenters.value = centers
        }
    }

    fun armButtonsTutorial() {
        _showButtonsTutorial.value = true
    }

    fun openButtonsTutorial(context: Context) {
        _showButtonsTutorial.value = true
        launchStage(context)
    }

    fun dismissButtonsTutorial() {
        _showButtonsTutorial.value = false
    }

    fun clearReopenClassicAfterTutorial() {
        reopenClassicAfterTutorial = false
    }

    fun openSetupWizardStage(context: Context) {
        launchStage(context)
    }

    /**
     * Screen rectangles of window controls (resize corners) that must win over edge buttons.
     * Edge buttons are overlay windows above the stage, so a button's invisible touch area sitting on
     * a window's corner swallowed the touch and opened its own window instead of resizing.
     * Keyed "<triggerId>/<control>"; the service makes overlapping buttons pass touches through.
     */
    private val _windowTouchZones = MutableStateFlow<Map<String, android.graphics.Rect>>(emptyMap())
    val windowTouchZones: StateFlow<Map<String, android.graphics.Rect>> = _windowTouchZones.asStateFlow()

    /** Live screen-coordinate bounds of open windowed-mode panels/bars in [EdgeWorkspaceActivity]. */
    private val openWindowScreenBounds = java.util.concurrent.ConcurrentHashMap<String, android.graphics.Rect>()

    /** Temporarily hides windowed-mode panels during hardware screenshot capture for AI tools. */
    private val _hiddenForScreenCapture = MutableStateFlow(false)
    val hiddenForScreenCapture: StateFlow<Boolean> = _hiddenForScreenCapture.asStateFlow()

    fun setOpenWindowScreenBounds(key: String, rect: android.graphics.Rect) {
        if (rect.width() <= 0 || rect.height() <= 0) {
            openWindowScreenBounds.remove(key)
        } else {
            openWindowScreenBounds[key] = android.graphics.Rect(rect)
        }
    }

    fun removeOpenWindowScreenBounds(key: String) {
        openWindowScreenBounds.remove(key)
    }

    fun clearAllOpenWindowScreenBounds() {
        openWindowScreenBounds.clear()
    }

    fun snapshotOpenWindowProtectedRects(): List<com.forgemind.app.accessibility.ProtectedOverlayRect> {
        if (!_isStageVisible.value) return emptyList()
        return openWindowScreenBounds.entries.mapNotNull { (key, r) ->
            if (r.width() <= 0 || r.height() <= 0) null
            else com.forgemind.app.accessibility.ProtectedOverlayRect(
                kind = "windowed_panel",
                label = key,
                left = r.left,
                top = r.top,
                right = r.right,
                bottom = r.bottom
            )
        }
    }

    fun setHiddenForScreenCapture(hidden: Boolean): Boolean {
        val wasVisible = _isStageVisible.value && (openWindowScreenBounds.isNotEmpty() || _openTriggerIds.value.isNotEmpty())
        _hiddenForScreenCapture.value = hidden
        return wasVisible
    }

    fun setWindowTouchZone(key: String, rect: android.graphics.Rect) {
        if (_windowTouchZones.value[key] == rect) return
        _windowTouchZones.value = _windowTouchZones.value + (key to rect)
    }

    fun clearWindowTouchZones(triggerId: String) {
        val prefix = "$triggerId/"
        if (_windowTouchZones.value.keys.none { it.startsWith(prefix) }) return
        _windowTouchZones.value = _windowTouchZones.value.filterKeys { !it.startsWith(prefix) }
    }

    fun setStageVisible(visible: Boolean) {
        _isStageVisible.value = visible
        if (!visible) {
            _windowTouchZones.value = emptyMap()
            openWindowScreenBounds.clear()
            _hiddenForScreenCapture.value = false
        }
    }

    fun isTriggerOpen(triggerId: String): Boolean = triggerId in _openTriggerIds.value

    private fun allowWindow(context: Context, triggerId: String, multi: Boolean): Boolean {
        if (!multi || triggerId in _openTriggerIds.value) return true
        val policy = (context.applicationContext as? com.forgemind.app.ForgeMindApp)?.container?.editionAccess ?: return true
        return try {
            policy.requireCapacity(com.forgemind.app.license.WorkspaceCapacity.EDGE_WINDOWS, _openTriggerIds.value.size)
            true
        } catch (_: com.forgemind.app.license.EditionLimitException) {
            // Bring the existing workspace and its shared upgrade notice forward; do not replace its contents.
            launchStage(context)
            false
        }
    }

    fun toggleTriggerWindow(
        context: Context,
        triggerId: String,
        allowMultiWindow: Boolean
    ) {
        val current = _openTriggerIds.value
        if (triggerId in current && _isStageVisible.value) {
            _openTriggerIds.value = current.filterNot { it == triggerId }
            return
        }
        if (!allowWindow(context, triggerId, allowMultiWindow)) return
        val next = if (allowMultiWindow) {
            (current.filterNot { it == triggerId }) + triggerId
        } else {
            listOf(triggerId)
        }
        _openTriggerIds.value = next
        if (!launchStage(context)) {
            _openTriggerIds.value = current
        }
    }

    fun openTriggerWindow(
        context: Context,
        triggerId: String,
        allowMultiWindow: Boolean = true
    ) {
        if (!allowWindow(context, triggerId, allowMultiWindow)) return
        val current = _openTriggerIds.value
        val next = if (allowMultiWindow) {
            (current.filterNot { it == triggerId }) + triggerId
        } else {
            listOf(triggerId)
        }
        _openTriggerIds.value = next
        if (!_isStageVisible.value && !launchStage(context)) {
            _openTriggerIds.value = current
        }
    }

    fun openEditStage(
        context: Context,
        fallbackTriggerIds: List<String>,
        editTriggerId: String? = null
    ) {
        if (_openTriggerIds.value.isEmpty() && fallbackTriggerIds.isNotEmpty()) {
            _openTriggerIds.value = listOf(fallbackTriggerIds.first())
        }
        if (!editTriggerId.isNullOrBlank()) {
            _pendingEditTriggerId.value = editTriggerId
        }
        launchStage(context)
    }

    /**
     * Opens only the editor of one edge button: no window of its own, and the layout stays locked.
     * A long press used to open the window, the layout edit mode and the editor all at once.
     */
    fun openTriggerEditor(context: Context, triggerId: String) {
        _pendingEditTriggerId.value = triggerId
        launchStage(context)
    }

    fun consumePendingEditTriggerId(): String? {
        val v = _pendingEditTriggerId.value
        _pendingEditTriggerId.value = null
        return v
    }

    fun requestQuickAction(context: Context, action: EdgeQuickAction) {
        _pendingQuickAction.value = action
        launchStage(context)
    }

    fun consumePendingQuickAction(): EdgeQuickAction? {
        val v = _pendingQuickAction.value
        _pendingQuickAction.value = null
        return v
    }

    fun bringToFront(triggerId: String) {
        val current = _openTriggerIds.value
        if (triggerId !in current || current.lastOrNull() == triggerId) return
        _openTriggerIds.value = current.filterNot { it == triggerId } + triggerId
    }

    fun closeTrigger(triggerId: String) {
        _openTriggerIds.value = _openTriggerIds.value.filterNot { it == triggerId }
    }

    fun closeAll() {
        _openTriggerIds.value = emptyList()
    }

    fun pruneToEnabled(enabledIds: Set<String>) {
        val filtered = _openTriggerIds.value.filter { it in enabledIds }
        if (filtered.size != _openTriggerIds.value.size) {
            _openTriggerIds.value = filtered
        }
    }

    private fun launchStage(context: Context): Boolean =
        runCatching {
            val intent = Intent(context, EdgeWorkspaceActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_NO_USER_ACTION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                )
            }
            context.startActivity(intent)
        }.isSuccess
}

/**
 * Custom smooth cubic-Bezier arc drawable that hugs the screen edge flush with zero gap
 * (inspired by flagship edge panels — never sticks out awkwardly).
 */
class EdgeArcDrawable(
    private val anchor: EdgeAnchor,
    private val topColor: Int,
    private val bottomColor: Int,
    private val strokeColor: Int,
    private val strokeWidthPx: Float
) : Drawable() {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
        color = strokeColor
    }
    private val path = Path()
    private var cachedGradientHeight = -1

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        super.onBoundsChange(bounds)
        val h = bounds.height()
        if (h > 0 && h != cachedGradientHeight) {
            cachedGradientHeight = h
            fillPaint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), topColor, bottomColor, Shader.TileMode.CLAMP)
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return

        if (cachedGradientHeight != b.height()) {
            cachedGradientHeight = b.height()
            fillPaint.shader = LinearGradient(0f, 0f, 0f, h, topColor, bottomColor, Shader.TileMode.CLAMP)
        }
        path.reset()
        when (anchor) {
            EdgeAnchor.LEFT -> {
                path.moveTo(0f, 0f)
                path.cubicTo(w * 0.12f, h * 0.14f, w, h * 0.24f, w, h * 0.5f)
                path.cubicTo(w, h * 0.76f, w * 0.12f, h * 0.86f, 0f, h)
                path.close()
            }
            EdgeAnchor.TOP -> {
                path.moveTo(0f, 0f)
                path.cubicTo(w * 0.14f, h * 0.12f, w * 0.24f, h, w * 0.5f, h)
                path.cubicTo(w * 0.76f, h, w * 0.86f, h * 0.12f, w, 0f)
                path.close()
            }
            EdgeAnchor.BOTTOM -> {
                path.moveTo(0f, h)
                path.cubicTo(w * 0.14f, h * 0.88f, w * 0.24f, 0f, w * 0.5f, 0f)
                path.cubicTo(w * 0.76f, 0f, w * 0.86f, h * 0.88f, w, h)
                path.close()
            }
            else -> {
                // RIGHT or FREE
                path.moveTo(w, 0f)
                path.cubicTo(w * 0.88f, h * 0.14f, 0f, h * 0.24f, 0f, h * 0.5f)
                path.cubicTo(0f, h * 0.76f, w * 0.88f, h * 0.86f, w, h)
                path.close()
            }
        }
        canvas.drawPath(path, fillPaint)
        if (strokeWidthPx > 0f && Color.alpha(strokeColor) > 0) {
            canvas.drawPath(path, strokePaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        strokePaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
