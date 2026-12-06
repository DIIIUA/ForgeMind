package com.forgemind.app.data.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.forgemind.app.ForgeMindApp
import com.forgemind.app.R
import kotlinx.coroutines.CancellationException

class HistorySyncWorker(context:Context,parameters:WorkerParameters):CoroutineWorker(context,parameters) {
    override suspend fun doWork():Result {
        val ticket=try{HistorySyncWorkTicket(inputData.getString(HistorySyncWork.SLOT).orEmpty(),
            inputData.getLong(HistorySyncWork.REVISION,0),inputData.getBoolean(HistorySyncWork.IS_MANUAL,false),
            inputData.getString(HistorySyncWork.GENERATION),inputData.getString(HistorySyncWork.EPOCH)).also{it.validate()}}
            catch(_:IllegalArgumentException){return Result.failure()}
        val container=(applicationContext as ForgeMindApp).container
        if(!container.databaseRecovery.awaitReady())return Result.failure()
        val manager=container.historySync
        val profile=manager.active()
        if(HistorySyncWorkPolicy.decide(ticket,profile)!=HistorySyncWorkDecision.RUN)return Result.success()
        val decision=try {
            val id=inputData.getString(HistorySyncWork.CHOICE_ID)
            val hash=inputData.getString(HistorySyncWork.CHOICE_SHA)
            if(id==null && hash==null)null else HistorySyncDecisionRef(checkNotNull(id),checkNotNull(hash)).also{it.validate()}
        }catch(_:Exception){return Result.failure()}
        if(!ticket.manual)try {
            if(manager.hasPendingReview(checkNotNull(profile)))return Result.success(androidx.work.workDataOf("needs_review" to true))
        }catch(_:Exception){manager.reportWorkFailure(HistorySyncReviewUnavailable());return Result.failure()}
        return try {
            try {
                setForeground(foreground())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // On Android 12-16, background periodic sync workers may be denied FGS promotion.
            }
            manager.synchronize(expected=checkNotNull(profile),decision=decision)
            Result.success()
        }catch(_:HistorySyncOutdated){Result.success()}
        catch(_:HistorySyncConflicts){Result.success(androidx.work.workDataOf("needs_review" to true))}
        catch(_:HistorySyncStalePreview){Result.success(androidx.work.workDataOf("needs_review" to true))}
        catch(_:HistorySyncInvalidSelection){Result.success(androidx.work.workDataOf("needs_review" to true))}
        catch(cancelled:CancellationException){throw cancelled}
        catch(error:Exception) {
            val retry=HistorySyncWorkPolicy.retry(error,runAttemptCount)
            manager.reportWorkFailure(error,retry)
            if(retry)Result.retry() else Result.failure()
        }
    }
    override suspend fun getForegroundInfo():ForegroundInfo=foreground()

    private fun foreground():ForegroundInfo {
        val notifications=applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notifications.createNotificationChannel(NotificationChannel("history_sync",applicationContext.getString(R.string.history_sync_title),NotificationManager.IMPORTANCE_LOW))
        val cancel=WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        val notification=NotificationCompat.Builder(applicationContext,"history_sync").setSmallIcon(R.drawable.ic_stat_forgemind)
            .setContentTitle(applicationContext.getString(R.string.history_sync_title))
            .setContentText(applicationContext.getString(R.string.history_sync_running))
            .addAction(0,applicationContext.getString(R.string.action_cancel),cancel).setOngoing(true).build()
        return ForegroundInfo((id.hashCode() and Int.MAX_VALUE).coerceAtLeast(1),notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
}
