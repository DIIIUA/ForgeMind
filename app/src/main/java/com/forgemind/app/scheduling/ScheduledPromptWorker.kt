package com.forgemind.app.scheduling

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.forgemind.app.ForgeMindApp
import com.forgemind.app.MainActivity
import com.forgemind.app.R
import com.forgemind.app.data.model.ConversationBranching
import kotlinx.coroutines.*

class ScheduledPromptWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val name = inputData.getString("task_name").orEmpty().ifBlank {
            applicationContext.getString(R.string.chat_menu_schedules)
        }
        return foreground(name, null)
    }

    override suspend fun doWork(): Result {
        val c = (applicationContext as ForgeMindApp).container
        if (!c.databaseRecovery.awaitReady()) return Result.retry()
        val task = c.conversationFeatures.schedules.value.firstOrNull { it.id == inputData.getString("task_id") }
            ?: return Result.success()
        val runNowNonce = inputData.getString("run_now_nonce")?.takeIf { it.isNotBlank() }
        val isRunNow = runNowNonce != null
        if (!isRunNow) {
            if (!task.enabled || task.revision != inputData.getLong("revision", -1) || task.nextRunAt != inputData.getLong("due", -1)) {
                return Result.success()
            }
            if (!c.conversationFeatures.canRunSchedule(task.id)) {
                c.schedules.markBlockedByEdition(task, applicationContext.getString(R.string.sched_err_demo_cap))
                return Result.success()
            }
        } else if (task.revision != inputData.getLong("revision", -1)) {
            return Result.success()
        }

        val session = c.db.sessionDao().getById(task.sessionId)
        if (session == null) {
            c.schedules.disableOrphaned(task, applicationContext.getString(R.string.sched_err_chat_deleted))
            return Result.success()
        }
        if (c.agentEngine.isRunning.value) return Result.retry()

        val occurrence = if (isRunNow) "${task.id}:now:$runNowNonce" else SchedulePolicy.occurrence(task)
        if (!c.conversationFeatures.claimRun(ScheduledRun(occurrence, task.id))) {
            if (!isRunNow) {
                if (c.conversationFeatures.runStatus(occurrence) == "DONE") c.schedules.advance(task, true)
                else c.conversationFeatures.replaceSchedule(
                    task.copy(
                        enabled = false,
                        nextRunAt = 0,
                        lastStatus = SchedulePolicy.STATUS_NEEDS_REVIEW,
                        lastError = "Предыдущий запуск прервался; результат неизвестен. Автоматический повтор не выполнен."
                    ),
                    task.revision
                )
            }
            return Result.success()
        }
        var started = false
        try {
            c.settingsRepo.loadAll()
            // On Android 14-16 (targetSdk 36), background dataSync FGS promotion may be rejected by OS policy;
            // fall back cleanly to standard WorkManager execution instead of aborting/disabling the task.
            runCatching { setForeground(foreground(task.name, task.sessionId)) }
            val completion = CompletableDeferred<Boolean>()
            started = c.agentEngine.tryScheduledTurn(
                runId = occurrence,
                sessionId = task.sessionId,
                text = task.prompt,
                manageForegroundService = false
            ) { completion.complete(it) }
            if (!started) {
                c.conversationFeatures.releaseUnstartedRun(occurrence)
                return Result.retry()
            }
            c.conversationFeatures.replaceSchedule(
                task.copy(lastStatus = SchedulePolicy.STATUS_RUNNING, lastRunAt = System.currentTimeMillis()),
                task.revision
            )
            val completed = withTimeout(25 * 60 * 1000L) { completion.await() }
            val freshSession = c.db.sessionDao().getById(task.sessionId)
            val activeBranch = ConversationBranching.resolve(
                c.db.messageDao().getForSession(task.sessionId),
                freshSession?.branchSelectionsJson.orEmpty()
            ).activeMessages
            val lastReply = activeBranch.lastOrNull { it.role == "ASSISTANT" }
            val success = completed && lastReply != null && !lastReply.isError
            val errMsg = if (success) "" else "Ход остановлен или завершился ошибкой. См. чат."
            c.conversationFeatures.finishRun(occurrence, if (success) "DONE" else "FAILED")
            if (isRunNow) c.schedules.recordRunNowResult(task, success, errMsg)
            else c.schedules.advance(task, success, errMsg)
            return Result.success()
        } catch (_: TimeoutCancellationException) {
            if (started) c.agentEngine.cancelScheduledTurn(occurrence)
            withContext(NonCancellable) {
                val timeoutMsg = applicationContext.getString(R.string.sched_err_timeout)
                c.conversationFeatures.finishRun(occurrence, "FAILED")
                if (isRunNow) c.schedules.recordRunNowResult(task, false, timeoutMsg)
                else c.schedules.advance(task, false, timeoutMsg)
            }
            return Result.success()
        } catch (cancelled: CancellationException) {
            if (started) c.agentEngine.cancelScheduledTurn(occurrence)
            withContext(NonCancellable) {
                c.conversationFeatures.finishRun(occurrence, "INTERRUPTED")
                val current = c.conversationFeatures.schedules.value.firstOrNull { it.id == task.id }
                if (!isRunNow && current?.revision == task.revision) {
                    c.conversationFeatures.replaceSchedule(
                        current.copy(
                            enabled = false,
                            nextRunAt = 0,
                            lastStatus = SchedulePolicy.STATUS_INTERRUPTED,
                            lastError = "Автоматический повтор отключён. Проверьте чат перед новым запуском."
                        ),
                        task.revision
                    )
                }
            }
            throw cancelled
        } catch (failure: Exception) {
            if (started) c.agentEngine.cancelScheduledTurn(occurrence)
            c.conversationFeatures.finishRun(occurrence, "FAILED")
            val msg = failure.message.orEmpty().take(500)
            if (isRunNow) c.schedules.recordRunNowResult(task, false, msg)
            else c.schedules.advance(task, false, msg)
            return Result.failure()
        }
    }

    private fun foreground(name: String, sessionId: String?): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                "scheduled_tasks",
                applicationContext.getString(R.string.sched_notif_channel),
                NotificationManager.IMPORTANCE_LOW
            )
        )
        val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (!sessionId.isNullOrBlank()) putExtra("session_id", sessionId)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent = PendingIntent.getActivity(applicationContext, 39001, openIntent, piFlags)
        val notification = NotificationCompat.Builder(applicationContext, "scheduled_tasks")
            .setSmallIcon(R.drawable.ic_stat_forgemind)
            .setContentTitle(name)
            .setContentText(applicationContext.getString(R.string.sched_notif_running))
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(39001, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(39001, notification)
        }
    }
}
