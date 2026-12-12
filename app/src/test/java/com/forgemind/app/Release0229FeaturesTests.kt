package com.forgemind.app

import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.usage.TokenAccounting
import com.forgemind.app.data.usage.TokenUsage
import com.forgemind.app.data.usage.UsageAttemptRecord
import com.forgemind.app.voice.VoiceSilenceDetector
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class Release0229FeaturesTests {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun spendBudgetAllowsWhenLimitsDisabledOrUnderCap() {
        val disabled = TokenAccounting.evaluateSpendBudget(
            todayUsd = BigDecimal("12.50"),
            runUsd = BigDecimal("3.00"),
            dailyLimitUsd = 0.0,
            perRunLimitUsd = 0.0
        )
        assertFalse(disabled.exceeded)
        assertEquals(TokenAccounting.SpendLimitKind.NONE, disabled.kind)

        val under = TokenAccounting.evaluateSpendBudget(
            todayUsd = BigDecimal("0.4999"),
            runUsd = BigDecimal("0.0999"),
            dailyLimitUsd = 0.50,
            perRunLimitUsd = 0.10
        )
        assertFalse(under.exceeded)
        assertEquals(TokenAccounting.SpendLimitKind.NONE, under.kind)
    }

    @Test
    fun spendBudgetBlocksAtOrAboveDailyAndPerRunLimits() {
        val dailyHit = TokenAccounting.evaluateSpendBudget(
            todayUsd = BigDecimal("1.00"),
            runUsd = BigDecimal("0.05"),
            dailyLimitUsd = 1.00,
            perRunLimitUsd = 0.50
        )
        assertTrue(dailyHit.exceeded)
        assertEquals(TokenAccounting.SpendLimitKind.DAILY, dailyHit.kind)
        assertEquals(0, dailyHit.limitUsd.compareTo(BigDecimal("1.0")))

        val runHit = TokenAccounting.evaluateSpendBudget(
            todayUsd = BigDecimal("0.30"),
            runUsd = BigDecimal("0.25"),
            dailyLimitUsd = 2.00,
            perRunLimitUsd = 0.20
        )
        assertTrue(runHit.exceeded)
        assertEquals(TokenAccounting.SpendLimitKind.PER_RUN, runHit.kind)
        assertEquals(0, runHit.limitUsd.compareTo(BigDecimal("0.2")))
    }

    @Test
    fun knownUsdTotalSumsOnlyUsdKnownGlobalCharges() {
        val rows = listOf(
            UsageAttemptRecord(
                id = "1", chargeId = "c1", sessionId = "s", messageId = "m1",
                providerId = "openai", modelId = "gpt-4o", startedAt = 1000L,
                usage = TokenUsage(providerCost = "0.125", costCurrency = "USD"),
                usageReported = true, usageFinal = true, countInGlobal = true
            ),
            UsageAttemptRecord(
                id = "2", chargeId = "c2", sessionId = "s", messageId = "m2",
                providerId = "openai", modelId = "gpt-4o", startedAt = 2000L,
                usage = TokenUsage(providerCost = "0.075", costCurrency = "USD"),
                usageReported = true, usageFinal = true, countInGlobal = true
            ),
            UsageAttemptRecord(
                id = "3", chargeId = "c3", sessionId = "s", messageId = "m3",
                providerId = "other", modelId = "m", startedAt = 3000L,
                usage = TokenUsage(), usageReported = false, usageFinal = false, countInGlobal = true
            ),
            UsageAttemptRecord(
                id = "4", chargeId = "c4", sessionId = "s", messageId = "m4",
                providerId = "eurprov", modelId = "m", startedAt = 4000L,
                usage = TokenUsage(providerCost = "5.00", costCurrency = "EUR"),
                usageReported = true, usageFinal = true, countInGlobal = true
            )
        )
        assertEquals(0, TokenAccounting.knownUsdTotal(rows).compareTo(BigDecimal("0.200")))
    }

    @Test
    fun agentSettingsLegacyJsonDefaultsBudgetLimitsToZero() {
        val legacyJson = """{"maxTurns":20,"localOnlyMode":false}"""
        val decoded = json.decodeFromString(AgentSettings.serializer(), legacyJson)
        assertEquals(0.0, decoded.dailySpendLimitUsd, 1e-9)
        assertEquals(0.0, decoded.perRunSpendLimitUsd, 1e-9)
    }

    @Test
    fun voiceSilenceDetectorIgnoresPreSpeechSilenceAndTriggersAfterSpeechPause() {
        val vad = VoiceSilenceDetector(
            speechThreshold = 0.05f,
            silenceThreshold = 0.025f,
            minSpeechMs = 200L,
            silenceStopMs = 1000L
        )
        // 5 seconds of initial room noise before user speaks must NOT trigger stop
        repeat(50) {
            assertFalse(vad.onFrame(0.01f, 100L))
        }
        assertFalse(vad.detectedSpeech)

        // Single brief transient click (100ms < 200ms) must NOT arm speech detection
        assertFalse(vad.onFrame(0.20f, 100L))
        assertFalse(vad.detectedSpeech)

        // Sustained speech arms detection
        assertFalse(vad.onFrame(0.15f, 120L))
        assertFalse(vad.onFrame(0.12f, 120L))
        assertTrue(vad.detectedSpeech)

        // Brief pause (600ms) followed by more speech resets silence counter
        repeat(6) { assertFalse(vad.onFrame(0.01f, 100L)) }
        assertFalse(vad.onFrame(0.10f, 100L))

        // Full 1000ms of silence triggers clean auto-stop on the 10th frame
        repeat(9) { assertFalse(vad.onFrame(0.008f, 100L)) }
        assertTrue(vad.onFrame(0.008f, 100L))
    }

    @Test
    fun mediaEndpointMaxImagesDefaultsTo4AndClampsPerEndpointUpTo100() {
        val legacyJson = """{"id":"img1","name":"Classic","kind":"IMAGE","protocol":"OPENAI_IMAGES"}"""
        val decoded = json.decodeFromString(com.forgemind.app.data.model.MediaEndpointConfig.serializer(), legacyJson)
        assertEquals(4, decoded.maxImagesPerRequest)
        assertEquals(4, decoded.resolvedMaxImages())

        val high = decoded.copy(maxImagesPerRequest = 30).normalized()
        assertEquals(30, high.maxImagesPerRequest)
        assertEquals(30, high.resolvedMaxImages())

        val clampedHigh = decoded.copy(maxImagesPerRequest = 500).normalized()
        assertEquals(com.forgemind.app.data.model.MediaEndpointConfig.HARD_MAX_IMAGES_PER_REQUEST, clampedHigh.maxImagesPerRequest)

        val clampedLow = decoded.copy(maxImagesPerRequest = 0).normalized()
        assertEquals(1, clampedLow.maxImagesPerRequest)
    }
}
