package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.agent.codemode.CodeModeEngine
import com.forgemind.app.agent.codemode.CodeModeHostDispatcher
import com.forgemind.app.agent.codemode.CodeModeJsRuntime
import com.forgemind.app.agent.codemode.CodeModeRunResult
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.FileSnapshotDao
import com.forgemind.app.data.db.FileSnapshotEntity
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.model.McpTransport
import com.forgemind.app.llm.LlmHttpFactory
import com.forgemind.app.mcp.ForgeMcpHostServer
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.web.WebScraperEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.Socket
import java.nio.file.Files

class Feature10McpTests {

    private class InMemoryMcpDao(initial: List<McpServerEntity> = emptyList()) : McpServerDao {
        private val map = linkedMapOf<String, McpServerEntity>().apply {
            initial.forEach { put(it.id, it) }
        }
        private val flow = MutableStateFlow(map.values.toList())
        override fun observeAll(): Flow<List<McpServerEntity>> = flow
        override suspend fun getAll(): List<McpServerEntity> = map.values.toList()
        override suspend fun getEnabled(): List<McpServerEntity> = map.values.filter { it.enabled }
        override suspend fun getById(id: String): McpServerEntity? = map[id]
        override suspend fun upsert(server: McpServerEntity) {
            map[server.id] = server
            flow.value = map.values.toList()
        }
        override suspend fun deleteById(id: String) {
            map.remove(id)
            flow.value = map.values.toList()
        }
    }

    private class NoopSnapshotDao : FileSnapshotDao {
        private val flow = MutableStateFlow<List<FileSnapshotEntity>>(emptyList())
        override fun observeForSession(sessionId: String): Flow<List<FileSnapshotEntity>> = flow
        override suspend fun getById(id: String): FileSnapshotEntity? = null
        override suspend fun getRecentForSession(sessionId: String, limit: Int): List<FileSnapshotEntity> = emptyList()
        override suspend fun upsert(snapshot: FileSnapshotEntity) = Unit
        override suspend fun markRestored(id: String) = Unit
    }

    private fun createEnv(
        tempDir: File,
        servers: List<McpServerEntity> = emptyList(),
        codeModeJsRuntime: CodeModeJsRuntime? = null
    ): Triple<AgentToolRegistry, McpClientManager, InMemoryMcpDao> {
        val ctx = object : ContextWrapper(null) {
            override fun getFilesDir(): File = tempDir
        }
        val bridge = TermuxBridge(ctx)
        val dao = InMemoryMcpDao(servers)
        val mcp = McpClientManager(dao, bridge, File(tempDir, "chat_files").apply { mkdirs() })
        val wm = WorkspaceManager(ctx, bridge, NoopSnapshotDao())
        val registry = AgentToolRegistry(
            workspaceManager = wm,
            termuxBridge = bridge,
            mcpManager = mcp,
            webScraper = WebScraperEngine(ctx),
            codeModeJsRuntime = codeModeJsRuntime
        )
        return Triple(registry, mcp, dao)
    }

    private fun rawHttpStatus(port: Int, rawRequest: String): Pair<Int, String> {
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 3000
            sock.getOutputStream().write(rawRequest.toByteArray(Charsets.UTF_8))
            sock.getOutputStream().flush()
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
            val statusLine = reader.readLine().orEmpty()
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: -1
            val rest = StringBuilder()
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                rest.append(line).append('\n')
            }
            return code to rest.toString()
        }
    }

    @Test
    fun `mcp host blocks DNS rebinding, enforces JSON content-type, fails closed on blank token, and protects DELETE`() = runTest {
        val tempDir = Files.createTempDirectory("fm_f10_host_sec").toFile()
        val (registry, _, _) = createEnv(tempDir)
        val host = ForgeMcpHostServer(toolRegistryProvider = { registry })
        try {
            // 1. Fail-closed when requireAuth=true and authToken is blank
            val portFailClosed = host.start(port = 0, requireAuth = true, authToken = "   ", exposeShellAndWrite = false).getOrThrow()
            val (status503, _) = rawHttpStatus(
                portFailClosed,
                "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:$portFailClosed\r\nContent-Type: application/json\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}"
            )
            assertEquals("Blank token with requireAuth=true must fail closed with 503", 503, status503)
            host.stop()

            // 2. Restart with real token
            val port = host.start(port = 0, requireAuth = true, authToken = "s3cr3t-token", exposeShellAndWrite = false).getOrThrow()

            // Non-loopback Host -> 403
            val (hostStatus, _) = rawHttpStatus(
                port,
                "GET /health HTTP/1.1\r\nHost: evil.attacker.example:$port\r\nConnection: close\r\n\r\n"
            )
            assertEquals(403, hostStatus)

            // Non-loopback Origin -> 403
            val (originStatus, _) = rawHttpStatus(
                port,
                "GET /health HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nOrigin: https://evil.attacker.example\r\nConnection: close\r\n\r\n"
            )
            assertEquals(403, originStatus)

            // Non-JSON POST /mcp -> 415
            val (ctStatus, _) = rawHttpStatus(
                port,
                "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nAuthorization: Bearer s3cr3t-token\r\nContent-Type: text/plain\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}"
            )
            assertEquals(415, ctStatus)

            // DELETE /mcp without auth -> 401; with auth -> 204
            val (delNoAuth, _) = rawHttpStatus(
                port,
                "DELETE /mcp HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n"
            )
            assertEquals(401, delNoAuth)
            val (delWithAuth, _) = rawHttpStatus(
                port,
                "DELETE /mcp HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nAuthorization: Bearer s3cr3t-token\r\nConnection: close\r\n\r\n"
            )
            assertEquals(204, delWithAuth)

            // Invalid negative Content-Length -> 400
            val (badLenStatus, _) = rawHttpStatus(
                port,
                "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nAuthorization: Bearer s3cr3t-token\r\nContent-Type: application/json\r\nContent-Length: -5\r\nConnection: close\r\n\r\n"
            )
            assertEquals(400, badLenStatus)

            // Oversized Content-Length -> 413
            val (bigLenStatus, _) = rawHttpStatus(
                port,
                "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nAuthorization: Bearer s3cr3t-token\r\nContent-Type: application/json\r\nContent-Length: 99999999\r\nConnection: close\r\n\r\n"
            )
            assertEquals(413, bigLenStatus)

            // Empty JSON-RPC batch [] -> -32600
            val http = OkHttpClient()
            val batchReq = Request.Builder()
                .url("http://127.0.0.1:$port/mcp")
                .header("Authorization", "Bearer s3cr3t-token")
                .post("[]".toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(batchReq).execute().use { resp ->
                assertEquals(400, resp.code)
                val body = Json.parseToJsonElement(resp.body!!.string()).jsonObject
                assertEquals(-32600, body["error"]?.jsonObject?.get("code")?.jsonPrimitive?.int)
            }
        } finally {
            host.stop()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `mcp host read-only mode blocks write tools both directly and inside codemode_execute`() = runTest {
        val tempDir = Files.createTempDirectory("fm_f10_ro").toFile()
        val cmRuntime = object : CodeModeJsRuntime {
            override suspend fun execute(
                code: String,
                serverSlugs: Map<String, String>,
                timeoutMs: Long,
                maxCalls: Int,
                dispatcher: CodeModeHostDispatcher
            ): CodeModeRunResult {
                val res = dispatcher.dispatch("tool:mcp_call_tool", """{"server":"x","tool":"y"}""")
                return CodeModeRunResult(ok = res.ok, errorMessage = if (res.ok) null else res.text)
            }
        }
        val (registry, _, _) = createEnv(tempDir, codeModeJsRuntime = cmRuntime)
        val host = ForgeMcpHostServer(
            toolRegistryProvider = { registry }
        )
        try {
            val port = host.start(port = 0, requireAuth = false, exposeShellAndWrite = false).getOrThrow()
            val http = OkHttpClient()
            fun rpc(payload: String): String =
                http.newCall(
                    Request.Builder()
                        .url("http://127.0.0.1:$port/mcp")
                        .post(payload.toRequestBody("application/json".toMediaType()))
                        .build()
                ).execute().use { it.body!!.string() }

            // Direct tools/call for mcp_call_tool is rejected
            val direct = rpc("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"mcp_call_tool","arguments":{"server":"x","tool":"y"}}}""")
            val directObj = Json.parseToJsonElement(direct).jsonObject
            assertNotNull("Expected JSON-RPC error for mcp_call_tool in read-only mode: $direct", directObj["error"])

            // Inside codemode_execute, calling tool:mcp_call_tool is also rejected
            val viaCm = rpc("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"codemode_execute","arguments":{"code":"noop"}}}""")
            assertTrue("Expected blocked error inside codemode_execute: $viaCm", viaCm.contains("\"isError\":true") || viaCm.contains("disabled") || viaCm.contains("not allowed"))
        } finally {
            host.stop()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `mcp client rejects disabled servers, rejects malformed arguments, handles 202 and json-rpc errors, and rolls back failed dynamic connect`() = runTest {
        val tempDir = Files.createTempDirectory("fm_f10_client").toFile()
        val mockServer = MockWebServer()
        mockServer.start()
        try {
            val disabledSrv = McpServerEntity(
                id = "disabled-1",
                name = "Disabled",
                transport = McpTransport.STREAMABLE_HTTP.name,
                endpoint = mockServer.url("/mcp").toString(),
                enabled = false
            )
            val enabledSrv = McpServerEntity(
                id = "enabled-1",
                name = "Enabled",
                transport = McpTransport.STREAMABLE_HTTP.name,
                endpoint = mockServer.url("/mcp").toString(),
                enabled = true
            )
            val (_, mcp, dao) = createEnv(tempDir, listOf(disabledSrv, enabledSrv))

            // 1. Disabled server must be rejected unconditionally
            val disCall = mcp.callTool("disabled-1", "ping", "{}")
            assertTrue(disCall.isError)
            assertEquals(0, mockServer.requestCount)
            assertTrue(mcp.connectAndDiscover("disabled-1").isFailure)

            // 2. Malformed argumentsJson must fail cleanly without network call
            val badArgs = mcp.callTool("enabled-1", "ping", "{not valid json")
            assertTrue(badArgs.isError)
            assertEquals(0, mockServer.requestCount)

            // 3. Session ID preserved on ordinary tool-level JSON-RPC error, reinitialized on 404
            mockServer.enqueue(
                MockResponse().setResponseCode(200)
                    .addHeader("Mcp-Session-Id", "sess-A")
                    .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","capabilities":{"tools":{}}}}""")
            )
            mockServer.enqueue(MockResponse().setResponseCode(202).setBody(""))
            mockServer.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody("""{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"echo","description":"echo"}]}}""")
            )
            assertTrue(mcp.connectAndDiscover("enabled-1").isSuccess)

            // Ordinary JSON-RPC error on tools/call must NOT clear session-A
            mockServer.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody("""{"jsonrpc":"2.0","id":3,"error":{"code":-32602,"message":"invalid params"}}""")
            )
            val toolErr = mcp.callTool("enabled-1", "echo", "{}")
            assertTrue(toolErr.isError)

            // Next call must still carry sess-A!
            mockServer.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody("""{"jsonrpc":"2.0","id":4,"result":{"content":[{"type":"text","text":"ok"}]}}""")
            )
            val okAfterToolErr = mcp.callTool("enabled-1", "echo", "{}")
            assertFalse(okAfterToolErr.isError)
            // Drain requests and verify the last request had Mcp-Session-Id: sess-A
            var lastSessionHeader: String? = null
            repeat(mockServer.requestCount) {
                val req = mockServer.takeRequest()
                lastSessionHeader = req.getHeader("Mcp-Session-Id")
            }
            assertEquals("sess-A", lastSessionHeader)

            // 4. HTTP 202 empty body on expectReply=true fails cleanly
            mockServer.enqueue(MockResponse().setResponseCode(202).setBody(""))
            val empty202 = mcp.callTool("enabled-1", "echo", "{}")
            assertTrue("HTTP 202 empty reply for tools/call must fail", empty202.isError)

            // 5. JSON-RPC error on resources/list must fail instead of returning empty success
            mockServer.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody("""{"jsonrpc":"2.0","id":5,"error":{"code":-32601,"message":"resources not supported"}}""")
            )
            val resErr = mcp.listResources("enabled-1")
            assertTrue("JSON-RPC error on resources/list must fail", resErr.isFailure)

            // 6. connectDynamicServer rejects invalid headersJson & rolls back brand-new failed server
            val badHeaders = mcp.connectDynamicServer(
                name = "BadHdrs",
                endpoint = mockServer.url("/mcp").toString(),
                headersJson = "not-json"
            )
            assertTrue(badHeaders.isFailure)

            mockServer.enqueue(MockResponse().setResponseCode(500).setBody("server down"))
            val failedNew = mcp.connectDynamicServer(
                name = "BrandNewBroken",
                endpoint = mockServer.url("/broken").toString()
            )
            assertTrue(failedNew.isFailure)
            assertNull("Brand-new broken server must be rolled back from DAO", dao.getAll().firstOrNull { it.name == "BrandNewBroken" })
        } finally {
            mockServer.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `applyCustomHeaders skips malformed header without dropping valid headers`() {
        val builder = Request.Builder().url("https://example.com")
        LlmHttpFactory.applyCustomHeaders(builder, """{"X-Good":"ok","X-Bad":"line1\r\nInjected: yes","X-Also-Good":"yes"}""")
        val req = builder.build()
        assertEquals("ok", req.header("X-Good"))
        assertEquals("yes", req.header("X-Also-Good"))
        assertNull(req.header("X-Bad"))
    }
}
