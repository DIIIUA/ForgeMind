package com.forgemind.app.llm

import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.usage.*
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

class UsageOwnerContext(val rootSessionId:String,val turnId:String):AbstractCoroutineContextElement(Key) {
    companion object Key:CoroutineContext.Key<UsageOwnerContext>
}
fun interface UsageRecorder { suspend fun save(row:UsageAttemptRecord) }

/** A binding belongs to one collected model request, not a provider, thread or global active chat. */
class UsageRequestBinding(val recorder:UsageRecorder,val config:ProviderConfig,
    val sessionId:String,val rootSessionId:String,val messageId:String,val turnId:String,val purpose:String,
    val estimatedInput:Long,val clock:()->Long=System::currentTimeMillis) {
    var active:UsageAttemptMeter?=null
}
class UsageAttemptMeter(private val binding:UsageRequestBinding) {
    private val labels=RequestLabels(binding.config)
    private var characters=0L;private var lastSave=0L;private var terminalUsage=false
    private val draftCharacters=mutableMapOf<String,Long>()
    private var record=UsageAttemptRecord(UUID.randomUUID().toString(),sessionId=binding.sessionId,
        rootSessionId=binding.rootSessionId,messageId=binding.messageId,turnId=binding.turnId,
        purpose=binding.purpose,providerId=labels.provider,modelId=labels.model,startedAt=binding.clock(),
        estimatedInput=binding.estimatedInput,pricing=binding.config.modelPrices[binding.config.modelId])
    suspend fun start() { binding.recorder.save(record);lastSave=binding.clock() }
    suspend fun event(event:LlmStreamEvent) {
        val n=when(event) {
            is LlmStreamEvent.TextDelta -> event.text.length.toLong()
            is LlmStreamEvent.ThinkingDelta -> event.text.length.toLong()
            is LlmStreamEvent.ToolCallDraft -> {
                val old=draftCharacters[event.key] ?: 0
                val next=(if(event.replaceArguments) 0 else old)+event.argumentsDelta.length
                draftCharacters[event.key]=next;next-old
            }
            is LlmStreamEvent.ToolCallReady -> (event.toolCall.argumentsJson.length.toLong()-
                (event.draftKey?.let(draftCharacters::remove) ?: 0)).coerceAtLeast(0)
            else -> 0L
        }
        characters=(characters+n).coerceIn(0,Long.MAX_VALUE/2)
        record=record.copy(updatedAt=binding.clock(),estimatedOutput=(characters/2.8).toLong(),
            usageFinal=record.usageFinal || event is LlmStreamEvent.Done && record.usageReported && terminalUsage,outcome=when(event) {
            is LlmStreamEvent.Done -> if(event.finishReason.lowercase() in setOf("length","max_tokens","incomplete")) "INCOMPLETE" else "SUCCEEDED"
            is LlmStreamEvent.Error -> if(event.incomplete) "INCOMPLETE" else "FAILED"
            else -> record.outcome
        })
        if(event is LlmStreamEvent.Usage) {
            val next=event.details ?: TokenUsage(event.promptTokens.toLong(),event.completionTokens.toLong())
            val merged=record.usage.merge(next)
            if(merged.valid()) {record=record.copy(usage=merged,usageReported=true);terminalUsage=event.finalSnapshot}
        }
        if(event is LlmStreamEvent.Usage || event is LlmStreamEvent.Done || event is LlmStreamEvent.Error || binding.clock()-lastSave>=250) {
            binding.recorder.save(record);lastSave=binding.clock()
        }
    }
    suspend fun finish(cancelled:Boolean) = withContext(NonCancellable) {
        record=record.copy(updatedAt=binding.clock(),outcome=when {
            cancelled -> "CANCELLED"
            record.outcome=="RUNNING" -> "INCOMPLETE"
            else -> record.outcome
        });binding.recorder.save(record)
        if(binding.active===this@UsageAttemptMeter) binding.active=null
    }
}
object ModelUsageTracking {
    val binding=ThreadLocal<UsageRequestBinding?>()
    suspend fun begin():UsageAttemptMeter? = binding.get()?.let { context ->
        check(context.active==null) { "Overlapping model attempts" }
        val meter=UsageAttemptMeter(context);context.active=meter
        try {meter.start();meter} catch(failure:Throwable) {
            // Stop can race the initial durable write, before the client's try/finally is entered.
            // Retire that row too; it must not appear to run forever until the next process start.
            try {meter.finish(failure is kotlinx.coroutines.CancellationException)} finally {context.active=null}
            throw failure
        }
    }
}
/** Called in the producer before flowOn buffering, so a retry cannot steal earlier usage. */
internal suspend fun FlowCollector<LlmStreamEvent>.emitTracked(event:LlmStreamEvent) {
    ModelUsageTracking.binding.get()?.active?.event(event)
    emit(event)
}
