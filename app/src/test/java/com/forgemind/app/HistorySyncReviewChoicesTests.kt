package com.forgemind.app

import com.forgemind.app.data.sync.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class HistorySyncReviewChoicesTests {
    private val history=HistorySyncRecordKey("sessions","same-id")
    private val configuration=ConfigurationSyncKey(ConfigurationSyncKind.SECRET,"same-id")
    private fun review(historyConflict:Boolean=true):HistorySyncReview {
        val scope=HistorySyncReviewScope("a".repeat(64),UUID.randomUUID().toString(),"b".repeat(64),1)
        return HistorySyncReview(id=UUID.randomUUID().toString(),scope=scope,token="c".repeat(64),
            conflicts=if(historyConflict)listOf(HistorySyncConflict(history,"0".repeat(64),"1".repeat(64),"2".repeat(64)))else emptyList(),
            local=HistorySyncReviewCipherRef("d".repeat(64),100),remote=HistorySyncReviewCipherRef("e".repeat(64),100),
            configurationConflicts=listOf(ConfigurationSyncConflict(configuration,"0".repeat(64),"1".repeat(64),null))).also{it.validate()}
    }
    @Test fun configurationOnlyAndMixedComparisonsRequireEveryDomainWithoutConfusingEqualIds() {
        val only=review(false)
        val picked=HistorySyncReviewChoices.forReview(only,null).copy(configuration=mapOf(configuration to HistorySyncSide.LOCAL))
        assertEquals(1,only.count);assertTrue(picked.complete(only))
        val mixed=review()
        val partial=HistorySyncReviewChoices.forReview(mixed,null).copy(history=mapOf(history to HistorySyncSide.REMOTE))
        assertEquals(2,mixed.count);assertFalse(partial.complete(mixed))
        assertTrue(partial.copy(configuration=mapOf(configuration to HistorySyncSide.LOCAL)).complete(mixed))
    }
    @Test fun reopeningRetainsPartialChoicesButAChangedComparisonOrProfileCannotReuseThem() {
        val r=review();val draft=HistorySyncReviewChoices.forReview(r,null).copy(history=mapOf(history to HistorySyncSide.LOCAL))
        assertEquals(draft,HistorySyncReviewChoices.forReview(r,draft))
        for(changed in listOf(r.copy(id=UUID.randomUUID().toString()),r.copy(token="f".repeat(64)),r.copy(scope=r.scope.copy(revision=2)))) {
            val cleared=HistorySyncReviewChoices.forReview(changed,draft)
            assertTrue(cleared.history.isEmpty());assertTrue(cleared.configuration.isEmpty());assertFalse(cleared.complete(changed))
        }
    }
    @Test fun anUnrelatedChoiceCannotMakeAComparisonComplete() {
        val r=review();val fresh=HistorySyncReviewChoices.forReview(r,null)
        val wrongHistory=fresh.copy(history=mapOf(history.copy(id="another-chat") to HistorySyncSide.LOCAL))
        val wrongConfig=fresh.copy(configuration=mapOf(configuration.copy(id="another-key") to HistorySyncSide.REMOTE))
        for(wrong in listOf(wrongHistory,wrongConfig))try{wrong.complete(r);fail()}catch(_:IllegalArgumentException){}
    }
    @Test fun retainedChoiceSnapshotsAreIndependentOfTheCallerAndDoNotLogIdentifiers() {
        val r=review();val map=mutableMapOf(configuration to HistorySyncSide.LOCAL)
        val retained=HistorySyncReviewChoices.forReview(r,null).copy(configuration=map).validated(r)
        map.clear();assertEquals(HistorySyncSide.LOCAL,retained.configuration[configuration])
        assertFalse(retained.toString().contains("same-id"));assertFalse(retained.toString().contains(r.scope.workspace))
    }
}
