package com.forgemind.app.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

/**
 * Design tokens of the 2026-11 redesign. Every screen, window and overlay takes spacing, corner radius
 * and motion from here instead of local literals, so the whole app reads as one system.
 */

/** 4-dp grid. */
object ForgeSpace {
    val XXS = 4.dp
    val XS = 8.dp
    val S = 12.dp
    val M = 16.dp
    val L = 20.dp
    val XL = 24.dp
    val XXL = 32.dp

    /** Side gutter of a page. */
    val Gutter = 16.dp
    /** Minimum touch target. */
    val Touch = 48.dp
}

/** Five corner radii. */
object ForgeRadius {
    val XS = 6.dp      // small chips, badges
    val S = 10.dp      // buttons, fields, icon tiles
    val M = 14.dp      // cards, groups
    val L = 20.dp      // windows, sheets
    val Full = 999.dp  // pills

    val ShapeXS = RoundedCornerShape(XS)
    val ShapeS = RoundedCornerShape(S)
    val ShapeM = RoundedCornerShape(M)
    val ShapeL = RoundedCornerShape(L)
    val ShapeFull = RoundedCornerShape(Full)
}

/**
 * Motion: entering decelerates, leaving accelerates; physical things (windows, presses, snaps) use springs.
 * Nothing loops forever on list items.
 */
object ForgeMotion {
    const val FAST = 120
    const val STANDARD = 220
    const val EMPHASIZED = 320

    /** Material 3 emphasized decelerate / accelerate. */
    val EaseOut = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val EaseIn = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
    val EaseStandard = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    fun <T> enter(durationMs: Int = STANDARD): TweenSpec<T> = tween(durationMs, easing = EaseOut)
    fun <T> exit(durationMs: Int = FAST): TweenSpec<T> = tween(durationMs, easing = EaseIn)
    fun <T> standard(durationMs: Int = STANDARD): TweenSpec<T> = tween(durationMs, easing = EaseStandard)

    /** Releasing a window, magnetic snapping to edges. */
    fun <T> window(): SpringSpec<T> = spring(dampingRatio = 0.82f, stiffness = 380f)
    /** Press feedback (scale to 0.97). */
    fun <T> press(): SpringSpec<T> = spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessHigh)
    /** Splitters and snap points. */
    fun <T> snap(): SpringSpec<T> = spring(dampingRatio = 0.75f, stiffness = 600f)
}
