package com.forgemind.app.voice

import com.forgemind.app.data.model.*

/** Draft factories only. Choosing a template never changes a server or persists credentials. */
enum class SpeechEndpointTemplate(val label: String, val protocol: SpeechHttpProtocol) {
    OPENAI("OpenAI", SpeechHttpProtocol.OPENAI), VENICE("Venice", SpeechHttpProtocol.OPENAI), GROQ("Groq", SpeechHttpProtocol.OPENAI),
    XTTS("XTTS", SpeechHttpProtocol.CUSTOM_JSON), XTTS_LOCAL("XTTS · Local", SpeechHttpProtocol.CUSTOM_JSON), ELEVENLABS("ElevenLabs", SpeechHttpProtocol.ELEVENLABS),
    AZURE("Azure Speech", SpeechHttpProtocol.AZURE), GOOGLE("Google Cloud Speech", SpeechHttpProtocol.GOOGLE_CLOUD),
    DEEPGRAM("Deepgram", SpeechHttpProtocol.DEEPGRAM), COMPATIBLE("OpenAI-compatible", SpeechHttpProtocol.OPENAI),
    JSON("HTTP · JSON / Base64", SpeechHttpProtocol.CUSTOM_JSON), RAW("HTTP · WAV", SpeechHttpProtocol.CUSTOM_RAW);

    fun supports(role: SpeechEndpointRole) = when (this) {
        XTTS, XTTS_LOCAL -> role == SpeechEndpointRole.TTS
        RAW -> role == SpeechEndpointRole.STT
        else -> true
    }
    fun applyTo(current: VoiceSettings, role: SpeechEndpointRole): VoiceSettings {
        require(supports(role))
        val stt = role == SpeechEndpointRole.STT
        val url = when(this) {
            OPENAI -> if(stt) "https://api.openai.com/v1/audio/transcriptions" else "https://api.openai.com/v1/audio/speech"
            GROQ -> if(stt) "https://api.groq.com/openai/v1/audio/transcriptions" else "https://api.groq.com/openai/v1/audio/speech"
            VENICE -> if(stt) "https://api.venice.ai/api/v1/audio/transcriptions" else "https://api.venice.ai/api/v1/audio/speech"
            ELEVENLABS -> if(stt) "https://api.elevenlabs.io/v1/speech-to-text" else "https://api.elevenlabs.io/v1/text-to-speech/{voice}"
            AZURE -> if(stt) "https://YOUR-REGION.stt.speech.microsoft.com/speech/recognition/conversation/cognitiveservices/v1" else "https://YOUR-REGION.tts.speech.microsoft.com/cognitiveservices/v1"
            GOOGLE -> if(stt) "https://speech.googleapis.com/v1/speech:recognize" else "https://texttospeech.googleapis.com/v1/text:synthesize"
            DEEPGRAM -> if(stt) "https://api.deepgram.com/v1/listen" else "https://api.deepgram.com/v1/speak"
            else -> ""
        }
        val model = when(this) {
            OPENAI -> if(stt) "whisper-1" else "gpt-4o-mini-tts"
            GROQ -> if(stt) "whisper-large-v3-turbo" else ""
            else -> ""
        }
        val options = SpeechHttpOptions(protocol = protocol, catalogDialect = when(this) {
            OPENAI -> SpeechCatalogDialect.OPENAI; VENICE -> SpeechCatalogDialect.VENICE; GROQ -> SpeechCatalogDialect.GROQ; else -> SpeechCatalogDialect.AUTO })
        return if(stt) current.copy(sttProvider = SttProviderType.CUSTOM_HTTP, sttBaseUrl = url,
            sttModel = model, sttApiKey = "", sttHttp = options)
        else if(this == XTTS_LOCAL) current.copy(ttsProvider = TtsProviderType.XTTS_V2,
            xttsBaseUrl = "http://127.0.0.1:8020", xttsVoice = "", xttsBearerToken = "", xttsCfClientId = "", xttsCfClientSecret = "")
        else if(this == XTTS) current.copy(ttsProvider = TtsProviderType.XTTS_EXTERNAL,
            xttsExternalUrl = "", xttsExternalVoice = "", xttsExternalBearerToken = "", xttsCfClientId = "", xttsCfClientSecret = "")
        else current.copy(ttsProvider = TtsProviderType.CUSTOM_HTTP, openAiTtsUrl = url,
            openAiTtsKey = "", openAiTtsModel = model, openAiTtsVoice = if(this == OPENAI) "nova" else "", ttsHttp = options,
            xttsCfClientId = "", xttsCfClientSecret = "")
    }
}
