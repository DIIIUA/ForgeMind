package com.forgemind.app.agent.team

import com.forgemind.app.data.model.ProviderConfig
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class AgentTeamTask(val role: String, val task: String, val context: String = "",
    val profileId: String? = null, val providerId: String? = null, val modelId: String? = null,
    val mode: String = "review")

enum class AgentTeamOutcome { RUNNING, COMPLETED, OUTPUT_LIMIT, BUDGET_LIMIT, INCOMPLETE, FAILED, STOPPED, TIMED_OUT, SKIPPED, DELETED, SUPERSEDED }

/** Application-owned links and status only. Credentials and task text are never stored here. */
@Serializable
data class AgentTeamRecord(
    val version: Int = 1,
    val groupId: String,
    val parentSessionId: String,
    val parentMessageId: String,
    val parentRunId: String,
    val childSessionId: String,
    val answerMessageId: String,
    val role: String,
    val profileId: String? = null,
    val providerId: String,
    val modelId: String,
    val createdAt: Long,
    val status: String = AgentTeamOutcome.RUNNING.name,
    val error: String? = null,
    val finishReason: String? = null,
    val mode: String = "review",
    val workerRunId: String = ""
)

data class AgentTeamTranscript(val text: String = "", val thinking: String = "",
    val promptTokens: Int = 0, val completionTokens: Int = 0, val finishReason: String? = null,
    val toolCardsJson:String="[]")
data class AgentTeamChild(val record: AgentTeamRecord,val workspaceEnv: String?=null,val workspacePath: String?=null)
data class AgentTeamResult(val role: String, val childSessionId: String?, val status: AgentTeamOutcome,
    val transcript: AgentTeamTranscript = AgentTeamTranscript(), val error: String? = null, val persisted: Boolean = false)
data class AgentTeamCall(val record: AgentTeamRecord, val folderTitle: String, val config: ProviderConfig,
    val systemPrompt: String, val userPrompt: String, val chatInstructions: String = "",
    val resumeFromAnswerId: String? = null, val groupRevision: Long? = null,
    val sharedRows: List<com.forgemind.app.data.db.ChatMessageEntity> = emptyList(),
    val sharedThroughMessageId: String? = null)

interface AgentTeamStore {
    suspend fun create(call: AgentTeamCall): AgentTeamChild
    suspend fun checkpoint(child: AgentTeamChild, transcript: AgentTeamTranscript)
    suspend fun finish(child: AgentTeamChild, status: AgentTeamOutcome, transcript: AgentTeamTranscript, error: String?)
}

class AgentTeamChatDeleted : IllegalStateException("The child chat was deleted by its owner")
class AgentTeamSuperseded : IllegalStateException("The owner changed this worker run, model, profile, workspace or active branch")
class AgentTeamWorkerFailure(message: String) : IllegalStateException(message)

object AgentTeamPolicy {
    const val RECORD_TOOL = "agent_team_record"
    const val MAX_BATCH = 4
    const val MAX_INPUT_CHARS = 96_000
    val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    fun newId(): String = UUID.randomUUID().toString()
    fun metadataId(child: String) = "agent-team-meta:$child"
    fun folderId(group: String) = "agent-team:$group"
    fun runId(child: String) = "agent-team-run:$child"
    fun runId(record: AgentTeamRecord) = record.workerRunId.ifBlank { runId(record.childSessionId) }
    fun errorDetail(message: String, credentials: List<String>): String = credentials.filter { it.isNotBlank() }
        .sortedByDescending { it.length }.fold(message) { text,key -> text.replace(key,"[redacted]") }
    fun errorDetail(message: String,config: ProviderConfig): String {
        val headers=runCatching {
            (Json.parseToJsonElement(config.customHeadersJson) as? kotlinx.serialization.json.JsonObject)?.values
                ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty()
        }.getOrDefault(emptyList())
        val secrets=(config.parsedKeys()+headers+com.forgemind.app.llm.ProviderProxyPolicy.sensitiveValues(config.proxy)).filter { it.isNotBlank() }.flatMap { listOf(it,java.net.URLEncoder.encode(it,"UTF-8")) }
        return errorDetail(message,secrets)
    }

    fun validate(tasks: List<AgentTeamTask>) {
        require(tasks.size in 1..MAX_BATCH) { "Provide 1..4 explicit review/compare/drafting tasks" }
        tasks.forEach {
            require(it.mode in setOf("review","agent")) { "mode: review | agent" }
            require(it.role.isNotBlank() && it.role.length <= 120) { "role: 1..120 characters" }
            require(it.task.isNotBlank()) { "task is required" }
            require(it.task.length.toLong() + it.context.length <= MAX_INPUT_CHARS) {
                "Task and explicit context exceed 96000 characters; split them without discarding originals"
            }
        }
    }

    fun validLink(record: AgentTeamRecord, rowId: String, rowSession: String, rowParent: String?): Boolean =
        record.version == 1 && rowId == metadataId(record.childSessionId) && record.childSessionId == rowSession &&
            record.parentSessionId == rowParent && record.parentSessionId.isNotBlank() &&
            record.childSessionId != record.parentSessionId && record.parentMessageId.isNotBlank() &&
            record.parentRunId.isNotBlank() && record.answerMessageId.isNotBlank() && record.groupId.isNotBlank()

    /** UTF-16 boundaries match chat_read_session; pagination never modifies the stored originals. */
    fun page(text: String, offset: Int, limit: Int): Pair<Int, String> {
        require(offset in 0..text.length) { "offset_char is outside the original text" }
        var start = offset
        if (start > 0 && start < text.length && text[start].isLowSurrogate() && text[start-1].isHighSurrogate()) start--
        var end = (start.toLong() + limit.coerceIn(2,16000)).coerceAtMost(text.length.toLong()).toInt()
        if (end < text.length && text[end-1].isHighSurrogate() && text[end].isLowSurrogate()) end--
        return start to text.substring(start,end)
    }
}

/** One budget shared by all native calls and Code Mode scripts of the same parent run. */
class AgentTeamRunBudget {
    private val lock = Any()
    private var claimed = 0
    private var active = 0
    private var modelTurns = 0
    private var toolCalls = 0
    private val changed = MutableStateFlow(0L)
    val used: Int get() = synchronized(lock) { claimed }
    val modelTurnsUsed: Int get() = synchronized(lock) { modelTurns }
    val toolCallsUsed: Int get() = synchronized(lock) { toolCalls }
    fun claimModelTurn(maximum: Int): Boolean = synchronized(lock) {
        if(modelTurns>=maximum.coerceIn(1,400)) false else { modelTurns++;true }
    }
    fun claimToolCall(maximum: Int): Boolean = synchronized(lock) {
        if(toolCalls>=maximum.coerceIn(1,1000)) false else { toolCalls++;true }
    }
    fun claim(count: Int, maximum: Int) = synchronized(lock) {
        require(count in 1..AgentTeamPolicy.MAX_BATCH)
        check(claimed.toLong() + count <= maximum.coerceIn(1,16)) {
            "Subagent budget for this parent run is exhausted; no new model requests were started"
        }
        claimed += count
    }
    suspend fun <T> withSlot(maximum: () -> Int, mayStart: () -> Boolean, block: suspend () -> T): T? {
        while (true) {
            val revision = changed.value
            if (!mayStart()) return null
            val admitted = synchronized(lock) {
                if (active < maximum().coerceIn(1,4)) { active++; true } else false
            }
            if (admitted) try { return if (mayStart()) block() else null }
            finally { synchronized(lock) { active--; changed.value++ } }
            changed.first { it != revision }
        }
    }
}

object AgentTeamRecordSql {
    const val PAGE = "SELECT id, sessionId FROM chat_messages WHERE role = 'SYSTEM' AND toolName = 'agent_team_record' AND toolCallId = ? ORDER BY createdAt DESC, id DESC LIMIT ? OFFSET ?"
}
