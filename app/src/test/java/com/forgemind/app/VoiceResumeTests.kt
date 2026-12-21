package com.forgemind.app

import com.forgemind.app.voice.realtime.*
import com.forgemind.app.data.model.*
import com.forgemind.app.llm.LlmToolSpec
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test

class VoiceResumeTests {
    @Test fun `pause and silence never synthesize a request and progress disarms resume watch`() {
        val health=VoiceResumeHealth()
        assertFalse(health.input());health.resumed();health.pause();assertFalse(health.input())
        health.resumed();assertTrue(health.input());assertFalse(health.input())
        health.resumed();health.progress();assertFalse(health.input())
    }
    @Test fun `peer close is detected without another application send`() = runBlocking {
        val server=MockWebServer();val peer=CompletableDeferred<WebSocket>()
        server.enqueue(MockResponse().withWebSocketUpgrade(object:WebSocketListener(){
            override fun onOpen(ws:WebSocket,response:Response) {peer.complete(ws)}
            override fun onMessage(ws:WebSocket,text:String) {ws.send("""{"type":"session.updated"}""")}
        }));server.start()
        val client=RealtimeVoiceClient(RealtimeWire(RealtimeVoiceProfile(endpoint=server.url("/realtime").toString(),auth=RealtimeVoiceAuth.NONE)),ProviderConfig("custom"),"test")
        try {
            client.connect();client.awaitReady();assertTrue(client.isOpen)
            withTimeout(2000) {peer.await()}.close(1001,"private provider close text")
            val failure=withTimeout(3000) {runCatching {for(event in client.events) Unit}.exceptionOrNull()}
            assertEquals("voice_connection_closed_1001",failure?.message)
            assertFalse(client.isOpen)
            assertThrows(IllegalStateException::class.java) {client.send(buildJsonObject {})}
            Unit
        } finally {client.close();server.shutdown()}
    }
    @Test fun `guide is deterministic bounded and contains registry signatures without actions`() {
        val specs=listOf(LlmToolSpec("file_write","",Json.parseToJsonElement("""{"properties":{"path":{"type":"string"},"content":{"type":"string"}},"required":["path","content"]}""").jsonObject))
        assertEquals("",VoiceToolGuide.build(specs,false,true,12000))
        assertEquals("",VoiceToolGuide.build(specs,true,true,100))
        val guide=VoiceToolGuide.build(specs,true,true,12000)
        assertTrue(guide.contains("tools.file_write(args: { path: string; content: string }"))
        assertTrue(guide.contains("not additional native Live"));assertTrue(guide.contains("never execute",true))
        assertEquals(guide,VoiceToolGuide.build(specs,true,true,12000))
        assertFalse(VoiceToolGuide.build(specs,true,false,12000).contains("functions.fileWrite"))
    }
}
