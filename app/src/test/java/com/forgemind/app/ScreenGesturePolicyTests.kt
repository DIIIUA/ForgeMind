package com.forgemind.app

import com.forgemind.app.accessibility.ScreenGesturePolicy
import org.junit.Assert.*
import org.junit.Test

class ScreenGesturePolicyTests {
    @Test fun upwardScrollKeepsItsDistinctPhysicalEndpoints() {
        ScreenGesturePolicy.swipe(540f, 1900f, 540f, 400f, 1080, 2400, 48f)
    }

    @Test fun zeroLengthAndShortSwipesAreRejectedBeforeAnyTouch() {
        assertTrue(runCatching { ScreenGesturePolicy.swipe(540f, 1900f, 540f, 1900f, 1080, 2400, 48f) }.isFailure)
        assertTrue(runCatching { ScreenGesturePolicy.swipe(540f, 1900f, 540f, 1899f, 1080, 2400, 48f) }.isFailure)
        assertTrue(runCatching { ScreenGesturePolicy.swipe(.5f, .9f, .5f, .2f, 1080, 2400, 48f) }.isFailure)
    }

    @Test fun invalidCoordinatesAreRejectedInsteadOfClampedIntoATap() {
        for ((x, y) in listOf(-1f to 100f, 100f to -1f, 1080f to 100f, 100f to 2400f,
            Float.NaN to 100f, 100f to Float.POSITIVE_INFINITY)) {
            assertTrue("($x,$y)", runCatching { ScreenGesturePolicy.swipe(x, y, 500f, 500f, 1080, 2400, 48f) }.isFailure)
        }
    }

    @Test fun unavailableDisplayCannotDispatch() {
        assertTrue(runCatching { ScreenGesturePolicy.swipe(100f, 300f, 100f, 100f, 0, 2400, 48f) }.isFailure)
    }
}
