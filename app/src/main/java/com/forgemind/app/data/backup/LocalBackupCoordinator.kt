package com.forgemind.app.data.backup

import android.content.Context
import android.system.Os
import android.system.OsConstants
import androidx.room.InvalidationTracker
import androidx.work.*
import com.forgemind.app.data.archive.ChatArchiveManager
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.prefs.ConversationFeatureStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Local durability is available with no remote account, network permission or model connection. */
class LocalBackupCoordinator(private val context: Context, private val db: ForgeMindDatabase,
    archives: ChatArchiveManager, installationId: String, private val features: ConversationFeatureStore,
    private val scope: CoroutineScope) {
    val store = LocalBackupStore(context)
    val repository = LocalBackupRepository(File(context.noBackupFilesDir, "chat-backups"), installationId,
        export = { archives.exportFullZip(it) }, syncDirectory = { directory ->
            check(directory.isDirectory)
            val fd = Os.open(directory.absolutePath, OsConstants.O_RDONLY, 0)
            try { Os.fsync(fd) } finally { Os.close(fd) }
        })
    val copies get() = repository.copies
    val busy get() = repository.busy
    private val work get() = WorkManager.getInstance(context)
    private val started = AtomicBoolean(false)
    private val activeAutoJob = java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.Job?>(null)
    private val mutations = Channel<Unit>(Channel.CONFLATED)
    private val observer = object : InvalidationTracker.Observer("chat_folders", "chat_sessions", "chat_messages",
        "file_snapshots", "compaction_checkpoints", "memory_notes", "memory_proposals", "assistant_profiles",
        "large_text_fields", "large_text_chunks", "usage_attempts", "knowledge_documents", "knowledge_chunks") {
        override fun onInvalidated(tables: Set<String>) { mutations.trySend(Unit) }
    }
    companion object {
        const val PERIODIC = "forgemind-local-periodic"
        const val CHANGED = "forgemind-local-changed"
        const val MANUAL = "forgemind-local-manual"
    }
    private fun constraints() = Constraints.Builder().setRequiresStorageNotLow(true).build()

    fun restoreSchedule() {
        repository.refresh()
        if (started.compareAndSet(false, true)) {
            try { db.invalidationTracker.addObserver(observer) }
            catch (failure: Exception) { started.set(false); throw failure }
            scope.launch { for (ignored in mutations) {
                try { store.changed(); scheduleChanged() }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { reportFailure() }
            } }
            scope.launch {
                var firstEmission = true
                features.schedules.collect {
                    if (firstEmission) firstEmission = false else mutations.trySend(Unit)
                }
            }
        }
        val config = store.config.value
        if (!config.enabled) {
            work.cancelUniqueWork(PERIODIC); work.cancelUniqueWork(CHANGED)
            return
        }
        val request = PeriodicWorkRequestBuilder<LocalBackupWorker>(config.intervalHours.toLong(), TimeUnit.HOURS)
            .setInitialDelay(config.intervalHours.toLong(), TimeUnit.HOURS).setConstraints(constraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
        if (store.isDirty()) scheduleChanged()
    }

    fun configure(config: LocalBackupConfig) {
        store.configure(config)
        if (!config.enabled) work.cancelUniqueWork(MANUAL)
        restoreSchedule()
    }
    private fun scheduleChanged(appendAfterRunning: Boolean = false) {
        if (!store.config.value.enabled || !store.isDirty()) return
        val delay = LocalBackupPolicy.nextChangeDelay(System.currentTimeMillis(), store.status.value)
        val request = OneTimeWorkRequestBuilder<LocalBackupWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setConstraints(constraints()).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        work.enqueueUniqueWork(CHANGED, if (appendAfterRunning) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP, request)
    }
    /** Defers automatic change-triggered backups while an interactive agent turn is running. */
    fun deferWhileBusy() {
        if (!store.config.value.enabled || !store.isDirty()) return
        val delay = maxOf(
            LocalBackupPolicy.BUSY_DEFER_DELAY_MS,
            LocalBackupPolicy.nextChangeDelay(System.currentTimeMillis(), store.status.value)
        )
        val request = OneTimeWorkRequestBuilder<LocalBackupWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setConstraints(constraints()).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        work.enqueueUniqueWork(CHANGED, ExistingWorkPolicy.REPLACE, request)
    }
    /** Cancels an in-flight automatic backup immediately so interactive agent DB transactions never stall. */
    fun yieldToInteractiveAgent() {
        val job = activeAutoJob.getAndSet(null)
        if (job != null && job.isActive) {
            job.cancel(kotlinx.coroutines.CancellationException("Deferred for interactive agent run"))
            deferWhileBusy()
        }
    }
    suspend fun createAutoForWorker(): LocalBackupSnapshot = kotlinx.coroutines.coroutineScope {
        val job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
        activeAutoJob.set(job)
        try {
            createNow(manual = false)
        } finally {
            activeAutoJob.compareAndSet(job, null)
        }
    }
    fun enqueueNow() {
        store.update { current ->
            if (current.phase == BackupPhase.BUILDING) current
            else current.copy(phase = BackupPhase.QUEUED, error = "")
        }
        work.enqueueUniqueWork(MANUAL, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<LocalBackupWorker>().setInputData(workDataOf("manual" to true))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
    }
    fun shouldRun(manual: Boolean): Boolean = LocalBackupPolicy.shouldRun(manual, store.config.value,
        store.isDirty(), store.status.value.lastSuccessAt, System.currentTimeMillis())

    suspend fun createNow(manual: Boolean = false): LocalBackupSnapshot = withSnapshot(allowEmpty = manual) { it }
    suspend fun <T> withSnapshot(allowIncomplete: Boolean = false, allowEmpty: Boolean = false,
        use: suspend (LocalBackupSnapshot) -> T): T {
        var generation = 0L
        var committed = false
        return repository.withSnapshot(allowIncomplete, allowEmpty, beforeCreate = {
            generation = store.generation()
            store.update { it.copy(phase = BackupPhase.BUILDING, attemptedAt = System.currentTimeMillis(), error = "") }
        }, onFailure = { failure ->
            if (!committed) when (failure) {
                is EmptyLocalSnapshot -> skippedEmpty(generation)
                is kotlinx.coroutines.CancellationException -> store.update { it.copy(phase = BackupPhase.CANCELLED) }
                else -> reportFailure(failure is IncompleteLocalSnapshot)
            }
        }) { snapshot ->
            committed = true
            // A later cloud upload failure must not invalidate the already durable local snapshot.
            if (!snapshot.incomplete && snapshot.hasUserData) store.acknowledge(generation)
            store.update { it.copy(phase = if (snapshot.incomplete) BackupPhase.FAILED else BackupPhase.SUCCEEDED,
                lastSuccessAt = if (snapshot.incomplete) it.lastSuccessAt else System.currentTimeMillis(),
                bytes = snapshot.file.length(), filename = snapshot.file.name,
                error = if (snapshot.incomplete) context.getString(com.forgemind.app.R.string.local_backup_incomplete) else "") }
            use(snapshot)
        }
    }
    fun skippedEmpty(captured: Long) {
        store.acknowledge(captured)
        store.update { it.copy(phase = BackupPhase.IDLE, error = "") }
    }
    fun followUpIfChanged() { if (store.isDirty()) scheduleChanged(appendAfterRunning = true) }
    fun reportFailure(incomplete: Boolean = false) {
        runCatching { store.update { it.copy(phase = BackupPhase.FAILED, error = context.getString(
            if (incomplete) com.forgemind.app.R.string.local_backup_incomplete else com.forgemind.app.R.string.local_backup_failure)) } }
    }
    suspend fun stage(name: String): File = repository.stage(name, context.cacheDir)
}
