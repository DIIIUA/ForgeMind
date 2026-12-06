package com.forgemind.app.data.backup

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/** Passwords never enter WorkManager input, plain preferences, status text or chat archives. */
class WebDavBackupStore(context: Context) {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val prefs = context.getSharedPreferences("forgemind_webdav_backup", Context.MODE_PRIVATE)
    private val credentials by lazy {
        val master = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        // Fail closed: unlike old provider settings, this store has no plaintext fallback.
        EncryptedSharedPreferences.create(context, "forgemind_webdav_credentials", master,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    }
    private val currentConfig = MutableStateFlow(runCatching {
        prefs.getString("config", null)?.let { json.decodeFromString<WebDavBackupConfig>(it).also(WebDavBackupConfig::validate) }
            ?: WebDavBackupConfig()
    }.getOrDefault(WebDavBackupConfig()))
    val config = currentConfig.asStateFlow()
    private val currentStatus = MutableStateFlow(runCatching {
        prefs.getString("status", null)?.let { json.decodeFromString<WebDavBackupStatus>(it) } ?: WebDavBackupStatus()
    }.getOrDefault(WebDavBackupStatus(phase = BackupPhase.FAILED, error = "Не удалось прочитать состояние бэкапа")))
    val status = currentStatus.asStateFlow()
    val installationId: String = prefs.getString("installation", null) ?: UUID.randomUUID().toString().also {
        check(prefs.edit().putString("installation", it).commit()) { "Не удалось сохранить идентификатор бэкапа" }
    }

    @Synchronized
    fun configure(config: WebDavBackupConfig, password: String?): WebDavBackupConfig {
        config.validate()
        val previous = currentConfig.value
        val previousKey = previous.targetKey()
        val next = config.copy(directoryUrl = config.directoryUrl.trim().trimEnd('/'), revision = previous.revision + 1)
        val targetChanged = next.targetKey() != previousKey
        if (password != null) check(credentials.edit().putString(next.targetKey(), password).commit()) { "Не удалось сохранить пароль WebDAV" }
        check(prefs.edit().putString("config", json.encodeToString(next)).commit()) { "Не удалось сохранить настройки бэкапа" }
        if (targetChanged && previous.directoryUrl.isNotBlank()) {
            runCatching { credentials.edit().remove(previousKey).commit() }
        }
        currentConfig.value = next
        val old = currentStatus.value
        saveStatus(if (targetChanged) WebDavBackupStatus() else old.copy(phase = BackupPhase.IDLE, error = ""))
        return next
    }

    fun password(config: WebDavBackupConfig): String =
        if (config.username.isEmpty()) "" else credentials.getString(config.targetKey(), "").orEmpty()

    fun forgetPassword() {
        check(credentials.edit().remove(config.value.targetKey()).commit()) { "Не удалось удалить пароль WebDAV" }
    }

    @Synchronized
    fun update(revision: Long, transform: (WebDavBackupStatus) -> WebDavBackupStatus) {
        if (config.value.revision == revision) saveStatus(transform(currentStatus.value))
    }

    private fun saveStatus(status: WebDavBackupStatus) {
        check(prefs.edit().putString("status", json.encodeToString(status)).commit()) { "Не удалось сохранить состояние бэкапа" }
        currentStatus.value = status
    }
}
