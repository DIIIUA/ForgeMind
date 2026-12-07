package com.forgemind.app.data.diagnostics

import android.content.Context
import com.forgemind.app.data.db.ApiRequestLogDao
import com.forgemind.app.data.db.ApiRequestLogEntity
import com.forgemind.app.llm.ApiRequestRecord
import com.forgemind.app.llm.RequestDiagnosticsHub
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** FIFO writes keep start/finish ordered; an epoch prevents cleared in-flight entries reappearing. */
class ApiJournal(
    private val dao: ApiRequestLogDao,
    scope: CoroutineScope,
    initiallyEnabled: Boolean = true,
    private val persistEnabled: (Boolean) -> Unit = {}
) {
    constructor(context: Context, dao: ApiRequestLogDao, scope: CoroutineScope) : this(dao, scope,
        context.getSharedPreferences("api_journal", Context.MODE_PRIVATE).getBoolean("enabled", true),
        { value -> context.getSharedPreferences("api_journal", Context.MODE_PRIVATE).edit().putBoolean("enabled", value).apply() })
    private val lock = Any()
    private var epoch = 0L
    private val _enabled = MutableStateFlow(initiallyEnabled)
    val enabled = _enabled.asStateFlow()
    private val _storageError = MutableStateFlow(false)
    val storageError = _storageError.asStateFlow()
    private data class Write(val record: ApiRequestRecord? = null, val epoch: Long = 0, val clear: Boolean = false, val interrupt: Boolean = false)
    private val pendingWrites = ArrayDeque<Write>()
    private val writeSignal = Channel<Unit>(Channel.CONFLATED)
    private val callEpochs = mutableMapOf<String, Long>()
    val records = dao.observe().map { rows -> rows.map(ApiRequestLogEntity::record) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val hub = RequestDiagnosticsHub { record -> synchronized(lock) {
        if (record.outcome == "RUNNING") callEpochs[record.id] = if (_enabled.value) epoch else -1L
        val born = callEpochs[record.id] ?: -1L
        if (record.outcome != "RUNNING") callEpochs.remove(record.id)
        if (_enabled.value && born == epoch) {
            enqueueWriteLocked(Write(record, epoch))
        }
    } }

    private fun enqueueWriteLocked(write: Write) {
        if (write.clear) {
            // A clear supersedes any earlier pending record writes.
            pendingWrites.removeAll { it.record != null }
            pendingWrites.addLast(write)
        } else if (write.record != null) {
            // Coalesce an earlier pending write for the same request ID, and rotate oldest out if queue hits MAX_ROWS.
            val existingIdx = pendingWrites.indexOfFirst { it.record?.id == write.record.id }
            if (existingIdx >= 0) {
                pendingWrites.removeAt(existingIdx)
            } else {
                var recordCount = pendingWrites.count { it.record != null }
                while (recordCount >= ApiRequestLogDao.MAX_ROWS) {
                    val oldestIdx = pendingWrites.indexOfFirst { it.record != null }
                    if (oldestIdx < 0) break
                    pendingWrites.removeAt(oldestIdx)
                    recordCount--
                }
            }
            pendingWrites.addLast(write)
        } else {
            pendingWrites.addLast(write)
        }
        writeSignal.trySend(Unit)
    }

    private fun pollWrite(): Write? = synchronized(lock) {
        if (pendingWrites.isEmpty()) null else pendingWrites.removeFirst()
    }

    init {
        scope.launch {
            safely { dao.interruptStale() }
            for (ignored in writeSignal) {
                while (true) {
                    val write = pollWrite() ?: break
                    safely {
                        if (write.clear) dao.clear()
                        else if (write.interrupt) dao.stopTracking()
                        else if (synchronized(lock) { _enabled.value && write.epoch == epoch }) {
                            dao.upsertAndPrune(ApiRequestLogEntity.from(requireNotNull(write.record)))
                        }
                    }
                }
            }
        }
    }
    fun setEnabled(value: Boolean) = synchronized(lock) {
        epoch++
        _enabled.value = value
        runCatching { persistEnabled(value) }.onFailure { _storageError.value = true }
        if (!value) enqueueWriteLocked(Write(interrupt = true))
    }
    fun clear() = synchronized(lock) {
        epoch++
        enqueueWriteLocked(Write(clear = true))
    }
    private suspend fun safely(block: suspend () -> Unit) {
        try {
            block()
            _storageError.value = false
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { _storageError.value = true }
    }
}
