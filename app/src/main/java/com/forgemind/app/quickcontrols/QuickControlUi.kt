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
fun QuickControlPinButton(id: String?, title: String) {
    val pin = LocalQuickControlPin.current
    if (id == null || pin == null) return
    val pinned = id in LocalQuickControlPinnedIds.current
    IconButton(onClick = { pin(id, title) }, modifier = Modifier.size(36.dp)) {
        Icon(FmIcons.Layers, quickText("Добавить быструю кнопку", "Add quick button"), Modifier.size(17.dp),
            tint = if (pinned) ForgeColors.AccentText else ForgeColors.TextTertiary)
    }
}

@Composable
fun QuickControlTitle(binding: QuickControlBinding, vm: MainViewModel? = null): String {
    val ru = quickRussian()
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
    val activeProvider = vm?.activeProviderId?.collectAsState()?.value
    val providerNames = providers.values.associate { it.providerId to it.customDisplayName.ifBlank { ProviderType.fromId(it.providerId).displayName } }
    val settingsList = remember(query, ru) {
        QuickSettingSchema.fields.filter { spec ->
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
    val available = if (isMcp) server != null else if (spec != null) value != null else QuickControlActions.isKnown(binding.id)
    val active = if (isMcp) server?.enabled == true else settingOn
    Surface(modifier.clickable(enabled = available, onClick = onActivate), shape = ForgeRadius.ShapeM,
        color = if (active) ForgeColors.AccentTint else ForgeColors.SurfaceElevated,
        border = BorderStroke(1.dp, if (active) ForgeColors.AccentText else ForgeColors.BorderSubtle)) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(server?.name ?: QuickControlTitle(binding), color = ForgeColors.TextPrimary, fontSize = ForgeType.Meta)
            Text(when {
                !available -> quickText("Недоступно", "Unavailable")
                isMcp || spec?.kind == QuickSettingKind.BOOLEAN -> if (active) quickText("Включено", "On") else quickText("Выключено", "Off")
                spec?.kind == QuickSettingKind.SECRET -> quickText("Защищённое поле", "Protected field")
                else -> quickText("Открыть", "Open")
            }, color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
        }
    }
}
