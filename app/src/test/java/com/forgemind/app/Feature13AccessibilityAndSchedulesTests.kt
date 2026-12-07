package com.forgemind.app

import com.forgemind.app.accessibility.ForgeAccessibilityService
import com.forgemind.app.accessibility.ForgeOverlayShield
import com.forgemind.app.accessibility.ScreenGesturePolicy
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.scheduling.SchedulePolicy
import com.forgemind.app.scheduling.ScheduleService
import com.forgemind.app.scheduling.ScheduledPrompt
import com.forgemind.app.setup.LocalAdbPolicy
import com.forgemind.app.setup.PermissionAuthorizationStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

class Feature13AccessibilityAndSchedulesTests {

    @Test
    fun `withOverlaysHiddenForCapture restores overlays on cancellation and serializes concurrent captures`() = runBlocking {
        var hidden = false
        var restoreCalls = 0
        val hideEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            ForgeOverlayShield.withOverlaysHiddenForCapture(
                hide = { hidden = true; hideEntered.complete(Unit); true },
                restore = { hidden = false; restoreCalls++ },
                settleDelayMs = 200L,
                dispatcher = Dispatchers.Default
            ) {
                delay(5_000L)
            }
        }
        kotlinx.coroutines.withTimeout(5_000L) { hideEntered.await() }
        job.cancel()
        job.join()
        assertFalse("Overlays must never remain hidden after caller cancellation", hidden)
        assertEquals(1, restoreCalls)

        // Verify Mutex serializes overlapping capture calls so restore #1 never shows overlays during capture #2
        val activeCount = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val a = async(Dispatchers.Default) {
            ForgeOverlayShield.withOverlaysHiddenForCapture(
                hide = { true },
                restore = {},
                settleDelayMs = 0L,
                dispatcher = Dispatchers.Default
            ) {
                val cur = activeCount.incrementAndGet()
                maxConcurrent.accumulateAndGet(cur, ::maxOf)
                delay(80L)
                activeCount.decrementAndGet()
            }
        }
        val b = async(Dispatchers.Default) {
            ForgeOverlayShield.withOverlaysHiddenForCapture(
                hide = { true },
                restore = {},
                settleDelayMs = 0L,
                dispatcher = Dispatchers.Default
            ) {
                val cur = activeCount.incrementAndGet()
                maxConcurrent.accumulateAndGet(cur, ::maxOf)
                delay(80L)
                activeCount.decrementAndGet()
            }
        }
        a.await()
        b.await()
        assertEquals("Concurrent screen captures must be serialized", 1, maxConcurrent.get())
    }

    @Test
    fun `sensitive credential detector masks passwords, API 34 dataSensitive, OTP, PIN, CVV without false positives`() {
        assertTrue(ForgeAccessibilityService.isSensitiveCredentialField(isPassword = true))
        assertTrue(ForgeAccessibilityService.isSensitiveCredentialField(isPassword = false, isDataSensitive = true))
        assertTrue(ForgeAccessibilityService.isSensitiveCredentialField(isPassword = false, autofillHints = arrayOf("smsOTPCode")))
        assertTrue(ForgeAccessibilityService.isSensitiveCredentialField(isPassword = false, autofillHints = arrayOf("creditCardSecurityCode")))
        assertTrue(ForgeAccessibilityService.isSensitiveCredentialField(isPassword = false, viewResourceId = "com.bank.app:id/input_pin_code"))
        assertTrue(ForgeAccessibilityService.isSensitiveCredentialField(isPassword = false, viewResourceId = "com.app:id/totp_input"))
        assertTrue(ForgeAccessibilityService.isSensitiveCredentialField(isPassword = false, viewResourceId = "com.app:id/cvv_field"))
        assertFalse(ForgeAccessibilityService.isSensitiveCredentialField(isPassword = false, viewResourceId = "com.app:id/search_query"))
        assertFalse(ForgeAccessibilityService.isSensitiveCredentialField(isPassword = false, viewResourceId = "com.app:id/message_text"))
    }

    @Test
    fun `computeSafeScrollSwipe produces legal non-tap swipes even for tiny elements and ScreenGesturePolicy validates points`() {
        val (s1, e1) = ForgeAccessibilityService.computeSafeScrollSwipe(
            boundsTop = 500,
            boundsBottom = 520,
            screenHeight = 2400,
            minimumDistance = 72f,
            forward = true
        )
        ScreenGesturePolicy.swipe(540f, s1, 540f, e1, 1080, 2400, 72f)
        assertTrue("Forward scroll must swipe upward (startY > endY)", s1 > e1)

        val (s2, e2) = ForgeAccessibilityService.computeSafeScrollSwipe(
            boundsTop = 200,
            boundsBottom = 1800,
            screenHeight = 2400,
            minimumDistance = 72f,
            forward = false
        )
        ScreenGesturePolicy.swipe(540f, s2, 540f, e2, 1080, 2400, 72f)
        assertTrue("Backward scroll must swipe downward (endY > startY)", e2 > s2)

        assertTrue(runCatching { ScreenGesturePolicy.point(-1f, 100f, 1080, 2400) }.isFailure)
        assertTrue(runCatching { ScreenGesturePolicy.point(Float.NaN, 100f, 1080, 2400) }.isFailure)
        assertTrue(runCatching { ScreenGesturePolicy.point(1080f, 100f, 1080, 2400) }.isFailure)
        ScreenGesturePolicy.point(0f, 0f, 1080, 2400)
    }

    @Test
    fun `rebind strings, LocalAdbPolicy dedup, runtime state, and MCP Host screen gating remain consistent`() {
        val raw = "net.dinglisch.android.taskerm/.MyAccessibilityService:com.forgemind.app/.accessibility.ForgeAccessibilityService"
        val pair = ForgeAccessibilityService.computeRebindServiceStrings(raw, "com.forgemind.app")
        assertNotNull(pair)
        assertEquals("net.dinglisch.android.taskerm/.MyAccessibilityService", pair!!.first)
        assertTrue(pair.second.contains("com.forgemind.app/com.forgemind.app.accessibility.ForgeAccessibilityService"))
        assertNull(ForgeAccessibilityService.computeRebindServiceStrings("net.dinglisch.android.taskerm/.MyAccessibilityService", "com.forgemind.app"))

        val deduped = LocalAdbPolicy.accessibilityServices(
            existing = raw,
            component = "com.forgemind.app/com.forgemind.app.accessibility.ForgeAccessibilityService"
        )
        val entries = deduped.split(':')
        assertEquals(2, entries.size)
        assertEquals("net.dinglisch.android.taskerm/.MyAccessibilityService", entries[0])
        assertEquals("com.forgemind.app/com.forgemind.app.accessibility.ForgeAccessibilityService", entries[1])

        assertEquals(
            PermissionAuthorizationStore.Companion.AccessibilityRuntimeState.CONNECTED,
            PermissionAuthorizationStore.accessibilityRuntimeState(isServiceConnected = true, isListedInSecureSettings = false)
        )
        assertEquals(
            PermissionAuthorizationStore.Companion.AccessibilityRuntimeState.AUTHORIZED_DISCONNECTED,
            PermissionAuthorizationStore.accessibilityRuntimeState(isServiceConnected = false, isListedInSecureSettings = true)
        )
        assertEquals(
            PermissionAuthorizationStore.Companion.AccessibilityRuntimeState.DISABLED,
            PermissionAuthorizationStore.accessibilityRuntimeState(isServiceConnected = false, isListedInSecureSettings = false)
        )

        assertTrue("screen_act_tag" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)
        assertTrue("screen_act_batch" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)
        assertTrue("screen_capture" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)
        assertTrue("schedule_manage" in AgentToolRegistry.SHELL_AND_WRITE_HOST_TOOLS)
    }

    @Test
    fun `SchedulePolicy trims whitespace, normalizes H_mm, handles fall-back DST, and advance guards early wake`() {
        val unnormalized = ScheduledPrompt(
            id = " t1 ",
            sessionId = " s1 ",
            name = " Morning check ",
            prompt = " Summarize inbox ",
            kind = " DAILY ",
            dateTime = " 9:05 ",
            timeZone = " Europe/Berlin "
        )
        val norm = SchedulePolicy.normalize(unnormalized)
        assertEquals("daily", norm.kind)
        assertEquals("09:05", norm.dateTime)
        assertEquals("Europe/Berlin", norm.timeZone)
        SchedulePolicy.validate(unnormalized)

        // Fall-back DST ambiguous hour in Europe/Berlin (2026-10-25 02:30 occurs twice: UTC+2 and UTC+1)
        val beforeFallback = Instant.parse("2026-10-24T23:00:00Z").toEpochMilli()
        val dstTask = ScheduledPrompt("dst", "s1", "DST", "Check", kind = "daily", dateTime = "02:30", timeZone = "Europe/Berlin")
        val nextDst = SchedulePolicy.next(dstTask, beforeFallback)
        assertEquals(Instant.parse("2026-10-25T00:30:00Z").toEpochMilli(), nextDst)

        // Early wake / clock skew: nowMs is 3 seconds BEFORE current.nextRunAt -> advance MUST roll to tomorrow & bump revision!
        val scheduledDue = Instant.parse("2026-11-18T08:00:00Z").toEpochMilli() // 09:00 Berlin
        val earlyNow = scheduledDue - 3_000L
        val dailyActive = ScheduledPrompt(
            id = "d1",
            sessionId = "s1",
            name = "Daily",
            prompt = "Run",
            kind = "daily",
            dateTime = "09:00",
            timeZone = "Europe/Berlin",
            enabled = true,
            revision = 4,
            nextRunAt = scheduledDue
        )
        val advancedDaily = ScheduleService.computeAdvancedSchedule(dailyActive, success = true, nowMs = earlyNow)
        assertEquals(5L, advancedDaily.revision)
        assertTrue(advancedDaily.enabled)
        assertEquals(Instant.parse("2026-11-19T08:00:00Z").toEpochMilli(), advancedDaily.nextRunAt)
        assertEquals(SchedulePolicy.STATUS_DONE, advancedDaily.lastStatus)

        // One-shot advance disables, clears nextRunAt, and bumps revision
        val onceActive = dailyActive.copy(id = "o1", kind = "once", dateTime = "2026-11-18T09:00:00")
        val advancedOnce = ScheduleService.computeAdvancedSchedule(onceActive, success = false, error = "timeout", nowMs = scheduledDue)
        assertFalse(advancedOnce.enabled)
        assertEquals(0L, advancedOnce.nextRunAt)
        assertEquals(5L, advancedOnce.revision)
        assertEquals(SchedulePolicy.STATUS_FAILED, advancedOnce.lastStatus)
        assertEquals("timeout", advancedOnce.lastError)

        // Clear validation error codes
        val badDailyErr = runCatching {
            SchedulePolicy.validate(unnormalized.copy(dateTime = "25:99"))
        }.exceptionOrNull()?.message.orEmpty()
        assertTrue(badDailyErr.startsWith("INVALID_TIME_DAILY:"))

        val badZoneErr = runCatching {
            SchedulePolicy.validate(unnormalized.copy(timeZone = "Mars/Olympus"))
        }.exceptionOrNull()?.message.orEmpty()
        assertTrue(badZoneErr.startsWith("INVALID_TIME_ZONE:"))
    }
}
