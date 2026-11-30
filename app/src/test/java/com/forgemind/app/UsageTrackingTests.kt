package com.forgemind.app

import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.usage.*
import com.forgemind.app.llm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import org.junit.Assert.*
import org.junit.Test

class UsageTrackingTests {
    @Test fun stopDuringTheInitialDurableWriteDoesNotLeaveAnActiveAttempt()=runBlocking {
        val rows=mutableListOf<UsageAttemptRecord>();val entered=CompletableDeferred<Unit>()
        val b=binding(rows);val binding=UsageRequestBinding(UsageRecorder { row ->
            rows+=row;if(row.outcome=="RUNNING") {entered.complete(Unit);awaitCancellation()}
        },b.config,"s","s","m","t","chat",1000)
        val job=launch(ModelUsageTracking.binding.asContextElement(binding)) {ModelUsageTracking.begin()}
        entered.await();job.cancelAndJoin()
        assertEquals("CANCELLED",rows.last().outcome);assertNull(binding.active)
    }
    @Test fun preliminaryUsageCannotBePromotedToFinalByADoneEventAlone()=runBlocking {
        val rows=mutableListOf<UsageAttemptRecord>();val meter=UsageAttemptMeter(binding(rows));meter.start()
        meter.event(LlmStreamEvent.Usage(100,0,TokenUsage(100,0,0),finalSnapshot=false))
        meter.event(LlmStreamEvent.Done("incomplete"));meter.finish(false)
        assertFalse(rows.last().usageFinal);assertFalse(TokenAccounting.cost(rows.last())!!.complete)
    }
    private val price=ModelTokenPricing(input="5",cachedInput="1",output="15")
    private fun binding(rows:MutableList<UsageAttemptRecord>,session:String="chat",root:String=session,model:String="m")=
        UsageRequestBinding(UsageRecorder { rows+=it },ProviderConfig("p",modelId=model,modelPrices=mapOf(model to price)),
            session,root,"message","turn","chat",1000,{1000L})
    @Test fun cumulativeUsageReplacesEarlierSnapshots()=runBlocking {
        val rows=mutableListOf<UsageAttemptRecord>();val meter=UsageAttemptMeter(binding(rows));meter.start()
        meter.event(LlmStreamEvent.Usage(100,5,TokenUsage(100,5,10)))
        meter.event(LlmStreamEvent.Usage(100,12,TokenUsage(100,12,10)))
        meter.event(LlmStreamEvent.Done());meter.finish(false)
        assertEquals(12L,rows.last().usage.output);assertEquals(100L,rows.last().usage.input);assertTrue(rows.last().usageFinal)
        assertEquals(1,rows.map {it.id}.distinct().size)
    }
    @Test fun stopKeepsReportedInputAndEstimatedOutputWithoutInventingFinalUsage()=runBlocking {
        val rows=mutableListOf<UsageAttemptRecord>();val meter=UsageAttemptMeter(binding(rows));meter.start()
        meter.event(LlmStreamEvent.Usage(100,0,TokenUsage(100,0,0)));meter.event(LlmStreamEvent.ThinkingDelta("a".repeat(280)))
        meter.finish(true);val last=rows.last()
        assertEquals("CANCELLED",last.outcome);assertEquals(100L,last.estimatedOutput);assertEquals(0L,last.usage.output)
        assertFalse(last.usageFinal);assertFalse(TokenAccounting.cost(last)!!.complete)
    }
    @Test fun outputWithoutUsageIsRetainedAsAnEstimateOnly()=runBlocking {
        val rows=mutableListOf<UsageAttemptRecord>();val meter=UsageAttemptMeter(binding(rows));meter.start()
        meter.event(LlmStreamEvent.TextDelta("Hello"));meter.event(LlmStreamEvent.Done());meter.finish(false)
        assertFalse(rows.last().usageReported);assertNull(rows.last().usage.input);assertTrue(rows.last().estimatedOutput>0)
    }
    @Test fun brokenStreamCannotClaimSuccessWithoutDone()=runBlocking {
        val rows=mutableListOf<UsageAttemptRecord>();val meter=UsageAttemptMeter(binding(rows));meter.start();meter.finish(false)
        assertEquals("INCOMPLETE",rows.last().outcome);assertFalse(rows.last().usageFinal)
    }
    @Test fun retriesProduceSeparateImmutableAttemptIdentities()=runBlocking {
        val rows=mutableListOf<UsageAttemptRecord>();val b=binding(rows)
        UsageAttemptMeter(b).also {it.start();it.event(LlmStreamEvent.Error("synthetic"));it.finish(false)}
        UsageAttemptMeter(b).also {it.start();it.event(LlmStreamEvent.Usage(1,1));it.event(LlmStreamEvent.Done());it.finish(false)}
        val final=rows.associateBy {it.id}.values
        assertEquals(2,final.size);assertEquals(setOf("FAILED","SUCCEEDED"),final.map {it.outcome}.toSet())
    }
    @Test fun concurrentChildrenCannotStealEachOthersSessionOrTariff()=runBlocking {
        val a=mutableListOf<UsageAttemptRecord>();val b=mutableListOf<UsageAttemptRecord>()
        coroutineScope {
            listOf(binding(a,"child-a","root","model-a"),binding(b,"child-b","root","model-b")).map { bind -> async {
                withContext(ModelUsageTracking.binding.asContextElement(bind)) {
                    val meter=ModelUsageTracking.begin()!!;yield()
                    flow<LlmStreamEvent> {emitTracked(LlmStreamEvent.Usage(1,2));emitTracked(LlmStreamEvent.Done())}.toList()
                    meter.finish(false)
                }
            } }.awaitAll()
        }
        assertEquals("child-a",a.last().sessionId);assertEquals("model-b",b.last().modelId)
        assertEquals("root",a.last().rootSessionId);assertNotEquals(a.last().chargeId,b.last().chargeId)
    }
    @Test fun finalWriteSurvivesCoroutineStopAndReleasesBinding()=runBlocking {
        val rows=mutableListOf<UsageAttemptRecord>();val b=binding(rows);val begun=CompletableDeferred<Unit>()
        val job=launch(ModelUsageTracking.binding.asContextElement(b)) {
            val meter=ModelUsageTracking.begin()!!
            try {begun.complete(Unit);awaitCancellation()} finally {meter.finish(true)}
        }
        begun.await();job.cancelAndJoin();assertEquals("CANCELLED",rows.last().outcome);assertNull(b.active)
    }
    @Test fun invalidNewUsageCannotOverwriteEarlierValidUsage()=runBlocking {
        val rows=mutableListOf<UsageAttemptRecord>();val meter=UsageAttemptMeter(binding(rows));meter.start()
        meter.event(LlmStreamEvent.Usage(100,2,TokenUsage(100,2,0)))
        meter.event(LlmStreamEvent.Usage(1,2,TokenUsage(1,2,99)));meter.finish(false)
        assertEquals(100L,rows.last().usage.input)
    }
    @Test fun snapshotsContainNoPromptResponseOrApiCredentials()=runBlocking {
        val rows=mutableListOf<UsageAttemptRecord>();val b=binding(rows)
        val secret=b.config.copy(apiKeysRaw="synthetic-secret");val meter=UsageAttemptMeter(UsageRequestBinding(b.recorder,secret,
            "s","s","m","t","chat",1000,{1000L}));meter.start();meter.event(LlmStreamEvent.TextDelta("synthetic-private-response"));meter.finish(false)
        val serialized=com.forgemind.app.data.db.UsageAttemptEntity.from(rows.last()).payload
        assertFalse(serialized.contains("synthetic-secret"));assertFalse(serialized.contains("synthetic-private-response"))
    }
}
