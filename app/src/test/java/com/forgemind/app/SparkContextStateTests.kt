package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.voice.realtime.*
import org.junit.Assert.*
import org.junit.Test

class SparkContextStateTests {
    private fun state(order:Long,active:Boolean,tokens:Int) = RealtimeCallState(sessionId="chat",ownDialogue=true,
        active=active,connectionOrder=order,contextConnectionOrder=order,contextTokens=tokens,
        contextEstimated=false,contextInitialized=true)

    @Test fun inactiveMicrophoneCannotShadowActiveTextChildInEitherCollectionOrder() {
        val root=state(1,false,128000);val child=state(2,true,64000)
        for(candidates in listOf(listOf(root,child),listOf(child,root))) {
            val selected=VoiceContextPolicy.sparkStates(candidates).getValue("chat")
            assertEquals(child,selected)
            assertEquals(64000,VoiceContextPolicy.displayedTokens("chat",128000,selected))
        }
    }
    @Test fun disconnectedChatKeepsLatestProviderSampleInsteadOfGenericHistoryEstimate() {
        val selected=VoiceContextPolicy.sparkStates(listOf(state(2,false,64000),state(1,false,128000))).getValue("chat")
        assertEquals(64000,VoiceContextPolicy.displayedTokens("chat",128000,selected))
    }
    @Test fun reconnectWithoutUsageKeepsLastSampleUntilNewSeedIsKnown() {
        val prior=state(1,false,64000)
        val connecting=state(2,true,0).copy(contextInitialized=false,contextEstimated=true,contextConnectionOrder=0)
        val selected=VoiceContextPolicy.sparkStates(listOf(connecting),mapOf("chat" to prior)).getValue("chat")
        assertEquals(2L,selected.connectionOrder)
        assertEquals(1L,selected.contextConnectionOrder)
        assertEquals(64000,VoiceContextPolicy.displayedTokens("chat",128000,selected))
        val seeded=connecting.copy(contextInitialized=true,contextConnectionOrder=2,contextTokens=29000)
        assertEquals(seeded,VoiceContextPolicy.sparkStates(listOf(seeded),mapOf("chat" to selected)).getValue("chat"))
    }
    @Test fun zeroUsageIsRealAndProviderCompressionIsNotSmoothedAway() {
        val before=state(1,true,128000)
        val after=before.copy(contextTokens=64000)
        assertEquals(after,VoiceContextPolicy.sparkStates(listOf(after),mapOf("chat" to before)).getValue("chat"))
        assertEquals(0,VoiceContextPolicy.displayedTokens("chat",128000,after.copy(contextTokens=0)))
    }
    @Test fun stateAndLastSampleNeverCrossChatOrMiniChatBoundaries() {
        val other=state(9,true,90000).copy(sessionId="other")
        val mini=state(10,true,99000).copy(ownDialogue=false)
        val selected=VoiceContextPolicy.sparkStates(listOf(other,mini))
        assertFalse(selected.containsKey("chat"))
        assertEquals(7000,VoiceContextPolicy.displayedTokens("chat",7000,other))
    }
    @Test fun newestActiveConnectionWinsButClosedNewerConnectionCannotReplaceActiveOne() {
        assertEquals(2L,VoiceContextPolicy.sparkStates(listOf(state(1,true,100),state(2,true,200))).getValue("chat").connectionOrder)
        assertEquals(1L,VoiceContextPolicy.sparkStates(listOf(state(1,true,100),state(2,false,200))).getValue("chat").connectionOrder)
    }
    @Test fun startupBudgetCannotBecomeTheModelWindow() {
        val p=RealtimeVoiceProfile(protocol=RealtimeVoiceProtocol.GEMINI_LIVE,model="gemini-4-live",
            context=RealtimeContextSettings(startupTokenBudget=40000))
        assertEquals(131072,VoiceContextPolicy.inputWindow(p))
        assertEquals(0,VoiceContextPolicy.inputWindow(p.copy(protocol=RealtimeVoiceProtocol.OPENAI_REALTIME)))
    }
    @Test fun contextDiagnosticContainsOnlyFiniteSourceAndCounts() {
        VoiceConnectionDiagnostics.context(2,1,64000,131072)
        assertEquals("FM_CONTEXT_V1 connection=2 source=1 tokens=64000 window=131072",VoiceConnectionDiagnostics.snapshot().last())
    }
}
