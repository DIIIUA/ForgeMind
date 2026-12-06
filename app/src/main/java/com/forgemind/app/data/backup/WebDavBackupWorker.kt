package com.forgemind.app.data.backup

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.forgemind.app.ForgeMindApp
import com.forgemind.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.IOException

class WebDavBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as ForgeMindApp).container
        if (!container.databaseRecovery.awaitReady()) return Result.failure()
        val backups = container.webDavBackups
        val config = backups.store.config.value
        if (!config.enabled && !inputData.getBoolean("manual", false)) return Result.success()
        return try {
            try {
                setForeground(foreground())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // On Android 12-16, background periodic workers may be denied FGS promotion.
            }
            backups.backup(config, manual = inputData.getBoolean("manual", false))
            Result.success()
        } catch (_: EmptyLocalSnapshot) {
            backups.store.update(config.revision) { it.copy(phase = BackupPhase.IDLE, error = "") }
            Result.success()
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                backups.store.update(config.revision) { it.copy(phase = BackupPhase.CANCELLED) }
            }
            throw cancelled
        } catch (failure: Exception) {
            val retryable = when (failure) {
                is WebDavFailure -> failure.retryable
                is IOException -> true
                else -> false
            }
            val retry = retryable && runAttemptCount < 2
            backups.store.update(config.revision) { it.copy(phase = if(retry) BackupPhase.QUEUED else BackupPhase.FAILED,
                error = when (failure) {
                    is WebDavFailure -> failure.message.orEmpty()
                    is kotlinx.serialization.SerializationException -> applicationContext.getString(R.string.webdav_backup_failure)
                    is IllegalArgumentException, is IllegalStateException -> failure.message.orEmpty().take(300)
                    else -> applicationContext.getString(R.string.webdav_backup_failure)
                }) }
            if (retry) Result.retry() else Result.failure()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foreground()

    private fun foreground(): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel("chat_backups", applicationContext.getString(R.string.webdav_title), NotificationManager.IMPORTANCE_LOW))
        val cancel = androidx.work.WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        val notification = NotificationCompat.Builder(applicationContext, "chat_backups")
            .setSmallIcon(R.drawable.ic_stat_forgemind).setContentTitle(applicationContext.getString(R.string.webdav_title))
            .setContentText(applicationContext.getString(R.string.webdav_notification))
            .addAction(0, applicationContext.getString(R.string.action_cancel), cancel).setOngoing(true).build()
        return ForegroundInfo((id.hashCode() and Int.MAX_VALUE).coerceAtLeast(1), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
}
