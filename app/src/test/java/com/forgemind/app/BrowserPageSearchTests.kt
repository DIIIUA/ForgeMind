package com.forgemind.app

import com.forgemind.app.web.BrowserPageSearch
import org.junit.Assert.*
import org.junit.Test

class BrowserPageSearchTests {
    @Test fun overviewShowsQueryMatchCountContinuationAndOriginalOffset() {
        val result=BrowserPageSearch.Snapshot("https://example.org","Example",
            """{"results":[{"query":"needle","matches":[{"offset":42,"text":"found needle here"}],"has_more":true,"next_start_offset":90}]}""")
        val summary=result.overview()
        assertTrue(summary.contains("https://example.org"))
        assertTrue(summary.contains("needle: 1+ @42"))
        assertTrue(summary.contains("found needle here"))
        assertTrue(result.full().contains("\"next_start_offset\":90"))
    }
    @Test fun malformedPageOutputIsAnIsolatableFailureRatherThanEmptySuccess() {
        for(payload in listOf("null","undefined","not JSON","{}")) {
            assertTrue(runCatching { BrowserPageSearch.Snapshot("url","title",payload).overview() }.isFailure)
        }
    }
    @Test fun searchRejectsInvalidRequestsBeforeProducingAnExecutableScript() {
        for(queries in listOf(emptyList(),listOf(""),List(11){"term"},listOf("x".repeat(501)))) {
            assertTrue(runCatching { BrowserPageSearch.script(queries,false,5,0,3500) }.isFailure)
        }
        assertTrue(runCatching { BrowserPageSearch.script(listOf("term"),false,5,-1,3500) }.isFailure)
    }
}
