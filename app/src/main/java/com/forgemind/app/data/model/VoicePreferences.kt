package com.forgemind.app.data.model

import kotlinx.serialization.json.*

/** Global playback/dictation edits cannot carry stale endpoint IDs or credentials back into storage. */
object VoicePreferences {
    private val json=Json {encodeDefaults=true}
    private val fields=setOf("sttLanguage","sttAutoFallback","autoSendAfterVoice","dictationMode",
        "dictationTapAutoSend","dictationHoldAutoSend","voiceInterruptMode","edgeTtsVoice","edgeTtsPitchHz",
        "xttsLanguage","xttsPitch","xttsKeepTempo","ttsSpeed","autoSpeakReplies","streamSpeakReplies","skipCodeInTts")
    fun patch(before:VoiceSettings,draft:VoiceSettings,current:VoiceSettings):VoiceSettings {
        val old=json.encodeToJsonElement(VoiceSettings.serializer(),before).jsonObject
        val edited=json.encodeToJsonElement(VoiceSettings.serializer(),draft).jsonObject
        val live=json.encodeToJsonElement(VoiceSettings.serializer(),current).jsonObject
        return json.decodeFromJsonElement(VoiceSettings.serializer(),JsonObject(live+edited.filter {(key,value)->key in fields && value!=old[key]}))
    }
    /** Missing preferences mean a new install. Malformed saved preferences must never become empty defaults. */
    fun decodeStored(raw:String?,format:Json):VoiceSettings = if(raw==null) VoiceSettings() else format.decodeFromString<VoiceSettings>(raw)
}
