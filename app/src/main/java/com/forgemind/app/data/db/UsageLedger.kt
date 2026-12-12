package com.forgemind.app.data.db

import androidx.room.*
import com.forgemind.app.data.usage.UsageAttemptRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Kept independently of message deletion and the optional, pruned diagnostic journal. */
@Entity(tableName="usage_attempts",indices=[Index("sessionId"),Index("rootSessionId"),Index("startedAt")])
data class UsageAttemptEntity(@PrimaryKey val id:String,val sessionId:String,val rootSessionId:String,
    val startedAt:Long,val outcome:String,val payload:String) {
    fun record()=codec.decodeFromString<UsageAttemptRecord>(payload)
    companion object {
        val codec=Json { ignoreUnknownKeys=true;encodeDefaults=true }
        fun from(r:UsageAttemptRecord)=UsageAttemptEntity(r.id,r.sessionId,r.rootSessionId,r.startedAt,r.outcome,codec.encodeToString(r))
    }
}
@Dao
interface UsageLedgerDao {
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun upsert(row:UsageAttemptEntity)
    @Query("SELECT * FROM usage_attempts WHERE id=:id") suspend fun get(id:String):UsageAttemptEntity?
    @Query("SELECT * FROM usage_attempts WHERE sessionId=:session OR rootSessionId=:session ORDER BY startedAt,id")
    fun observeChat(session:String):Flow<List<UsageAttemptEntity>>
    @Query("SELECT * FROM usage_attempts WHERE startedAt>=:start AND startedAt<:end ORDER BY startedAt,id")
    fun observeRange(start:Long,end:Long):Flow<List<UsageAttemptEntity>>
    @Query("SELECT * FROM usage_attempts WHERE startedAt>=:start AND startedAt<:end ORDER BY startedAt,id")
    suspend fun getRange(start:Long,end:Long):List<UsageAttemptEntity>
    @Query("SELECT * FROM usage_attempts WHERE (sessionId=:session OR rootSessionId=:session) AND startedAt>=:since ORDER BY startedAt,id")
    suspend fun getChatSince(session:String,since:Long):List<UsageAttemptEntity>
    @Query("SELECT * FROM usage_attempts ORDER BY startedAt,id") suspend fun all():List<UsageAttemptEntity>
    @Query("SELECT * FROM usage_attempts WHERE outcome='RUNNING'") suspend fun running():List<UsageAttemptEntity>
}
object UsageLedgerSql {
    val schema=listOf(
        "CREATE TABLE IF NOT EXISTS usage_attempts (id TEXT NOT NULL, sessionId TEXT NOT NULL, rootSessionId TEXT NOT NULL, startedAt INTEGER NOT NULL, outcome TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(id))",
        "CREATE INDEX IF NOT EXISTS index_usage_attempts_sessionId ON usage_attempts(sessionId)",
        "CREATE INDEX IF NOT EXISTS index_usage_attempts_rootSessionId ON usage_attempts(rootSessionId)",
        "CREATE INDEX IF NOT EXISTS index_usage_attempts_startedAt ON usage_attempts(startedAt)")
}
