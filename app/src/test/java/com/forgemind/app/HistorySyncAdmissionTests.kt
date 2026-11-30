package com.forgemind.app

import com.forgemind.app.data.sync.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class HistorySyncAdmissionTests {
    @Test fun changingSelectionWaitsForNonCancellableNativeCleanup()=runBlocking<Unit> {withTimeout(5000) {
        val gate=HistorySyncAdmission();val cleanup=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        var closed=false;var changed=false
        val run=launch(start=CoroutineStart.UNDISPATCHED){gate.run {
            try{awaitCancellation()}finally{withContext(NonCancellable){cleanup.complete(Unit);release.await();closed=true}}
        }}
        val change=launch(start=CoroutineStart.UNDISPATCHED){gate.change{assertTrue(closed);changed=true}}
        cleanup.await();assertFalse(changed);assertFalse(change.isCompleted)
        release.complete(Unit);run.join();change.join();assertTrue(changed)
    }}
    @Test fun newRunCannotEnterTheCancelJoinAndChangeGap()=runBlocking<Unit> {withTimeout(5000) {
        val gate=HistorySyncAdmission();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val change=launch(start=CoroutineStart.UNDISPATCHED){gate.change{entered.complete(Unit);release.await()}}
        entered.await()
        try{gate.run{fail("Run entered during configuration mutation")};fail()}catch(_:HistorySyncBusy){}
        release.complete(Unit);change.join();assertEquals("ready",gate.run{"ready"})
    }}
    @Test fun latestQueuedChangeWinsWithoutExecutingTheSupersededForm()=runBlocking<Unit> {withTimeout(5000) {
        val gate=HistorySyncAdmission();val cleanup=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        var oldForm=false;var latestForm=false
        val run=launch(start=CoroutineStart.UNDISPATCHED){gate.run {
            try{awaitCancellation()}finally{withContext(NonCancellable){cleanup.complete(Unit);release.await()}}
        }}
        val first=launch(start=CoroutineStart.UNDISPATCHED){gate.change{oldForm=true}}
        cleanup.await()
        val last=launch(start=CoroutineStart.UNDISPATCHED){gate.change{latestForm=true}}
        release.complete(Unit);run.join();first.join();last.join()
        assertFalse(oldForm);assertTrue(latestForm);assertEquals(1,gate.run{1})
    }}
    @Test fun cancelledSettingsCallerDoesNotReleaseAStillCleaningRun()=runBlocking<Unit> {withTimeout(5000) {
        val gate=HistorySyncAdmission();val cleanup=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        var changed=false
        val run=launch(start=CoroutineStart.UNDISPATCHED){gate.run {
            try{awaitCancellation()}finally{withContext(NonCancellable){cleanup.complete(Unit);release.await()}}
        }}
        val change=launch(start=CoroutineStart.UNDISPATCHED){gate.change{changed=true}}
        cleanup.await();change.cancelAndJoin()
        try{gate.run{fail()};fail()}catch(_:HistorySyncBusy){}
        assertFalse(changed);release.complete(Unit);run.join();assertEquals("safe",gate.run{"safe"})
    }}
    @Test fun cancellationJoinsDescendantsAfterTheRunBodyAlreadyReturned()=runBlocking<Unit> {withTimeout(5000) {
        val gate=HistorySyncAdmission();val childStarted=CompletableDeferred<Unit>()
        val cleanup=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var changed=false
        val run=launch(start=CoroutineStart.UNDISPATCHED){gate.run {coroutineScope {
            launch(start=CoroutineStart.UNDISPATCHED) {
                childStarted.complete(Unit)
                try{awaitCancellation()}finally{withContext(NonCancellable){cleanup.complete(Unit);release.await()}}
            }
        }}}
        childStarted.await();val change=launch(start=CoroutineStart.UNDISPATCHED){gate.change{changed=true}}
        cleanup.await();assertFalse(changed);release.complete(Unit);run.join();change.join();assertTrue(changed)
    }}
    @Test fun aRunCannotJoinItselfThroughAnInheritedChildContext()=runBlocking<Unit> {withTimeout(5000) {
        val gate=HistorySyncAdmission()
        gate.run {ticket->withContext(Dispatchers.Default) {
            try{gate.change{fail()};fail()}catch(_:IllegalStateException){}
            gate.requireCurrent(ticket)
        }}
        assertEquals("usable",gate.run{"usable"})
    }}
    @Test fun synchronousRecoveryInvalidationRejectsAnOldTicketEvenInsideNonCancellableCode()=runBlocking<Unit> {withTimeout(5000) {
        val gate=HistorySyncAdmission();val entered=CompletableDeferred<Unit>();val finish=CompletableDeferred<Unit>()
        var rejected=false
        val run=launch(start=CoroutineStart.UNDISPATCHED){gate.run {ticket->withContext(NonCancellable) {
            entered.complete(Unit);finish.await()
            try{gate.requireCurrent(ticket);fail()}catch(_:HistorySyncSuperseded){rejected=true}
        }}}
        entered.await();gate.invalidate();finish.complete(Unit);run.join();assertTrue(rejected)
        assertEquals("new",gate.run{"new"})
    }}
    @Test fun concurrentManualAndPeriodicRequestsDoNotCreateTwoWriters()=runBlocking<Unit> {withTimeout(5000) {
        val gate=HistorySyncAdmission();val entered=CompletableDeferred<Unit>();val finish=CompletableDeferred<Unit>();var writes=0
        val run=launch(start=CoroutineStart.UNDISPATCHED){gate.run{writes++;entered.complete(Unit);finish.await()}}
        entered.await()
        try{gate.run{writes++};fail()}catch(_:HistorySyncBusy){}
        assertEquals(1,writes);finish.complete(Unit);run.join();gate.run{writes++};assertEquals(2,writes)
    }}
    @Test fun failingMutationReopensAdmissionWithoutReusingOldTickets()=runBlocking<Unit> {withTimeout(5000) {
        val gate=HistorySyncAdmission();var old=0L
        gate.run{old=it}
        try{gate.change<Unit>{throw IllegalArgumentException("Synthetic invalid settings")};fail()}catch(_:IllegalArgumentException){}
        gate.run{ticket->assertNotEquals(old,ticket);gate.requireCurrent(ticket)}
    }}
}
