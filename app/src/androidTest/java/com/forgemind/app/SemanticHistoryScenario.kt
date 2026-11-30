package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.history.*
import com.forgemind.app.data.memory.SemanticEmbedder
import kotlinx.coroutines.*

/** Emulator-only native FTS/vector adapter acceptance with deterministic synthetic embeddings. */
class SemanticHistoryScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?) {super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")) {"Synthetic fixture: emulator only"}
            runBlocking(Dispatchers.IO) {
                SQLiteDatabase.create(null).use {db ->
                    HistoryRecallIndex.CREATE_SQL.take(4).forEach {db.execSQL(it)}
                    db.execSQL("INSERT INTO indexed_messages VALUES('chat','old','hash:USER:1')")
                    db.execSQL("INSERT INTO history_fragments VALUES(1,'chat','old','USER',1,0,23)")
                    db.execSQL("INSERT INTO history_fts(rowid,text) VALUES(1,'Сохрани исходный документ')")
                    HistoryRecallIndex.upgradeDerivedIndex(db,1,2)
                    check(db.rawQuery("SELECT text FROM history_fts",null).use {it.moveToFirst();it.getString(0)}=="Сохрани исходный документ")
                    val store=SqliteHistoryVectorStore {db}
                    val embeddings=object:SemanticEmbedder {
                        override val embeddingModelId="synthetic-model"
                        override val embeddingsReady=true
                        override suspend fun embed(text:String)=listOf(FloatArray(512) {if(it==0) 1f else 0f})
                    }
                    val h=HistoryMessageHeader(ChatMessageEntity("old","chat",1,"USER"),"hash")
                    val index=HistorySemanticIndex(store,embeddings)
                    check(index.indexMessage("chat",h))
                    val result=index.search("chat",listOf(h),"Keep the original file")
                    check(result.hits.single().messageId=="old" && !result.pending)
                    check(index.search("other",listOf(h),"Keep file").hits.isEmpty())
                    db.execSQL("UPDATE history_vectors SET data=X'0102'")
                    check(index.search("chat",listOf(h),"Keep file").hits.isEmpty())
                    check(store.completed("chat",embeddings.embeddingModelId).isEmpty())
                    check(index.indexMessage("chat",h))
                    db.execSQL("UPDATE indexed_messages SET fingerprint='changed:USER:1'")
                    check(index.search("chat",listOf(h.copy(contentHash="changed")),"Keep file").hits.isEmpty())
                    check(db.rawQuery("SELECT COUNT(*) FROM history_fts",null).use {it.moveToFirst();it.getInt(0)}==1)
                }
            }
            report.putString("semantic_history","PASS");finish(Activity.RESULT_OK,report)
        } catch(t:Throwable) {report.putString("semantic_history","FAIL: ${t.message}");finish(Activity.RESULT_CANCELED,report)}
    }
}
