package com.forgemind.app

import com.forgemind.app.voice.realtime.VoiceCaptureReadGate
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class VoiceCaptureReadGateTests {
    @Test fun `stopped recorder admits no read even while resume is starting`() {
        val gate = VoiceCaptureReadGate()
        val oldRead = gate.beginRead()!!
        gate.pause { assertNull(gate.beginRead()) }
        val starting = CountDownLatch(1)
        val allowStart = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val resumed = worker.submit<Boolean> {
                gate.resume {
                    starting.countDown()
                    check(allowStart.await(3, TimeUnit.SECONDS))
                }
            }
            assertTrue(starting.await(3, TimeUnit.SECONDS))
            // Deterministically hold the exact interval where the old implementation unmuted early.
            assertNull(gate.beginRead())
            assertFalse(gate.accepts(oldRead))
            allowStart.countDown()
            assertTrue(resumed.get(3, TimeUnit.SECONDS))
            assertTrue(gate.accepts(gate.beginRead()!!))
        } finally { allowStart.countDown(); worker.shutdownNow() }
    }

    @Test fun `native read returning an error after restart is stale and discarded`() {
        val gate = VoiceCaptureReadGate()
        val inFlightRead = gate.beginRead()!!
        gate.pause { }
        gate.resume { }
        assertFalse(gate.accepts(inFlightRead))
        val currentRead = gate.beginRead()!!
        assertTrue(gate.accepts(currentRead))
        gate.pause { }
        gate.resume { }
        assertFalse(gate.accepts(currentRead))
    }

    @Test fun `failed restart stays paused and can be retried explicitly`() {
        val gate = VoiceCaptureReadGate()
        gate.pause { }
        assertThrows(IllegalStateException::class.java) { gate.resume { error("capture_start_failed") } }
        assertNull(gate.beginRead())
        assertTrue(gate.resume { })
        assertTrue(gate.accepts(gate.beginRead()!!))
    }

    @Test fun `closed capture never restarts or accepts an earlier read`() {
        val gate = VoiceCaptureReadGate()
        val inFlightRead = gate.beginRead()!!
        gate.close()
        assertFalse(gate.resume { fail("closed recorder must not start") })
        gate.pause { fail("closed recorder must not stop twice") }
        assertNull(gate.beginRead())
        assertFalse(gate.accepts(inFlightRead))
    }
}
