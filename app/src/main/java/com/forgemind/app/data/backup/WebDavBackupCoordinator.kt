package com.forgemind.app.data.backup

import android.content.Context
import androidx.work.*
import com.forgemind.app.data.archive.ArchivePreviewReader
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.TimeUnit

class WebDavBackupCoordinator(
    private val context: Context,
    val store: WebDavBackupStore,
    private val localBackups: LocalBackupCoordinator,
    private val transport: WebDavBackupTransport = WebDavBackupTransport()
) {
    private val mutex = Mutex()
    private val work get() = WorkManager.getInstance(context)
    val localCopies get() = localBackups.copies
    val running: Flow<Boolean> get() = combine(work.getWorkInfosForUniqueWorkFlow(PERIODIC), work.getWorkInfosForUniqueWorkFlow(MANUAL)) { automatic, manual ->
        (automatic + manual).any { it.state == WorkInfo.State.RUNNING }
    }

    companion object {
        const val PERIODIC = "forgemind-webdav-periodic"
        const val MANUAL = "forgemind-webdav-manual"
    }

    private fun constraints(config: WebDavBackupConfig) = Constraints.Builder()
        .setRequiredNetworkType(if (config.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresCharging(config.chargingOnly).setRequiresStorageNotLow(true).build()

    fun restoreSchedule() {
        localBackups.repository.refresh()
        val config = store.config.value
        if (!config.enabled) { work.cancelUniqueWork(PERIODIC); return }
        val request = PeriodicWorkRequestBuilder<WebDavBackupWorker>(config.intervalHours.toLong(), TimeUnit.HOURS)
            .setInitialDelay(config.intervalHours.toLong(), TimeUnit.HOURS)
            .setConstraints(constraints(config)).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun configure(config: WebDavBackupConfig, password: String?) {
        // Disabling must stop uploads even if other edited form fields are invalid.
        if (!config.enabled) {
            work.cancelUniqueWork(PERIODIC); work.cancelUniqueWork(MANUAL)
            val current = store.config.value
            if (current.enabled) store.configure(current.copy(enabled = false), null)
        }
        store.configure(config, password)
        // Updating credentials or the target invalidates an in-flight manual request.
        work.cancelUniqueWork(MANUAL)
        restoreSchedule()
    }

    fun enqueueNow() {
        val config = store.config.value
        config.validate(); config.target()
        val request = OneTimeWorkRequestBuilder<WebDavBackupWorker>().setInputData(workDataOf("manual" to true))
            .setConstraints(constraints(config)).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        store.update(config.revision) { current ->
            if (current.phase in setOf(BackupPhase.BUILDING, BackupPhase.UPLOADING, BackupPhase.VERIFYING)) current
            else current.copy(phase = BackupPhase.QUEUED, error = "")
        }
        work.enqueueUniqueWork(MANUAL, ExistingWorkPolicy.KEEP, request)
    }

    private fun phase(config: WebDavBackupConfig, phase: BackupPhase) {
        check(config.revision == store.config.value.revision) { "Настройки бэкапа изменились" }
        store.update(config.revision) { it.copy(phase = phase, error = "") }
    }

    suspend fun backup(config: WebDavBackupConfig, manual: Boolean = false) = withContext(Dispatchers.IO) {
        mutex.withLock {
            config.validate(); config.target()
            store.update(config.revision) { it.copy(phase = BackupPhase.BUILDING, attemptedAt = System.currentTimeMillis(), error = "") }
            localBackups.withSnapshot(allowIncomplete = manual, allowEmpty = manual) { snapshot ->
                val archive = snapshot.file; val name = archive.name
                phase(config, BackupPhase.UPLOADING)
                val digest = transport.upload(config, store.password(config), archive, name, expectedSha256 = snapshot.sha256) { phase(config, BackupPhase.VERIFYING) }
                store.update(config.revision) { old -> old.copy(phase = BackupPhase.SUCCEEDED,
                    lastSuccessAt = System.currentTimeMillis(), remoteFile = name, sha256 = digest,
                    bytes = archive.length(), targetKey = config.targetKey(), warningCount = snapshot.stats.warnings.size, error = "") }
            }
        }
    }

    suspend fun downloadLast(): File = withContext(Dispatchers.IO) {
        val config = store.config.value
        val status = store.status.value
        val temporary = File.createTempFile("webdav-restore-", ".zip", context.cacheDir)
        try {
            transport.download(config, store.password(config), status, temporary)
            val coroutine = currentCoroutineContext()
            check(temporary.inputStream().use { ArchivePreviewReader.inspectSummary(it) { coroutine.ensureActive() } }.integrityVerified)
            temporary
        } catch (failure: Throwable) { temporary.delete(); throw failure }
    }

    suspend fun stageLocal(name: String): File = withContext(Dispatchers.IO) { localBackups.stage(name) }
}
