package com.forgemind.app.agent.team

import com.forgemind.app.agent.ToolRunOutput
import com.forgemind.app.data.db.ChatMessageEntity
import com.forgemind.app.data.model.*
import com.forgemind.app.llm.LlmToolSpec
import com.forgemind.app.llm.LlmWireMessage
import com.forgemind.app.llm.LlmHttpFactory
import com.forgemind.app.agent.AgentEngine
import com.forgemind.app.agent.TextToolProtocol
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

data class AgentTeamTools(val offered: List<LlmToolSpec>, val knownNames: Set<String>)
data class AgentTeamToolExecution(val call: ToolCallInfo,val output: ToolRunOutput)

/** Distinguish a cancelled approval from a command whose external outcome may be unknown. */
class AgentTeamDispatchContext(private val started: () -> Unit): AbstractCoroutineContextElement(Key) {
    companion object Key: CoroutineContext.Key<AgentTeamDispatchContext>
    fun markStarted()=started()
}

/** The application supplies its existing permission-aware dispatcher, not a second shell/permission API. */
interface AgentTeamToolRuntime {
    fun settings(): AgentSettings
    suspend fun tools(call: AgentTeamCall): AgentTeamTools
    suspend fun systemPrompt(call: AgentTeamCall,tools: AgentTeamTools): String
    suspend fun request(call: AgentTeamCall,child: AgentTeamChild,tools: AgentTeamTools,
        history: suspend () -> List<ChatMessageEntity>): List<LlmWireMessage> {
        val rows=history().map { row ->
            val xml=runCatching { LlmHttpFactory.json.decodeFromString<List<ToolCallInfo>>(row.toolCallsJson).any { it.viaTextFallback } }.getOrDefault(false)
            if(row.role=="ASSISTANT" && xml) row.copy(content=TextToolProtocol.parse(row.content,tools.knownNames).cleanedText) else row
        }
        return AgentEngine.buildWireHistory(systemPrompt(call,tools),"",rows)
    }
    suspend fun invoke(call: AgentTeamCall,child: AgentTeamChild,tool: ToolCallInfo): AgentTeamToolExecution
}

interface AgentTeamToolStore : AgentTeamStore {
    suspend fun ensureOwned(child: AgentTeamChild)
    suspend fun history(child: AgentTeamChild): List<ChatMessageEntity>
    suspend fun prepareTools(child: AgentTeamChild,transcript: AgentTeamTranscript,calls: List<ToolCallInfo>)
    /** Commits each result before the next external command can start. */
    suspend fun saveToolResult(child: AgentTeamChild,call: ToolCallInfo,output: ToolRunOutput)
    /** A new assistant row retains every preceding response/thinking/tool result. */
    suspend fun nextAnswer(child: AgentTeamChild): AgentTeamChild
    suspend fun paused(child: AgentTeamChild,value: Boolean)
    suspend fun phase(child: AgentTeamChild,phase: com.forgemind.app.agent.tasks.TaskPhase) {}
}
