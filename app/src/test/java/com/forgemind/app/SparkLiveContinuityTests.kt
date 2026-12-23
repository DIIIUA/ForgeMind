package com.forgemind.app

import com.forgemind.app.agent.EditableInstructionLayers
import com.forgemind.app.data.model.*
import com.forgemind.app.voice.realtime.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class SparkLiveContinuityTests {
    @Test fun ownerPersonaSurvivesWithoutReplacingAnyProvidersActualIdentity() {
        val owner = "My name is Alice. Use feminine speech and a warm character."
        for (protocol in RealtimeVoiceProtocol.entries) for (own in listOf(false,true)) {
            val final = VoiceDialogueInstructions.anchor(EditableInstructionLayers(model="",global=owner,assistant="",chat="").compose(
                VoiceDialogueInstructions.forMode(own)), "deployment-alias")
            assertTrue(final.contains(owner))
            assertTrue(final.indexOf("runtime identity boundary") > final.indexOf(owner))
            assertTrue(final.contains("Retain your actual identity alongside the persona"))
            val setup = RealtimeWire(RealtimeVoiceProfile(protocol=protocol)).setup(final)
            assertTrue(setup.toString().contains("runtime identity boundary"))
            assertFalse(final.contains("You are Gemini"))
        }
    }
    @Test fun silenceRecoveryIsBoundedAndDoesNotContainAReplayedHumanTurnOrCommand() {
        val r=VoiceResponseRecovery(graceMs=20,maxAttempts=2)
        r.newInput(0)
        assertEquals(VoiceResponseRecovery.Action.NONE,r.poll(19,false))
        assertEquals(VoiceResponseRecovery.Action.NUDGE,r.poll(20,false))
        assertEquals(VoiceResponseRecovery.Action.NUDGE,r.poll(40,false))
        assertEquals(VoiceResponseRecovery.Action.EXHAUSTED,r.poll(60,false))
        assertFalse(r.pending)
        assertEquals(VoiceResponseRecovery.Action.NONE,r.poll(10000,false))
        assertTrue(VoiceResponseRecovery.NOTICE.contains("Do not replay"))
    }
    @Test fun reasoningSpeechPauseAndLongToolsDoNotGetATimeout() {
        val r=VoiceResponseRecovery(graceMs=20)
        r.expect(0)
        assertEquals(VoiceResponseRecovery.Action.NONE,r.poll(600000,true))
        assertEquals(VoiceResponseRecovery.Action.NONE,r.poll(600019,false))
        r.progress()
        assertFalse(r.pending)
        assertEquals(VoiceResponseRecovery.Action.NONE,r.poll(900000,false))
        r.expect(900000);r.cancel()
        assertEquals(VoiceResponseRecovery.Action.NONE,r.poll(999999,false))
    }
    @Test fun modelTextFallbackIsVisibleWithoutCaptionsButThoughtsAreNeverPublished() {
        val w=RealtimeWire(VoiceSettings().realtimeGemini)
        assertTrue(w.decode("""{"serverContent":{"modelTurn":{"parts":[{"thought":true,"text":"private reasoning"},{"text":"Hello "}]}}}""").isEmpty())
        val events=w.decode("""{"serverContent":{"modelTurn":{"parts":[{"text":"world"}]},"turnComplete":true}}""")
        val reply=events.filterIsInstance<VoiceEvent.Transcript>().single()
        assertEquals("Hello world",reply.text);assertFalse(reply.user);assertTrue(reply.snapshot)
        assertEquals(VoiceEvent.TurnEnded,events.last())
    }
    @Test fun actualSpeechCaptionTakesPrecedenceOverFallbackAndNextTurnStartsClean() {
        val w=RealtimeWire(VoiceSettings().realtimeGemini)
        w.decode("""{"serverContent":{"modelTurn":{"parts":[{"text":"fallback"}]},"outputTranscription":{"text":"Actual spoken text"},"turnComplete":true}}""").let {
            assertEquals(listOf("Actual spoken text"),it.filterIsInstance<VoiceEvent.Transcript>().map {t->t.text})
        }
        val next=w.decode("""{"serverContent":{"modelTurn":{"parts":[{"text":"next"}]},"turnComplete":true}}""")
        assertEquals("next",next.filterIsInstance<VoiceEvent.Transcript>().single().text)
    }
    @Test fun failedResponseIsRecoverableButAuthIsFatalAndUnknownErrorTextIsNotExposed() {
        val w=RealtimeWire(RealtimeVoiceProfile())
        assertEquals(VoiceEvent.ResponseError("server_error",true),w.decode("""{"type":"response.done","response":{"status":"failed","status_details":{"error":{"type":"server_error","message":"sensitive"}}}}""").single())
        assertEquals(VoiceEvent.ResponseError("invalid_value"),w.decode("""{"error":{"code":"invalid_value","message":"sensitive"}}""").single())
        assertEquals(VoiceEvent.Failure("invalid_api_key"),w.decode("""{"error":{"code":"invalid_api_key"}}""").single())
        assertEquals(VoiceEvent.ResponseError("provider_error"),w.decode("""{"error":{"code":"privatevalue","message":"sensitive"}}""").single())
        assertEquals(VoiceEvent.ResponseError("server_error",true),w.decode("""{"error":{"type":"server_error","code":null,"message":"sensitive"}}""").single())
    }
    @Test fun unexpectedToolExceptionDoesNotCancelTheLiveScopeOrItsSiblingWork()=runBlocking {
        coroutineScope {
            val sibling=async {delay(20);"still running"}
            val result=async {isolatedVoiceTool {error("must not leak exception contents")}}.await()
            assertEquals("failed",result["status"]!!.jsonPrimitive.content)
            assertFalse(result.toString().contains("must not leak"))
            assertTrue(isActive)
            assertEquals("still running",sibling.await())
            assertEquals("ok",async {isolatedVoiceTool {buildJsonObject {put("status","ok")}}}.await()["status"]!!.jsonPrimitive.content)
        }
    }
    @Test fun cancellingToolWorkIsNotMisreportedAsAnUnexpectedError()=runBlocking {
        val task=async {isolatedVoiceTool {throw CancellationException("cancelled")}}
        try { task.await();fail("Cancellation must remain cancellation") } catch(_:CancellationException) { }
        assertTrue(isActive)
    }
    private class Peer(val gemini: Boolean):AutoCloseable {
        val server=MockWebServer()
        val incoming=LinkedBlockingQueue<JsonObject>()
        val connected=CompletableDeferred<WebSocket>()
        val client:RealtimeVoiceClient
        init {
            server.enqueue(MockResponse().withWebSocketUpgrade(object:WebSocketListener() {
                override fun onOpen(ws:WebSocket,response:Response) {connected.complete(ws)}
                override fun onClosing(ws:WebSocket,code:Int,reason:String) {ws.close(code,reason)}
                override fun onMessage(ws:WebSocket,text:String) {
                    val json=Json.parseToJsonElement(text).jsonObject;incoming.add(json)
                    if(json["setup"]!=null) ws.send("""{"setupComplete":{}}""")
                    if(json["type"]?.jsonPrimitive?.contentOrNull=="session.update") ws.send("""{"type":"session.updated"}""")
                }
            }));server.start()
            client=RealtimeVoiceClient(RealtimeWire(RealtimeVoiceProfile(
                protocol=if(gemini) RealtimeVoiceProtocol.GEMINI_LIVE else RealtimeVoiceProtocol.OPENAI_REALTIME,
                endpoint=server.url("/live").toString(),auth=RealtimeVoiceAuth.NONE)),ProviderConfig("custom"),"test instructions")
        }
        suspend fun start() {client.connect();client.awaitReady();assertNotNull(next())}
        fun next():JsonObject?=incoming.poll(2,TimeUnit.SECONDS)
        suspend inline fun <reified T:VoiceEvent> event():T = withTimeout(3000) {
            var found:VoiceEvent
            do {found=client.events.receive()} while(found !is T)
            found as T
        }
        override fun close() {client.close();server.shutdown()}
    }
    @Test fun typedGeminiTurnContinuesAfterToolFailureAndPublishesReplyOnTheSameSocketWithoutMicrophone()=runBlocking {
        Peer(true).use { p ->
            p.start();val ws=p.connected.await()
            p.client.wire.userText("Check the chat").forEach(p.client::send)
            assertEquals("Check the chat",p.next()!!["realtimeInput"]!!.jsonObject["text"]!!.jsonPrimitive.content)
            ws.send("""{"toolCall":{"functionCalls":[{"id":"one","name":"chat_observe","args":{}}]}}""")
            p.event<VoiceEvent.Tool>()
            assertTrue(p.client.replyTool("one","chat_observe",isolatedVoiceTool {error("synthetic tool failure")}))
            val failed=p.next()!!["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray.single().jsonObject
            assertEquals("failed",failed["response"]!!.jsonObject["status"]!!.jsonPrimitive.content)
            ws.send("""{"toolCall":{"functionCalls":[{"id":"two","name":"chat_read_session","args":{}}]}}""")
            assertEquals("two",p.event<VoiceEvent.Tool>().id)
            assertTrue(p.client.replyTool("two","chat_read_session",buildJsonObject {put("status","ok")}))
            val next=p.next()!!["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray.single().jsonObject
            assertEquals("two",next["id"]!!.jsonPrimitive.content)
            ws.send("""{"serverContent":{"outputTranscription":{"text":"The chat is idle","finished":true},"turnComplete":true}}""")
            val buffer=VoiceTranscriptBuffer("chat","connection","live-model",ownDialogue=true)
            buffer.accept(VoiceEvent.Transcript("typed-one",true,"Check the chat",true))
            buffer.accept(p.event<VoiceEvent.Transcript>())
            p.event<VoiceEvent.TurnEnded>()
            buffer.complete(buffer.endTurn().assistantIds)
            assertEquals(listOf("USER","ASSISTANT"),buffer.snapshot().map {it.role})
            assertEquals("The chat is idle",buffer.snapshot().last().content)
            assertEquals(1,p.server.requestCount)
        }
    }
    @Test fun scheduledPromptUsesTheExistingGeminiSocketAndNeverCreatesAHumanCaption()=runBlocking {
        Peer(true).use {p ->
            p.start();val ws=p.connected.await()
            p.client.wire.userText("Owner text").forEach(p.client::send)
            assertNotNull(p.next()!!["realtimeInput"])
            VoiceScheduledPrompt.frames(p.client.wire,"schedule:one","Continue the saved task").forEach(p.client::send)
            val scheduled=p.next()!!
            assertNull(scheduled["realtimeInput"])
            val delivery=scheduled["clientContent"]!!.jsonObject
            assertTrue(delivery["turnComplete"]!!.jsonPrimitive.boolean)
            val delivered=delivery["turns"]!!.jsonArray.single().jsonObject["parts"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content
            assertTrue(delivered.contains("schedule:one"))
            ws.send(buildJsonObject {put("serverContent",buildJsonObject {
                put("inputTranscription",buildJsonObject {put("text",delivered);put("finished",true)})
                put("outputTranscription",buildJsonObject {put("text","Task continued");put("finished",true)})
                put("turnComplete",true)
            })}.toString())
            val answer=p.event<VoiceEvent.Transcript>()
            assertFalse(answer.user);assertEquals("Task continued",answer.text)
            p.event<VoiceEvent.TurnEnded>()
            val buffer=VoiceTranscriptBuffer("spark","connection","live",ownDialogue=true)
            buffer.accept(answer);buffer.complete(buffer.endTurn().assistantIds)
            assertEquals(listOf("ASSISTANT"),buffer.snapshot().map {it.role})
            assertEquals(1,p.server.requestCount)
        }
    }
    @Test fun rejectedCancelledToolResultDoesNotArmAResponseOrReplayAnything()=runBlocking {
        Peer(true).use {p ->
            p.start();val ws=p.connected.await()
            ws.send("""{"toolCall":{"functionCalls":[{"id":"cancelled","name":"chat_observe","args":{}}]}}""")
            p.event<VoiceEvent.Tool>()
            ws.send("""{"toolCallCancellation":{"ids":["cancelled"]}}""");p.event<VoiceEvent.CancelTools>()
            var armed=false
            assertFalse(p.client.replyTool("cancelled","chat_observe",buildJsonObject {}) {armed=true})
            assertFalse(armed)
            assertNull(p.incoming.poll(100,TimeUnit.MILLISECONDS))
        }
    }
    @Test fun closedConnectionCannotSilentlyAcceptTypedInput() {
        Peer(true).use {p ->
            p.client.close()
            assertThrows(IllegalStateException::class.java) {p.client.wire.userText("keep draft").forEach(p.client::send)}
        }
    }
    @Test fun recoverableFailureKeepsSocketAndNextUserTurnWithoutReplayingPreviousTool()=runBlocking {
        Peer(false).use {p ->
            p.start();val ws=p.connected.await()
            ws.send("""{"type":"response.created"}""");p.event<VoiceEvent.ResponseStarted>()
            ws.send("""{"type":"response.done","response":{"status":"failed","status_details":{"error":{"type":"server_error"}}}}""")
            assertTrue(p.event<VoiceEvent.ResponseError>().retryable)
            p.client.wire.context(VoiceResponseRecovery.NOTICE).forEach(p.client::send)
            assertEquals("system",p.next()!!["item"]!!.jsonObject["role"]!!.jsonPrimitive.content)
            assertEquals("response.create",p.next()!!["type"]!!.jsonPrimitive.content)
            ws.send("""{"type":"response.created"}""");p.event<VoiceEvent.ResponseStarted>()
            ws.send("""{"type":"response.output_text.done","item_id":"reply","text":"Recovered"}""")
            assertEquals("Recovered",p.event<VoiceEvent.Transcript>().text)
            ws.send("""{"type":"response.done","response":{"status":"completed"}}""");p.event<VoiceEvent.TurnEnded>()
            assertEquals(1,p.server.requestCount)
            assertNull(p.incoming.poll(100,TimeUnit.MILLISECONDS))
        }
    }
}
