package com.forgemind.app

import com.forgemind.app.data.recovery.PreservedDatabaseBlockedException
import com.forgemind.app.data.recovery.preservingRoomQueryContext
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

class RoomRecoveryCoroutineTests {
    @Test fun deniedBackgroundNotificationDoesNotStopOtherRoomWork() = runBlocking {
        val parent = SupervisorJob()
        val unexpected = AtomicReference<Throwable?>()
        val scope = CoroutineScope(parent + preservingRoomQueryContext { _, failure -> unexpected.set(failure) })
        try {
            scope.launch { throw PreservedDatabaseBlockedException() }.join()
            assertNull(unexpected.get())
            assertTrue(parent.isActive)
            assertEquals("subsequent work", scope.async { "subsequent work" }.await())
        } finally { parent.cancelAndJoin() }
    }

    @Test fun unrelatedBackgroundFailureStillReachesTheUncaughtHandler() = runBlocking {
        val parent = SupervisorJob()
        val seen = AtomicReference<Throwable?>()
        val failure = IllegalStateException("Synthetic unexpected database failure")
        val scope = CoroutineScope(parent + preservingRoomQueryContext { _, error -> seen.set(error) })
        try {
            scope.launch { throw failure }.join()
            assertSame(failure, seen.get())
        } finally { parent.cancelAndJoin() }
    }

    @Test fun awaitedDeniedReadStillFailsForItsCaller() = runBlocking {
        val parent = SupervisorJob()
        val unexpected = AtomicReference<Throwable?>()
        val failure = PreservedDatabaseBlockedException()
        val scope = CoroutineScope(parent + preservingRoomQueryContext { _, error -> unexpected.set(error) })
        try {
            val read = scope.async { throw failure }
            try { read.await(); fail("Blocked read was accepted") }
            catch (error: PreservedDatabaseBlockedException) { assertEquals(failure.message, error.message) }
            assertNull(unexpected.get())
            assertTrue(parent.isActive)
        } finally { parent.cancelAndJoin() }
    }
}
