package com.forgemind.app.data.usage

import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.Serializable

/** Owner prices are per million tokens, never floating point or silently downloaded tariffs. */
@Serializable
data class ModelTokenPricing(
    val currency: String = "USD",
    val input: String? = null,
    val cachedInput: String? = null,
    val output: String? = null,
    val cacheWrite: String? = null,
    val cacheWrite5m: String? = null,
    val cacheWrite1h: String? = null
) {
    fun validate() {
        require(currency.isNotBlank() && currency.length <= 12 && currency.none { it.isISOControl() }) { "Invalid currency" }
        listOf(input,cachedInput,output,cacheWrite,cacheWrite5m,cacheWrite1h).filterNotNull().forEach {
            require(it.length <= 40 && it.matches(Regex("[0-9]{1,20}(\\.[0-9]{1,12})?"))) { "Invalid token price" }
        }
    }
}

/** Input includes cache reads/writes; output includes reasoning. Detail counts are subsets. */
@Serializable
data class TokenUsage(
    val input: Long? = null, val output: Long? = null,
    val cachedInput: Long? = null, val cacheWrite: Long? = 0,
    val cacheWrite5m: Long? = 0, val cacheWrite1h: Long? = 0,
    val reasoning: Long? = null,
    val providerCost: String? = null, val costCurrency: String? = null
) {
    fun merge(next: TokenUsage) = TokenUsage(next.input ?: input,next.output ?: output,
        next.cachedInput ?: cachedInput,next.cacheWrite ?: cacheWrite,next.cacheWrite5m ?: cacheWrite5m,
        next.cacheWrite1h ?: cacheWrite1h,next.reasoning ?: reasoning,
        next.providerCost ?: providerCost,next.costCurrency ?: costCurrency)
    fun valid(): Boolean = listOf(input,output,cachedInput,cacheWrite,cacheWrite5m,cacheWrite1h,reasoning)
        .all { it == null || it >= 0 } && runCatching {
            val cached = listOf(cachedInput,cacheWrite,cacheWrite5m,cacheWrite1h).filterNotNull()
                .fold(0L,Math::addExact)
            (input == null || cached <= input) && (reasoning == null || output == null || reasoning <= output)
        }.getOrDefault(false)
}

@Serializable
data class UsageAttemptRecord(
    val id: String, val chargeId: String = id,
    val sessionId: String = "", val rootSessionId: String = sessionId,
    val messageId: String = "", val turnId: String = "", val purpose: String = "chat",
    val providerId: String = "", val modelId: String = "",
    val startedAt: Long, val updatedAt: Long = startedAt, val outcome: String = "RUNNING",
    val usage: TokenUsage = TokenUsage(), val usageReported: Boolean = false, val usageFinal: Boolean = false,
    val estimatedInput: Long = 0, val estimatedOutput: Long = 0,
    val pricing: ModelTokenPricing? = null, val countInGlobal: Boolean = true
)

data class UsageCost(val currency: String, val components: Map<String,BigDecimal>,
    val complete: Boolean, val reported: Boolean = false) {
    val knownTotal: BigDecimal get() = components.values.fold(BigDecimal.ZERO,BigDecimal::add)
}

object TokenAccounting {
    private val million=BigDecimal("1000000")
    fun money(value: BigDecimal): String = value.stripTrailingZeros().toPlainString()
    fun cost(row: UsageAttemptRecord): UsageCost? {
        val u=row.usage
        if (row.usageReported && u.providerCost != null && u.costCurrency != null) {
            val amount=runCatching { BigDecimal(u.providerCost) }.getOrNull()
            if(amount!=null && amount.signum()>=0) return UsageCost(u.costCurrency,mapOf("provider" to amount),row.usageFinal,true)
        }
        val p=row.pricing ?: return null
        if(runCatching { p.validate() }.isFailure || !u.valid()) return UsageCost(p.currency,emptyMap(),false)
        val parts=linkedMapOf<String,BigDecimal>();var complete=row.usageReported && row.usageFinal
        fun add(name:String,count:Long?,rate:String?) {
            if(count==null) { complete=false;return }
            if(count==0L) { parts[name]=BigDecimal.ZERO;return }
            if(rate==null) { complete=false;return }
            parts[name]=BigDecimal(rate).multiply(BigDecimal.valueOf(count)).divide(million)
        }
        // An omitted cache count is unknown, not a promise that all input used the base price.
        val cached=listOf(u.cachedInput,u.cacheWrite,u.cacheWrite5m,u.cacheWrite1h)
        val sameCacheRate=u.cachedInput==null && p.input!=null && p.cachedInput!=null &&
            BigDecimal(p.input).compareTo(BigDecimal(p.cachedInput))==0 && cached.drop(1).all {it!=null}
        val base=if(u.input!=null && (cached.all { it!=null } || sameCacheRate))
            u.input-cached.filterNotNull().fold(0L,Math::addExact) else null
        add("input",base,p.input);add("cache",if(sameCacheRate) 0 else u.cachedInput,p.cachedInput)
        add("write",u.cacheWrite,p.cacheWrite);add("write5m",u.cacheWrite5m,p.cacheWrite5m ?: p.cacheWrite)
        add("write1h",u.cacheWrite1h,p.cacheWrite1h ?: p.cacheWrite);add("output",u.output,p.output)
        return UsageCost(p.currency,parts,complete)
    }
    fun liveEstimate(row:UsageAttemptRecord): UsageCost? {
        if(row.pricing?.input==null || row.pricing.output==null) return null
        return cost(row.copy(usageReported=true,usage=TokenUsage(input=row.estimatedInput,
            output=row.estimatedOutput,cachedInput=0,providerCost=null,costCurrency=null)))?.copy(complete=false)
    }

    data class Total(val currency:String,val known:BigDecimal,val unknownAttempts:Int,val attempts:Int) {
        // Zero in an incomplete lower bound is not evidence of a free request.
        val hasDisplayableAmount:Boolean get()=known.signum()!=0 || unknownAttempts==0
    }
    data class EstimatedTokens(val input:Long,val output:Long)
    fun estimatedTokens(rows:List<UsageAttemptRecord>):EstimatedTokens {
        fun sum(select:(UsageAttemptRecord)->Long)=rows.distinctBy {it.chargeId}.fold(0L) { total,row ->
            val n=select(row).coerceAtLeast(0)
            if(Long.MAX_VALUE-total<n) Long.MAX_VALUE else total+n
        }
        return EstimatedTokens(sum {it.estimatedInput},sum {it.estimatedOutput})
    }
    /** Global aggregation counts an actual network attempt once, never a copied chat/result twice. */
    fun totals(rows:List<UsageAttemptRecord>,global:Boolean=false):List<Total> {
        val unique=(if(global) rows.filter { it.countInGlobal } else rows).distinctBy { it.chargeId }
        return unique.groupBy { cost(it)?.currency ?: it.pricing?.currency ?: "?" }.map { (currency,items) ->
            Total(currency,items.mapNotNull(::cost).fold(BigDecimal.ZERO) { sum,c -> sum+c.knownTotal },
                items.count { cost(it)?.complete != true },items.size)
        }.sortedBy { it.currency }
    }
    fun daily(rows:List<UsageAttemptRecord>,zone:ZoneId):Map<String,List<Total>> = rows.groupBy {
        Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate().toString()
    }.mapValues { totals(it.value,true) }.toSortedMap()
    fun perModel(rows:List<UsageAttemptRecord>):Map<Pair<String,String>,List<Total>> = rows.groupBy {
        it.providerId to it.modelId
    }.mapValues { totals(it.value,true) }

    fun knownUsdTotal(rows: List<UsageAttemptRecord>): BigDecimal =
        totals(rows, global = true)
            .firstOrNull { it.currency.equals("USD", ignoreCase = true) }
            ?.known ?: BigDecimal.ZERO

    enum class SpendLimitKind { NONE, DAILY, PER_RUN }

    data class SpendBudgetEvaluation(
        val exceeded: Boolean,
        val kind: SpendLimitKind,
        val currentUsd: BigDecimal,
        val limitUsd: BigDecimal
    )

    fun evaluateSpendBudget(
        todayUsd: BigDecimal,
        runUsd: BigDecimal,
        dailyLimitUsd: Double,
        perRunLimitUsd: Double
    ): SpendBudgetEvaluation {
        if (dailyLimitUsd > 0.0) {
            val limit = BigDecimal.valueOf(dailyLimitUsd)
            if (todayUsd >= limit) {
                return SpendBudgetEvaluation(true, SpendLimitKind.DAILY, todayUsd, limit)
            }
        }
        if (perRunLimitUsd > 0.0) {
            val limit = BigDecimal.valueOf(perRunLimitUsd)
            if (runUsd >= limit) {
                return SpendBudgetEvaluation(true, SpendLimitKind.PER_RUN, runUsd, limit)
            }
        }
        return SpendBudgetEvaluation(false, SpendLimitKind.NONE, todayUsd, BigDecimal.ZERO)
    }
}
