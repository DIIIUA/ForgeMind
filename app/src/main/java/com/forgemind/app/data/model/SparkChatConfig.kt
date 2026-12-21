package com.forgemind.app.data.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.forgemind.app.data.db.ChatSessionEntity

@Serializable enum class ChatDialogueMode(val id: String) { CHAT("chat"), SPARK("spark") }

fun ChatSessionEntity.isSparkDialogue(): Boolean = chatMode == ChatDialogueMode.SPARK.id

/** References an existing protected connection. A chat never stores a copied API key or endpoint credentials. */
@Serializable
data class SparkChatConfig(val speechConnectionId: String = "", val voice: String = "",
    val context: RealtimeContextSettings? = null) {
    fun encode(): String = json.encodeToString(this)
    fun resolve(settings: VoiceSettings, model: String): VoiceSettings? {
        val connection = settings.speechConnections.firstOrNull {
            it.id == speechConnectionId && it.kind == SpeechConnectionKind.REALTIME
        } ?: return null
        if(connection.realtime == null || runCatching { connection.realtime.validateAddress() }.isFailure) return null
        val projected = SpeechConnections.apply(settings, connection, SpeechConnectionCredentials())
        val profile = projected.realtimeProfile()
        val resolved=profile.copy(model=model.ifBlank {profile.model},voice=voice.ifBlank {profile.voice},context=context ?: profile.context)
        if(runCatching {resolved.validateAddress()}.isFailure) return null
        return projected.copy(handsFreeBackend = HandsFreeBackend.REALTIME).withRealtimeProfile(resolved)
    }
    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        fun decode(value: String): SparkChatConfig = runCatching { json.decodeFromString<SparkChatConfig>(value) }.getOrDefault(SparkChatConfig())
    }
}
