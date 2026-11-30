package com.forgemind.app

import com.forgemind.app.edge.MarqueeMotion
import org.junit.Assert.*
import org.junit.Test

class MarqueeMotionTests {
    @Test fun lastVerticalLineContinuesUpInsteadOfResettingAsSoonAsItBecomesVisible() {
        val content=300f;val viewport=50f
        val period=MarqueeMotion.period(content,viewport,15f)
        val next=MarqueeMotion.advance(content-viewport,2f,period)
        assertEquals(252f,next,0.001f)
        assertTrue(next<content) // the bottom line still has the whole viewport to travel
    }
    @Test fun repeatedCopyAndFirstCopyHaveTheSamePositionAcrossTheSeamOnEitherAxis() {
        for((content,viewport,gap) in listOf(Triple(300f,50f,15f),Triple(900f,350f,64f))) {
            val period=MarqueeMotion.period(content,viewport,gap)
            val before=period-0.1f
            val repeatedBefore=-before+period
            val after=MarqueeMotion.advance(before,0.2f,period)
            assertEquals(0.2f,repeatedBefore-(-after),0.001f)
        }
    }
    @Test fun shortHorizontalTextEntersFromTheRightAtTheConfiguredSpeed() {
        val period=MarqueeMotion.period(40f,300f,64f)
        val offset=MarqueeMotion.advance(-300f,10f,period)
        assertEquals(290f,-offset,0.001f)
        assertTrue(period>300f)
    }
    @Test fun scrollingSpeedIsIndependentOfFrameRateIncludingTheWrap() {
        val period=MarqueeMotion.period(300f,50f,15f)
        var a=period-8f;var b=a
        repeat(60) {a=MarqueeMotion.advance(a,15f/60f,period)}
        repeat(30) {b=MarqueeMotion.advance(b,15f/30f,period)}
        assertEquals(a,b,0.001f)
    }
    @Test fun newStreamingTailWaitsIfItWouldMoveTheVisibleRepeatedBeginning() {
        assertFalse(MarqueeMotion.appendWouldMoveVisibleRepeat(100f,300f,50f))
        assertTrue(MarqueeMotion.appendWouldMoveVisibleRepeat(290f,300f,50f))
    }
}
