package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.os.Bundle
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.forgemind.app.data.db.*
import com.forgemind.app.data.history.*
import com.forgemind.app.agent.ContextHistoryPolicy
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.UUID
import java.util.Collections
import java.util.concurrent.Executor

/** Emulator-only legacy migration and real Room query-bound acceptance. Not a phone fixture. */
class LazyHistoryScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?) {super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")) {"Synthetic data: emulator only"}
            runBlocking(Dispatchers.IO) {
                val name="qa-lazy-history-${UUID.randomUUID()}.db"
                val schema=Json.parseToJsonElement(context.assets.open("forgemind-schema-v16.json").bufferedReader().use {it.readText()}).jsonObject.getValue("database").jsonObject
                val helper=FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(targetContext).name(name)
                    .callback(object:SupportSQLiteOpenHelper.Callback(16) {
                        override fun onCreate(db:androidx.sqlite.db.SupportSQLiteDatabase) {
                            schema.getValue("entities").jsonArray.forEach { entity ->
                                val obj=entity.jsonObject;val table=obj.getValue("tableName").jsonPrimitive.content
                                db.execSQL(obj.getValue("createSql").jsonPrimitive.content.replace("\u0024{TABLE_NAME}",table))
                                obj["indices"]?.jsonArray.orEmpty().forEach {index ->db.execSQL(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\u0024{TABLE_NAME}",table))}
                            }
                        }
                        override fun onUpgrade(db:androidx.sqlite.db.SupportSQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unexpected legacy upgrade")
                    }).build())
                val longOriginal="Исходный ответ 🚀\n".repeat(20_000)+"ORIGINAL_END"
                val longThinking="Мысль🧠".repeat(20_000)+"THINKING_END"
                fun values(table:String):ContentValues {
                    val entity=schema.getValue("entities").jsonArray.first {it.jsonObject["tableName"]?.jsonPrimitive?.content==table}.jsonObject
                    return ContentValues().apply {entity.getValue("fields").jsonArray.forEach {field ->
                        val item=field.jsonObject;if(item["notNull"]?.jsonPrimitive?.boolean==true) {
                            val key=item.getValue("columnName").jsonPrimitive.content
                            if(item["affinity"]?.jsonPrimitive?.content=="INTEGER") put(key,0) else put(key,"")
                        }
                    }}
                }
                try {
                    val old=helper.writableDatabase
                    old.beginTransaction()
                    try {
                        old.insert("chat_sessions",0,values("chat_sessions").apply {put("id","chat");put("title","15k legacy");put("branchSelectionsJson","{}");put("agentTaskJson","{}")})
                        repeat(15_194) {i ->old.insert("chat_messages",0,values("chat_messages").apply {
                            put("id","m$i");put("sessionId","chat");put("orderIndex",i);put("createdAt",i.toLong())
                            put("role",if(i%2==0) "USER" else "ASSISTANT");put("parentMessageId",if(i==0) "__root__" else "m${i-1}")
                            put("content",if(i==100) longOriginal else "Original $i");put("thinking",if(i==100) longThinking else "")
                            put("toolCallsJson",if(i==101) "[{\"id\":\"old-call\",\"argumentsJson\":\""+"я".repeat(100_000)+"\"}]" else "[]")
                            put("toolCardsJson","[]");put("attachmentsJson","[]")
                        })}
                        LargeTextSqlite.spillOversizedRows(old)
                        old.setTransactionSuccessful()
                    } finally {old.endTransaction()}
                } finally {helper.close()}
                val queries=Collections.synchronizedList(mutableListOf<String>())
                val db=Room.databaseBuilder(targetContext,ForgeMindDatabase::class.java,name)
                    .addMigrations(ForgeMindDatabase.MIGRATION_16_17).addCallback(ForgeMindDatabase.LOSSLESS_STORAGE_CALLBACK)
                    .setQueryCallback({sql,_ ->queries+=sql},Executor {it.run()}).build()
                try {
                    val migrationStart=System.nanoTime()
                    check(db.openHelper.writableDatabase.version==17)
                    val migrationMs=(System.nanoTime()-migrationStart)/1_000_000
                    val source=ChatHistorySource(db)
                    val t0=System.nanoTime();val snapshot=source.snapshot("chat")!!;val headersMs=(System.nanoTime()-t0)/1_000_000
                    check(snapshot.headers.size==15_194)
                    check(snapshot.headers.all {it.graph.content.isEmpty() && it.graph.thinking.isEmpty()})
                    check(snapshot.headers.first {it.graph.id=="m101"}.graph.toolCallsJson=="[{\"id\":\"old-call\"}]")
                    val loader=LazyChatHistory(source);queries.clear()
                    val t1=System.nanoTime();val page=loader.load(snapshot,HistoryWindow("chat"));val pageMs=(System.nanoTime()-t1)/1_000_000
                    check(page.messages.size==60)
                    val bodyQueries=queries.count {it.contains("SELECT * FROM chat_messages",true)}
                    check(bodyQueries==60)
                    queries.clear();loader.load(snapshot,HistoryWindow("chat"));check(queries.none {it.contains("SELECT * FROM chat_messages",true)})
                    val parent=snapshot.headers.last {it.graph.role=="USER"}.graph.id
                    val selected=ContextHistoryPolicy.select(snapshot.branch(parent).map {it.graph},20,false,6)
                    check(selected.messages.size==20)
                    check(source.hydrate(snapshot.branch(parent).takeLast(20)).size==20)
                    val oldHeader=snapshot.headers.first {it.graph.id=="m100"}
                    val restored=source.hydrate(listOf(oldHeader)).single()
                    check(restored.content==longOriginal && restored.thinking==longThinking)
                    db.messageDao().upsert(restored.copy(thinking="CHANGED_THINKING"))
                    check(runCatching {source.hydrate(listOf(oldHeader))}.isFailure)
                    db.openHelper.writableDatabase.execSQL("UPDATE chat_messages SET content='RAW_EDIT' WHERE id='m0'")
                    val edited=source.snapshot("chat")!!.headers.first {it.graph.id=="m0"}
                    check(source.content(edited)=="RAW_EDIT")
                    val count=db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM chat_messages").use {it.moveToFirst();it.getInt(0)}
                    check(count==15_194)
                    report.putString("lazy_query_metrics","migration_ms=$migrationMs headers_ms=$headersMs page_ms=$pageMs body_queries=$bodyQueries rows=$count")
                } finally {db.close();targetContext.deleteDatabase(name)}
            }
            report.putString("lazy_history","PASS");finish(Activity.RESULT_OK,report)
        } catch(t:Throwable) {report.putString("lazy_history","FAIL: ${t.message}");finish(Activity.RESULT_CANCELED,report)}
    }
}
