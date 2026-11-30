package com.forgemind.app

import com.forgemind.app.agent.team.*
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.llm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ModelRequestBudgetTests {
    @Test fun reservationIsLazyAndHappensBeforeUpstreamConstruction() = runTest {
        var reserved=0;var started=0
        val request=budgetedModelRequest { started++;flowOf("answer") }
        assertEquals(0,started)
        withContext(ModelRequestBudgetContext({reserved++;true},{error("exhausted")})) { assertEquals("answer",request.single()) }
        assertEquals(1,reserved);assertEquals(1,started)
    }
    @Test fun deniedBudgetCannotConstructOrCollectUpstream() = runTest {
        var started=false
        try {
            withContext(ModelRequestBudgetContext({false},{AgentTeamBudgetExhausted()})) {
                budgetedModelRequest { started=true;flowOf(1) }.single()
            }
            fail("Expected limit")
        } catch(_: AgentTeamBudgetExhausted) { }
        assertFalse(started)
    }
    @Test fun aSecondCollectionIsANewChargedRequest() = runTest {
        val budget=AgentTeamRunBudget()
        withContext(ModelRequestBudgetContext({budget.claimModelTurn(2)},{AgentTeamBudgetExhausted()})) {
            val request=budgetedModelRequest { flowOf(1) }
            request.single();request.single()
        }
        assertEquals(2,budget.modelTurnsUsed)
    }
    @Test fun parallelChildrenCannotExceedTheParentLogicalRequestLimit() = runTest {
        val budget=AgentTeamRunBudget();val entered=java.util.concurrent.atomic.AtomicInteger()
        val outcomes=withContext(ModelRequestBudgetContext({budget.claimModelTurn(17)},{AgentTeamBudgetExhausted()})) {
            (1..80).map { async(Dispatchers.Default) {
                try { budgetedModelRequest { entered.incrementAndGet();flowOf(true) }.single() }
                catch(_: AgentTeamBudgetExhausted) { false }
            } }.awaitAll()
        }
        assertEquals(17,outcomes.count { it });assertEquals(17,entered.get());assertEquals(17,budget.modelTurnsUsed)
    }
    @Test fun compactorFragmentsShareTheSameBudgetAsTheMainAnswer() = runTest {
        val budget=AgentTeamRunBudget();var calls=0
        val original=ChatMessageEntity("m","chat",0,"USER","original source\n".repeat(20000))
        val compactor=ContextCompactor(LlmRouter()) { _,_,_ ->
            Result.success(budgetedModelRequest { calls++;flowOf("saved summary") }.single())
        }
        try {
            withContext(ModelRequestBudgetContext({budget.claimModelTurn(2)},{AgentTeamBudgetExhausted()})) {
                compactor.compactMessages(ProviderConfig("test",contextWindow=8000),"old summary",listOf(original))
            }
            fail("Expected a shared fragment limit")
        } catch(_: AgentTeamBudgetExhausted) { }
        assertEquals(2,calls);assertEquals(2,budget.modelTurnsUsed)
        assertTrue(original.content.endsWith("original source\n"))
    }
    @Test fun routerReservesBeforeCreatingARealProviderStream() = runTest {
        try {
            withContext(ModelRequestBudgetContext({false},{AgentTeamBudgetExhausted()})) {
                LlmRouter().streamChat(ProviderConfig("test",baseUrl="not a URL"),emptyList(),emptyList()).toList()
            }
            fail("Expected limit before provider setup")
        } catch(_: AgentTeamBudgetExhausted) { }
    }
    @Test fun ordinaryRequestsWithoutTeamContextAreUnchanged() = runTest {
        assertEquals(listOf(1,2),budgetedModelRequest { flowOf(1,2) }.toList())
    }
}
