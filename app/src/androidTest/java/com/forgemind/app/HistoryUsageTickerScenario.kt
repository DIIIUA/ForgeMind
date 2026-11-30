package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.view.Choreographer
import com.forgemind.app.data.db.*
import com.forgemind.app.data.history.*
import com.forgemind.app.data.model.*
import com.forgemind.app.data.usage.*
import com.forgemind.app.edge.AiMarqueeTickerView
import com.forgemind.app.llm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.File
import java.util.UUID

/** Emulator-only synthetic Room and native Canvas acceptance. No owner keys/network/services. */
class HistoryUsageTickerScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?) {super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")) {"Synthetic acceptance: emulator only"}
            val root=File(targetContext.noBackupFilesDir,"qa-history-usage-"+UUID.randomUUID()).apply {check(mkdirs())}
            val isolated=object:ContextWrapper(targetContext) {
                override fun getApplicationContext():Context=this
                override fun getApplicationInfo()=ApplicationInfo(super.getApplicationInfo()).apply {dataDir=root.absolutePath}
                override fun getFilesDir()=File(root,"files").apply {mkdirs()}
                override fun getCacheDir()=File(root,"cache").apply {mkdirs()}
                override fun getNoBackupFilesDir()=File(root,"noBackup").apply {mkdirs()}
                override fun getDatabasePath(name:String)=File(root,"databases/$name").apply {parentFile?.mkdirs()}
            }
            runBlocking(Dispatchers.IO) {databaseCases(isolated)}
            val renders=File(root,"renders").apply {check(mkdirs())}
            runOnMainSync {tickerCases(renders)}
            report.putBoolean("actual_room_stale_revision_detected",true)
            report.putBoolean("actual_room_observer_survives_failed_body_read",true)
            report.putBoolean("native_openrouter_paid_free_ledger_and_estimates",true)
            report.putBoolean("native_x1_x2_x3_canvas_seams",true)
            report.putBoolean("native_x2_x3_last_line_keeps_moving",true)
            report.putString("artifact_directory",renders.absolutePath)
            finish(Activity.RESULT_OK,report)
        } catch(error:Throwable) {
            report.putString("failure",error.stackTraceToString())
            finish(Activity.RESULT_CANCELED,report)
        }
    }

    private suspend fun databaseCases(context:Context) {
        val db=ForgeMindDatabase.build(context)
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        try {
            db.sessionDao().upsert(ChatSessionEntity("chat","Native history",createdAt=1,updatedAt=1))
            db.sessionDao().upsert(ChatSessionEntity("other","Other owner",createdAt=1,updatedAt=1))
            val original=ChatMessageEntity("answer","chat",0,"ASSISTANT",content="Original answer END",
                thinking="Initial reasoning END",isStreaming=true,createdAt=1)
            db.messageDao().upsert(original)
            db.messageDao().upsert(ChatMessageEntity("other-answer","other",0,"ASSISTANT",content="OTHER_OWNER_END",createdAt=1))
            val source=ChatHistorySource(db)
            val stale=checkNotNull(source.snapshot("chat"))
            db.messageDao().upsert(original.copy(thinking="Updated reasoning CHECKPOINT_END"))
            val denied=runCatching {source.hydrate(stale.headers)}.exceptionOrNull()
            check(denied is StaleHistorySnapshotException) {"Actual Room stale revision not detected: $denied"}

            val fail=java.util.concurrent.atomic.AtomicBoolean(true)
            val wrapper=object:LazyHistorySource by source {
                override suspend fun hydrate(headers:List<HistoryMessageHeader>):List<ChatMessageEntity> {
                    if(fail.get()) throw java.io.IOException("Synthetic temporary body read failure")
                    return source.hydrate(headers)
                }
            }
            val errorSeen=CompletableDeferred<Unit>();val recovered=CompletableDeferred<HistoryPage>()
            val job=scope.launch {
                LazyChatHistory(wrapper).observe(HistoryWindow("chat")).collect {page ->
                    check(page.sessionId=="chat")
                    check(page.messages.all {it.sessionId=="chat" && !it.content.contains("OTHER_OWNER_END")})
                    if(page.error) errorSeen.complete(Unit)
                    if(page.messages.any {it.content.endsWith("RECOVERED_END")}) recovered.complete(page)
                }
            }
            try {
                withTimeout(10_000) {errorSeen.await()}
                check(job.isActive) {"Read failure completed the native Room observer"}
                fail.set(false)
                db.messageDao().upsert(original.copy(content="Saved after read failure RECOVERED_END",
                    thinking="Updated reasoning CHECKPOINT_END",isStreaming=false))
                val page=withTimeout(10_000) {recovered.await()}
                check(!page.error && page.messages.single().thinking.endsWith("CHECKPOINT_END"))
            } finally {job.cancelAndJoin()}

            val ledger=UsageLedgerRepository(db.usageLedgerDao(),scope)
            for((model,amount) in listOf("@preset/native-synthetic" to "0.0001234","synthetic/ordinary:free" to "0")) {
                val client=OkHttpClient.Builder().addInterceptor {chain ->
                    check(chain.request().url.host=="openrouter.ai")
                    val body="data: {\"choices\":[{\"delta\":{\"content\":\"Synthetic native reply END\"},\"finish_reason\":\"stop\"}]}\n\n"+
                        "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":144,\"completion_tokens\":12,\"cost\":$amount,\"prompt_tokens_details\":{\"cached_tokens\":0},\"completion_tokens_details\":{\"reasoning_tokens\":3}}}\n\n"+
                        "data: [DONE]\n\n"
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(body.toResponseBody("text/event-stream".toMediaType())).build()
                }.build()
                try {
                    val config=ProviderConfig(ProviderType.OPENROUTER.id,baseUrl="",modelId=model,apiKeysRaw="native-fixture-key",
                        modelPrices=mapOf(model to ModelTokenPricing(input="1.2",output="2.4")))
                    LlmRouter(openAiClient=OpenAiCompatibleClient(client),usageRecorder=ledger).streamChat(config,
                        listOf(LlmWireMessage(LlmRole.USER,"Synthetic native request")),emptyList(),
                        sessionId="chat",messageId="answer",turnId=model).toList()
                } finally {client.connectionPool.evictAll();client.dispatcher.executorService.shutdown()}
            }
            check(!ledger.storageError.value)
            val saved=db.usageLedgerDao().all()
            check(saved.size==2)
            val rows=saved.map {it.record()}
            check(rows.all {it.sessionId=="chat" && it.messageId=="answer" && it.usageFinal && it.outcome=="SUCCEEDED"})
            check(rows.all {it.usage.input==144L && it.usage.output==12L && it.estimatedInput>0 && it.estimatedOutput>0})
            check(rows.map {TokenAccounting.money(checkNotNull(TokenAccounting.cost(it)).knownTotal)}.toSet()==setOf("0","0.0001234"))
            check(rows.all {TokenAccounting.cost(it)?.currency=="USD" && TokenAccounting.liveEstimate(it)!=null})
            check(saved.none {it.payload.contains("native-fixture-key") || it.payload.contains("Synthetic native reply")})
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
            db.close()
        }
    }

    private fun tickerCases(directory:File) {
        val density=targetContext.resources.displayMetrics.density
        val width=900;val height=(AiMarqueeTickerView.FIXED_STRIP_HEIGHT_DP*density).toInt()
        val message="Начало ответа. Спокойно читаем весь текст, включая последнюю строку. "+
            "Никакого скачка к началу: текст уходит за край, а затем плавно входит снова. КОНЕЦ ОТВЕТА."
        for((label,font) in listOf("x1" to 20f,"x2" to 15f,"x3" to 12f)) {
            val view=AiMarqueeTickerView(targetContext)
            view.layout(0,0,width,height)
            view.applyStyle(Color.BLACK,Color.WHITE,Color.CYAN,0.52f,44f,font)
            view.updateLiveText(label,message,false)
            fun field(name:String)=AiMarqueeTickerView::class.java.getDeclaredField(name).apply {isAccessible=true}
            fun render(name:String):Bitmap {
                val bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                File(directory,"$label-$name.png").outputStream().use {check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
                return bitmap
            }
            val initial=render("start");initial.recycle()
            val axis=if(label=="x1") "scrollOffsetPx" else "verticalScrollPx"
            val extent=if(label=="x1") field("textWidthPx").getFloat(view) else
                (field("cachedMultiLayout").get(view) as android.text.StaticLayout).height.toFloat()
            val viewport=if(label=="x1") width.toFloat() else height-6f*density
            val gap=if(label=="x1") 64f*density else
                (field("cachedMultiLayout").get(view) as android.text.StaticLayout).getLineBottom(0).toFloat()
            val period=maxOf(extent,viewport)+gap
            if(label!="x1") {
                val lastFullyVisible=extent-viewport
                check(lastFullyVisible>0)
                field(axis).setFloat(view,lastFullyVisible)
                val tail=render("last-line");tail.recycle()
                field("isRunningFrames").setBoolean(view,true)
                field("lastFrameNanos").setLong(view,1_000_000_000L)
                val callback=field("frameCallback").get(view) as Choreographer.FrameCallback
                try {callback.doFrame(1_020_000_000L)} finally {
                    field("isRunningFrames").setBoolean(view,false)
                    Choreographer.getInstance().removeFrameCallback(callback)
                }
                check(field(axis).getFloat(view)>lastFullyVisible) {"$label reset on the last line"}
            }
            field(axis).setFloat(view,period-1f);val before=render("seam-before")
            field(axis).setFloat(view,1f);val after=render("seam-after")
            val margin=(30f*density).toInt()
            val verticalMargin=(15f*density).toInt()
            var same=0;var total=0;var varied=0
            val base=after.getPixel(width/2,height/2)
            for(y in verticalMargin until height-verticalMargin) for(x in margin until width-margin-2) {
                val actual=after.getPixel(x,y)
                val previous=before.getPixel(x+if(label=="x1") 2 else 0,y+if(label=="x1") 0 else 2)
                if(actual==previous) same++
                if(actual!=base) varied++
                total++
            }
            File(directory,"$label-pixel-proof.txt").writeText("same=$same total=$total varied=$varied\n")
            check(varied>50 && same.toDouble()/total>0.99) {"$label discontinuous Canvas seam: $same/$total, varied=$varied"}
            before.recycle();after.recycle()
        }
    }
}
