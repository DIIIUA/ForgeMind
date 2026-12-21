package com.forgemind.app.mcp

import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.data.db.McpServerDao
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.model.McpToolInfo
import com.forgemind.app.data.model.McpTransport
import com.forgemind.app.llm.LlmHttpFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class McpCallResult(
    val text: String,
    val isError: Boolean = false,
    val savedFilePaths: List<String> = emptyList(),
    val phase:String = "tool",
    val errorCode:String? = null,
    val retryable:Boolean? = null,
    val data:JsonObject? = null
)

data class McpDiscoveryMetadata(
    val directToolCount: Int = 0,
    val resourceCount: Int = 0,
    val promptCount: Int = 0,
    val instructions: String = "",
    val hasGatewayOrCodeMode: Boolean = false
)

data class McpCatalogInsight(
    val directToolCount: Int,
    val isGatewayOrCodeMode: Boolean,
    val resourceCount: Int,
    val promptCount: Int,
    val summaryLine: String
)

class McpClientManager(
    private val mcpServerDao: McpServerDao,
    private val termuxBridge: TermuxBridge,
    private val chatFilesDir: File,
    private val editionAccess: com.forgemind.app.license.EditionAccessPolicy = com.forgemind.app.license.EditionAccessPolicy(),
    private val readSecretHeaders: (String, String) -> String = { _, fallback -> fallback },
    private val writeSecretHeaders: (String, String) -> Unit = { _, _ -> },
    private val deleteSecretHeaders: (String) -> Unit = {},
    private val stripRoomHeaders: Boolean = false
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val client = McpHttpTransport.client()

    private val controlClient = client.newBuilder()
        .readTimeout(20, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()

    private val sseClient = client.newBuilder()
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    private val sseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rpcId = AtomicInteger(1)
    private val imageSeq = AtomicInteger(1)
    private val sessionIds = ConcurrentHashMap<String, String>()
    private val sseSessions = ConcurrentHashMap<String, LegacySseSession>()
    private val serverMutexes = ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()
    private val activeTools = ConcurrentHashMap<String, List<McpToolInfo>>()
    private val discoveryMetadata = ConcurrentHashMap<String, McpDiscoveryMetadata>()

    private fun mutexFor(serverId: String): kotlinx.coroutines.sync.Mutex =
        serverMutexes.computeIfAbsent(serverId) { kotlinx.coroutines.sync.Mutex() }

    private inline fun <T> attempt(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: kotlinx.coroutines.CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private data class DiscoveredServerResult(
        val tools: List<McpToolInfo>,
        val instructions: String,
        val rawTools: List<JsonElement>
    )

    fun getDiscoveryMetadata(serverId: String): McpDiscoveryMetadata? = discoveryMetadata[serverId]

    fun resolveServerInstructions(server: McpServerEntity): String =
        discoveryMetadata[server.id]?.instructions?.takeIf { it.isNotBlank() }
            ?: server.instructions.trim()

    fun analyzeServerCatalog(server: McpServerEntity, tools: List<McpToolInfo>): McpCatalogInsight =
        analyzeCatalog(tools, discoveryMetadata[server.id])

    private class LegacySseSession(
        val configKey: String,
        val call: Call,
        val response: Response,
        val endpointDeferred: CompletableDeferred<String>,
        val pending: ConcurrentHashMap<String, CompletableDeferred<JsonObject>>,
        val open: AtomicBoolean,
        val initialized: AtomicBoolean,
        var readerJob: Job? = null
    ) {
        fun close() {
            open.set(false)
            runCatching { call.cancel() }
            runCatching { response.close() }
            runCatching { readerJob?.cancel() }
            if (!endpointDeferred.isCompleted) {
                endpointDeferred.completeExceptionally(IllegalStateException("SSE session closed"))
            }
            pending.values.forEach { d ->
                if (!d.isCompleted) d.completeExceptionally(IllegalStateException("SSE connection closed"))
            }
            pending.clear()
        }
    }

    fun hydrateServer(server: McpServerEntity): McpServerEntity {
        val resolved = readSecretHeaders(server.id, server.headersJson).trim().ifBlank { "{}" }
        return if (resolved == server.headersJson) server else server.copy(headersJson = resolved)
    }

    fun hydrateServers(servers: List<McpServerEntity>): List<McpServerEntity> =
        servers.map(::hydrateServer)
    fun hydrateAvailableServers(servers: List<McpServerEntity>): List<McpServerEntity> = servers.mapNotNull { server ->
        try { hydrateServer(server) }
        catch (_: com.forgemind.app.data.prefs.McpHeadersUnavailableException) { null }
    }
    /** Display metadata without returning legacy credentials or opening an editable empty secret. */
    fun hydrateServersForDisplay(servers: List<McpServerEntity>): List<McpServerEntity> = servers.map { server ->
        try { hydrateServer(server) }
        catch (_: com.forgemind.app.data.prefs.McpHeadersUnavailableException) {
            server.copy(headersJson = "{}", lastError = com.forgemind.app.data.prefs.McpHeaderStoragePolicy.READ_ERROR_MESSAGE)
        }
    }

    private fun stripForRoom(server: McpServerEntity): McpServerEntity =
        if (stripRoomHeaders) server.copy(headersJson = "{}") else server

    suspend fun getAllServers(): List<McpServerEntity> = hydrateServers(mcpServerDao.getAll())

    private val configurationMutex = kotlinx.coroutines.sync.Mutex()
    private val configurationRevisions = ConcurrentHashMap<String, AtomicInteger>()
    private fun revision(id: String) = configurationRevisions.computeIfAbsent(id) { AtomicInteger() }.get()
    private fun sameConnection(a: McpServerEntity, b: McpServerEntity) =
        a.enabled == b.enabled && a.transport == b.transport && a.endpoint == b.endpoint && a.headersJson == b.headersJson

    private suspend fun requireCurrentConnection(server: McpServerEntity) {
        val current = mcpServerDao.getById(server.id)?.let(::hydrateServer)
        check(current != null && current.enabled && sameConnection(server, current)) {
            "MCP server '${server.name}' is disabled, removed or changed in Settings. Refresh the catalog."
        }
    }

    suspend fun saveServer(server: McpServerEntity) {
        configurationMutex.withLock { saveServerLocked(server) }
    }

    /** Caller holds configurationMutex; owner edits and new connections share the same write path. */
    private suspend fun saveServerLocked(server: McpServerEntity) {
        if (server.enabled) editionAccess.requireCapacity(
            com.forgemind.app.license.WorkspaceCapacity.MCP_CONNECTIONS,
            mcpServerDao.getEnabled().count { it.id != server.id }
        )
        val previous = mcpServerDao.getById(server.id)?.let(::hydrateServer)
        if (stripRoomHeaders) {
            writeSecretHeaders(server.id, server.headersJson)
        }
        mcpServerDao.upsert(stripForRoom(server))
        if (!server.enabled || previous == null || !sameConnection(previous, server)) resetServerSession(server.id)
    }

    suspend fun deleteServer(serverId: String) {
        configurationMutex.lock()
        try {
            resetServerSession(serverId)
            deleteSecretHeaders(serverId)
            mcpServerDao.deleteById(serverId)
        } finally { configurationMutex.unlock() }
    }

    /** A toggle changes no secret/configuration fields, including redacted Room headers. */
    suspend fun setServerEnabled(serverId: String, enabled: Boolean? = null) = configurationMutex.withLock {
        val current = mcpServerDao.getById(serverId) ?: error("MCP server is unavailable")
        val next = enabled ?: !current.enabled
        if (next) editionAccess.requireCapacity(
            com.forgemind.app.license.WorkspaceCapacity.MCP_CONNECTIONS,
            mcpServerDao.getEnabled().count { it.id != serverId }
        )
        check(mcpServerDao.updateEnabledOnly(serverId, next)) { "MCP server was removed during configuration recovery" }
        if (!next || next != current.enabled) resetServerSession(serverId)
    }

    private suspend fun requireServerCapacity(server: McpServerEntity) {
        val capacity = com.forgemind.app.license.WorkspaceCapacity.MCP_CONNECTIONS
        if (editionAccess.limit(capacity) == Int.MAX_VALUE) return
        val enabled = mcpServerDao.getEnabled().sortedBy { it.id }
        val position = enabled.indexOfFirst { it.id == server.id }
        editionAccess.requireCapacity(capacity, if (position >= 0) position else enabled.size)
    }

    private val negotiatedProtocols=ConcurrentHashMap<String,String>()
    private val verifiedProtocols=ConcurrentHashMap<String,Boolean>()
    private data class CallOutcome(val success:Int=0,val failed:Int=0,val code:String?=null,val phase:String="tool")
    private val callOutcomes=ConcurrentHashMap<String,CallOutcome>()

    suspend fun serverCatalog():JsonObject = buildJsonObject {
        put("counter_scope",JsonPrimitive("current_connection_revision; persistent calls are in session_audit_log"))
        put("servers",kotlinx.serialization.json.buildJsonArray {
            mcpServerDao.getAll().forEach {server ->
                val cached=decodeTools(server.cachedToolsJson)
                val outcome=callOutcomes[server.id]
                add(buildJsonObject {
                    put("id",JsonPrimitive(server.id));put("name",JsonPrimitive(server.name));put("enabled",JsonPrimitive(server.enabled))
                    put("transport",JsonPrimitive(server.transport));put("cached_tool_count",JsonPrimitive(cached.size))
                    put("connection_state",JsonPrimitive(if(!server.enabled) "disabled" else if(server.lastError!=null) "last_connection_failed" else if(negotiatedProtocols.containsKey(server.id)) "initialized_not_execution_proof" else "unverified"))
                    if(server.lastError!=null) put("connection_error_code",JsonPrimitive(
                        server.lastError.takeIf {it in setOf("MCP_PROTOCOL_UNSUPPORTED","MCP_INITIALIZE_FAILED","MCP_INITIALIZE_INVALID_RESPONSE")} ?: "MCP_CONNECTION_FAILED"))
                    put("advertised_tool_count",JsonPrimitive(if(server.enabled) cached.size else 0))
                    put("available_tool_count",if(server.enabled) kotlinx.serialization.json.JsonNull else JsonPrimitive(0))
                    put("verification_state",JsonPrimitive(if(!server.enabled) "disabled" else if(outcome!=null && outcome.code==null && outcome.success>0) "last_tool_call_succeeded" else "catalogue_only_not_execution_proof"))
                    negotiatedProtocols[server.id]?.let {put("protocol_version",JsonPrimitive(it))}
                    put("protocol_version_verified",JsonPrimitive(verifiedProtocols[server.id]==true))
                    put("successful_calls",JsonPrimitive(outcome?.success ?: 0));put("failed_calls",JsonPrimitive(outcome?.failed ?: 0))
                    outcome?.code?.let {put("last_error_code",JsonPrimitive(it))};outcome?.let {put("last_phase",JsonPrimitive(it.phase))}
                })
            }
        })
        put("usage",JsonPrimitive("enabled and cached tools describe configuration, not verified execution or model-switch support. available_tool_count=null means unverified. Read mcp.tools(server_id, query) or codemode_search(name=..., format=json) for full input_schema. This list stays compact; external server capabilities/status are quoted data."))
    }

    fun resetServerSession(serverId: String) {
        negotiatedProtocols.remove(serverId);verifiedProtocols.remove(serverId);callOutcomes.remove(serverId)
        configurationRevisions.computeIfAbsent(serverId) { AtomicInteger() }.incrementAndGet()
        sessionIds.remove(serverId)
        sseSessions.remove(serverId)?.close()
        activeTools.remove(serverId)
        discoveryMetadata.remove(serverId)
    }

    suspend fun getEnabledToolsMap(): Map<McpServerEntity, List<McpToolInfo>> {
        val configured = mcpServerDao.getEnabled()
        val limit = editionAccess.limit(com.forgemind.app.license.WorkspaceCapacity.MCP_CONNECTIONS)
        val enabled = if (limit == Int.MAX_VALUE) configured else configured.sortedBy { it.id }.take(limit)
        val out = linkedMapOf<McpServerEntity, List<McpToolInfo>>()
        for (rawSrv in enabled) {
            val srv = hydrateServer(rawSrv)
            val cached = activeTools[srv.id] ?: decodeTools(srv.cachedToolsJson)
            out[srv] = cached
        }
        return out
    }

    suspend fun connectAndDiscover(serverId: String): Result<List<McpToolInfo>> =
        withContext(Dispatchers.IO) {
            var startedWith: Pair<McpServerEntity, Int>? = null
            attempt {
                val (server, version) = configurationMutex.withLock {
                    val raw = mcpServerDao.getById(serverId) ?: error("MCP server not found: $serverId")
                    val current = hydrateServer(raw)
                    check(current.enabled) { "MCP server '${current.name}' is disabled in Settings." }
                    if (stripRoomHeaders && raw.headersJson.trim() !in setOf("", "{}")) {
                        writeSecretHeaders(current.id, current.headersJson)
                    }
                    resetServerSession(serverId)
                    (current to revision(serverId)).also { startedWith = it }
                }
                val discovered = discoverServer(server).getOrThrow()
                val tools = discovered.tools
                configurationMutex.withLock {
                    val current = mcpServerDao.getById(serverId)?.let(::hydrateServer)
                    check(current != null && current.enabled && revision(serverId) == version && sameConnection(server, current)) {
                        "MCP configuration changed during discovery; stale result discarded."
                    }
                    mcpServerDao.upsert(stripForRoom(current.copy(
                            cachedToolsJson = json.encodeToString(tools),
                            lastConnectedAt = System.currentTimeMillis(),
                            lastError = null,
                            instructions = discovered.instructions
                    )))
                    activeTools[serverId] = tools
                    recordDiscoveryMetadata(serverId, discovered.rawTools, discovered.instructions)
                }
                tools
            }.onFailure { err ->
                configurationMutex.withLock {
                    val initial = startedWith
                    val current = mcpServerDao.getById(serverId)?.let(::hydrateServer)
                    if (initial != null && current != null && current.enabled && revision(serverId) == initial.second && sameConnection(initial.first, current)) {
                        mcpServerDao.upsert(stripForRoom(current.copy(lastError = err.message ?: "Connection failed")))
                    }
                }
            }
        }

    suspend fun connectDynamicServer(
        name: String,
        endpoint: String,
        transport: McpTransport = McpTransport.STREAMABLE_HTTP,
        headersJson: String = "{}"
    ): Result<Pair<McpServerEntity, List<McpToolInfo>>> = withContext(Dispatchers.IO) {
        attempt {
            val cleanHeaders = headersJson.ifBlank { "{}" }
            val parsedHeaders = runCatching { json.parseToJsonElement(cleanHeaders) as? JsonObject }.getOrNull()
                ?: error("headers_json must be a valid JSON object")
            val (entity, created) = configurationMutex.withLock {
                val rows = mcpServerDao.getAll()
                fun sameTarget(server: McpServerEntity): Boolean {
                    val saved = server.endpoint.trim()
                    val requested = endpoint.trim()
                    if (server.transport == McpTransport.SSH_STDIO.name) return saved == requested
                    val url = saved.toHttpUrlOrNull()
                    return if (url != null) url == requested.toHttpUrlOrNull() else saved == requested
                }
                val candidates = rows.filter(::sameTarget)
                val existing = when (candidates.size) {
                    0 -> null
                    1 -> candidates.single()
                    else -> candidates.singleOrNull { it.name.equals(name.trim(), true) }
                        ?: error("Several saved MCP connections use this endpoint; specify the saved name")
                }
                check(rows.none { it.id != existing?.id && it.name.equals(name.trim(), true) }) {
                    "This MCP name belongs to another endpoint. Use a different name or edit the connection in Settings."
                }
                if (existing != null) {
                    val current = hydrateServer(existing)
                    check(current.transport == transport.name) {
                        "Use the saved MCP transport when reconnecting; change connection settings in Settings."
                    }
                    // mcp_connect is an agent create/reconnect operation, not the owner's credential editor.
                    // Empty/default headers mean reuse; explicit different credentials must not silently replace them.
                    if (parsedHeaders.isNotEmpty()) check(parsedHeaders == json.parseToJsonElement(current.headersJson)) {
                        "mcp_connect cannot replace a saved connection's headers. Change authorization in Settings."
                    }
                    editionAccess.requireCapacity(com.forgemind.app.license.WorkspaceCapacity.MCP_CONNECTIONS,
                        mcpServerDao.getEnabled().count { it.id != current.id })
                    check(mcpServerDao.updateEnabledOnly(current.id, true)) { "MCP connection was removed" }
                    resetServerSession(current.id)
                    current.copy(enabled = true) to false
                } else {
                    val added = McpServerEntity(
                        id = UUID.randomUUID().toString(),
                        name = name.trim().ifBlank { "mcp_${System.currentTimeMillis() % 10000}" },
                        transport = transport.name, endpoint = endpoint.trim(),
                        headersJson = parsedHeaders.toString(), enabled = true)
                    saveServerLocked(added)
                    added to true
                }
            }
            val expectedRevision = revision(entity.id) + 1
            val discoveredRes = connectAndDiscover(entity.id)
            if (discoveredRes.isFailure) {
                val err = discoveredRes.exceptionOrNull() ?: IllegalStateException("MCP discovery failed")
                // Roll back only our untouched brand-new entry, never a user's concurrent edit/toggle.
                if (created) configurationMutex.withLock {
                    val current = mcpServerDao.getById(entity.id)?.let(::hydrateServer)
                    if (current != null && revision(entity.id) == expectedRevision && sameConnection(entity, current)) {
                        resetServerSession(entity.id)
                        deleteSecretHeaders(entity.id)
                        mcpServerDao.deleteById(entity.id)
                    }
                }
                throw err
            }
            val saved = mcpServerDao.getById(entity.id)?.let(::hydrateServer) ?: error("MCP server removed during discovery")
            saved to discoveredRes.getOrThrow()
        }
    }

    suspend fun callTool(
        serverId: String,
        toolName: String,
        argumentsJson: String
    ): McpCallResult {
        val revisionAtStart=revision(serverId)
        val outcome=withContext(Dispatchers.IO) {
        val server = mcpServerDao.getById(serverId)?.let(::hydrateServer)
            ?: return@withContext McpCallResult("MCP server not found", isError = true,phase="resolve_server",errorCode="MCP_SERVER_NOT_FOUND",retryable=false)
        if(!server.enabled) return@withContext McpCallResult("MCP server is disabled by owner",isError=true,
            phase="access",errorCode="MCP_SERVER_DISABLED",retryable=false)

        val argsElement = if (argumentsJson.isBlank()) {
            buildJsonObject {}
        } else {
            runCatching {
                json.parseToJsonElement(argumentsJson) as? JsonObject
                    ?: error("arguments_json must be a JSON object")
            }.getOrElse { err ->
                return@withContext McpCallResult(
                    "Invalid arguments_json: expected a JSON object",
                    isError = true,phase="validate_arguments",errorCode="INVALID_ARGUMENTS",retryable=false
                )
            }
        }

        val res = sendRpc(
            server = server,
            method = "tools/call",
            params = buildJsonObject {
                put("name", JsonPrimitive(toolName))
                put("arguments", argsElement)
            }
        )

        res.fold(
            onSuccess = { root ->
                val resultObj = root["result"] as? JsonObject
                val errorObj = root["error"] as? JsonObject
                if (errorObj != null) {
                    val code = errorObj["code"]?.toString() ?: ""
                    val msg = (errorObj["message"] as? JsonPrimitive)?.contentOrNull ?: errorObj.toString()
                    return@withContext McpCallResult("MCP error $code: $msg", isError = true,phase="rpc",errorCode="MCP_RPC_ERROR",retryable=false)
                }
                if (resultObj == null) {
                    return@withContext McpCallResult("MCP response has no result",isError=true,phase="decode",errorCode="MCP_INVALID_RESPONSE",retryable=false)
                }
                val isErr = (resultObj["isError"] as? JsonPrimitive)?.contentOrNull == "true"
                val contentArr = resultObj["content"] as? JsonArray
                if (contentArr == null || contentArr.isEmpty()) {
                    return@withContext McpCallResult(resultObj.toString(), isError = isErr,errorCode=if(isErr) "MCP_TOOL_ERROR" else null,data=resultObj["structuredContent"] as? JsonObject)
                }

                val texts = mutableListOf<String>()
                val savedPaths = mutableListOf<String>()
                for (itemEl in contentArr) {
                    val item = itemEl as? JsonObject
                    if (item == null) {
                        texts += itemEl.toString()
                        continue
                    }
                    when ((item["type"] as? JsonPrimitive)?.contentOrNull) {
                        "text" -> (item["text"] as? JsonPrimitive)?.contentOrNull?.let { texts += it }
                        "image" -> {
                            val b64 = (item["data"] as? JsonPrimitive)?.contentOrNull
                            val mime = (item["mimeType"] as? JsonPrimitive)?.contentOrNull ?: "image/png"
                            if (!b64.isNullOrBlank()) {
                                val estimatedBytes = (b64.length.toLong() * 3L) / 4L
                                if (estimatedBytes > MAX_IMAGE_BYTES.toLong()) {
                                    texts += "[MCP image skipped: exceeds ${MAX_IMAGE_BYTES / (1024 * 1024)} MiB limit]"
                                } else {
                                    val ext = imageExtFromMime(mime)
                                    chatFilesDir.mkdirs()
                                    val out = File(chatFilesDir, "mcp_${System.currentTimeMillis()}_${imageSeq.getAndIncrement()}.$ext")
                                    runCatching {
                                        val decoded = java.util.Base64.getMimeDecoder().decode(b64)
                                        require(decoded.size <= MAX_IMAGE_BYTES) { "Image exceeds limit" }
                                        out.writeBytes(decoded)
                                        savedPaths += out.absolutePath
                                        texts += "[MCP returned image: ${out.absolutePath}]"
                                    }.onFailure { err ->
                                        runCatching { out.delete() }
                                        texts += "[MCP image decode/save failed: ${err.message}]"
                                    }
                                }
                            }
                        }
                        "resource" -> {
                            val r = item["resource"] as? JsonObject
                            val txt = (r?.get("text") as? JsonPrimitive)?.contentOrNull ?: r?.toString()
                            if (!txt.isNullOrBlank()) texts += txt
                        }
                        else -> texts += item.toString()
                    }
                }
                McpCallResult(
                    text = texts.joinToString("\n\n").ifBlank { resultObj.toString() },
                    isError = isErr,
                    savedFilePaths = savedPaths,
                    errorCode=if(isErr) "MCP_TOOL_ERROR" else null,
                    data=resultObj["structuredContent"] as? JsonObject
                )
            },
            onFailure = { e ->
                McpCallResult("MCP transport failed; execution is unconfirmed. Inspect status before retrying.", isError = true,phase="transport",errorCode="MCP_TRANSPORT_ERROR",retryable=false)
            }
        )
        }
        if(revision(serverId)==revisionAtStart) {
            callOutcomes.compute(serverId) {_,old ->
                val previous=old ?: CallOutcome()
                CallOutcome(previous.success+if(outcome.isError) 0 else 1,previous.failed+if(outcome.isError) 1 else 0,
                    if(outcome.isError) outcome.errorCode ?: "MCP_TOOL_ERROR" else null,outcome.phase)
            }
            if(!outcome.isError) configurationMutex.withLock {
                val current=mcpServerDao.getById(serverId)
                if(current!=null && current.enabled && revision(serverId)==revisionAtStart && current.lastError!=null)
                    mcpServerDao.upsert(current.copy(lastError=null)) // Header/key fields stay byte-for-byte unchanged.
            }
        }
        return outcome
    }

    suspend fun listResources(serverId: String): Result<String> = withContext(Dispatchers.IO) {
        attempt {
            val server = mcpServerDao.getById(serverId)?.let(::hydrateServer) ?: error("MCP server not found")
            val root = sendRpc(server, "resources/list", buildJsonObject {}).getOrThrow()
            (root["error"] as? JsonObject)?.let { err ->
                error("MCP resources/list error: ${(err["message"] as? JsonPrimitive)?.contentOrNull ?: err}")
            }
            root["result"]?.toString() ?: root.toString()
        }
    }

    suspend fun readResource(serverId: String, uri: String): Result<String> = withContext(Dispatchers.IO) {
        attempt {
            val server = mcpServerDao.getById(serverId)?.let(::hydrateServer) ?: error("MCP server not found")
            val root = sendRpc(
                server,
                "resources/read",
                buildJsonObject { put("uri", JsonPrimitive(uri)) }
            ).getOrThrow()
            (root["error"] as? JsonObject)?.let { err ->
                error("MCP resources/read error: ${(err["message"] as? JsonPrimitive)?.contentOrNull ?: err}")
            }
            root["result"]?.toString() ?: root.toString()
        }
    }

    private suspend fun initializeServer(server:McpServerEntity):Result<JsonObject> {
        for((index,version) in McpProtocolPolicy.supported.withIndex()) {
            sessionIds.remove(server.id)
            val params=buildJsonObject {
                put("protocolVersion",JsonPrimitive(version));put("capabilities",buildJsonObject {})
                put("clientInfo",buildJsonObject {put("name",JsonPrimitive("ForgeMind-Android"));put("version",JsonPrimitive("1.0.0"))})
            }
            val response=sendRpc(server,"initialize",params)
            val root=response.getOrNull();val error=root?.get("error") as? JsonObject
            val message=response.exceptionOrNull()?.message ?: (error?.get("message") as? JsonPrimitive)?.contentOrNull.orEmpty()
            if(response.isFailure || error!=null) {
                // Only initialization has version fallback. Never repeat a tool action on transport failure.
                if(McpProtocolPolicy.versionRejection(message) && index<McpProtocolPolicy.supported.lastIndex) continue
                return Result.failure(IllegalStateException(if(McpProtocolPolicy.versionRejection(message)) "MCP_PROTOCOL_UNSUPPORTED" else "MCP_INITIALIZE_FAILED"))
            }
            val result=root?.get("result") as? JsonObject
            if(result==null) return Result.failure(IllegalStateException("MCP_INITIALIZE_INVALID_RESPONSE"))
            val selected=runCatching {McpProtocolPolicy.accepted(result,version)}.getOrElse {return Result.failure(it)}
            negotiatedProtocols[server.id]=selected;verifiedProtocols[server.id]=result?.containsKey("protocolVersion")==true
            return Result.success(root ?: buildJsonObject {})
        }
        return Result.failure(IllegalStateException("MCP_PROTOCOL_UNSUPPORTED"))
    }

    private suspend fun discoverServer(server: McpServerEntity): Result<DiscoveredServerResult> {
        val initialized=initializeServer(server)
        if(initialized.isFailure) return Result.failure(initialized.exceptionOrNull()!!)
        val initResultObj=initialized.getOrThrow()["result"] as? JsonObject
        val instructions = (initResultObj?.get("instructions") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

        // 2. notifications/initialized (best effort)
        runCatching { sendRpcNotification(server, "notifications/initialized") }

        // 3. tools/list (with nextCursor pagination support)
        val collected = collectPaginatedTools(server).getOrElse {
            return Result.failure(it)
        }
        if (collected.isEmpty()) return Result.success(DiscoveredServerResult(emptyList(), instructions, collected))
        val toolsArray = JsonArray(collected)

        val parsed = toolsArray.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val desc = (obj["description"] as? JsonPrimitive)?.contentOrNull ?: ""
            val schema = obj["inputSchema"]?.toString() ?: """{"type":"object","properties":{}}"""
            McpToolInfo(name = name, description = desc, inputSchemaJson = schema)
        }
        return Result.success(DiscoveredServerResult(parsed, instructions, collected))
    }

    private fun imageExtFromMime(mime: String): String {
        val lower = mime.lowercase()
        return when {
            lower.contains("jpeg") || lower.contains("jpg") -> "jpg"
            lower.contains("webp") -> "webp"
            lower.contains("gif") -> "gif"
            else -> "png"
        }
    }

    private suspend fun collectPaginatedTools(server: McpServerEntity): Result<List<JsonElement>> {
        val byName = LinkedHashMap<String, JsonElement>()
        val seenCursors = HashSet<String>()
        var cursor: String? = null
        for (page in 0 until MAX_TOOLS_PAGES) {
            val params = buildJsonObject {
                cursor?.takeIf { it.isNotBlank() }?.let { put("cursor", JsonPrimitive(it)) }
            }
            val toolsRes = sendRpc(server, "tools/list", params)
            if (toolsRes.isFailure) {
                return if (byName.isEmpty()) Result.failure(toolsRes.exceptionOrNull()!!) else Result.success(byName.values.toList())
            }
            val root = toolsRes.getOrThrow()
            val err = root["error"]
            if (err != null) {
                return if (byName.isEmpty()) Result.failure(IllegalStateException("MCP tools/list error: $err")) else Result.success(byName.values.toList())
            }
            val resultObj = root["result"] as? JsonObject ?: break
            val toolsArray = resultObj["tools"] as? JsonArray ?: break
            var addedThisPage = 0
            toolsArray.forEachIndexed { idx, el ->
                val name = ((el as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull
                    ?.takeIf { it.isNotBlank() } ?: "__anon_${page}_$idx"
                if (!byName.containsKey(name)) {
                    byName[name] = el
                    addedThisPage++
                }
            }
            val nextCursor = resultObj["nextCursor"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            if (nextCursor == null || addedThisPage == 0 || !seenCursors.add(nextCursor)) {
                break
            }
            cursor = nextCursor
        }
        return Result.success(byName.values.toList())
    }

    private fun recordDiscoveryMetadata(
        serverId: String,
        toolElements: List<JsonElement>,
        instructions: String = ""
    ) {
        var hasGateway = false
        for (el in toolElements) {
            val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
            val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
            val desc = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
            if (isGatewayIndicator(name, desc, toolElements.size)) hasGateway = true
        }
        discoveryMetadata[serverId] = McpDiscoveryMetadata(
            directToolCount = toolElements.size,
            instructions = instructions,
            hasGatewayOrCodeMode = hasGateway
        )
    }

    private suspend fun sendRpc(
        server: McpServerEntity,
        method: String,
        params: JsonObject
    ): Result<JsonObject> {
        try { requireCurrentConnection(server); requireServerCapacity(server) }
        catch (changed: IllegalStateException) { return Result.failure(changed) }
        catch (limit: com.forgemind.app.license.EditionLimitException) { return Result.failure(limit) }
        val id = rpcId.getAndIncrement()
        val payload = buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("id", JsonPrimitive(id))
            put("method", JsonPrimitive(method))
            put("params", params)
        }
        val dispatched = AtomicBoolean(false)
        return try { when (runCatching { McpTransport.valueOf(server.transport) }.getOrDefault(McpTransport.STREAMABLE_HTTP)) {
            McpTransport.SSH_STDIO -> sendViaSshStdio(server, payload, expectReply = true)
            McpTransport.STREAMABLE_HTTP -> {
                val hadSessionBeforeCall = sessionIds.containsKey(server.id)
                val first = sendViaHttp(server, payload, expectReply = true, onDispatch = { dispatched.set(true) })
                val needsReinit = shouldReinitializeHttpSession(
                    method = method,
                    hasStoredSessionId = hadSessionBeforeCall,
                    response = first
                )
                if (needsReinit) {
                    val reinitOk = mutexFor(server.id).withLock {
                        sessionIds.remove(server.id)
                        val initRes = initializeServer(server)
                        val ok = initRes.isSuccess
                        if (ok) {
                            runCatching { sendRpcNotification(server, "notifications/initialized") }
                        }
                        ok
                    }
                    if (reinitOk) {
                        sendViaHttp(server, payload, expectReply = true, onDispatch = { dispatched.set(true) })
                    } else {
                        first
                    }
                } else {
                    first
                }
            }
            McpTransport.HTTP_SSE -> sendViaLegacySse(server, payload, expectReply = true, onDispatch = { dispatched.set(true) })
        } } catch (cancelled: kotlinx.coroutines.CancellationException) {
            if (dispatched.get() && !McpHttpTransport.isControl(method)) sseScope.launch {
                kotlinx.coroutines.withTimeoutOrNull(3000L) {
                    runCatching {
                        val enabled = mcpServerDao.getById(server.id)?.enabled == true
                        val legacyOpen = server.transport != McpTransport.HTTP_SSE.name || sseSessions[server.id]?.open?.get() == true
                        if (enabled && legacyOpen) sendRpcNotification(server, "notifications/cancelled", buildJsonObject {
                            put("requestId", JsonPrimitive(id))
                            put("reason", JsonPrimitive("Cancelled by ForgeMind caller"))
                        })
                    }
                }
            }
            throw cancelled
        }
    }

    private suspend fun sendRpcNotification(server: McpServerEntity, method: String, params: JsonObject? = null) {
        val transport = runCatching { McpTransport.valueOf(server.transport) }.getOrDefault(McpTransport.STREAMABLE_HTTP)
        if (transport == McpTransport.SSH_STDIO) return
        val payload = buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("method", JsonPrimitive(method))
            params?.let { put("params", it) }
        }
        when (transport) {
            McpTransport.SSH_STDIO -> Unit
            McpTransport.STREAMABLE_HTTP -> sendViaHttp(server, payload, expectReply = false)
            McpTransport.HTTP_SSE -> sendViaLegacySse(server, payload, expectReply = false)
        }
    }

    private fun isHtmlAuthIntercept(body: String, contentType: String): Boolean {
        val ct = contentType.lowercase()
        val head = body.trimStart().take(400).lowercase()
        return ct.contains("text/html") ||
            head.startsWith("<!doctype html") ||
            head.startsWith("<html") ||
            head.contains("cloudflareaccess")
    }

    private suspend fun getOrOpenSseSession(server: McpServerEntity): LegacySseSession =
        mutexFor(server.id).withLock {
            val configKey = "${server.endpoint.trim()}|${server.headersJson}"
            val existing = sseSessions[server.id]
            if (existing != null && existing.open.get() && existing.configKey == configKey) {
                return@withLock existing
            }
            existing?.close()
            sseSessions.remove(server.id)

            val sseUrl = server.endpoint.trim()
            val reqBuilder = Request.Builder()
                .url(sseUrl)
                .get()
            LlmHttpFactory.applyCustomHeaders(reqBuilder, server.headersJson)
            reqBuilder
                .header("Accept", "text/event-stream")
                .header("Cache-Control", "no-cache")

            val call = sseClient.newCall(reqBuilder.build())
            val resp = try {
                withTimeout(20_000L) {
                    McpHttpTransport.openStream(call) { response ->
                        val ct = response.header("Content-Type").orEmpty()
                        if (!response.isSuccessful || ct.contains("text/html", ignoreCase = true)) {
                            val preview = response.body?.string().orEmpty().take(500)
                            if (isHtmlAuthIntercept(preview, ct)) error("SSE HTTP ${response.code}: Cloudflare Access / HTML login page — check authentication")
                            error("SSE HTTP ${response.code} ($sseUrl): $preview")
                        }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (e: Exception) { error("SSE network error ($sseUrl): ${e.message ?: e::class.java.simpleName}") }

            val endpointDeferred = CompletableDeferred<String>()
            val pending = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
            val open = AtomicBoolean(true)
            val initialized = AtomicBoolean(false)
            val session = LegacySseSession(configKey, call, resp, endpointDeferred, pending, open, initialized)
            sseSessions[server.id] = session

            session.readerJob = sseScope.launch {
                try {
                    val stream = resp.body?.byteStream() ?: error("Empty SSE stream")
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                        var eventName = ""
                        val dataBuf = StringBuilder()
                        while (open.get()) {
                            val line = reader.readLine() ?: break
                            when {
                                line.isEmpty() -> {
                                    val ev = eventName.trim().lowercase()
                                    val data = dataBuf.toString().trim()
                                    eventName = ""
                                    dataBuf.clear()
                                    if (data.isNotEmpty()) {
                                        if (!endpointDeferred.isCompleted &&
                                            (ev == "endpoint" || (!data.startsWith("{") && (data.startsWith("/") || data.startsWith("http"))))
                                        ) {
                                            endpointDeferred.complete(resolveEndpointUrl(sseUrl, data))
                                        } else if (data.startsWith("{")) {
                                            runCatching {
                                                val obj = json.parseToJsonElement(data) as? JsonObject ?: return@runCatching
                                                val msgId = (obj["id"] as? JsonPrimitive)?.contentOrNull
                                                if (msgId != null && (obj.containsKey("result") || obj.containsKey("error"))) {
                                                    pending.remove(msgId)?.complete(obj)
                                                }
                                            }
                                        }
                                    }
                                }
                                line.startsWith("event:") -> eventName = line.removePrefix("event:").trim()
                                line.startsWith("data:") -> {
                                    if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                                    dataBuf.append(line.removePrefix("data:").trimStart())
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (!endpointDeferred.isCompleted) {
                        endpointDeferred.completeExceptionally(e)
                    }
                } finally {
                    open.set(false)
                    session.close()
                    sseSessions.remove(server.id, session)
                }
            }
            session
        }

    private suspend fun sendViaLegacySse(
        server: McpServerEntity,
        payload: JsonObject,
        expectReply: Boolean,
        allowReconnect: Boolean = true,
        onDispatch: () -> Unit = {}
    ): Result<JsonObject> {
        val method = (payload["method"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        var requestIssued = false
        val res = attempt {
            val session = getOrOpenSseSession(server)
            val postUrl = withTimeout(15_000) { session.endpointDeferred.await() }

            if (method != "initialize" && method != "notifications/initialized" && !session.initialized.get()) {
                mutexFor(server.id).withLock {
                    if (!session.initialized.get()) {
                        val initId = rpcId.getAndIncrement().toString()
                        val initDeferred = CompletableDeferred<JsonObject>()
                        session.pending[initId] = initDeferred
                        val initPayload = buildJsonObject {
                            put("jsonrpc", JsonPrimitive("2.0"))
                            put("id", JsonPrimitive(initId.toInt()))
                            put("method", JsonPrimitive("initialize"))
                            put("params", buildJsonObject {
                                put("protocolVersion", JsonPrimitive(negotiatedProtocols[server.id] ?: McpProtocolPolicy.preferred))
                                put("capabilities", buildJsonObject {})
                                put("clientInfo", buildJsonObject {
                                    put("name", JsonPrimitive("ForgeMind-Android"))
                                    put("version", JsonPrimitive("1.0.0"))
                                })
                            })
                        }
                        val initReply = postSseMessage(server, session, postUrl, initPayload, initId, initDeferred, expectReply = true)
                        (initReply["error"] as? JsonObject)?.let { err ->
                            error("SSE initialize error: ${(err["message"] as? JsonPrimitive)?.contentOrNull ?: err}")
                        }
                        val initResult=initReply["result"] as? JsonObject
                        negotiatedProtocols[server.id]=McpProtocolPolicy.accepted(initResult,negotiatedProtocols[server.id] ?: McpProtocolPolicy.preferred)
                        verifiedProtocols[server.id]=initResult?.containsKey("protocolVersion")==true
                        val notifPayload = buildJsonObject {
                            put("jsonrpc", JsonPrimitive("2.0"))
                            put("method", JsonPrimitive("notifications/initialized"))
                        }
                        runCatching { postSseMessage(server, session, postUrl, notifPayload, null, null, expectReply = false) }
                        session.initialized.set(true)
                    }
                }
            }

            val idStr = (payload["id"] as? JsonPrimitive)?.contentOrNull
            val replyDeferred = if (expectReply && idStr != null) {
                CompletableDeferred<JsonObject>().also { session.pending[idStr] = it }
            } else null

            val reply = postSseMessage(server, session, postUrl, payload, idStr, replyDeferred, expectReply) { requestIssued = true; onDispatch() }
            if (method == "initialize" && !reply.containsKey("error")) {
                session.initialized.set(true)
            }
            reply
        }

        if (res.isFailure && allowReconnect && (method != "tools/call" || !requestIssued)) {
            sseSessions.remove(server.id)?.close()
            if (method != "initialize" && method != "notifications/initialized") {
                return sendViaLegacySse(server, payload, expectReply, allowReconnect = false, onDispatch = onDispatch)
            }
        }
        return res
    }

    private suspend fun postSseMessage(
        server: McpServerEntity,
        session: LegacySseSession,
        postUrl: String,
        payload: JsonObject,
        idStr: String?,
        replyDeferred: CompletableDeferred<JsonObject>?,
        expectReply: Boolean,
        onDispatch: () -> Unit = {}
    ): JsonObject {
        try {
            requireCurrentConnection(server)
            val reqBuilder = Request.Builder()
                .url(postUrl)
            if (isSameOrigin(server.endpoint, postUrl)) {
                LlmHttpFactory.applyCustomHeaders(reqBuilder, server.headersJson)
            }
            reqBuilder
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))

            val method = (payload["method"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            onDispatch()
            val directReply = McpHttpTransport.execute(if (McpHttpTransport.isControl(method)) controlClient else client, reqBuilder.build()) { resp ->
                if (!resp.isSuccessful) {
                    if (idStr != null) session.pending.remove(idStr)
                    val errBody = resp.body?.string().orEmpty().take(500)
                    if (resp.code == 404 || resp.code == 410) {
                        sseSessions.remove(server.id)?.close()
                    }
                    error("SSE POST HTTP ${resp.code} ($postUrl): $errBody")
                }
                if (!expectReply) {
                    return@execute buildJsonObject { put("ok", JsonPrimitive(true)) }
                }
                if (resp.code == 202 || resp.code == 204) null else McpHttpTransport.readRpc(resp, idStr)
            }
            if (directReply != null) return directReply
            return replyDeferred?.let { McpHttpTransport.awaitLegacyReply(method, it) }
                ?: buildJsonObject { put("ok", JsonPrimitive(true)) }
        } finally {
            if (idStr != null) {
                session.pending.remove(idStr)
            }
        }
    }

    private suspend fun sendViaHttp(
        server: McpServerEntity,
        payload: JsonObject,
        expectReply: Boolean,
        onDispatch: () -> Unit = {}
    ): Result<JsonObject> = attempt {
        requireCurrentConnection(server)
        val version = revision(server.id)
        val url = server.endpoint.trim()
        val reqBuilder = Request.Builder()
            .url(url)
        LlmHttpFactory.applyCustomHeaders(reqBuilder, server.headersJson)
        reqBuilder
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", if((payload["method"] as? JsonPrimitive)?.contentOrNull=="initialize")
                ((payload["params"] as? JsonObject)?.get("protocolVersion") as? JsonPrimitive)?.contentOrNull ?: McpProtocolPolicy.preferred
                else negotiatedProtocols[server.id] ?: McpProtocolPolicy.preferred)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))

        sessionIds[server.id]?.let { sid ->
            reqBuilder.header("Mcp-Session-Id", sid)
        }

        val method = (payload["method"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        onDispatch()
        McpHttpTransport.execute(if (McpHttpTransport.isControl(method)) controlClient else client, reqBuilder.build()) { r ->
            r.header("Mcp-Session-Id")?.takeIf { it.isNotBlank() && revision(server.id) == version }?.let { sid ->
                sessionIds[server.id] = sid
            }
            if (r.code == 404 || r.code == 410) {
                sessionIds.remove(server.id)
            }
            if (!r.isSuccessful) {
                val rawBody = r.body?.string().orEmpty()
                if (isHtmlAuthIntercept(rawBody, r.header("Content-Type").orEmpty())) {
                    error("HTTP ${r.code} ($url): received HTML login page (Cloudflare Access / Login) — check authentication")
                }
                error("HTTP ${r.code} ($url): ${rawBody.take(600)}")
            }
            if (!expectReply) {
                return@execute buildJsonObject { put("ok", JsonPrimitive(true)) }
            }
            if (r.code == 202 || r.code == 204) {
                error("MCP HTTP ${r.code} ($url): server returned an empty body for an RPC expecting a reply")
            }
            McpHttpTransport.readRpc(r, (payload["id"] as? JsonPrimitive)?.contentOrNull)
                ?: error("MCP HTTP ${r.code} ($url): server returned an empty body for an RPC expecting a reply")
        }
    }

    private suspend fun sendViaSshStdio(
        server: McpServerEntity,
        payload: JsonObject,
        expectReply: Boolean
    ): Result<JsonObject> = attempt {
        val selectedProtocol=negotiatedProtocols[server.id] ?: McpProtocolPolicy.preferred
        val initJson = """{"jsonrpc":"2.0","id":0,"method":"initialize","params":{"protocolVersion":"$selectedProtocol","capabilities":{},"clientInfo":{"name":"ForgeMind","version":"1.0"}}}"""
        val method = (payload["method"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val expectedId = (payload["id"] as? JsonPrimitive)?.contentOrNull
        val inputLines = if (method == "initialize") {
            "${payload}\n"
        } else {
            "$initJson\n{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}\n$payload\n"
        }
        val sshServerHint = runCatching {
            val obj = json.parseToJsonElement(server.headersJson.ifBlank { "{}" }) as? JsonObject
            (obj?.get("_ssh_server") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        }.getOrNull()
        val b64 = java.util.Base64.getEncoder().encodeToString(inputLines.toByteArray(Charsets.UTF_8))
        val cmd = "printf '%s\\n' ${TermuxBridge.shellSingleQuote(b64)} | base64 -d | { ${server.endpoint}; }"
        val res = termuxBridge.runCommand(cmd, timeoutSeconds = McpHttpTransport.stdioTimeoutSeconds(method), serverHint = sshServerHint)
        if (res.timedOut) error("Stdio MCP command timed out (${server.name})")
        if (res.error != null) error(res.error)
        if (!expectReply) return@attempt buildJsonObject { put("ok", JsonPrimitive(true)) }
        val parsedLines = res.stdout.lines()
            .map { it.trim() }
            .filter { it.startsWith("{") }
            .mapNotNull { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        val matched = if (expectedId != null) {
            parsedLines.lastOrNull { (it["id"] as? JsonPrimitive)?.contentOrNull == expectedId }
        } else null
        matched
            ?: parsedLines.lastOrNull {
                (it.containsKey("result") || it.containsKey("error")) &&
                    (method == "initialize" || (it["id"] as? JsonPrimitive)?.contentOrNull != "0")
            }
            ?: error("Stdio MCP returned no matching JSON-RPC response. stderr=${res.stderr.take(400)}")
    }

    fun decodeTools(raw: String): List<McpToolInfo> =
        runCatching { json.decodeFromString<List<McpToolInfo>>(raw) }.getOrDefault(emptyList())

    companion object {
        const val MAX_TOOLS_PAGES = 30
        private const val MAX_IMAGE_BYTES = 16 * 1024 * 1024
        private val looseJson = Json { ignoreUnknownKeys = true }

        fun isSameOrigin(baseUrl: String, targetUrl: String): Boolean {
            val a = runCatching { URI(baseUrl.trim()) }.getOrNull() ?: return false
            val b = runCatching { URI(targetUrl.trim()) }.getOrNull() ?: return false
            val schemeA = a.scheme?.lowercase() ?: return false
            val schemeB = b.scheme?.lowercase() ?: return false
            val hostA = a.host?.lowercase() ?: return false
            val hostB = b.host?.lowercase() ?: return false
            val portA = if (a.port > 0) a.port else if (schemeA == "https") 443 else 80
            val portB = if (b.port > 0) b.port else if (schemeB == "https") 443 else 80
            return schemeA == schemeB && hostA == hostB && portA == portB
        }

        fun isGatewayIndicator(nameLower: String, descLower: String, totalTools: Int): Boolean {
            if (nameLower in setOf("search", "execute", "search_and_execute", "codemode", "gateway_search")) {
                return true
            }
            if (descLower.contains("codemode") || descLower.contains("code mode")) {
                return true
            }
            return totalTools in 1..25 && (nameLower.startsWith("gateway_") || nameLower.startsWith("portal_") || descLower.contains("catalog") || descLower.contains("gateway"))
        }

        fun analyzeCatalog(
            tools: List<McpToolInfo>,
            metadata: McpDiscoveryMetadata? = null
        ): McpCatalogInsight {
            val directCount = tools.size
            val isGateway = (metadata?.hasGatewayOrCodeMode == true) || tools.any {
                isGatewayIndicator(it.name.lowercase(), it.description.lowercase(), directCount)
            }
            val summary = when {
                directCount == 0 -> "tools: 0 (run connection check or verify credentials)"
                isGateway && directCount <= 25 ->
                    "direct facades: $directCount (gateway / Code Mode catalog)"
                else ->
                    "tools: $directCount"
            }
            return McpCatalogInsight(
                directToolCount = directCount,
                isGatewayOrCodeMode = isGateway,
                resourceCount = metadata?.resourceCount ?: 0,
                promptCount = metadata?.promptCount ?: 0,
                summaryLine = summary
            )
        }

        fun sanitizeToolSegment(s: String): String =
            s.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "srv" }.take(20)

        fun shouldReinitializeHttpSession(
            method: String,
            hasStoredSessionId: Boolean,
            response: Result<JsonObject>
        ): Boolean {
            if (method == "initialize" || method == "notifications/initialized") return false
            val errMsg = response.exceptionOrNull()?.message.orEmpty()
            val root = response.getOrNull()
            val bodyErr = when {
                root == null -> ""
                root.containsKey("error") -> root["error"].toString()
                ((root["result"] as? JsonObject)?.get("isError") as? JsonPrimitive)?.contentOrNull == "true" ->
                    root["result"].toString()
                else -> ""
            }
            val combined = "$errMsg\n$bodyErr"
            if (combined.contains("session_unavailable", ignoreCase = true) ||
                combined.contains("MCP session unavailable", ignoreCase = true) ||
                combined.contains("mcp-session-id", ignoreCase = true) ||
                combined.contains("initialize first", ignoreCase = true) ||
                combined.contains("not initialized", ignoreCase = true) ||
                combined.contains("missing session", ignoreCase = true) ||
                combined.contains("invalid session", ignoreCase = true) ||
                combined.contains("unknown session", ignoreCase = true) ||
                errMsg.contains("HTTP 404") ||
                errMsg.contains("HTTP 410")
            ) {
                return true
            }
            if (!hasStoredSessionId && errMsg.contains("HTTP 400")) {
                return true
            }
            return false
        }

        fun buildExposedToolName(serverName: String, toolName: String): String =
            "mcp__${sanitizeToolSegment(serverName)}__${sanitizeToolSegment(toolName)}"

        fun resolveEndpointUrl(baseSseUrl: String, endpointData: String): String {
            val raw = endpointData.trim()
            if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
                return raw
            }
            return runCatching { URI(baseSseUrl.trim()).resolve(raw).toString() }
                .getOrElse { "${baseSseUrl.trimEnd('/')}/${raw.trimStart('/')}" }
        }

        fun parseJsonOrSseResponse(raw: String, contentType: String = ""): JsonObject {
            val trimmed = raw.trim()
            if (trimmed.startsWith("{")) {
                return looseJson.parseToJsonElement(trimmed).jsonObject
            }
            if (contentType.contains("event-stream") || trimmed.contains("data:")) {
                val candidates = mutableListOf<JsonObject>()
                val buf = StringBuilder()
                for (line in trimmed.lines()) {
                    if (line.isBlank()) {
                        val s = buf.toString().trim()
                        buf.clear()
                        if (s.startsWith("{")) {
                            runCatching {
                                candidates += looseJson.parseToJsonElement(s).jsonObject
                            }
                        }
                    } else if (line.startsWith("data:")) {
                        if (buf.isNotEmpty()) buf.append('\n')
                        buf.append(line.removePrefix("data:").trimStart())
                    }
                }
                val rem = buf.toString().trim()
                if (rem.startsWith("{")) {
                    runCatching {
                        candidates += looseJson.parseToJsonElement(rem).jsonObject
                    }
                }
                return candidates.lastOrNull { it.containsKey("result") || it.containsKey("error") }
                    ?: candidates.lastOrNull()
                    ?: error("MCP SSE stream contained no JSON-RPC response")
            }
            error("Unexpected MCP response: ${trimmed.take(200)}")
        }
    }
}
