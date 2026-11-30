package com.forgemind.app.data.history

import android.database.Cursor
import androidx.room.withTransaction
import com.forgemind.app.data.db.ForgeMindDatabase
import com.forgemind.app.data.db.LargeTextStorage

class RoomActionJournalStore(private val db:ForgeMindDatabase):ActionJournalStore {
    suspend fun snapshotHeaders(sessionId:String,limit:Int):List<ActionJournalSnapshot> = db.withTransaction {
        db.openHelper.readableDatabase.query(ActionJournalSql.SNAPSHOTS,arrayOf(sessionId,limit.coerceIn(1,100))).use {c ->
            buildList {while(c.moveToNext()) add(ActionJournalSnapshot(c.getString(0),c.getLong(1),c.getString(2),c.getString(3),c.getInt(4)!=0,c.getInt(5)!=0))}
        }
    }
    private fun row(c:Cursor,sid:String)=ActionJournalRow(sid,c.getString(0),c.getInt(1),c.getLong(2),c.getString(3).orEmpty().ifBlank { "tool" },c.getInt(4)!=0)
    private fun ownedRow(sid:String,id:String):ActionJournalRow = db.openHelper.readableDatabase
        .query(ActionJournalSql.CURSOR,arrayOf(sid,id)).use { c ->
            check(c.moveToFirst()) { "Journal entry was removed or does not belong to this chat" };row(c,sid)
        }
    override suspend fun page(sessionId:String,beforeId:String?,limit:Int,onlyErrors:Boolean,category:String):ActionJournalPage = db.withTransaction {
        check(db.openHelper.readableDatabase.query("SELECT 1 FROM chat_sessions WHERE id=?",arrayOf(sessionId)).use { it.moveToFirst() }) { "Chat no longer exists" }
        val before=beforeId?.let { ownedRow(sessionId,it) }
        val args=arrayOf<Any>(sessionId,if(onlyErrors)1 else 0,category,category,if(before==null)0 else 1,
            before?.createdAt?:0L,before?.createdAt?:0L,before?.orderIndex?:0,before?.orderIndex?:0,before?.messageId.orEmpty(),limit+1)
        val rows=db.openHelper.readableDatabase.query(ActionJournalSql.PAGE,args).use { c ->
            buildList { while(c.moveToNext()) add(row(c,sessionId)) }
        }
        ActionJournalPage(sessionId,rows.take(limit),if(rows.size>limit) rows[limit-1].messageId else null)
    }
    override suspend fun result(sessionId:String,messageId:String):ActionJournalResult = db.withTransaction {
        val row=ownedRow(sessionId,messageId)
        val inline=db.openHelper.readableDatabase.query(
            "SELECT content FROM chat_messages WHERE sessionId=? AND id=? AND role='TOOL'",arrayOf(sessionId,messageId)).use { c ->
            check(c.moveToFirst());c.getString(0)
        }
        ActionJournalResult(row,checkNotNull(LargeTextStorage(db).text("chat_messages",messageId,"content",inline)))
    }
    override suspend fun preview(sessionId:String,messageId:String):String = db.withTransaction {
        ownedRow(sessionId,messageId)
        // Previews do not hydrate every large result. Full reads use the existing integrity checker.
        val sqlite=db.openHelper.readableDatabase
        val chunk=sqlite.query("SELECT f.byteCount,c.data FROM large_text_fields f LEFT JOIN large_text_chunks c ON c.ownerTable=f.ownerTable AND c.ownerId=f.ownerId AND c.fieldName=f.fieldName AND c.partIndex=0 WHERE f.ownerTable='chat_messages' AND f.ownerId=? AND f.fieldName='content'",arrayOf(messageId))
            .use { c -> if(!c.moveToFirst()) null else {
                check(c.getLong(0)>0 && !c.isNull(1)) { "Journal text chunk is missing; original data retained" }
                c.getBlob(1).also { check(it.isNotEmpty()) { "Journal text chunk is empty" } }
            } }
        val prefix=if(chunk!=null) chunk.toString(Charsets.UTF_8) else sqlite.query(
            "SELECT substr(content,1,512) FROM chat_messages WHERE sessionId=? AND id=? AND role='TOOL'",arrayOf(sessionId,messageId))
            .use { c -> check(c.moveToFirst());c.getString(0).orEmpty() }
        com.forgemind.app.agent.ChatHistoryReadPolicy.slice(prefix,0,500).text
    }
}
