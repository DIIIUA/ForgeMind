package com.forgemind.app.voice

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.forgemind.app.ForgeMindApp
import com.forgemind.app.MainActivity
import com.forgemind.app.R
import com.forgemind.app.i18n.LocaleHelper
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/** A user-started microphone session, including Classic mode with no overlay service running. */
class VoiceForegroundService : Service() {
    private var sessionOwner: String? = null
    private var wakeLock: PowerManager.WakeLock? = null
    override fun attachBaseContext(newBase: Context) { super.attachBaseContext(LocaleHelper.wrapContext(newBase)) }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate(); instance = this
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.voice_handsfree_title), NotificationManager.IMPORTANCE_LOW))
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val token = intent?.getStringExtra(OWNER)
        if (token == null || desiredOwner.get() != token) {
            if (desiredOwner.get() == null) stopSelf()
            return START_NOT_STICKY
        }
        sessionOwner = token
        if (intent?.action == END) {
            (application as ForgeMindApp).container.voiceCaptureCoordinator.stopHandsFree(token)
            stop(this, token)
            return START_NOT_STICKY
        }
        try {
            val stopIntent = PendingIntent.getService(this, 4113, Intent(this, VoiceForegroundService::class.java)
                .setAction(END).putExtra(OWNER, token), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val open = PendingIntent.getActivity(this, 4114, Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_forgemind).setContentTitle(getString(R.string.voice_handsfree_title))
                .setContentText(getString(R.string.voice_notification_active)).setContentIntent(open)
                .setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
                .addAction(0, getString(R.string.voice_handsfree_end), stopIntent).build()
            ServiceCompat.startForeground(this, NOTIFICATION, notification,
                if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
            if (wakeLock == null) wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ForgeMind:HandsFree").apply {
                    setReferenceCounted(false); acquire(60 * 60 * 1000L)
                }
            waiting.remove(token)?.complete(Unit)
        } catch (failure: Exception) {
            // Let the awaiting caller receive the actual start failure. Cancelling it here would
            // race the exception and hide the recovery message from the chat.
            sessionOwner = null
            waiting.remove(token)?.completeExceptionally(failure)
            desiredOwner.compareAndSet(token, null); stopSelf()
        }
        return START_NOT_STICKY
    }
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (com.forgemind.app.AppShutdownCoordinator.shouldShutdownOnTaskRemoved(rootIntent))
            com.forgemind.app.AppShutdownCoordinator.shutdownAll(applicationContext)
        super.onTaskRemoved(rootIntent)
    }
    override fun onDestroy() {
        sessionOwner?.let { token ->
            (application as ForgeMindApp).container.voiceCaptureCoordinator.stopHandsFree(token)
            desiredOwner.compareAndSet(token, null)
            waiting.remove(token)?.cancel()
        }
        runCatching { wakeLock?.release() }; wakeLock = null
        if (instance === this) instance = null
        super.onDestroy()
    }
    companion object {
        private const val CHANNEL = "forgemind_voice"
        private const val NOTIFICATION = 4112
        private const val OWNER = "voice_owner"
        private const val END = "com.forgemind.app.END_VOICE"
        private val desiredOwner = AtomicReference<String?>(null)
        private val waiting = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        private val main by lazy { Handler(Looper.getMainLooper()) }
        @Volatile private var instance: VoiceForegroundService? = null

        suspend fun startAndAwait(context: Context, owner: String) {
            val ready = CompletableDeferred<Unit>()
            withContext(Dispatchers.Main.immediate) {
                desiredOwner.set(owner); waiting[owner] = ready
                try {
                    context.startForegroundService(Intent(context, VoiceForegroundService::class.java).putExtra(OWNER, owner))
                } catch (failure: Exception) {
                    waiting.remove(owner); desiredOwner.compareAndSet(owner, null); throw failure
                }
            }
            try { withTimeout(10_000) { ready.await() } }
            finally { waiting.remove(owner, ready); if (!ready.isCompleted) ready.cancel() }
        }
        fun stop(context: Context, owner: String) {
            main.post {
                if (!desiredOwner.compareAndSet(owner, null)) return@post
                waiting.remove(owner)?.cancel()
                instance?.let { ServiceCompat.stopForeground(it, ServiceCompat.STOP_FOREGROUND_REMOVE); it.stopSelf() }
                    ?: context.stopService(Intent(context, VoiceForegroundService::class.java))
            }
        }
    }
}
