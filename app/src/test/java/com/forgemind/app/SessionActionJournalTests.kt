package com.forgemind.app

import com.forgemind.app.agent.tasks.*
import com.forgemind.app.data.history.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SessionActionJournalTests {
    @Test fun snapshotsCannotMakeAuditContinuationSkipUndisplayedToolResults() {
        val rows=(1..4).map {ActionJournalRow("a","m$it",it,10,"file_read",false)}.reversed()
        val page=ActionJournalPage("a",rows,null)
        val tools=rows.map {ActionAuditEntry(it.createdAt,it.orderIndex,it.messageId,"tool",it.messageId)}
        val snaps=(1..5).map {ActionAuditEntry(20,Int.MAX_VALUE,"snap$it","snapshot",null)}
        val first=ActionAuditPaging.merge(page,tools+snaps,3)
        assertTrue(first.hasMoreTools);assertNull(first.nextBeforeId)
        val second=ActionAuditPaging.merge(page,tools,3)
        assertEquals(listOf("m2","m3","m4"),second.rows.map {it.messageId})
        assertEquals("m2",second.nextBeforeId)
        val last=ActionAuditPaging.merge(ActionJournalPage("a",rows.takeLast(1),null),tools.filter {it.messageId=="m1"},3)
        assertFalse(last.hasMoreTools)
    }
    @Test fun auditCannotMixAnotherPagesToolResultsWithMatchingTimestamps() {
        val own=ActionJournalPage("a",listOf(ActionJournalRow("a","m1",1,10,"file_read",false)),null)
        assertTrue(runCatching {ActionAuditPaging.merge(own,listOf(ActionAuditEntry(10,1,"foreign","", "foreign")),30)}.isFailure)
    }
    private class Store:ActionJournalStore {
        var calls=0
        var received:List<Any?> = emptyList()
        var page=ActionJournalPage("a",listOf(ActionJournalRow("a","m",7,10,"file_read",false)),"m")
        var text=""
        var resultOwner="a"
        var failure:Exception?=null
        override suspend fun page(sessionId:String,beforeId:String?,limit:Int,onlyErrors:Boolean,category:String):ActionJournalPage {
            calls++;received=listOf(sessionId,beforeId,limit,onlyErrors,category);failure?.let {throw it};return page
        }
        override suspend fun result(sessionId:String,messageId:String)=ActionJournalResult(page.rows.first().copy(sessionId=resultOwner),text)
        override suspend fun preview(sessionId:String,messageId:String)="preview"
    }
    @Test fun delayedTaskDataCannotShowAnotherChatsPlanOrCreateAnImplicitTask() {
        val active=TaskPlanState(planningEnabled=true,plan=PlanDefinition("private task"))
        val old=OwnedTaskPlan("a",active)
        assertNull(old.forSession("b"))
        assertSame(active,old.forSession("a"))
        assertFalse(OwnedTaskPlan("b",TaskPlanState()).forSession("b")!!.planningEnabled)
    }
    @Test fun journalReadsKeepExplicitOwnerCursorFilterAndBoundedPageSize()=runBlocking {
        val store=Store();val journal=SessionActionJournal(store)
        journal.page("a","older",10000,true,"commands")
        assertEquals(listOf("a","older",100,true,"commands"),store.received)
        journal.page("a",null,0)
        assertEquals(listOf("a",null,1,false,"all"),store.received)
    }
    @Test fun foreignOrMixedOwnerPagesAreRejectedRatherThanShownAsAnEmptyChat()=runBlocking {
        val store=Store();val journal=SessionActionJournal(store)
        store.page=store.page.copy(sessionId="b")
        assertTrue(runCatching {journal.page("a")}.isFailure)
        store.page=store.page.copy(sessionId="a",rows=listOf(store.page.rows.first().copy(sessionId="b")))
        assertTrue(runCatching {journal.page("a")}.isFailure)
    }
    @Test fun invalidOwnerAndCursorDoNotFallBackToSomeOtherChat()=runBlocking {
        val store=Store();val journal=SessionActionJournal(store)
        for(operation in listOf<suspend ()->Unit>({journal.page("")},{journal.page("a","")},{journal.page("a",category="unknown")})) {
            assertTrue(runCatching {operation()}.isFailure)
        }
        assertEquals(0,store.calls)
    }
    @Test fun storageFailureRemainsAnErrorAndCanBeRetriedWithoutDeletingEntries()=runBlocking {
        val store=Store();val journal=SessionActionJournal(store)
        store.failure=IllegalStateException("database unavailable")
        assertEquals("database unavailable",runCatching {journal.page("a")}.exceptionOrNull()?.message)
        store.failure=null
        assertEquals("m",journal.page("a").rows.single().messageId)
    }
    @Test fun fullUnicodeResultIsNeitherPreviewedNorClippedAndMustBelongToRequestedMessage()=runBlocking {
        val store=Store();val journal=SessionActionJournal(store)
        store.text="Код 😀\r\n".repeat(30000)
        assertEquals(store.text,journal.result("a","m").text)
        assertTrue(runCatching {journal.result("a","other-message")}.isFailure)
        store.resultOwner="b"
        assertTrue(runCatching {journal.result("a","m")}.isFailure)
    }
    @Test fun duplicateResultsCannotMasqueradeAsSeparateJournalEntries()=runBlocking {
        val store=Store();store.page=store.page.copy(rows=store.page.rows+store.page.rows)
        assertTrue(runCatching {SessionActionJournal(store).page("a")}.isFailure)
    }
}
