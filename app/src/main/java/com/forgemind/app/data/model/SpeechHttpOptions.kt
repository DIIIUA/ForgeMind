package com.forgemind.app.data.model

import kotlinx.serialization.Serializable

@Serializable enum class SpeechEndpointRole { STT, TTS }
@Serializable enum class SpeechHttpProtocol { OPENAI, ELEVENLABS, AZURE, GOOGLE_CLOUD, DEEPGRAM, CUSTOM_JSON, CUSTOM_RAW }
@Serializable enum class SpeechCatalogDialect { AUTO, VENICE, GROQ, OPENAI }
@Serializable enum class SpeechHttpAuth { AUTO, NONE, BEARER, HEADER, CLOUDFLARE_ACCESS }
@Serializable enum class SpeechAudioResponse { BINARY, JSON_BASE64 }
@Serializable enum class SpeechTransport { HTTP, WEBSOCKET }

/** API shape only. Credentials continue to live in the existing protected STT/TTS secret slots. */
@Serializable
data class SpeechHttpOptions(
    val transport: SpeechTransport = SpeechTransport.HTTP,
    val webSocketPath: String = "",
    val webSocket: SpeechWebSocketOptions = SpeechWebSocketOptions(),
    val protocol: SpeechHttpProtocol = SpeechHttpProtocol.OPENAI,
    val catalogDialect: SpeechCatalogDialect = SpeechCatalogDialect.AUTO,
    val auth: SpeechHttpAuth = SpeechHttpAuth.AUTO,
    val authHeader: String = "X-API-Key",
    val authPrefix: String = "",
    val modelsPath: String = "",
    val voicesPath: String = "",
    val modelsListPath: String = "",
    val voicesListPath: String = "",
    val modelIdField: String = "",
    val voiceIdField: String = "",
    val labelField: String = "",
    val textField: String = "text",
    val audioField: String = "audio",
    val modelField: String = "model",
    val voiceField: String = "voice",
    val languageField: String = "language",
    val responseTextPath: String = "text",
    val audioResponse: SpeechAudioResponse = SpeechAudioResponse.BINARY,
    val responseAudioPath: String = "audioContent",
    // Additive connection options. Empty/zero values preserve the existing wire request.
    val maxInputChars: Int = 0,
    val streamingUrl: String = "",
    val requestExtraJson: String = "",
    val audioFormat: SpeechSocketAudio? = null,
    val pcmSampleRate: Int = 24000,
    val pcmChannels: Int = 1,
    val requestTimings: Boolean? = null,
    val timingParameter: String = "",
    val timingParameterInQuery: Boolean = true,
    val responseTimingsPath: String = ""
)
