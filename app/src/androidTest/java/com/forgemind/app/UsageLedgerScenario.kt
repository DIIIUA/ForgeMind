package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import androidx.room.Room
import com.forgemind.app.data.archive.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.usage.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Emulator-only migration, crash recovery, archive/copy and deletion accounting acceptance. */
class UsageLedgerScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?) {super.onCreate(arguments);start()}
    override fun onStart() {
        val result=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")) {"Synthetic data: emulator only"}
            runBlocking(Dispatchers.IO) {
                val name="qa-usage-${UUID.randomUUID()}.db"
                val path=targetContext.getDatabasePath(name).apply {parentFile!!.mkdirs()}
                val root=File(targetContext.cacheDir,"qa-usage-${UUID.randomUUID()}").apply {mkdirs()}
                val schema=Json.parseToJsonElement(context.assets.open("forgemind-schema-v14.json").bufferedReader().use {it.readText()}).jsonObject.getValue("database").jsonObject
                SQLiteDatabase.openOrCreateDatabase(path,null).use { old ->
                    schema.getValue("entities").jsonArray.forEach { entity ->
                        val obj=entity.jsonObject;val table=obj.getValue("tableName").jsonPrimitive.content
                        old.execSQL(obj.getValue("createSql").jsonPrimitive.content.replace("\u0024{TABLE_NAME}",table))
                        obj.getValue("indices").jsonArray.forEach { index ->old.execSQL(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\u0024{TABLE_NAME}",table))}
                    };old.version=14
                }
                val db=Room.databaseBuilder(targetContext,ForgeMindDatabase::class.java,name)
                    .addMigrations(ForgeMindDatabase.MIGRATION_14_15,ForgeMindDatabase.MIGRATION_15_16, ForgeMindDatabase.MIGRATION_16_17)
                    .addCallback(ForgeMindDatabase.LOSSLESS_STORAGE_CALLBACK).build()
                val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
                try {
                    check(db.openHelper.readableDatabase.version==17)
                    db.sessionDao().upsert(ChatSessionEntity("chat","History"))
                    db.messageDao().upsert(ChatMessageEntity("answer","chat",0,"ASSISTANT",content="KEEP_TEXT",thinking="KEEP_THINKING"))
                    val row=UsageAttemptRecord("paid",sessionId="chat",messageId="answer",startedAt=1,
                        usage=TokenUsage(1000,2000,0),usageReported=true,usageFinal=true,outcome="SUCCEEDED",
                        pricing=ModelTokenPricing(input="5",cachedInput="1",output="15"))
                    val repo=UsageLedgerRepository(db.usageLedgerDao(),scope)
                    repo.save(row);repo.save(row.copy(id="interrupted",chargeId="interrupted",usageFinal=false,outcome="RUNNING"))
                    check(db.usageLedgerDao().get("interrupted")!!.record().outcome=="RUNNING")
                    val restarted=UsageLedgerRepository(db.usageLedgerDao(),scope)
                    restarted.save(row) // Waits for its startup recovery before any new attempt starts.
                    check(db.usageLedgerDao().get("interrupted")!!.record().outcome=="INTERRUPTED")
                    val manager=ChatArchiveManager(db,File(root,"chat_files"))
                    val bytes=ByteArrayOutputStream();manager.exportFullZip(bytes,setOf("chat"))
                    val bundle=ArchivePreviewReader.inspectDetailed(bytes.toByteArray().inputStream()).bundle
                    check(bundle.usageAttempts.size==2)
                    val result=manager.importFullZip(bytes.toByteArray().inputStream(),mode=ArchiveImportMode.COPY)
                    check(result.integrityVerified)
                    val all=db.usageLedgerDao().all().map {it.record()}
                    check(all.size==4 && all.count {it.countInGlobal}==2)
                    check(all.filterNot {it.countInGlobal}.all {it.sessionId!="chat" && it.messageId!="answer"})
                    check(db.messageDao().getMessage("chat","answer")!!.thinking=="KEEP_THINKING")
                    db.openHelper.writableDatabase.execSQL("DELETE FROM chat_sessions WHERE id='chat'")
                    check(db.usageLedgerDao().get("paid")!!.record()==row)
                } finally {scope.cancel();db.close();targetContext.deleteDatabase(name);root.deleteRecursively()}
            }
            result.putString("usage_scenario","PASS");finish(Activity.RESULT_OK,result)
        } catch(t:Throwable) {result.putString("usage_scenario","FAIL: ${t.message}");finish(Activity.RESULT_CANCELED,result)}
    }
}
