package com.forgemind.app.accessibility

import kotlin.math.hypot

/** Reject invalid geometry rather than silently clamping a swipe into a stationary touch. */
object ScreenGesturePolicy {
    fun point(x: Float, y: Float, width: Int, height: Int) {
        require(width > 0 && height > 0) { "Screen dimensions are unavailable" }
        require(x.isFinite() && y.isFinite()) { "Screen coordinates must be finite numbers" }
        require(x >= 0 && y >= 0 && x < width && y < height) {
            "Coordinates ($x,$y) are outside the physical screen ${width}x$height; use screen_read_windows dimensions, not a resized screenshot or normalized fractions"
        }
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, width: Int, height: Int, minimumDistance: Float) {
        point(x1,y1,width,height);point(x2,y2,width,height)
        require(minimumDistance.isFinite() && minimumDistance > 0)
        require(hypot((x2-x1).toDouble(),(y2-y1).toDouble()) >= minimumDistance) {
            "Swipe is too short and could be interpreted as a tap; use two distinct physical coordinates at least $minimumDistance pixels apart. No gesture was sent."
        }
    }
}
