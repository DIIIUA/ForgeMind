package com.forgemind.app

import com.forgemind.app.web.BrowserBatchStep
import com.forgemind.app.web.BrowserParallelWork as Work
import com.forgemind.app.agent.AppLeverTools
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class BrowserParallelWorkTests {
    @Test fun defaultScreenshotNamesKeepPngTypeAndRemainUniqueAcrossParallelCaptures() {
        val names = (1..20).map { Work.screenshotName("site_$it", null) }
        assertEquals(20,names.distinct().size)
        assertTrue(names.all { it.endsWith(".png") && !it.contains('/') && !it.contains('\\') })
        assertNotEquals(Work.screenshotName("docs",null),Work.screenshotName("docs",null))
        assertTrue(Work.screenshotName("docs","../../photo.png").endsWith("_photo.png"))
    }
    @Test fun everyTabHasAnOverviewBeforeVerboseResultsCanBeTruncated() {
        val report=Work.overview((1..20).map { "site_$it" to "page result ".repeat(1000) })
        assertTrue(report.length<11_000)
        (1..20).forEach { assertTrue(report.contains("[site_$it]:")) }
    }
    @Test fun allTwentyTabsStartBeforeAnyCompletesAndResultsKeepInputOrder() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = mutableListOf<Int>()
        val job = async {
            Work.map((0 until 20).toList()) { id ->
                started += id
                if (started.size == 20) gate.complete(Unit)
                gate.await()
                100 - id
            }
        }
        assertEquals((0 until 20).map { 100-it }, withTimeout(1000) { job.await() })
        assertEquals(20, started.size)
    }

    @Test fun twentyFirstLaneIsRejectedBeforeExecution() = runBlocking {
        var calls = 0
        assertTrue(runCatching { Work.map((0..20).toList()) { calls++; it } }.isFailure)
        assertEquals(0, calls)
    }

    @Test fun independentLaneFailurePreservesNineteenOtherResults() = runBlocking {
        val out = Work.map((0 until 20).toList()) { id -> Work.attempt { if(id==7) error("page failed") else id } }
        assertEquals(19, out.count { it.isSuccess })
        assertEquals("page failed", out[7].exceptionOrNull()?.message)
        assertEquals(19, out.last().getOrThrow())
    }

    @Test fun cancellationIsNeverReportedAsAnOrdinaryTabError() = runBlocking {
        assertTrue(runCatching { Work.attempt<Unit> { throw CancellationException("stop") } }.exceptionOrNull() is CancellationException)
        assertTrue(runCatching { Work.propagateCancellation(Result.failure<Unit>(CancellationException("stop"))) }.exceptionOrNull() is CancellationException)
        val entered = CompletableDeferred<Unit>()
        var exits = 0
        val job = launch {
            Work.map((0 until 20).toList()) { id ->
                try { if(id==19) entered.complete(Unit); awaitCancellation() }
                finally { exits++ }
            }
        }
        entered.await(); job.cancelAndJoin()
        assertEquals(20, exits)
    }

    @Test fun oneHundredInterleavedActionsBecomeTwentyOrderedLanes() = runBlocking {
        val steps = (0 until 100).map { BrowserBatchStep("click", index=it, tabId="site_${it%20}") }
        val lanes = Work.lanes(steps, null)
        val visits = Work.map(lanes) { lane ->
            lane.steps.map { step -> yield(); step.index to step.value.index }
        }
        assertEquals(20, lanes.size)
        visits.forEachIndexed { tab, entries -> assertEquals((0..4).map { tab+20*it }.map { it to it }, entries) }
        assertEquals(100, visits.flatten().size)
    }

    @Test fun limitIsPerPacketAndNotPerLane() {
        val steps = (0 until 140).map { BrowserBatchStep("wait", tabId="site_${it%20}") }
        assertEquals(100, Work.lanes(steps,null).sumOf { it.steps.size })
        assertEquals(99, Work.lanes(steps,null).flatMap { it.steps }.maxOf { it.index })
    }

    @Test fun crossTabSwitchAndAnonymousNewTabAreRejectedBeforeLanesRun() {
        for(step in listOf(BrowserBatchStep("switch_tab",tabId="docs"), BrowserBatchStep("navigate",newTab=true))) {
            assertTrue(runCatching { Work.lanes(listOf(BrowserBatchStep("click",tabId="docs"),step),"docs") }.isFailure)
        }
        assertEquals("docs",Work.lanes(listOf(BrowserBatchStep("click")),"docs").single().tabId)
    }

    @Test fun openingTwentyReusesOnlyInitialBlankAndNeverEvictsExistingPages() {
        val urls = (1..20).map { "https://example.org/$it" }
        assertEquals(19,Work.openPlan(setOf("tab_1"),"tab_1",urls,null).additionalTabs)
        assertTrue(runCatching { Work.openPlan(setOf("server"),null,urls,null) }.isFailure)
        val ids = (1..20).map { "docs_$it" }
        val reuse=Work.openPlan(ids.toSet(),null,urls,ids)
        assertEquals(0,reuse.additionalTabs)
        assertEquals(ids,reuse.targets)
    }

    @Test fun malformedPairsAreRejectedRatherThanShiftingUrlsOrIds() {
        val urls=listOf("https://a.example","https://b.example")
        for(ids in listOf(listOf("a"),listOf("a","a"),listOf("a",""),listOf("a","bad id"))) {
            assertTrue(runCatching { Work.openPlan(emptySet(),null,urls,ids) }.isFailure)
        }
        assertTrue(runCatching { Work.openPlan(emptySet(),null,listOf("","https://a.example"),null) }.isFailure)
        assertTrue(runCatching { Work.openPlan(emptySet(),null,List(21){"https://a.example"},null) }.isFailure)
        for(raw in listOf("[\"a\",\"\"]","[\"a\",null]","[\"a\",7]","\"a,b\"")) {
            assertTrue(runCatching { AppLeverTools.parseBrowserStringArray(Json.parseToJsonElement(raw),"tab_ids") }.isFailure)
        }
    }
}
