package com.forgemind.app

import com.forgemind.app.agent.*
import com.forgemind.app.agent.codemode.*
import com.forgemind.app.data.model.PendingApproval
import com.forgemind.app.data.history.ActionJournalSql
import com.forgemind.app.scheduling.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class ApprovalLifecycleTests {
    private data class Decision(val state:String,val approved:Boolean=false)
    private fun pending(id:String="approval-1",session:String="s",time:Long=0) = PendingApproval(id,"knowledge_manage","review","",
        sessionId=session,argumentsJson="""{"action":"index","path":"PRIVATE_TEST_PATH","prompt":"PRIVATE_TEST_TEXT","headers":{"Authorization":"TEST_ONLY_AUTH"},"api_key":"TEST_ONLY_KEY","expected_revision":4}""",requestedAtMs=time)

    @Test fun `ordinary expiry closes the live request and a late approval cannot dispatch`() = runTest {
        val events=mutableListOf<String>();val queue=ApprovalLifecycle<Decision>(Any(),100,{testScheduler.currentTime}) {_,state->events+=state}
        val waiter=CompletableDeferred<Decision>();val p=queue.register(pending(),waiter);var mutations=0
        val job=async {val d=queue.await(p,{waiter.await()},{Decision("expired")},{it.state});if(d.approved)mutations++;d}
        runCurrent();assertEquals(100L,p.expiresAtMs);assertEquals(1,queue.pending.value.size)
        advanceTimeBy(101);runCurrent()
        assertEquals("expired",job.await().state);assertTrue(queue.pending.value.isEmpty());assertTrue(queue.waiters.isEmpty())
        assertFalse(waiter.complete(Decision("approved",true)));assertEquals(0,mutations)
        assertEquals(listOf("requested","expired"),events)
    }
    @Test fun `instant owner decision remains journalled even before awaiting begins`() = runTest {
        val events=mutableListOf<String>();val queue=ApprovalLifecycle<Decision>(Any(),100,{testScheduler.currentTime}) {_,state->events+=state}
        val waiter=CompletableDeferred<Decision>();val p=queue.register(pending(),waiter)
        assertTrue(queue.complete(p.id,{Decision("expired")}) {Decision("approved",true)})
        val d=queue.await(p,{waiter.await()},{Decision("expired")},{it.state})
        assertTrue(d.approved);assertEquals(listOf("requested","approved"),events);assertTrue(queue.pending.value.isEmpty())
    }
    @Test fun `a delayed timeout dispatcher cannot accept an owner decision after the absolute deadline`() = runTest {
        var now=0L;var mutations=0
        val events=mutableListOf<String>();val queue=ApprovalLifecycle<Decision>(Any(),100,{now}) {_,state->events+=state}
        val waiter=CompletableDeferred<Decision>();val p=queue.register(pending(),waiter)
        now=100 // No await/timeout coroutine has run yet.
        assertTrue(queue.complete(p.id,{Decision("expired")}) {mutations++;Decision("approved",true)})
        val d=queue.await(p,{waiter.await()},{Decision("expired")},{it.state})
        assertFalse(d.approved);assertEquals(0,mutations);assertEquals(listOf("requested","expired"),events)
        assertFalse(queue.complete(p.id,{Decision("expired")}) {mutations++;Decision("approved",true)})
        assertTrue(queue.pending.value.isEmpty())
    }
    @Test fun `Code Mode retains its existing cumulative approval timer without a second short timer`() = runTest {
        val events=mutableListOf<String>();val queue=ApprovalLifecycle<Decision>(Any(),5,{testScheduler.currentTime}) {_,state->events+=state}
        val tracker=CodeModeApprovalTracker(1000) {testScheduler.currentTime}
        val waiter=CompletableDeferred<Decision>();val done=CompletableDeferred<Decision>()
        val owner=launch(tracker) {
            val p=queue.register(pending(),waiter)
            try {done.complete(queue.await(p,{waiter.await()},{Decision("expired")},{it.state}))}
            catch(e:CancellationException) {done.cancel(e)}
        }
        runCurrent()
        val budget=async(tracker) {tracker.awaitWithSeparateBudgets(done,100,tickMs=10)}
        runCurrent();advanceTimeBy(50);runCurrent()
        assertFalse(budget.isCompleted);assertEquals(1000L,queue.pending.value.single().expiresAtMs)
        advanceTimeBy(1000);runCurrent()
        assertTrue(runCatching {budget.await()}.exceptionOrNull() is CancellationException)
        owner.join();assertTrue(queue.pending.value.isEmpty());assertTrue(queue.waiters.isEmpty())
        assertFalse(waiter.complete(Decision("approved",true)));assertEquals(listOf("requested","expired"),events)
    }
    @Test fun `cancelled owner task removes its approval and records cancellation`() = runTest {
        val events=mutableListOf<String>();val queue=ApprovalLifecycle<Decision>(Any(),100,{testScheduler.currentTime}) {_,state->events+=state}
        val waiter=CompletableDeferred<Decision>();val p=queue.register(pending(),waiter)
        val job=launch {queue.await(p,{waiter.await()},{Decision("expired")},{it.state})}
        runCurrent();job.cancelAndJoin()
        assertTrue(queue.pending.value.isEmpty());assertNull(queue.waiters.remove(p.id))
        assertEquals(listOf("requested","cancelled"),events)
    }
    @Test fun `pending metadata and persistent approval events never include reviewed content or credentials`() {
        val p=pending(time=900).copy(expiresAtMs=1100)
        val snapshot=ApprovalDiagnostics.snapshot(p,"knowledge_manage",1000)
        assertEquals("WAITING_OWNER",snapshot["state"]!!.jsonPrimitive.content)
        assertEquals(100L,snapshot["remaining_ms"]!!.jsonPrimitive.long)
        assertEquals(100L,snapshot["wait_ms"]!!.jsonPrimitive.long)
        assertFalse(snapshot["mutation_started"]!!.jsonPrimitive.boolean);assertFalse(snapshot["retry_safe"]!!.jsonPrimitive.boolean)
        assertEquals(4,snapshot["arguments"]!!.jsonObject["expected_revision"]!!.jsonPrimitive.int)
        val dir=Files.createTempDirectory("fm-approval-audit").toFile()
        try {
            val store=CodeModeAuditStore(dir)
            store.append(ApprovalDiagnostics.event(p,"knowledge_manage","requested",900))
            store.append(ApprovalDiagnostics.event(p,"knowledge_manage","approved",1000))
            val saved=dir.walkTopDown().filter {it.isFile}.joinToString {it.readText()}
            for(secret in listOf("PRIVATE_TEST_PATH","PRIVATE_TEST_TEXT","TEST_ONLY_AUTH","TEST_ONLY_KEY")) {
                assertFalse(snapshot.toString().contains(secret));assertFalse(saved.contains(secret))
            }
            val page=store.queryPage("s",category="approval",limit=1)
            assertEquals("approved",page.events.single().approvalStatus);assertTrue(page.hasMore)
            val older=store.queryPage("s",category="approval",limit=1,beforeChildId=page.events.single().id)
            assertEquals("requested",older.events.single().approvalStatus);assertFalse(older.hasMore)
            assertTrue(store.queryPage("other",category="approval").events.isEmpty())
            assertTrue(store.queryPage("s",includeApprovals=false).events.isEmpty())
            assertTrue("approval" in ActionJournalSql.categories)
        } finally {dir.deleteRecursively()}
    }
    @Test fun `all existing schedule mutations require the exact reviewed revision`() {
        val task=ScheduledPrompt("task","s","Test","Synthetic",dateTime="2050-01-01T10:00:00Z",enabled=false,revision=4)
        for(action in listOf("update","pause","enable","delete","run_now")) {
            fun args(rev:Long?)=buildJsonObject {put("action",action);put("id",task.id);rev?.let {put("expected_revision",it)}}
            assertEquals("INVALID_ARGUMENTS",ScheduleToolPolicy.validate(args(null),listOf(task))!!.code)
            val wrong=ScheduleToolPolicy.validate(args(99),listOf(task))!!
            assertEquals("SCHEDULE_REVISION_CONFLICT",wrong.code);assertEquals(4L,wrong.currentRevision)
            assertNull(ScheduleToolPolicy.validate(args(4),listOf(task)))
        }
        val create=Json.parseToJsonElement("""{"action":"create","id":"task","name":"Bad","prompt":"No overwrite","date_time":"2050-01-01T10:00:00Z"}""").jsonObject
        assertEquals("INVALID_ARGUMENTS",ScheduleToolPolicy.validate(create,listOf(task))!!.code)
    }
}
