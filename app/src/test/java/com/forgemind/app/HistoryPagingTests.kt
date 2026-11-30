package com.forgemind.app

import com.forgemind.app.data.history.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.model.ConversationBranching
import org.junit.Assert.*
import org.junit.Test

internal object HistoryPagingFixtures {
    fun snapshot(size:Int,session:String="chat")=ChatHistorySnapshot(ChatSessionEntity(session,"Title"),
        (0 until size).map {i ->HistoryMessageHeader(ChatMessageEntity("m$i",session,i,if(i%2==0) "USER" else "ASSISTANT",
            parentMessageId=if(i==0) ConversationBranching.ROOT_KEY else "m${i-1}",createdAt=i.toLong()),"hash-$i","revision-$i")})
}
class HistoryPagingTests {
    @Test fun initialLongChatWindowSelectsSixtyIdsBeforeAnyBodiesAreRead() {
        val page=ChatHistoryPaging.select(HistoryPagingFixtures.snapshot(15_194),HistoryWindow("chat"))
        assertEquals(60,page.headers.size);assertEquals(15_134,page.start);assertEquals(15_194,page.end)
        assertTrue(page.hasOlder);assertFalse(page.hasNewer);assertTrue(page.messages.isEmpty())
    }
    @Test fun olderNavigationOverlapsCurrentItemsAndKeepsAnExplicitNewerSide() {
        val snapshot=HistoryPagingFixtures.snapshot(1000);val latest=ChatHistoryPaging.select(snapshot,HistoryWindow("chat"))
        val older=ChatHistoryPaging.select(snapshot,ChatHistoryPaging.older(latest))
        assertEquals(120,older.headers.size);assertEquals(880,older.start);assertTrue(older.headers.any {it.graph.id=="m940"})
        val earlier=ChatHistoryPaging.select(snapshot,ChatHistoryPaging.older(older));assertEquals(820,earlier.start);assertTrue(earlier.hasNewer)
    }
    @Test fun theFirstAndLastMessageRemainReachableWithBoundedPages() {
        val snapshot=HistoryPagingFixtures.snapshot(1000);var page=ChatHistoryPaging.select(snapshot,HistoryWindow("chat"))
        while(page.hasOlder) {page=ChatHistoryPaging.select(snapshot,ChatHistoryPaging.older(page));assertTrue(page.headers.size<=120)}
        assertEquals("m0",page.headers.first().graph.id)
        while(page.hasNewer) {page=ChatHistoryPaging.select(snapshot,ChatHistoryPaging.newer(page));assertTrue(page.headers.size<=120)}
        assertEquals("m999",page.headers.last().graph.id)
    }
    @Test fun focusedSearchRestoresOnlyTheWindowAroundTheOldHit() {
        val snapshot=HistoryPagingFixtures.snapshot(15_000);val window=ChatHistoryPaging.focus(snapshot,"m100")!!
        val page=ChatHistoryPaging.select(snapshot,window)
        assertEquals(60,page.headers.size);assertEquals(80,page.start);assertTrue(page.hasOlder && page.hasNewer)
        assertTrue(page.headers.any {it.graph.id=="m100"})
    }
    @Test fun branchChangesNeverMakeAStaleFocusAuthorizeASibling() {
        val s=HistoryPagingFixtures.snapshot(3);val fork=HistoryMessageHeader(s.headers[1].graph.copy(id="fork",orderIndex=3),"other")
        val snapshot=s.copy(headers=s.headers+fork,session=s.session.copy(branchSelectionsJson="""{"m0":"fork"}"""))
        assertNull(ChatHistoryPaging.focus(snapshot,"m2"))
        assertEquals(listOf("m0","fork"),ChatHistoryPaging.select(snapshot,HistoryWindow("chat")).headers.map {it.graph.id})
    }
    @Test fun pinnedOlderWindowDoesNotMoveWhenNewMessagesArrive() {
        val old=HistoryPagingFixtures.snapshot(1000);val page=ChatHistoryPaging.select(old,HistoryWindow("chat","m100",120,false))
        val next=ChatHistoryPaging.select(HistoryPagingFixtures.snapshot(1001),HistoryWindow("chat","m100",120,false))
        assertEquals(page.start,next.start);assertEquals(page.headers.map {it.graph.id},next.headers.map {it.graph.id})
        assertTrue(next.hasNewer)
    }
    @Test fun aRemovedAnchorFallsBackToTheCurrentBranchWithoutInventingOldMessages() {
        val s=HistoryPagingFixtures.snapshot(1000)
        val page=ChatHistoryPaging.select(s,HistoryWindow("chat","gone",60,false))
        assertEquals(940,page.start);assertTrue(page.headers.none {it.graph.id=="gone"})
    }
    @Test fun anotherOwnerCannotBeUsedAsAWindowRequest() {
        assertTrue(runCatching {ChatHistoryPaging.select(HistoryPagingFixtures.snapshot(5,"one"),HistoryWindow("two"))}.isFailure)
    }
    @Test fun pagingDoesNotApplyContextExclusionsToTheVisibleHistory() {
        val s=HistoryPagingFixtures.snapshot(3).let {it.copy(headers=it.headers.map {h ->h.copy(graph=h.graph.copy(excludedFromContext=true))})}
        val page=ChatHistoryPaging.select(s,HistoryWindow("chat"));assertEquals(3,page.headers.size)
        assertTrue(s.branch().isEmpty());assertEquals(3,page.branch.activeMessages.size)
    }
    @Test fun fullGraphSwitchesAndParentsSurviveAMiddleWindow() {
        val s=HistoryPagingFixtures.snapshot(1000);val p=ChatHistoryPaging.select(s,HistoryWindow("chat","m100",60,false))
        assertEquals(1000,p.branch.effectiveParentById.size);assertEquals("m0",p.branch.effectiveParentById["m1"])
        assertEquals(1000,p.fullHeaders.size);assertEquals(60,p.headers.size)
    }
}
