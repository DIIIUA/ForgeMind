package com.forgemind.app.quickcontrols

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.model.*
import com.forgemind.app.edge.edgeQuickActionLabel
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.*
import com.forgemind.app.ui.screens.settings.UI_THEME_PRESETS
import com.forgemind.app.ui.theme.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

val LocalQuickControlPin = staticCompositionLocalOf<((String, String) -> Unit)?> { null }
val LocalQuickControlPinnedIds = staticCompositionLocalOf<Set<String>> { emptySet() }

@Composable internal fun quickRussian(): Boolean = LocalConfiguration.current.locales[0].language == "ru"
@Composable internal fun quickText(ru: String, en: String) = if (quickRussian()) ru else en

@Composable
@Suppress("UNUSED_PARAMETER")
fun QuickControlPinButton(id: String?, title: String) {
    // Creation belongs to the explicit button catalogue/editor, never inline in settings.
}

@Composable
fun QuickControlTitle(binding: QuickControlBinding, vm: MainViewModel? = null): String {
    val ru = quickRussian()
    SpeechQuickField.parse(binding.id)?.let { field ->
        val voice=vm?.voiceSettings?.collectAsState()?.value
        val name=voice?.speechConnections?.firstOrNull {it.id==field.connectionId}?.name
            ?: return quickText("Подключение удалено","Connection removed")
        val label=stringResource(when(field.field) {"model"->R.string.voice_model;"voice"->R.string.voice_voice;else->R.string.settings_language_label})
        return "$name · $label"
    }
    val speechId = QuickControlActions.speechConnectionId(binding.id)
    if(speechId != null && vm != null) {
        val voice by vm.voiceSettings.collectAsState()
        return voice.speechConnections.firstOrNull { it.id == speechId }?.name ?: quickText("Подключение удалено", "Connection removed")
    }
    val mcpId = QuickControlActions.mcpServerId(binding.id)
    if (mcpId != null && vm != null) {
        val servers by vm.mcpServers.collectAsState(initial = emptyList())
        return servers.firstOrNull { it.id == mcpId }?.name ?: quickText("Сервер MCP недоступен", "MCP server unavailable")
    }
    return QuickControlActions.legacy(binding.id)?.let { edgeQuickActionLabel(it) }
        ?: QuickControlActions.mcpServerId(binding.id)?.let { quickText("Сервер MCP", "MCP server") }
        ?: QuickSettingSchema.find(binding.id)?.let { QuickControlLabels.title(it, ru) }
        ?: QuickChatAction.fromId(binding.id)?.let { if (ru) it.titleRu else it.titleEn }
        ?: quickText("Недоступная кнопка", "Unavailable button")
}

/** The picker selects a real setting/action address, never a whole-page substitute for a field. */
@Composable
fun QuickControlPicker(
    vm: MainViewModel?, onDismiss: () -> Unit,
    onChoose: (QuickControlBinding, String) -> Unit,
    onLegacyAction: ((EdgeQuickAction, String) -> Unit)? = null,
    initialSettings: Boolean = false,
    initialBinding: QuickControlBinding? = null
) {
    val ru = quickRussian()
    var settings by remember { mutableStateOf(initialSettings) }
    var query by remember { mutableStateOf("") }
    var expandedGroup by remember(settings) { mutableStateOf<String?>(null) }
    var target by remember { mutableStateOf(initialBinding?.takeIf { it.id.startsWith("setting:provider:") }?.targetId) }
    var chatTarget by remember { mutableStateOf(initialBinding?.takeIf { it.id.startsWith("chat:") }?.targetId) }
    val session = vm?.currentSession?.collectAsState()?.value
    val providers = vm?.providerConfigs?.collectAsState()?.value.orEmpty()
    val servers = vm?.mcpServers?.collectAsState(initial = emptyList())?.value.orEmpty()
    val voiceConnections = vm?.voiceSettings?.collectAsState()?.value?.speechConnections.orEmpty()
    val fieldLabels=mapOf("model" to stringResource(R.string.voice_model),"voice" to stringResource(R.string.voice_voice),"language" to stringResource(R.string.settings_language_label))
    val roleLabels=mapOf(SpeechConnectionKind.STT to stringResource(R.string.settings_stt_title),SpeechConnectionKind.TTS to stringResource(R.string.settings_tts_title),SpeechConnectionKind.REALTIME to stringResource(R.string.voice_handsfree_title))
    val activeProvider = vm?.activeProviderId?.collectAsState()?.value
    val providerNames = providers.values.associate { it.providerId to it.customDisplayName.ifBlank { ProviderType.fromId(it.providerId).displayName } }
    val settingsList = remember(query, ru) {
        QuickSettingSchema.fields.filter { spec ->
            if(SpeechQuickField.legacyBinding(QuickControlBinding(spec.id))!=null) return@filter false
            val group = if (ru) spec.family.titleRu else spec.family.titleEn
            query.isBlank() || (QuickControlLabels.title(spec, ru) + " " + group).contains(query, true)
        }.groupBy { it.family }
    }
    CompactFeatureDialog(quickText("Выбрать кнопку", "Choose a quick button"), onDismiss, scrollable = false) {
        ForgeSegmented(listOf(false to quickText("Кнопки", "Actions"), true to quickText("Настройки", "Settings")), settings, { settings = it })
        ForgeSearchField(query, { query = it }, quickText("Найти действие или настройку", "Find an action or setting"), quickText("Очистить поиск", "Clear search"))
        if (settings) {
            Text(quickText("Переключатели меняются сразу. Другие параметры открываются отдельно.",
                "Switches change immediately. Other settings open their own editor."), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 310.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if(settings && voiceConnections.isNotEmpty()) {
                item(key="speech-header") { Text(stringResource(R.string.speech_connections_title), color=ForgeColors.AccentText) }
                items(voiceConnections.filter { connection ->
                    (connection.name+" "+roleLabels[connection.kind]+" "+SpeechQuickField.available(connection).joinToString {fieldLabels[it.field].orEmpty()}).contains(query,true)
                }, key={ "speech:${it.id}" }) { connection ->
                    val expanded=query.isNotBlank() || expandedGroup=="speech:${connection.id}"
                    ListItem(headlineContent={Text(connection.name)}, supportingContent={Text(roleLabels[connection.kind].orEmpty())},
                        colors=ListItemDefaults.colors(containerColor=ForgeColors.SurfaceCard),
                        trailingContent={IconButton(onClick={expandedGroup=if(expandedGroup=="speech:${connection.id}") null else "speech:${connection.id}"}) {
                            Icon(FmIcons.ChevronDown,stringResource(R.string.speech_connection_edit),Modifier.size(18.dp))
                        }},
                        modifier=Modifier.clickable { onChoose(QuickControlBinding("speech:${connection.id}"),connection.name) })
                    if(expanded) SpeechQuickField.available(connection).forEach { field ->
                        val title=fieldLabels.getValue(field.field)
                        TextButton(onClick={onChoose(QuickControlBinding(field.id),"${connection.name} · $title")},modifier=Modifier.fillMaxWidth()) {
                            Text(title,Modifier.weight(1f));Icon(FmIcons.Add,null,Modifier.size(16.dp))
                        }
                    }
                }
            }
            if (settings && servers.isNotEmpty()) {
                item(key = "mcp-header") { Text(quickText("Мои MCP", "My MCP servers"), color = ForgeColors.AccentText) }
                items(servers.filter { it.name.contains(query, true) || "mcp".contains(query, true) }, key = { "mcp:${it.id}" }) { server ->
                    ListItem(headlineContent = { Text(server.name) }, supportingContent = { Text(quickText("Включить / выключить", "Enable / disable")) },
                        colors = ListItemDefaults.colors(containerColor = ForgeColors.SurfaceCard),
                        modifier = Modifier.clickable { onChoose(QuickControlBinding("mcp:${server.id}"), server.name) })
                }
            }
            if (settings) settingsList.forEach { (family, specs) ->
                val name = if (ru) family.titleRu else family.titleEn
                val expanded = query.isNotBlank() || expandedGroup == family.name
                item(key = "group:${family.name}") {
                    ListItem(headlineContent = { Text(name) }, trailingContent = { Text("${specs.size}", color = ForgeColors.TextTertiary) },
                        colors = ListItemDefaults.colors(containerColor = ForgeColors.SurfaceElevated),
                        modifier = Modifier.clickable { expandedGroup = if (expandedGroup == family.name) null else family.name })
                    if (expanded && family == QuickSettingFamily.PROVIDER && providers.isNotEmpty()) {
                        QuickChoice(
                            quickText("Подключение", "Connection"), target ?: "",
                            listOf("" to quickText("Активное подключение в настройках", "Active connection in settings")) + providerNames.toList(),
                            onSelect = { target = it.ifBlank { null } })
                    }
                }
                if (expanded) items(specs, key = { it.id }) { spec ->
                    val label = QuickControlLabels.title(spec, ru)
                    val type = when (spec.kind) {
                        QuickSettingKind.BOOLEAN -> quickText("Переключатель", "Switch")
                        QuickSettingKind.SECRET -> quickText("Защищённое поле", "Protected field")
                        QuickSettingKind.CHOICE -> quickText("Выбор", "Choice")
                        else -> quickText("Параметр", "Setting")
                    }
                    ListItem(headlineContent = { Text(label, fontSize = ForgeType.Body) }, supportingContent = { Text(type) },
                        colors = ListItemDefaults.colors(containerColor = ForgeColors.SurfaceCard),
                        modifier = Modifier.clickable {
                            onChoose(QuickControlBinding(spec.id, if (family == QuickSettingFamily.PROVIDER) target else null), label)
                        })
                }
            } else {
                item(key = "reconnect-all") {
                    val label = edgeQuickActionLabel(EdgeQuickAction.RECONNECT_ALL_STACK)
                    if (label.contains(query, true)) ListItem(headlineContent = { Text(label, color = ForgeColors.AccentText) },
                        supportingContent = { Text(quickText("Termux · SSH · MCP · службы", "Termux · SSH · MCP · services")) },
                        colors = ListItemDefaults.colors(containerColor = ForgeColors.AccentTint),
                        modifier = Modifier.clickable {
                            if (onLegacyAction != null) onLegacyAction(EdgeQuickAction.RECONNECT_ALL_STACK, label)
                            else onChoose(QuickControlBinding("action:RECONNECT_ALL_STACK"), label)
                        })
                }
                item {
                    Text(quickText("Действия чата", "Chat actions"), color = ForgeColors.AccentText)
                    val options = listOf("" to quickText("Текущий чат при нажатии", "Current chat when pressed")) +
                        listOfNotNull(session?.let { it.id to (if (ru) "Этот чат: ${it.title}" else "This chat: ${it.title}") }) +
                        listOfNotNull(chatTarget?.takeIf { it != session?.id }?.let { it to quickText("Ранее закреплённый чат", "Previously pinned chat") })
                    QuickChoice(quickText("Где выполнить", "Where to run"), chatTarget.orEmpty(), options) { chatTarget = it.ifBlank { null } }
                }
                items(QuickChatAction.entries.filter { (if (ru) it.titleRu else it.titleEn).contains(query, true) }, key = { it.id }) { action ->
                    val label = if (ru) action.titleRu else action.titleEn
                    ListItem(headlineContent = { Text(label) }, supportingContent = { Text(quickText("Текущий чат", "Current chat")) },
                        colors = ListItemDefaults.colors(containerColor = ForgeColors.SurfaceCard),
                        modifier = Modifier.clickable { onChoose(QuickControlBinding(action.id, chatTarget), label) })
                }
                run {
                    item { Text(quickText("Приложение и подключения", "App and connections"), color = ForgeColors.AccentText) }
                    items(EdgeQuickAction.entries.filter { it !in setOf(EdgeQuickAction.TOGGLE_DOCK_BUTTONS, EdgeQuickAction.RECONNECT_ALL_STACK) }, key = { "legacy:$it" }) { action ->
                        val label = edgeQuickActionLabel(action)
                        if (label.contains(query, true)) ListItem(headlineContent = { Text(label) },
                            colors = ListItemDefaults.colors(containerColor = ForgeColors.SurfaceCard),
                            modifier = Modifier.clickable { if (onLegacyAction != null) onLegacyAction(action, label) else onChoose(QuickControlBinding("action:${action.name}"), label) })
                    }
                }
            }
            if (settings && settingsList.isEmpty()) item { Text(quickText("Ничего не найдено", "No matches"), color = ForgeColors.TextSecondary) }
        }
    }
}

@Composable
private fun QuickChoice(title: String, selected: String, options: List<Pair<String, String>>, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text("$title: ${options.firstOrNull { it.first == selected }?.second ?: selected}", modifier = Modifier.weight(1f))
            Icon(FmIcons.ChevronDown, null, Modifier.size(16.dp))
        }
        DropdownMenu(expanded, { expanded = false }, modifier = Modifier.heightIn(max = 280.dp)) {
            options.forEach { (id, label) -> DropdownMenuItem(text = { Text(label) }, onClick = { onSelect(id); expanded = false }) }
        }
    }
}

/** A live, isolated editor backed by the original saved settings and their serializer. */
@Composable
fun QuickSettingPane(binding: QuickControlBinding, vm: MainViewModel, modifier: Modifier = Modifier) {
    SpeechQuickField.parse(binding.id)?.let { SpeechQuickFieldPane(it,vm,modifier);return }
    val spec = QuickSettingSchema.find(binding.id)
    if (spec == null) { Text(quickText("Эта настройка больше недоступна. Измените или удалите кнопку.", "This setting is unavailable. Edit or remove this button.")); return }
    val value by remember(vm, binding) { vm.observeQuickSetting(binding) }.collectAsState(initial = vm.quickSettingStore.read(binding))
    val scope = rememberCoroutineScope()
    val ru = quickRussian()
    val title = QuickControlLabels.title(spec, ru)
    var busy by remember(binding) { mutableStateOf(false) }
    var failed by remember(binding) { mutableStateOf(false) }
    val raw = value?.let { QuickSettingSchema.inputText(spec, it) }.orEmpty()
    // Deliberately not saveable: a protected value must never enter SavedState or the edge config.
    var draft by remember(binding) { mutableStateOf(raw) }
    var editing by remember(binding) { mutableStateOf(false) }
    LaunchedEffect(raw) { if (!editing) draft = raw }
    fun save(input: String) { scope.launch {
        busy = true; failed = false
        try { if (vm.commitQuickSetting(binding, input)) editing = false else failed = true }
        finally { busy = false }
    } }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, fontSize = ForgeType.Title, color = ForgeColors.TextPrimary)
        Text(if (spec.family == QuickSettingFamily.PROVIDER) quickText("Настройка подключения", "Connection setting")
            else quickText("Общая настройка · все чаты", "Global setting · all chats"), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
        if (value == null) {
            Text(quickText("Подключение удалено или недоступно. Выберите другое в редакторе кнопки.", "The connection is unavailable. Choose another in the button editor."), color = ForgeColors.AccentAmber)
            return@Column
        }
        when {
            spec.kind == QuickSettingKind.BOOLEAN -> ForgeSwitchRow(title, value?.jsonPrimitive?.booleanOrNull == true,
                enabled = !busy) { save(it.toString()) }
            spec.family == QuickSettingFamily.THEME && spec.path == "presetId" ->
                QuickChoice(title, raw, UI_THEME_PRESETS.map { it.id to it.title }) { save(it) }
            spec.kind == QuickSettingKind.CHOICE -> QuickChoice(title, raw,
                (if (spec.nullable) listOf("" to quickText("По умолчанию", "Default")) else emptyList()) +
                    spec.choices.map { it to QuickControlLabels.choice(it, ru) }) { save(it) }
            else -> {
                OutlinedTextField(value = draft, onValueChange = { draft = it; editing = true; failed = false }, label = { Text(title) },
                    enabled = !busy, modifier = Modifier.fillMaxWidth(), isError = failed,
                    minLines = if (spec.kind in listOf(QuickSettingKind.JSON, QuickSettingKind.STRING_LIST)) 3 else 1,
                    maxLines = 8, visualTransformation = if (spec.kind == QuickSettingKind.SECRET) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = if (spec.kind in listOf(QuickSettingKind.INTEGER, QuickSettingKind.DECIMAL)) KeyboardType.Decimal else KeyboardType.Text),
                    textStyle = LocalTextStyle.current.copy(color = ForgeColors.TextPrimary))
                if (spec.kind == QuickSettingKind.STRING_LIST) Text(quickText("По одному значению в строке", "One value per line"), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                if (spec.kind == QuickSettingKind.JSON) Text(quickText("Структурированное значение в формате JSON", "Structured JSON value"), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                Button(onClick = { save(draft) }, enabled = !busy && editing, modifier = Modifier.align(Alignment.End)) {
                    Text(if (busy) quickText("Сохранение…", "Saving…") else stringResource(R.string.action_save))
                }
            }
        }
        if (failed) Text(quickText("Не удалось сохранить. Проверьте формат и допустимый диапазон.", "Could not save. Check the format and allowed range."), color = ForgeColors.DangerRed, fontSize = ForgeType.Caption)
    }
}

@Composable
fun QuickControlTile(binding: QuickControlBinding, vm: MainViewModel, onActivate: () -> Unit, modifier: Modifier = Modifier) {
    val spec = QuickSettingSchema.find(binding.id)
    val value by remember(binding) { vm.observeQuickSetting(binding) }.collectAsState(initial = vm.quickSettingStore.read(binding))
    val settingOn = spec?.kind == QuickSettingKind.BOOLEAN && value?.jsonPrimitive?.booleanOrNull == true
    val servers by vm.mcpServers.collectAsState(initial = emptyList())
    val mcpId = QuickControlActions.mcpServerId(binding.id)
    val server = servers.firstOrNull { it.id == mcpId }
    val isMcp = mcpId != null
    val voice by vm.voiceSettings.collectAsState()
    val speechId = QuickControlActions.speechConnectionId(binding.id)
    val speech = voice.speechConnections.firstOrNull { it.id == speechId }
    val field = SpeechQuickField.parse(binding.id)
    val available = if(field!=null) voice.speechConnections.any {it.id==field.connectionId} else if(speechId != null) speech != null else if (isMcp) server != null else if (spec != null) value != null else QuickControlActions.isKnown(binding.id)
    val active = if(speechId != null) speech?.let { SpeechConnections.isSelected(voice,it) } == true else if (isMcp) server?.enabled == true else settingOn
    Surface(modifier.clickable(enabled = available, onClick = onActivate), shape = ForgeRadius.ShapeM,
        color = if (active) ForgeColors.AccentTint else ForgeColors.SurfaceElevated,
        border = BorderStroke(1.dp, if (active) ForgeColors.AccentText else ForgeColors.BorderSubtle)) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(speech?.name ?: server?.name ?: QuickControlTitle(binding, vm), color = ForgeColors.TextPrimary, fontSize = ForgeType.Meta)
            Text(when {
                !available -> quickText("Недоступно", "Unavailable")
                speechId != null -> stringResource(if(active) R.string.speech_connection_selected else R.string.speech_connection_use)
                isMcp || spec?.kind == QuickSettingKind.BOOLEAN -> if (active) quickText("Включено", "On") else quickText("Выключено", "Off")
                spec?.kind == QuickSettingKind.SECRET -> quickText("Защищённое поле", "Protected field")
                else -> quickText("Открыть", "Open")
            }, color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
        }
    }
}

@Composable
private fun SpeechQuickFieldPane(field:SpeechQuickField,vm:MainViewModel,modifier:Modifier) {
    val voice by vm.voiceSettings.collectAsState()
    val entry=voice.speechConnections.firstOrNull {it.id==field.connectionId}
    if(entry==null) {Text(stringResource(R.string.speech_connection_unavailable));return}
    var draft by remember(entry) {mutableStateOf(field.read(entry))}
    var saving by remember {mutableStateOf(false)}
    var loading by remember {mutableStateOf(false)}
    var catalog by remember(entry) {mutableStateOf(com.forgemind.app.voice.realtime.VoiceCatalogList())}
    val scope=rememberCoroutineScope()
    val label=stringResource(when(field.field) {"model"->R.string.voice_model;"voice"->R.string.voice_voice;else->R.string.settings_language_label})
    Column(modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(entry.name,color=ForgeColors.TextPrimary)
        if(field.field=="language") OutlinedTextField(draft,{draft=it},label={Text(label)},modifier=Modifier.fillMaxWidth(),singleLine=true)
        else {
            VoiceCatalogField(label,draft,catalog,loading,voices=field.field=="voice",pinId=null,pinTitle=label) {draft=it}
            OutlinedButton(enabled=!loading,onClick={ loading=true;scope.launch {
                try {
                    val state=SpeechConnections.apply(voice,entry,vm.speechConnectionCredentials(entry.id))
                    catalog=if(entry.kind==SpeechConnectionKind.REALTIME) {
                        val profile=state.realtimeProfile()
                        val config=vm.realtimeConfig(state,vm.speechConnectionCredentials(entry.id).key)
                        if(config==null) com.forgemind.app.voice.realtime.VoiceCatalogList(issue="connection_missing") else {
                            val loaded=com.forgemind.app.voice.realtime.RealtimeVoiceCatalog().load(profile,config)
                            if(field.field=="voice") loaded.second else loaded.first
                        }
                    } else com.forgemind.app.voice.SpeechHttpCatalog().load(com.forgemind.app.voice.SpeechHttpRequest.endpoint(state,
                        if(entry.kind==SpeechConnectionKind.STT) SpeechEndpointRole.STT else SpeechEndpointRole.TTS),field.field=="voice")
                } catch(cancelled:kotlinx.coroutines.CancellationException) {throw cancelled}
                catch(_:Exception) {catalog=com.forgemind.app.voice.realtime.VoiceCatalogList(issue="catalog_unavailable")}
                finally { loading=false }
            } }) {Text(stringResource(R.string.voice_catalog_refresh))}
        }
        Button(enabled=!saving && draft!=field.read(entry),onClick={
            val current=vm.voiceSettings.value.speechConnections.firstOrNull {it.id==entry.id} ?: return@Button
            saving=true
            val keys=vm.speechConnectionCredentials(current.id)
            vm.saveSpeechConnection(field.patch(current,draft),keys,false,before=current,beforeCredentials=keys) {saving=false}
        },modifier=Modifier.align(Alignment.End)) {Text(stringResource(R.string.action_save))}
    }
}
