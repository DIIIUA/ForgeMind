package com.forgemind.app.edge

/** Both axes use the same continuous geometry; wrapping replaces an already visible copy. */
internal object MarqueeMotion {
    fun period(content:Float,viewport:Float,gap:Float):Float =
        maxOf(content.coerceAtLeast(0f),viewport.coerceAtLeast(1f))+gap.coerceAtLeast(1f)

    fun advance(offset:Float,distance:Float,period:Float):Float {
        val next=offset+distance.coerceAtLeast(0f)
        // A negative initial offset lets a new horizontal message enter from the right.
        return if(next<0f) next else next%period.coerceAtLeast(1f)
    }

    fun appendWouldMoveVisibleRepeat(offset:Float,content:Float,viewport:Float):Boolean =
        offset>(content-viewport).coerceAtLeast(0f)
}
