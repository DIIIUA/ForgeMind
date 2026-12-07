package com.forgemind.app.data.backup

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.WorkManager
import com.forgemind.app.ForgeMindApp
import com.forgemind.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.IOException

class LocalBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as ForgeMindApp).container
        if (!container.databaseRecovery.awaitReady()) return Result.failure()
        val backups = container.localBackups
        val manual = inputData.getBoolean("manual", false)
        if (!backups.shouldRun(manual)) return Result.success()
        if (!manual && container.isAgentRunning) {
            backups.deferWhileBusy()
            return Result.success()
        }
        return try {
            try {
                setForeground(foreground())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // On Android 12-16, background periodic/change workers may be denied FGS promotion;
                // fall back gracefully to standard WorkManager execution.
            }
            if (manual) backups.createNow(manual = true) else backups.createAutoForWorker()
            backups.followUpIfChanged()
            Result.success()
        } catch (_: EmptyLocalSnapshot) {
            backups.followUpIfChanged()
            Result.success()
        } catch (cancelled: CancellationException) {
            if (!manual && container.isAgentRunning) {
                withContext(NonCancellable) {
                    runCatching { backups.deferWhileBusy() }
                }
                return Result.success()
            }
            withContext(NonCancellable) {
                runCatching { backups.store.update { it.copy(phase = BackupPhase.CANCELLED) } }
            }
            throw cancelled
        } catch (failure: Exception) {
            runCatching {
                android.util.Log.w(
                    "ForgeMindBackup",
                    "Local backup failed (manual=$manual, incomplete=${failure is IncompleteLocalSnapshot}): ${failure::class.java.simpleName}: ${failure.message}"
                )
            }
            backups.reportFailure(failure is IncompleteLocalSnapshot)
            if (failure is IOException && runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }
    override suspend fun getForegroundInfo(): ForegroundInfo = foreground()

    private fun foreground(): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel("local_chat_backups", applicationContext.getString(R.string.local_backup_title), NotificationManager.IMPORTANCE_LOW))
        val notification = NotificationCompat.Builder(applicationContext, "local_chat_backups")
            .setSmallIcon(R.drawable.ic_stat_forgemind).setContentTitle(applicationContext.getString(R.string.local_backup_title))
            .setContentText(applicationContext.getString(R.string.local_backup_building))
            .addAction(0, applicationContext.getString(R.string.action_cancel), WorkManager.getInstance(applicationContext).createCancelPendingIntent(id))
            .setOngoing(true).build()
        return ForegroundInfo((id.hashCode() and Int.MAX_VALUE).coerceAtLeast(1), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
}
