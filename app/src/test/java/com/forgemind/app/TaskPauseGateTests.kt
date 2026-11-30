package com.forgemind.app

import com.forgemind.app.agent.tasks.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TaskPauseGateTests {
    @Test fun twoParticipantsWaitForTheSameOwnerResume() = runTest {
        val gate=TaskPauseGate("run");gate.request()
        val first=async { gate.boundary({},{});"first" }
        val second=async { gate.boundary({},{});"second" }
        runCurrent()
        assertEquals(TaskPauseState.PAUSED,gate.state.value)
        assertFalse(first.isCompleted);assertFalse(second.isCompleted)
        gate.resume()
        assertEquals(listOf("first","second"),listOf(first.await(),second.await()))
    }
    @Test fun cancellingOneParticipantCannotResumeAnother() = runTest {
        val gate=TaskPauseGate("run");gate.request()
        val first=launch { gate.boundary({},{}) }
        val second=async { gate.boundary({},{});true }
        runCurrent();first.cancelAndJoin();runCurrent()
        assertFalse(second.isCompleted);assertEquals(TaskPauseState.PAUSED,gate.state.value)
        gate.resume();assertTrue(second.await())
    }
    @Test fun participantArrivingAfterPausedCannotStartANewStep() = runTest {
        val gate=TaskPauseGate("run");gate.request()
        val first=launch { gate.boundary({},{}) };runCurrent()
        val late=async { gate.boundary({},{});true };runCurrent()
        assertFalse(late.isCompleted)
        gate.resume();first.join();assertTrue(late.await())
    }
    @Test fun approvalAlreadyPausedIsSkippedWithoutWaitingForAnotherRequest() = runTest {
        val gate=TaskPauseGate("run");gate.request()
        val parked=launch { gate.boundary({},{}) };runCurrent()
        assertTrue(gate.shouldSkipPendingTool())
        assertEquals("skipped",gate.awaitDecisionOrPause(CompletableDeferred<String>()) { "skipped" })
        gate.resume();parked.join()
    }
}
