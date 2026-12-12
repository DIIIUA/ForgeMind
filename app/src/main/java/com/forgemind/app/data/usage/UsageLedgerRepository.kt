package com.forgemind.app.data.usage

import com.forgemind.app.data.db.UsageLedgerDao
import com.forgemind.app.data.db.UsageAttemptEntity
import com.forgemind.app.llm.UsageRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map

class UsageLedgerRepository(private val dao:UsageLedgerDao,scope:CoroutineScope):UsageRecorder {
    private val _storageError=MutableStateFlow(false)
    val storageError=_storageError.asStateFlow()
    private val ready=CompletableDeferred<Unit>()
    init { scope.launch { try { safely { dao.running().forEach { row ->
        dao.upsert(UsageAttemptEntity.from(row.record().copy(outcome="INTERRUPTED",updatedAt=System.currentTimeMillis())))
    } } } finally { ready.complete(Unit) } } }
    override suspend fun save(row:UsageAttemptRecord) { ready.await();safely { dao.upsert(UsageAttemptEntity.from(row)) } }
    fun chat(id:String)=dao.observeChat(id).map { rows -> rows.map { it.record() } }
    fun range(start:Long,end:Long)=dao.observeRange(start,end).map { rows -> rows.map { it.record() } }
    suspend fun knownUsdSpendBetween(start: Long, end: Long): java.math.BigDecimal {
        ready.await()
        return runCatching {
            TokenAccounting.knownUsdTotal(dao.getRange(start, end).map { it.record() })
        }.getOrDefault(java.math.BigDecimal.ZERO)
    }
    suspend fun knownUsdSpendForChatSince(sessionId: String, since: Long): java.math.BigDecimal {
        ready.await()
        return runCatching {
            TokenAccounting.knownUsdTotal(dao.getChatSince(sessionId, since).map { it.record() })
        }.getOrDefault(java.math.BigDecimal.ZERO)
    }
    private suspend fun safely(block:suspend ()->Unit) {
        try { block() } catch(cancelled:CancellationException) { throw cancelled }
        catch(_:Exception) { _storageError.value=true }
    }
}
