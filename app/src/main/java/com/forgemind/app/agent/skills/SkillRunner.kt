package com.forgemind.app.agent.skills

import com.forgemind.app.agent.ToolRunOutput
import com.forgemind.app.agent.codemode.*
import com.forgemind.app.data.skills.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.serialization.json.*
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Host-side guard remains active after an approval UI edits arguments and through every inner call. */
class SkillExecutionContext(val snapshot: SkillRecord,private val repository: SkillRepository): AbstractCoroutineContextElement(Key) {
    companion object Key: CoroutineContext.Key<SkillExecutionContext>
    suspend fun check(tool: String,argsJson: String) {
        repository.requireCurrent(snapshot)
        check(tool !in SkillPolicy.deniedTools) { "Nested runners and permission wrappers are not skill capabilities" }
        val granted=snapshot.granted.filter { it.tool==tool }
        check(granted.isNotEmpty()) { "Tool is outside this skill capability grant" }
        if(tool=="mcp_call_tool") {
            val args=Json.parseToJsonElement(argsJson).jsonObject
            val server=args["server"]?.jsonPrimitive?.content
            val command=args["tool_name"]?.jsonPrimitive?.content
            check(granted.any { it.serverId==server && it.serverTool==command }) { "MCP target is outside this skill grant" }
        }
    }
}
class SkillRunner(private val repository: SkillRepository,private val runtime: ()->CodeModeJsRuntime) {
    suspend fun run(id: String,digest: String,input: JsonElement,invoke: CodeModeInnerToolInvoker): ToolRunOutput {
        check(currentCoroutineContext()[SkillExecutionContext]==null) { "Nested skill execution is disabled" }
        val record=repository.read(id)
        check(record.approved && record.digest==digest && record.bundle.script.isNotBlank()) { "Review and enable this exact skill revision in Settings first" }
        require(input.toString().length<=96000) { "Skill input is too large" }
        val guard=SkillExecutionContext(record,repository)
        val attachments=java.util.Collections.synchronizedList(mutableListOf<com.forgemind.app.data.model.ChatAttachment>())
        return coroutineScope {
            val output=async(guard) {
                val result=runtime().execute("const input="+input.toString()+";\n"+record.bundle.script,
                    emptyMap(),120000L,40,CodeModeHostDispatcher { target,args ->
                        try {
                            val name: String;val arguments: String
                            when {
                                target.startsWith("tool:") -> { name=target.removePrefix("tool:");arguments=args }
                                target.startsWith("mcp_call:") -> {
                                    val parts=target.removePrefix("mcp_call:").split(':',limit=2);require(parts.size==2)
                                    name="mcp_call_tool";arguments=buildJsonObject { put("server",parts[0]);put("tool_name",parts[1]);put("arguments_json",args) }.toString()
                                }
                                else -> error("Only granted native tools and exact MCP calls are available to skills")
                            }
                            guard.check(name,arguments)
                            val result=invoke.invoke(name,arguments)
                            attachments.addAll(result.outgoingAttachments)
                            CodeModeDispatchResult.fromToolOutput(result)
                        } catch(cancelled: CancellationException) { throw cancelled }
                        catch(_: Exception) { CodeModeDispatchResult(false,"Skill capability, target or current revision rejected the call",true) }
                    })
                repository.requireCurrent(record)
                val text=buildJsonObject {
                    put("skill_id",id);put("digest",digest);put("ok",result.ok)
                    put("value_text",result.valueJson?.let(::JsonPrimitive) ?: JsonNull)
                    put("output_json",result.valueJson?.let { runCatching { Json.parseToJsonElement(it) }.getOrElse { _ -> JsonPrimitive(it) } } ?: JsonNull)
                    put("error",result.errorMessage?.let(::JsonPrimitive) ?: JsonNull)
                    put("logs",JsonArray(result.logs.map(::JsonPrimitive)))
                    put("calls",JsonArray(result.trace.map { call -> buildJsonObject { put("index",call.index);put("target",call.target);put("ok",call.ok);put("duration_ms",call.durationMs) } }))
                }.toString()
                ToolRunOutput(text,isError=!result.ok,outgoingAttachments=attachments.toList())
            }
            val monitor=launch {
                repository.records.collect { records ->
                    val current=records.singleOrNull { it.id==record.id }
                    if(current?.approved!=true || current.digest!=record.digest || current.revision!=record.revision || current.granted!=record.granted)
                        output.cancel(CancellationException("Skill approval revoked or content changed"))
                }
            }
            try { output.await() } finally { monitor.cancelAndJoin() }
        }
    }
}
