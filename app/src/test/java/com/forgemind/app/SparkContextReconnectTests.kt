package com.forgemind.app

import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.model.RealtimeVoiceProtocol
import com.forgemind.app.voice.realtime.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SparkContextReconnectTests {
    @Test fun isolatedPromptPeaksDoNotRewriteTheWindowReference() {
        val meter = LivePromptMeter(131072)
        val raw = listOf(62254,62914,63602,142713,67413,68607,68959,111155,153684,71327,74783,75755,122207)
        assertEquals(listOf(62254,62914,63602,null,67413,68607,68959,null,null,71327,74783,75755,null),
            raw.map(meter::accept))
        assertEquals(122410,meter.accept(122410))
        assertEquals(47800,meter.accept(47800))
        assertEquals(0,meter.accept(0))
        assertEquals(122207,LivePromptMeter(131072).accept(122207))
        assertEquals(153684,LivePromptMeter(0).accept(153684))
    }
    @Test fun usageDetailsAreOptionalAndNeverSummedOrSubtracted() {
        val wire = RealtimeWire(com.forgemind.app.data.model.VoiceSettings().realtimeGemini)
        val events = wire.decode("""{"usageMetadata":{"promptTokenCount":122207,"cachedContentTokenCount":61000,"toolUsePromptTokenCount":47000,"promptTokensDetails":[{"modality":"AUDIO","tokenCount":4000},{"modality":"TEXT","tokenCount":70000}]}}""")
        assertEquals(VoiceEvent.ContextUsage(122207,70000,4000,47000,61000),events.single())
        assertTrue(wire.decode("""{"usageMetadata":{"promptTokenCount":{} }}""").isEmpty())
    }
    private val chat = ChatSessionEntity("spark","Test",modelId="gemini-4-live",chatMode="spark",
        estimatedContextTokens=61995)
    private val seed = VoiceContextSeed("",7,12,31266)
    private val connecting = RealtimeCallState(active=true,sessionId=chat.id,ownDialogue=true,
        model=chat.modelId,connectionOrder=2,connecting=true)
    private val ready = connecting.copy(connecting=false,contextMessages=7,contextOmitted=12)
    private fun measured(tokens:Int,order:Long=2) = ready.copy(connectionOrder=order,
        contextConnectionOrder=order,contextInitialized=true,contextTokens=tokens,contextEstimated=false)

    @Test fun restartReplaysObservedCountsWithoutWritingOrDisplayingTheStartupEstimate() = runBlocking {
        var session=chat
        val displayed=mutableListOf<Int>()
        fun render(live:RealtimeCallState?) {
            displayed.add(VoiceContextPolicy.sparkUsage(session,live).tokens)
        }
        render(null)
        render(connecting)
        val estimate=VoiceContextPolicy.startupUsage(RealtimeVoiceProtocol.GEMINI_LIVE,true,chat.id,seed) {_,tokens ->
            session=chat.copy(estimatedContextTokens=tokens)
        }
        assertNull(estimate)
        assertEquals(61995,session.estimatedContextTokens)
        render(ready)
        assertEquals(SparkUsageSource.PREVIOUS,VoiceContextPolicy.sparkUsage(session,ready).source)
        for(value in listOf(62184,62434,63319)) {
            val live=measured(value)
            render(live)
            VoiceContextPolicy.persistChatEstimate(true,chat.id,value) {_,n -> session=chat.copy(estimatedContextTokens=n)}
            render(live)
        }
        assertEquals(listOf(61995,61995,61995,62184,62184,62434,62434,63319,63319),displayed)
        assertEquals(63319,VoiceContextPolicy.sparkUsage(session,null).tokens)
    }

    @Test fun firstConnectionShowsWaitingUntilProviderReportsEvenAnActualZero() {
        val empty=chat.copy(estimatedContextTokens=0)
        assertEquals(SparkUsageSource.WAITING,VoiceContextPolicy.sparkUsage(empty,ready).source)
        assertEquals(SparkUsage(0,SparkUsageSource.PROVIDER,2),VoiceContextPolicy.sparkUsage(empty,measured(0)))
    }

    @Test fun voiceToTextTransitionKeepsOnlyTheReadingAndLoadsNewHistoryStats() {
        val stopped=measured(61995,1).copy(active=false,contextMessages=300,contextOmitted=0)
        val child=ready.copy(audioEnabled=false)
        var states=mapOf(chat.id to stopped)
        repeat(6) {
            states=VoiceContextPolicy.sparkStates(listOf(stopped,child),states)
            val current=states.getValue(chat.id)
            assertEquals(7,current.contextMessages)
            assertEquals(12,current.contextOmitted)
            assertEquals(SparkUsage(61995,SparkUsageSource.PREVIOUS,2),VoiceContextPolicy.sparkUsage(chat,current))
        }
        val next=VoiceContextPolicy.sparkStates(listOf(stopped,measured(31266)),states)
        assertEquals(SparkUsage(31266,SparkUsageSource.PROVIDER,2),VoiceContextPolicy.sparkUsage(chat,next[chat.id]))
    }

    @Test fun oldModelAndAnotherChatCannotSupplyALiveSample() {
        val old=measured(121000,1).copy(model="another",active=false)
        val other=measured(122000).copy(sessionId="another")
        val states=VoiceContextPolicy.sparkStates(listOf(old,ready,other))
        assertEquals(61995,VoiceContextPolicy.sparkUsage(chat,states[chat.id]).tokens)
        assertEquals(SparkUsageSource.SAVED,VoiceContextPolicy.sparkUsage(chat,other).source)
        assertEquals(SparkUsageSource.SAVED,VoiceContextPolicy.sparkUsage(chat,old).source)
    }

    @Test fun connectionFailureBeforeFirstUsageLeavesPreviousNumberWithoutWaitingLabel() {
        val ended=ready.finished("voice_connection_closed",false)
        assertEquals(SparkUsage(61995,SparkUsageSource.SAVED,2),VoiceContextPolicy.sparkUsage(chat,ended))
    }

    @Test fun protocolWithoutReliableUsageRetainsStartupEstimateAndHonoursMiniChatIsolation() = runBlocking {
        val writes=mutableListOf<Int>()
        for (own in listOf(true,false)) {
            val count=VoiceContextPolicy.startupUsage(RealtimeVoiceProtocol.GROK_VOICE,own,chat.id,seed) {_,n -> writes.add(n)}
            assertEquals(31266,count)
        }
        assertEquals(listOf(31266),writes)
    }

    @Test fun providerCanDecreaseOnTheSameSocketAndReturnToThePreviousLevel() {
        val values=listOf(64000,32000,64000)
        assertEquals(values,values.map {VoiceContextPolicy.sparkUsage(chat,measured(it)).tokens})
    }
}
