package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.data.credentials.*
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.mcp.McpClientManager
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

class McpReconnectCredentialTests {
    @get:Rule val temp = TemporaryFolder()
    private val auth = """{"Authorization":"Bearer regression-only-key","X-Extra":"retained"}"""
    private class Backend : ProtectedSecretBackend {
        var values = emptyMap<String,String>()
        var writes = 0
        override fun snapshot() = values.toMap()
        override fun replace(values: Map<String,String>) { this.values = values.toMap(); writes++ }
    }
    private data class Env(val manager:McpClientManager,val dao:LiveMcpDao,val store:ProtectedSecrets,val backend:Backend)
    private fun environment(url:String): Env {
        val backend=Backend()
        val store=ProtectedSecrets(backend,object:LegacySecretSource {
            override fun snapshot()=emptyMap<String,String>()
            override fun clearIfUnchanged(expected:Map<String,String>)=true
        })
        store.edit().putString("mcp_headers_saved",auth).putString("api_key_other","untouched").commit()
        val dao=LiveMcpDao(listOf(McpServerEntity("saved","personal",endpoint=url,headersJson="{}")))
        val manager=McpClientManager(dao,TermuxBridge(ContextWrapper(null)),temp.newFolder(),
            readSecretHeaders={id,fallback->store.getString("mcp_headers_$id",fallback)!!},
            writeSecretHeaders={id,value->store.edit().putString("mcp_headers_$id",value).commit()},
            deleteSecretHeaders={id->store.edit().remove("mcp_headers_$id").commit()},stripRoomHeaders=true)
        return Env(manager,dao,store,backend)
    }
    private suspend fun assertReconnectKeepsSavedAuth(explicitEmpty:Boolean) {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(401).setBody("synthetic authentication failure"))
            server.start()
            val e=environment(server.url("/mcp").toString())
            val before=e.store.all;val writes=e.backend.writes
            val result=if(explicitEmpty)e.manager.connectDynamicServer("personal",server.url("/mcp").toString(),headersJson="{}")
                else e.manager.connectDynamicServer("personal",server.url("/mcp").toString())
            assertTrue(result.isFailure)
            assertEquals("A failed reconnect must retain saved authorization",auth,e.store.getString("mcp_headers_saved"))
            assertEquals("Bearer regression-only-key",server.takeRequest(3,TimeUnit.SECONDS)?.getHeader("Authorization"))
            assertEquals(before,e.store.all)
            assertEquals("Reconnect must not rewrite protected credentials",writes,e.backend.writes)
        }
    }
    @Test fun `agent reconnect without headers preserves credentials even after HTTP401`() = runBlocking<Unit> {
        assertReconnectKeepsSavedAuth(false)
    }
    @Test fun `agent reconnect with conventional empty headers cannot clear owner credentials`() = runBlocking<Unit> {
        assertReconnectKeepsSavedAuth(true)
    }
    @Test fun `same name at another endpoint cannot retarget a saved credentialed connection`() = runBlocking<Unit> {
        MockWebServer().use { original -> MockWebServer().use { other ->
            original.start();other.enqueue(MockResponse().setResponseCode(401));other.start()
            val e=environment(original.url("/mcp").toString());val row=e.dao.getById("saved");val before=e.store.all
            assertTrue(e.manager.connectDynamicServer("personal",other.url("/mcp").toString()).isFailure)
            assertEquals("Existing target must remain unchanged",row,e.dao.getById("saved"))
            assertEquals(before,e.store.all)
            assertEquals("Credentials must not be sent to another endpoint",0,other.requestCount)
        } }
    }
    @Test fun `agent cannot replace an existing saved token with an explicit different token`() = runBlocking<Unit> {
        MockWebServer().use { server ->
            server.start();val e=environment(server.url("/mcp").toString());val before=e.store.all;val row=e.dao.getById("saved")
            val result=e.manager.connectDynamicServer("personal",server.url("/mcp").toString(),
                headersJson="""{"Authorization":"Bearer replacement-not-owner-authorized"}""")
            assertTrue(result.isFailure);assertEquals(before,e.store.all);assertEquals(row,e.dao.getById("saved"));assertEquals(0,server.requestCount)
        }
    }
    @Test fun `reconnect by endpoint preserves the owner's display name`() = runBlocking<Unit> {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(401));server.start();val e=environment(server.url("/mcp").toString())
            assertTrue(e.manager.connectDynamicServer("remote_mcp",server.url("/mcp").toString()).isFailure)
            assertEquals("personal",e.dao.getById("saved")!!.name);assertEquals(auth,e.store.getString("mcp_headers_saved"))
        }
    }
    @Test fun `owner settings can still intentionally clear authorization and retain recovery history`() = runBlocking<Unit> {
        val e=environment("http://127.0.0.1:9/mcp")
        e.manager.saveServer(e.manager.getAllServers().single().copy(headersJson="{}"))
        assertEquals("{}",e.store.getString("mcp_headers_saved"))
        assertTrue(e.store.inspect().versions.any { it.key=="mcp_headers_saved" && !it.active })
        assertEquals("untouched",e.store.getString("api_key_other"))
    }
    @Test fun `successful reconnect uses saved auth for every handshake request without secret writes`() = runBlocking<Unit> {
        MockWebServer().use { server ->
            server.dispatcher=object:Dispatcher() {
                override fun dispatch(request:RecordedRequest):MockResponse {
                    val obj=Json.parseToJsonElement(request.body.clone().readUtf8()).jsonObject
                    val method=obj["method"]!!.jsonPrimitive.content
                    if(method=="notifications/initialized")return MockResponse().setResponseCode(202)
                    val result=if(method=="initialize")"""{"protocolVersion":"2025-03-26","capabilities":{}}"""
                        else """{"tools":[{"name":"probe","inputSchema":{"type":"object"}}]}"""
                    return MockResponse().setHeader("Content-Type","application/json")
                        .setBody("""{"jsonrpc":"2.0","id":${obj["id"]},"result":$result}""")
                }
            }
            server.start();val e=environment(server.url("/mcp").toString());val before=e.store.all;val writes=e.backend.writes
            val result=e.manager.connectDynamicServer("personal",server.url("/mcp").toString())
            assertTrue(result.exceptionOrNull()?.javaClass?.simpleName,result.isSuccess)
            assertEquals("saved",result.getOrThrow().first.id)
            assertEquals(listOf("probe"),result.getOrThrow().second.map { it.name })
            assertEquals(3,server.requestCount)
            repeat(3) { assertEquals("Bearer regression-only-key",server.takeRequest(3,TimeUnit.SECONDS)?.getHeader("Authorization")) }
            assertEquals(before,e.store.all);assertEquals(writes,e.backend.writes)
            assertEquals("{}",e.dao.getById("saved")!!.headersJson)
        }
    }
    @Test fun `unreadable protected headers fail without enabling rewriting or contacting server`() = runBlocking<Unit> {
        MockWebServer().use { server ->
            server.start();val e=environment(server.url("/mcp").toString())
            e.dao.upsert(e.dao.getById("saved")!!.copy(enabled=false));val before=e.store.all;val row=e.dao.getById("saved");var writes=0
            val manager=McpClientManager(e.dao,TermuxBridge(ContextWrapper(null)),temp.newFolder(),
                readSecretHeaders={_,_->error("synthetic protected read failure")},
                writeSecretHeaders={_,_->writes++},stripRoomHeaders=true)
            assertTrue(manager.connectDynamicServer("personal",server.url("/mcp").toString()).isFailure)
            assertEquals(row,e.dao.getById("saved"));assertEquals(before,e.store.all);assertEquals(0,writes);assertEquals(0,server.requestCount)
        }
    }
    @Test fun `reconnect cannot silently change saved transport`() = runBlocking<Unit> {
        MockWebServer().use { server ->
            server.start();val e=environment(server.url("/mcp").toString())
            e.dao.upsert(e.dao.getById("saved")!!.copy(transport="HTTP_SSE"));val before=e.store.all;val row=e.dao.getById("saved")
            assertTrue(e.manager.connectDynamicServer("personal",server.url("/mcp").toString()).isFailure)
            assertEquals(row,e.dao.getById("saved"));assertEquals(before,e.store.all);assertEquals(0,server.requestCount)
        }
    }
}
