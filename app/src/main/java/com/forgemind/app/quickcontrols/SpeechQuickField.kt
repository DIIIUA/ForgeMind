package com.forgemind.app.quickcontrols

import com.forgemind.app.data.model.*

/** A field belongs to a named record, never to whichever legacy template happened to be active. */
data class SpeechQuickField(val connectionId:String,val field:String) {
    val id get()="speech-field:$connectionId:$field"
    fun read(record:SpeechConnection)=when(field) {"model"->record.realtime?.model ?: record.model;"voice"->record.realtime?.voice ?: record.voice;else->record.language}
    fun patch(record:SpeechConnection,value:String):SpeechConnection=when(field) {
        "model"->record.copy(model=value,realtime=record.realtime?.copy(model=value))
        "voice"->record.copy(voice=value,realtime=record.realtime?.copy(voice=value))
        else->record.copy(language=value)
    }
    companion object {
        /** Upgrade old saved buttons by stable legacy-record ID, preserving layout and user titles.
         * A deleted legacy record stays unavailable; it must never silently target a different server. */
        fun legacyBinding(binding:QuickControlBinding):QuickControlBinding? {
            val path=binding.id.removePrefix("setting:voice:")
            if(path==binding.id) return null
            val root=path.substringBefore('.')
            val rt=mapOf("realtimeOpenAi" to "openai","realtimeGemini" to "gemini","realtimeGrok" to "grok","realtimeCustom" to "custom")
            val suffix=path.substringAfter('.',"")
            val pair=if(root in rt && suffix in setOf("model","voice")) ("legacy-realtime-"+rt.getValue(root)) to suffix else when(path) {
                "sttModel" -> "legacy-stt" to "model"
                "openAiTtsModel" -> "legacy-http-tts" to "model"
                "openAiTtsVoice" -> "legacy-http-tts" to "voice"
                "xttsVoice" -> "legacy-xtts-local" to "voice"
                "xttsExternalVoice" -> "legacy-xtts-external" to "voice"
                else -> return null
            }
            return binding.copy(id=SpeechQuickField(pair.first,pair.second).id)
        }
        fun migrateConfig(config:EdgeWorkspaceConfig):EdgeWorkspaceConfig = config.copy(triggers=config.triggers.map { trigger ->
            val binding=trigger.quickControl
            if(binding==null) trigger else legacyBinding(binding)?.let {trigger.copy(quickControl=it)} ?: trigger
        })

        fun available(record:SpeechConnection):List<SpeechQuickField> {
            if(record.kind==SpeechConnectionKind.REALTIME) return listOf("model","voice").map {SpeechQuickField(record.id,it)}
            val role=if(record.kind==SpeechConnectionKind.STT) SpeechEndpointRole.STT else SpeechEndpointRole.TTS
            val xtts=record.kind==SpeechConnectionKind.TTS && record.ttsProvider in setOf(TtsProviderType.XTTS_V2,TtsProviderType.XTTS_EXTERNAL)
            val endpoint=com.forgemind.app.voice.SpeechHttpEndpoint(role,record.url,record.model,record.voice,record.language,"",record.http)
            return buildList {
                if(!xtts && com.forgemind.app.voice.SpeechHttpCatalog.canSelectModel(endpoint)) add("model")
                if(record.kind==SpeechConnectionKind.TTS) add("voice")
                add("language")
            }.map {SpeechQuickField(record.id,it)}
        }
        fun parse(id:String):SpeechQuickField? {
            val match=Regex("speech-field:([A-Za-z0-9_-]{1,80}):(model|voice|language)").matchEntire(id) ?: return null
            return SpeechQuickField(match.groupValues[1],match.groupValues[2])
        }
    }
}
