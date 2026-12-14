package com.forgemind.app.data.model

import kotlinx.serialization.Serializable

@Serializable enum class HandsFreeBackend { STANDARD, REALTIME }
@Serializable enum class RealtimeVoiceProvider { OPENAI, GEMINI, GROK, CUSTOM }
@Serializable enum class RealtimeVoiceProtocol {
    OPENAI_REALTIME, OPENAI_LEGACY, AZURE_REALTIME, GEMINI_LIVE, GROK_VOICE
}
@Serializable enum class RealtimeVoiceAuth { BEARER, API_KEY_HEADER, GOOGLE_KEY, GOOGLE_EPHEMERAL, CUSTOM_HEADER, NONE }

/** Only addresses and public preferences. Credentials live in the existing protected connection. */
@Serializable
data class RealtimeVoiceProfile(
    val protocol: RealtimeVoiceProtocol = RealtimeVoiceProtocol.OPENAI_REALTIME,
    val endpoint: String = "wss://api.openai.com/v1/realtime",
    val model: String = "gpt-realtime-2.1-mini",
    val voice: String = "marin",
    val connectionId: String = "openai",
    val auth: RealtimeVoiceAuth = RealtimeVoiceAuth.BEARER,
    val authHeader: String = "api-key",
    val transcriptionModel: String = "gpt-transcribe",
    val modelsCatalogUrl: String = "",
    val voicesCatalogUrl: String = ""
) {
    /** Reject credential-bearing URLs before preferences or a backup can retain them as plain text. */
    fun validateAddress() {
        listOf(modelsCatalogUrl, voicesCatalogUrl).filter { it.isNotBlank() }.forEach {
            copy(endpoint = it, modelsCatalogUrl = "", voicesCatalogUrl = "").validateAddress()
            require(java.net.URI(it.trim()).scheme?.lowercase() in setOf("http", "https")) { "voice_endpoint_invalid" }
        }
        if (endpoint.isBlank()) return
        val uri = try { java.net.URI(endpoint.trim()) } catch (_: Exception) { error("voice_endpoint_invalid") }
        require(uri.scheme?.lowercase() in setOf("ws", "wss", "http", "https") && !uri.host.isNullOrBlank()) { "voice_endpoint_invalid" }
        require(uri.port == -1 || uri.port in 1..65535) { "voice_endpoint_invalid" }
        require(uri.rawUserInfo == null && uri.rawFragment == null) { "voice_endpoint_credentials" }
        val sensitive = setOf("key", "api_key", "api-key", "access_token", "token", "auth", "authorization",
            "secret", "client_secret", "password", "signature", "sig", "x-goog-signature")
        val names = try { uri.rawQuery.orEmpty().split('&').map { java.net.URLDecoder.decode(it.substringBefore('='), "UTF-8").lowercase() } }
            catch (_: Exception) { error("voice_endpoint_invalid") }
        require(names.none { it in sensitive }) { "voice_endpoint_credentials" }
    }
}

fun VoiceSettings.realtimeProfile(): RealtimeVoiceProfile = when (realtimeProvider) {
    RealtimeVoiceProvider.OPENAI -> realtimeOpenAi
    RealtimeVoiceProvider.GEMINI -> realtimeGemini
    RealtimeVoiceProvider.GROK -> realtimeGrok
    RealtimeVoiceProvider.CUSTOM -> realtimeCustom
}

fun VoiceSettings.withRealtimeProfile(profile: RealtimeVoiceProfile): VoiceSettings = when (realtimeProvider) {
    RealtimeVoiceProvider.OPENAI -> copy(realtimeOpenAi = profile)
    RealtimeVoiceProvider.GEMINI -> copy(realtimeGemini = profile)
    RealtimeVoiceProvider.GROK -> copy(realtimeGrok = profile)
    RealtimeVoiceProvider.CUSTOM -> copy(realtimeCustom = profile)
}
