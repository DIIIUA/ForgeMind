package com.forgemind.app

import com.forgemind.app.data.usage.*
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.ChatSessionEntity
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class TokenAccountingTests {
    @Test fun absentCostNeverDisplaysTheSameZeroAsAConfirmedFreeRequest() {
        val unknown=row().copy(pricing=null,usage=TokenUsage(),usageReported=false,usageFinal=false)
        val free=row().copy(pricing=null,usage=TokenUsage(100,20,providerCost="0",costCurrency="USD"))
        assertFalse(TokenAccounting.totals(listOf(unknown)).single().hasDisplayableAmount)
        assertTrue(TokenAccounting.totals(listOf(free)).single().hasDisplayableAmount)
        assertEquals("0",TokenAccounting.money(TokenAccounting.totals(listOf(free)).single().known))
    }
    @Test fun partialZeroTariffAndMixedUnknownTotalsCannotPretendToBeFree() {
        val incomplete=row().copy(usageFinal=false,usage=TokenUsage(),pricing=ModelTokenPricing())
        assertFalse(TokenAccounting.totals(listOf(incomplete)).single().hasDisplayableAmount)
        val known=row("paid")
        val total=TokenAccounting.totals(listOf(incomplete,known)).single()
        assertTrue(total.hasDisplayableAmount);assertEquals(1,total.unknownAttempts)
        assertEquals("0.035",TokenAccounting.money(total.known))
    }
    @Test fun completedAndCancelledAttemptsRetainTheReadableEstimateWithoutRebillingCopies() {
        val original=row().copy(estimatedInput=1000,estimatedOutput=2000)
        val copy=original.copy(id="copy",countInGlobal=false)
        val stopped=row("stop").copy(outcome="CANCELLED",estimatedInput=30,estimatedOutput=40)
        val restored=Json.decodeFromString<UsageAttemptRecord>(Json.encodeToString(original))
        assertEquals(TokenAccounting.EstimatedTokens(1030,2040),TokenAccounting.estimatedTokens(listOf(restored,copy,stopped)))
        assertEquals("0.035",TokenAccounting.money(TokenAccounting.liveEstimate(restored)!!.knownTotal))
    }
    private val price=ModelTokenPricing(input="5",cachedInput="1",output="15",cacheWrite="6")
    private fun row(id:String="a",u:TokenUsage=TokenUsage(1000,2000,0))=UsageAttemptRecord(id,
        sessionId="chat",messageId="answer",turnId="turn",providerId="p",modelId="m",startedAt=0,
        outcome="SUCCEEDED",usage=u,usageReported=true,usageFinal=true,pricing=price)
    private fun amount(r:UsageAttemptRecord)=TokenAccounting.money(TokenAccounting.cost(r)!!.knownTotal)
    @Test fun originalRequirementExampleIsExactDecimal() {assertEquals("0.035",amount(row()))}
    @Test fun cachedTokensAreSubtractedFromBaseInputNotAddedTwice() {
        assertEquals("0.0318",amount(row(u=TokenUsage(1000,2000,800))))
    }
    @Test fun cacheWritesHaveTheirOwnPriceAndAreAlsoInputSubsets() {
        assertEquals("0.075",amount(row(u=TokenUsage(10000,2000,2000,3000))))
    }
    @Test fun differentCacheLifetimesKeepTheirOwnRates() {
        val r=row(u=TokenUsage(1000,0,0,0,500,500)).copy(pricing=price.copy(cacheWrite5m="10",cacheWrite1h="20"))
        assertEquals("0.015",amount(r))
    }
    @Test fun reasoningIsAlreadyIncludedInOutput() {
        assertEquals(amount(row()),amount(row(u=TokenUsage(1000,2000,0,reasoning=1700))))
    }
    @Test fun missingCacheUsageDoesNotPretendAllInputHadBasePrice() {
        val c=TokenAccounting.cost(row(u=TokenUsage(1000,2000)))!!
        assertFalse(c.complete);assertEquals("0.03",TokenAccounting.money(c.knownTotal))
    }
    @Test fun identicalBaseAndCacheRatesAllowKnownCostWithoutCacheCount() {
        val c=TokenAccounting.cost(row(u=TokenUsage(1000,2000)).copy(pricing=price.copy(cachedInput="5")))!!
        assertTrue(c.complete);assertEquals("0.035",TokenAccounting.money(c.knownTotal))
    }
    @Test fun unknownTariffIsNotFree() {
        val r=row().copy(pricing=null);assertNull(TokenAccounting.cost(r));assertEquals(1,TokenAccounting.totals(listOf(r)).single().unknownAttempts)
    }
    @Test fun explicitZeroPricesAreFreeAndKnown() {
        val c=TokenAccounting.cost(row().copy(pricing=ModelTokenPricing(input="0",cachedInput="0",output="0")))!!
        assertTrue(c.complete);assertEquals("0",TokenAccounting.money(c.knownTotal))
    }
    @Test fun noProviderUsageRemainsUnknownEvenWithACompleteTariff() {
        val r=row().copy(usageReported=false,usageFinal=false,usage=TokenUsage(),estimatedInput=1000,estimatedOutput=2000)
        assertFalse(TokenAccounting.cost(r)!!.complete);assertEquals("0.035",TokenAccounting.money(TokenAccounting.liveEstimate(r)!!.knownTotal))
    }
    @Test fun missingRatesCannotDisplayZeroAsALivePriceEstimate() {
        assertNull(TokenAccounting.liveEstimate(row().copy(pricing=ModelTokenPricing())))
    }
    @Test fun providerAmountOverridesTariffWithoutCurrencyConversion() {
        val c=TokenAccounting.cost(row(u=TokenUsage(providerCost="0.012",costCurrency="USD")).copy(pricing=price.copy(currency="ILS")))!!
        assertTrue(c.reported);assertEquals("USD",c.currency);assertEquals("0.012",TokenAccounting.money(c.knownTotal))
    }
    @Test fun runningCumulativeUsageIsNotMistakenForTheFinalBill() {
        assertFalse(TokenAccounting.cost(row().copy(usageFinal=false,outcome="RUNNING"))!!.complete)
    }
    @Test fun changingPricesDoesNotRepriceOldAttemptSnapshot() {
        val old=row();val newer=old.copy(id="b",chargeId="b",pricing=price.copy(input="50"))
        assertEquals("0.035",amount(old));assertEquals("0.08",amount(newer))
    }
    @Test fun globalStatsDeduplicateCopiesAndKeepCurrenciesSeparate() {
        val original=row();val copy=original.copy(id="copy",countInGlobal=false)
        val foreign=row("foreign").copy(pricing=price.copy(currency="ILS"))
        val totals=TokenAccounting.totals(listOf(original,copy,foreign),true)
        assertEquals(2,totals.size);assertTrue(totals.all {it.attempts==1})
    }
    @Test fun parentAndChildAttemptTotalsDoNotAddCoordinatorSummaries() {
        val rows=listOf(row(),row("child").copy(sessionId="child",rootSessionId="chat"))
        assertEquals("0.07",TokenAccounting.money(TokenAccounting.totals(rows).single().known));assertEquals(2,TokenAccounting.totals(rows,true).single().attempts)
    }
    @Test fun localDayBucketsRespectTimezoneMidnight() {
        val first=row().copy(startedAt=Instant.parse("2026-11-28T21:59:59Z").toEpochMilli())
        val next=row("b").copy(startedAt=Instant.parse("2026-11-28T22:00:01Z").toEpochMilli())
        assertEquals(setOf("2026-11-28","2026-11-29"),TokenAccounting.daily(listOf(first,next),ZoneId.of("Asia/Jerusalem")).keys)
    }
    @Test fun malformedCountsAndOverflowCannotCreateNegativeCost() {
        assertFalse(TokenUsage(1,1,2).valid());assertFalse(TokenUsage(Long.MAX_VALUE,1,Long.MAX_VALUE,Long.MAX_VALUE).valid())
        assertFalse(TokenUsage(1,1,0,reasoning=2).valid());assertFalse(TokenUsage(-1,1).valid())
    }
    @Test fun invalidPricesAreRejectedAndFractionalCentsPreserved() {
        for(text in listOf("-1","NaN","1e10","1,5","Infinity")) assertTrue(runCatching {price.copy(input=text).validate()}.isFailure)
        assertEquals("0.000000000000000001",amount(row(u=TokenUsage(1,0,0)).copy(pricing=price.copy(input="0.000000000001"))))
    }
    @Test fun oldSettingsHaveNoTariffsAndSnapshotsRoundTripLosslessly() {
        assertTrue(Json.decodeFromString<ProviderConfig>("{\"providerId\":\"p\"}").modelPrices.isEmpty())
        assertEquals(row(),Json.decodeFromString<UsageAttemptRecord>(Json.encodeToString(row())))
    }
    @Test fun copiedArchiveRemapsOwnersButDoesNotCreateNewGlobalCharges() {
        val original=ChatArchiveBundle(sessions=listOf(ChatSessionEntity("chat","Chat")),usageAttempts=listOf(row()))
        val copy=ArchiveCopyPlanner.plan(original,"00000000-0000-0000-0000-000000000001").bundle.usageAttempts.single()
        assertNotEquals("a",copy.id);assertNotEquals("chat",copy.sessionId);assertNotEquals("answer",copy.messageId)
        assertFalse(copy.countInGlobal);assertEquals("a",copy.chargeId);assertEquals(row().pricing,copy.pricing)
    }
    @Test fun legacyArchiveWithoutUsageIsStillReadable() {
        assertTrue(Json.decodeFromString<ChatArchiveBundle>("{\"formatVersion\":9}").usageAttempts.isEmpty())
    }
    private fun zip(bundle:ChatArchiveBundle)=java.io.ByteArrayOutputStream().also { output ->
        java.util.zip.ZipOutputStream(output).use { stream ->ArchiveZipCodec.Writer(stream).also {it.manifest(bundle);it.finish()} }
    }.toByteArray()
    @Test fun checksumProtectedArchivePreservesEveryUsageAndPriceField() {
        val bundle=ChatArchiveBundle(sessions=listOf(ChatSessionEntity("chat","Chat")),usageAttempts=listOf(row()))
        val read=ArchivePreviewReader.inspectDetailed(zip(bundle).inputStream())
        assertTrue(read.integrityVerified);assertEquals(bundle,read.bundle)
    }
    @Test fun invalidUsageInAnOtherwiseValidZipIsRejected() {
        val bundle=ChatArchiveBundle(usageAttempts=listOf(row(u=TokenUsage(1,2,999))))
        assertTrue(runCatching {ArchivePreviewReader.inspectDetailed(zip(bundle).inputStream())}.isFailure)
    }
    @Test fun copyPreviewReportsUsageConflictsAndPreservesCurrentAttempt() {
        val bundle=ChatArchiveBundle(usageAttempts=listOf(row()))
        assertTrue(ArchiveCopyPlanner.conflicts(bundle,bundle).isNotEmpty())
        val change=ArchiveComparison.compare(bundle,bundle.copy(usageAttempts=listOf(row().copy(usageFinal=false)))).single()
        assertEquals("Сохранить текущую запись",change.action)
    }
}
