package com.forgemind.app

import com.forgemind.app.data.db.*
import org.junit.Assert.*
import org.junit.Test

class CompactionOwnershipTests {
    private val session=ChatSessionEntity("chat","title",compactedSummary="old",compactedUpToOrder=5,
        branchSelectionsJson="""{"u":"a"}""",agentTaskJson="""{"runId":"run"}""")
    private val checkpoint=CompactionCheckpointEntity("checkpoint","chat","old",5,100,"new",12)
    private fun rejected(current: ChatSessionEntity) {
        try { CompactionOwnership.requireCurrent(current,checkpoint,session.branchSelectionsJson,"run");fail("Stale compaction must be rejected") }
        catch(_: IllegalStateException) { }
    }
    @Test fun matchingBranchSummaryAndRunCanCommit() {
        CompactionOwnership.requireCurrent(session,checkpoint,session.branchSelectionsJson,"run")
    }
    @Test fun switchingBranchRejectsOldSummaryEvenWhenPreviousSummaryMatches() {
        rejected(session.copy(branchSelectionsJson="""{"u":"other"}"""))
    }
    @Test fun newerRunRejectsOldCompactionOnTheSameBranch() { rejected(session.copy(agentTaskJson="""{"runId":"new"}""")) }
    @Test fun changingSummaryOrBoundaryRejectsOldCheckpoint() {
        rejected(session.copy(compactedSummary="edited"));rejected(session.copy(compactedUpToOrder=9))
    }
    @Test fun manualCompactionStillRequiresItsBranchWithoutRequiringALiveRun() {
        CompactionOwnership.requireCurrent(session.copy(agentTaskJson="{}"),checkpoint,session.branchSelectionsJson,null)
    }
    @Test fun ownershipComparisonUsesCompleteLargeStrings() {
        val summary="s".repeat(100000);val branch="b".repeat(100000)
        CompactionOwnership.requireCurrent(session.copy(compactedSummary=summary,branchSelectionsJson=branch),
            checkpoint.copy(previousSummary=summary),branch,"run")
    }
}
