package com.forgemind.app

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import com.forgemind.app.agent.AgentForegroundService
import com.forgemind.app.edge.EdgeWorkspaceActivity
import com.forgemind.app.edge.EdgeWorkspaceBridge
import com.forgemind.app.edge.EdgeWorkspaceService
import com.forgemind.app.floating.FloatingChatService
import com.forgemind.app.notifications.UnifiedStatusNotification
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates a complete, clean shutdown of all ForgeMind UI surfaces and background services
 * when the user swipes ForgeMind away from Android Recents (Overview) in Classic, Edge-only,
 * or Both modes.
 */
object AppShutdownCoordinator {
    private val inProgress = AtomicBoolean(false)

    private val NON_PRIMARY_RECOVERY_ACTIVITIES = setOf(
        // The transparent workspace is an auxiliary task. Finishing it is not a swipe-away
        // of the owner's app and must not shut down every service or an active agent.
        "com.forgemind.app.edge.EdgeWorkspaceActivity",
        "com.forgemind.app.ui.recovery.StorageRestartActivity",
        "com.forgemind.app.ui.recovery.StorageRecoveryActivity"
    )

    /**
     * Pure decision helper: returns true when the removed task is the user's ForgeMind app task
     * (and not an auxiliary storage recovery helper activity).
     */
    fun shouldShutdownOnTaskRemoved(rootIntent: Intent?): Boolean =
        shouldShutdownForClassName(rootIntent?.component?.className)

    internal fun shouldShutdownForClassName(className: String?): Boolean {
        val clean = className?.trim().orEmpty()
        if (clean.isEmpty()) return true
        return clean !in NON_PRIMARY_RECOVERY_ACTIVITIES
    }

    /**
     * Stops Edge Workspace, Floating Chat, active agent runs, voice/TTS, Preview server,
     * local MCP host, unified status notification, and any remaining app tasks.
     */
    fun shutdownAll(context: Context) {
        if (!inProgress.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        try {
            // 1. Close all windowed surfaces and edge triggers first so overlays disappear immediately.
            runCatching { EdgeWorkspaceBridge.closeAll() }
            runCatching { EdgeWorkspaceActivity.finishActiveAndRemoveTask() }
            runCatching { EdgeWorkspaceService.stop(appCtx) }
            runCatching { FloatingChatService.stop(appCtx) }

            // 2. Stop live agent runs, voice capture/TTS, preview HTTP server, and local MCP host.
            val app = appCtx as? ForgeMindApp
            if (app != null) {
                runCatching { app.container.realtimeVoice.stopAll() }
                runCatching { app.container.voiceCaptureCoordinator.stopHandsFree() }
                runCatching { app.container.agentEngine.cancelRun() }
                runCatching { app.container.ttsManager.shutdown() }
                runCatching { app.container.audioRecorder.cancelRecording() }
                runCatching { app.container.sttManager.cancelAndroidSpeech() }
                runCatching { app.container.voiceCaptureCoordinator.resetBusy() }
                runCatching { app.container.localPreviewServer.stop() }
                runCatching { app.container.mcpHostServer.stop() }
                runCatching { app.container.chatDrafts.flushNowSync() }
            }

            // 3. Stop foreground agent service and clear the shared notification.
            runCatching { AgentForegroundService.stop(appCtx) }
            runCatching { appCtx.stopService(Intent(appCtx, AgentForegroundService::class.java)) }
            runCatching { UnifiedStatusNotification.resetAndCancel(appCtx) }

            // 4. Finish any remaining app tasks (e.g., separate Edge overlay task if still alive).
            runCatching {
                val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                am?.appTasks?.forEach { task ->
                    runCatching { task.finishAndRemoveTask() }
                }
            }
        } finally {
            inProgress.set(false)
        }
    }
}
