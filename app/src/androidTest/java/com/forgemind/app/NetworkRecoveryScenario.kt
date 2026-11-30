package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.model.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** Actual engine/Room/local HTTP acceptance. Refuses real phones; never uses owner providers or tools. */
class NetworkRecoveryScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?) {super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")) {"Synthetic fixture: emulator only"}
            runBlocking(Dispatchers.IO) {
                val c=(targetContext.applicationContext as ForgeMindApp).container
                check(!c.agentEngine.isRunning.value) {"Another run is active"}
                val old=c.settingsRepo.agentSettings.value
                val favorites=c.settingsRepo.favoriteModels.value.map {it.split("::",limit=2)}.filter {it.size==2}
                favorites.forEach {c.settingsRepo.toggleFavoriteModel(it[0],it[1])}
                try {
                    c.settingsRepo.saveAgentSettings(old.copy(enableTools=false,autoApproveAll=true,autoCompactContext=false,
                        thinkEveryToolCalls=0,maxTurns=3,memoryEnabled=false,historyRecallEnabled=false))
                    for(mode in listOf("permanent","partial","draft","stop")) {
                        val server=ServerSocket(0,4,InetAddress.getByName("127.0.0.1"));server.soTimeout=15000
                        val sid="qa-network-${UUID.randomUUID()}";val provider="qa-network-${UUID.randomUUID()}"
                        val cfg=ProviderConfig(provider,baseUrl="http://127.0.0.1:${server.localPort}/chat",rawEndpointUrl=true,
                            modelId="synthetic",contextWindow=128000,maxTokens=1024,authMode=ProviderAuthMode.NONE,
                            wireProtocolOverride=WireProtocol.OPENAI_COMPAT,enableThinking=false)
                        c.settingsRepo.saveProviderConfig(cfg)
                        c.db.sessionDao().upsert(ChatSessionEntity(sid,"Network recovery QA",providerId=provider,modelId=cfg.modelId))
                        val requests=CopyOnWriteArrayList<String>();val partial="часть ".repeat(5000)+"PARTIAL_TAIL"
                        val worker=launch(Dispatchers.IO) {
                            repeat(if(mode in listOf("partial","draft")) 2 else 1) {i->server.accept().use {socket ->
                                socket.soTimeout=10000;val input=socket.getInputStream();val headers=StringBuilder()
                                while(!headers.endsWith("\r\n\r\n")) {val b=input.read();check(b>=0);headers.append(b.toChar())}
                                val length=headers.lines().first {it.startsWith("Content-Length:",true)}.substringAfter(':').trim().toInt()
                                val bytes=ByteArray(length);var offset=0
                                while(offset<length) {val n=input.read(bytes,offset,length-offset);check(n>0);offset+=n}
                                requests+=bytes.toString(Charsets.UTF_8)
                                val status=if(mode=="permanent") "400 Bad Request" else if(mode=="stop") "503 Unavailable" else "200 OK"
                                val body=if(mode !in listOf("partial","draft")) "synthetic error" else {
                                    val value=buildJsonObject {putJsonArray("choices") {addJsonObject {
                                        putJsonObject("delta") {
                                            if(mode=="draft" && i==0) putJsonArray("tool_calls") {addJsonObject {
                                                put("index",0);put("id","draft-id");putJsonObject("function") {put("name","write_file");put("arguments","{\"path\":\"ORIGINAL_TOOL_ARG")}
                                            }} else {
                                                put("content",if(i==0) partial else "RECOVERY_DONE");if(i==0) put("reasoning_content","THINKING_KEPT")
                                            }
                                        }
                                        if(i>0) put("finish_reason","stop")
                                    }}}
                                    "data: $value\n\n"+(if(i>0) "data: [DONE]\n\n" else "")
                                }
                                val payload=body.toByteArray();val wait=if(mode=="stop") "Retry-After: 10\r\n" else ""
                                socket.getOutputStream().apply {
                                    write("HTTP/1.1 $status\r\nContent-Type: text/event-stream\r\nContent-Length: ${payload.size}\r\n${wait}Connection: close\r\n\r\n".toByteArray());write(payload);flush()
                                }
                            }}
                        }
                        try {
                            withContext(Dispatchers.Main) {c.agentEngine.sendUserTurn(sid,"Return the requested synthetic answer",emptyList()) {}}
                            if(mode=="stop") {
                                withTimeout(10000) {while(requests.isEmpty()) delay(20)}
                                delay(250);withContext(Dispatchers.Main) {c.agentEngine.cancelRun()}
                            }
                            withTimeout(20000) {while(c.agentEngine.isRunning.value) delay(30)}
                            worker.join()
                            val rows=c.db.messageDao().getForSession(sid).filter {it.role=="ASSISTANT"}
                            check(requests.size==(if(mode in listOf("partial","draft")) 2 else 1))
                            if(mode=="partial") {
                                check(rows.size==2 && rows[0].content.contains("PARTIAL_TAIL") && rows[0].thinking=="THINKING_KEPT")
                                check(rows[1].parentMessageId==rows[0].id && rows[1].content.contains("RECOVERY_DONE"))
                                check(requests[1].contains("новый запрос"))
                            }
                            if(mode=="draft") {
                                check(rows.size==2 && rows[0].toolCardsJson.contains("ORIGINAL_TOOL_ARG"))
                                check(rows[0].toolCallsJson=="[]" && requests[1].contains("tool_cards"))
                            }
                            report.putString("network_$mode","PASS")
                        } finally {
                            server.close();worker.cancelAndJoin();c.agentEngine.cancelRun()
                            c.db.sessionDao().deleteById(sid);c.settingsRepo.removeProvider(provider)
                        }
                    }
                } finally {c.settingsRepo.saveAgentSettings(old);favorites.forEach {c.settingsRepo.toggleFavoriteModel(it[0],it[1])}}
            }
            finish(Activity.RESULT_OK,report)
        } catch(t:Throwable) {report.putString("network_recovery","FAIL: ${t.message}");finish(Activity.RESULT_CANCELED,report)}
    }
}
