package com.forgemind.app.voice.realtime

import com.forgemind.app.data.model.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

sealed interface VoiceEvent {
    data object Ready : VoiceEvent
    data object Interrupted : VoiceEvent
    data object TurnEnded : VoiceEvent
    data object ResponseStarted : VoiceEvent
    data class Audio(val base64: String, val rate: Int = 24000, val itemId: String = "", val contentIndex: Int = 0) : VoiceEvent
    data class Transcript(val id: String, val user: Boolean, val text: String, val final: Boolean,
        val snapshot: Boolean = false) : VoiceEvent
    data class Tool(val id: String, val name: String, val arguments: JsonObject) : VoiceEvent
    data class CancelTools(val ids: List<String>) : VoiceEvent
    data class Failure(val code: String) : VoiceEvent
}

/** Pure wire adapter. JSON parsing and protocol tests require neither Android audio nor credentials. */
class RealtimeWire(val profile: RealtimeVoiceProfile) {
    private val gemini = profile.protocol == RealtimeVoiceProtocol.GEMINI_LIVE
    private val ga = profile.protocol in setOf(RealtimeVoiceProtocol.OPENAI_REALTIME, RealtimeVoiceProtocol.AZURE_REALTIME)
    val inputRate: Int get() = if (gemini) 16000 else 24000
    val json = Json { ignoreUnknownKeys = true }

    fun request(key: String, headers: Map<String, String> = emptyMap()): Request {
        profile.validateAddress()
        require(profile.model.isNotBlank()) { "voice_model_missing" }
        val normalized = profile.endpoint.trim().replaceFirst(Regex("^wss:"), "https:").replaceFirst(Regex("^ws:"), "http:")
        val url = normalized.toHttpUrl()
        require(url.username.isEmpty() && url.password.isEmpty() && url.fragment == null) { "voice_endpoint_credentials" }
        require(url.queryParameterNames.none { it.lowercase() in setOf("key", "api_key", "api-key", "access_token", "token") }) { "voice_endpoint_credentials" }
        require(profile.auth == RealtimeVoiceAuth.NONE || key.isNotBlank()) { "voice_key_missing" }
        val builder = url.newBuilder()
        if (!gemini && url.queryParameter("deployment") == null) builder.setQueryParameter("model", profile.model.trim())
        if (profile.auth == RealtimeVoiceAuth.GOOGLE_EPHEMERAL && url.encodedPath.endsWith(".BidiGenerateContent")) {
            builder.encodedPath(url.encodedPath + "Constrained")
        }
        when (profile.auth) {
            RealtimeVoiceAuth.GOOGLE_KEY -> builder.setQueryParameter("key", key)
            RealtimeVoiceAuth.GOOGLE_EPHEMERAL -> builder.setQueryParameter("access_token", key)
            else -> Unit
        }
        return Request.Builder().url(builder.build()).apply {
            headers.forEach { (name, value) ->
                require(name.lowercase() !in setOf("host", "connection", "upgrade", "sec-websocket-key", "sec-websocket-version"))
                header(name, value)
            }
            when (profile.auth) {
                RealtimeVoiceAuth.BEARER -> header("Authorization", "Bearer $key")
                RealtimeVoiceAuth.API_KEY_HEADER -> header("api-key", key)
                RealtimeVoiceAuth.CUSTOM_HEADER -> { require(profile.authHeader.isNotBlank()); header(profile.authHeader, key) }
                else -> Unit
            }
            if (profile.protocol == RealtimeVoiceProtocol.OPENAI_LEGACY) header("OpenAI-Beta", "realtime=v1")
        }.build()
    }

    fun setup(instructions: String): JsonObject {
        val tools = JsonArray(toolDefinitions())
        if (gemini) return obj("setup" to obj(
            "model" to str(if (profile.model.startsWith("projects/")) profile.model else "models/" + profile.model.removePrefix("models/")),
            "generationConfig" to obj("responseModalities" to strings("AUDIO"),
                "speechConfig" to obj("voiceConfig" to if (profile.voice.startsWith("voice_"))
                    obj("voice" to str(profile.voice)) else obj("prebuiltVoiceConfig" to obj("voiceName" to str(profile.voice))))),
            "inputAudioTranscription" to obj(), "outputAudioTranscription" to obj(),
            "systemInstruction" to obj("parts" to JsonArray(listOf(obj("text" to str(instructions))))),
            "tools" to JsonArray(listOf(obj("functionDeclarations" to tools)))
        ))
        val session = buildJsonObject {
            put("instructions", instructions); put("tools", tools); put("tool_choice", "auto")
            if (ga) {
                put("type", "realtime"); put("output_modalities", strings("audio"))
                put("audio", obj(
                    "input" to obj("format" to obj("type" to str("audio/pcm"), "rate" to JsonPrimitive(24000)),
                        "transcription" to obj("model" to str(profile.transcriptionModel)),
                        "turn_detection" to obj("type" to str("server_vad"))),
                    "output" to obj("format" to obj("type" to str("audio/pcm"), "rate" to JsonPrimitive(24000)), "voice" to str(profile.voice))))
            } else {
                put("voice", profile.voice)
                put("turn_detection", obj("type" to str("server_vad")))
                // Grok emits input transcripts itself; its session schema does not take an OpenAI transcription model.
                if (profile.protocol != RealtimeVoiceProtocol.GROK_VOICE) {
                    put("input_audio_format", "pcm16"); put("output_audio_format", "pcm16")
                    put("modalities", strings("text", "audio"))
                    put("input_audio_transcription", obj("model" to str(profile.transcriptionModel)))
                } else {
                    val pcm = obj("format" to obj("type" to str("audio/pcm"), "rate" to JsonPrimitive(24000)))
                    put("audio", obj("input" to pcm, "output" to pcm))
                }
            }
        }
        return obj("type" to str("session.update"), "session" to session)
    }

    fun audio(base64: String): JsonObject = if (gemini)
        obj("realtimeInput" to obj("audio" to obj("data" to str(base64), "mimeType" to str("audio/pcm;rate=$inputRate"))))
    else obj("type" to str("input_audio_buffer.append"), "audio" to str(base64))

    fun context(text: String): List<JsonObject> = if (gemini) listOf(obj("realtimeInput" to obj("text" to str(text))))
    else listOf(obj("type" to str("conversation.item.create"), "item" to obj("type" to str("message"),
        "role" to str("system"), "content" to JsonArray(listOf(obj("type" to str("input_text"), "text" to str(text)))))),
        obj("type" to str("response.create")))

    fun toolResult(id: String, name: String, result: JsonObject): List<JsonObject> = if (gemini)
        listOf(obj("toolResponse" to obj("functionResponses" to JsonArray(listOf(obj("id" to str(id), "name" to str(name), "response" to result))))))
    else listOf(obj("type" to str("conversation.item.create"), "item" to obj("type" to str("function_call_output"),
        "call_id" to str(id), "output" to str(result.toString()))), obj("type" to str("response.create")))

    fun interrupt(): List<JsonObject> = if (gemini) emptyList() else listOf(obj("type" to str("response.cancel")))
    fun truncate(itemId: String, contentIndex: Int, milliseconds: Long): List<JsonObject> =
        if (itemId.isBlank() || gemini || profile.protocol == RealtimeVoiceProtocol.GROK_VOICE) emptyList()
        else listOf(obj("type" to str("conversation.item.truncate"), "item_id" to str(itemId),
            "content_index" to JsonPrimitive(contentIndex), "audio_end_ms" to JsonPrimitive(milliseconds.coerceAtLeast(0))))

    fun clearInput(): List<JsonObject> = if (gemini) listOf(obj("realtimeInput" to obj("audioStreamEnd" to JsonPrimitive(true))))
        else listOf(obj("type" to str("input_audio_buffer.clear")))

    fun decode(raw: String): List<VoiceEvent> {
        require(raw.length <= 4 * 1024 * 1024) { "voice_frame_too_large" }
        val root = json.parseToJsonElement(raw).jsonObject
        if (root["error"] != null) {
            val code = (root["error"] as? JsonObject)?.text("code").orEmpty().ifBlank { "provider_error" }
            if (code in setOf("response_cancel_not_active", "input_audio_buffer_commit_empty")) return emptyList()
            return listOf(VoiceEvent.Failure(code))
        }
        if (gemini) return decodeGemini(root)
        fun field(name: String) = root.text(name)
        return when (field("type")) {
            "session.updated" -> listOf(VoiceEvent.Ready)
            "response.created" -> listOf(VoiceEvent.ResponseStarted)
            "input_audio_buffer.speech_started" -> listOf(VoiceEvent.Interrupted)
            "response.output_audio.delta", "response.audio.delta" -> listOf(VoiceEvent.Audio(field("delta"), itemId = field("item_id"), contentIndex = root["content_index"]?.jsonPrimitive?.intOrNull ?: 0))
            "conversation.item.input_audio_transcription.completed" -> listOf(VoiceEvent.Transcript(field("item_id"), true, field("transcript"), true, snapshot = true))
            "response.output_audio_transcript.delta", "response.audio_transcript.delta" -> listOf(VoiceEvent.Transcript(field("item_id"), false, field("delta"), false))
            "response.output_audio_transcript.done", "response.audio_transcript.done" -> listOf(VoiceEvent.Transcript(field("item_id"), false, field("transcript"), true, snapshot = true))
            "response.function_call_arguments.done" -> if (field("name").isBlank()) emptyList()
                else listOf(VoiceEvent.Tool(field("call_id"), field("name"),
                    json.parseToJsonElement(field("arguments").ifBlank { "{}" }).jsonObject))
            "response.output_item.done", "conversation.item.done" ->
                (root["item"] as? JsonObject)?.let(::toolFromItem)?.let(::listOf) ?: emptyList()
            "response.done" -> {
                val response = root["response"] as? JsonObject
                when (response?.text("status")) {
                    "failed" -> listOf(VoiceEvent.Failure("response_failed"))
                    "cancelled", "incomplete" -> listOf(VoiceEvent.TurnEnded)
                    else -> (response?.get("output") as? JsonArray).orEmpty()
                        .mapNotNull { (it as? JsonObject)?.let(::toolFromItem) } + VoiceEvent.TurnEnded
                }
            }
            "error" -> listOf(VoiceEvent.Failure("provider_error"))
            else -> emptyList()
        }
    }

    private fun toolFromItem(item: JsonObject): VoiceEvent.Tool? {
        if (item.text("type") != "function_call" || item.text("status") in setOf("incomplete", "in_progress")) return null
        return VoiceEvent.Tool(item.text("call_id"), item.text("name"),
            json.parseToJsonElement(item.text("arguments").ifBlank { "{}" }).jsonObject)
    }

    private fun decodeGemini(root: JsonObject): List<VoiceEvent> = buildList {
        if (root["setupComplete"] != null) add(VoiceEvent.Ready)
        if (root["goAway"] != null) add(VoiceEvent.Failure("session_expiring"))
        (root["toolCallCancellation"] as? JsonObject)?.get("ids")?.jsonArray?.let { ids -> add(VoiceEvent.CancelTools(ids.map { it.jsonPrimitive.content })) }
        (root["toolCall"] as? JsonObject)?.get("functionCalls")?.jsonArray?.forEach { value ->
            val call = value.jsonObject
            add(VoiceEvent.Tool(call.text("id"), call.text("name"), call["args"] as? JsonObject ?: obj()))
        }
        val content = root["serverContent"] as? JsonObject ?: return@buildList
        if (content["interrupted"]?.jsonPrimitive?.booleanOrNull == true) add(VoiceEvent.Interrupted)
        for ((key, user) in listOf("inputTranscription" to true, "outputTranscription" to false)) {
            (content[key] as? JsonObject)?.let { t ->
                add(VoiceEvent.Transcript("", user, t.text("text"), t["finished"]?.jsonPrimitive?.booleanOrNull == true))
            }
        }
        (content["modelTurn"] as? JsonObject)?.get("parts")?.jsonArray?.forEach { part ->
            val audio = part.jsonObject["inlineData"] as? JsonObject ?: return@forEach
            val mime = audio.text("mimeType")
            if (mime.startsWith("audio/pcm")) add(VoiceEvent.Audio(audio.text("data"), Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000))
        }
        val interaction = content.text("interactionStatus").ifBlank { content.text("interaction_status") }
        if (interaction == "IN_PROGRESS") add(VoiceEvent.ResponseStarted)
        if (interaction == "IDLE" || (interaction.isBlank() && content["turnComplete"]?.jsonPrimitive?.booleanOrNull == true))
            add(VoiceEvent.TurnEnded)
    }

    private fun toolDefinitions(): List<JsonObject> = listOf(
        tool("chat_agent_dispatch", "Delegate a question or task to the model in this chat. It retains the chat's tools and permissions. Returns a run ID; do not claim it has finished.", obj("task" to obj("type" to str("string"))), listOf("task")),
        tool("chat_agent_status", "Read status of the delegated model in this chat.", obj(), emptyList()),
        tool("chat_agent_cancel", "Cancel the active task in this chat by its run ID only when the user asks. Read the run ID from chat_agent_status.", obj("run_id" to obj("type" to str("string"))), listOf("run_id"))
    )
    private fun tool(name: String, description: String, properties: JsonObject, required: List<String>): JsonObject = buildJsonObject {
        if (!gemini) put("type", "function")
        if (gemini && profile.model.contains("extended-thinking", ignoreCase = true)) put("behavior", "NON_BLOCKING")
        put("name", name); put("description", description)
        put("parameters", obj("type" to str("object"), "properties" to properties, "required" to JsonArray(required.map(::str))))
    }
    companion object {
        fun str(value: String) = JsonPrimitive(value)
        fun strings(vararg value: String) = JsonArray(value.map(::str))
        fun obj(vararg fields: Pair<String, JsonElement>) = JsonObject(mapOf(*fields))
        fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    }
}
