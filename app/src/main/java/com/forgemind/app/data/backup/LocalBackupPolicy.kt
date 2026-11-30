package com.forgemind.app.data.backup

import kotlinx.serialization.Serializable

@Serializable
data class LocalBackupConfig(val enabled: Boolean = true, val intervalHours: Int = 6, val revision: Long = 0) {
    fun validate() { require(intervalHours in 1..168) { "Интервал: от 1 до 168 часов" } }
}

@Serializable
data class LocalBackupStatus(val phase: BackupPhase = BackupPhase.IDLE, val attemptedAt: Long = 0,
    val lastSuccessAt: Long = 0, val bytes: Long = 0, val filename: String = "", val error: String = "")

object LocalBackupPolicy {
    const val MIN_CHANGE_INTERVAL_MS = 10 * 60_000L
    const val CHANGE_DELAY_MS = 30_000L
    fun changeDelay(now: Long, lastSuccess: Long): Long {
        if (lastSuccess <= 0) return CHANGE_DELAY_MS
        // A backwards wall clock must not postpone the backup indefinitely.
        val elapsed = if (now <= lastSuccess) 0L else (now - lastSuccess).coerceAtLeast(0)
        return (MIN_CHANGE_INTERVAL_MS - elapsed).coerceAtLeast(CHANGE_DELAY_MS)
    }
    fun shouldRun(manual: Boolean, config: LocalBackupConfig, dirty: Boolean, lastSuccess: Long, now: Long): Boolean =
        manual || config.enabled && (dirty || lastSuccess <= 0 ||
            now >= lastSuccess && now - lastSuccess >= config.intervalHours * 3_600_000L)
}
