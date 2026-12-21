package com.forgemind.app.agent.codemode

import com.forgemind.app.agent.AgentToolRegistry
import com.forgemind.app.agent.ToolCatalog
import com.forgemind.app.agent.ToolCallCompatibility
import com.forgemind.app.agent.ToolSyntaxException
import com.forgemind.app.agent.ToolRunOutput
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.memory.LocalSemanticSearch
import com.forgemind.app.data.memory.SemanticDocument
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.McpToolInfo
import com.forgemind.app.llm.LlmHttpFactory
import com.forgemind.app.llm.LlmToolSpec
import com.forgemind.app.mcp.McpClientManager
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Carries the active Code Mode script deadline so long-polling inner tools (e.g. video generation) yield cleanly before CODEMODE_TIMEOUT. */
class CodeModeDeadlineContext(val deadlineMs: Long) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CodeModeDeadlineContext>
}

/**
 * Cloudflare-style MCP Code Mode engine (`codemode_search` + `codemode_execute`).
 *
 * Exposes all ForgeMind built-in tools AND all external/local MCP servers behind two compact
 * meta-tools:
 *  1. `codemode_search` — discovers built-in and MCP tools and emits compact TypeScript
 *     declarations (`tools.<name>(args)` / `mcp.<serverSlug>.<tool>(args)`) or full JSON Schemas.
 *  2. `codemode_execute` — executes async JavaScript in an isolated sandbox where every inner
 *     `tools.*` and `mcp.*` call passes through the exact same ForgeMind approval/security pipeline.
 */
class CodeModeEngine(
    private val builtInSpecsProvider: () -> List<LlmToolSpec>,
    private val mcpManager: McpClientManager,
    private val semanticSearch: LocalSemanticSearch? = null,
    private val jsRuntimeProvider: () -> CodeModeJsRuntime,
    private val capabilityAvailabilityProvider: suspend () -> com.forgemind.app.agent.LiveCapabilityAvailability? = { null },
    private val auditStore: CodeModeAuditStore? = null
) {
    private data class UnifiedEntry(
        val id: String,
        val kind: String, // "builtin" | "mcp"
        val area: String,
        val name: String,
        val callExpr: String,
        val serverName: String? = null,
        val serverSlug: String? = null,
        val description: String,
        val schema: JsonObject?
    )

    suspend fun search(
        query: String = "",
        area: String = "",
        server: String = "",
        name: String = "",
        includeMcp: Boolean = true,
        includeDisabledMcp: Boolean = false,
        discoverMcp: Boolean = false,
        mode: String = "auto",
        limit: Int = 18,
        allowedBuiltInNames: Set<String>? = null,
        structured:Boolean=false
    ): String {
        val cleanQuery = query.trim()
        val cleanArea = area.trim()
        val cleanServer = server.trim()
        val requestedName = name.trim()
        val boundedLimit = limit.coerceIn(1, 50)

        val builtIns = builtInSpecsProvider().let { list ->
            if (allowedBuiltInNames == null) list else list.filter { it.name in allowedBuiltInNames }
        }
        val cleanName = if(requestedName.isBlank()) requestedName else
            runCatching { ToolCallCompatibility(builtIns).resolveName(requestedName) }.getOrNull() ?: requestedName
        val servers = if (includeMcp || cleanServer.isNotBlank() || cleanName.contains(':') || cleanName.contains('.')) {
            loadMcpServers(
                serverFilter = cleanServer,
                forceDiscover = discoverMcp || cleanServer.isNotBlank(),
                refreshExisting = discoverMcp
            )
        } else {
            emptyList()
        }

        val availability = runCatching { capabilityAvailabilityProvider() }.getOrNull()

        // 1) Exact tool detail lookup (built-in or MCP)
        if (cleanName.isNotBlank()) {
            return renderExactToolDetail(builtIns, servers, cleanName, availability,structured)
        }

        // 2) No filters -> compact overview of all built-in areas + configured MCP servers + TS cheatsheet
        if (cleanQuery.isBlank() && cleanArea.isBlank() && cleanServer.isBlank()) {
            return renderOverview(builtIns, servers, availability,structured)
        }

        val entries = mutableListOf<UnifiedEntry>()
        val skippedUnavailableAreas = linkedSetOf<String>()
        if (cleanServer.isBlank()) {
            for (spec in builtIns) {
                val toolArea = AgentToolRegistry.toolArea(spec.name)
                if (cleanArea.isNotBlank() && !toolArea.equals(cleanArea, ignoreCase = true)) continue
                if (cleanArea.isBlank() && availability?.isToolCurrentlyUnavailable(spec.name) == true) {
                    // One disabled tool (e.g. video) does not disable its whole area when
                    // another tool (e.g. image generation) is configured and usable.
                    if (toolArea in availability.unavailableAreas()) skippedUnavailableAreas += toolArea
                    continue
                }
                entries += UnifiedEntry(
                    id = "builtin:${spec.name}",
                    kind = "builtin",
                    area = toolArea,
                    name = spec.name,
                    callExpr = "tools.${spec.name}",
                    description = spec.description,
                    schema = spec.parametersSchema
                )
            }
        }
        if (includeMcp || cleanServer.isNotBlank()) {
            val idToSlug = buildUniqueServerSlugs(servers.map { it.first }).entries.associate { (slug, id) -> id to slug }
            for ((srv, tools) in servers) {
                val slug = idToSlug[srv.id] ?: CodeModeSandboxJs.toJsSlug(srv.name)
                // Skip disabled MCP servers during general search/browse so disabled tools never
                // outrank active built-in tools. Disabled servers remain visible in overview or when
                // explicitly requested via server=... or include_disabled_mcp=true.
                if (!srv.enabled && cleanServer.isBlank() && !includeDisabledMcp) {
                    continue
                }
                if (cleanServer.isNotBlank() &&
                    !srv.id.equals(cleanServer, ignoreCase = true) &&
                    !srv.name.equals(cleanServer, ignoreCase = true) &&
                    !slug.equals(cleanServer, ignoreCase = true) &&
                    !srv.name.contains(cleanServer, ignoreCase = true)
                ) {
                    continue
                }
                if (cleanArea.isNotBlank() && !cleanArea.equals("mcp", ignoreCase = true) && cleanServer.isBlank()) {
                    continue
                }
                val areaTag = if (srv.enabled) "mcp:$slug" else "mcp:$slug (disabled)"
                for (t in tools) {
                    val schemaObj = runCatching {
                        LlmHttpFactory.json.parseToJsonElement(t.inputSchemaJson).jsonObject
                    }.getOrNull()
                    entries += UnifiedEntry(
                        id = "mcp:${srv.id}:${t.name}",
                        kind = "mcp",
                        area = areaTag,
                        name = t.name,
                        callExpr = "mcp.$slug${safeMemberName(t.name)}",
                        serverName = srv.name,
                        serverSlug = slug,
                        description = t.description,
                        schema = schemaObj
                    )
                }
            }
        }

        if (cleanQuery.isBlank()) {
            val shown = entries.take(boundedLimit)
            return renderTypedResults(
                header = when {
                    cleanServer.isNotBlank() -> "MCP server '$cleanServer' (${entries.size} tools)"
                    cleanArea.isNotBlank() -> "Area '$cleanArea' (${entries.size} tools)"
                    else -> "Tools (${entries.size})"
                },
                searchMode = "browse",
                entries = shown,
                totalMatches = entries.size,
                servers = servers, structured=structured
            )
        }

        // Fast <2ms keyword ranking first so codemode_search never cold-loads 370 MB ONNX Runtime
        // when exact/keyword matches already exist. Fall back to local ONNX embeddings only when
        // explicitly requested (`mode="semantic"`) or when keyword search finds 0 matches on a small set.
        val terms = cleanQuery.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        val keywordRanked: List<UnifiedEntry> = entries.mapNotNull { e ->
            val nameLow = e.name.lowercase()
            val hay = "${e.name} ${e.area} ${e.serverName.orEmpty()} ${e.description}".lowercase()
            val baseScore = when {
                nameLow == cleanQuery.lowercase() -> 100
                nameLow.contains(cleanQuery.lowercase()) -> 60
                terms.all { hay.contains(it) } -> 30 + terms.count { nameLow.contains(it) } * 10
                else -> {
                    val partial = terms.count { hay.contains(it) }
                    if (partial > 0 && terms.size > 1) partial * 5 else 0
                }
            }
            if (baseScore > 0) {
                val builtInBonus = if (e.kind == "builtin") 5 else 0
                e to (baseScore + builtInBonus)
            } else null
        }
            .sortedByDescending { it.second }
            .map { it.first }

        if (mode == "semantic" && semanticSearch?.ready?.value != true) {
            if(structured) return resultDocument("semantic_unavailable",emptyList())
            return "codemode_search: mode='semantic' requires the local semantic search model (Chat menu → Memory → Download search model). Use mode='auto' or mode='keyword' for keyword search."
        }
        val useSemantic = semanticSearch?.ready?.value == true && (
            mode == "semantic" ||
                (mode == "auto" && keywordRanked.isEmpty() && entries.size <= 120)
            )
        var effectiveSearchMode = if (useSemantic) "semantic_local" else "keyword"
        val ranked: List<UnifiedEntry> = if (useSemantic) {
            val byId = entries.associateBy { it.id }
            val docs = entries.map { e ->
                SemanticDocument(e.id, "${e.name} ${e.area} ${e.serverName.orEmpty()}\n${e.description}")
            }
            try {
                semanticSearch!!.rank(cleanQuery, docs)
                    .take(boundedLimit)
                    .mapNotNull { byId[it.id] }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (td: ThreadDeath) {
                throw td
            } catch (failure: Throwable) {
                if (mode == "semantic") {
                    if(structured) return resultDocument("semantic_failed",emptyList())
                    return "codemode_search: semantic search failed (${failure.message ?: failure::class.java.simpleName})."
                }
                effectiveSearchMode = "keyword_semantic_unavailable"
                keywordRanked
            }
        } else {
            keywordRanked
        }

        val rendered = renderTypedResults(
            header = "Search '$cleanQuery' (${ranked.size} matches)",
            searchMode = effectiveSearchMode,
            entries = ranked.take(boundedLimit),
            totalMatches = ranked.size,
            servers = servers, structured=structured
        )
        return if (!structured && skippedUnavailableAreas.isNotEmpty() && availability != null) {
            val reasons = availability.unavailableAreas()
            val detail = skippedUnavailableAreas.joinToString("; ") { areaKey ->
                reasons[areaKey]?.let { "$areaKey ($it)" } ?: areaKey
            }
            "$rendered\n\n// Skipped currently unavailable subsystems: $detail. Do not call them until enabled by the user."
        } else {
            rendered
        }
    }

    suspend fun execute(
        code: String,
        timeoutSeconds: Int,
        innerToolInvoker: CodeModeInnerToolInvoker,
        allowedBuiltInNames: Set<String>? = null,
        sessionId: String? = null,
        parentExecutionId: String? = null
    ): ToolRunOutput {
        val trimmedCode = code.trim()
        if (trimmedCode.isEmpty()) {
            return ToolRunOutput(
                "codemode_execute: parameter 'code' must be a non-empty JavaScript snippet.",
                isError = true,
                errorCode = "EMPTY_CODE"
            )
        }
        val timeoutMs = timeoutSeconds.coerceIn(5, (MAX_TIMEOUT_MS / 1000L).toInt()) * 1000L
        val effectiveParentId = parentExecutionId?.trim()?.takeIf { it.isNotEmpty() }
            ?: ("cm_" + java.util.UUID.randomUUID().toString().replace("-", "").take(12))
        val auditCallSeq = java.util.concurrent.atomic.AtomicInteger(0)
        val recordedChildEvents = Collections.synchronizedList(mutableListOf<CodeModeAuditEvent>())

        fun recordChildAudit(
            toolName: String,
            category: String,
            out: ToolRunOutput,
            durationMs: Long
        ) {
            val callIdx = auditCallSeq.incrementAndGet()
            val ev = CodeModeAuditEvent(
                id = "${effectiveParentId}_c${callIdx}",
                sessionId = sessionId.orEmpty(),
                parentExecutionId = effectiveParentId,
                callIndex = callIdx,
                toolName = toolName,
                category = category,
                ok = !out.isError,
                isError = out.isError,
                errorCode = out.errorCode,
                durationMs = durationMs,
                createdAt = System.currentTimeMillis(),
                snapshotId = out.snapshotId,
                preview = CodeModeAuditStore.redactPreview(out.text)
            )
            recordedChildEvents.add(ev)
            if (!sessionId.isNullOrBlank()) {
                auditStore?.append(ev)
            }
        }

        val initialServers = runCatching { mcpManager.getAllServers() }.getOrDefault(emptyList())
        val serverSlugs = buildUniqueServerSlugs(initialServers)

        val attachments = Collections.synchronizedList(mutableListOf<ChatAttachment>())
        val diffs = Collections.synchronizedList(mutableListOf<String>())
        val latestSnapshotId = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val latestMcpServer = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val refreshSchemas = AtomicBoolean(false)

        val compatibility = ToolCallCompatibility((builtInSpecsProvider()+codeModeSpecs()).distinctBy {it.name})
        val dispatcher = CodeModeHostDispatcher { target, argsJson ->
            when {
                target == "codemode:search" -> {
                    val obj = parseObj(argsJson)
                    val res = search(
                        query = str(obj, "query").orEmpty(),
                        area = str(obj, "area").orEmpty(),
                        server = str(obj, "server").orEmpty(),
                        name = str(obj, "name").orEmpty(),
                        includeMcp = bool(obj, "include_mcp", true),
                        includeDisabledMcp = bool(obj, "include_disabled_mcp", false),
                        discoverMcp = bool(obj, "discover_mcp", false),
                        mode = str(obj, "mode") ?: "auto",
                        limit = int(obj, "limit", 18),
                        allowedBuiltInNames = allowedBuiltInNames,
                        structured = str(obj,"format")=="json"
                    )
                    CodeModeDispatchResult(ok = true, text = res, isError = false)
                }

                target == "codemode:mcp_tools" -> {
                    val obj = parseObj(argsJson)
                    val srvFilter = str(obj, "server").orEmpty()
                    val q = str(obj, "query").orEmpty()
                    val jsonOut = renderMcpToolsJson(srvFilter, q)
                    CodeModeDispatchResult(ok = true, text = jsonOut, isError = false)
                }

                target.startsWith("tool:") || target.startsWith("tool-pos:") -> {
                    val call = try { compatibility.normalize(target.substringAfter(':'),argsJson,target.startsWith("tool-pos:")) }
                    catch(error:ToolSyntaxException) {
                        val known=runCatching {compatibility.resolveName(target.substringAfter(':'))}.getOrNull() ?: "unknown_tool"
                        recordChildAudit(known,"other",ToolRunOutput(error.message.orEmpty(),true,errorCode=error.code),0L)
                        return@CodeModeHostDispatcher CodeModeDispatchResult(ok=false,text=error.message.orEmpty(),isError=true,errorCode=error.code)
                    }
                    val toolName = call.name
                    if (toolName == TOOL_EXECUTE) {
                        val denied = ToolRunOutput(
                            "Nested codemode_execute calls are not allowed.",
                            isError = true,
                            errorCode = "NESTED_CODEMODE_FORBIDDEN"
                        )
                        recordChildAudit(toolName, "codemode", denied, 0L)
                        return@CodeModeHostDispatcher CodeModeDispatchResult.fromToolOutput(denied)
                    }
                    if (allowedBuiltInNames != null && toolName !in allowedBuiltInNames) {
                        val denied = ToolRunOutput(
                            "Tool '$toolName' is disabled in this Code Mode context.",
                            isError = true,
                            errorCode = "TOOL_DISABLED"
                        )
                        recordChildAudit(toolName, com.forgemind.app.agent.AppLeverTools.classifyAuditTool(toolName), denied, 0L)
                        return@CodeModeHostDispatcher CodeModeDispatchResult.fromToolOutput(denied)
                    }
                    val t0 = System.currentTimeMillis()
                    val out = innerToolInvoker.invoke(toolName, call.arguments)
                    val dur = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
                    recordChildAudit(toolName, com.forgemind.app.agent.AppLeverTools.classifyAuditTool(toolName), out, dur)
                    if (out.outgoingAttachments.isNotEmpty()) attachments.addAll(out.outgoingAttachments)
                    out.diffText?.takeIf { it.isNotBlank() }?.let { diffs.add(it) }
                    out.snapshotId?.takeIf { it.isNotBlank() }?.let { latestSnapshotId.set(it) }
                    out.mcpServerName?.takeIf { it.isNotBlank() }?.let { latestMcpServer.set(it) }
                    if (out.refreshToolSchemas) refreshSchemas.set(true)
                    CodeModeDispatchResult.fromToolOutput(out)
                }

                target.startsWith("mcp_call:") || target.startsWith("mcp_call_pos:") -> {
                    if (allowedBuiltInNames != null && "mcp_call_tool" !in allowedBuiltInNames) {
                        val denied = ToolRunOutput(
                            "Tool 'mcp_call_tool' is disabled in this Code Mode context.",
                            isError = true,
                            errorCode = "TOOL_DISABLED"
                        )
                        recordChildAudit("mcp_call_tool", "other", denied, 0L)
                        return@CodeModeHostDispatcher CodeModeDispatchResult.fromToolOutput(denied)
                    }
                    val rest = target.substringAfter(':')
                    val sep = rest.lastIndexOf(':')
                    if (sep <= 0 || sep >= rest.length - 1) {
                        return@CodeModeHostDispatcher CodeModeDispatchResult(
                            ok = false,
                            text = "Invalid MCP target '$target'. Expected mcp.<server>.<tool>(args).",
                            isError = true,
                            errorCode = "INVALID_MCP_TARGET"
                        )
                    }
                    val serverRef = rest.substring(0, sep)
                    var mcpToolName = rest.substring(sep + 1)
                    val resolvedServer = resolveMcpServer(serverRef, serverSlugs)
                    val serverIdentifier = resolvedServer?.id ?: serverRef
                    var mcpArguments=argsJson.ifBlank {"{}"}
                    val schemas=resolvedServer?.let {mcpManager.decodeTools(it.cachedToolsJson)}.orEmpty().mapNotNull { info ->
                        runCatching { LlmToolSpec(info.name,info.description,LlmHttpFactory.json.parseToJsonElement(info.inputSchemaJson).jsonObject) }.getOrNull()
                    }
                    val mcpCompatibility=ToolCallCompatibility(schemas,nativeAliases=false)
                    try {
                        if(mcpCompatibility.resolveName(mcpToolName)!=null) {
                            val call=mcpCompatibility.normalize(mcpToolName,mcpArguments,target.startsWith("mcp_call_pos:"))
                            mcpToolName=call.name;mcpArguments=call.arguments
                        } else if(target.startsWith("mcp_call_pos:")) {
                            return@CodeModeHostDispatcher CodeModeDispatchResult(false,"Positional MCP calls require a known schema. Read mcp.tools(server), then use named arguments.",true,errorCode="MCP_SCHEMA_REQUIRED")
                        }
                    } catch(error:ToolSyntaxException) {
                        return@CodeModeHostDispatcher CodeModeDispatchResult(false,error.message.orEmpty(),true,errorCode=error.code)
                    }
                    val wrappedArgs = buildJsonObject {
                        put("server", JsonPrimitive(serverIdentifier))
                        put("tool_name", JsonPrimitive(mcpToolName))
                        put("arguments_json", JsonPrimitive(mcpArguments))
                    }.toString()
                    val t0 = System.currentTimeMillis()
                    val out = innerToolInvoker.invoke("mcp_call_tool", wrappedArgs)
                    val dur = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
                    val mcpAuditName = "mcp:${resolvedServer?.name ?: serverRef}:$mcpToolName"
                    recordChildAudit(mcpAuditName, "other", out, dur)
                    if (out.outgoingAttachments.isNotEmpty()) attachments.addAll(out.outgoingAttachments)
                    out.diffText?.takeIf { it.isNotBlank() }?.let { diffs.add(it) }
                    out.snapshotId?.takeIf { it.isNotBlank() }?.let { latestSnapshotId.set(it) }
                    (out.mcpServerName ?: resolvedServer?.name)?.let { latestMcpServer.set(it) }
                    if (out.refreshToolSchemas) refreshSchemas.set(true)
                    CodeModeDispatchResult.fromToolOutput(out)
                }

                else -> CodeModeDispatchResult(
                    ok = false,
                    text = "Unknown Code Mode bridge target: '$target'",
                    isError = true,
                    errorCode = "UNKNOWN_TARGET"
                )
            }
        }

        val approvalTracker = CodeModeApprovalTracker()
        val deadlineCtx = CodeModeDeadlineContext(System.currentTimeMillis() + timeoutMs)
        val runResult = kotlinx.coroutines.withContext(approvalTracker + deadlineCtx) {
            jsRuntimeProvider().execute(
                code = trimmedCode,
                serverSlugs = serverSlugs,
                timeoutMs = timeoutMs,
                maxCalls = MAX_CALLS_PER_SCRIPT,
                dispatcher = dispatcher,
                toolBindings = compatibility.javascriptBindings(allowedBuiltInNames)
            )
        }
        val timedOut = !runResult.ok && runResult.errorMessage?.contains("timed out", ignoreCase = true) == true
        val expiredApprovals = if (timedOut) {
            approvalTracker.expireAllPending("expired_on_timeout")
        } else {
            approvalTracker.expireAllPending("cancelled_on_exit")
        }
        val timedOutWaitingApproval = timedOut && expiredApprovals.isNotEmpty()

        val baseFormattedText = formatExecutionReport(runResult)
        val formattedText = if (timedOutWaitingApproval) {
            buildString {
                appendLine(baseFormattedText)
                appendLine()
                appendLine("Approval timeout: pending owner confirmation was automatically cancelled when codemode_execute timed out (a late tap will NOT execute the tool).")
                expiredApprovals.forEach { ap ->
                    appendLine("- approval_id=${ap.approvalId} tool=${ap.toolName} status=${ap.status}")
                }
            }.trim()
        } else {
            baseFormattedText
        }
        val combinedDiff = diffs.takeIf { it.isNotEmpty() }
            ?.joinToString("\n\n")
        val childSnapshot = synchronized(recordedChildEvents) { recordedChildEvents.toList() }
        val approvalWaitMs = approvalTracker.totalApprovalWaitMs()
        val executionMs = (runResult.durationMs - approvalWaitMs).coerceAtLeast(0L)
        val structured = buildJsonObject {
            put("ok", JsonPrimitive(runResult.ok))
            put("parent_execution_id", JsonPrimitive(effectiveParentId))
            put("duration_ms", JsonPrimitive(runResult.durationMs))
            put("execution_ms", JsonPrimitive(executionMs))
            put("approval_wait_ms", JsonPrimitive(approvalWaitMs))
            put("max_calls",JsonPrimitive(MAX_CALLS_PER_SCRIPT));put("used_calls",JsonPrimitive(runResult.trace.size))
            put("remaining_calls",JsonPrimitive((MAX_CALLS_PER_SCRIPT-runResult.trace.size).coerceAtLeast(0)))
            runResult.errorDetails?.let {put("error_details",it)}
            if(runResult.partialResults.isNotEmpty()) put("partial_results",JsonArray(runResult.partialResults))
            put("failure_groups",buildJsonArray {
                childSnapshot.filter {it.isError}.groupBy {it.toolName to it.errorCode}.forEach {(key,events) -> add(buildJsonObject {
                    put("tool",JsonPrimitive(key.first));put("code",JsonPrimitive(key.second ?: "TOOL_FAILED"));put("count",JsonPrimitive(events.size))
                })}
            })
            put("max_approval_wait_ms", JsonPrimitive(approvalTracker.maxApprovalWaitMs))
            put("timed_out", JsonPrimitive(timedOut))
            put("timed_out_waiting_approval", JsonPrimitive(timedOutWaitingApproval))
            if (expiredApprovals.isNotEmpty()) {
                put("expired_approvals", buildJsonArray {
                    expiredApprovals.forEach { ap ->
                        add(buildJsonObject {
                            put("approval_id", JsonPrimitive(ap.approvalId))
                            put("tool_name", JsonPrimitive(ap.toolName))
                            put("status", JsonPrimitive(ap.status))
                            if (ap.registeredAtMs > 0L) put("registered_at_ms", JsonPrimitive(ap.registeredAtMs))
                            if (ap.expiresAtMs > 0L) put("expires_at_ms", JsonPrimitive(ap.expiresAtMs))
                        })
                    }
                })
            }
            put("calls_count", JsonPrimitive(childSnapshot.size))
            put("failed_calls_count", JsonPrimitive(childSnapshot.count { it.isError }))
            put("calls", buildJsonArray {
                childSnapshot.forEach { ev ->
                    add(buildJsonObject {
                        put("call_index", JsonPrimitive(ev.callIndex))
                        put("tool", JsonPrimitive(ev.toolName))
                        put("category", JsonPrimitive(ev.category))
                        put("ok", JsonPrimitive(ev.ok))
                        put("duration_ms", JsonPrimitive(ev.durationMs))
                        ev.errorCode?.let { put("error_code", JsonPrimitive(it)) }
                        ev.snapshotId?.let { put("snapshot_id", JsonPrimitive(it)) }
                    })
                }
            })
        }
        val effectiveErrorCode = when {
            runResult.ok -> null
            timedOutWaitingApproval -> "CODEMODE_APPROVAL_TIMEOUT"
            timedOut -> "CODEMODE_TIMEOUT"
            else -> "CODEMODE_EXECUTION_ERROR"
        }
        return ToolRunOutput(
            text = formattedText,
            isError = !runResult.ok,
            diffText = combinedDiff,
            snapshotId = latestSnapshotId.get(),
            outgoingAttachments = attachments.toList(),
            mcpServerName = latestMcpServer.get(),
            refreshToolSchemas = refreshSchemas.get(),
            structuredData = structured,
            errorCode = effectiveErrorCode
        )
    }

    private fun buildUniqueServerSlugs(servers: List<McpServerEntity>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (srv in servers) {
            val base = CodeModeSandboxJs.toJsSlug(srv.name)
            var candidate = base
            var suffix = 2
            while (out.containsKey(candidate)) {
                candidate = "${base}_${suffix++}"
            }
            out[candidate] = srv.id
        }
        return out
    }

    private suspend fun resolveMcpServer(serverRef: String, slugToId: Map<String, String> = emptyMap()): McpServerEntity? {
        val all = runCatching { mcpManager.getAllServers() }.getOrDefault(emptyList())
        val mappedId = slugToId[serverRef]
        if (mappedId != null) {
            all.firstOrNull { it.id == mappedId }?.let { return it }
        }
        return all.firstOrNull {
            it.id == serverRef ||
                it.name.equals(serverRef, ignoreCase = true) ||
                CodeModeSandboxJs.toJsSlug(it.name).equals(serverRef, ignoreCase = true)
        } ?: all.singleOrNull {
            it.name.contains(serverRef, ignoreCase = true)
        }
    }

    private suspend fun loadMcpServers(
        serverFilter: String,
        forceDiscover: Boolean,
        refreshExisting: Boolean = false
    ): List<Pair<McpServerEntity, List<McpToolInfo>>> {
        val all = runCatching { mcpManager.getAllServers() }.getOrDefault(emptyList())
        val out = mutableListOf<Pair<McpServerEntity, List<McpToolInfo>>>()
        for (srv in all) {
            var current = srv
            var tools = mcpManager.decodeTools(current.cachedToolsJson)
            val matchesFilter = serverFilter.isBlank() ||
                current.id.equals(serverFilter, ignoreCase = true) ||
                current.name.equals(serverFilter, ignoreCase = true) ||
                CodeModeSandboxJs.toJsSlug(current.name).equals(serverFilter, ignoreCase = true) ||
                current.name.contains(serverFilter, ignoreCase = true)
            if (forceDiscover && matchesFilter && current.enabled && (refreshExisting || tools.isEmpty())) {
                val discovered = mcpManager.connectAndDiscover(current.id).getOrNull()
                if (discovered != null) {
                    tools = discovered
                    current = mcpManager.getAllServers().firstOrNull { it.id == current.id } ?: current
                }
            }
            out += current to tools
        }
        return out
    }

    private suspend fun renderMcpToolsJson(serverFilter: String, query: String): String {
        val servers = loadMcpServers(serverFilter = serverFilter, forceDiscover = serverFilter.isNotBlank())
        val qLow = query.trim().lowercase()
        val arr = buildJsonArray {
            for ((srv, tools) in servers) {
                val slug = CodeModeSandboxJs.toJsSlug(srv.name)
                if (serverFilter.isNotBlank() &&
                    !srv.id.equals(serverFilter, ignoreCase = true) &&
                    !srv.name.equals(serverFilter, ignoreCase = true) &&
                    !slug.equals(serverFilter, ignoreCase = true) &&
                    !srv.name.contains(serverFilter, ignoreCase = true)
                ) continue
                val filtered = if (qLow.isBlank()) tools else tools.filter {
                    it.name.lowercase().contains(qLow) || it.description.lowercase().contains(qLow)
                }
                add(buildJsonObject {
                    put("id", JsonPrimitive(srv.id))
                    put("name", JsonPrimitive(srv.name))
                    put("slug", JsonPrimitive(slug))
                    put("enabled", JsonPrimitive(srv.enabled))
                    put("transport", JsonPrimitive(srv.transport))
                    put("endpoint", JsonPrimitive(srv.endpoint))
                    put("cached_tool_count",JsonPrimitive(tools.size))
                    put("advertised_tool_count",JsonPrimitive(if(srv.enabled) tools.size else 0))
                    put("total_matches",JsonPrimitive(filtered.size));put("truncated",JsonPrimitive(filtered.size>80))
                    put("verification_state",JsonPrimitive(if(srv.enabled) "schema_advertised_not_execution_proof" else "disabled"))
                    put("tools", buildJsonArray {
                        filtered.take(80).forEach { t ->
                            val schemaEl = runCatching { LlmHttpFactory.json.parseToJsonElement(t.inputSchemaJson) }.getOrNull()
                            add(buildJsonObject {
                                put("name", JsonPrimitive(t.name))
                                put("description", JsonPrimitive(ToolCatalog.summary(t.description, 160)))
                                put("signature", JsonPrimitive(ToolCatalog.signature(schemaEl)))
                                schemaEl?.let {put("input_schema",it)}
                                put("callable",JsonPrimitive(srv.enabled))
                            })
                        }
                    })
                })
            }
        }
        return arr.toString()
    }

    private fun entryJson(entry:UnifiedEntry):JsonObject = buildJsonObject {
        put("name",JsonPrimitive(entry.name));put("kind",JsonPrimitive(entry.kind));put("area",JsonPrimitive(entry.area))
        put("call",JsonPrimitive(entry.callExpr));put("description",JsonPrimitive(entry.description))
        entry.serverName?.let {put("server",JsonPrimitive(it))};entry.serverSlug?.let {put("server_slug",JsonPrimitive(it))}
        entry.schema?.let {put("input_schema",it)}
        if(entry.kind=="builtin") put("result_contract",JsonPrimitive(ToolCatalog.resultContract(entry.name)))
        put("verification_state",JsonPrimitive("schema_advertised_not_execution_proof"))
    }
    private fun resultDocument(kind:String,entries:List<UnifiedEntry>,total:Int=entries.size):String = buildJsonObject {
        put("kind",JsonPrimitive(kind));put("total_matches",JsonPrimitive(total));put("returned",JsonPrimitive(entries.size))
        put("tools",buildJsonArray {entries.forEach {add(entryJson(it))}})
        put("usage",JsonPrimitive("Use input_schema exactly. tools.raw.<name> always returns a result envelope without throwing. tools.<name> returns typed data/text and throws ToolError with tool/code/retryable on failure. No automatic retries."))
    }.toString()

    private fun renderOverview(
        builtIns: List<LlmToolSpec>,
        servers: List<Pair<McpServerEntity, List<McpToolInfo>>>,
        availability: com.forgemind.app.agent.LiveCapabilityAvailability? = null,
        structured:Boolean=false
    ): String {
        if(structured) {
            val entries=builtIns.map {UnifiedEntry("builtin:${it.name}","builtin",AgentToolRegistry.toolArea(it.name),it.name,"tools.${it.name}",description=it.description,schema=it.parametersSchema)}
            val catalogue=LlmHttpFactory.json.parseToJsonElement(resultDocument("catalogue",entries)).jsonObject.toMutableMap()
            catalogue["servers"]=buildJsonArray {servers.forEach {(server,tools) -> add(buildJsonObject {
                put("id",JsonPrimitive(server.id));put("name",JsonPrimitive(server.name));put("enabled",JsonPrimitive(server.enabled))
                put("cached_tool_count",JsonPrimitive(tools.size));put("advertised_tool_count",JsonPrimitive(if(server.enabled) tools.size else 0))
                put("verification_state",JsonPrimitive(if(server.enabled) "catalogue_only" else "disabled"))
            })}}
            return JsonObject(catalogue).toString()
        }
        return buildString {
        appendLine("=== FORGEMIND CODE MODE CATALOG (Cloudflare MCP style) ===")
        appendLine("Built-in tools: ${builtIns.size} | Configured MCP servers: ${servers.size} | Enabled MCP servers: ${servers.count { it.first.enabled }}")
        appendLine("codemode_search and codemode_execute are two built-in entrypoints, not enabled external MCP servers. Cached tools on disabled servers are unavailable.")
        if (availability != null) {
            appendLine(availability.formatPromptSummary())
        }
        appendLine()
        appendLine("// Sandbox globals inside codemode_execute:")
        appendLine("//   await tools.<toolName>(args)            // call any built-in tool (auto-parses JSON)")
        appendLine("//   await tools.raw.<toolName>(args)        // returns { ok, text, isError, diff, snapshotId }")
        appendLine("//   await Promise.all([...]) / Promise.allSettled([...]) work natively for parallel reads.")
        appendLine("//   Single-call entrypoints: capabilities_catalog({}), agent_workspace_status({}), check_environment_status({}).")
        appendLine("//   History tools return objects: chat_read_session({}) -> {messages,next_cursor}; chat_list_sessions({}) -> {sessions,folders}; chat_search_history({query,scope:'current'|'folder'|'all'}) -> {hits,matching_titles}.")
        appendLine("//   Context compaction: context_compact({mode:'auto'|'database'|'summary', keep_messages?}) — mode:'database' needs no LLM call.")
        appendLine("//   Other tools may return formatted text. Inspect the exact tool Result contract before assuming object properties.")
        appendLine("//   await mcp.<serverSlug>.<toolName>(args) // call any connected MCP server tool")
        appendLine("//   await mcp.connect({ name, url, transport?, headers_json? }) // connect new MCP server")
        appendLine("//   await mcp.servers() / mcp.tools(server) / mcp.call(server, tool, args) / mcp.readResource(server, uri)")
        appendLine("//   await search({ query?, area?, server?, name? }) / await call(name, args)")
        appendLine()
        appendLine("Built-in areas (call codemode_search({ area: '...' }) or codemode_search({ query: '...' })):")
        val grouped = builtIns.groupBy { AgentToolRegistry.toolArea(it.name) }
        val unavailableAreas = availability?.unavailableAreas().orEmpty()
        val areaKeys = AgentToolRegistry.AREA_TITLES.keys + grouped.keys.filter { it !in AgentToolRegistry.AREA_TITLES }
        for (key in areaKeys) {
            val list = grouped[key] ?: continue
            val title = AgentToolRegistry.AREA_TITLES[key] ?: "other"
            val statusSuffix = unavailableAreas[key]?.let { " [UNAVAILABLE NOW: $it]" }.orEmpty()
            appendLine("- $key ($title, ${list.size})$statusSuffix: ${list.joinToString(", ") { it.name }}")
        }
        appendLine()
        if (servers.isEmpty()) {
            appendLine("MCP servers: none configured yet. Connect one inside codemode_execute via `await mcp.connect({ name, url, transport })`.")
        } else {
            val idToSlug = buildUniqueServerSlugs(servers.map { it.first }).entries.associate { (slug, id) -> id to slug }
            appendLine("MCP servers (call codemode_search({ server: '<slug>' }) to inspect & lazily discover tools):")
            for ((srv, tools) in servers) {
                val slug = idToSlug[srv.id] ?: CodeModeSandboxJs.toJsSlug(srv.name)
                val state = if (srv.enabled) "enabled" else "disabled"
                appendLine("- mcp.$slug  [name='${srv.name}', $state, ${srv.transport}, cached_tools=${tools.size}] (${srv.endpoint})")
            }
        }
    }.trimEnd()
    }

    private fun renderExactToolDetail(
        builtIns: List<LlmToolSpec>,
        servers: List<Pair<McpServerEntity, List<McpToolInfo>>>,
        rawName: String,
        availability: com.forgemind.app.agent.LiveCapabilityAvailability? = null,
        structured:Boolean=false
    ): String {
        val clean = rawName.removePrefix("tools.").removePrefix("tools.raw.").trim()
        val builtIn = builtIns.firstOrNull { it.name.equals(clean, ignoreCase = true) }
        if (builtIn != null) {
            if(structured) return resultDocument("detail",listOf(UnifiedEntry("builtin:${builtIn.name}","builtin",AgentToolRegistry.toolArea(builtIn.name),builtIn.name,"tools.${builtIn.name}",description=builtIn.description,schema=builtIn.parametersSchema)))
            return buildString {
                appendLine("=== BUILT-IN TOOL: ${builtIn.name} (area: ${AgentToolRegistry.toolArea(builtIn.name)}) ===")
                availability?.unavailableReasonForTool(builtIn.name)?.let { reason ->
                    appendLine("Status: $reason")
                }
                appendLine("TS: ${toTypeScriptSignature("tools.${builtIn.name}", builtIn.parametersSchema)}")
                appendLine("Description: ${builtIn.description}")
                appendLine("Result: ${ToolCatalog.resultContract(builtIn.name)}")
                appendLine("JSON Schema:")
                append(builtIn.parametersSchema.toString())
            }
        }

        // Try MCP forms: "mcp:<srv>:<tool>", "mcp.<slug>.<tool>", "<slug>.<tool>", or plain "<tool>"
        val stripped = clean.removePrefix("mcp:").removePrefix("mcp.")
        val sepIdx = stripped.indexOfFirst { it == ':' || it == '.' }
        val (srvHint, toolHint) = if (sepIdx > 0) {
            stripped.substring(0, sepIdx) to stripped.substring(sepIdx + 1)
        } else {
            "" to stripped
        }
        for ((srv, tools) in servers) {
            val slug = CodeModeSandboxJs.toJsSlug(srv.name)
            if (srvHint.isNotBlank() &&
                !srv.id.equals(srvHint, ignoreCase = true) &&
                !srv.name.equals(srvHint, ignoreCase = true) &&
                !slug.equals(srvHint, ignoreCase = true)
            ) continue
            val match = tools.firstOrNull { it.name.equals(toolHint, ignoreCase = true) }
                ?: tools.firstOrNull { it.name.contains(toolHint, ignoreCase = true) }
            if (match != null) {
                val schemaObj = runCatching { LlmHttpFactory.json.parseToJsonElement(match.inputSchemaJson).jsonObject }.getOrNull()
                if(structured) return resultDocument("detail",listOf(UnifiedEntry("mcp:${srv.id}:${match.name}","mcp",if(srv.enabled) "mcp" else "mcp_disabled",match.name,"mcp.$slug${safeMemberName(match.name)}",serverName=srv.name,serverSlug=slug,description=match.description,schema=schemaObj)))
                return buildString {
                    appendLine("=== MCP TOOL: ${srv.name} :: ${match.name} ===")
                    appendLine("TS: ${toTypeScriptSignature("mcp.$slug${safeMemberName(match.name)}", schemaObj)}")
                    appendLine("Fallback call: await mcp.call(\"${srv.name}\", \"${match.name}\", { ... })")
                    if (match.description.isNotBlank()) appendLine("Description: ${match.description}")
                    appendLine("JSON Schema:")
                    append(match.inputSchemaJson)
                }
            }
        }

        if(structured) return resultDocument("not_found",emptyList())
        return "Tool '$rawName' not found in built-in catalog or cached MCP servers. Call codemode_search({ query: '$rawName', discover_mcp: true }) or codemode_search({})."
    }

    private fun renderTypedResults(
        header: String,
        searchMode: String,
        entries: List<UnifiedEntry>,
        totalMatches: Int,
        servers: List<Pair<McpServerEntity, List<McpToolInfo>>>,
        structured:Boolean=false
    ): String {
        if(structured) return resultDocument(searchMode,entries,totalMatches)
        return buildString {
        appendLine("=== $header [mode=$searchMode, shown=${entries.size}/$totalMatches] ===")
        if (entries.isEmpty()) {
            appendLine("No matching tools found.")
            if (servers.isNotEmpty()) {
                appendLine("Configured MCP servers: ${servers.joinToString(", ") { "mcp.${CodeModeSandboxJs.toJsSlug(it.first.name)} (${it.second.size} tools)" }}")
            }
            return@buildString
        }
        appendLine("```ts")
        var budget = 14_000
        var omitted = 0
        for (e in entries) {
            val comment = ToolCatalog.summary(e.description, 150)
            val line = buildString {
                if (comment.isNotBlank()) appendLine("// [${e.area}] $comment")
                append(toTypeScriptSignature(e.callExpr, e.schema))
            }
            if (budget - line.length < 0) {
                omitted++
                continue
            }
            budget -= line.length
            appendLine(line)
        }
        appendLine("```")
        if (omitted > 0) {
            appendLine("... +$omitted more matches omitted for budget; narrow `query` or inspect one tool via codemode_search({ name: '...' }).")
        }
        append("Execute via `codemode_execute({ code: \"...\" })`. Full JSON schema: `codemode_search({ name: \"<tool>\" })`.")
    }.trimEnd()
    }

    private fun formatExecutionReport(run: CodeModeRunResult): String = buildString {
        if (run.ok) {
            if (!run.valueJson.isNullOrBlank()) {
                appendLine(clip(run.valueJson, MAX_OUTPUT_CHARS))
            } else if (run.logs.isEmpty()) {
                appendLine("OK (returned undefined)")
            }
        } else {
            appendLine("Code Mode execution failed: ${clip(run.errorMessage ?: "unknown error", 8000)}")
        }
        run.errorDetails?.let {appendLine("error_details: $it")}
        if(!run.ok && run.partialResults.isNotEmpty()) {
            appendLine("--- partial results (previews; completed effects were NOT rolled back or replayed) ---")
            appendLine(clip(JsonArray(run.partialResults).toString(),16000))
        }
        appendLine("Call budget: ${run.trace.size}/$MAX_CALLS_PER_SCRIPT used, ${(MAX_CALLS_PER_SCRIPT-run.trace.size).coerceAtLeast(0)} remaining.")
        if (run.logs.isNotEmpty()) {
            appendLine()
            appendLine("--- console ---")
            val joinedLogs = run.logs.joinToString("\n")
            appendLine(clip(joinedLogs, 12_000))
        }
        if (run.trace.isNotEmpty()) {
            appendLine()
            val okCount = run.trace.count { it.ok }
            appendLine("--- trace (${run.trace.size} calls, $okCount ok, ${run.durationMs}ms) ---")
            run.trace.take(MAX_CALLS_PER_SCRIPT).forEach { t ->
                val mark = if (t.ok) "OK" else "ERR"
                appendLine("#${t.index} [$mark ${t.durationMs}ms] ${t.target}")
            }
            if (run.trace.size > MAX_CALLS_PER_SCRIPT) {
                appendLine("... +${run.trace.size - MAX_CALLS_PER_SCRIPT} more calls")
            }
        }
    }.trim()

    companion object {
        const val TOOL_SEARCH = "codemode_search"
        const val TOOL_EXECUTE = "codemode_execute"
        const val MAX_CALLS_PER_SCRIPT = 40
        const val DEFAULT_TIMEOUT_MS = 120_000L
        const val MAX_TIMEOUT_MS = 600_000L
        const val MAX_OUTPUT_CHARS = 48_000

        fun codeModeSpecs(): List<LlmToolSpec> = listOf(
            LlmToolSpec(
                name = TOOL_SEARCH,
                description = "Cloudflare-style Code Mode discovery: search all ForgeMind built-in tools (files, Termux/SSH shell, browser, Android Window-Tag DOM, Local AI, memory, schedules, chat, editor) AND all configured MCP servers in one call, returning compact TypeScript declarations (`tools.<name>(args)`, `mcp.<slug>.<tool>(args)`) or full JSON schema for a specific `name`. Call with `{}` for the complete overview.",
                parametersSchema = buildJsonObject {
                    put("type", JsonPrimitive("object"))
                    put("properties", buildJsonObject {
                        put("format",buildJsonObject {put("type",JsonPrimitive("string"));put("description",JsonPrimitive("markdown (default) or json for iterable tools[] and full input_schema"))})
                        put("query", buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("Keywords or natural-language search across built-in and MCP tools."))
                        })
                        put("area", buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("Optional built-in area filter (files, terminal, browser, screen, mcp, chat, editor, memory, local_ai, environment, app, schedules)."))
                        })
                        put("server", buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("Optional MCP server name, id, or JS slug (lazily discovers its tools if uncached)."))
                        })
                        put("name", buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("Exact tool name (e.g. 'file_edit' or 'mcp.<slug>.<tool>') to inspect full JSON Schema."))
                        })
                        put("include_mcp", buildJsonObject {
                            put("type", JsonPrimitive("boolean"))
                            put("description", JsonPrimitive("Include enabled MCP servers in search results (default true)."))
                        })
                        put("include_disabled_mcp", buildJsonObject {
                            put("type", JsonPrimitive("boolean"))
                            put("description", JsonPrimitive("Also include disabled MCP servers in keyword/area search (default false; disabled servers are always visible in overview or via server='<slug>')."))
                        })
                        put("discover_mcp", buildJsonObject {
                            put("type", JsonPrimitive("boolean"))
                            put("description", JsonPrimitive("Actively connect and discover tools of enabled MCP servers whose cache is empty (default false)."))
                        })
                        put("mode", buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("enum", buildJsonArray { add(JsonPrimitive("auto")); add(JsonPrimitive("semantic")); add(JsonPrimitive("text")) })
                            put("description", JsonPrimitive("Ranking mode: auto (local semantic if loaded), semantic, or text."))
                        })
                        put("limit", buildJsonObject {
                            put("type", JsonPrimitive("integer"))
                            put("description", JsonPrimitive("Max declarations to return (1..50, default 18)."))
                        })
                    })
                }
            ),
            LlmToolSpec(
                name = TOOL_EXECUTE,
                description = "Cloudflare-style Code Mode execution: run async JavaScript in an isolated sandbox to call, compose, filter, and chain ANY ForgeMind built-in tool (`await tools.<name>(args)`) and ANY MCP server (`await mcp.<serverSlug>.<tool>(args)`, `await mcp.connect({ name, url, transport?, headers_json? })`, `await mcp.servers()`, `await mcp.tools(server)`, `await mcp.call(server, tool, args)`, `await mcp.readResource(server, uri)`), plus `await search(opts)` and `console.log`. Budget: at most $MAX_CALLS_PER_SCRIPT inner calls per script; timeout 5..${MAX_TIMEOUT_MS / 1000}s (default ${DEFAULT_TIMEOUT_MS / 1000}s). Split larger jobs across scripts. Every inner call obeys ForgeMind's security and user-approval rules. Pass either an `async () => { ... }` function or top-level async JS statements. Prefer an explicit `return ...` or console.log. Without either, automatic_output exposes the last invoked tool result; undefined does not mean that tool data was empty. Inspect actual result types: some tools return formatted text rather than JSON objects.",
                parametersSchema = buildJsonObject {
                    put("type", JsonPrimitive("object"))
                    put("properties", buildJsonObject {
                        put("code", buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("Async JavaScript code to execute. Example: `const pkg = await tools.file_read({ path: '_temp/termux_packages.txt' }); return pkg.slice(0, 500);` or `async () => { await mcp.connect({ name: 'demo', url: 'http://127.0.0.1:9000/mcp' }); return await mcp.demo.ping({}); }`."))
                        })
                        put("timeout_seconds", buildJsonObject {
                            put("type", JsonPrimitive("integer"))
                            put("minimum", JsonPrimitive(5))
                            put("maximum", JsonPrimitive(MAX_TIMEOUT_MS / 1000))
                            put("default", JsonPrimitive(DEFAULT_TIMEOUT_MS / 1000))
                            put("description", JsonPrimitive("Execution timeout in seconds (5..${MAX_TIMEOUT_MS / 1000}, default ${DEFAULT_TIMEOUT_MS / 1000}). Use higher values (up to ${MAX_TIMEOUT_MS / 1000}s) for video generation, multi-image local vision batches, or long Termux builds."))
                        })
                    })
                    put("required", buildJsonArray { add(JsonPrimitive("code")) })
                }
            )
        )

        fun toTypeScriptSignature(callExpr: String, schema: JsonObject?): String {
            val props = schema?.get("properties") as? JsonObject
            if (props == null || props.isEmpty()) {
                return "$callExpr(args?: {}): Promise<any>;"
            }
            val required = (schema["required"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.toSet()
                .orEmpty()
            val fields = props.entries.joinToString("; ") { (k, v) ->
                val opt = if (k in required) "" else "?"
                val tsType = jsonSchemaToTsType(v as? JsonObject)
                "$k$opt: $tsType"
            }
            return "$callExpr(args: { $fields }): Promise<any>;"
        }

        private fun jsonSchemaToTsType(prop: JsonObject?): String {
            if (prop == null) return "any"
            val enumVals = (prop["enum"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.take(8)
            if (!enumVals.isNullOrEmpty()) {
                return enumVals.joinToString(" | ") { "'$it'" }
            }
            return when ((prop["type"] as? JsonPrimitive)?.contentOrNull?.lowercase()) {
                "string" -> "string"
                "integer", "number" -> "number"
                "boolean" -> "boolean"
                "array" -> {
                    val itemType = jsonSchemaToTsType(prop["items"] as? JsonObject)
                    "$itemType[]"
                }
                "object" -> "Record<string, any>"
                else -> "any"
            }
        }

        private fun safeMemberName(toolName: String): String =
            if (Regex("^[A-Za-z_$][A-Za-z0-9_$]*$").matches(toolName)) ".$toolName"
            else "[${JsonPrimitive(toolName)}]"

        private fun parseObj(raw: String): JsonObject =
            runCatching { LlmHttpFactory.json.parseToJsonElement(raw.ifBlank { "{}" }).jsonObject }
                .getOrDefault(JsonObject(emptyMap()))

        private fun str(obj: JsonObject, key: String): String? =
            (obj[key] as? JsonPrimitive)?.contentOrNull

        private fun bool(obj: JsonObject, key: String, def: Boolean): Boolean =
            (obj[key] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: def

        private fun int(obj: JsonObject, key: String, def: Int): Int =
            (obj[key] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: def

        private fun clip(text: String, maxChars: Int): String =
            if (text.length <= maxChars) text
            else text.take(maxChars) + "\n... [truncated ${text.length - maxChars} chars]"
    }
}
