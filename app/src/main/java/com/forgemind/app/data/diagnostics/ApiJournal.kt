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
    private val writes = Channel<Write>(256)
    private val callEpochs = mutableMapOf<String, Long>()
    val records = dao.observe().map { rows -> rows.map(ApiRequestLogEntity::record) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val hub = RequestDiagnosticsHub { record -> synchronized(lock) {
        if (record.outcome == "RUNNING") callEpochs[record.id] = if (_enabled.value) epoch else -1L
        val born = callEpochs[record.id] ?: -1L
        if (record.outcome != "RUNNING") callEpochs.remove(record.id)
        if (_enabled.value && born == epoch && !writes.trySend(Write(record, epoch)).isSuccess) _storageError.value = true
    } }
    init {
        scope.launch {
            safely { dao.interruptStale() }
            for (write in writes) safely {
                if (write.clear) dao.clear()
                else if (write.interrupt) dao.stopTracking()
                else if (synchronized(lock) { _enabled.value && write.epoch == epoch }) {
                    dao.upsert(ApiRequestLogEntity.from(requireNotNull(write.record)))
                    dao.prune()
                }
            }
        }
    }
    fun setEnabled(value: Boolean) = synchronized(lock) {
        epoch++
        _enabled.value = value
        runCatching { persistEnabled(value) }.onFailure { _storageError.value = true }
        if (!value && !writes.trySend(Write(interrupt = true)).isSuccess) _storageError.value = true
    }
    fun clear() = synchronized(lock) {
        epoch++
        _storageError.value = !writes.trySend(Write(clear = true)).isSuccess
    }
    private suspend fun safely(block: suspend () -> Unit) {
        try {
            block()
            _storageError.value = false
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { _storageError.value = true }
    }
}
