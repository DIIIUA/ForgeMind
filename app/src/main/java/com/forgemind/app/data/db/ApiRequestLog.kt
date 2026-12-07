package com.forgemind.app.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import com.forgemind.app.llm.ApiRequestRecord
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "api_request_log")
data class ApiRequestLogEntity(
    @PrimaryKey val id: String,
    val groupId: String,
    val sessionId: String,
    val purpose: String,
    val provider: String,
    val model: String,
    val origin: String,
    val startedAt: Long,
    val durationMs: Long,
    val firstByteMs: Long?,
    val bytesRead: Long,
    val httpCode: Int?,
    val exchanges: Int,
    val outcome: String,
    val failure: String
) {
    fun record() = ApiRequestRecord(id, groupId, sessionId, purpose, provider, model, origin,
        startedAt, durationMs, firstByteMs, bytesRead, httpCode, exchanges, outcome, failure)
    companion object {
        fun from(r: ApiRequestRecord) = ApiRequestLogEntity(r.id, r.groupId, r.sessionId, r.purpose,
            r.provider, r.model, r.origin, r.startedAt, r.durationMs, r.firstByteMs, r.bytesRead,
            r.httpCode, r.exchanges, r.outcome, r.failure)
    }
}

@Dao
interface ApiRequestLogDao {
    companion object {
        const val MAX_ROWS = 1000
    }

    @Query("SELECT * FROM api_request_log ORDER BY startedAt DESC, id DESC LIMIT 1000")
    fun observe(): Flow<List<ApiRequestLogEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: ApiRequestLogEntity)
    @Query("DELETE FROM api_request_log WHERE id NOT IN (SELECT id FROM api_request_log ORDER BY startedAt DESC, id DESC LIMIT 1000)")
    suspend fun prune()
    @Transaction
    suspend fun upsertAndPrune(row: ApiRequestLogEntity) {
        upsert(row)
        prune()
    }
    @Query("DELETE FROM api_request_log")
    suspend fun clear()
    @Query("UPDATE api_request_log SET outcome='INTERRUPTED', failure='process_interrupted' WHERE outcome='RUNNING'")
    suspend fun interruptStale()
    @Query("UPDATE api_request_log SET outcome='UNTRACKED', failure='logging_disabled' WHERE outcome='RUNNING'")
    suspend fun stopTracking()
}
