package com.forgemind.app.data.history

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.forgemind.app.agent.HistoryRecallHit

/** Disposable app-private index only. Does not open or modify the canonical chat database. */
class SqliteHistoryVectorStore(private val database:()->SQLiteDatabase):HistoryVectorStore {
    private fun ref(c:Cursor)=HistoryVectorRef(c.getLong(0),c.getString(1),c.getString(2),c.getString(3),c.getInt(4),c.getInt(5),c.getInt(6),c.getString(7))
    override suspend fun completed(sessionId:String,modelId:String):Map<String,String> = database().rawQuery(
        "SELECT s.messageId,s.fingerprint FROM semantic_messages s JOIN indexed_messages i ON i.sessionId=s.sessionId AND i.messageId=s.messageId AND i.fingerprint=s.fingerprint WHERE s.sessionId=? AND s.modelId=?",
        arrayOf(sessionId,modelId)).use {c ->buildMap {while(c.moveToNext()) put(c.getString(0),c.getString(1))}}
    override suspend fun fragments(sessionId:String,messageId:String,fingerprint:String,modelId:String,afterId:Long,limit:Int):List<HistoryVectorFragment> = database().rawQuery(
        "SELECT $REF_COLUMNS,history_fts.text,v.data FROM history_fragments f JOIN indexed_messages i ON i.sessionId=f.sessionId AND i.messageId=f.messageId JOIN history_fts ON history_fts.rowid=f.id LEFT JOIN history_vectors v ON v.fragmentId=f.id AND v.modelId=? AND v.fingerprint=i.fingerprint WHERE f.sessionId=? AND f.messageId=? AND i.fingerprint=? AND f.id>? ORDER BY f.id LIMIT ?",
        arrayOf(modelId,sessionId,messageId,fingerprint,afterId.toString(),limit.coerceIn(1,32).toString())).use {c ->buildList {
            while(c.moveToNext()) add(HistoryVectorFragment(ref(c),c.getString(8),if(c.isNull(9)) null else c.getBlob(9)))}}
    override suspend fun put(fragment:HistoryVectorFragment,modelId:String,encoded:ByteArray):Boolean {
        val db=database();val r=fragment.ref
        db.beginTransaction()
        try {
            db.execSQL("INSERT OR REPLACE INTO history_vectors(fragmentId,modelId,fingerprint,data) SELECT f.id,?,?,? FROM history_fragments f JOIN indexed_messages i ON i.sessionId=f.sessionId AND i.messageId=f.messageId JOIN history_fts ON history_fts.rowid=f.id WHERE f.id=? AND f.sessionId=? AND f.messageId=? AND f.offsetChar=? AND i.fingerprint=? AND history_fts.text=?",
                arrayOf(modelId,r.fingerprint,encoded,r.id,r.sessionId,r.messageId,r.offsetChar,r.fingerprint,fragment.text))
            val changed=db.rawQuery("SELECT changes()",null).use {it.moveToFirst();it.getInt(0)>0}
            db.setTransactionSuccessful();return changed
        } finally {db.endTransaction()}
    }
    override suspend fun complete(sessionId:String,messageId:String,fingerprint:String,modelId:String):Boolean {
        val db=database();db.beginTransaction()
        try {
            db.execSQL("INSERT OR REPLACE INTO semantic_messages(sessionId,messageId,fingerprint,modelId) SELECT i.sessionId,i.messageId,i.fingerprint,? FROM indexed_messages i WHERE i.sessionId=? AND i.messageId=? AND i.fingerprint=? AND NOT EXISTS (SELECT 1 FROM history_fragments f LEFT JOIN history_vectors v ON v.fragmentId=f.id AND v.modelId=? AND v.fingerprint=i.fingerprint WHERE f.sessionId=i.sessionId AND f.messageId=i.messageId AND v.fragmentId IS NULL)",
                arrayOf(modelId,sessionId,messageId,fingerprint,modelId))
            val changed=db.rawQuery("SELECT changes()",null).use {it.moveToFirst();it.getInt(0)>0}
            db.setTransactionSuccessful();return changed
        } finally {db.endTransaction()}
    }
    override suspend fun scan(sessionId:String,messageIds:List<String>,modelId:String,afterId:Long,limit:Int):List<HistoryVectorRow> {
        if(messageIds.isEmpty()) return emptyList()
        require(messageIds.size<=300)
        return database().rawQuery("$SCAN_SQL AND f.messageId IN (${messageIds.joinToString(",") {"?"}}) AND f.id>? ORDER BY f.id LIMIT ?",
            (listOf(sessionId,modelId)+messageIds+listOf(afterId.toString(),limit.coerceIn(1,32).toString())).toTypedArray()).use {c ->buildList {
                while(c.moveToNext()) add(HistoryVectorRow(ref(c),c.getString(8),c.getBlob(9)))}}
    }
    override suspend fun restore(ref:HistoryVectorRef,modelId:String):HistoryRecallHit? = database().rawQuery(
        "SELECT history_fts.text FROM history_fragments f JOIN indexed_messages i ON i.sessionId=f.sessionId AND i.messageId=f.messageId JOIN history_fts ON history_fts.rowid=f.id JOIN semantic_messages s ON s.sessionId=i.sessionId AND s.messageId=i.messageId AND s.fingerprint=i.fingerprint WHERE f.id=? AND f.sessionId=? AND f.messageId=? AND f.offsetChar=? AND f.sourceChars=? AND i.fingerprint=? AND s.modelId=?",
        arrayOf(ref.id.toString(),ref.sessionId,ref.messageId,ref.offsetChar.toString(),ref.sourceChars.toString(),ref.fingerprint,modelId)).use {c ->
            if(!c.moveToFirst()) null else HistoryRecallHit(ref.messageId,ref.role,ref.orderIndex,ref.offsetChar,ref.sourceChars,c.getString(0),0.0)}
    override suspend fun invalidate(sessionId:String,messageId:String,modelId:String) {
        val db=database();db.beginTransaction()
        try {
            db.execSQL("DELETE FROM semantic_messages WHERE sessionId=? AND messageId=? AND modelId=?",arrayOf(sessionId,messageId,modelId))
            db.execSQL("DELETE FROM history_vectors WHERE modelId=? AND fragmentId IN (SELECT id FROM history_fragments WHERE sessionId=? AND messageId=?)",arrayOf(modelId,sessionId,messageId))
            db.setTransactionSuccessful()
        } finally {db.endTransaction()}
    }
    companion object {
        val CREATE_SQL=listOf(
            "CREATE TABLE history_vectors(fragmentId INTEGER PRIMARY KEY,modelId TEXT NOT NULL,fingerprint TEXT NOT NULL,data BLOB NOT NULL)",
            "CREATE TABLE semantic_messages(sessionId TEXT NOT NULL,messageId TEXT NOT NULL,fingerprint TEXT NOT NULL,modelId TEXT NOT NULL,PRIMARY KEY(sessionId,messageId))")
        const val REF_COLUMNS="f.id,f.sessionId,f.messageId,f.role,f.orderIndex,f.offsetChar,f.sourceChars,i.fingerprint"
        const val SCAN_SQL="SELECT $REF_COLUMNS,v.modelId,v.data FROM history_fragments f JOIN indexed_messages i ON i.sessionId=f.sessionId AND i.messageId=f.messageId JOIN semantic_messages s ON s.sessionId=i.sessionId AND s.messageId=i.messageId AND s.fingerprint=i.fingerprint JOIN history_vectors v ON v.fragmentId=f.id AND v.fingerprint=i.fingerprint AND v.modelId=s.modelId WHERE f.sessionId=? AND s.modelId=?"
    }
}
