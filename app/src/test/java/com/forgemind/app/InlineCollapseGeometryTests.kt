package com.forgemind.app

import com.forgemind.app.ui.components.InlineCollapseGeometry
import org.junit.Assert.*
import org.junit.Test

class InlineCollapseGeometryTests {
    @Test fun `arrow follows the clipped viewport instead of the offscreen block heading`() {
        assertEquals(624,InlineCollapseGeometry.offset(-500f,120f,600f,1800,36,4))
        assertEquals(924,InlineCollapseGeometry.offset(-800f,120f,600f,1800,36,4))
        assertNull(InlineCollapseGeometry.offset(120f,120f,600f,1800,36,4))
    }
    @Test fun `arrow fits the remaining block and disappears outside the visible area`() {
        assertEquals(404,InlineCollapseGeometry.offset(-400f,0f,40f,440,36,4))
        assertNull(InlineCollapseGeometry.offset(-430f,0f,10f,440,36,4))
        assertNull(InlineCollapseGeometry.offset(-500f,0f,0f,440,36,4))
        assertNull(InlineCollapseGeometry.offset(Float.NaN,0f,600f,1800,36,4))
    }
    @Test fun `a partially clipped header is pinned immediately using its measured height`() {
        assertEquals(9,InlineCollapseGeometry.offset(-5f,0f,600f,1800,112,4))
        assertEquals(500,InlineCollapseGeometry.offset(-500f,0f,112f,1800,112,12))
        assertNull(InlineCollapseGeometry.offset(-500f,0f,111f,1800,112,4))
    }
    @Test fun `inset never pushes the arrow below the visible viewport`() {
        assertEquals(400,InlineCollapseGeometry.offset(-400f,0f,36f,1000,36,4))
        assertEquals(401,InlineCollapseGeometry.offset(-400f,0f,37f,1000,36,4))
        assertEquals(404,InlineCollapseGeometry.offset(-400f,0f,40f,1000,36,20))
    }
}
