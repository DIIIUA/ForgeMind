package com.forgemind.app.voice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.core.content.ContextCompat
import java.io.File

/**
 * Coordinates Android AudioFocus and ACTION_AUDIO_BECOMING_NOISY for TTS playback and voice capture.
 * Safe in JVM unit tests where Android system services are unavailable.
 */
internal class VoiceAudioFocusController(private val context: Context?) {
    private val lock = Any()
    private val audioManager: AudioManager? = runCatching {
        context?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }.getOrNull()

    private var playbackFocusRequest: AudioFocusRequest? = null
    private var captureFocusRequest: AudioFocusRequest? = null
    private var noisyReceiver: BroadcastReceiver? = null

    fun requestPlaybackFocus(
        onTransientLoss: () -> Unit,
        onPermanentLoss: () -> Unit,
        onBecomingNoisy: () -> Unit
    ) {
        val ctx = context ?: return
        val am = audioManager ?: return
        synchronized(lock) {
            if (playbackFocusRequest == null) {
                runCatching {
                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                    val listener = AudioManager.OnAudioFocusChangeListener { change ->
                        when (change) {
                            AudioManager.AUDIOFOCUS_LOSS -> onPermanentLoss()
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> onTransientLoss()
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                                // Ducking is acceptable for brief notifications; keep speech flowing.
                            }
                        }
                    }
                    val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(attrs)
                        .setOnAudioFocusChangeListener(listener)
                        .build()
                    am.requestAudioFocus(req)
                    playbackFocusRequest = req
                }
            }
            if (noisyReceiver == null) {
                runCatching {
                    val receiver = object : BroadcastReceiver() {
                        override fun onReceive(c: Context?, intent: Intent?) {
                            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                                onBecomingNoisy()
                            }
                        }
                    }
                    ContextCompat.registerReceiver(
                        ctx,
                        receiver,
                        IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                        ContextCompat.RECEIVER_NOT_EXPORTED
                    )
                    noisyReceiver = receiver
                }
            }
        }
    }

    fun abandonPlaybackFocus() {
        val ctx = context
        val am = audioManager
        synchronized(lock) {
            playbackFocusRequest?.let { req ->
                runCatching { am?.abandonAudioFocusRequest(req) }
                playbackFocusRequest = null
            }
            noisyReceiver?.let { receiver ->
                runCatching { ctx?.unregisterReceiver(receiver) }
                noisyReceiver = null
            }
        }
    }

    fun requestCaptureFocus() {
        val am = audioManager ?: return
        synchronized(lock) {
            if (captureFocusRequest != null) return
            runCatching {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(attrs)
                    .build()
                am.requestAudioFocus(req)
                captureFocusRequest = req
            }
        }
    }

    fun abandonCaptureFocus() {
        val am = audioManager
        synchronized(lock) {
            captureFocusRequest?.let { req ->
                runCatching { am?.abandonAudioFocusRequest(req) }
                captureFocusRequest = null
            }
        }
    }
}

internal object VoiceTempFileCleaner {
    private val TEMP_PREFIXES = listOf(
        "voice_in_",
        "floating_voice_",
        "edge_voice_",
        "edge_tts_",
        "tts_"
    )

    fun sweepOrphanedTempFiles(cacheDir: File?, maxAgeMs: Long = 30L * 60_000L): Int {
        val dir = cacheDir ?: return 0
        if (!dir.exists() || !dir.isDirectory) return 0
        val cutoff = System.currentTimeMillis() - maxAgeMs.coerceAtLeast(0L)
        var deleted = 0
        runCatching {
            dir.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                val name = file.name
                val matchesPrefix = TEMP_PREFIXES.any { name.startsWith(it) }
                val matchesExt = name.endsWith(".wav") || name.endsWith(".mp3")
                if (matchesPrefix && matchesExt && file.lastModified() <= cutoff) {
                    if (runCatching { file.delete() }.getOrDefault(false)) {
                        deleted++
                    }
                }
            }
        }
        return deleted
    }

    fun redactSecrets(raw: String, secrets: Collection<String>): String {
        var out = raw
        for (secret in secrets) {
            val s = secret.trim()
            if (s.length >= 6) {
                out = out.replace(s, "[REDACTED]")
            }
        }
        out = out.replace(Regex("(Bearer\\s+)[A-Za-z0-9._\\-+/=]{8,}", RegexOption.IGNORE_CASE), "$1[REDACTED]")
        out = out.replace(Regex("\\bsk-[A-Za-z0-9_\\-]{8,}\\b"), "[REDACTED]")
        out = out.replace(Regex("\\bgsk_[A-Za-z0-9_\\-]{8,}\\b"), "[REDACTED]")
        return out
    }
}
