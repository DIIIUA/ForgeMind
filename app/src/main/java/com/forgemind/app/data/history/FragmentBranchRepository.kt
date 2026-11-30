package com.forgemind.app.data.history

import androidx.room.withTransaction
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.model.ConversationActions
import com.forgemind.app.data.model.FragmentBranchFactory
import java.util.UUID

class FragmentBranchSourceMissingException:IllegalStateException("Fragment source no longer exists")

class FragmentBranchRepository(private val db:ForgeMindDatabase) {
    suspend fun create(claim:FragmentBranchClaim,render:(String,String,String)->String):String=db.withTransaction {
        val owner=claim.request.sessionId
        val source=db.sessionDao().getById(owner) ?: throw FragmentBranchSourceMissingException()
        val originalExists=db.openHelper.readableDatabase.query(
            "SELECT role FROM chat_messages WHERE sessionId=? AND id=?",arrayOf(owner,claim.request.messageId)
        ).use {it.moveToFirst() && it.getString(0) in setOf("USER","ASSISTANT")}
        if(!originalExists) throw FragmentBranchSourceMissingException()
        // Reading titles must not hydrate every other chat's large compaction summary.
        val titles=db.openHelper.readableDatabase.query("SELECT title FROM chat_sessions").use {cursor ->
            buildSet {while(cursor.moveToNext()) add(cursor.getString(0))}
        }
        val id=UUID.randomUUID().toString();val messageId=UUID.randomUUID().toString()
        for((table,key) in listOf("chat_sessions" to id,"chat_messages" to messageId)) {
            check(!db.openHelper.readableDatabase.query("SELECT 1 FROM $table WHERE id=?",arrayOf(key)).use {it.moveToFirst()}) {
                "New fragment branch identity already exists"
            }
        }
        val draft=FragmentBranchFactory.create(source,claim,ConversationActions.nextBranchTitle(source.title,titles),
            id,messageId,System.currentTimeMillis(),render)
        // Either both rows are committed or neither is; the original chat/message is never updated.
        db.sessionDao().upsert(draft.session)
        db.messageDao().upsert(draft.message)
        id
    }
}
