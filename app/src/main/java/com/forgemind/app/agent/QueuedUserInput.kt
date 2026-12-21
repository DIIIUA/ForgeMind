package com.forgemind.app.agent

import com.forgemind.app.data.model.ChatAttachment
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.*
import java.util.UUID

/** When a message typed while the agent is busy reaches the model. */
enum class QueuedInputMode {
    /** Sent as a new turn once the current run finishes («Дослать»). */
    AFTER_RUN,

    /** Handed to the running agent at its next step, without stopping it («Сейчас»). */
    NEXT_STEP
}

/** A message the user sent while the agent was working. Kept in memory until it is delivered. */
data class QueuedUserInput(
    val id: String = UUID.randomUUID().toString(),
    val sessionId: String,
    val text: String,
    val attachments: List<ChatAttachment> = emptyList(),
    val mode: QueuedInputMode = QueuedInputMode.AFTER_RUN,
    val createdAt: Long = System.currentTimeMillis(),
    val voiceSource: com.forgemind.app.voice.realtime.VoiceParticipant? = null,
    val voiceRunId: String? = null
) {
    /** Voice clarifications share delivery machinery, never human authorship or composer controls. */
    val isHumanAuthored: Boolean get() = voiceSource == null && voiceRunId == null

    fun recoveryRecord(): JsonObject = buildJsonObject {
        put("id",id); put("session_id",sessionId); put("text",text)
        put("mode",mode.name); put("created_at",createdAt)
        put("role",if(isHumanAuthored) "USER" else "ASSISTANT")
        put("attachments",Json.encodeToJsonElement(ListSerializer(ChatAttachment.serializer()),attachments))
        voiceSource?.let { source ->
            put("source","voice_participant"); put("voice_session_id",source.sessionId)
            put("provider_id",source.providerId); put("model_id",source.modelId)
        }
        voiceRunId?.let {put("voice_run_id",it)}
    }
}
