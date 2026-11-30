package com.forgemind.app.data.backup

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException

class LocalBackupStore(context: Context) {
    private val prefs = context.getSharedPreferences("forgemind_local_backup", Context.MODE_PRIVATE)
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val loaded = runCatching { prefs.getString("config", null)?.let {
        json.decodeFromString<LocalBackupConfig>(it).also(LocalBackupConfig::validate) } ?: LocalBackupConfig() }
    private val configState = MutableStateFlow(loaded.getOrElse { LocalBackupConfig(enabled = false) })
    val config = configState.asStateFlow()
    private val statusState = MutableStateFlow(runCatching {
        prefs.getString("status", null)?.let { json.decodeFromString<LocalBackupStatus>(it) } ?: LocalBackupStatus()
    }.getOrElse { LocalBackupStatus(phase = BackupPhase.FAILED, error = "Не удалось прочитать состояние локальных копий") }
        .let { if (loaded.isFailure) it.copy(phase = BackupPhase.FAILED, error = "Не удалось прочитать настройки локальных копий") else it })
    val status = statusState.asStateFlow()
    private var generation = 0L
    private var dirty = prefs.getBoolean("dirty", true)
    @Synchronized fun generation(): Long = generation
    @Synchronized fun isDirty(): Boolean = dirty
    @Synchronized fun changed() {
        generation++
        if (!dirty) { save(prefs.edit().putBoolean("dirty", true)); dirty = true }
    }
    @Synchronized fun configure(value: LocalBackupConfig) {
        value.validate()
        val next = value.copy(revision = configState.value.revision + 1)
        save(prefs.edit().putString("config", json.encodeToString(next)))
        configState.value = next
    }
    @Synchronized fun update(transform: (LocalBackupStatus) -> LocalBackupStatus) {
        val next = transform(statusState.value)
        save(prefs.edit().putString("status", json.encodeToString(next))); statusState.value = next
    }
    @Synchronized fun acknowledge(capturedGeneration: Long) {
        if (generation == capturedGeneration) { save(prefs.edit().putBoolean("dirty", false)); dirty = false }
    }
    private fun save(editor: android.content.SharedPreferences.Editor) {
        if (!editor.commit()) throw IOException("Не удалось сохранить состояние локальных копий")
    }
}
