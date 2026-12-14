package com.forgemind.app.data.db

import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Labels only: no summaries, instructions, task JSON, messages or external text hydration. */
data class ChatSwitcherEntry(val id: String, val title: String, val isArchived: Boolean)

@Dao
interface ChatSwitcherDao {
    @Query("SELECT id, title, isArchived FROM chat_sessions WHERE id IN (:ids)")
    fun observeByIds(ids: List<String>): Flow<List<ChatSwitcherEntry>>

    @Query("SELECT id, title, isArchived FROM chat_sessions ORDER BY isArchived ASC, updatedAt DESC")
    fun observeChoices(): Flow<List<ChatSwitcherEntry>>
}
