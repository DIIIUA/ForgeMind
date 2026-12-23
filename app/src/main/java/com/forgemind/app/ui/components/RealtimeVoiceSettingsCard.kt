package com.forgemind.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.forgemind.app.R
import com.forgemind.app.data.model.*
import com.forgemind.app.quickcontrols.QuickControlPinButton
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.theme.*
import com.forgemind.app.voice.realtime.*
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RealtimeVoiceSettingsCard(vm: MainViewModel, onOpenCredentials: (() -> Unit)? = null,
    externalValue: VoiceSettings? = null, externalKey: String? = null,
    onExternalChange: ((VoiceSettings) -> Unit)? = null, onExternalKeyChange: ((String) -> Unit)? = null, quickConnectionId: String? = null) {
    if (externalValue == null) {
        com.forgemind.app.ui.screens.settings.SpeechConnectionList(vm, SpeechConnectionKind.REALTIME, onOpenCredentials)
        return
    }
    val providers by vm.providerConfigs.collectAsState()
    val test by vm.realtimeConnectionTest.collectAsState()
    val loadedCatalog by vm.realtimeVoiceCatalog.collectAsState()
    val draft = externalValue
    val profile = draft.realtimeProfile()
    val ownKey = externalKey.orEmpty()
    val independent = profile.credentialSource == RealtimeCredentialSource.INDEPENDENT
    val catalogTarget = RealtimeVoiceCatalog.target(profile, vm.realtimeConfig(draft, ownKey))
    val catalog = loadedCatalog.takeIf { it.target == catalogTarget }
        ?: RealtimeCatalogState(voices = RealtimeVoiceCatalog.initialVoices(profile))
    LaunchedEffect(draft.handsFreeBackend, catalogTarget) {
        if (draft.handsFreeBackend == HandsFreeBackend.REALTIME && profile.endpoint.isNotBlank()) {
            delay(400) // Do not issue a request on every keystroke while editing a server address.
            vm.loadRealtimeVoiceCatalog(draft, independentKey = ownKey)
        }
    }
    val update = { value: RealtimeVoiceProfile -> onExternalChange?.invoke(draft.withRealtimeProfile(value)); vm.clearRealtimeVoiceTest() }
    Surface(color = ForgeColors.SurfaceCard, shape = ForgeRadius.ShapeM,
        border = BorderStroke(1.dp, ForgeColors.BorderHighlight), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.voice_handsfree_title), Modifier.weight(1f),
                    color = ForgeColors.TextPrimary, fontSize = ForgeType.Body, fontWeight = FontWeight.SemiBold)
                QuickControlPinButton("chat:hands_free", stringResource(R.string.voice_handsfree_title))
            }
            if (RealtimeVoiceCatalog.isOpenRouter(profile)) Text(stringResource(R.string.voice_openrouter_catalog_hint),
                color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
            Text(stringResource(if (draft.handsFreeBackend == HandsFreeBackend.STANDARD) R.string.voice_standard_hint else R.string.voice_realtime_hint),
                color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
            if (draft.handsFreeBackend == HandsFreeBackend.REALTIME) {
                VoiceChoice(stringResource(R.string.voice_credential_source), profile.credentialSource.name,
                    listOf(RealtimeCredentialSource.INDEPENDENT.name to stringResource(R.string.voice_own_connection),
                        RealtimeCredentialSource.LINKED_PROVIDER.name to stringResource(R.string.voice_linked_connection))) {
                    update(profile.copy(credentialSource = RealtimeCredentialSource.valueOf(it)))
                }
                if (independent) {
                    SecretOutlinedTextField(ownKey, { onExternalKeyChange?.invoke(it); vm.clearRealtimeVoiceTest() },
                        label = { Text(stringResource(R.string.voice_own_key)) }, singleLine = true,
                        modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.voice_own_key_hint), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
                } else {
                VoiceChoice(stringResource(R.string.voice_credentials_connection), profile.connectionId,
                    providers.values.map { it.providerId to it.customDisplayName.ifBlank { ProviderType.findById(it.providerId)?.displayName ?: it.providerId } }) {
                    update(profile.copy(connectionId = it))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.voice_credentials_hint), Modifier.weight(1f), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
                    TextButton(onClick = { onOpenCredentials?.invoke() ?: vm.openSettingsTab("PROVIDERS") }) { Text(stringResource(R.string.chat_api_keys_cta), fontSize = ForgeType.Caption) }
                }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.voice_catalog_hint), Modifier.weight(1f),
                        color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
                    if (catalog.loading) CircularProgressIndicator(Modifier.padding(8.dp).size(18.dp), strokeWidth = 2.dp)
                    IconButton(onClick = { vm.loadRealtimeVoiceCatalog(draft, force = true, independentKey = ownKey) },
                        enabled = !catalog.loading && profile.endpoint.isNotBlank()) {
                        Icon(FmIcons.Refresh, stringResource(R.string.voice_catalog_refresh), Modifier.size(19.dp), tint = ForgeColors.AccentText)
                    }
                }
                VoiceCatalogField(stringResource(R.string.voice_model), profile.model, catalog.models,
                    loading = catalog.loading, pinId = quickConnectionId?.let {"speech-field:$it:model"}, pinTitle = "${draft.realtimeProvider} · ${stringResource(R.string.voice_model)}") {
                    update(profile.copy(model = it))
                }
                VoiceCatalogField(stringResource(R.string.voice_voice), profile.voice, catalog.voices,
                    loading = catalog.loading, voices = true, pinId = quickConnectionId?.let {"speech-field:$it:voice"}, pinTitle = "${draft.realtimeProvider} · ${stringResource(R.string.voice_voice)}") {
                    update(profile.copy(voice = it))
                }
                SettingsDisclosure(title = stringResource(R.string.voice_connection_details)) {
                    VoiceChoice(stringResource(R.string.voice_protocol), profile.protocol.name,
                        RealtimeVoiceProtocol.entries.map { it.name to when (it) {
                            RealtimeVoiceProtocol.OPENAI_REALTIME -> "OpenAI Realtime"
                            RealtimeVoiceProtocol.OPENAI_LEGACY -> "OpenAI Realtime (legacy)"
                            RealtimeVoiceProtocol.AZURE_REALTIME -> "Azure OpenAI Realtime"
                            RealtimeVoiceProtocol.GEMINI_LIVE -> "Gemini Live"
                            RealtimeVoiceProtocol.GROK_VOICE -> "Grok Voice"
                        } }) { update(profile.copy(protocol = RealtimeVoiceProtocol.valueOf(it))) }
                    OutlinedTextField(profile.endpoint, { update(profile.copy(endpoint = it)) },
                        label = { Text(stringResource(R.string.voice_endpoint)) }, modifier = Modifier.fillMaxWidth(), maxLines = 3)
                    OutlinedTextField(profile.modelsCatalogUrl, { update(profile.copy(modelsCatalogUrl = it)) },
                        label = { Text(stringResource(R.string.voice_models_catalog_url)) },
                        placeholder = { Text(stringResource(R.string.voice_catalog_auto)) }, modifier = Modifier.fillMaxWidth(), maxLines = 2)
                    OutlinedTextField(profile.voicesCatalogUrl, { update(profile.copy(voicesCatalogUrl = it)) },
                        label = { Text(stringResource(R.string.voice_voices_catalog_url)) },
                        placeholder = { Text(stringResource(R.string.voice_catalog_auto)) }, modifier = Modifier.fillMaxWidth(), maxLines = 2)
                    VoiceChoice(stringResource(R.string.voice_auth), profile.auth.name,
                        RealtimeVoiceAuth.entries.map { it.name to when (it) {
                            RealtimeVoiceAuth.BEARER -> "Bearer"; RealtimeVoiceAuth.API_KEY_HEADER -> "api-key (Azure)"
                            RealtimeVoiceAuth.GOOGLE_KEY -> "Google API key"; RealtimeVoiceAuth.GOOGLE_EPHEMERAL -> "Google ephemeral token"
                            RealtimeVoiceAuth.CUSTOM_HEADER -> stringResource(R.string.voice_auth_header)
                            RealtimeVoiceAuth.NONE -> stringResource(R.string.voice_auth_none)
                        } }) { update(profile.copy(auth = RealtimeVoiceAuth.valueOf(it))) }
                    if (profile.auth == RealtimeVoiceAuth.CUSTOM_HEADER) OutlinedTextField(profile.authHeader,
                        { update(profile.copy(authHeader = it)) }, label = { Text(stringResource(R.string.voice_auth_header)) },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    if (profile.protocol in setOf(RealtimeVoiceProtocol.OPENAI_REALTIME, RealtimeVoiceProtocol.OPENAI_LEGACY, RealtimeVoiceProtocol.AZURE_REALTIME))
                        OutlinedTextField(profile.transcriptionModel, { update(profile.copy(transcriptionModel = it)) },
                            label = { Text(stringResource(R.string.voice_transcription_model)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                SettingsDisclosure(stringResource(R.string.live_context_title)) {
                    RealtimeContextEditor(profile.context,profile) {update(profile.copy(context=it))}
                    Text(stringResource(R.string.live_context_apply_hint),style=MaterialTheme.typography.bodySmall,color=ForgeColors.TextSecondary)
                }
                Text(stringResource(R.string.voice_ws_hint), color = ForgeColors.TextTertiary, fontSize = ForgeType.Caption)
                test?.let { Text(it, fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (draft.handsFreeBackend == HandsFreeBackend.REALTIME) OutlinedButton(
                    enabled = profile.model.isNotBlank() && profile.endpoint.isNotBlank() && test != "…",
                    onClick = { vm.testRealtimeVoice(draft, if (independent) ownKey else null) }) { Text(stringResource(R.string.voice_test_connection)) }
            }
        }
    }
}

@Composable
internal fun VoiceCatalogField(label: String, value: String, list: VoiceCatalogList, loading: Boolean,
    voices: Boolean = false, pinId: String?, pinTitle: String, onSelect: (String) -> Unit) {
    var showList by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        OutlinedTextField(value, onSelect, label = { Text(label) }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    QuickControlPinButton(pinId, pinTitle)
                    IconButton(onClick = { showList = true }) {
                        Icon(FmIcons.ChevronDown, stringResource(R.string.voice_catalog_choose), Modifier.size(20.dp), tint = ForgeColors.AccentText)
                    }
                }
            })
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(when {
                loading -> stringResource(R.string.voice_catalog_loading)
                list.source == VoiceCatalogSource.API && !list.complete -> stringResource(R.string.voice_catalog_partial_fmt, list.options.size)
                list.source == VoiceCatalogSource.API -> stringResource(R.string.voice_catalog_api_fmt, list.options.size)
                list.source == VoiceCatalogSource.BUILTIN -> stringResource(R.string.voice_catalog_builtin_fmt, list.options.size)
                else -> stringResource(R.string.voice_catalog_manual)
            }, Modifier.weight(1f), color = ForgeColors.TextTertiary, fontSize = ForgeType.Caption)
            TextButton(onClick = { showList = true }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                Text(stringResource(R.string.voice_catalog_choose), fontSize = ForgeType.Caption)
            }
        }
        if (list.issue != null && !loading) Text(voiceCatalogIssueText(list.issue),
            color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
    }
    if (showList) VoiceCatalogPicker(label, value, list.options, voices, { showList = false }) {
        showList = false; onSelect(it)
    }
}

/** Only a fixed message and a validated HTTP code reach the UI; never a server body/exception. */
@Composable
internal fun voiceCatalogIssueText(issue: String): String {
    val code = Regex("^(?:catalog_)?http_([1-5][0-9]{2})$").matchEntire(issue)?.groupValues?.get(1)?.toIntOrNull()
    if(code != null) return stringResource(R.string.speech_catalog_http_error, code) + " " + stringResource(when(code) {
        401,403 -> R.string.speech_catalog_denied
        404,405,501 -> R.string.speech_catalog_path_error
        in 300..399 -> R.string.speech_catalog_redirect
        else -> R.string.speech_catalog_service_error
    })
    return stringResource(when(issue) {
        "key_missing", "connection_missing" -> R.string.voice_catalog_key_needed
        "ephemeral" -> R.string.voice_catalog_ephemeral
        "openrouter_protocol" -> R.string.voice_openrouter_protocol
        "catalog_dns" -> R.string.speech_catalog_dns
        "catalog_connect", "catalog_network_io" -> R.string.speech_catalog_network
        "timeout", "catalog_timeout" -> R.string.speech_catalog_timeout
        "catalog_tls_trust", "catalog_tls_handshake" -> R.string.speech_catalog_tls
        "catalog_invalid_json" -> R.string.speech_catalog_json
        "catalog_invalid_config" -> R.string.speech_catalog_config
        "catalog_empty" -> R.string.speech_catalog_empty
        "catalog_voices_unpublished" -> R.string.speech_catalog_voices_unpublished
        "catalog_partial" -> R.string.speech_catalog_partial
        "catalog_not_available" -> R.string.speech_catalog_no_route
        else -> R.string.voice_catalog_failed
    })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceCatalogPicker(title: String, selected: String, options: List<VoiceCatalogOption>,
    voices: Boolean, onClose: () -> Unit, onSelect: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var femaleOnly by remember { mutableStateOf(false) }
    var highOnly by remember { mutableStateOf(false) }
    val filtered = remember(options, query, femaleOnly, highOnly) { options.filter {
        it.matches(query) && (!femaleOnly || it.gender == "female") && (!highOnly || it.pitch == "high")
    } }
    CompactFeatureDialog(title, onClose, scrollable = false) {
        OutlinedTextField(query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(stringResource(R.string.voice_catalog_search)) },
            leadingIcon = { Icon(FmIcons.Search, null, Modifier.size(18.dp)) })
        if (voices) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (options.any { it.gender == "female" }) FilterChip(femaleOnly, { femaleOnly = !femaleOnly },
                label = { Text(stringResource(R.string.voice_catalog_female)) })
            if (options.any { it.pitch == "high" }) FilterChip(highOnly, { highOnly = !highOnly },
                label = { Text(stringResource(R.string.voice_catalog_high)) })
        }
        Text(stringResource(R.string.voice_catalog_found_fmt, filtered.size), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
        if (filtered.isEmpty()) Text(stringResource(R.string.voice_catalog_empty), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
        else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 330.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            items(filtered, key = { it.id }) { option ->
                Surface(color = if (option.id == selected) ForgeColors.AccentTint else ForgeColors.SurfaceCard,
                    shape = ForgeRadius.ShapeM, modifier = Modifier.fillMaxWidth().clickable { onSelect(option.id) }) {
                    Row(Modifier.padding(horizontal = 10.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(option.name, color = ForgeColors.TextPrimary, fontSize = ForgeType.Body, fontWeight = FontWeight.Medium)
                            if (option.name != option.id) Text(option.id, color = ForgeColors.TextTertiary, fontSize = ForgeType.Caption)
                            val tags = listOfNotNull(
                                if (option.gender == "female") stringResource(R.string.voice_catalog_female) else null,
                                if (option.pitch == "high") stringResource(R.string.voice_catalog_high) else null)
                            if (tags.isNotEmpty()) Text(tags.joinToString(" · "), color = ForgeColors.AccentText, fontSize = ForgeType.Caption)
                            if (option.description.isNotBlank()) Text(option.description, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun VoiceChoice(label: String, value: String, choices: List<Pair<String, String>>, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
        Box {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth(),
                shape = ForgeRadius.ShapeM, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                Text(choices.firstOrNull { it.first == value }?.second ?: value.ifBlank { "—" },
                    Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, color = ForgeColors.TextPrimary)
                Icon(FmIcons.Settings, null, Modifier.size(16.dp), tint = ForgeColors.TextSecondary)
            }
            DropdownMenu(expanded, { expanded = false }) {
                choices.forEach { (id, text) -> DropdownMenuItem(text = { Text(text) },
                    onClick = { expanded = false; onSelect(id) }) }
            }
        }
    }
}
