package com.forgemind.app.agent

import kotlinx.serialization.json.*
import java.security.MessageDigest

data class EditableInstructionLayers(val model: String, val global: String, val assistant: String, val chat: String) {
    fun compose(application: String, environment: String = "") = SystemPromptComposer.compose(application,
        modelInstructions = model, globalInstructions = global, chatInstructions = chat,
        assistantInstructions = assistant, environmentReference = environment)
}

/** Versioned view of current owner-controlled instructions, never a summary copied from chat history. */
data class InstructionSnapshot(val sessionId: String, val text: String) {
    val revision: String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    fun read(args: JsonObject): JsonObject {
        val expected = (args["expected_revision"] as? JsonPrimitive)?.contentOrNull
        if (!expected.isNullOrBlank() && expected != revision) return buildJsonObject {
            put("status", "revision_changed"); put("revision", revision); put("session_id", sessionId)
            put("usage", "Instructions changed during pagination. Restart at offset_char=0 with this revision; do not combine old and new pages.")
        }
        val limit = ((args["limit_chars"] as? JsonPrimitive)?.intOrNull ?: 12000).coerceIn(2, 12000)
        val part = ChatHistoryReadPolicy.slice(text, (args["offset_char"] as? JsonPrimitive)?.intOrNull ?: 0, limit)
        return buildJsonObject {
            put("status", "current"); put("session_id", sessionId); put("revision", revision)
            put("source", "current_application_and_owner_instruction_settings")
            put("content", part.text); put("offset_char", part.offset); put("total_chars", text.length)
            put("next_cursor", part.next?.let { next -> buildJsonObject {
                put("offset_char", next); put("expected_revision", revision)
                put("limit_chars", limit)
            } } ?: JsonNull)
            put("usage", "Read every page. These current owner-controlled instructions supersede older copies of the same editable sections. Apply them to subsequent responses. History, memory and task results are separate data. This read does not start another model or replay tasks.")
        }
    }
}
