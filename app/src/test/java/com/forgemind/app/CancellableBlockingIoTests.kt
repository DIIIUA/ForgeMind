package com.forgemind.app

import com.forgemind.app.bridge.cancellableBlockingIo
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class CancellableBlockingIoTests {
    @Test fun successfulIoReturnsItsValueWithoutCancellingTheResource() = runBlocking {
        var cleaned = false
        assertEquals(42, cancellableBlockingIo({ cleaned = true }) { 42 })
        assertFalse(cleaned)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun deadlineClosesAndInterruptsBlockingIo() = runTest {
        val cleaned = AtomicBoolean()
        val entered = CountDownLatch(1)
        val exited = CountDownLatch(1)
        val result = async {
            withTimeoutOrNull(100) {
                cancellableBlockingIo({ cleaned.set(true) }) {
                    try { entered.countDown();Thread.sleep(10_000); "unexpected" }
                    finally { exited.countDown() }
                }
            }
        }
        // Keep the virtual deadline paused until the actual blocking worker is running.
        // A real 100ms startup race could cancel before operation() ever entered its finally.
        runCurrent()
        assertTrue("Blocking worker did not start",entered.await(5,TimeUnit.SECONDS))
        advanceTimeBy(101)
        runCurrent()
        assertNull(result.await())
        assertTrue(cleaned.get())
        assertTrue("Blocking worker did not exit",exited.await(5,TimeUnit.SECONDS))
    }

    @Test fun ioFailureIsReturnedWithoutRetryingTheOperation() = runBlocking {
        var attempts = 0
        val error = runCatching { cancellableBlockingIo({}) { attempts++; error("connection lost") } }.exceptionOrNull()
        assertEquals("connection lost", error?.message)
        assertEquals(1, attempts)
    }
}
