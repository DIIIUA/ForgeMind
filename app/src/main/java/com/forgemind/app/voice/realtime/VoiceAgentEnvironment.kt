package com.forgemind.app.voice.realtime

import kotlinx.serialization.json.*

/** Same capabilities on every wire dialect; never resolves ownership from the foreground UI. */
object VoiceAgentEnvironment {
    val readTools = setOf("chat_read_session", "chat_search_history", "voice_read_conversation", "chat_read_instructions", "chat_observe", "chat_list_sessions")
    val tools = readTools + setOf("chat_agent_dispatch", "chat_agent_status", "chat_agent_cancel", "chat_agent_message", "app_tool_catalog", "app_tool_start", "app_tool_result", "app_tool_cancel")
    fun targetSession(sessionId: String, args: JsonObject): String {
        val ids = listOf("session_id", "chat_id").mapNotNull { key ->
            (args[key] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)?.let { if(it == "current") sessionId else it }
        }.distinct()
        require(ids.size <= 1) { "ambiguous_chat_target" }
        return ids.firstOrNull() ?: sessionId
    }
    fun scopedArguments(sessionId: String, name: String, args: JsonObject, allowOtherChats: Boolean = false): JsonObject {
        require(sessionId.isNotBlank() && name in readTools)
        val target = targetSession(sessionId,args)
        if(allowOtherChats && name != "voice_read_conversation") {
            require((args["scope"] as? JsonPrimitive)?.contentOrNull.orEmpty() in setOf("", "current", "chat", "folder", "all")) { "voice_chat_scope" }
            return JsonObject((args - "chat_id") + ("session_id" to JsonPrimitive(target)))
        }
        for (key in listOf("session_id", "chat_id", "folder_id")) {
            val target = (args[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
            require(target.isBlank() || key != "folder_id" && target in setOf(sessionId, "current")) { "voice_chat_scope" }
        }
        require((args["scope"] as? JsonPrimitive)?.contentOrNull.orEmpty() in setOf("", "current", "chat")) { "voice_chat_scope" }
        return JsonObject(args + ("session_id" to JsonPrimitive(sessionId)) +
            if (name == "chat_search_history") mapOf("scope" to JsonPrimitive("current")) else emptyMap())
    }
}

/** Latest lifecycle state per chat, shared by ordinary and voice-delegated primary model runs. */
data class VoiceChatRun(val sessionId: String, val runId: String, val status: String,
    val messageId: String? = null, val updatedAt: Long = System.currentTimeMillis(),
    val undeliveredMessages: List<String> = emptyList()) {
    fun notification(): JsonObject = buildJsonObject {
        put("session_id", sessionId); put("run_id", runId); put("status", status); put("updated_at", updatedAt)
        messageId?.let { put("result_message_id", it) }
        if(undeliveredMessages.isNotEmpty()) put("undelivered_clarification_ids", JsonArray(undeliveredMessages.map(::JsonPrimitive)))
        put("usage", "Read the original result with chat_read_session(message_id=result_message_id). Use field=attachments or tool_cards for generated files and tool results. Status is app state, not a user request.")
    }
}
