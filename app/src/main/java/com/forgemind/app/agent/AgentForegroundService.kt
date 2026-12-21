package com.forgemind.app.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.forgemind.app.ForgeMindApp
import com.forgemind.app.R
import com.forgemind.app.i18n.LocaleHelper
import com.forgemind.app.notifications.UnifiedStatusNotification
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout

class AgentForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        activeService=this
        enterForeground(getString(R.string.chat_agent_working))
    }

    private var lastStatusText: String = ""

    private fun enterForeground(text: String): Boolean = try {
        lastStatusText = text
        UnifiedStatusNotification.updateAgent(
            context = this,
            active = true,
            status = text,
            rebindCallback = {
                main.post {
                    val current = activeService
                    if (current === this && serviceReady && wantedRunning) {
                        val fgsType = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
                        runCatching {
                            ServiceCompat.startForeground(
                                current,
                                UnifiedStatusNotification.NOTIFICATION_ID,
                                UnifiedStatusNotification.buildNotification(current),
                                fgsType
                            )
                        }
                    }
                }
            }
        )
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(
            this,
            UnifiedStatusNotification.NOTIFICATION_ID,
            UnifiedStatusNotification.buildNotification(this),
            type
        )
        serviceReady = true
        pendingReady.toList().forEach { it.complete(Unit) }; pendingReady.clear()
        true
    } catch (failure: Exception) {
        serviceReady = false
        val stillActive = UnifiedStatusNotification.updateAgent(this, active = false, status = null)
        UnifiedStatusNotification.detachOrRemoveForeground(this, stillActive)
        pendingReady.toList().forEach { it.completeExceptionally(failure) }; pendingReady.clear()
        android.util.Log.e("ForgeMindAgent", "Foreground notification failed", failure)
        stopSelf()
        false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_AGENT) {
            wantedRunning = false
            main.removeCallbacks(shutdown)
            runCatching {
                (application as? ForgeMindApp)?.container?.realtimeVoice?.stopAll()
                (application as? ForgeMindApp)?.container?.agentEngine?.cancelRun()
            }
            serviceReady = false
            val stillActive = UnifiedStatusNotification.updateAgent(this, active = false, status = null)
            UnifiedStatusNotification.detachOrRemoveForeground(this, stillActive)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val status=intent?.getStringExtra(EXTRA_STATUS)?.takeIf{it.isNotBlank()} ?: getString(R.string.chat_agent_working)
        if(!enterForeground(status))return START_NOT_STICKY
        if(!wantedRunning) {scheduleShutdown();return START_NOT_STICKY}

        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ForgeMind:AgentWork")?.apply {
                setReferenceCounted(false)
                runCatching { acquire(30 * 60 * 1000L) }
            }
        }

        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        runCatching {
            (application as? ForgeMindApp)?.container?.realtimeVoice?.stopAll()
            (application as? ForgeMindApp)?.container?.agentEngine?.cancelRun()
        }
        stopSelf(startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (com.forgemind.app.AppShutdownCoordinator.shouldShutdownOnTaskRemoved(rootIntent)) {
            com.forgemind.app.AppShutdownCoordinator.shutdownAll(applicationContext)
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        val stillActive = UnifiedStatusNotification.updateAgent(this, active = false, status = null)
        UnifiedStatusNotification.detachOrRemoveForeground(this, stillActive)
        super.onDestroy()
        if (activeService === this) { activeService = null; serviceReady = false }
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        UnifiedStatusNotification.ensureChannel(this)
    }

    companion object {
        private const val EXTRA_STATUS = "status"
        const val ACTION_STOP_AGENT = "com.forgemind.app.action.STOP_AGENT"
        private val main by lazy {Handler(Looper.getMainLooper())}
        private var activeService: AgentForegroundService?=null
        private var serviceReady=false
        private var wantedRunning=false
        private val additionalOwners = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        suspend fun acquire(context: Context, owner: String) {
            additionalOwners.add(owner)
            try { startAndAwait(context) } catch (failure: Throwable) { additionalOwners.remove(owner); throw failure }
        }
        fun release(context: Context, owner: String) {
            additionalOwners.remove(owner)
            if (additionalOwners.isEmpty() &&
                (context.applicationContext as? ForgeMindApp)?.container?.agentEngine?.isRunning?.value != true) stop(context)
        }
        private val pendingReady=mutableListOf<CompletableDeferred<Unit>>()
        private val shutdown=Runnable {
            if(!wantedRunning) activeService?.let { service ->
                serviceReady=false
                val stillActive = UnifiedStatusNotification.updateAgent(service, active = false, status = null)
                UnifiedStatusNotification.detachOrRemoveForeground(service, stillActive)
                service.stopSelf()
            }
        }
        private fun scheduleShutdown() {
            main.removeCallbacks(shutdown)
            main.postDelayed(shutdown,1000L)
        }

        /** Do not start model work until Android has accepted the foreground notification, degrading cleanly on background FGS blocks. */
        suspend fun startAndAwait(context: Context, status: String = "") {
            val ready = CompletableDeferred<Unit>()
            val app = context.applicationContext
            main.post {
                if (ready.isCancelled) return@post
                wantedRunning = true
                main.removeCallbacks(shutdown)
                pendingReady += ready
                val current = activeService
                if (current != null && serviceReady) {
                    current.enterForeground(status.ifBlank { current.getString(R.string.chat_agent_working) })
                } else try {
                    val intent = Intent(app, AgentForegroundService::class.java).putExtra(EXTRA_STATUS, status)
                    if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent)
                } catch (failure: Exception) {
                    pendingReady.remove(ready)
                    ready.completeExceptionally(failure)
                }
            }
            try {
                withTimeout(10_000L) { ready.await() }
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                android.util.Log.w("ForgeMindAgent", "Foreground service start timed out; continuing in process", timeout)
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                val isBgStartBlocked = (Build.VERSION.SDK_INT >= 31 && failure is android.app.ForegroundServiceStartNotAllowedException) ||
                    failure is IllegalStateException
                if (isBgStartBlocked) {
                    android.util.Log.w("ForgeMindAgent", "Foreground service start disallowed in background; continuing gracefully", failure)
                } else {
                    throw failure
                }
            } finally {
                ready.cancel()
                main.post { pendingReady.remove(ready) }
            }
        }

        fun stop(@Suppress("UNUSED_PARAMETER") context: Context) {
            runCatching {
                main.post { if(additionalOwners.isEmpty()) {wantedRunning=false;scheduleShutdown()} }
            }
        }
    }
}
