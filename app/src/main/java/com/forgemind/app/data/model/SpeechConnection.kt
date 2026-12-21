package com.forgemind.app.data.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable enum class SpeechConnectionKind { STT, TTS, REALTIME }

/** Named public connection metadata. Credentials are stored in a separate encrypted map. */
@Serializable data class SpeechConnection(
    val id: String, val name: String, val kind: SpeechConnectionKind,
    val sttProvider: SttProviderType = SttProviderType.CUSTOM_HTTP,
    val ttsProvider: TtsProviderType = TtsProviderType.CUSTOM_HTTP,
    val url: String = "", val model: String = "", val voice: String = "", val language: String = "en",
    val http: SpeechHttpOptions = SpeechHttpOptions(),
    val realtimeProvider: RealtimeVoiceProvider = RealtimeVoiceProvider.CUSTOM,
    val realtime: RealtimeVoiceProfile? = null
)

@Serializable data class SpeechConnectionCredentials(val key: String = "", val cfId: String = "", val cfSecret: String = "") {
    override fun toString() = "SpeechConnectionCredentials(redacted)"
}

object SpeechConnections {
    const val SECRET_SLOT = "speech_connections_credentials"
    fun capture(id: String, name: String, kind: SpeechConnectionKind, settings: VoiceSettings): SpeechConnection = when(kind) {
        SpeechConnectionKind.STT -> SpeechConnection(id, name.trim(), kind, sttProvider = settings.sttProvider,
            url = settings.sttBaseUrl, model = settings.sttModel, language = settings.sttLanguage, http = settings.sttHttp)
        SpeechConnectionKind.TTS -> {
            val xtts = settings.ttsProvider in setOf(TtsProviderType.XTTS_V2, TtsProviderType.XTTS_EXTERNAL)
            SpeechConnection(id, name.trim(), kind, ttsProvider = settings.ttsProvider,
                url = if(xtts) settings.activeXttsBaseUrl() else settings.openAiTtsUrl,
                model = if(xtts) "" else settings.openAiTtsModel,
                voice = if(xtts) settings.activeXttsVoice() else settings.openAiTtsVoice,
                language = settings.xttsLanguage, http = settings.ttsHttp)
        }
        SpeechConnectionKind.REALTIME -> SpeechConnection(id, name.trim(), kind, realtimeProvider = settings.realtimeProvider,
            realtime = settings.realtimeProfile(), url = settings.realtimeProfile().endpoint,
            model = settings.realtimeProfile().model, voice = settings.realtimeProfile().voice)
    }
    fun credentials(settings: VoiceSettings, kind: SpeechConnectionKind): SpeechConnectionCredentials = when(kind) {
        SpeechConnectionKind.STT -> SpeechConnectionCredentials(settings.sttApiKey)
        SpeechConnectionKind.TTS -> if(settings.ttsProvider in setOf(TtsProviderType.XTTS_V2,TtsProviderType.XTTS_EXTERNAL))
            SpeechConnectionCredentials(settings.activeXttsBearerToken(), settings.xttsCfClientId, settings.xttsCfClientSecret)
            else SpeechConnectionCredentials(settings.openAiTtsKey, settings.xttsCfClientId, settings.xttsCfClientSecret)
        SpeechConnectionKind.REALTIME -> SpeechConnectionCredentials()
    }
    fun apply(current: VoiceSettings, connection: SpeechConnection, credentials: SpeechConnectionCredentials): VoiceSettings = when(connection.kind) {
        SpeechConnectionKind.STT -> current.copy(sttProvider = connection.sttProvider, sttBaseUrl = connection.url,
            sttModel = connection.model, sttLanguage = connection.language, sttHttp = connection.http,
            sttApiKey = credentials.key, activeSttConnectionId = connection.id)
        SpeechConnectionKind.TTS -> {
            val basic = current.copy(ttsProvider = connection.ttsProvider, xttsLanguage = connection.language,
                ttsHttp = connection.http, activeTtsConnectionId = connection.id)
            when(connection.ttsProvider) {
                TtsProviderType.XTTS_V2 -> basic.copy(xttsBaseUrl = connection.url, xttsVoice = connection.voice,
                    xttsBearerToken = credentials.key, xttsCfClientId = credentials.cfId, xttsCfClientSecret = credentials.cfSecret)
                TtsProviderType.XTTS_EXTERNAL -> basic.copy(xttsExternalUrl = connection.url, xttsExternalVoice = connection.voice,
                    xttsExternalBearerToken = credentials.key, xttsCfClientId = credentials.cfId, xttsCfClientSecret = credentials.cfSecret)
                else -> basic.copy(openAiTtsUrl = connection.url, openAiTtsModel = connection.model,
                    openAiTtsVoice = connection.voice, openAiTtsKey = credentials.key,
                    xttsCfClientId = credentials.cfId, xttsCfClientSecret = credentials.cfSecret)
            }
        }
        SpeechConnectionKind.REALTIME -> current.copy(handsFreeBackend = HandsFreeBackend.REALTIME,
            realtimeProvider = connection.realtimeProvider, activeRealtimeConnectionId = connection.id)
            .withRealtimeProfile(requireNotNull(connection.realtime))
    }
    fun selected(settings: VoiceSettings, kind: SpeechConnectionKind) = when(kind) {
        SpeechConnectionKind.STT -> settings.activeSttConnectionId
        SpeechConnectionKind.TTS -> settings.activeTtsConnectionId
        SpeechConnectionKind.REALTIME -> settings.activeRealtimeConnectionId
    }
    fun isSelected(settings: VoiceSettings, connection: SpeechConnection): Boolean =
        selected(settings, connection.kind) == connection.id && when(connection.kind) {
            SpeechConnectionKind.STT -> settings.sttProvider == connection.sttProvider
            SpeechConnectionKind.TTS -> settings.ttsProvider == connection.ttsProvider
            SpeechConnectionKind.REALTIME -> settings.handsFreeBackend == HandsFreeBackend.REALTIME &&
                settings.realtimeProvider == connection.realtimeProvider
        }
    /** A restored selected ID may never inherit the last active key of a different connection. */
    fun hydrate(settings: VoiceSettings, keys: Map<String,SpeechConnectionCredentials>): VoiceSettings {
        var next=settings
        for(kind in SpeechConnectionKind.entries) {
            if(kind==SpeechConnectionKind.REALTIME && next.handsFreeBackend!=HandsFreeBackend.REALTIME) continue
            val entry=next.speechConnections.firstOrNull { it.kind==kind && it.id==selected(next,kind) } ?: continue
            next=apply(next,entry,keys[entry.id] ?: SpeechConnectionCredentials())
        }
        return next
    }
    /** Merge edits under the repository mutex. An untouched field accepts its newest value;
     * competing edits fail instead of silently reverting a key or resurrecting a deleted record. */
    fun mergeEdit(before:SpeechConnection, draft:SpeechConnection, live:SpeechConnection?,
        beforeKeys:SpeechConnectionCredentials, draftKeys:SpeechConnectionCredentials, liveKeys:SpeechConnectionCredentials):Pair<SpeechConnection,SpeechConnectionCredentials> {
        require(live!=null && before.id==draft.id && live.id==before.id && before.kind==draft.kind && live.kind==before.kind) {"voice_connection_changed"}
        fun merge(old:JsonElement,edit:JsonElement,current:JsonElement):JsonElement {
            if(edit==old) return current
            if(current==old || edit==current) return edit
            if(old is JsonObject && edit is JsonObject && current is JsonObject) return JsonObject((old.keys+edit.keys+current.keys).associateWith {
                merge(old[it] ?: JsonNull,edit[it] ?: JsonNull,current[it] ?: JsonNull)
            })
            error("voice_connection_changed")
        }
        val json=Json {encodeDefaults=true}
        val record=json.decodeFromJsonElement(SpeechConnection.serializer(),merge(
            json.encodeToJsonElement(SpeechConnection.serializer(),before),json.encodeToJsonElement(SpeechConnection.serializer(),draft),json.encodeToJsonElement(SpeechConnection.serializer(),live)))
        val keys=json.decodeFromJsonElement(SpeechConnectionCredentials.serializer(),merge(
            json.encodeToJsonElement(SpeechConnectionCredentials.serializer(),beforeKeys),json.encodeToJsonElement(SpeechConnectionCredentials.serializer(),draftKeys),json.encodeToJsonElement(SpeechConnectionCredentials.serializer(),liveKeys)))
        return record to keys
    }
    fun validate(connection: SpeechConnection) {
        require(Regex("[A-Za-z0-9_-]{1,80}").matches(connection.id))
        require(connection.name.isNotBlank() && connection.name.length <= 160)
        if(connection.kind == SpeechConnectionKind.REALTIME) {
            require(requireNotNull(connection.realtime).endpoint.isNotBlank())
            connection.realtime.validateAddress()
        }
        else {
            com.forgemind.app.voice.SpeechHttpRequest.validateAddress(connection.url)
            if(connection.sttProvider == SttProviderType.CUSTOM_HTTP || connection.ttsProvider == TtsProviderType.CUSTOM_HTTP) {
                val sample = apply(VoiceSettings(), connection, SpeechConnectionCredentials())
                com.forgemind.app.voice.SpeechHttpRequest.validateSettings(sample)
            }
        }
    }
    /** Preserve every configured legacy slot, including inactive local/external XTTS. No cloud key is deleted. */
    fun migrate(settings: VoiceSettings, realtimeKeys: Map<RealtimeVoiceProvider,String>): Pair<VoiceSettings,Map<String,SpeechConnectionCredentials>> {
        if(settings.speechConnectionsVersion >= 1) return settings to emptyMap()
        val records = settings.speechConnections.toMutableList()
        val secrets = linkedMapOf<String,SpeechConnectionCredentials>()
        var next = settings
        fun label(url: String, fallback: String): String = runCatching {
            val host = java.net.URI(url).host.orEmpty()
            when { host.endsWith("groq.com") -> "Groq"; host.endsWith("venice.ai") -> "Venice"
                host.endsWith("x.ai") -> "Grok (xAI)"; host.endsWith("openai.com") -> "OpenAI"; else -> fallback }
        }.getOrDefault(fallback)
        fun add(id: String, name: String, kind: SpeechConnectionKind, source: VoiceSettings, active: Boolean) {
            val record = capture(id,name,kind,source)
            if(records.none { it.id == id }) records += record
            secrets[id] = if(kind == SpeechConnectionKind.REALTIME) SpeechConnectionCredentials(realtimeKeys[source.realtimeProvider].orEmpty()) else credentials(source,kind)
            if(active) next = when(kind) {
                SpeechConnectionKind.STT -> next.copy(activeSttConnectionId=id)
                SpeechConnectionKind.TTS -> next.copy(activeTtsConnectionId=id)
                SpeechConnectionKind.REALTIME -> next.copy(activeRealtimeConnectionId=id)
            }
        }
        val defaults = VoiceSettings()
        if(settings.sttProvider != SttProviderType.ANDROID_SPEECH || settings.sttApiKey.isNotBlank() ||
            settings.sttBaseUrl != defaults.sttBaseUrl || settings.sttModel != defaults.sttModel || settings.sttHttp != defaults.sttHttp)
            add("legacy-stt", label(settings.sttBaseUrl,"STT"), SpeechConnectionKind.STT,
                if(settings.sttProvider==SttProviderType.ANDROID_SPEECH) settings.copy(sttProvider=SttProviderType.CUSTOM_HTTP) else settings,
                settings.sttProvider != SttProviderType.ANDROID_SPEECH)
        if(settings.openAiTtsKey.isNotBlank() || settings.openAiTtsUrl != defaults.openAiTtsUrl ||
            settings.openAiTtsModel != defaults.openAiTtsModel || settings.openAiTtsVoice != defaults.openAiTtsVoice || settings.ttsHttp != defaults.ttsHttp ||
            settings.ttsProvider in setOf(TtsProviderType.OPENAI_TTS,TtsProviderType.CUSTOM_HTTP))
            add("legacy-http-tts",label(settings.openAiTtsUrl,"TTS"),SpeechConnectionKind.TTS,
                settings.copy(ttsProvider=if(settings.ttsProvider == TtsProviderType.OPENAI_TTS) TtsProviderType.OPENAI_TTS else TtsProviderType.CUSTOM_HTTP),
                settings.ttsProvider in setOf(TtsProviderType.OPENAI_TTS,TtsProviderType.CUSTOM_HTTP))
        if(settings.xttsBaseUrl != defaults.xttsBaseUrl || settings.xttsBearerToken.isNotBlank() || settings.xttsVoice.isNotBlank() || settings.ttsProvider == TtsProviderType.XTTS_V2)
            add("legacy-xtts-local","XTTS · Local",SpeechConnectionKind.TTS,settings.copy(ttsProvider=TtsProviderType.XTTS_V2),settings.ttsProvider==TtsProviderType.XTTS_V2)
        if(settings.xttsExternalUrl.isNotBlank() || settings.xttsExternalBearerToken.isNotBlank() || settings.xttsExternalVoice.isNotBlank()) add("legacy-xtts-external","XTTS",SpeechConnectionKind.TTS,
            settings.copy(ttsProvider=TtsProviderType.XTTS_EXTERNAL),settings.ttsProvider==TtsProviderType.XTTS_EXTERNAL)
        for(provider in RealtimeVoiceProvider.entries) {
            val source = settings.copy(realtimeProvider=provider); val profile=source.realtimeProfile()
            val default = defaults.copy(realtimeProvider=provider).realtimeProfile()
            val active=settings.handsFreeBackend==HandsFreeBackend.REALTIME && settings.realtimeProvider==provider
            if(profile.endpoint.isNotBlank() && (active || realtimeKeys[provider].orEmpty().isNotBlank() ||
                profile.copy(credentialSource=default.credentialSource)!=default))
                add("legacy-realtime-"+provider.name.lowercase(),if(provider==RealtimeVoiceProvider.CUSTOM) "Realtime" else provider.name,
                    SpeechConnectionKind.REALTIME,source,active)
        }
        return next.copy(speechConnections=records,speechConnectionsVersion=1) to secrets
    }
}
