package com.forgemind.app

import com.forgemind.app.web.BrowserScreenshotPixels
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class BrowserScreenshotPixelsTests {
    @Test fun `padded rows and a source offset produce only viewport pixels without advancing input`() {
        val input=ByteBuffer.wrap(ByteArray(23) {it.toByte()});input.position(3)
        val packed=BrowserScreenshotPixels.packedRgba(input,2,2,12,4)
        val actual=ByteArray(packed.remaining());packed.get(actual)
        assertArrayEquals(((3..10)+(15..22)).map {it.toByte()}.toByteArray(),actual)
        assertEquals(3,input.position())
    }
    @Test fun `pixel padding is excluded as well as row padding`() {
        val input=ByteBuffer.wrap(ByteArray(28) {it.toByte()})
        val packed=BrowserScreenshotPixels.packedRgba(input,2,2,16,8)
        val actual=ByteArray(packed.remaining());packed.get(actual)
        assertArrayEquals(((0..3)+(8..11)+(16..19)+(24..27)).map {it.toByte()}.toByteArray(),actual)
    }
    @Test fun `invalid or short image planes are rejected before a bitmap allocation`() {
        for((row,pixel) in listOf(8 to 4,12 to 3,4 to 4)) {
            assertTrue(runCatching {BrowserScreenshotPixels.packedRgba(ByteBuffer.allocate(15),2,2,row,pixel)}.isFailure)
        }
    }
    @Test fun `capture dimensions preserve aspect ratio and bound large view memory`() {
        assertEquals(BrowserScreenshotPixels.Size(1080,1920),BrowserScreenshotPixels.viewport(0,0))
        for((w,h) in listOf(8000 to 6000,Int.MAX_VALUE to 1,1 to Int.MAX_VALUE,2000 to 3000)) {
            val size=BrowserScreenshotPixels.viewport(w,h)
            assertTrue(size.width in 1..4096 && size.height in 1..4096)
            assertTrue(size.width.toLong()*size.height<=4_194_304)
            if(w<10000 && h<10000)assertEquals(w.toDouble()/h,size.width.toDouble()/size.height,0.002)
        }
    }
}
