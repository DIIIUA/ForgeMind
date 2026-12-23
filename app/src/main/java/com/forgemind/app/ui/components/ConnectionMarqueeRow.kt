package com.forgemind.app.ui.components

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

internal object ConnectionMarqueePolicy {
    fun overflows(content: Int, viewport: Int) = viewport > 0 && content > viewport
    fun period(content: Int, gap: Int) = (content.toLong() + gap.coerceAtLeast(0))
        .coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
    fun normalize(offset: Int, period: Int) = if (period <= 0) 0 else offset.coerceAtLeast(0) % period
    fun duration(distance: Int, density: Float): Int =
        ((distance.coerceAtLeast(0).toDouble() / (20.0 * (density.takeIf { it.isFinite() && it > 0f } ?: 1f))) * 1000.0)
            .coerceIn(1.0, Int.MAX_VALUE.toDouble()).roundToInt()
}

/** Uses real scrolling so the hit targets of Turbo/Ticker move together with their visible labels. */
// MainActivity can initialize Compose from onResume. This coroutine belongs to LaunchedEffect,
// not to the onResume callback; disposal cancels it and prevents duplicate lifecycle observers.
@android.annotation.SuppressLint("RepeatOnLifecycleWrongUsage")
@Composable
fun ConnectionMarqueeRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val scroll = rememberScrollState()
    val dragged by scroll.interactionSource.collectIsDraggedAsState()
    var pressed by remember { mutableStateOf(false) }
    var viewport by remember { mutableIntStateOf(0) }
    var contentWidth by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current.density
    val gap = with(LocalDensity.current) { 28.dp.roundToPx() }
    val overflow = ConnectionMarqueePolicy.overflows(contentWidth, viewport)
    val period = ConnectionMarqueePolicy.period(contentWidth, gap)
    val context = LocalContext.current
    val accessibility = remember(context) { context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager }
    var exploring by remember(accessibility) { mutableStateOf(accessibility?.isTouchExplorationEnabled == true) }
    DisposableEffect(accessibility) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { exploring = it }
        accessibility?.addTouchExplorationStateChangeListener(listener)
        onDispose { accessibility?.removeTouchExplorationStateChangeListener(listener) }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(overflow, period, density, pressed, dragged, exploring, lifecycle) {
        if (pressed || dragged) return@LaunchedEffect
        if (!overflow || exploring) { scroll.scrollTo(0); return@LaunchedEffect }
        val scale = currentCoroutineContext()[MotionDurationScale]
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            snapshotFlow { scale?.scaleFactor ?: 1f }.collectLatest { factor ->
                if (factor <= 0f) { scroll.scrollTo(0); return@collectLatest }
                delay(1200)
                snapshotFlow { scroll.isScrollInProgress }.first { !it }
                while (true) {
                    scroll.scrollTo(ConnectionMarqueePolicy.normalize(scroll.value, period))
                    if (scroll.maxValue < period) { delay(32); continue }
                    scroll.animateScrollTo(period,
                        tween(ConnectionMarqueePolicy.duration(period - scroll.value, density), easing = LinearEasing))
                    // At this point the duplicate is visually identical to the first copy at offset zero.
                    scroll.scrollTo(0)
                }
            }
        }
    }
    Box(modifier.clipToBounds().onSizeChanged { viewport = it.width }
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                pressed = true
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        if (event.changes.none { it.pressed }) break
                    }
                } finally { pressed = false }
            }
        }, contentAlignment = Alignment.CenterStart) {
        Row(Modifier.horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            Row(Modifier.onSizeChanged { contentWidth = it.width }, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp), content = content)
            if (overflow && !exploring) Row(Modifier.clearAndSetSemantics {},
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp), content = content)
        }
    }
}
