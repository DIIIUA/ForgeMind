package com.forgemind.app

import com.forgemind.app.data.history.*
import com.forgemind.app.data.db.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

class LazyHistoryTests {
    @Test fun aReadFailureDoesNotUnsubscribeTheActiveChatFromLaterSaves()=runBlocking {
        val src=Source(HistoryPagingFixtures.snapshot(5));src.fail=true
        val pages=mutableListOf<HistoryPage>()
        val job=launch {LazyChatHistory(src).observe(HistoryWindow("chat")).take(3).toList(pages)}
        withTimeout(5000) {while(pages.size<2) yield()}
        assertTrue(pages.last().error)
        src.fail=false
        src.changes.value=src.state.copy(session=src.state.session.copy(title="Saved again"))
        withTimeout(5000) {job.join()}
        assertEquals(3,pages.size)
        assertFalse(pages.last().error);assertEquals(5,pages.last().messages.size)
    }
    private class Source(var state:ChatHistorySnapshot):LazyHistorySource {
        val requested=mutableListOf<List<String>>()
        var fail=false
        var snapshotCalls=0
        var beforeHydrate:(suspend ()->Unit)?=null
        var bodies=state.headers.associate {it.graph.id to it.graph.copy(content="${state.session.id}:BODY_${it.graph.id}",thinking="THINK_${it.graph.id}")}
        val changes=MutableStateFlow<ChatHistorySnapshot?>(state)
        override suspend fun snapshot(sessionId:String):ChatHistorySnapshot? {snapshotCalls++;return state.takeIf {it.session.id==sessionId}}
        override fun observe(sessionId:String)=changes
        override suspend fun hydrate(headers:List<HistoryMessageHeader>):List<ChatMessageEntity> {
            beforeHydrate?.invoke()
            if(fail) error("Synthetic storage failure")
            requested+=headers.map {it.graph.id}
            val current=state.headers.associateBy {it.graph.id}
            return headers.map {h ->if(current[h.graph.id]!=h) throw StaleHistorySnapshotException();bodies.getValue(h.graph.id)}
        }
        fun count()=requested.sumOf {it.size}
    }
    @Test fun aCheckpointBetweenHeaderAndBodyReadsReloadsTheFreshRevision()=runBlocking {
        val src=Source(HistoryPagingFixtures.snapshot(5))
        src.beforeHydrate={
            src.beforeHydrate=null
            src.state=src.state.copy(headers=src.state.headers.map {it.copy(revision="checkpoint")})
            src.bodies=src.bodies.mapValues {(_,m)->m.copy(thinking="CHECKPOINT_TAIL")}
        }
        val values=withTimeout(5000) {LazyChatHistory(src).observe(HistoryWindow("chat")).take(2).toList()}
        assertFalse(values.last().error);assertEquals(1,src.snapshotCalls)
        assertTrue(values.last().messages.all {it.thinking=="CHECKPOINT_TAIL"})
    }
    @Test fun repeatedStaleSnapshotsAreBoundedRatherThanSpinningForever()=runBlocking {
        val src=Source(HistoryPagingFixtures.snapshot(5))
        src.beforeHydrate={throw StaleHistorySnapshotException()}
        val values=withTimeout(5000) {LazyChatHistory(src).observe(HistoryWindow("chat")).take(2).toList()}
        assertTrue(values.last().error);assertEquals(2,src.snapshotCalls)
    }
    @Test fun deletingTheOwnerDuringAStaleReadCannotLoadAnotherChat()=runBlocking {
        val src=Source(HistoryPagingFixtures.snapshot(5))
        src.beforeHydrate={src.state=HistoryPagingFixtures.snapshot(5,"different");throw StaleHistorySnapshotException()}
        val page=withTimeout(5000) {LazyChatHistory(src).observe(HistoryWindow("chat")).take(2).toList()}.last()
        assertEquals("chat",page.sessionId);assertTrue(page.messages.isEmpty());assertFalse(page.error)
    }
    @Test fun cancellingAWindowReadCannotTurnIntoAnErrorPage()=runBlocking {
        val src=Source(HistoryPagingFixtures.snapshot(5));val reading=CompletableDeferred<Unit>()
        src.beforeHydrate={reading.complete(Unit);awaitCancellation()}
        val pages=mutableListOf<HistoryPage>()
        val job=launch {LazyChatHistory(src).observe(HistoryWindow("chat")).toList(pages)}
        withTimeout(5000) {reading.await()};job.cancelAndJoin()
        assertTrue(pages.none {it.error});assertEquals(1,pages.size)
    }
    @Test fun openingFifteenThousandRowsRestoresOnlyTheSixtyVisibleBodies()=runBlocking {
        val src=Source(HistoryPagingFixtures.snapshot(15_194));val page=LazyChatHistory(src).load(src.state,HistoryWindow("chat"))
        assertEquals(60,src.count());assertEquals(60,page.messages.size)
        assertEquals("chat:BODY_m15193",page.messages.last().content)
        assertTrue(src.requested.flatten().none {it=="m0"})
    }
    @Test fun unchangedPageInvalidationsReuseBodiesRatherThanHydratingEverythingAgain()=runBlocking {
        val src=Source(HistoryPagingFixtures.snapshot(1000));val loader=LazyChatHistory(src)
        loader.load(src.state,HistoryWindow("chat"));loader.load(src.state,HistoryWindow("chat"))
        assertEquals(60,src.count())
    }
    @Test fun liveCheckpointWithTheSameTextHashStillReloadsChangedThinkingAndCards()=runBlocking {
        val src=Source(HistoryPagingFixtures.snapshot(1000));val loader=LazyChatHistory(src)
        loader.load(src.state,HistoryWindow("chat"))
        src.state=src.state.copy(headers=src.state.headers.map {if(it.graph.id=="m999") it.copy(revision="new-save") else it})
        src.bodies=src.bodies+("m999" to src.bodies.getValue("m999").copy(thinking="NEW_THINKING_TAIL",toolCardsJson="[{}]"))
        val page=loader.load(src.state,HistoryWindow("chat"))
        assertEquals(61,src.count());assertEquals("NEW_THINKING_TAIL",page.messages.last().thinking)
    }
    @Test fun scrollingToThePreviousPageReusesTheOverlappingSixtyRows()=runBlocking {
        val src=Source(HistoryPagingFixtures.snapshot(1000));val loader=LazyChatHistory(src)
        val first=loader.load(src.state,HistoryWindow("chat"));val previous=loader.load(src.state,ChatHistoryPaging.older(first))
        assertEquals(120,previous.messages.size);assertEquals(120,src.count())
        loader.load(src.state,ChatHistoryPaging.older(previous));assertEquals(180,src.count())
    }
    @Test fun hiddenToolPayloadsAreNeverReadJustToRenderTheChat()=runBlocking {
        val original=HistoryPagingFixtures.snapshot(400)
        val src=Source(original.copy(headers=original.headers.map {h ->if(h.graph.orderIndex%3==0) h.copy(graph=h.graph.copy(role="TOOL")) else h}))
        val page=LazyChatHistory(src).load(src.state,HistoryWindow("chat"))
        assertEquals(60,page.messages.size);assertTrue(page.messages.none {it.role=="TOOL"})
        assertTrue(src.requested.flatten().all {id ->src.state.headers.first {it.graph.id==id}.graph.role!="TOOL"})
    }
    @Test fun switchingOwnerCannotReuseMatchingIdsFromThePriorChat()=runBlocking {
        val src=Source(HistoryPagingFixtures.snapshot(5));val loader=LazyChatHistory(src)
        loader.load(src.state,HistoryWindow("chat"))
        src.state=HistoryPagingFixtures.snapshot(5,"other");src.bodies=src.state.headers.associate {it.graph.id to it.graph.copy(content="OTHER_OWNER")}
        val page=loader.load(src.state,HistoryWindow("other"))
        assertTrue(page.messages.all {it.sessionId=="other" && it.content=="OTHER_OWNER"});assertEquals(10,src.count())
    }
    @Test fun aStaleHeaderCannotPublishANewerBodyAsAnOldSnapshot()=runBlocking {
        val src=Source(HistoryPagingFixtures.snapshot(5));val stale=src.state
        src.state=src.state.copy(headers=src.state.headers.map {it.copy(revision="changed")})
        assertTrue(runCatching {LazyChatHistory(src).load(stale,HistoryWindow("chat"))}.isFailure)
    }
    @Test fun explicitSearchFindsOldTextAndReasoningOutsideTheLoadedPage()=runBlocking {
        val src=Source(HistoryPagingFixtures.snapshot(1000));val loader=LazyChatHistory(src)
        src.bodies=src.bodies+("m0" to src.bodies.getValue("m0").copy(content="NEEDLE_AT_START"))+
            ("m1" to src.bodies.getValue("m1").copy(thinking="NEEDLE_IN_REASONING"))
        loader.load(src.state,HistoryWindow("chat"));src.requested.clear()
        val hits=loader.search(src.state,"NEEDLE")
        assertEquals(setOf("m0","m1"),hits.map {it.messageId}.toSet());assertTrue(hits.any {it.inThinking})
        assertTrue(src.requested.all {it.size==1})
    }
    @Test fun emptySearchCannotTriggerAFullHistoryRead()=runBlocking {
        val src=Source(HistoryPagingFixtures.snapshot(15_000));assertTrue(LazyChatHistory(src).search(src.state," ").isEmpty());assertEquals(0,src.count())
    }
    @Test fun explicitCopyRetainsTheOldestAndNewestTextIncludingLongTails()=runBlocking {
        val src=Source(HistoryPagingFixtures.snapshot(1000));val loader=LazyChatHistory(src)
        src.bodies=src.bodies+("m0" to src.bodies.getValue("m0").copy(content="old".repeat(100_000)+"ORIGINAL_END"))
        loader.load(src.state,HistoryWindow("chat"));val copied=loader.copy(src.state)
        assertTrue(copied.contains("old".repeat(100_000)+"ORIGINAL_END"));assertTrue(copied.contains("chat:BODY_m999"))
    }
    @Test fun observerEmitsLoadingThenDataAndReportsStorageErrorsExplicitly()=runBlocking {
        val src=Source(HistoryPagingFixtures.snapshot(5));val loader=LazyChatHistory(src)
        val values=withTimeout(5000) {loader.observe(HistoryWindow("chat")).take(2).toList()}
        assertTrue(values.first().loading);assertEquals(5,values.last().messages.size)
        src.fail=true
        val failure=withTimeout(5000) {LazyChatHistory(src).observe(HistoryWindow("chat")).take(2).toList()}
        assertTrue(failure.last().error);assertFalse(failure.last().loading)
    }
    @Test fun pageReadsNeverRewriteCanonicalMessagesOrTheirExclusionFlags()=runBlocking {
        val src=Source(HistoryPagingFixtures.snapshot(100));val original=src.bodies.toMap();val snapshot=src.state
        LazyChatHistory(src).load(snapshot,HistoryWindow("chat"))
        assertEquals(original,src.bodies);assertEquals(snapshot,src.state)
    }
}
