package com.forgemind.app

import android.content.ContextWrapper
import com.forgemind.app.agent.*
import com.forgemind.app.bridge.*
import com.forgemind.app.data.db.*
import com.forgemind.app.data.model.*
import com.forgemind.app.mcp.*
import com.forgemind.app.web.WebScraperEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import okhttp3.Request
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal class LiveMcpDao(initial: List<McpServerEntity>) : McpServerDao {
    private val state = MutableStateFlow(initial)
    override fun observeAll(): Flow<List<McpServerEntity>> = state
    override suspend fun getAll() = state.value
    override suspend fun getEnabled() = state.value.filter { it.enabled }
    override suspend fun getById(id: String) = state.value.firstOrNull { it.id == id }
    override suspend fun upsert(server: McpServerEntity) { state.update { it.filterNot { p -> p.id == server.id } + server } }
    override suspend fun deleteById(id: String) { state.update { it.filterNot { p -> p.id == id } } }
}

internal fun liveMcpEnvironment(root: File, dao: LiveMcpDao): Pair<McpClientManager, AgentToolRegistry> {
    val context = object : ContextWrapper(null) {
        override fun getFilesDir() = root
        override fun getApplicationContext() = this
    }
    val bridge = TermuxBridge(context)
    val manager = McpClientManager(dao, bridge, File(root, "chat_files").apply { mkdirs() })
    val snapshots = object : FileSnapshotDao {
        override fun observeForSession(sessionId: String) = flowOf(emptyList<FileSnapshotEntity>())
        override suspend fun getById(id: String): FileSnapshotEntity? = null
        override suspend fun getRecentForSession(sessionId: String, limit: Int) = emptyList<FileSnapshotEntity>()
        override suspend fun upsert(snapshot: FileSnapshotEntity) = Unit
        override suspend fun markRestored(id: String) = Unit
    }
    return manager to AgentToolRegistry(WorkspaceManager(context, bridge, snapshots), bridge, manager, WebScraperEngine(context))
}

class McpLiveStateAndTransportTests {
    @get:Rule val temp = TemporaryFolder()
    private fun entry(server: MockWebServer) = McpServerEntity("mcp", "Test", endpoint = server.url("/mcp").toString(),
        cachedToolsJson = """[{"name":"old_tool","description":"cached","inputSchemaJson":"{}"}]""")
    private fun request(method: String, id: Int = 1) = """{"jsonrpc":"2.0","id":$id,"method":"$method"}"""
    private fun reply(id: String = "1", body: String = """{"content":[{"type":"text","text":"finished"}]}""") =
        MockResponse().setHeader("Content-Type", "application/json").setBody("""{"jsonrpc":"2.0","id":$id,"result":$body}""")

    @Test fun `real MCP response after sixty seconds succeeds without a hidden read timeout`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(reply().setHeadersDelay(61, TimeUnit.SECONDS))
            server.start()
            val dao = LiveMcpDao(listOf(entry(server)))
            val (manager, _) = liveMcpEnvironment(temp.newFolder(), dao)
            val started = System.nanoTime()
            val output = withTimeout(70_000) { manager.callTool("mcp", "generate_image", "{}") }
            assertFalse(output.text, output.isError)
            assertTrue(output.text.contains("finished"))
            assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started) >= 60)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `cancelling before HTTP headers promptly releases the coroutine and sends correlated notification`() = runBlocking {
        MockWebServer().use { server ->
            val releaseResponse = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val root = Json.parseToJsonElement(request.body.clone().readUtf8()).jsonObject
                    return if (root["method"]?.jsonPrimitive?.content == "notifications/cancelled") MockResponse().setResponseCode(202)
                    else {
                        releaseResponse.await(5, TimeUnit.SECONDS)
                        reply(root.getValue("id").toString())
                    }
                }
            }
            server.start()
            val (manager, _) = liveMcpEnvironment(temp.newFolder(), LiveMcpDao(listOf(entry(server))))
            val task = async(Dispatchers.IO) { manager.callTool("mcp", "slow", "{}") }
            try {
                val issued = server.takeRequest(3, TimeUnit.SECONDS)!!
                val id = Json.parseToJsonElement(issued.body.clone().readUtf8()).jsonObject.getValue("id")
                withTimeout(1_500) { task.cancelAndJoin() }
                val notification = server.takeRequest(3, TimeUnit.SECONDS)!!
                val root = Json.parseToJsonElement(notification.body.clone().readUtf8()).jsonObject
                assertEquals("notifications/cancelled", root["method"]?.jsonPrimitive?.content)
                assertEquals(id, root["params"]?.jsonObject?.get("requestId"))
            } finally {
                task.cancel()
                releaseResponse.countDown()
            }
        }
    }

    @Test fun `cancelling during body read closes the HTTP call promptly`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(reply(body = """{"text":"${"x".repeat(1000)}"}""").throttleBody(1, 1, TimeUnit.SECONDS))
            server.start()
            val request = Request.Builder().url(server.url("/mcp")).build()
            val task = async(Dispatchers.IO) { McpHttpTransport.execute(McpHttpTransport.client(), request) { McpHttpTransport.readRpc(it, "1") } }
            assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
            delay(150)
            withTimeout(1500) { task.cancelAndJoin() }
            assertTrue(task.isCancelled)
        }
    }

    @Test fun `SSE returns matched result before the keepalive stream ends`() = runBlocking {
        MockWebServer().use { server ->
            val frames = "data: ${request("notifications/progress")}\n\n" +
                "data: {\"jsonrpc\":\"2.0\",\"id\":9,\"result\":{\"wrong\":true}}\n\n" +
                "data: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"matched\":true}}\n\n"
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody(frames + ":${" ".repeat(2000)}\n\n").throttleBody(frames.toByteArray().size.toLong(), 3, TimeUnit.SECONDS))
            server.start()
            val output = withTimeout(1500) {
                McpHttpTransport.execute(McpHttpTransport.client(), Request.Builder().url(server.url("/mcp")).build()) { McpHttpTransport.readRpc(it, "1") }
            }
            assertTrue(output!!["result"]!!.jsonObject["matched"]!!.jsonPrimitive.boolean)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `legacy RPC waits past old twenty five and sixty second cutoffs but initialization is bounded`() = runTest {
        val reply = CompletableDeferred<JsonObject>()
        val task = async { McpHttpTransport.awaitLegacyReply("tools/call", reply) }
        advanceTimeBy(90_000); runCurrent()
        assertTrue(task.isActive)
        reply.complete(buildJsonObject { put("ok", true) })
        assertTrue(task.await()["ok"]!!.jsonPrimitive.boolean)
        val control = async { runCatching { McpHttpTransport.awaitLegacyReply("initialize", CompletableDeferred()) } }
        advanceTimeBy(30_001); runCurrent()
        assertTrue(control.await().exceptionOrNull() is TimeoutCancellationException)
        assertEquals(600, McpHttpTransport.stdioTimeoutSeconds("tools/call"))
        assertEquals(30, McpHttpTransport.stdioTimeoutSeconds("initialize"))
    }

    private fun staleDiscoveryDoesNotOverwrite(change: suspend (McpClientManager, LiveMcpDao, McpServerEntity) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            val listStarted = CountDownLatch(1); val finishList = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(r: RecordedRequest): MockResponse {
                    val root = Json.parseToJsonElement(r.body.clone().readUtf8()).jsonObject
                    val id = root["id"]?.toString() ?: "1"
                    return when (root["method"]?.jsonPrimitive?.content) {
                        "initialize" -> reply(id, """{"instructions":"new instructions"}""")
                        "notifications/initialized" -> MockResponse().setResponseCode(202)
                        else -> { listStarted.countDown(); finishList.await(5, TimeUnit.SECONDS); reply(id, """{"tools":[{"name":"new_tool"}]}""") }
                    }
                }
            }
            server.start()
            val original = entry(server)
            val dao = LiveMcpDao(listOf(original))
            val (manager, _) = liveMcpEnvironment(temp.newFolder(), dao)
            val discovery = async(Dispatchers.IO) { manager.connectAndDiscover(original.id) }
            assertTrue(listStarted.await(3, TimeUnit.SECONDS))
            change(manager, dao, original)
            val expected = dao.getById(original.id)
            finishList.countDown()
            assertTrue(discovery.await().isFailure)
            assertEquals(expected, dao.getById(original.id))
            assertNull(manager.getDiscoveryMetadata(original.id))
        }
    }

    @Test fun `discovery cannot undo disabling or repopulate active tools`() = staleDiscoveryDoesNotOverwrite { manager, dao, original ->
        manager.saveServer(original.copy(enabled = false, name = "Renamed"))
        assertFalse(dao.observeAll().first().single().enabled)
        assertTrue(manager.getEnabledToolsMap().isEmpty())
    }
    @Test fun `discovery cannot resurrect a deleted connection`() = staleDiscoveryDoesNotOverwrite { manager, _, original -> manager.deleteServer(original.id) }
    @Test fun `discovery cannot overwrite edited connection parameters`() = staleDiscoveryDoesNotOverwrite { manager, _, original -> manager.saveServer(original.copy(endpoint = original.endpoint + "-new")) }
    @Test fun `disable then enable invalidates the older discovery even with identical final config`() = staleDiscoveryDoesNotOverwrite { manager, _, original ->
        manager.saveServer(original.copy(enabled = false)); manager.saveServer(original)
    }

    @Test fun `disabled server is unavailable immediately and code mode entrypoints follow live access flags`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val original = entry(server)
            val (manager, registry) = liveMcpEnvironment(temp.newFolder(), LiveMcpDao(listOf(original)))
            assertEquals(1, manager.getEnabledToolsMap().size)
            manager.saveServer(original.copy(enabled = false))
            assertTrue(manager.getEnabledToolsMap().isEmpty())
            assertTrue(manager.callTool(original.id, "old_tool", "{}").isError)
            assertEquals(0, server.requestCount)
            val config = ProviderConfig(providerId = "test", modelId = "test")
            val settings = AgentSettings(enableTools = true, codeModeTools = true)
            suspend fun offered(s: AgentSettings) = registry.selectToolsForProvider(registry.buildToolSpecs(s), config, s)
            assertEquals(setOf("codemode_search", "codemode_execute"), offered(settings).map { it.name }.toSet())
            assertTrue(offered(settings.copy(enableTools = false)).isEmpty())
            assertTrue(offered(settings.copy(codeModeTools = false)).none { it.name.startsWith("codemode_") })
            assertNotNull(modelToolAccessError("run_command", settings.copy(enableTools = false)))
            assertNotNull(modelToolAccessError("codemode_execute", settings.copy(codeModeTools = false)))
            assertNull(modelToolAccessError("run_command", settings.copy(codeModeTools = false)))
            assertNull(modelToolAccessError("codemode_execute", settings))
        }
    }

    @Test fun `legacy cancellation during handshake does not send cancellation for an unissued RPC`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("event: endpoint\ndata: /messages\n\n").setHeadersDelay(3, TimeUnit.SECONDS))
            server.start()
            val legacy = entry(server).copy(transport = McpTransport.HTTP_SSE.name)
            val (manager, _) = liveMcpEnvironment(temp.newFolder(), LiveMcpDao(listOf(legacy)))
            val task = async(Dispatchers.IO) { manager.callTool(legacy.id, "slow", "{}") }
            assertEquals("GET", server.takeRequest(3, TimeUnit.SECONDS)!!.method)
            withTimeout(1500) { task.cancelAndJoin() }
            assertNull(server.takeRequest(250, TimeUnit.MILLISECONDS))
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `legacy server failure after issued image call never automatically replays it`() = runBlocking {
        MockWebServer().use { server ->
            val count = java.util.concurrent.atomic.AtomicInteger()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.method == "GET") {
                        val endpoint = "event: endpoint\ndata: /messages\n\n"
                        return MockResponse().setHeader("Content-Type", "text/event-stream")
                            .setBody(endpoint + ":${" ".repeat(1000)}\n\n")
                            .throttleBody(endpoint.toByteArray().size.toLong(), 2, TimeUnit.SECONDS)
                    }
                    val root = Json.parseToJsonElement(request.body.clone().readUtf8()).jsonObject
                    return when (root["method"]?.jsonPrimitive?.content) {
                        "initialize" -> reply(root.getValue("id").toString(), "{}")
                        "notifications/initialized" -> MockResponse().setResponseCode(202)
                        else -> { count.incrementAndGet(); MockResponse().setResponseCode(500).setBody("upstream disconnected") }
                    }
                }
            }
            server.start()
            val legacy = entry(server).copy(transport = McpTransport.HTTP_SSE.name)
            val (manager, _) = liveMcpEnvironment(temp.newFolder(), LiveMcpDao(listOf(legacy)))
            try {
                val output = withTimeout(3000) { manager.callTool(legacy.id, "generate_image", "{}") }
                assertTrue(output.isError)
                assertEquals(1, count.get())
            } finally { manager.resetServerSession(legacy.id) }
        }
    }

    @Test fun `discovery safely preserves legacy auth headers while sanitizing the database`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(reply("1", "{}")); server.enqueue(MockResponse().setResponseCode(202))
            server.enqueue(reply("2", """{"tools":[{"name":"test"}]}"""))
            server.start()
            val original = entry(server).copy(headersJson = """{"X-Fixture":"fixture-value"}""")
            val dao = LiveMcpDao(listOf(original))
            val secrets = mutableMapOf<String, String>()
            val manager = McpClientManager(dao, TermuxBridge(ContextWrapper(null)), temp.newFolder(),
                readSecretHeaders = { id, fallback -> secrets[id] ?: fallback }, writeSecretHeaders = { id, value -> secrets[id] = value }, stripRoomHeaders = true)
            assertTrue(manager.connectAndDiscover(original.id).isSuccess)
            assertEquals("{}", dao.getById(original.id)!!.headersJson)
            assertEquals(original.headersJson, secrets[original.id])
            assertEquals("fixture-value", server.takeRequest(1, TimeUnit.SECONDS)!!.getHeader("X-Fixture"))
            assertEquals(original.headersJson, manager.getAllServers().single().headersJson)
        }
    }

    @Test fun `model tool APIs start inspect wait and cancel the same background MCP call`() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val root = Json.parseToJsonElement(request.body.clone().readUtf8()).jsonObject
                    return if (root["method"]?.jsonPrimitive?.content == "notifications/cancelled") MockResponse().setResponseCode(202)
                    else reply(root.getValue("id").toString()).setHeadersDelay(3, TimeUnit.SECONDS)
                }
            }
            server.start()
            val (_, registry) = liveMcpEnvironment(temp.newFolder(), LiveMcpDao(listOf(entry(server))))
            suspend fun execute(name: String, args: JsonObject, chat: String = "chat") = registry.execute(name, args.toString(),
                WorkspaceEnvType.INTERNAL, "test", chat, "message", AgentSettings(), SearchSettings())
            val started = execute("mcp_call_tool", buildJsonObject {
                put("server", "mcp"); put("tool_name", "slow"); put("background", true); put("operation_id", "one")
            })
            assertFalse(started.text, started.isError)
            val callId = started.structuredData!!["call_id"]!!.jsonPrimitive.content
            assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
            val listOutput = execute("list_command_tasks", buildJsonObject {})
            assertFalse(listOutput.text, listOutput.isError)
            val listing = Json.parseToJsonElement(listOutput.text).jsonObject
            assertTrue(listing["tool_calls"]!!.jsonArray.any { it.jsonObject["call_id"]!!.jsonPrimitive.content == callId })
            val waited = execute("wait_command_tasks", buildJsonObject { put("task_ids", buildJsonArray { add(callId) }); put("timeout_seconds", 0) })
            assertFalse(waited.text, waited.isError)
            assertEquals("snapshot", waited.structuredData!!["reason"]!!.jsonPrimitive.content)
            assertTrue(execute("kill_command", buildJsonObject { put("call_id", callId) }, "other").isError)
            assertFalse(execute("kill_command", buildJsonObject { put("call_id", callId) }).isError)
            withTimeout(2000) {
                while (execute("check_command_status", buildJsonObject { put("call_id", callId) }).structuredData!!["state"]!!.jsonPrimitive.content != "CANCELLED") delay(10)
            }
            val notification = Json.parseToJsonElement(server.takeRequest(2, TimeUnit.SECONDS)!!.body.clone().readUtf8()).jsonObject
            assertEquals("notifications/cancelled", notification["method"]!!.jsonPrimitive.content)
        }
    }
}
