package com.forgemind.app

import com.forgemind.app.agent.AgentMaintenanceBusy
import com.forgemind.app.data.sync.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.UUID

class HistorySyncWorkPolicyTests {
    private fun profile():HistorySyncJobProfile {
        val remote=HistorySyncRemoteConfig("https://synthetic.invalid/history","",UUID.randomUUID().toString())
        return HistorySyncJobProfile(HistorySyncJobStore.slot(remote),remote,UUID.randomUUID().toString(),
            UUID.randomUUID().toString(),"a".repeat(64),"b".repeat(64),1)
    }
    @Test fun manualRequestWorksWithoutEnablingPeriodicBackgroundWork() {
        val p=profile();assertEquals(HistorySyncWorkDecision.RUN,HistorySyncWorkPolicy.decide(HistorySyncWorkTicket(p.slot,p.revision,true),p))
        assertEquals(HistorySyncWorkDecision.DISABLED,HistorySyncWorkPolicy.decide(HistorySyncWorkTicket(p.slot,p.revision,false),p))
    }
    @Test fun disablingBlocksBothManualAndBackgroundTickets() {
        val p=profile().copy(enabled=false,background=true)
        for(manual in listOf(true,false))assertEquals(HistorySyncWorkDecision.DISABLED,
            HistorySyncWorkPolicy.decide(HistorySyncWorkTicket(p.slot,p.revision,manual),p))
    }
    @Test fun oldQueuedWorkCannotRunAgainstAChangedRevisionOrTarget() {
        val p=profile();val ticket=HistorySyncWorkTicket(p.slot,p.revision,true)
        for(actual in listOf(null,p.copy(revision=2),profile()))assertEquals(HistorySyncWorkDecision.OBSOLETE,HistorySyncWorkPolicy.decide(ticket,actual))
    }
    @Test fun malformedWorkDataIsRejectedBeforeAnyCredentialOrDatabaseRead() {
        val p=profile()
        for(ticket in listOf(HistorySyncWorkTicket("invalid",1,true),HistorySyncWorkTicket(p.slot,0,true)))
            try{HistorySyncWorkPolicy.decide(ticket,p);fail()}catch(_:IllegalArgumentException){}
    }
    @Test fun transientServerAndNetworkErrorsRetryButCredentialsAndInputDoNot() {
        for(error in listOf(HistorySyncHttpFailure("synthetic",429),HistorySyncHttpFailure("synthetic",502),IOException()))
            assertTrue(HistorySyncWorkPolicy.retry(error,0))
        for(error in listOf(HistorySyncHttpFailure("synthetic",401),HistorySyncHttpFailure("synthetic",404),
            HistorySyncJobUnavailable(),HistorySyncOwnerPasswordMismatch(),IllegalArgumentException()))
            assertFalse(HistorySyncWorkPolicy.retry(error,0))
    }
    @Test fun contentionRetriesAreBoundedAndCancellationIsNeverRetriedAsANetworkFailure() {
        for(error in listOf(HistorySyncBusy(),AgentMaintenanceBusy(),HistorySyncHeadChanged())) {
            assertTrue(HistorySyncWorkPolicy.retry(error,0));assertFalse(HistorySyncWorkPolicy.retry(error,2))
        }
        assertFalse(HistorySyncWorkPolicy.retry(HistorySyncSuperseded(),0))
    }
    @Test fun pendingOwnerReviewPausesBackgroundButAllowsExplicitManualRefresh() {
        val p=profile().copy(background=true)
        assertEquals(HistorySyncWorkDecision.NEEDS_REVIEW,HistorySyncWorkPolicy.decide(HistorySyncWorkTicket(p.slot,p.revision,false),p,true))
        assertEquals(HistorySyncWorkDecision.RUN,HistorySyncWorkPolicy.decide(HistorySyncWorkTicket(p.slot,p.revision,true),p,true))
        assertEquals(HistorySyncWorkDecision.OBSOLETE,HistorySyncWorkPolicy.decide(HistorySyncWorkTicket(p.slot,2,false),p,true))
        assertEquals(HistorySyncWorkDecision.DISABLED,HistorySyncWorkPolicy.decide(HistorySyncWorkTicket(p.slot,p.revision,false),p.copy(enabled=false),true))
    }
    @Test fun applicationStartupRequiresExplicitBackgroundOptInAndDoesNotDuplicateActiveWork() {
        val p=profile().copy(background=true)
        assertTrue(HistorySyncWorkPolicy.startup(p,false,false))
        assertFalse(HistorySyncWorkPolicy.startup(p,true,false));assertFalse(HistorySyncWorkPolicy.startup(p,false,true))
        assertFalse(HistorySyncWorkPolicy.startup(p.copy(background=false),false,false))
        assertFalse(HistorySyncWorkPolicy.startup(p.copy(enabled=false),false,false));assertFalse(HistorySyncWorkPolicy.startup(null,false,false))
    }
    @Test fun configurationConsentRequiresTheExactGenerationEvenForAManualTicket() {
        val p=profile().copy(configurationScopes=setOf(ConfigurationSyncScope.SETTINGS,ConfigurationSyncScope.SECRETS))
        assertEquals(HistorySyncWorkDecision.OBSOLETE,HistorySyncWorkPolicy.decide(HistorySyncWorkTicket(p.slot,p.revision,true),p))
        val ticket=HistorySyncWorkTicket(p.slot,p.revision,true,p.generation)
        assertEquals(HistorySyncWorkDecision.RUN,HistorySyncWorkPolicy.decide(ticket,p))
        assertEquals(HistorySyncWorkDecision.OBSOLETE,HistorySyncWorkPolicy.decide(ticket,p.copy(generation=UUID.randomUUID().toString())))
    }
}
