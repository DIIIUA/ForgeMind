package com.forgemind.app

import com.forgemind.app.data.backup.*
import org.junit.Assert.*
import org.junit.Test

class LocalBackupPolicyTests {
    @Test fun localCopiesAreEnabledByDefaultWithoutRemoteConfiguration() {
        assertTrue(LocalBackupConfig().enabled)
        LocalBackupConfig().validate()
        assertEquals(6, LocalBackupConfig().intervalHours)
        assertFalse(WebDavBackupConfig().enabled)
    }
    @Test fun manualCopyStillWorksWhenAutomaticCopiesAreDisabled() {
        val config = LocalBackupConfig(enabled = false)
        assertTrue(LocalBackupPolicy.shouldRun(true, config, false, 100, 101))
        assertFalse(LocalBackupPolicy.shouldRun(false, config, true, 0, 101))
    }
    @Test fun unchangedFreshDataDoesNotProduceRepeatedAutomaticCopies() {
        assertFalse(LocalBackupPolicy.shouldRun(false, LocalBackupConfig(), false, 1_000, 2_000))
        assertTrue(LocalBackupPolicy.shouldRun(false, LocalBackupConfig(), true, 1_000, 2_000))
    }
    @Test fun firstRunAndPeriodicReconciliationRemainAvailable() {
        assertTrue(LocalBackupPolicy.shouldRun(false, LocalBackupConfig(), false, 0, 50))
        assertTrue(LocalBackupPolicy.shouldRun(false, LocalBackupConfig(intervalHours = 1), false, 1_000, 3_601_000))
    }
    @Test fun changedDataHasOneBoundedDelayInsteadOfAnEverResetDebounce() {
        assertEquals(30_000L, LocalBackupPolicy.changeDelay(100, 0))
        assertEquals(599_000L, LocalBackupPolicy.changeDelay(2_000, 1_000))
        assertEquals(30_000L, LocalBackupPolicy.changeDelay(601_001, 1_000))
    }
    @Test fun backwardsClockCannotPostponeChangedDataIndefinitely() {
        assertEquals(600_000L, LocalBackupPolicy.changeDelay(1, Long.MAX_VALUE))
        assertTrue(LocalBackupPolicy.shouldRun(false, LocalBackupConfig(), true, Long.MAX_VALUE, 1))
    }
    @Test fun largeForwardClockStillAllowsImmediateReconciliation() {
        assertEquals(30_000L, LocalBackupPolicy.changeDelay(Long.MAX_VALUE, 1))
        assertTrue(LocalBackupPolicy.shouldRun(false, LocalBackupConfig(), false, 1, Long.MAX_VALUE))
    }
    @Test fun invalidIntervalIsRejected() {
        for (hours in listOf(-1, 0, 169, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { LocalBackupConfig(intervalHours = hours).validate() }
        }
        LocalBackupConfig(intervalHours = 1).validate(); LocalBackupConfig(intervalHours = 168).validate()
    }
    @Test fun failedBackupEnforcesCooldownBeforeNextChangeRetry() {
        val recentFailure = LocalBackupStatus(
            phase = BackupPhase.FAILED,
            attemptedAt = 100_000L,
            lastSuccessAt = 0L,
            error = "incomplete"
        )
        assertEquals(
            LocalBackupPolicy.FAILURE_COOLDOWN_MS - 10_000L,
            LocalBackupPolicy.nextChangeDelay(110_000L, recentFailure)
        )
        // Once the cooldown expires, changeDelay resumes normally.
        assertEquals(
            LocalBackupPolicy.CHANGE_DELAY_MS,
            LocalBackupPolicy.nextChangeDelay(100_000L + LocalBackupPolicy.FAILURE_COOLDOWN_MS + 1L, recentFailure)
        )
        // Backwards wall clock stays bounded by FAILURE_COOLDOWN_MS.
        assertEquals(
            LocalBackupPolicy.FAILURE_COOLDOWN_MS,
            LocalBackupPolicy.nextChangeDelay(1L, recentFailure.copy(attemptedAt = Long.MAX_VALUE))
        )
        // Non-failed status matches changeDelay exactly.
        val ok = LocalBackupStatus(phase = BackupPhase.SUCCEEDED, attemptedAt = 100_000L, lastSuccessAt = 100_000L)
        assertEquals(
            LocalBackupPolicy.changeDelay(110_000L, 100_000L),
            LocalBackupPolicy.nextChangeDelay(110_000L, ok)
        )
    }
}
