package com.forgemind.app.data.db

import androidx.room.Dao
import androidx.room.Query

/** Raw bounded row. The database facade restores its large-text fields within the same transaction. */
@Dao
interface ArchiveExportDao {
    @Query("SELECT * FROM compaction_checkpoints WHERE id = :id")
    suspend fun checkpoint(id:String):CompactionCheckpointEntity?
}
