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
import com.forgemind.app.AppContainer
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
        val outcome = executeOccurrence(
            appContext = applicationContext,
            c = c,
            taskId = inputData.getString("task_id").orEmpty(),
            expectedRevision = inputData.getLong("revision", -1L),
            expectedDue = inputData.getLong("due", -1L),
            runNowNonce = inputData.getString("run_now_nonce")?.takeIf { it.isNotBlank() },
            cancelRedundantWork = false,
            promoteForeground = { name, sid -> runCatching { setForeground(foreground(name, sid)) } }
        )
        return when (outcome) {
            ExecutionOutcome.DONE -> Result.success()
            ExecutionOutcome.DEFERRED_BUSY, ExecutionOutcome.STORAGE_NOT_READY -> Result.retry()
            ExecutionOutcome.FAILED -> Result.failure()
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
        val cancelIntent = androidx.work.WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        val notification = NotificationCompat.Builder(applicationContext, "scheduled_tasks")
            .setSmallIcon(R.drawable.ic_stat_forgemind)
            .setContentTitle(name)
            .setContentText(applicationContext.getString(R.string.sched_notif_running))
            .setContentIntent(pendingIntent)
            .addAction(android.R.drawable.ic_media_pause, applicationContext.getString(R.string.action_stop), cancelIntent)
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(39001, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(39001, notification)
        }
    }

    enum class ExecutionOutcome { DONE, DEFERRED_BUSY, STORAGE_NOT_READY, FAILED }

    companion object {
        /**
         * Shared atomic execution pipeline used by BOTH [ScheduledPromptWorker] (WorkManager) and
         * immediate in-process FIFO queue draining in [ScheduleService.onAgentIdle].
         *
         * Guarantees:
         * - Overlapping runs are NEVER cancelled or dropped; they enter the durable FIFO queue (`STATUS_QUEUED`)
         *   and execute automatically in order once the active run finishes.
         * - Atomic `claimRun(occurrence)` prevents double-execution between WorkManager and in-process drain.
         * - Cancellation BEFORE the turn actually starts never disables the schedule.
         */
        suspend fun executeOccurrence(
            appContext: Context,
            c: AppContainer,
            taskId: String,
            expectedRevision: Long,
            expectedDue: Long,
            runNowNonce: String?,
            cancelRedundantWork: Boolean,
            promoteForeground: suspend (name: String, sessionId: String?) -> Unit = { _, _ -> }
        ): ExecutionOutcome {
            if (!c.databaseRecovery.awaitReady()) return ExecutionOutcome.STORAGE_NOT_READY
            val task = c.conversationFeatures.schedules.value.firstOrNull { it.id == taskId }
                ?: return ExecutionOutcome.DONE
            val isRunNow = !runNowNonce.isNullOrBlank()
            val occurrence = if (isRunNow) "${task.id}:now:$runNowNonce" else SchedulePolicy.occurrence(task)

            if (!isRunNow) {
                if (!task.enabled || task.revision != expectedRevision || task.nextRunAt != expectedDue) {
                    c.conversationFeatures.removePendingScheduleRun(occurrence)
                    return ExecutionOutcome.DONE
                }
                if (!c.conversationFeatures.canRunSchedule(task.id)) {
                    c.conversationFeatures.removePendingScheduleRun(occurrence)
                    c.schedules.markBlockedByEdition(task, appContext.getString(R.string.sched_err_demo_cap))
                    return ExecutionOutcome.DONE
                }
            } else if (task.revision != expectedRevision) {
                c.conversationFeatures.removePendingScheduleRun(occurrence)
                return ExecutionOutcome.DONE
            }

            val session = c.db.sessionDao().getById(task.sessionId)
            if (session == null) {
                c.conversationFeatures.removePendingScheduleRun(occurrence)
                c.schedules.disableOrphaned(task, appContext.getString(R.string.sched_err_chat_deleted))
                return ExecutionOutcome.DONE
            }

            // If another run is currently active, enqueue into the persistent FIFO queue instead of cancelling.
            if (c.agentEngine.isRunning.value) {
                c.schedules.enqueueDeferredOnBusy(task, occurrence, expectedDue.takeIf { it > 0 } ?: task.nextRunAt, isRunNow)
                return ExecutionOutcome.DEFERRED_BUSY
            }

            // Transition any pre-recorded QUEUED placeholder for this occurrence into an atomically claimed STARTED run.
            if (c.conversationFeatures.runStatus(occurrence) == SchedulePolicy.STATUS_QUEUED) {
                c.conversationFeatures.releaseUnstartedRun(occurrence)
            }
            if (!c.conversationFeatures.claimRun(ScheduledRun(occurrence, task.id, isRunNow = isRunNow, resultSessionId = task.sessionId))) {
                c.conversationFeatures.removePendingScheduleRun(occurrence)
                if (!isRunNow) {
                    val existingStatus = c.conversationFeatures.runStatus(occurrence)
                    if (existingStatus == "DONE") {
                        c.schedules.advance(task, true)
                    } else if (existingStatus != "STARTED") {
                        c.conversationFeatures.replaceSchedule(
                            task.copy(
                                enabled = false,
                                nextRunAt = 0,
                                lastStatus = SchedulePolicy.STATUS_NEEDS_REVIEW,
                                lastError = "Предыдущий запуск прервался; результат неизвестен. Автоматический повтор не выполнен."
                            ),
                            task.revision
                        )
                    }
                }
                return ExecutionOutcome.DONE
            }

            // Claimed successfully: remove from FIFO pending queue and cancel any redundant WorkManager retry copy.
            c.conversationFeatures.removePendingScheduleRun(occurrence)
            if (cancelRedundantWork) {
                runCatching { WorkManager.getInstance(appContext).cancelUniqueWork(occurrence) }
            }

            var started = false
            try {
                c.settingsRepo.loadAll()
                // On Android 14-16 (targetSdk 36), background dataSync FGS promotion may be rejected by OS policy;
                // fall back cleanly to standard coroutine/WorkManager execution instead of aborting/disabling the task.
                runCatching { promoteForeground(task.name, task.sessionId) }
                val completion = CompletableDeferred<Boolean>()
                started = c.agentEngine.tryScheduledTurn(
                    runId = occurrence,
                    sessionId = task.sessionId,
                    text = task.prompt,
                    manageForegroundService = false
                ) { completion.complete(it) }
                if (!started) {
                    // Race: another turn began between isRunning check and lock acquisition -> put back into FIFO queue!
                    c.conversationFeatures.releaseUnstartedRun(occurrence)
                    c.schedules.enqueueDeferredOnBusy(task, occurrence, expectedDue.takeIf { it > 0 } ?: task.nextRunAt, isRunNow)
                    return ExecutionOutcome.DEFERRED_BUSY
                }
                c.conversationFeatures.replaceSchedule(
                    task.copy(
                        lastStatus = SchedulePolicy.STATUS_RUNNING,
                        lastRunAt = System.currentTimeMillis(),
                        lastRunId = occurrence,
                        blockedReason = ""
                    ),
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
                val resMsgId = lastReply?.id.orEmpty()
                c.conversationFeatures.finishRun(
                    id = occurrence,
                    status = if (success) "DONE" else "FAILED",
                    error = errMsg,
                    resultSessionId = task.sessionId,
                    resultMessageId = resMsgId
                )
                if (isRunNow) {
                    c.schedules.recordRunNowResult(task, success, errMsg, runId = occurrence, resultSessionId = task.sessionId, resultMessageId = resMsgId)
                } else {
                    c.schedules.advance(task, success, errMsg, runId = occurrence, resultSessionId = task.sessionId, resultMessageId = resMsgId)
                }
                return ExecutionOutcome.DONE
            } catch (_: TimeoutCancellationException) {
                if (started) c.agentEngine.cancelScheduledTurn(occurrence)
                withContext(NonCancellable) {
                    val timeoutMsg = appContext.getString(R.string.sched_err_timeout)
                    c.conversationFeatures.finishRun(occurrence, "FAILED", error = timeoutMsg, resultSessionId = task.sessionId)
                    if (isRunNow) c.schedules.recordRunNowResult(task, false, timeoutMsg, runId = occurrence, resultSessionId = task.sessionId)
                    else c.schedules.advance(task, false, timeoutMsg, runId = occurrence, resultSessionId = task.sessionId)
                }
                return ExecutionOutcome.DONE
            } catch (cancelled: CancellationException) {
                if (started) {
                    c.agentEngine.cancelScheduledTurn(occurrence)
                    withContext(NonCancellable) {
                        c.conversationFeatures.finishRun(occurrence, "INTERRUPTED", resultSessionId = task.sessionId)
                        val current = c.conversationFeatures.schedules.value.firstOrNull { it.id == task.id }
                        if (!isRunNow && current?.revision == task.revision) {
                            c.conversationFeatures.replaceSchedule(
                                current.copy(
                                    enabled = false,
                                    nextRunAt = 0,
                                    lastStatus = SchedulePolicy.STATUS_INTERRUPTED,
                                    lastError = "Автоматический повтор отключён. Проверьте чат перед новым запуском.",
                                    lastRunId = occurrence,
                                    blockedReason = ""
                                ),
                                task.revision
                            )
                        }
                    }
                } else {
                    // Cancelled before the turn actually started: release unstarted claim and keep the schedule intact.
                    withContext(NonCancellable) {
                        c.conversationFeatures.releaseUnstartedRun(occurrence)
                    }
                }
                throw cancelled
            } catch (failure: Exception) {
                if (started) c.agentEngine.cancelScheduledTurn(occurrence)
                val msg = failure.message.orEmpty().take(500)
                c.conversationFeatures.finishRun(occurrence, "FAILED", error = msg, resultSessionId = task.sessionId)
                if (isRunNow) c.schedules.recordRunNowResult(task, false, msg, runId = occurrence, resultSessionId = task.sessionId)
                else c.schedules.advance(task, false, msg, runId = occurrence, resultSessionId = task.sessionId)
                return ExecutionOutcome.FAILED
            } finally {
                // Once this scheduled run finishes, trigger the FIFO queue drain for any subsequent queued schedules.
                if (!c.agentEngine.isRunning.value) {
                    c.schedules.onAgentIdle()
                }
            }
        }
    }
}
