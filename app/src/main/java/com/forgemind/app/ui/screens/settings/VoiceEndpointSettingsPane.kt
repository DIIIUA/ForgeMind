package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.model.*
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.*
import com.forgemind.app.quickcontrols.QuickControlPinButton
import com.forgemind.app.ui.theme.*
import com.forgemind.app.voice.*
import com.forgemind.app.voice.realtime.*
import kotlinx.coroutines.*

/** The same editor serves local and remote speech endpoints. No endpoint is created on entry. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UnifiedVoiceSettingsPane(vm: MainViewModel) {
    val saved by vm.voiceSettings.collectAsState()
    var draft by remember { mutableStateOf(saved) }
    // Merge untouched fields from live settings (including credentials and realtime profiles).
    var baseline by remember { mutableStateOf(saved) }
    LaunchedEffect(saved) {
        draft = mergeVoiceDraft(baseline, draft, saved)
        baseline = saved
    }
    val sample = stringResource(R.string.settings_tts_sample_phrase)
    SettingsDisclosure(stringResource(R.string.voice_handsfree_title)) { RealtimeVoiceSettingsCard(vm) }
    SettingsDisclosure(stringResource(R.string.settings_stt_title)) {
        SpeechConnectionList(vm, SpeechConnectionKind.STT)
        SpeechField(stringResource(R.string.settings_language_label), draft.sttLanguage) { draft = draft.copy(sttLanguage = it) }
        SettingsDisclosure(stringResource(R.string.dictation_mode_title)) {
            DictationModeSelector(saved.dictationMode, vm::setDictationMode,
                autoSend = { saved.shouldAutoSendDictation(it) }, onAutoSend = vm::setDictationAutoSend)
            Text(stringResource(R.string.settings_voice_interrupt_title), color = ForgeColors.TextPrimary)
            Text(stringResource(R.string.settings_voice_interrupt_desc), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
            ForgeSegmented(listOf(VoiceInterruptMode.OFF to stringResource(R.string.settings_voice_interrupt_off),
                VoiceInterruptMode.CLASSIC_ONLY to stringResource(R.string.settings_voice_interrupt_classic),
                VoiceInterruptMode.WINDOWED_ONLY to stringResource(R.string.settings_voice_interrupt_windowed),
                VoiceInterruptMode.BOTH to stringResource(R.string.settings_voice_interrupt_both)), draft.voiceInterruptMode,
                { draft = draft.copy(voiceInterruptMode = it) })
            SpeechSwitch(stringResource(R.string.speech_stt_fallback), draft.sttAutoFallback) { draft = draft.copy(sttAutoFallback = it) }
        }
    }
    SettingsDisclosure(stringResource(R.string.settings_tts_title)) {
        SpeechConnectionList(vm, SpeechConnectionKind.TTS)
        val mode = if(draft.ttsProvider == TtsProviderType.MICROSOFT_EDGE) "edge" else "other"
        if(mode == "edge") {
            val voices by vm.edgeTtsVoices.collectAsState()
            var loaded by remember { mutableStateOf(false) }
            var loading by remember { mutableStateOf(false) }
            VoiceCatalogField(stringResource(R.string.voice_voice), draft.edgeTtsVoice,
                VoiceCatalogList(voices.map { VoiceCatalogOption(it.shortName, it.friendlyName, it.locale, it.gender.lowercase()) },
                    if(loaded) VoiceCatalogSource.API else VoiceCatalogSource.BUILTIN), loading, voices = true,
                pinId = "setting:voice:edgeTtsVoice", pinTitle = stringResource(R.string.voice_voice)) { draft = draft.copy(edgeTtsVoice = it) }
            OutlinedButton(onClick = { loading = true; vm.loadEdgeTtsVoices(onStatus = { _, ok -> loaded = ok; loading = false }) }, enabled = !loading) {
                Text(stringResource(R.string.voice_catalog_refresh))
            }
            Text("${stringResource(R.string.speech_pitch)} · ${draft.edgeTtsPitchHz} Hz", color = ForgeColors.TextSecondary)
            Slider(draft.edgeTtsPitchHz.toFloat(), { draft = draft.copy(edgeTtsPitchHz = it.toInt()) }, valueRange = -50f..50f)
        }
        SpeechField(stringResource(R.string.tts_lang_label), draft.xttsLanguage) { draft = draft.copy(xttsLanguage = it) }
        SettingsDisclosure(stringResource(R.string.speech_playback)) {
            Row {
                Text(stringResource(R.string.settings_speech_rate_fmt, "%.2f".format(java.util.Locale.US, draft.ttsSpeed)), Modifier.weight(1f))
                QuickControlPinButton("setting:voice:ttsSpeed", stringResource(R.string.speech_playback))
            }
            Slider(draft.ttsSpeed, { draft = draft.copy(ttsSpeed = it); vm.updateLiveTtsSpeed(it) }, valueRange = .6f..2f)
            if(draft.ttsProvider in setOf(TtsProviderType.XTTS_V2, TtsProviderType.XTTS_EXTERNAL)) {
                Text(stringResource(R.string.speech_pitch), color = ForgeColors.TextSecondary)
                Slider(draft.xttsPitch, { draft = draft.copy(xttsPitch = it) }, valueRange = -6f..12f)
                SpeechSwitch(stringResource(R.string.speech_keep_tempo), draft.xttsKeepTempo) { draft = draft.copy(xttsKeepTempo = it) }
            }
            ForgeSegmented(listOf(AutoSpeakMode.OFF to stringResource(R.string.tts_mode_off),
                AutoSpeakMode.AFTER_REPLY to stringResource(R.string.tts_mode_after),
                AutoSpeakMode.STREAMING to stringResource(R.string.tts_mode_streaming)), draft.autoSpeakMode(), {
                    draft = draft.withAutoSpeakMode(it)
                    if(it == AutoSpeakMode.OFF) vm.stopSpeaking()
                })
            SpeechSwitch(stringResource(R.string.settings_skip_code_tts), draft.skipCodeInTts) { draft = draft.copy(skipCodeInTts = it) }
        }
        OutlinedButton(onClick = { vm.testVoiceSettings("speech_endpoint_test", sample, draft) }) { Text(stringResource(R.string.speech_play_sample)) }
    }
    UnsavedChangesBanner(draft != saved)
    Button(onClick = { vm.saveVoicePreferences(baseline,draft) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.settings_save_voice)) }
}

/** Field-wise merge preserves unsaved edits while accepting live changes to untouched fields. */
internal fun mergeVoiceDraft(before: VoiceSettings, draft: VoiceSettings, current: VoiceSettings): VoiceSettings {
    val json = kotlinx.serialization.json.Json { encodeDefaults = true }
    val serializer = VoiceSettings.serializer()
    val old = json.encodeToJsonElement(serializer, before) as kotlinx.serialization.json.JsonObject
    val edited = json.encodeToJsonElement(serializer, draft) as kotlinx.serialization.json.JsonObject
    val live = json.encodeToJsonElement(serializer, current) as kotlinx.serialization.json.JsonObject
    return json.decodeFromJsonElement(serializer, kotlinx.serialization.json.JsonObject(live + edited.filter { (key, value) -> value != old[key] }))
}

@Composable
internal fun SpeechEndpointEditor(settings: VoiceSettings, role: SpeechEndpointRole, pinPrefix: String? = null, update: (VoiceSettings) -> Unit) {
    val stt = role == SpeechEndpointRole.STT
    val xtts = !stt && settings.ttsProvider in setOf(TtsProviderType.XTTS_V2, TtsProviderType.XTTS_EXTERNAL)
    val endpoint = SpeechHttpRequest.endpoint(settings, role)
    val target = SpeechHttpCatalog.target(endpoint)
    val modelSelectable = !xtts && SpeechHttpCatalog.canSelectModel(endpoint)
    var loadedTarget by remember { mutableStateOf("") }
    var models by remember { mutableStateOf(VoiceCatalogList()) }
    var voices by remember { mutableStateOf(VoiceCatalogList()) }
    var loading by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    DisposableEffect(target) { onDispose { job?.cancel(); loading = false } }
    val catalogModels = if(target == loadedTarget) models else VoiceCatalogList()
    val catalogVoices = if(target == loadedTarget) voices else VoiceCatalogList()
    LaunchedEffect(target) {
        if((SpeechHttpCatalog.isVenice(endpoint) || SpeechHttpCatalog.isGroq(endpoint) || SpeechHttpCatalog.isNativeOpenAi(endpoint) || SpeechHttpCatalog.isOpenRouter(endpoint)) && !stt && endpoint.model.isNotBlank()) {
            delay(400)
            if(loadedTarget!=target) {models=VoiceCatalogList();voices=VoiceCatalogList()}
            loadedTarget = target; loading = true
            try { coroutineScope {
                val m = async { SpeechHttpCatalog().load(endpoint,false) }
                val v = async { SpeechHttpCatalog().load(endpoint,true) }
                models = m.await(); voices = v.await()
            } } finally { loading = false }
        }
    }
    val options = if(stt) settings.sttHttp else settings.ttsHttp
    var pendingCatalogFormat by remember { mutableStateOf<SpeechHttpProtocol?>(null) }
    fun options(value: SpeechHttpOptions) = update(if(stt) settings.copy(sttProvider = SttProviderType.CUSTOM_HTTP, sttHttp = value)
        else settings.copy(ttsProvider = if(xtts) settings.ttsProvider else TtsProviderType.CUSTOM_HTTP, ttsHttp = value))
    SpeechField(stringResource(R.string.voice_endpoint), endpoint.url) { value -> update(when {
        stt -> settings.copy(sttBaseUrl = value)
        settings.ttsProvider == TtsProviderType.XTTS_V2 -> settings.copy(xttsBaseUrl = value)
        xtts -> settings.copy(xttsExternalUrl = value)
        else -> settings.copy(openAiTtsUrl = value)
    }) }
    VoiceChoice(stringResource(R.string.speech_transport), options.transport.name,
            SpeechTransport.entries.map { it.name to if(it == SpeechTransport.HTTP) "HTTP" else if(stt) "WebSocket · Inworld STT" else "WebSocket" }) {
            options(options.copy(transport = SpeechTransport.valueOf(it)))
        }
    if(!stt) {
        if(options.transport == SpeechTransport.WEBSOCKET) SpeechSocketEditor(options, allowPublicPresets = !xtts, openRouter = SpeechHttpCatalog.isOpenRouter(endpoint)) { options(it) }
        SettingsDisclosure(stringResource(R.string.voice_stream_settings)) {
            Text(stringResource(R.string.voice_stream_help), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
            var limitDraft by remember(options.maxInputChars) {mutableStateOf(options.maxInputChars.takeIf {it!=0}?.toString().orEmpty())}
            SpeechField(stringResource(R.string.voice_stream_limit), limitDraft) {
                limitDraft=it
                options(options.copy(maxInputChars = if(it.isBlank()) 0 else it.toIntOrNull() ?: -1))
            }
            if(options.transport == SpeechTransport.HTTP && !xtts) {
                SpeechField(stringResource(R.string.voice_stream_url), options.streamingUrl) { options(options.copy(streamingUrl = it)) }
                VoiceChoice(stringResource(R.string.voice_stream_format), options.audioFormat?.name ?: "AUTO",
                    listOf("AUTO" to stringResource(R.string.voice_stream_auto)) + SpeechSocketAudio.entries.map { it.name to it.name }) {
                    options(options.copy(audioFormat = if(it=="AUTO") null else SpeechSocketAudio.valueOf(it)))
                }
                if(options.audioFormat == SpeechSocketAudio.PCM16) {
                    var rateDraft by remember(options.pcmSampleRate) {mutableStateOf(options.pcmSampleRate.toString())}
                    SpeechField(stringResource(R.string.voice_stream_rate), rateDraft) { value ->
                        rateDraft=value
                        options(options.copy(pcmSampleRate = value.toIntOrNull() ?: 0))
                    }
                    VoiceChoice(stringResource(R.string.voice_stream_channels), options.pcmChannels.toString(), listOf("1" to "1", "2" to "2")) {
                        options(options.copy(pcmChannels = it.toInt()))
                    }
                }
                if(options.protocol != SpeechHttpProtocol.AZURE) {
                    SpeechField(stringResource(R.string.voice_stream_extra), options.requestExtraJson) { options(options.copy(requestExtraJson = it)) }
                }
                VoiceChoice(stringResource(R.string.voice_stream_timings), options.requestTimings?.toString() ?: "default", listOf(
                    "default" to stringResource(R.string.voice_stream_default), "true" to stringResource(R.string.voice_stream_timings_on),
                    "false" to stringResource(R.string.voice_stream_timings_off))) {
                    options(options.copy(requestTimings = it.toBooleanStrictOrNull()))
                }
                if(options.requestTimings != null) {
                    SpeechField(stringResource(R.string.voice_stream_parameter), options.timingParameter) { options(options.copy(timingParameter = it)) }
                    Row { Switch(checked = options.timingParameterInQuery, onCheckedChange = {options(options.copy(timingParameterInQuery = it))})
                        Text(stringResource(R.string.voice_stream_query), modifier = Modifier.weight(1f), color = ForgeColors.TextPrimary) }
                }
                SpeechField(stringResource(R.string.voice_stream_timing_path), options.responseTimingsPath) { options(options.copy(responseTimingsPath = it)) }
            }
        }
    }
    VoiceChoice(stringResource(R.string.voice_auth), options.auth.name,
        SpeechHttpAuth.entries.filter { !stt || it != SpeechHttpAuth.CLOUDFLARE_ACCESS }.map { mode -> mode.name to when(mode) {
            SpeechHttpAuth.AUTO -> stringResource(R.string.speech_auth_auto)
            SpeechHttpAuth.NONE -> stringResource(R.string.speech_auth_none)
            SpeechHttpAuth.BEARER -> "Bearer"
            SpeechHttpAuth.HEADER -> stringResource(R.string.speech_auth_header)
            SpeechHttpAuth.CLOUDFLARE_ACCESS -> "Cloudflare Access"
        } }) { options(options.copy(auth = SpeechHttpAuth.valueOf(it))) }
    if(options.auth == SpeechHttpAuth.HEADER) {
        SpeechField(stringResource(R.string.voice_auth_header), options.authHeader) { options(options.copy(authHeader = it)) }
        SpeechField(stringResource(R.string.speech_header_prefix), options.authPrefix) { options(options.copy(authPrefix = it)) }
    }
    if(options.auth !in setOf(SpeechHttpAuth.NONE, SpeechHttpAuth.CLOUDFLARE_ACCESS) || (!stt && options.transport == SpeechTransport.WEBSOCKET)) {
    SpeechField(stringResource(R.string.voice_own_key), endpoint.key, secret = true) { value -> update(when {
        stt -> settings.copy(sttApiKey = value)
        settings.ttsProvider == TtsProviderType.XTTS_V2 -> settings.copy(xttsBearerToken = value)
        xtts -> settings.copy(xttsExternalBearerToken = value)
        else -> settings.copy(openAiTtsKey = value)
    }) }
    }
    if(!stt && options.auth == SpeechHttpAuth.CLOUDFLARE_ACCESS) {
        SpeechField("Client ID", settings.xttsCfClientId, true) { update(settings.copy(xttsCfClientId = it)) }
        SpeechField("Client Secret", settings.xttsCfClientSecret, true) { update(settings.copy(xttsCfClientSecret = it)) }
    }
    if (!stt || modelSelectable) OutlinedButton(enabled = !loading && endpoint.url.isNotBlank(), onClick = {
        job?.cancel(); loading = true; loadedTarget = target
        job = scope.launch {
            try {
                coroutineScope {
                    val m = async { SpeechHttpCatalog().load(endpoint, false) }
                    val v = if(stt) null else async { SpeechHttpCatalog().load(endpoint, true) }
                    val resultModels = m.await(); val resultVoices = v?.await() ?: VoiceCatalogList()
                    ensureActive(); models = resultModels; voices = resultVoices
                }
            } finally { loading = false }
        }
    }) { Text(stringResource(if(stt) R.string.speech_fetch_models else R.string.speech_fetch_catalogs)) }
    if(!modelSelectable) {
        Text(stringResource(if(xtts) R.string.speech_xtts_models_readonly else R.string.speech_model_by_service), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
        if(catalogModels.options.isNotEmpty()) Text(catalogModels.options.joinToString { it.name }, color = ForgeColors.TextSecondary, maxLines = 3)
        if(catalogModels.issue != null && !loading) Text(voiceCatalogIssueText(catalogModels.issue), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
    } else VoiceCatalogField(stringResource(R.string.voice_model), endpoint.model, catalogModels, loading,
        pinId = pinPrefix?.plus("model"), pinTitle = stringResource(R.string.voice_model)) {
            val next = if(stt) settings.copy(sttProvider = SttProviderType.CUSTOM_HTTP, sttModel = it,
                sttHttp = options.copy(transport = catalogModels.options.firstOrNull { model -> model.id == it }?.sttTransport ?: options.transport))
                else if(SpeechHttpCatalog.isOpenRouter(endpoint)) OpenRouterSpeech.selectModel(settings,
                    catalogModels.options.firstOrNull {model->model.id==it} ?: VoiceCatalogOption(it))
                else settings.copy(openAiTtsModel = it)
            // Selecting a catalog entry may change its transport, not the catalog or credentials.
            if(stt) loadedTarget = SpeechHttpCatalog.target(SpeechHttpRequest.endpoint(next, role))
            update(next)
        }
    if(!stt) VoiceCatalogField(stringResource(R.string.voice_voice), endpoint.voice, catalogVoices, loading, voices = true,
        pinId = pinPrefix?.plus("voice"),
        pinTitle = stringResource(R.string.voice_voice)) {
            update(when { !xtts -> settings.copy(openAiTtsVoice = it)
                settings.ttsProvider == TtsProviderType.XTTS_V2 -> settings.copy(xttsVoice = it)
                else -> settings.copy(xttsExternalVoice = it) })
        }
    if(xtts && settings.ttsProvider == TtsProviderType.XTTS_EXTERNAL && options.auth != SpeechHttpAuth.CLOUDFLARE_ACCESS) SettingsDisclosure("Cloudflare Access") {
        SpeechField("Client ID", settings.xttsCfClientId, true) { update(settings.copy(xttsCfClientId = it)) }
        SpeechField("Client secret", settings.xttsCfClientSecret, true) { update(settings.copy(xttsCfClientSecret = it)) }
    }
    if(!xtts) SettingsDisclosure(stringResource(R.string.voice_connection_details)) {
        VoiceChoice(stringResource(if(options.transport == SpeechTransport.WEBSOCKET) R.string.speech_ws_catalog_format else R.string.voice_protocol), options.protocol.name,
            SpeechHttpProtocol.entries.filter { stt || it != SpeechHttpProtocol.CUSTOM_RAW }.map { it.name to it.name.replace('_', ' ') }) {
                val selected = SpeechHttpProtocol.valueOf(it)
                if(selected != options.protocol) {
                    if(SpeechCatalogFormatChange.hasOverrides(options)) pendingCatalogFormat = selected
                    else options(SpeechCatalogFormatChange.apply(options, selected, resetCatalogs = true))
                }
            }
        Text(stringResource(R.string.speech_catalog_paths_help), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
        SpeechField(stringResource(R.string.voice_models_catalog_url), options.modelsPath) { options(options.copy(modelsPath = it)) }
        if(!stt) SpeechField(stringResource(R.string.voice_voices_catalog_url), options.voicesPath) { options(options.copy(voicesPath = it)) }
        if(SpeechCatalogFormatChange.hasOverrides(options)) TextButton(onClick = { pendingCatalogFormat = options.protocol }) {
            Text(stringResource(R.string.speech_catalog_defaults))
        }
        SettingsDisclosure(stringResource(R.string.speech_json_fields)) {
            SpeechField(stringResource(R.string.speech_model_list_path), options.modelsListPath) { options(options.copy(modelsListPath = it)) }
            SpeechField(stringResource(R.string.speech_model_id_field), options.modelIdField) { options(options.copy(modelIdField = it)) }
            if(!stt) {
                SpeechField(stringResource(R.string.speech_voice_list_path), options.voicesListPath) { options(options.copy(voicesListPath = it)) }
                SpeechField(stringResource(R.string.speech_voice_id_field), options.voiceIdField) { options(options.copy(voiceIdField = it)) }
            }
            SpeechField(stringResource(R.string.speech_label_field), options.labelField) { options(options.copy(labelField = it)) }
            if(options.transport == SpeechTransport.HTTP && options.protocol in setOf(SpeechHttpProtocol.CUSTOM_JSON, SpeechHttpProtocol.CUSTOM_RAW)) {
                SpeechField(stringResource(R.string.speech_request_model), options.modelField) { options(options.copy(modelField = it)) }
                SpeechField(stringResource(R.string.speech_request_language), options.languageField) { options(options.copy(languageField = it)) }
                if(stt) {
                    if(options.protocol == SpeechHttpProtocol.CUSTOM_JSON) SpeechField(stringResource(R.string.speech_request_audio), options.audioField) { options(options.copy(audioField = it)) }
                    SpeechField(stringResource(R.string.speech_response_text), options.responseTextPath) { options(options.copy(responseTextPath = it)) }
                } else {
                    SpeechField(stringResource(R.string.speech_request_text), options.textField) { options(options.copy(textField = it)) }
                    SpeechField(stringResource(R.string.speech_request_voice), options.voiceField) { options(options.copy(voiceField = it)) }
                    VoiceChoice(stringResource(R.string.speech_audio_response), options.audioResponse.name,
                        SpeechAudioResponse.entries.map { it.name to it.name.replace('_', ' ') }) { options(options.copy(audioResponse = SpeechAudioResponse.valueOf(it))) }
                    if(options.audioResponse == SpeechAudioResponse.JSON_BASE64)
                        SpeechField(stringResource(R.string.speech_response_audio), options.responseAudioPath) { options(options.copy(responseAudioPath = it)) }
                }
            }
        }
    }
    pendingCatalogFormat?.let { selected ->
        AlertDialog(onDismissRequest = { pendingCatalogFormat = null },
            title = { Text(stringResource(R.string.speech_catalog_change_title)) },
            text = { Text(stringResource(R.string.speech_catalog_change_help)) },
            confirmButton = { TextButton(onClick = {
                options(SpeechCatalogFormatChange.apply(options, selected, resetCatalogs = true)); pendingCatalogFormat = null
            }) { Text(stringResource(R.string.speech_catalog_defaults)) } },
            dismissButton = { TextButton(onClick = {
                options(SpeechCatalogFormatChange.apply(options, selected, resetCatalogs = false)); pendingCatalogFormat = null
            }) { Text(stringResource(R.string.speech_catalog_keep_paths)) } })
    }
}

@Composable
private fun SpeechSocketEditor(options: SpeechHttpOptions, allowPublicPresets: Boolean, openRouter:Boolean, update: (SpeechHttpOptions) -> Unit) {
    val wire = options.webSocket
    fun change(value: SpeechWebSocketOptions) = update(options.copy(webSocket = value.copy(profile = "custom")))
    VoiceChoice(stringResource(R.string.speech_server_format), wire.profile,
        listOf("custom" to stringResource(R.string.speech_ws_custom)) + if(allowPublicPresets) listOf("elevenlabs" to "ElevenLabs", "inworld_tts" to "Inworld Realtime TTS") else emptyList()) { selected ->
        if(selected == "elevenlabs") update(options.copy(protocol = SpeechHttpProtocol.ELEVENLABS,
            modelsPath = "/v1/models", voicesPath = "/v2/voices", catalogDialect = SpeechCatalogDialect.AUTO,
            webSocketPath = "/v1/text-to-speech/{voice}/stream-input?model_id={model}&output_format=mp3_44100_128",
            webSocket = SpeechWebSocketOptions.elevenLabs()))
        else if(selected=="inworld_tts") update(options.copy(protocol=SpeechHttpProtocol.OPENAI,
            webSocketPath=if(openRouter) "/api/alpha/realtime?model={model}" else "/tts/v1/voice:streamBidirectional",
            webSocket=SpeechWebSocketOptions.inworldTts()))
        else update(options.copy(webSocket = wire.copy(profile = "custom",wireProtocol=SpeechSocketProtocol.GENERIC)))
    }
    if(wire.wireProtocol==SpeechSocketProtocol.INWORLD_TTS) {
        Text(stringResource(R.string.speech_ws_inworld_hint),color=ForgeColors.TextSecondary,fontSize=ForgeType.Caption)
        SpeechField(stringResource(R.string.speech_websocket_path),options.webSocketPath) {update(options.copy(webSocketPath=it))}
        VoiceChoice(stringResource(R.string.speech_ws_audio_format),wire.audioFormat.name,
            listOf(SpeechSocketAudio.PCM16,SpeechSocketAudio.MP3).map {it.name to it.name}) {
                update(options.copy(webSocket=wire.copy(audioFormat=SpeechSocketAudio.valueOf(it))))
            }
        SpeechNumberField(stringResource(R.string.speech_ws_rate),wire.sampleRate.toLong(),8000..192000) {
            update(options.copy(webSocket=wire.copy(sampleRate=it.toInt())))
        }
        SpeechNumberField(stringResource(R.string.speech_ws_timeout),wire.timeoutMs/1000,0..86400) {
            update(options.copy(webSocket=wire.copy(timeoutMs=it*1000)))
        }
        return
    }
    Text(stringResource(R.string.speech_ws_help), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
    SettingsDisclosure(stringResource(R.string.speech_ws_send)) {
        SpeechField(stringResource(R.string.speech_websocket_path), options.webSocketPath) { update(options.copy(webSocketPath = it)) }
        SpeechJsonField(stringResource(R.string.speech_ws_init), wire.initJson) { change(wire.copy(initJson = it)) }
        SpeechJsonField(stringResource(R.string.speech_ws_request), wire.requestJson) { change(wire.copy(requestJson = it)) }
        SpeechJsonField(stringResource(R.string.speech_ws_finish), wire.finishJson) { change(wire.copy(finishJson = it)) }
        SpeechField(stringResource(R.string.speech_ws_ready_path), wire.readyPath) { change(wire.copy(readyPath = it)) }
        SpeechField(stringResource(R.string.speech_ws_ready_value), wire.readyValue) { change(wire.copy(readyValue = it)) }
    }
    SettingsDisclosure(stringResource(R.string.speech_ws_audio)) {
        VoiceChoice(stringResource(R.string.speech_ws_audio_format), wire.audioFormat.name,
            SpeechSocketAudio.entries.map { it.name to it.name.replace('_', ' ') }) { change(wire.copy(audioFormat = SpeechSocketAudio.valueOf(it))) }
        SpeechField(stringResource(R.string.speech_ws_base64), wire.audioBase64Path) { change(wire.copy(audioBase64Path = it)) }
        if(wire.audioFormat == SpeechSocketAudio.PCM16) {
            SpeechNumberField(stringResource(R.string.speech_ws_rate), wire.sampleRate.toLong(), 8000..192000) { change(wire.copy(sampleRate = it.toInt())) }
            SpeechField(stringResource(R.string.speech_ws_rate_path), wire.sampleRatePath) { change(wire.copy(sampleRatePath = it)) }
            VoiceChoice(stringResource(R.string.speech_ws_channels), wire.channels.toString(), listOf("1" to "Mono", "2" to "Stereo")) { change(wire.copy(channels = it.toInt())) }
        }
    }
    SettingsDisclosure(stringResource(R.string.speech_ws_events)) {
        SpeechField(stringResource(R.string.speech_ws_done_path), wire.donePath) { change(wire.copy(donePath = it)) }
        SpeechField(stringResource(R.string.speech_ws_done_value), wire.doneValue) { change(wire.copy(doneValue = it)) }
        SpeechField(stringResource(R.string.speech_ws_error_path), wire.errorPath) { change(wire.copy(errorPath = it)) }
        SpeechField(stringResource(R.string.speech_ws_error_value), wire.errorValue) { change(wire.copy(errorValue = it)) }
        SpeechSwitch(stringResource(R.string.speech_ws_close_done), wire.closeCompletes) { change(wire.copy(closeCompletes = it)) }
    }
    SettingsDisclosure(stringResource(R.string.voice_connection_details)) {
        SpeechSwitch(stringResource(R.string.speech_ws_header_key), wire.sendKeyInHeader) { change(wire.copy(sendKeyInHeader = it)) }
        SpeechNumberField(stringResource(R.string.speech_ws_timeout), wire.timeoutMs / 1000, 0..86400) { change(wire.copy(timeoutMs = it * 1000)) }
        SpeechJsonField(stringResource(R.string.speech_ws_cancel), wire.cancelJson) { change(wire.copy(cancelJson = it)) }
        SpeechField(stringResource(R.string.speech_ws_id_path), wire.responseIdPath) { change(wire.copy(responseIdPath = it)) }
    }
}

@Composable
private fun SpeechNumberField(label: String, value: Long, range: IntRange, update: (Long) -> Unit) {
    var draft by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(draft, { text ->
        draft = text
        text.toLongOrNull()?.takeIf { it >= range.first && it <= range.last }?.let(update)
    }, label = { Text(label) }, singleLine = true,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
        modifier = Modifier.fillMaxWidth())
}

@Composable
private fun SpeechJsonField(label: String, value: String, update: (String) -> Unit) {
    val valid = value.isBlank() || runCatching { kotlinx.serialization.json.Json.parseToJsonElement(value) }.isSuccess
    OutlinedTextField(value, update, label = { Text(label) }, isError = !valid,
        minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun SpeechField(label: String, value: String, secret: Boolean = false, update: (String) -> Unit) {
    if (secret) SecretOutlinedTextField(value, update, label = { Text(label) })
    else OutlinedTextField(value, update, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth())
}
@Composable
private fun SpeechSwitch(label: String, value: Boolean, update: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = ForgeColors.TextPrimary); Switch(value, update)
    }
}
