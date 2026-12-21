package com.forgemind.app

import com.forgemind.app.voice.PcmPipePump
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class PcmPipePumpTests {
    @Test fun `partial writes deliver the exact PCM bytes in order`() {
        val bytes=ByteArray(4096) { (it%251).toByte() }; val out=ByteArrayOutputStream()
        assertTrue(PcmPipePump.writeFrame(bytes,bytes.size,{ b,o,n -> val c=minOf(13,n);out.write(b,o,c);c },{false},{Long.MAX_VALUE}))
        assertArrayEquals(bytes,out.toByteArray())
    }
    @Test fun `temporary backpressure retries only the unwritten bytes`() {
        var now=0L;var calls=0;val out=ByteArrayOutputStream();val bytes=byteArrayOf(1,2,3,4)
        assertTrue(PcmPipePump.writeFrame(bytes,4,{b,o,_ -> calls++;if(calls%2==1) 0 else {out.write(b[o].toInt());1} },
            {false},{Long.MAX_VALUE},{now},{now+=10}))
        assertArrayEquals(bytes,out.toByteArray());assertEquals(40L,now)
    }
    @Test fun `cancellation interrupts a full pipe promptly`() {
        var now=0L
        assertFalse(PcmPipePump.writeFrame(byteArrayOf(1),1,{_,_,_->0},{now>=20},{Long.MAX_VALUE},{now},{now+=10}))
        assertEquals(20L,now)
    }
    @Test fun `stop bounds draining even when the recognizer no longer reads`() {
        var now=0L
        assertFalse(PcmPipePump.writeFrame(byteArrayOf(1),1,{_,_,_->0},{false},{750L},{now},{now+=10}))
        assertEquals(750L,now)
    }
    @Test fun `an unresponsive receiver fails instead of blocking forever`() {
        var now=0L
        try { PcmPipePump.writeFrame(byteArrayOf(1),1,{_,_,_->0},{false},{Long.MAX_VALUE},{now},{now+=10});fail("Expected timeout") }
        catch(expected:IOException){assertEquals(4000L,now)}
    }
    @Test fun `stop still flushes a ready final frame without dropping its tail`() {
        val bytes=byteArrayOf(1,2,3,4);val out=ByteArrayOutputStream();var now=0L
        assertTrue(PcmPipePump.writeFrame(bytes,4,{ b,o,_ -> out.write(b[o].toInt());now+=10;1 },{false},{750L},{now},{now+=10}))
        assertArrayEquals(bytes,out.toByteArray())
    }
    @Test(expected=IOException::class) fun `invalid native writer results are rejected`() {
        PcmPipePump.writeFrame(byteArrayOf(1),1,{_,_,_->2},{false},{Long.MAX_VALUE})
    }
}
