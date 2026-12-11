package com.forgemind.app.llm

import com.forgemind.app.data.model.ProviderConfig
import kotlinx.serialization.json.*

class AuxiliaryOutputException(val reason:String,val finishReason:String,val hadReasoning:Boolean):
    IllegalStateException("$reason (finish_reason=${finishReason.ifBlank { "unknown" }}, reasoning=$hadReasoning)")

/** Summary generation has its own output reserve; it must agree with the transcript chunk budget. */
object AuxiliaryCompletionPolicy {
    enum class Reasoning { DISABLED, LOW, PROVIDER_DEFAULT }
    private fun isRouter(config:ProviderConfig)=config.providerId==com.forgemind.app.data.model.ProviderType.OPENROUTER.id ||
        runCatching {java.net.URI(config.baseUrl.removeSuffix("#")).host.equals("openrouter.ai",true)}.getOrDefault(false)
    fun compactionOutputLimit(config:ProviderConfig):Int {
        val window=config.contextWindow.takeIf {it>0} ?: 32768
        val requested=config.maxTokens.takeIf {it>0} ?: 8192
        return minOf(requested,(window/4).coerceAtLeast(1))
    }
    fun request(config:ProviderConfig,purpose:String,mode:Reasoning):ProviderConfig {
        val limit=if(purpose=="compaction") compactionOutputLimit(config)
            else if(config.maxTokens<=0) 4096 else config.maxTokens.coerceIn(1024,4096)
        val base=config.copy(enableThinking=false,maxTokens=limit)
        if(purpose!="compaction" || !isRouter(config)) return base
        val rawExtra=config.extraBodyJson.trim()
        val extra=if(rawExtra.isEmpty()) JsonObject(emptyMap())
            else runCatching {Json.parseToJsonElement(rawExtra).jsonObject}.getOrElse {return base}
        val fields=extra.toMutableMap()
        fields.remove("reasoning");fields.remove("reasoning_effort");fields.remove("include_reasoning")
        when(mode) {
            Reasoning.DISABLED -> fields["reasoning"]=buildJsonObject {put("enabled",false)}
            Reasoning.LOW -> fields["reasoning"]=buildJsonObject {put("enabled",true);put("effort","low")}
            Reasoning.PROVIDER_DEFAULT -> Unit
        }
        return base.copy(extraBodyJson=JsonObject(fields).toString())
    }
    fun nextMode(purpose:String,config:ProviderConfig,current:Reasoning,error:Throwable?,visited:Set<Reasoning>):Reasoning? {
        if(purpose!="compaction" || !isRouter(config)) return null
        val msg=error?.message.orEmpty()
        val next=when {
            error is AuxiliaryOutputException -> Reasoning.LOW
            // OpenRouter returns HTTP 404 ("No endpoints found that can handle the requested parameters")
            // when a preset or reasoning-required model has no endpoint supporting injected reasoning flags.
            error is AuxiliaryCompletionException && current!=Reasoning.PROVIDER_DEFAULT && error.httpCode==404 ->
                Reasoning.PROVIDER_DEFAULT
            error is AuxiliaryCompletionException && current!=Reasoning.PROVIDER_DEFAULT && error.httpCode in setOf(400,422) &&
                listOf("reasoning","thinking","effort","parameter","endpoint","unsupported").any {msg.contains(it,true)} ->
                Reasoning.PROVIDER_DEFAULT
            else -> return null
        }
        return next.takeIf {it!=current && it !in visited}
    }
    fun result(text:String,finishReason:String,hadReasoning:Boolean,error:LlmStreamEvent.Error?,allowPartial:Boolean):Result<String> {
        if(error!=null && (!allowPartial || text.isBlank()))
            return Result.failure(AuxiliaryCompletionException(error.message,error.httpCode,error.retryable))
        if(!allowPartial && finishReason.lowercase() in setOf("length","max_tokens","incomplete"))
            return Result.failure(AuxiliaryOutputException("Model output ended before the summary was complete",finishReason,hadReasoning))
        if(text.isBlank()) return Result.failure(AuxiliaryOutputException("Model returned no final answer text",finishReason,hadReasoning))
        return Result.success(text.trim())
    }
}
