package com.forgemind.app.llm

import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.usage.TokenUsage
import kotlinx.serialization.json.*
import java.net.URI

/** Protocol totals are cumulative snapshots. Never add repeated streaming usage events. */
object ProviderUsageParser {
    private fun JsonObject.n(key:String)=(this[key] as? JsonPrimitive)?.longOrNull?.takeIf { it>=0 }
    private fun JsonObject.obj(key:String)=this[key] as? JsonObject ?: JsonObject(emptyMap())
    private fun sum(a:Long?,b:Long)=a?.let { runCatching { Math.addExact(it,b) }.getOrNull() }
    private fun event(u:TokenUsage):LlmStreamEvent.Usage? = if(!u.valid() ||
        u.input==null && u.output==null && u.providerCost==null) null else LlmStreamEvent.Usage(
            (u.input ?: 0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            (u.output ?: 0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),u)
    fun openAi(u:JsonObject,config:ProviderConfig,responses:Boolean=false):LlmStreamEvent.Usage? {
        val i=u.obj(if(responses) "input_tokens_details" else "prompt_tokens_details")
        val o=u.obj(if(responses) "output_tokens_details" else "completion_tokens_details")
        val cost=(u["cost"] as? JsonPrimitive)?.content?.takeIf {
            it.length<=64 && runCatching { val n=java.math.BigDecimal(it)
                n.signum()>=0 && n.precision()<=40 && n.scale() in -20..30 }.getOrDefault(false)
        }
        val baseUrl=config.baseUrl.ifBlank { com.forgemind.app.data.model.ProviderType.fromId(config.providerId).defaultBaseUrl }
        val isRouter=runCatching { URI(baseUrl.removeSuffix("#")).host.equals("openrouter.ai",true) }.getOrDefault(false)
        val currency=if(isRouter) "USD" else (u["cost_currency"] as? JsonPrimitive)?.content
            ?.takeIf { it.isNotBlank() && it.length<=12 && it.none(Char::isISOControl) }
        return event(TokenUsage(input=u.n(if(responses) "input_tokens" else "prompt_tokens"),
            output=u.n(if(responses) "output_tokens" else "completion_tokens"),cachedInput=i.n("cached_tokens"),
            cacheWrite=i.n("cache_write_tokens") ?: 0,reasoning=o.n("reasoning_tokens"),
            providerCost=if(currency!=null) cost else null,costCurrency=if(cost!=null) currency else null))
    }
    fun anthropic(u:JsonObject):LlmStreamEvent.Usage? {
        val read=u.n("cache_read_input_tokens") ?: 0
        val write=u.n("cache_creation_input_tokens") ?: 0
        val creation=u.obj("cache_creation")
        val five=creation.n("ephemeral_5m_input_tokens") ?: 0
        val hour=creation.n("ephemeral_1h_input_tokens") ?: 0
        val split=runCatching { Math.addExact(five,hour) }.getOrNull() ?: return null
        if(split>write) return null
        val input=sum(sum(u.n("input_tokens"),read),write)
        return event(TokenUsage(input=input,output=u.n("output_tokens"),cachedInput=read,
            cacheWrite=write-split,cacheWrite5m=five,cacheWrite1h=hour))
    }
    fun gemini(u:JsonObject):LlmStreamEvent.Usage? = event(TokenUsage(
        input=sum(u.n("promptTokenCount"),u.n("toolUsePromptTokenCount") ?: 0),
        output=sum(u.n("candidatesTokenCount"),u.n("thoughtsTokenCount") ?: 0),
        cachedInput=u.n("cachedContentTokenCount"),reasoning=u.n("thoughtsTokenCount")))
    fun ollama(u:JsonObject):LlmStreamEvent.Usage? = event(TokenUsage(
        input=u.n("prompt_eval_count"),output=u.n("eval_count"),cachedInput=u.n("prompt_eval_cached_count")))
}
