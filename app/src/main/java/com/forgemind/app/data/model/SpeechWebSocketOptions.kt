package com.forgemind.app.data.model

import kotlinx.serialization.Serializable

@Serializable enum class SpeechSocketAudio { PCM16, WAV, MP3, OGG, FLAC, AAC_ADTS }
@Serializable enum class SpeechSocketProtocol { GENERIC, INWORLD_TTS }

/** Declarative wire format, independent of the speech model. No executable scripts. */
@Serializable
data class SpeechWebSocketOptions(
    val profile: String = "custom",
    val wireProtocol: SpeechSocketProtocol = SpeechSocketProtocol.GENERIC,
    val initJson: String = "",
    val requestJson: String = """{"text":"{{text}}","voice":"{{voice}}","model":"{{model}}","language":"{{language}}","speed":"{{speed}}"}""",
    val finishJson: String = "",
    val cancelJson: String = "",
    val readyPath: String = "type",
    val readyValue: String = "",
    val donePath: String = "type",
    val doneValue: String = "done",
    val errorPath: String = "type",
    val errorValue: String = "error",
    val audioBase64Path: String = "audio",
    val audioFormat: SpeechSocketAudio = SpeechSocketAudio.PCM16,
    val sampleRate: Int = 24000,
    val sampleRatePath: String = "sample_rate",
    val channels: Int = 1,
    val closeCompletes: Boolean = false,
    val sendKeyInHeader: Boolean = true,
    val timeoutMs: Long = 150_000,
    val responseIdPath: String = ""
) {
    override fun toString() = "SpeechWebSocketOptions(profile=$profile, audio=$audioFormat, templates=redacted)"
    companion object {
        fun inworldTts() = SpeechWebSocketOptions(profile="inworld_tts",wireProtocol=SpeechSocketProtocol.INWORLD_TTS,
            audioFormat=SpeechSocketAudio.PCM16,sampleRate=24000,channels=1)
        // Public API template only; this is not a claim of live access to ElevenLabs.
        fun elevenLabs() = SpeechWebSocketOptions(
            profile = "elevenlabs", initJson = """{"text":" "}""",
            requestJson = """{"text":"{{text}} "}""", finishJson = """{"text":""}""",
            donePath = "is_final|isFinal", doneValue = "true",
            errorPath = "error", errorValue = "", audioFormat = SpeechSocketAudio.MP3,
            sampleRate = 44100, sampleRatePath = "", closeCompletes = true)
    }
}
