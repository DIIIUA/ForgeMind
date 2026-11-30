package com.forgemind.app

import com.forgemind.app.data.config.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ConfigurationWriteGateTests {
    @Test fun freezeDrainsAnAdmittedWriterAndItsNestedCompensationAcrossDispatchers()=runBlocking {
        val gate=ConfigurationWriteGate();val admitted=CompletableDeferred<Unit>();val finish=CompletableDeferred<Unit>()
        var compensated=false
        val writer=launch(Dispatchers.Default){gate.write{admitted.complete(Unit);finish.await();withContext(Dispatchers.IO){gate.write{gate.writeNow{compensated=true}}}}}
        admitted.await();val frozen=async{gate.freeze("operation")};yield();assertFalse(frozen.isCompleted)
        finish.complete(Unit);withTimeout(5000){writer.join();frozen.await()};assertTrue(compensated);assertTrue(gate.frozen)
        gate.release("operation")
    }
    @Test fun ordinaryAsyncWritersWaitButOwnerWritesAreAllowedAcrossDispatchers()=runBlocking {
        val gate=ConfigurationWriteGate();gate.freeze("operation");var ordinary=false;var owned=false
        val next=launch{gate.write{ordinary=true}};yield();assertFalse(ordinary)
        gate.owned("operation"){withContext(Dispatchers.IO){gate.write{gate.writeNow{owned=true}}}}
        assertTrue(owned);assertFalse(ordinary);gate.release("operation");next.join();assertTrue(ordinary)
    }
    @Test fun synchronousUnownedMutationFailsWithoutExecutingItsBody()=runBlocking {
        val gate=ConfigurationWriteGate();gate.freeze("operation");var written=false
        assertThrows(ConfigurationWriteBlocked::class.java){gate.writeNow{written=true}};assertFalse(written)
        gate.release("operation");gate.writeNow{written=true};assertTrue(written)
    }
    @Test fun failedOwnerActionDoesNotReopenTheGate()=runBlocking {
        val gate=ConfigurationWriteGate();gate.freeze("operation")
        try{gate.owned("operation"){error("synthetic failure")}}catch(_:IllegalStateException){}
        assertTrue(gate.frozen);gate.owned("operation"){gate.writeNow{}};gate.release("operation")
    }
    @Test fun cancellationOfQueuedWriterDoesNotExecuteItLater()=runBlocking {
        val gate=ConfigurationWriteGate();gate.freeze("operation");var written=false
        val writer=launch{gate.write{written=true}};yield();writer.cancelAndJoin();gate.release("operation");assertFalse(written)
    }
    @Test fun cancellationDuringDrainReopensANewUnpublishedFreeze()=runBlocking {
        val gate=ConfigurationWriteGate();val admitted=CompletableDeferred<Unit>();val finish=CompletableDeferred<Unit>()
        val writer=launch{gate.write{admitted.complete(Unit);finish.await()}};admitted.await()
        val freezing=launch{gate.freeze("operation")};yield();assertTrue(gate.frozen)
        freezing.cancelAndJoin();assertFalse(gate.frozen);finish.complete(Unit);writer.join();gate.write{}
    }
    @Test fun anotherOperationCannotStealAnUnfinishedRecovery()=runBlocking {
        val gate=ConfigurationWriteGate();gate.freeze("one")
        try{gate.freeze("two");fail()}catch(_:IllegalStateException){}
        gate.owned("one"){gate.writeNow{}};gate.release("one")
    }
    @Test fun aSharedWriterCannotWaitOnItsOwnLeaseOrLeaveAFrozenGate()=runBlocking<Unit> {withTimeout(5000) {
        val gate=ConfigurationWriteGate();var continued=false
        gate.write {
            val error=try{gate.freeze("exclusive");error("Expected rejection")}catch(error:IllegalStateException){error}
            assertTrue(error.message.orEmpty().contains("shared configuration write"));assertFalse(gate.frozen)
            gate.writeNow{continued=true}
        }
        assertTrue(continued);gate.freeze("later");gate.release("later")
    }}
    @Test fun anInheritedSharedLeaseCannotUpgradeAfterADispatcherChange()=runBlocking<Unit> {withTimeout(5000) {
        val gate=ConfigurationWriteGate()
        gate.write {coroutineScope {launch(Dispatchers.IO) {
            val error=try{gate.freeze("child");error("Expected rejection")}catch(error:IllegalStateException){error}
            assertTrue(error.message.orEmpty().contains("shared configuration write"));assertFalse(gate.frozen)
        }}}
        gate.freeze("next");gate.owned("next"){gate.writeNow{}};gate.release("next")
    }}
    @Test fun anExclusiveOwnerCanReenterItsOwnFreezeWithoutCreatingASharedLease()=runBlocking<Unit> {withTimeout(5000) {
        val gate=ConfigurationWriteGate();gate.freeze("owner")
        gate.owned("owner"){withContext(Dispatchers.IO){gate.freeze("owner");gate.requireOwnership()}}
        gate.release("owner");assertFalse(gate.frozen)
    }}
}
