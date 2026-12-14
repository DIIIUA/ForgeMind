package com.forgemind.app.ui.screens.settings

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import com.forgemind.app.ui.components.StatusDot
import com.forgemind.app.ui.theme.ForgeType
import android.util.Base64
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.annotation.StringRes
import com.forgemind.app.R
import com.forgemind.app.bridge.TermuxBridge
import com.forgemind.app.bridge.WorkspaceManager
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.db.SshProfileEntity
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.AppInterfaceMode
import com.forgemind.app.data.model.ContextWindowResolver
import com.forgemind.app.edge.EdgeWorkspaceService
import com.forgemind.app.data.model.McpTransport
import com.forgemind.app.data.model.ThemePalettes
import com.forgemind.app.data.model.ProviderAuthMode
import com.forgemind.app.data.model.ProviderCategory
import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ProviderType
import com.forgemind.app.data.model.SearchEngineType
import com.forgemind.app.data.model.SearchSettings
import com.forgemind.app.data.model.SttProviderType
import com.forgemind.app.data.model.TtsProviderType
import com.forgemind.app.data.model.UiThemeSettings
import com.forgemind.app.data.model.VoiceInterruptMode
import com.forgemind.app.data.model.VoiceSettings
import com.forgemind.app.data.model.WireProtocol
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.i18n.AppLanguage
import com.forgemind.app.llm.ConnectionTestResult
import com.forgemind.app.llm.DiscoveredLanAiServer
import com.forgemind.app.llm.LlmHttpFactory
import com.forgemind.app.llm.ModelScanner
import com.forgemind.app.mcp.ForgeMcpHostServer
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.ForgeActionPill
import com.forgemind.app.ui.components.ForgeBadge
import com.forgemind.app.ui.components.ForgeGroup
import com.forgemind.app.ui.components.ForgeGroupTitle
import com.forgemind.app.ui.components.ForgeNavRow
import com.forgemind.app.ui.components.ForgePageHeader
import com.forgemind.app.ui.components.ForgeRowDivider
import com.forgemind.app.ui.components.ForgeSearchField
import com.forgemind.app.ui.components.ForgeSwitchRow
import com.forgemind.app.ui.theme.ForgeSpace
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.VerticalAlignBottom
import com.forgemind.app.ui.components.ForgeIconButton
import com.forgemind.app.ui.components.ModelSelectorButton
import com.forgemind.app.ui.components.copyToClipboard
import com.forgemind.app.ui.formatSafTreeLabelLocalized
import com.forgemind.app.ui.localizedLabel
import com.forgemind.app.ui.localizedName
import com.forgemind.app.ui.localizedSubtitle
import com.forgemind.app.ui.resolvedDisplayName
import com.forgemind.app.ui.resolvedSubtitle
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.MonoFont
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import kotlin.math.roundToInt
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.FmIcons

private enum class SettingsTab(@StringRes val labelRes: Int) {
    RECONNECT_CENTER(R.string.settings_tab_reconnect_center),
    PERMISSIONS_RECOVERY(R.string.settings_tab_permissions_recovery),
    PROVIDERS(R.string.settings_tab_providers),
    USAGE_BUDGET(R.string.settings_tab_usage_budget),
    CREDENTIALS(R.string.credentials_title),
    SKILLS(R.string.skills_title),
    LOCAL_AI(R.string.settings_tab_local_ai),
    MEDIA_GEN(R.string.settings_tab_media_gen),
    ENVIRONMENTS(R.string.settings_tab_envs),
    TERMUX_SETUP(R.string.settings_tab_termux_setup),
    EDGE_WORKSPACE(R.string.settings_tab_edge_workspace),
    THEME(R.string.settings_tab_theme),
    VOICE(R.string.settings_tab_voice),
    MCP(R.string.settings_tab_mcp),
    MCP_HOST(R.string.settings_tab_mcp_host),
    /** Old name kept for deep links and edge windows; opens the permissions page. */
    AGENT_WEB(R.string.settings_tab_agent_permissions),
    AGENT_PERMISSIONS(R.string.settings_tab_agent_permissions),
    AGENT_CONTEXT(R.string.settings_tab_agent_context),
    AGENT_PROMPT(R.string.settings_tab_agent_prompt),
    WEB_SEARCH(R.string.settings_tab_web_search),
    SCREEN_CONTROL(R.string.settings_tab_screen_control),
    CHAT_READING(R.string.settings_tab_chat_reading),
    STORAGE(R.string.settings_tab_storage),
    BACKUPS(R.string.settings_tab_backups),
    LICENSE(R.string.settings_tab_license),
    LANGUAGE(R.string.settings_language),
    ASSISTANTS(R.string.chat_menu_assistants),
    MEMORY(R.string.chat_menu_memory),
    SCHEDULES(R.string.chat_menu_schedules),
    API_JOURNAL(R.string.api_journal_title)
}

@Composable
fun SettingsScreen(
    vm: MainViewModel,
    onExportZip: () -> Unit,
    onImportZip: () -> Unit,
    onPickSafFolder: () -> Unit,
    onLanguageChanged: () -> Unit = {},
    onHideToDesktop: () -> Unit = {},
    initialTabName: String? = null,
    pinnedMode: Boolean = false
) {
    val config by vm.edgeWorkspaceConfig.collectAsState()
    var catalog by remember { mutableStateOf(false) }
    androidx.compose.runtime.CompositionLocalProvider(
        com.forgemind.app.quickcontrols.LocalQuickControlPin provides { id, title ->
            vm.pinQuickControl(com.forgemind.app.data.model.QuickControlBinding(id), title)
        },
        com.forgemind.app.quickcontrols.LocalQuickControlPinnedIds provides config.triggers.mapNotNull { it.quickControl?.id }.toSet()
    ) {
        Column(Modifier.fillMaxSize()) {
            TextButton(onClick = { catalog = true }, modifier = Modifier.align(Alignment.End).height(36.dp)) {
                Icon(FmIcons.Layers, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(com.forgemind.app.quickcontrols.quickText("Добавить быструю кнопку", "Add quick button"), fontSize = ForgeType.Caption)
            }
            Box(Modifier.weight(1f)) {
                SettingsScreenBody(vm, onExportZip, onImportZip, onPickSafFolder, onLanguageChanged,
                    onHideToDesktop, initialTabName, pinnedMode)
            }
        }
        if (catalog) com.forgemind.app.quickcontrols.QuickControlPicker(vm, onDismiss = { catalog = false },
            onChoose = { binding, title -> vm.pinQuickControl(binding, title); catalog = false })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsScreenBody(
    vm: MainViewModel,
    onExportZip: () -> Unit,
    onImportZip: () -> Unit,
    onPickSafFolder: () -> Unit,
    onLanguageChanged: () -> Unit = {},
    onHideToDesktop: () -> Unit = {},
    initialTabName: String? = null,
    pinnedMode: Boolean = false
) {
    val resolvedInitialTab = remember(initialTabName) {
        initialTabName?.let { req ->
            SettingsTab.entries.firstOrNull { it.name.equals(req, ignoreCase = true) }
                ?.takeUnless { it == SettingsTab.LICENSE && com.forgemind.app.BuildConfig.PLAY_STORE_BUILD }
        }
    }
    val pinnedRootTab = if (pinnedMode) resolvedInitialTab else null
    // null = the grouped root list; a tab = its own page with a back button (redesign).
    var activeTab by rememberSaveable(initialTabName) {
        mutableStateOf(resolvedInitialTab)
    }
    val pendingSettingsTab by vm.pendingSettingsTab.collectAsState()
    LaunchedEffect(pendingSettingsTab, pinnedMode) {
        if (pinnedMode) return@LaunchedEffect
        val requested = pendingSettingsTab
        if (!requested.isNullOrBlank()) {
            if (requested == "__ROOT__") {
                activeTab = null
            } else {
                SettingsTab.entries.firstOrNull { it.name.equals(requested, ignoreCase = true) }
                    ?.takeUnless { it == SettingsTab.LICENSE && com.forgemind.app.BuildConfig.PLAY_STORE_BUILD }
                    ?.let { activeTab = it }
            }
            vm.consumePendingSettingsTab()
        }
    }
    val edgeWorkspaceConfig by vm.edgeWorkspaceConfig.collectAsState()
    val isEdgeWorkspaceRunning by EdgeWorkspaceService.isRunning.collectAsState()
    val appLanguageCode by vm.appLanguage.collectAsState()
    var showLanguageDialog by remember { mutableStateOf(false) }
    var showAssistantsDialog by remember { mutableStateOf(false) }
    var showMemoryDialog by remember { mutableStateOf(false) }
    val activeLang = AppLanguage.fromCode(appLanguageCode)
    val mcpServersState by vm.mcpServers.collectAsState()
    val sshProfilesState by vm.sshProfiles.collectAsState()
    val connectedSshState by vm.connectedSshProfileIds.collectAsState()
    val licenseState by vm.licenseState.collectAsState()
    val context = LocalContext.current
    val versionName = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
    }

    val isTopSettingsWindow = com.forgemind.app.ui.components.LocalEdgeWindowIsTop.current
    BackHandler(enabled = isTopSettingsWindow && activeTab != null && activeTab != pinnedRootTab) {
        activeTab = pinnedRootTab
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ForgeColors.BgDeep)
    ) {
        if (showLanguageDialog) {
            AlertDialog(
                onDismissRequest = { showLanguageDialog = false },
                containerColor = ForgeColors.SurfaceCard,
                title = { Text(stringResource(R.string.settings_lang_dialog_title), fontSize = ForgeType.Title, fontWeight = FontWeight.SemiBold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.settings_lang_subtitle),
                            fontSize = ForgeType.Meta,
                            color = ForgeColors.TextSecondary
                        )
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            items(AppLanguage.entries, key = { it.code }) { lang ->
                                val isSelected = lang == activeLang
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .clip(ForgeRadius.ShapeS)
                                        .background(if (isSelected) ForgeColors.AccentTint else Color.Transparent)
                                        .clickable {
                                            vm.setAppLanguage(lang.code)
                                            showLanguageDialog = false
                                            onLanguageChanged()
                                        }
                                        .padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = if (lang == AppLanguage.SYSTEM) stringResource(R.string.settings_lang_system) else lang.displayName,
                                        fontSize = ForgeType.Body,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isSelected) ForgeColors.AccentText else ForgeColors.TextPrimary
                                    )
                                    if (isSelected) {
                                        Icon(FmIcons.Check, contentDescription = null, tint = ForgeColors.AccentText, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showLanguageDialog = false }) {
                        Text(stringResource(R.string.action_close))
                    }
                }
            )
        }

        if (showAssistantsDialog) {
            com.forgemind.app.ui.screens.chat.AssistantProfilesDialog(vm) { showAssistantsDialog = false }
        }
        if (showMemoryDialog) {
            com.forgemind.app.ui.screens.chat.MemoryManagerDialog(vm) { showMemoryDialog = false }
        }

        val tab = activeTab
        if (tab == null) {
            SettingsHub(
                vm = vm,
                activeLang = activeLang,
                versionName = versionName,
                onOpen = { activeTab = it },
                onLanguage = { showLanguageDialog = true },
                onAssistants = { activeTab = SettingsTab.ASSISTANTS },
                onMemory = { activeTab = SettingsTab.MEMORY }
            )
        } else {
            val tabTitle = stringResource(tab.labelRes)
            if (pinnedMode && tab == pinnedRootTab) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .padding(horizontal = ForgeSpace.Gutter),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = tabTitle,
                        fontSize = ForgeType.Title,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                ForgePageHeader(
                    title = tabTitle,
                    onBack = { activeTab = pinnedRootTab },
                    backDescription = stringResource(R.string.action_back),
                    actions = {
                        ForgeIconButton(
                            icon = FmIcons.Layers,
                            contentDescription = stringResource(R.string.settings_pin_to_edge),
                            onClick = { vm.pinSettingsTabToEdge(tab.name, tabTitle) }
                        )
                    }
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = ForgeSpace.Gutter, vertical = ForgeSpace.M),
                verticalArrangement = Arrangement.spacedBy(ForgeSpace.S)
            ) {
                when (tab) {
                    SettingsTab.RECONNECT_CENTER -> ConnectionCenterPane(
                        vm = vm,
                        onOpenTab = { targetName ->
                            SettingsTab.entries.firstOrNull { it.name.equals(targetName, ignoreCase = true) }
                                ?.takeUnless { it == SettingsTab.LICENSE && com.forgemind.app.BuildConfig.PLAY_STORE_BUILD }
                                ?.let { activeTab = it }
                        }
                    )
                    SettingsTab.PERMISSIONS_RECOVERY -> PermissionsRecoveryPane(vm)
                    SettingsTab.PROVIDERS -> ProvidersSettingsPane(vm)
                    SettingsTab.USAGE_BUDGET -> UsageBudgetSettingsPane(
                        vm = vm,
                        onOpenApiJournal = { activeTab = SettingsTab.API_JOURNAL }
                    )
                    SettingsTab.CREDENTIALS -> CredentialsSettingsPane(vm)
                    SettingsTab.SKILLS -> SkillsSettingsPane(vm)
                    SettingsTab.LOCAL_AI -> LocalAiSettingsPane(vm)
                    SettingsTab.MEDIA_GEN -> MediaEndpointsSettingsPane(vm)
                    SettingsTab.ENVIRONMENTS -> EnvironmentsSettingsPane(
                        vm = vm,
                        onPickSafFolder = onPickSafFolder,
                        onOpenTermuxSetup = { activeTab = SettingsTab.TERMUX_SETUP }
                    )
                    SettingsTab.TERMUX_SETUP -> TermuxAndAdbSettingsPane(vm, onOpenEnvironments = { activeTab = SettingsTab.ENVIRONMENTS })
                    SettingsTab.EDGE_WORKSPACE -> EdgeWorkspaceSettingsPane(vm, onHideToDesktop = onHideToDesktop)
                    SettingsTab.THEME -> ThemeSettingsPane(vm)
                    SettingsTab.VOICE -> VoiceSettingsPane(vm)
                    SettingsTab.MCP -> McpSettingsPane(vm)
                    SettingsTab.MCP_HOST -> BuiltInMcpHostCard(vm)
                    SettingsTab.AGENT_WEB, SettingsTab.AGENT_PERMISSIONS -> AgentPermissionsSettingsPane(vm)
                    SettingsTab.AGENT_CONTEXT -> AgentContextSettingsPane(vm)
                    SettingsTab.AGENT_PROMPT -> AgentPromptSettingsPane(vm)
                    SettingsTab.WEB_SEARCH -> WebSearchSettingsPane(vm)
                    SettingsTab.SCREEN_CONTROL -> ScreenControlSettingsPane(vm)
                    SettingsTab.CHAT_READING -> ChatReadingSettingsPane(vm)
                    SettingsTab.STORAGE -> TempStorageSettingsPane(vm)
                    SettingsTab.BACKUPS -> BackupsAndTransferPane(vm, onExportZip, onImportZip)
                    SettingsTab.LICENSE -> if (!com.forgemind.app.BuildConfig.PLAY_STORE_BUILD) LicenseSettingsPane(vm)
                    SettingsTab.LANGUAGE -> {
                        Text(
                            text = stringResource(R.string.settings_lang_subtitle),
                            fontSize = ForgeType.Meta,
                            color = ForgeColors.TextSecondary
                        )
                        ForgeGroup {
                            AppLanguage.entries.forEachIndexed { idx, lang ->
                                if (idx > 0) ForgeRowDivider()
                                val isSelected = lang == activeLang
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .background(if (isSelected) ForgeColors.AccentTint else Color.Transparent)
                                        .clickable {
                                            vm.setAppLanguage(lang.code)
                                            onLanguageChanged()
                                        }
                                        .padding(horizontal = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = if (lang == AppLanguage.SYSTEM) stringResource(R.string.settings_lang_system) else lang.displayName,
                                        fontSize = ForgeType.Body,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isSelected) ForgeColors.AccentText else ForgeColors.TextPrimary
                                    )
                                    if (isSelected) {
                                        Icon(FmIcons.Check, contentDescription = null, tint = ForgeColors.AccentText, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                    SettingsTab.ASSISTANTS -> {
                        com.forgemind.app.ui.screens.chat.AssistantProfilesContent(
                            vm = vm,
                            embedded = true
                        )
                    }
                    SettingsTab.MEMORY -> {
                        com.forgemind.app.ui.screens.chat.MemoryManagerContent(
                            vm = vm,
                            embedded = true,
                            onDismiss = null
                        )
                    }
                    SettingsTab.SCHEDULES -> {
                        com.forgemind.app.ui.screens.chat.SchedulesContent(
                            vm = vm,
                            embedded = true
                        )
                    }
                    SettingsTab.API_JOURNAL -> {
                        com.forgemind.app.ui.components.ApiJournalContent(
                            vm = vm,
                            embedded = true
                        )
                    }
                }
            }
        }
    }
}

/** One entry of the settings hub; also what the search goes through. */
private class HubRow(
    @StringRes val group: Int,
    val icon: ImageVector,
    val title: String,
    val subtitle: String?,
    val trailing: @Composable () -> Unit = {},
    val onClick: () -> Unit
)

@Composable
private fun SettingsHub(
    vm: MainViewModel,
    activeLang: AppLanguage,
    versionName: String,
    onOpen: (SettingsTab) -> Unit,
    onLanguage: () -> Unit,
    onAssistants: () -> Unit,
    onMemory: () -> Unit
) {
    val edgeWorkspaceConfig by vm.edgeWorkspaceConfig.collectAsState()
    val isEdgeWorkspaceRunning by EdgeWorkspaceService.isRunning.collectAsState()
    val mcpServers by vm.mcpServers.collectAsState()
    val mcpHostSettings by vm.mcpHostSettings.collectAsState()
    val mcpHostRuntime by vm.mcpHostRuntime.collectAsState()
    val sshProfiles by vm.sshProfiles.collectAsState()
    val connectedSsh by vm.connectedSshProfileIds.collectAsState()
    val licenseState by vm.licenseState.collectAsState()
    val localAiState by vm.localAiState.collectAsState()
    val a11yConnected by com.forgemind.app.accessibility.ForgeAccessibilityService.isConnected.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }

    val enabledMcp = mcpServers.count { it.enabled }
    val okMcp = mcpServers.count { it.enabled && it.lastError.isNullOrBlank() && it.lastConnectedAt != null }
    val hubContext = LocalContext.current
    val hubResume = resumeRevision()
    val remoteTermuxClient = remember(hubContext) { com.forgemind.app.bridge.RemoteTermuxClient.get(hubContext) }
    val remoteTermuxConnected by remoteTermuxClient.connected.collectAsState()
    val shortcutRunState by vm.shortcutRunState.collectAsState()
    val customConnectionShortcuts by vm.customConnectionShortcuts.collectAsState()
    val termuxHelperConfigured = remember(hubResume, remoteTermuxConnected) {
        com.forgemind.app.bridge.TermuxDaemonApi.configured(hubContext)
    }
    val termuxLiveReady = remoteTermuxConnected ||
        shortcutRunState.diagnostics[com.forgemind.app.setup.ConnectionTarget.TERMUX_HELPER]?.status == com.forgemind.app.setup.ConnectionNodeStatus.OK ||
        com.forgemind.app.BuildConfig.TERMUX_PLUGIN
    val effectiveSshProfiles = remember(sshProfiles, termuxLiveReady, termuxHelperConfigured) {
        com.forgemind.app.setup.AndroidConnectionTargetExecutor.filterEffectiveSshProfiles(
            profiles = sshProfiles,
            helperActiveOrConfigured = termuxLiveReady || termuxHelperConfigured
        )
    }
    val activeSsh = effectiveSshProfiles.firstOrNull { it.isDefault } ?: effectiveSshProfiles.firstOrNull()
    val adbClient = remember(hubContext) {
        if (android.os.Build.VERSION.SDK_INT >= 30) com.forgemind.app.setup.LocalAdb.get(hubContext) else null
    }
    val adbState = adbClient?.state?.collectAsState()?.value
    val permAuthState by vm.permissionAuthState.collectAsState()
    LaunchedEffect(hubResume, a11yConnected) {
        vm.observeSystemPermissions()
    }
    val permPlan = remember(hubResume, a11yConnected, permAuthState) {
        com.forgemind.app.setup.PermissionAuthPolicy.buildRecoveryPlan(
            state = permAuthState,
            currentlyGranted = vm.snapshotSystemPermissions()
        )
    }
    val isRuLocale = remember(activeLang) {
        activeLang == AppLanguage.RUSSIAN ||
            (activeLang == AppLanguage.SYSTEM && java.util.Locale.getDefault().language.equals("ru", ignoreCase = true))
    }

    val memoryProposals by vm.memoryProposals.collectAsState()
    val memoryNotes by vm.memoryNotes.collectAsState()
    val rolling30dUsage by vm.usageRolling30dRecords.collectAsState()
    val todaySpendUsd = remember(rolling30dUsage) {
        val zone = java.time.ZoneId.systemDefault()
        val todayStart = java.time.LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
        com.forgemind.app.data.usage.TokenAccounting.knownUsdTotal(rolling30dUsage.filter { it.startedAt >= todayStart })
    }
    val mediaGenSettings by vm.mediaGenerationSettings.collectAsState()
    val providerConfigsForHub by vm.providerConfigs.collectAsState()
    val agentSettingsForHub by vm.agentSettings.collectAsState()
    val readyMediaCount = remember(mediaGenSettings, providerConfigsForHub, agentSettingsForHub.localOnlyMode) {
        mediaGenSettings.endpoints.count { it.isReady(providerConfigsForHub, agentSettingsForHub.localOnlyMode) }
    }
    val currentSidForMem by vm.currentSessionId.collectAsState()
    val pendingMemProposals = memoryProposals.count { it.sourceSessionId == currentSidForMem }
    val activeMemNotes = memoryNotes.count { it.enabled }

    val rows = buildList {
        val connections = R.string.settings_group_connections_hub
        add(HubRow(connections, FmIcons.Refresh, stringResource(R.string.settings_tab_reconnect_center), stringResource(R.string.settings_row_reconnect_center_sub), trailing = {
            if (shortcutRunState.problemCount > 0) {
                ForgeBadge(
                    "${shortcutRunState.okCount}/${shortcutRunState.configuredCount.coerceAtLeast(shortcutRunState.okCount + shortcutRunState.problemCount)}",
                    ForgeColors.AccentAmber
                )
            } else if (shortcutRunState.okCount > 0) {
                ForgeBadge("OK", ForgeColors.AccentEmerald)
            }
        }) { onOpen(SettingsTab.RECONNECT_CENTER) })
        add(HubRow(connections, FmIcons.Shield, stringResource(R.string.settings_tab_permissions_recovery), stringResource(R.string.settings_row_permissions_recovery_sub), trailing = {
            val dropped = permPlan.droppedBySystem.size
            if (dropped > 0) {
                ForgeBadge("-$dropped", ForgeColors.AccentAmber)
            } else if (permAuthState.authorizedManually.isNotEmpty()) {
                ForgeBadge("OK", ForgeColors.AccentEmerald)
            }
        }) { onOpen(SettingsTab.PERMISSIONS_RECOVERY) })
        add(HubRow(connections, FmIcons.Turbo, stringResource(R.string.settings_tab_termux_setup), stringResource(R.string.settings_row_termux_setup_sub), trailing = {
            val adbConnected = adbState?.connected == true
            val badgeSpec = when {
                termuxLiveReady && adbConnected -> "Termux · ADB" to ForgeColors.AccentEmerald
                termuxLiveReady -> "Termux" to ForgeColors.AccentEmerald
                termuxHelperConfigured && adbConnected -> "Termux · ADB" to ForgeColors.AccentAmber
                termuxHelperConfigured -> "Termux" to ForgeColors.AccentAmber
                adbConnected -> "ADB" to ForgeColors.AccentEmerald
                else -> null
            }
            if (badgeSpec != null) {
                ForgeBadge(badgeSpec.first, badgeSpec.second)
            }
        }) { onOpen(SettingsTab.TERMUX_SETUP) })
        add(HubRow(connections, FmIcons.Terminal, stringResource(R.string.settings_tab_envs), stringResource(R.string.settings_row_env_sub), trailing = {
            if (activeSsh != null) {
                val sshOk = connectedSsh.contains(activeSsh.id)
                ForgeBadge("SSH", if (sshOk) ForgeColors.AccentEmerald else ForgeColors.AccentAmber)
            }
        }) { onOpen(SettingsTab.ENVIRONMENTS) })
        add(HubRow(connections, FmIcons.Mcp, stringResource(R.string.settings_tab_mcp), stringResource(R.string.settings_row_mcp_clients_sub), trailing = {
            if (enabledMcp > 0) ForgeBadge("$okMcp/$enabledMcp", if (okMcp == enabledMcp) ForgeColors.AccentEmerald else ForgeColors.AccentAmber)
        }) { onOpen(SettingsTab.MCP) })
        add(HubRow(connections, FmIcons.Server, stringResource(R.string.settings_tab_mcp_host), stringResource(R.string.settings_row_mcp_host_sub), trailing = {
            when {
                mcpHostSettings.enabled && !mcpHostRuntime.lastError.isNullOrBlank() ->
                    ForgeBadge(stringResource(R.string.label_error), ForgeColors.DangerRed)
                mcpHostSettings.enabled && mcpHostRuntime.isRunning -> {
                    val p = mcpHostRuntime.boundPort.takeIf { it > 0 } ?: mcpHostSettings.port
                    ForgeBadge(":$p", ForgeColors.AccentEmerald)
                }
                else -> ForgeBadge(stringResource(R.string.mcp_host_status_off), ForgeColors.TextTertiary)
            }
        }) { onOpen(SettingsTab.MCP_HOST) })
        add(HubRow(connections, FmIcons.ScreenControl, stringResource(R.string.settings_tab_screen_control), stringResource(R.string.settings_row_screen_control_sub), trailing = {
            ForgeBadge(
                if (a11yConnected) stringResource(R.string.a11y_status_active) else stringResource(R.string.a11y_status_off),
                if (a11yConnected) ForgeColors.AccentEmerald else ForgeColors.TextTertiary
            )
        }) { onOpen(SettingsTab.SCREEN_CONTROL) })

        val models = R.string.settings_group_models_only
        add(HubRow(models, FmIcons.Key, stringResource(R.string.settings_tab_providers), stringResource(R.string.settings_row_providers_sub)) { onOpen(SettingsTab.PROVIDERS) })
        add(HubRow(models, FmIcons.EmblemPulse, stringResource(R.string.settings_tab_usage_budget), stringResource(R.string.settings_row_usage_budget_sub), trailing = {
            val dailyLimit = agentSettingsForHub.dailySpendLimitUsd
            val hasSpend = todaySpendUsd.signum() > 0
            if (hasSpend || dailyLimit > 0.0) {
                val spendTxt = if (todaySpendUsd >= java.math.BigDecimal("0.01")) {
                    "\$" + todaySpendUsd.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()
                } else if (hasSpend) {
                    "\$" + todaySpendUsd.setScale(4, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
                } else "\$0"
                val label = if (dailyLimit > 0.0) {
                    val limTxt = java.math.BigDecimal.valueOf(dailyLimit).stripTrailingZeros().toPlainString()
                    "$spendTxt / \$$limTxt"
                } else spendTxt
                val badgeColor = if (dailyLimit > 0.0 && todaySpendUsd >= java.math.BigDecimal.valueOf(dailyLimit)) {
                    ForgeColors.DangerRed
                } else ForgeColors.AccentEmerald
                ForgeBadge(label, badgeColor)
            }
        }) { onOpen(SettingsTab.USAGE_BUDGET) })
        add(HubRow(models, FmIcons.AiSpark, stringResource(R.string.settings_tab_local_ai), stringResource(R.string.settings_row_local_ai_sub), trailing = {
            val badge = when {
                localAiState.visionReady && localAiState.textReady -> "Vision · Text"
                localAiState.visionReady -> "Vision"
                localAiState.textReady -> "Text"
                else -> null
            }
            if (badge != null) {
                ForgeBadge(badge, ForgeColors.AccentEmerald)
            }
        }) { onOpen(SettingsTab.LOCAL_AI) })
        add(HubRow(models, FmIcons.Palette, stringResource(R.string.settings_tab_media_gen), stringResource(R.string.settings_row_media_gen_sub), trailing = {
            if (readyMediaCount > 0) {
                ForgeBadge(stringResource(R.string.media_gen_ready_badge_fmt, readyMediaCount), ForgeColors.AccentEmerald)
            }
        }) { onOpen(SettingsTab.MEDIA_GEN) })
        add(HubRow(models, FmIcons.Assistant, stringResource(R.string.chat_menu_assistants), stringResource(R.string.settings_row_assistants_sub), onClick = onAssistants))

        val agent = R.string.settings_group_agent
        add(HubRow(agent, FmIcons.Shield, stringResource(R.string.settings_tab_agent_permissions), stringResource(R.string.settings_row_agent_permissions_sub)) { onOpen(SettingsTab.AGENT_PERMISSIONS) })
        add(HubRow(agent, FmIcons.Context, stringResource(R.string.settings_tab_agent_context), stringResource(R.string.settings_row_agent_context_sub)) { onOpen(SettingsTab.AGENT_CONTEXT) })
        add(HubRow(agent, FmIcons.Instruction, stringResource(R.string.settings_tab_agent_prompt), stringResource(R.string.settings_row_agent_prompt_sub)) { onOpen(SettingsTab.AGENT_PROMPT) })
        add(HubRow(agent, FmIcons.Instruction, stringResource(R.string.skills_title), stringResource(R.string.skills_subtitle)) { onOpen(SettingsTab.SKILLS) })
        add(HubRow(agent, FmIcons.Key, stringResource(R.string.credentials_title), stringResource(R.string.credentials_subtitle)) { onOpen(SettingsTab.CREDENTIALS) })
        add(HubRow(agent, FmIcons.WebSearch, stringResource(R.string.settings_tab_web_search), stringResource(R.string.settings_row_web_search_sub)) { onOpen(SettingsTab.WEB_SEARCH) })
        add(HubRow(agent, FmIcons.Memory, stringResource(R.string.chat_menu_memory), stringResource(R.string.settings_row_memory_sub), trailing = {
            when {
                pendingMemProposals > 0 -> ForgeBadge(
                    stringResource(R.string.memory_pending_badge_fmt, pendingMemProposals),
                    ForgeColors.AccentAmber
                )
                activeMemNotes > 0 -> ForgeBadge(
                    stringResource(R.string.memory_active_count_fmt, activeMemNotes),
                    ForgeColors.AccentEmerald
                )
            }
        }, onClick = onMemory))
        add(HubRow(agent, FmIcons.Clock, stringResource(R.string.chat_menu_schedules), stringResource(R.string.settings_row_schedules_sub)) { onOpen(SettingsTab.SCHEDULES) })

        val ui = R.string.settings_group_interface
        add(HubRow(ui, FmIcons.Layers, stringResource(R.string.settings_tab_edge_workspace), stringResource(R.string.settings_row_edge_workspace_sub), trailing = {
            val isEdgeMode = edgeWorkspaceConfig.interfaceMode != AppInterfaceMode.CLASSIC
            val activeCount = edgeWorkspaceConfig.triggers.count { it.enabled }
            if (isEdgeWorkspaceRunning || isEdgeMode) {
                val badgeText = when {
                    isEdgeWorkspaceRunning -> "ON · $activeCount"
                    edgeWorkspaceConfig.interfaceMode == AppInterfaceMode.BOTH -> "BOTH · $activeCount"
                    else -> "EDGE · $activeCount"
                }
                ForgeBadge(
                    badgeText,
                    if (isEdgeWorkspaceRunning) ForgeColors.AccentEmerald else ForgeColors.AccentText
                )
            }
        }) { onOpen(SettingsTab.EDGE_WORKSPACE) })
        add(HubRow(ui, FmIcons.Mic, stringResource(R.string.settings_tab_voice), stringResource(R.string.settings_row_voice_sub)) { onOpen(SettingsTab.VOICE) })
        add(HubRow(ui, FmIcons.Palette, stringResource(R.string.settings_tab_theme), stringResource(R.string.settings_row_theme_sub), trailing = {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .border(1.dp, ForgeColors.BorderHighlight, CircleShape)
                    .padding(2.dp)
                    .background(ForgeColors.AccentFill, CircleShape)
            )
        }) { onOpen(SettingsTab.THEME) })
        add(HubRow(ui, FmIcons.Reading, stringResource(R.string.settings_tab_chat_reading), stringResource(R.string.settings_row_chat_reading_sub)) { onOpen(SettingsTab.CHAT_READING) })
        add(HubRow(ui, FmIcons.Language, stringResource(R.string.settings_language),
            if (activeLang == AppLanguage.SYSTEM) stringResource(R.string.settings_lang_system) else activeLang.displayName,
            onClick = onLanguage))

        val data = R.string.settings_group_data
        add(HubRow(data, FmIcons.Info, stringResource(R.string.api_journal_title), stringResource(R.string.api_journal_hub_sub)) { onOpen(SettingsTab.API_JOURNAL) })
        add(HubRow(data, FmIcons.Delete, stringResource(R.string.settings_tab_storage), stringResource(R.string.settings_row_storage_sub)) { onOpen(SettingsTab.STORAGE) })
        add(HubRow(data, FmIcons.FileZip, stringResource(R.string.settings_tab_backups), stringResource(R.string.settings_row_backups_sub)) { onOpen(SettingsTab.BACKUPS) })
        if (!com.forgemind.app.BuildConfig.PLAY_STORE_BUILD) {
            val (badgeText, badgeColor) = when (licenseState.status) {
                com.forgemind.app.license.LicenseStatus.ACTIVE ->
                    (licenseState.payload?.sku?.ifBlank { null } ?: stringResource(R.string.license_badge_active)) to ForgeColors.AccentEmerald
                com.forgemind.app.license.LicenseStatus.EXPIRED -> stringResource(R.string.license_badge_expired) to ForgeColors.AccentAmber
                com.forgemind.app.license.LicenseStatus.INVALID -> stringResource(R.string.license_status_invalid) to ForgeColors.DangerRed
                com.forgemind.app.license.LicenseStatus.NONE -> stringResource(R.string.license_badge_none) to ForgeColors.TextSecondary
            }
            add(HubRow(data, FmIcons.Key, stringResource(R.string.settings_tab_license), stringResource(R.string.settings_row_license_sub),
                trailing = { ForgeBadge(badgeText, badgeColor) }) { onOpen(SettingsTab.LICENSE) })
        }
    }
    val groupTitles = rows.map { it.group }.distinct().associateWith { if (it == 0) "" else stringResource(it) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = ForgeSpace.Gutter)
            .padding(bottom = ForgeSpace.XL)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = ForgeSpace.XXS, top = ForgeSpace.L, bottom = ForgeSpace.S),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.nav_settings),
                fontSize = ForgeType.Display,
                lineHeight = 30.sp,
                fontWeight = FontWeight.Bold,
                color = ForgeColors.TextPrimary
            )
            ForgeActionPill(
                text = stringResource(R.string.setup_open_wizard_pill),
                icon = FmIcons.AiSpark,
                onClick = { vm.setupWizard.reopen() }
            )
        }
        com.forgemind.app.ui.components.EditionSummaryCard(vm) { onOpen(SettingsTab.LICENSE) }
        Spacer(Modifier.height(ForgeSpace.XS))
        QuickReconnectHeroCard(
            vm = vm,
            onOpenDetails = { onOpen(SettingsTab.RECONNECT_CENTER) }
        )
        if (permPlan.droppedBySystem.isNotEmpty()) {
            Spacer(Modifier.height(ForgeSpace.XS))
            OemDroppedPermissionsBanner(
                droppedCount = permPlan.droppedBySystem.size,
                onClick = { onOpen(SettingsTab.PERMISSIONS_RECOVERY) }
            )
        }
        Spacer(Modifier.height(ForgeSpace.S))
        ForgeSearchField(
            query = query,
            onQueryChange = { query = it },
            placeholder = stringResource(R.string.settings_search_deep_hint),
            clearDescription = stringResource(R.string.action_clear)
        )
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) {
            rows.groupBy { it.group }.forEach { (group, groupRows) ->
                if (group == 0) Spacer(Modifier.height(ForgeSpace.M)) else ForgeGroupTitle(groupTitles.getValue(group))
                ForgeGroup {
                    groupRows.forEachIndexed { index, row ->
                        if (index > 0) ForgeRowDivider()
                        ForgeNavRow(row.icon, row.title, row.subtitle, row.trailing, row.onClick)
                    }
                }
            }
        } else {
            val deepMatches = remember(needle, customConnectionShortcuts) {
                SettingsSearchCatalog.search(
                    query = needle,
                    isPlayStoreBuild = com.forgemind.app.BuildConfig.PLAY_STORE_BUILD,
                    customShortcuts = customConnectionShortcuts
                )
            }
            val deepTitles = remember(deepMatches, isRuLocale) {
                deepMatches.map { (if (isRuLocale) it.titleRu else it.titleEn).lowercase() }.toSet()
            }
            val rowMatches = rows.filter { row ->
                (row.title.lowercase().contains(needle) ||
                    row.subtitle.orEmpty().lowercase().contains(needle) ||
                    groupTitles.getValue(row.group).lowercase().contains(needle)) &&
                    row.title.lowercase() !in deepTitles
            }
            Spacer(Modifier.height(ForgeSpace.M))
            if (deepMatches.isEmpty() && rowMatches.isEmpty()) {
                Text(
                    stringResource(R.string.settings_search_empty),
                    fontSize = ForgeType.Body,
                    color = ForgeColors.TextSecondary,
                    modifier = Modifier.padding(ForgeSpace.XS)
                )
            } else {
                if (deepMatches.isNotEmpty()) {
                    ForgeGroup {
                        deepMatches.forEachIndexed { index, item ->
                            if (index > 0) ForgeRowDivider()
                            val icon = when (item.actionType) {
                                SettingsSearchActionType.RUN_SHORTCUT -> FmIcons.Refresh
                                SettingsSearchActionType.OPEN_SETUP_WIZARD -> FmIcons.AiSpark
                                SettingsSearchActionType.OPEN_LANGUAGE_DIALOG -> FmIcons.Language
                                SettingsSearchActionType.OPEN_ASSISTANTS_DIALOG -> FmIcons.Assistant
                                SettingsSearchActionType.OPEN_MEMORY_DIALOG -> FmIcons.Memory
                                SettingsSearchActionType.OPEN_KNOWLEDGE_DIALOG -> FmIcons.FileDoc
                                SettingsSearchActionType.OPEN_SCHEDULES_DIALOG -> FmIcons.Clock
                                SettingsSearchActionType.OPEN_API_JOURNAL -> FmIcons.Info
                                SettingsSearchActionType.OPEN_TAB -> FmIcons.Search
                            }
                            ForgeNavRow(
                                icon = icon,
                                title = if (isRuLocale) item.titleRu else item.titleEn,
                                subtitle = if (isRuLocale) item.pathRu else item.pathEn,
                                trailing = {
                                    if (item.actionType == SettingsSearchActionType.RUN_SHORTCUT) {
                                        ForgeBadge(stringResource(R.string.settings_search_run_shortcut), ForgeColors.AccentText)
                                    }
                                },
                                onClick = {
                                    when (item.actionType) {
                                        SettingsSearchActionType.OPEN_TAB -> {
                                            SettingsTab.entries.firstOrNull { it.name == item.target }?.let(onOpen)
                                        }
                                        SettingsSearchActionType.OPEN_SETUP_WIZARD -> vm.setupWizard.reopen()
                                        SettingsSearchActionType.OPEN_LANGUAGE_DIALOG -> onLanguage()
                                        SettingsSearchActionType.OPEN_ASSISTANTS_DIALOG -> onAssistants()
                                        SettingsSearchActionType.OPEN_MEMORY_DIALOG -> onMemory()
                                        SettingsSearchActionType.OPEN_KNOWLEDGE_DIALOG -> vm.openKnowledge()
                                        SettingsSearchActionType.OPEN_SCHEDULES_DIALOG -> onOpen(SettingsTab.SCHEDULES)
                                        SettingsSearchActionType.OPEN_API_JOURNAL -> onOpen(SettingsTab.API_JOURNAL)
                                        SettingsSearchActionType.RUN_SHORTCUT -> {
                                            vm.runConnectionShortcut(item.target)
                                            onOpen(SettingsTab.RECONNECT_CENTER)
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
                if (rowMatches.isNotEmpty()) {
                    if (deepMatches.isNotEmpty()) Spacer(Modifier.height(ForgeSpace.S))
                    ForgeGroup {
                        rowMatches.forEachIndexed { index, row ->
                            if (index > 0) ForgeRowDivider()
                            ForgeNavRow(row.icon, row.title, row.subtitle, row.trailing, row.onClick)
                        }
                    }
                }
            }
        }
        if (versionName.isNotBlank()) {
            Text(
                text = "ForgeMind $versionName",
                fontSize = ForgeType.Caption,
                color = ForgeColors.TextTertiary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ForgeSpace.L)
            )
        }
    }
}

@Composable
private fun SettingsGroupTitle(text: String) = ForgeGroupTitle(text)

@Composable
private fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) = ForgeGroup(content = content)

@Composable
private fun SettingsRowDivider() = ForgeRowDivider()

@Composable
private fun SettingsRootRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    trailing: @Composable () -> Unit = {},
    onClick: () -> Unit
) = ForgeNavRow(icon, title, subtitle, trailing, onClick)

private data class NewProviderPreset(
    val chipLabel: String,
    val defaultName: String,
    val baseUrl: String,
    val modelId: String,
    val wireProtocol: WireProtocol,
    val authMode: ProviderAuthMode,
    val contextWindow: Int = 32_768,
    val rawEndpointUrl: Boolean = false,
    val customAuthHeader: String = "X-API-Key",
    val customQueryParam: String = "key"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProvidersSettingsPane(vm: MainViewModel) {
    val context = LocalContext.current
    val providerConfigs by vm.providerConfigs.collectAsState()
    val hiddenBuiltInProviders by vm.hiddenBuiltInProviders.collectAsState()
    val providerHealth by vm.providerHealth.collectAsState()
    val scannedModels by vm.scannedModels.collectAsState()
    val activeProviderId by vm.activeProviderId.collectAsState()

    var selectedProvId by remember { mutableStateOf(activeProviderId) }
    var categoryFilter by remember { mutableStateOf<ProviderCategory?>(null) }
    var showLanScannerDialog by remember { mutableStateOf(false) }
    var showImportJsonDialog by remember { mutableStateOf(false) }
    var createDialogCategory by remember { mutableStateOf<ProviderCategory?>(null) }
    var showDeleteProviderDialog by remember { mutableStateOf(false) }
    var showResetDefaultsDialog by remember { mutableStateOf(false) }
    var wipeKeysChecked by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        vm.probeProvidersHealth()
    }

    val orderedProviders = remember(providerConfigs, hiddenBuiltInProviders) {
        SettingsRepository.orderedProviderConfigs(providerConfigs, hiddenBuiltInProviders)
    }
    LaunchedEffect(orderedProviders, activeProviderId) {
        if (orderedProviders.isNotEmpty() && orderedProviders.none { it.providerId == selectedProvId }) {
            selectedProvId = orderedProviders.firstOrNull { it.providerId == activeProviderId }?.providerId
                ?: orderedProviders.first().providerId
        }
    }

    val filteredProviders = remember(orderedProviders, categoryFilter) {
        if (categoryFilter == null) orderedProviders
        else orderedProviders.filter { it.effectiveCategory() == categoryFilter }
    }

    val saved = providerConfigs[selectedProvId] ?: ProviderConfig(selectedProvId)
    val pType = ProviderType.fromId(selectedProvId)
    val effCategory = saved.effectiveCategory()
    val isBuiltInCloud = saved.isBuiltInProvider() && effCategory == ProviderCategory.CLOUD

    var customName by remember(selectedProvId, saved) { mutableStateOf(saved.customDisplayName) }
    var customSubtitle by remember(selectedProvId, saved) { mutableStateOf(saved.customSubtitle) }
    var toolMode by remember(selectedProvId, saved) { mutableStateOf(saved.toolCallingMode) }
    var historyLimit by remember(selectedProvId, saved) { mutableStateOf(saved.historyMessageLimit.toString()) }
    var wireProto by remember(selectedProvId, saved) { mutableStateOf(saved.effectiveWireProtocol()) }
    var hasProtoOverride by remember(selectedProvId, saved) { mutableStateOf(saved.wireProtocolOverride != null) }
    var authMode by remember(selectedProvId, saved) { mutableStateOf(saved.authMode) }
    var customAuthHeader by remember(selectedProvId, saved) { mutableStateOf(saved.customAuthHeader) }
    var customAuthPrefix by remember(selectedProvId, saved) { mutableStateOf(saved.customAuthPrefix) }
    var customQueryParam by remember(selectedProvId, saved) { mutableStateOf(saved.customQueryParam) }
    var keysRaw by remember(selectedProvId, saved) { mutableStateOf(saved.apiKeysRaw) }
    var baseUrl by remember(selectedProvId, saved) { mutableStateOf(saved.baseUrl) }
    var rawEndpointUrl by remember(selectedProvId, saved) { mutableStateOf(saved.rawEndpointUrl) }
    var modelsEndpointUrl by remember(selectedProvId, saved) { mutableStateOf(saved.modelsEndpointUrl) }
    var modelId by remember(selectedProvId, saved) { mutableStateOf(saved.modelId) }
    var savedModelsList by remember(selectedProvId, saved) { mutableStateOf(saved.savedModels) }
    var extraBodyJson by remember(selectedProvId, saved) { mutableStateOf(saved.extraBodyJson) }
    var headersJson by remember(selectedProvId, saved) {
        mutableStateOf(com.forgemind.app.llm.CustomHeadersParser.formatForEditor(saved.customHeadersJson))
    }
    var contextWin by remember(selectedProvId, saved) { mutableStateOf(saved.contextWindow.toString()) }
    var autoContextWin by remember(selectedProvId, saved) { mutableStateOf(saved.autoContextWindow) }
    var modelCtxOverrides by remember(selectedProvId, saved) { mutableStateOf(saved.modelContextOverrides) }
    var maxTokensText by remember(selectedProvId, saved) { mutableStateOf(saved.maxTokens.toString()) }
    var timeoutSecText by remember(selectedProvId, saved) { mutableStateOf(saved.readTimeoutSec.toString()) }
    var allowInsecureSsl by remember(selectedProvId, saved) { mutableStateOf(saved.allowInsecureSsl) }
    var proxyDraft by remember(selectedProvId,saved) { mutableStateOf(saved.proxy) }
    var modelPrices by remember(selectedProvId,saved) { mutableStateOf(saved.modelPrices) }
    var proxyPortText by remember(selectedProvId,saved) { mutableStateOf(saved.proxy.port.toString()) }
    var temperature by remember(selectedProvId, saved) { mutableFloatStateOf(saved.temperature) }
    var enableThinking by remember(selectedProvId, saved) { mutableStateOf(saved.enableThinking) }
    var autoRotate by remember(selectedProvId, saved) { mutableStateOf(saved.autoRotateKeys) }

    val headersParseResult = remember(headersJson) { com.forgemind.app.llm.CustomHeadersParser.parse(headersJson) }
    val extraBodyValid = remember(extraBodyJson) {
        val cleaned = com.forgemind.app.llm.CustomHeadersParser.sanitizeText(extraBodyJson)
        if (cleaned.isBlank() || cleaned == "{}") true
        else runCatching {
            com.forgemind.app.llm.LlmHttpFactory.json.parseToJsonElement(
                com.forgemind.app.llm.CustomHeadersParser.stripTrailingCommas(cleaned)
            ) is kotlinx.serialization.json.JsonObject
        }.getOrDefault(false)
    }
    val hasActiveCustomHeaders = headersParseResult.headers.isNotEmpty() || !headersParseResult.isValid
    val showHeadersInConnectionCard = !isBuiltInCloud || hasActiveCustomHeaders

    var showAdvanced by remember(selectedProvId) {
        mutableStateOf(
            saved.wireProtocolOverride != null ||
                saved.authMode != ProviderAuthMode.AUTO ||
                saved.rawEndpointUrl ||
                saved.modelsEndpointUrl.isNotBlank() ||
                (saved.extraBodyJson.isNotBlank() && saved.extraBodyJson != "{}") ||
                (saved.customHeadersJson.isNotBlank() && saved.customHeadersJson != "{}") ||
                saved.allowInsecureSsl || saved.proxy.mode!=com.forgemind.app.data.model.ProviderProxyMode.SYSTEM
        )
    }
    var scanStatus by remember(selectedProvId) { mutableStateOf<String?>(null) }
    var scanIsError by remember(selectedProvId) { mutableStateOf(false) }
    var isScanning by remember(selectedProvId) { mutableStateOf(false) }
    var isTestingConn by remember(selectedProvId) { mutableStateOf(false) }
    var connTestResult by remember(selectedProvId) { mutableStateOf<ConnectionTestResult?>(null) }

    fun buildDraftConfig(): ProviderConfig {
        val resolvedProtoOverride = if (!saved.isBuiltInProvider() || hasProtoOverride || wireProto != pType.wireProtocol) {
            wireProto
        } else {
            null
        }
        val normalizedExtraBody = run {
            val cleaned = com.forgemind.app.llm.CustomHeadersParser.sanitizeText(extraBodyJson)
            if (cleaned.isBlank() || cleaned == "{}") "{}"
            else runCatching {
                val obj = com.forgemind.app.llm.LlmHttpFactory.json.parseToJsonElement(
                    com.forgemind.app.llm.CustomHeadersParser.stripTrailingCommas(cleaned)
                ) as? kotlinx.serialization.json.JsonObject
                obj?.toString() ?: cleaned
            }.getOrDefault(cleaned)
        }
        return saved.copy(
            providerId = selectedProvId,
            apiKeysRaw = keysRaw,
            baseUrl = baseUrl.trim().ifBlank { pType.defaultBaseUrl },
            modelId = modelId.trim().ifBlank { pType.defaultModel },
            customHeadersJson = com.forgemind.app.llm.CustomHeadersParser.normalizeToJson(headersJson),
            contextWindow = (contextWin.toIntOrNull() ?: pType.defaultContextWindow).coerceAtLeast(1024),
            maxTokens = when {
                maxTokensText.isBlank() -> 0
                else -> (maxTokensText.toIntOrNull() ?: saved.maxTokens).let { raw ->
                    if (raw <= 0) 0 else raw.coerceIn(128, 1_000_000)
                }
            },
            readTimeoutSec = com.forgemind.app.llm.RequestTimeoutPolicy.normalize(timeoutSecText.toIntOrNull() ?: saved.readTimeoutSec),
            temperature = temperature,
            enableThinking = enableThinking,
            autoRotateKeys = autoRotate,
            customDisplayName = customName.trim(),
            customSubtitle = customSubtitle.trim(),
            wireProtocolOverride = resolvedProtoOverride,
            authMode = authMode,
            customAuthHeader = customAuthHeader.trim().ifBlank { "X-API-Key" },
            customAuthPrefix = customAuthPrefix,
            customQueryParam = customQueryParam.trim().ifBlank { "key" },
            rawEndpointUrl = rawEndpointUrl,
            modelsEndpointUrl = modelsEndpointUrl.trim(),
            extraBodyJson = normalizedExtraBody,
            allowInsecureSsl = allowInsecureSsl,
            proxy=proxyDraft.copy(port=proxyPortText.toIntOrNull() ?: 0),
            modelPrices=modelPrices,
            savedModels = savedModelsList,
            autoContextWindow = autoContextWin,
            modelContextOverrides = modelCtxOverrides,
            historyMessageLimit = historyLimit.toIntOrNull()?.coerceIn(0, 10000) ?: saved.historyMessageLimit,
            toolCallingMode = toolMode
        )
    }

    val savedHeadersFormatted = remember(selectedProvId, saved) {
        com.forgemind.app.llm.CustomHeadersParser.formatForEditor(saved.customHeadersJson)
    }
    val isProviderDirty = keysRaw != saved.apiKeysRaw ||
        baseUrl != saved.baseUrl ||
        modelId != saved.modelId ||
        customName != saved.customDisplayName ||
        customSubtitle != saved.customSubtitle ||
        contextWin != saved.contextWindow.toString() ||
        autoContextWin != saved.autoContextWindow ||
        maxTokensText != saved.maxTokens.toString() ||
        timeoutSecText != saved.readTimeoutSec.toString() ||
        kotlin.math.abs(temperature - saved.temperature) > 0.001f ||
        enableThinking != saved.enableThinking ||
        autoRotate != saved.autoRotateKeys ||
        allowInsecureSsl != saved.allowInsecureSsl ||
        proxyDraft != saved.proxy ||
        proxyPortText != saved.proxy.port.toString() ||
        authMode != saved.authMode ||
        wireProto != saved.effectiveWireProtocol() ||
        extraBodyJson != saved.extraBodyJson ||
        headersJson != savedHeadersFormatted ||
        historyLimit != saved.historyMessageLimit.toString() ||
        toolMode != saved.toolCallingMode ||
        savedModelsList != saved.savedModels
    var pendingProviderSwitch by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun guardProviderSwitch(action: () -> Unit) {
        if (isProviderDirty) pendingProviderSwitch = action else action()
    }
    com.forgemind.app.ui.components.UnsavedChangesConfirmDialog(
        visible = pendingProviderSwitch != null,
        onDiscard = {
            val next = pendingProviderSwitch
            pendingProviderSwitch = null
            next?.invoke()
        },
        onDismiss = { pendingProviderSwitch = null }
    )

    // 1. Top Quick Action Bar: LAN Scanner + Add LAN + Add Custom External + Import JSON + Reset Defaults
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        ForgeActionPill(
            text = stringResource(R.string.prov_btn_scan_lan),
            icon = FmIcons.Lan,
            accentColor = ForgeColors.AccentEmerald,
            active = true,
            onClick = { showLanScannerDialog = true }
        )
        ForgeActionPill(
            text = stringResource(R.string.prov_btn_add_lan),
            icon = FmIcons.Add,
            accentColor = ForgeColors.AccentCyan,
            onClick = { createDialogCategory = ProviderCategory.LOCAL_LAN }
        )
        ForgeActionPill(
            text = stringResource(R.string.prov_btn_add_custom),
            icon = FmIcons.Settings,
            accentColor = ForgeColors.AccentAmber,
            onClick = { createDialogCategory = ProviderCategory.CUSTOM }
        )
        ForgeActionPill(
            text = stringResource(R.string.prov_btn_import_json),
            icon = FmIcons.FileCode,
            accentColor = ForgeColors.AccentBlue,
            active = true,
            onClick = { showImportJsonDialog = true }
        )
        ForgeActionPill(
            text = stringResource(R.string.prov_reset_defaults_btn),
            icon = FmIcons.Refresh,
            accentColor = ForgeColors.TextSecondary,
            onClick = {
                wipeKeysChecked = false
                showResetDefaultsDialog = true
            }
        )
    }

    // 2. Category Filter Bar with live counts (All / Cloud / Local LAN / Custom)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val catItems = listOf<Pair<ProviderCategory?, String>>(
            null to "${stringResource(R.string.prov_cat_all)} (${orderedProviders.size})",
            ProviderCategory.CLOUD to "${stringResource(R.string.prov_cat_cloud)} (${orderedProviders.count { it.effectiveCategory() == ProviderCategory.CLOUD }})",
            ProviderCategory.LOCAL_LAN to "${stringResource(R.string.prov_cat_lan)} (${orderedProviders.count { it.effectiveCategory() == ProviderCategory.LOCAL_LAN }})",
            ProviderCategory.CUSTOM to "${stringResource(R.string.prov_cat_custom)} (${orderedProviders.count { it.effectiveCategory() == ProviderCategory.CUSTOM }})"
        )
        catItems.forEach { (cat, label) ->
            val sel = categoryFilter == cat
            ForgeActionPill(
                text = label,
                active = sel,
                accentColor = ForgeColors.AccentBlue,
                minHeight = 30.dp,
                fontSize = ForgeType.Caption,
                horizontalPadding = 10.dp,
                verticalPadding = 4.dp,
                onClick = {
                    val nextList = if (cat == null) orderedProviders else orderedProviders.filter { it.effectiveCategory() == cat }
                    val willSwitchProvider = nextList.isNotEmpty() && nextList.none { it.providerId == selectedProvId }
                    if (willSwitchProvider) {
                        guardProviderSwitch {
                            categoryFilter = cat
                            selectedProvId = nextList.first().providerId
                        }
                    } else {
                        categoryFilter = cat
                    }
                }
            )
        }
    }

    // 3. Provider Selector Chips (Built-in + User-created LAN & Custom — all visible via FlowRow)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        filteredProviders.forEach { cfg ->
            val isSelected = selectedProvId == cfg.providerId
            val isActiveInChat = activeProviderId == cfg.providerId
            val showDot = cfg.shouldShowStatusDot(activeProviderId)
            val health = providerHealth[cfg.providerId]
            val dotColor = when (health) {
                true -> ForgeColors.AccentEmerald
                false -> ForgeColors.DangerRed
                null -> ForgeColors.AccentAmber
            }
            FilterChip(
                selected = isSelected,
                onClick = {
                    if (selectedProvId != cfg.providerId) {
                        guardProviderSwitch { selectedProvId = cfg.providerId }
                    }
                },
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = isSelected,
                    borderColor = if (isActiveInChat) dotColor.copy(alpha = 0.75f) else ForgeColors.BorderHighlight.copy(alpha = 0.65f),
                    selectedBorderColor = ForgeColors.AccentBlue
                ),
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = ForgeColors.SurfaceCard,
                    labelColor = ForgeColors.TextPrimary,
                    selectedContainerColor = ForgeColors.AccentBlue.copy(alpha = 0.22f),
                    selectedLabelColor = ForgeColors.TextPrimary
                ),
                label = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (showDot) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .background(dotColor, CircleShape)
                            )
                        }
                        Text(
                            text = cfg.resolvedDisplayName(context),
                            fontSize = ForgeType.Caption,
                            fontWeight = if (isSelected || isActiveInChat) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            )
        }
    }

    com.forgemind.app.ui.components.UnsavedChangesBanner(visible = isProviderDirty)

    // 4. Selected Provider Summary Card + Active / Duplicate / Delete Controls
    val selectedHealth: Boolean? = when {
        providerHealth.containsKey(selectedProvId) -> providerHealth[selectedProvId]
        saved.shouldShowStatusDot(activeProviderId) -> null
        else -> false
    }
    val selectedStatusColor = when (selectedHealth) {
        true -> ForgeColors.AccentEmerald
        false -> ForgeColors.DangerRed
        null -> ForgeColors.AccentAmber
    }
    val selectedStatusLabelRes = when (selectedHealth) {
        true -> R.string.prov_status_online
        false -> R.string.prov_status_offline
        null -> R.string.prov_status_checking
    }

    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(
            1.dp,
            if (selectedProvId == activeProviderId) selectedStatusColor.copy(alpha = 0.65f)
            else ForgeColors.BorderSubtle
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = saved.resolvedDisplayName(context),
                        fontSize = ForgeType.Body,
                        fontWeight = FontWeight.Bold,
                        color = ForgeColors.TextPrimary
                    )
                    Text(
                        text = saved.resolvedSubtitle(context),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        color = selectedStatusColor.copy(alpha = 0.16f),
                        shape = ForgeRadius.ShapeXS,
                        border = BorderStroke(1.dp, selectedStatusColor.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .clip(ForgeRadius.ShapeXS)
                            .clickable { vm.probeProvidersHealth(selectedProvId) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .background(selectedStatusColor, CircleShape)
                            )
                            Text(
                                text = stringResource(selectedStatusLabelRes),
                                fontSize = ForgeType.Caption,
                                fontWeight = FontWeight.SemiBold,
                                color = selectedStatusColor,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    val catAccent = when (effCategory) {
                        ProviderCategory.LOCAL_LAN -> ForgeColors.AccentEmerald
                        ProviderCategory.CUSTOM -> ForgeColors.AccentAmber
                        ProviderCategory.CLOUD -> ForgeColors.AccentBlue
                    }
                    Surface(
                        color = catAccent.copy(alpha = 0.16f),
                        shape = ForgeRadius.ShapeXS,
                        border = BorderStroke(1.dp, catAccent.copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = effCategory.localizedLabel(context),
                            fontSize = ForgeType.Caption,
                            fontWeight = FontWeight.SemiBold,
                            color = catAccent,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (selectedProvId == activeProviderId) {
                    Surface(
                        color = ForgeColors.AccentEmerald.copy(alpha = 0.16f),
                        shape = ForgeRadius.ShapeS,
                        border = BorderStroke(1.dp, ForgeColors.AccentEmerald.copy(alpha = 0.6f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                FmIcons.CheckCircle,
                                contentDescription = null,
                                tint = ForgeColors.AccentEmerald,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = stringResource(R.string.prov_active_badge),
                                fontSize = ForgeType.Caption,
                                fontWeight = FontWeight.SemiBold,
                                color = ForgeColors.AccentEmerald,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                } else {
                    ForgeActionPill(
                        text = stringResource(R.string.prov_set_active_btn),
                        icon = FmIcons.CheckCircle,
                        accentColor = ForgeColors.AccentEmerald,
                        onClick = {
                            vm.saveProviderConfig(buildDraftConfig(), makeActive = true)
                        }
                    )
                }

                ForgeActionPill(
                    text = stringResource(R.string.prov_duplicate_btn),
                    icon = FmIcons.Copy,
                    accentColor = ForgeColors.AccentBlue,
                    onClick = {
                        val prefix = if (effCategory == ProviderCategory.LOCAL_LAN) "lan" else "custom"
                        val copyId = "${prefix}_${UUID.randomUUID().toString().take(8)}"
                        val baseName = saved.resolvedDisplayName(context)
                        val duplicated = buildDraftConfig().copy(
                            providerId = copyId,
                            customDisplayName = "$baseName (Copy)",
                            isUserCreated = true,
                            categoryOverride = if (effCategory == ProviderCategory.LOCAL_LAN) ProviderCategory.LOCAL_LAN else ProviderCategory.CUSTOM,
                            wireProtocolOverride = wireProto
                        )
                        vm.saveProviderConfig(duplicated, makeActive = false)
                        selectedProvId = copyId
                    }
                )

                if (orderedProviders.size > 1) {
                    ForgeActionPill(
                        text = stringResource(R.string.prov_delete_btn),
                        icon = FmIcons.Delete,
                        accentColor = ForgeColors.DangerRed,
                        contentColor = ForgeColors.DangerRed,
                        borderColor = ForgeColors.DangerRed.copy(alpha = 0.6f),
                        onClick = { showDeleteProviderDialog = true }
                    )
                }
            }
        }
    }

    // 5..8. Structured Card: Connection, Auth & Custom Headers
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val hideKeyBox = authMode == ProviderAuthMode.NONE ||
        (effCategory == ProviderCategory.LOCAL_LAN && authMode == ProviderAuthMode.AUTO && keysRaw.isBlank())

    @Composable
    fun ProtocolAndAuthFields() {
        if (isBuiltInCloud) {
            OutlinedTextField(
                value = customName,
                onValueChange = { customName = it },
                label = { Text(stringResource(R.string.prov_custom_name_label)) },
                placeholder = { Text(pType.localizedName(context)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Text(stringResource(R.string.settings_tool_calling_title))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            com.forgemind.app.data.model.ToolCallingMode.entries.forEach { mode ->
                FilterChip(selected = toolMode == mode, onClick = { toolMode = mode }, label = { Text(when (mode) {
                    com.forgemind.app.data.model.ToolCallingMode.AUTO -> stringResource(R.string.settings_tool_calling_auto)
                    com.forgemind.app.data.model.ToolCallingMode.NATIVE -> stringResource(R.string.settings_tool_calling_native)
                    com.forgemind.app.data.model.ToolCallingMode.XML_JSON -> "XML + JSON"
                }) })
            }
        }
        Text(stringResource(R.string.settings_tool_calling_hint), fontSize = ForgeType.Caption)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = historyLimit,
                onValueChange = { if (it.all(Char::isDigit)) historyLimit = it },
                label = { Text(stringResource(R.string.settings_messages_per_request_label)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = historyLimit == "0" || historyLimit.isBlank(),
                onClick = { historyLimit = "0" },
                label = { Text("∞") }
            )
        }

        Text(
            text = stringResource(R.string.prov_wire_protocol_label),
            fontSize = ForgeType.Caption,
            fontWeight = FontWeight.SemiBold,
            color = ForgeColors.TextPrimary
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            WireProtocol.entries.forEach { wp ->
                val sel = wireProto == wp
                FilterChip(
                    selected = sel,
                    onClick = {
                        wireProto = wp
                        hasProtoOverride = true
                    },
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = sel,
                        borderColor = ForgeColors.BorderHighlight.copy(alpha = 0.65f),
                        selectedBorderColor = ForgeColors.AccentBlue
                    ),
                    label = { Text(wp.localizedLabel(context), fontSize = ForgeType.Caption) }
                )
            }
        }

        Text(
            text = stringResource(R.string.prov_auth_mode_label),
            fontSize = ForgeType.Caption,
            fontWeight = FontWeight.SemiBold,
            color = ForgeColors.TextPrimary
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ProviderAuthMode.entries.forEach { mode ->
                val sel = authMode == mode
                FilterChip(
                    selected = sel,
                    onClick = { authMode = mode },
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = sel,
                        borderColor = ForgeColors.BorderHighlight.copy(alpha = 0.65f),
                        selectedBorderColor = ForgeColors.AccentBlue
                    ),
                    label = { Text(mode.localizedLabel(context), fontSize = ForgeType.Caption) }
                )
            }
        }

        if (authMode == ProviderAuthMode.CUSTOM_HEADER) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = customAuthHeader,
                    onValueChange = { customAuthHeader = it },
                    label = { Text(stringResource(R.string.prov_custom_header_name)) },
                    placeholder = { Text("api-key") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = customAuthPrefix,
                    onValueChange = { customAuthPrefix = it },
                    label = { Text(stringResource(R.string.prov_custom_header_prefix)) },
                    placeholder = { Text("Bearer ") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }
        } else if (authMode == ProviderAuthMode.QUERY_KEY) {
            OutlinedTextField(
                value = customQueryParam,
                onValueChange = { customQueryParam = it },
                label = { Text(stringResource(R.string.prov_custom_query_param)) },
                placeholder = { Text("key") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    ProviderSectionCard(
        title = stringResource(R.string.prov_section_connection),
        icon = if (effCategory == ProviderCategory.LOCAL_LAN) FmIcons.Lan else FmIcons.Server,
        accentColor = when (effCategory) {
            ProviderCategory.LOCAL_LAN -> ForgeColors.AccentEmerald
            ProviderCategory.CUSTOM -> ForgeColors.AccentAmber
            ProviderCategory.CLOUD -> ForgeColors.AccentBlue
        },
        badge = if (headersParseResult.headers.isNotEmpty()) {
            stringResource(R.string.prov_headers_badge_fmt, headersParseResult.headers.size)
        } else null,
        badgeColor = ForgeColors.AccentCyan
    ) {
        if (!isBuiltInCloud) {
            OutlinedTextField(
                value = customName,
                onValueChange = { customName = it },
                label = { Text(stringResource(R.string.prov_custom_name_label)) },
                placeholder = { Text(pType.localizedName(context)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            ProtocolAndAuthFields()
        }

        OutlinedTextField(
            value = baseUrl,
            onValueChange = { baseUrl = it },
            label = { Text(if (rawEndpointUrl) "Endpoint URL (Exact)" else "Base URL") },
            placeholder = { Text(pType.defaultBaseUrl) },
            trailingIcon = {
                IconButton(
                    onClick = {
                        val clip = clipboard.getText()?.text?.trim().orEmpty()
                        if (clip.startsWith("http://", ignoreCase = true) || clip.startsWith("https://", ignoreCase = true)) {
                            baseUrl = clip
                        }
                    },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(FmIcons.Paste, contentDescription = stringResource(R.string.prov_headers_paste_btn), tint = ForgeColors.TextSecondary, modifier = Modifier.size(16.dp))
                }
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        if (effCategory == ProviderCategory.LOCAL_LAN) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val lanQuickUrls = listOf(
                    "Ollama (Termux)" to ("http://127.0.0.1:11434" to WireProtocol.OLLAMA_NATIVE),
                    "Ollama (Wi-Fi)" to ("http://192.168.1.100:11434" to WireProtocol.OLLAMA_NATIVE),
                    "LM Studio :1234" to ("http://192.168.1.100:1234/v1" to WireProtocol.OPENAI_COMPAT),
                    "llama.cpp :8080" to ("http://192.168.1.100:8080/v1" to WireProtocol.OPENAI_COMPAT),
                    "KoboldCpp :5001" to ("http://192.168.1.100:5001/v1" to WireProtocol.OPENAI_COMPAT),
                    "vLLM :8000" to ("http://192.168.1.100:8000/v1" to WireProtocol.OPENAI_COMPAT)
                )
                lanQuickUrls.forEach { (chipLabel, pair) ->
                    val (presetUrl, presetProto) = pair
                    FilterChip(
                        selected = baseUrl.trim().equals(presetUrl, ignoreCase = true),
                        onClick = {
                            baseUrl = presetUrl
                            wireProto = presetProto
                            hasProtoOverride = true
                        },
                        label = { Text(chipLabel, fontSize = ForgeType.Caption, maxLines = 1, softWrap = false) }
                    )
                }
            }
        }

        if (!isBuiltInCloud) {
            SwitchRow(
                title = stringResource(R.string.prov_raw_url_toggle),
                checked = rawEndpointUrl,
                subtitle = stringResource(R.string.prov_raw_url_sub),
                onCheckedChange = { rawEndpointUrl = it }
            )
        }

        if (!hideKeyBox) {
            com.forgemind.app.ui.components.SecretOutlinedTextField(
                value = keysRaw,
                onValueChange = { keysRaw = it },
                label = { Text(stringResource(R.string.settings_api_keys_label)) },
                singleLine = false,
                minLines = if (effCategory == ProviderCategory.LOCAL_LAN) 1 else 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )
        } else if (effCategory == ProviderCategory.LOCAL_LAN && authMode == ProviderAuthMode.AUTO) {
            ForgeActionPill(
                text = stringResource(R.string.settings_api_key_optional),
                accentColor = ForgeColors.AccentBlue,
                onClick = { authMode = ProviderAuthMode.BEARER }
            )
        }

        if (showHeadersInConnectionCard) {
            CustomHeadersEditorCard(
                headersJson = headersJson,
                onHeadersJsonChange = { headersJson = it },
                keySeed = selectedProvId,
                compact = true
            )
        }
    }

    // 9..10. Structured Card: Model, Context Window & Generation Settings
    val triggerModelScan = {
        val draft = buildDraftConfig()
        isScanning = true
        vm.scanModelsForProvider(
            config = draft,
            persistContextUpdate = false,
            onStatus = { msg, isErr ->
                isScanning = false
                scanStatus = msg
                scanIsError = isErr
            }
        )
    }

    val mergedModels = remember(scannedModels[selectedProvId], savedModelsList) {
        ModelScanner.mergeSavedModels(
            scannedModels[selectedProvId].orEmpty(),
            saved.copy(savedModels = savedModelsList)
        )
    }
    val mergedCtxById = remember(mergedModels) {
        val map = HashMap<String, Int>(mergedModels.size * 2)
        for (m in mergedModels) {
            val ctx = m.contextLength
            if (ctx != null && ctx > 0) map[m.id] = ctx
        }
        map
    }
    val activeCleanModel = modelId.trim().ifBlank { pType.defaultModel }
    val isCurrentModelAutoCtx = autoContextWin && !modelCtxOverrides.containsKey(activeCleanModel)

    ProviderSectionCard(
        title = stringResource(R.string.prov_section_model),
        icon = FmIcons.AiSpark,
        accentColor = ForgeColors.AccentCyan,
        badge = contextWin.toIntOrNull()?.takeIf { it >= 1024 }?.let { ContextWindowResolver.formatTokensShort(it) }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = modelId,
                onValueChange = { modelId = it },
                label = { Text("Model ID") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            ForgeActionPill(
                text = if (isScanning) stringResource(R.string.settings_scanning_short) else stringResource(R.string.settings_scan_short),
                icon = FmIcons.Refresh,
                enabled = !isScanning,
                minHeight = 44.dp,
                onClick = triggerModelScan
            )
            ForgeActionPill(
                text = stringResource(R.string.prov_add_saved_model_btn),
                accentColor = ForgeColors.AccentEmerald,
                enabled = modelId.trim().isNotEmpty(),
                minHeight = 44.dp,
                onClick = {
                    val trimmed = modelId.trim()
                    if (trimmed.isNotEmpty() && savedModelsList.none { it.equals(trimmed, ignoreCase = true) }) {
                        savedModelsList = listOf(trimmed) + savedModelsList
                    }
                }
            )
        }

        if (savedModelsList.isNotEmpty()) {
            var showAllPinned by remember(selectedProvId) { mutableStateOf(false) }
            val visiblePinned = remember(savedModelsList, showAllPinned) {
                val distinctPinned = savedModelsList.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                if (showAllPinned) distinctPinned else distinctPinned.take(24)
            }
            Text(
                text = stringResource(R.string.prov_saved_models_label),
                fontSize = ForgeType.Caption,
                color = ForgeColors.TextSecondary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                visiblePinned.forEach { pinned ->
                    val isCurrent = pinned == modelId.trim()
                    Surface(
                        color = if (isCurrent) ForgeColors.AccentBlue.copy(alpha = 0.22f) else ForgeColors.SurfaceElevated,
                        shape = ForgeRadius.ShapeS,
                        border = BorderStroke(
                            1.dp,
                            if (isCurrent) ForgeColors.AccentBlue else ForgeColors.BorderHighlight.copy(alpha = 0.7f)
                        ),
                        modifier = Modifier
                            .clip(ForgeRadius.ShapeS)
                            .clickable {
                                modelId = pinned
                                val manual = modelCtxOverrides[pinned]
                                if (manual != null) {
                                    contextWin = manual.toString()
                                } else if (autoContextWin) {
                                    val scanned = mergedCtxById[pinned]
                                    val inferred = scanned ?: ContextWindowResolver.inferContextWindow(
                                        modelId = pinned,
                                        providerType = pType,
                                        category = effCategory
                                    )
                                    contextWin = inferred.toString()
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = pinned,
                                fontFamily = MonoFont,
                                fontSize = ForgeType.Caption,
                                color = if (isCurrent) ForgeColors.AccentBlue else ForgeColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(
                                imageVector = FmIcons.Close,
                                contentDescription = stringResource(R.string.action_delete),
                                tint = ForgeColors.TextSecondary,
                                modifier = Modifier
                                    .size(14.dp)
                                    .clip(CircleShape)
                                    .clickable {
                                        savedModelsList = savedModelsList.filterNot { it == pinned }
                                    }
                            )
                        }
                    }
                }
                if (!showAllPinned && savedModelsList.size > visiblePinned.size) {
                    ForgeActionPill(
                        text = "+${savedModelsList.size - visiblePinned.size}",
                        fontSize = ForgeType.Caption,
                        minHeight = 26.dp,
                        horizontalPadding = 8.dp,
                        verticalPadding = 3.dp,
                        onClick = { showAllPinned = true }
                    )
                }
            }
        }

        scanStatus?.let { msg ->
            Text(
                msg,
                fontSize = ForgeType.Caption,
                color = if (scanIsError) ForgeColors.DangerRed else ForgeColors.AccentEmerald
            )
        }

        ModelSelectorButton(
            models = mergedModels,
            currentModelId = modelId,
            isScanning = isScanning,
            onScanIfNeeded = triggerModelScan,
            onSelectModel = { selectedId ->
                modelId = selectedId
                val manual = modelCtxOverrides[selectedId]
                if (manual != null) {
                    contextWin = manual.toString()
                } else if (autoContextWin) {
                    val scanned = mergedCtxById[selectedId]
                    val inferred = scanned ?: ContextWindowResolver.inferContextWindow(
                        modelId = selectedId,
                        providerType = pType,
                        category = effCategory
                    )
                    contextWin = inferred.toString()
                }
            }
        )

        SwitchRow(
            title = stringResource(R.string.ctx_window_auto_toggle),
            checked = isCurrentModelAutoCtx,
            onCheckedChange = { enabled ->
                if (enabled) {
                    autoContextWin = true
                    modelCtxOverrides = modelCtxOverrides - activeCleanModel
                    val scanned = mergedCtxById[activeCleanModel]
                    val inferred = scanned ?: ContextWindowResolver.inferContextWindow(
                        modelId = activeCleanModel,
                        providerType = pType,
                        category = effCategory
                    )
                    contextWin = inferred.toString()
                } else {
                    val curTokens = (contextWin.toIntOrNull() ?: pType.defaultContextWindow).coerceAtLeast(1024)
                    modelCtxOverrides = modelCtxOverrides + (activeCleanModel to curTokens)
                }
            }
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = isCurrentModelAutoCtx,
                onClick = {
                    autoContextWin = true
                    modelCtxOverrides = modelCtxOverrides - activeCleanModel
                    val scanned = mergedCtxById[activeCleanModel]
                    val inferred = scanned ?: ContextWindowResolver.inferContextWindow(
                        modelId = activeCleanModel,
                        providerType = pType,
                        category = effCategory
                    )
                    contextWin = inferred.toString()
                },
                label = { Text(stringResource(R.string.ctx_window_auto), fontSize = ForgeType.Caption) }
            )
            listOf(8_192, 16_384, 32_768, 65_536, 131_072, 262_144, 1_048_576, 2_000_000).forEach { preset ->
                val curVal = contextWin.toIntOrNull()
                val selectedPreset = !isCurrentModelAutoCtx && curVal == preset
                FilterChip(
                    selected = selectedPreset,
                    onClick = {
                        contextWin = preset.toString()
                        modelCtxOverrides = modelCtxOverrides + (activeCleanModel to preset)
                    },
                    label = { Text(ContextWindowResolver.formatTokensShort(preset), fontSize = ForgeType.Caption) }
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val parsedCtx = contextWin.toIntOrNull()
            val ctxInvalid = contextWin.isNotEmpty() && (parsedCtx == null || parsedCtx < 1024)
            OutlinedTextField(
                value = contextWin,
                onValueChange = { raw ->
                    val digits = raw.filter { c -> c.isDigit() }
                    contextWin = digits
                    val parsed = digits.toIntOrNull()
                    if (parsed != null && parsed >= 1024) {
                        modelCtxOverrides = modelCtxOverrides + (activeCleanModel to parsed)
                    } else if (digits.isEmpty()) {
                        modelCtxOverrides = modelCtxOverrides - activeCleanModel
                    }
                },
                isError = ctxInvalid,
                supportingText = if (ctxInvalid) {
                    { Text("≥ 1024", fontSize = ForgeType.Caption) }
                } else null,
                label = { Text(stringResource(R.string.settings_context_window)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = maxTokensText,
                onValueChange = { maxTokensText = it.filter { c -> c.isDigit() } },
                label = { Text(stringResource(R.string.prov_max_tokens_label)) },
                placeholder = { Text("0 = ${stringResource(R.string.ctx_window_auto)}") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val autoLabel = stringResource(R.string.ctx_window_auto)
            val outPresets = listOf(0 to autoLabel, 2048 to "2K", 4096 to "4K", 8192 to "8K", 16384 to "16K", 32768 to "32K", 65536 to "64K", 128000 to "128K")
            val curMax = maxTokensText.toIntOrNull() ?: 0
            outPresets.forEach { (presetVal, presetLabel) ->
                FilterChip(
                    selected = curMax == presetVal,
                    onClick = { maxTokensText = presetVal.toString() },
                    label = { Text(presetLabel, fontSize = ForgeType.Caption) }
                )
            }
        }

        HorizontalDivider(color = ForgeColors.BorderSubtle)
        Text(
            stringResource(R.string.settings_temperature_fmt, String.format(java.util.Locale.US, "%.2f", temperature)),
            fontSize = ForgeType.Meta,
            color = ForgeColors.TextPrimary
        )
        Slider(value = temperature, onValueChange = { temperature = it }, valueRange = 0f..1.5f)
        SwitchRow(stringResource(R.string.settings_enable_thinking), enableThinking) { enableThinking = it }
        if (!hideKeyBox) {
            SwitchRow(stringResource(R.string.settings_auto_rotate_keys), autoRotate) { autoRotate = it }
        }
    }

    // 11. Advanced Custom External / Protocol / JSON / SSL Section
    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .clip(ForgeRadius.ShapeS)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showAdvanced = !showAdvanced },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        FmIcons.Settings,
                        contentDescription = null,
                        tint = ForgeColors.AccentAmber,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.prov_advanced_toggle),
                        fontSize = ForgeType.Meta,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TextPrimary
                    )
                }
                Icon(
                    if (showAdvanced) FmIcons.ChevronUp else FmIcons.ChevronDown,
                    contentDescription = null,
                    tint = ForgeColors.TextSecondary
                )
            }

            AnimatedVisibility(visible = showAdvanced) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider(color = ForgeColors.BorderSubtle)
                    if (isBuiltInCloud) {
                        ProtocolAndAuthFields()
                        SwitchRow(
                            title = stringResource(R.string.prov_raw_url_toggle),
                            checked = rawEndpointUrl,
                            subtitle = stringResource(R.string.prov_raw_url_sub),
                            onCheckedChange = { rawEndpointUrl = it }
                        )
                    }

                    ProviderProxyFields(proxyDraft,proxyPortText,{proxyPortText=it},{proxyDraft=it})
                    ProviderPricingFields(modelId.trim().ifBlank { pType.defaultModel },modelPrices[modelId.trim().ifBlank { pType.defaultModel }]) { price ->
                        val key=modelId.trim().ifBlank { pType.defaultModel }
                        modelPrices=if(price==null) modelPrices-key else modelPrices+(key to price)
                    }

                    HorizontalDivider(color=ForgeColors.BorderSubtle)
                    OutlinedTextField(
                        value = modelsEndpointUrl,
                        onValueChange = { modelsEndpointUrl = it },
                        label = { Text(stringResource(R.string.prov_models_url_label)) },
                        placeholder = { Text("https://api.example.com/v1/models") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    ExtraBodyJsonField(
                        extraBodyJson = extraBodyJson,
                        onExtraBodyJsonChange = { extraBodyJson = it }
                    )

                    if (!showHeadersInConnectionCard) {
                        CustomHeadersEditorCard(
                            headersJson = headersJson,
                            onHeadersJsonChange = { headersJson = it },
                            keySeed = selectedProvId,
                            compact = true
                        )
                    }

                    OutlinedTextField(
                        value = timeoutSecText,
                        onValueChange = { timeoutSecText = it.filter { c -> c.isDigit() }.take(4) },
                        label = { Text(stringResource(R.string.prov_timeout_sec_label)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    SwitchRow(
                        title = stringResource(R.string.prov_insecure_ssl_toggle),
                        checked = allowInsecureSsl,
                        onCheckedChange = { allowInsecureSsl = it }
                    )
                }
            }
        }
    }

    // 12. Live Connection Test + Save / Save & Activate Buttons
    val canSaveDraft = headersParseResult.isValid && extraBodyValid
    OutlinedButton(
        enabled = !isTestingConn && canSaveDraft,
        border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.75f)),
        onClick = {
            val draft = buildDraftConfig()
            isTestingConn = true
            connTestResult = null
            vm.testProviderConnection(draft) { res ->
                isTestingConn = false
                connTestResult = res
            }
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        if (isTestingConn) {
            CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = ForgeColors.AccentAmber)
        } else {
            Icon(FmIcons.Turbo, null, tint = ForgeColors.AccentAmber, modifier = Modifier.size(17.dp))
        }
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = if (isTestingConn) stringResource(R.string.prov_testing_connection) else stringResource(R.string.prov_test_connection_btn),
            color = ForgeColors.TextPrimary,
            fontWeight = FontWeight.SemiBold
        )
    }

    connTestResult?.let { res ->
        val accent = if (res.success) ForgeColors.AccentEmerald else ForgeColors.DangerRed
        Surface(
            color = accent.copy(alpha = 0.14f),
            shape = ForgeRadius.ShapeS,
            border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = if (res.success) {
                    stringResource(
                        R.string.prov_test_ok_fmt,
                        res.latencyMs,
                        res.replyPreview.ifBlank { "OK" }
                    )
                } else {
                    stringResource(R.string.prov_test_err_fmt, res.errorMessage)
                },
                fontSize = ForgeType.Caption,
                color = ForgeColors.TextPrimary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Button(
            enabled = canSaveDraft,
            onClick = {
                vm.saveProviderConfig(buildDraftConfig(), makeActive = true)
            },
            modifier = Modifier.weight(1.35f)
        ) {
            Text(
                stringResource(R.string.prov_save_and_activate),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
        OutlinedButton(
            enabled = canSaveDraft,
            border = BorderStroke(1.dp, ForgeColors.BorderHighlight),
            onClick = {
                vm.saveProviderConfig(buildDraftConfig(), makeActive = false)
            },
            modifier = Modifier.weight(1f)
        ) {
            Text(
                stringResource(R.string.action_save),
                color = ForgeColors.TextPrimary,
                maxLines = 1,
                softWrap = false
            )
        }
    }

    // Dialog 0: 1-Tap JSON / cURL AI Config Importer
    if (showImportJsonDialog) {
        ImportProviderJsonDialog(
            onDismiss = { showImportJsonDialog = false },
            onImport = { importedCfg ->
                vm.saveProviderConfig(importedCfg, makeActive = true)
                categoryFilter = null
                selectedProvId = importedCfg.providerId
                showImportJsonDialog = false
                vm.scanModelsForProvider(
                    config = importedCfg,
                    persistContextUpdate = true,
                    onStatus = { msg, isErr ->
                        scanStatus = msg
                        scanIsError = isErr
                    }
                )
            }
        )
    }

    // Dialog A: 1-Tap Local Network AI Scanner
    if (showLanScannerDialog) {
        LanAiScannerDialog(
            vm = vm,
            onDismiss = { showLanScannerDialog = false },
            onConnected = { createdCfg ->
                categoryFilter = null
                selectedProvId = createdCfg.providerId
                showLanScannerDialog = false
            }
        )
    }

    // Dialog B: Add Local LAN or Custom External Provider Wizard
    createDialogCategory?.let { targetCat ->
        AddCustomOrLanProviderDialog(
            category = targetCat,
            onDismiss = { createDialogCategory = null },
            onCreate = { createdCfg, makeActive ->
                vm.saveProviderConfig(createdCfg, makeActive = makeActive)
                categoryFilter = null
                selectedProvId = createdCfg.providerId
                createDialogCategory = null
                if (createdCfg.baseUrl.isNotBlank() && !createdCfg.baseUrl.contains("example.com", ignoreCase = true)) {
                    vm.scanModelsForProvider(
                        config = createdCfg,
                        persistContextUpdate = true,
                        onStatus = { msg, isErr ->
                            scanStatus = msg
                            scanIsError = isErr
                        }
                    )
                }
            }
        )
    }

    // Dialog C: Confirm Deleting Any Provider (Built-in or Custom/LAN)
    if (showDeleteProviderDialog) {
        val providerDisplayName = saved.resolvedDisplayName(context)
        AlertDialog(
            onDismissRequest = { showDeleteProviderDialog = false },
            title = {
                Text(
                    text = stringResource(R.string.prov_delete_confirm_title),
                    fontSize = ForgeType.Title,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.prov_delete_confirm_body_fmt, providerDisplayName),
                    fontSize = ForgeType.Meta,
                    lineHeight = 18.sp,
                    color = ForgeColors.TextPrimary
                )
            },
            dismissButton = {
                TextButton(onClick = { showDeleteProviderDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ForgeColors.DangerRed,
                        contentColor = ForgeColors.contentOn(ForgeColors.DangerRed)
                    ),
                    onClick = {
                        val idToDelete = selectedProvId
                        val nextId = orderedProviders.firstOrNull { it.providerId != idToDelete }?.providerId
                        vm.removeProvider(idToDelete)
                        if (nextId != null) {
                            selectedProvId = nextId
                        }
                        showDeleteProviderDialog = false
                    }
                ) {
                    Text(stringResource(R.string.prov_delete_btn))
                }
            }
        )
    }

    // Dialog D: Reset Default Built-in AI Providers List with Optional Wipe Keys Checkbox
    if (showResetDefaultsDialog) {
        AlertDialog(
            onDismissRequest = { showResetDefaultsDialog = false },
            title = {
                Text(
                    text = stringResource(R.string.prov_reset_confirm_title),
                    fontSize = ForgeType.Title,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.prov_reset_confirm_body),
                        fontSize = ForgeType.Meta,
                        lineHeight = 18.sp,
                        color = ForgeColors.TextPrimary
                    )
                    Surface(
                        color = ForgeColors.SurfaceCard,
                        shape = ForgeRadius.ShapeS,
                        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ForgeRadius.ShapeS)
                            .clickable { wipeKeysChecked = !wipeKeysChecked }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Checkbox(
                                checked = wipeKeysChecked,
                                onCheckedChange = { wipeKeysChecked = it }
                            )
                            Text(
                                text = stringResource(R.string.prov_reset_wipe_keys_label),
                                fontSize = ForgeType.Caption,
                                lineHeight = 16.sp,
                                color = if (wipeKeysChecked) ForgeColors.DangerRed else ForgeColors.TextPrimary
                            )
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetDefaultsDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.resetBuiltInProviders(clearApiKeys = wipeKeysChecked)
                        showResetDefaultsDialog = false
                    }
                ) {
                    Text(stringResource(R.string.prov_reset_confirm_btn))
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanAiScannerDialog(
    vm: MainViewModel,
    onDismiss: () -> Unit,
    onConnected: (ProviderConfig) -> Unit
) {
    var customHost by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(true) }
    var probingSpecific by remember { mutableStateOf(false) }
    var connectingDirect by remember { mutableStateOf(false) }
    var requestSeq by remember { mutableStateOf(0) }
    var discovered by remember { mutableStateOf<List<DiscoveredLanAiServer>>(emptyList()) }

    fun triggerFullScan() {
        val seq = ++requestSeq
        probingSpecific = false
        scanning = true
        vm.scanLanAiServers(customHost) { found ->
            if (seq == requestSeq) {
                discovered = found
                scanning = false
            }
        }
    }

    fun triggerProbeSpecificHost() {
        val target = customHost.trim()
        if (target.isEmpty()) {
            triggerFullScan()
            return
        }
        val seq = ++requestSeq
        scanning = false
        probingSpecific = true
        vm.probeSpecificLanHost(target) { found ->
            if (seq == requestSeq) {
                discovered = found
                probingSpecific = false
            }
        }
    }

    fun triggerDirectConnect() {
        val target = customHost.trim()
        if (target.isEmpty() || connectingDirect) return
        val seq = ++requestSeq
        scanning = false
        probingSpecific = false
        connectingDirect = true
        vm.connectDirectLanInput(target) { cfg ->
            if (seq == requestSeq) {
                connectingDirect = false
                if (cfg != null) {
                    onConnected(cfg)
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        triggerFullScan()
    }

    val hasHostInput = customHost.trim().isNotEmpty()
    val busy = scanning || probingSpecific || connectingDirect

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.lan_scanner_title),
                fontSize = ForgeType.Title,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.lan_scanner_desc),
                    fontSize = ForgeType.Caption,
                    lineHeight = 16.sp,
                    color = ForgeColors.TextSecondary
                )

                OutlinedTextField(
                    value = customHost,
                    onValueChange = { customHost = it },
                    label = { Text(stringResource(R.string.lan_scanner_host_hint), fontSize = ForgeType.Caption, maxLines = 1) },
                    placeholder = { Text("192.168.1.50:1234 / 100.64.0.2", fontSize = ForgeType.Caption) },
                    trailingIcon = {
                        if (customHost.isNotEmpty()) {
                            IconButton(onClick = { customHost = "" }, modifier = Modifier.size(28.dp)) {
                                Icon(FmIcons.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { triggerProbeSpecificHost() }),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ForgeActionPill(
                        text = stringResource(R.string.lan_scanner_probe_host_btn),
                        icon = FmIcons.Search,
                        accentColor = ForgeColors.AccentCyan,
                        active = hasHostInput && !probingSpecific,
                        enabled = hasHostInput && !probingSpecific && !connectingDirect,
                        minHeight = 38.dp,
                        modifier = Modifier.weight(1f),
                        onClick = { triggerProbeSpecificHost() }
                    )
                    ForgeActionPill(
                        text = stringResource(R.string.lan_scanner_connect_direct_btn),
                        icon = FmIcons.Turbo,
                        accentColor = ForgeColors.AccentAmber,
                        active = hasHostInput && !connectingDirect,
                        enabled = hasHostInput && !connectingDirect,
                        minHeight = 38.dp,
                        modifier = Modifier.weight(1f),
                        onClick = { triggerDirectConnect() }
                    )
                }

                ForgeActionPill(
                    text = stringResource(R.string.lan_scanner_scan_subnet_btn),
                    icon = FmIcons.Refresh,
                    accentColor = ForgeColors.AccentEmerald,
                    active = !busy,
                    enabled = !scanning && !connectingDirect,
                    minHeight = 38.dp,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { triggerFullScan() }
                )

                if (busy) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(vertical = 8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            text = if (probingSpecific || connectingDirect) {
                                stringResource(R.string.lan_scanner_probing_host)
                            } else {
                                stringResource(R.string.lan_scanner_scanning)
                            },
                            fontSize = ForgeType.Meta,
                            color = ForgeColors.AccentCyan
                        )
                    }
                } else if (discovered.isEmpty()) {
                    Surface(
                        color = ForgeColors.SurfaceCard,
                        shape = ForgeRadius.ShapeS,
                        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.lan_scanner_empty),
                            fontSize = ForgeType.Caption,
                            lineHeight = 17.sp,
                            color = ForgeColors.TextSecondary,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                } else {
                    Text(
                        text = stringResource(R.string.lan_scanner_found_fmt, discovered.size),
                        fontSize = ForgeType.Meta,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.AccentEmerald
                    )
                    discovered.forEach { srv ->
                        Surface(
                            color = ForgeColors.SurfaceCard,
                            shape = ForgeRadius.ShapeS,
                            border = BorderStroke(1.dp, ForgeColors.AccentEmerald.copy(alpha = 0.55f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(
                                            text = srv.engineLabel,
                                            fontSize = ForgeType.Meta,
                                            fontWeight = FontWeight.Bold,
                                            color = ForgeColors.TextPrimary
                                        )
                                        Text(
                                            text = "${srv.baseUrl} • ${srv.latencyMs} ms",
                                            fontFamily = MonoFont,
                                            fontSize = ForgeType.Caption,
                                            color = ForgeColors.AccentCyan
                                        )
                                    }
                                    ForgeActionPill(
                                        text = stringResource(R.string.lan_scanner_connect_btn),
                                        accentColor = ForgeColors.AccentEmerald,
                                        active = true,
                                        onClick = {
                                            val cfg = vm.connectDiscoveredLanServer(srv)
                                            onConnected(cfg)
                                        }
                                    )
                                }
                                if (srv.models.isNotEmpty()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        srv.models.take(8).forEach { mName ->
                                            val ctxBadge = srv.modelContextLengths[mName]
                                                ?.takeIf { it >= 1024 }
                                                ?.let { " · ${ContextWindowResolver.formatTokensShort(it)}" }
                                                .orEmpty()
                                            ForgeActionPill(
                                                text = "$mName$ctxBadge",
                                                fontSize = ForgeType.Caption,
                                                minHeight = 26.dp,
                                                horizontalPadding = 8.dp,
                                                verticalPadding = 3.dp,
                                                onClick = {
                                                    val cfg = vm.connectDiscoveredLanServer(srv, selectedModel = mName)
                                                    onConnected(cfg)
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddCustomOrLanProviderDialog(
    category: ProviderCategory,
    onDismiss: () -> Unit,
    onCreate: (ProviderConfig, Boolean) -> Unit
) {
    val context = LocalContext.current
    val isLan = category == ProviderCategory.LOCAL_LAN

    val cfOllamaPresetLabel = stringResource(R.string.prov_preset_cf_ollama)
    val presets = remember(isLan, cfOllamaPresetLabel) {
        if (isLan) {
            listOf(
                NewProviderPreset(
                    chipLabel = "Ollama (Wi-Fi :11434)",
                    defaultName = "Ollama LAN",
                    baseUrl = "http://192.168.1.100:11434",
                    modelId = "qwen2.5-coder:7b",
                    wireProtocol = WireProtocol.OLLAMA_NATIVE,
                    authMode = ProviderAuthMode.NONE,
                    contextWindow = 32_768
                ),
                NewProviderPreset(
                    chipLabel = "Ollama (Termux 127.0.0.1)",
                    defaultName = "Ollama Termux",
                    baseUrl = "http://127.0.0.1:11434",
                    modelId = "qwen2.5-coder:7b",
                    wireProtocol = WireProtocol.OLLAMA_NATIVE,
                    authMode = ProviderAuthMode.NONE,
                    contextWindow = 32_768
                ),
                NewProviderPreset(
                    chipLabel = "LM Studio (:1234)",
                    defaultName = "LM Studio PC",
                    baseUrl = "http://192.168.1.100:1234/v1",
                    modelId = "local-model",
                    wireProtocol = WireProtocol.OPENAI_COMPAT,
                    authMode = ProviderAuthMode.NONE,
                    contextWindow = 32_768
                ),
                NewProviderPreset(
                    chipLabel = "llama.cpp (:8080)",
                    defaultName = "llama.cpp Server",
                    baseUrl = "http://192.168.1.100:8080/v1",
                    modelId = "local-model",
                    wireProtocol = WireProtocol.OPENAI_COMPAT,
                    authMode = ProviderAuthMode.NONE,
                    contextWindow = 32_768
                ),
                NewProviderPreset(
                    chipLabel = "KoboldCpp (:5001)",
                    defaultName = "KoboldCpp LAN",
                    baseUrl = "http://192.168.1.100:5001/v1",
                    modelId = "koboldcpp",
                    wireProtocol = WireProtocol.OPENAI_COMPAT,
                    authMode = ProviderAuthMode.NONE,
                    contextWindow = 32_768
                ),
                NewProviderPreset(
                    chipLabel = "vLLM / SGLang (:8000)",
                    defaultName = "vLLM GPU Server",
                    baseUrl = "http://192.168.1.100:8000/v1",
                    modelId = "local-model",
                    wireProtocol = WireProtocol.OPENAI_COMPAT,
                    authMode = ProviderAuthMode.NONE,
                    contextWindow = 65_536
                ),
                NewProviderPreset(
                    chipLabel = "Jan (:1337)",
                    defaultName = "Jan Local AI",
                    baseUrl = "http://192.168.1.100:1337/v1",
                    modelId = "local-model",
                    wireProtocol = WireProtocol.OPENAI_COMPAT,
                    authMode = ProviderAuthMode.NONE,
                    contextWindow = 32_768
                )
            )
        } else {
            listOf(
                NewProviderPreset(
                    chipLabel = cfOllamaPresetLabel,
                    defaultName = "Ollama Cloudflare",
                    baseUrl = "https://ollama.example.com/v1",
                    modelId = "",
                    wireProtocol = WireProtocol.OPENAI_COMPAT,
                    authMode = ProviderAuthMode.NONE,
                    contextWindow = 32_768
                ),
                NewProviderPreset(
                    chipLabel = "OpenAI-Compatible (/v1)",
                    defaultName = "Custom OpenAI API",
                    baseUrl = "https://api.example.com/v1",
                    modelId = "gpt-4o",
                    wireProtocol = WireProtocol.OPENAI_COMPAT,
                    authMode = ProviderAuthMode.BEARER,
                    contextWindow = 128_000
                ),
                NewProviderPreset(
                    chipLabel = "OpenAI Responses (/v1/responses)",
                    defaultName = "Custom Responses API",
                    baseUrl = "https://api.example.com/v1",
                    modelId = "gpt-5.4",
                    wireProtocol = WireProtocol.OPENAI_RESPONSES,
                    authMode = ProviderAuthMode.BEARER,
                    contextWindow = 200_000
                ),
                NewProviderPreset(
                    chipLabel = "Anthropic Proxy (/v1/messages)",
                    defaultName = "Custom Claude Gateway",
                    baseUrl = "https://api.example.com",
                    modelId = "claude-sonnet-4-6",
                    wireProtocol = WireProtocol.ANTHROPIC,
                    authMode = ProviderAuthMode.X_API_KEY,
                    contextWindow = 200_000
                ),
                NewProviderPreset(
                    chipLabel = "Gemini Gateway (/v1beta)",
                    defaultName = "Custom Gemini Proxy",
                    baseUrl = "https://api.example.com",
                    modelId = "gemini-2.5-pro",
                    wireProtocol = WireProtocol.GEMINI,
                    authMode = ProviderAuthMode.QUERY_KEY,
                    contextWindow = 1_000_000
                ),
                NewProviderPreset(
                    chipLabel = "Azure / Exact Endpoint URL",
                    defaultName = "Azure / Raw Endpoint",
                    baseUrl = "https://YOUR-RESOURCE.openai.azure.com/openai/deployments/MODEL/chat/completions?api-version=2024-10-21",
                    modelId = "gpt-4o",
                    wireProtocol = WireProtocol.OPENAI_COMPAT,
                    authMode = ProviderAuthMode.CUSTOM_HEADER,
                    contextWindow = 128_000,
                    rawEndpointUrl = true,
                    customAuthHeader = "api-key"
                )
            )
        }
    }

    val initial = presets.first()
    // Manual entry is the default: fields start empty; a template only prefills them when tapped.
    var manualMode by remember(isLan) { mutableStateOf(true) }
    var name by remember(isLan) { mutableStateOf("") }
    var baseUrl by remember(isLan) { mutableStateOf("") }
    var modelId by remember(isLan) { mutableStateOf("") }
    var wireProto by remember(isLan) { mutableStateOf(initial.wireProtocol) }
    var authMode by remember(isLan) { mutableStateOf(if (isLan) ProviderAuthMode.NONE else ProviderAuthMode.BEARER) }
    var apiKey by remember(isLan) { mutableStateOf("") }
    var rawEndpoint by remember(isLan) { mutableStateOf(initial.rawEndpointUrl) }
    var customHeader by remember(isLan) { mutableStateOf(initial.customAuthHeader) }
    var customHeadersJson by remember(isLan) { mutableStateOf("{}") }
    var contextWindow by remember(isLan) { mutableStateOf(initial.contextWindow.toString()) }
    var contextEdited by remember(isLan) { mutableStateOf(false) }
    var showNestedImport by remember { mutableStateOf(false) }

    val customHeadersValid = remember(customHeadersJson) {
        com.forgemind.app.llm.CustomHeadersParser.parse(customHeadersJson).isValid
    }

    fun buildCreatedConfig(): ProviderConfig {
        val prefix = if (isLan) "lan" else "custom"
        val id = "${prefix}_${UUID.randomUUID().toString().take(8)}"
        val trimmedModel = modelId.trim()
        return ProviderConfig(
            providerId = id,
            customDisplayName = name.trim().ifBlank {
                baseUrl.trim().substringAfter("://").substringBefore('/').ifBlank { initial.defaultName }
            },
            baseUrl = baseUrl.trim(),
            modelId = trimmedModel,
            apiKeysRaw = apiKey.trim(),
            customHeadersJson = com.forgemind.app.llm.CustomHeadersParser.normalizeToJson(customHeadersJson),
            contextWindow = (contextWindow.toIntOrNull() ?: initial.contextWindow).coerceAtLeast(1024),
            autoContextWindow = !contextEdited,
            modelContextOverrides = if (contextEdited && trimmedModel.isNotEmpty()) {
                mapOf(trimmedModel to (contextWindow.toIntOrNull() ?: initial.contextWindow).coerceAtLeast(1024))
            } else emptyMap(),
            isUserCreated = true,
            categoryOverride = category,
            wireProtocolOverride = wireProto,
            authMode = authMode,
            customAuthHeader = customHeader.trim().ifBlank { "X-API-Key" },
            rawEndpointUrl = rawEndpoint,
            savedModels = if (trimmedModel.isNotEmpty()) listOf(trimmedModel) else emptyList()
        )
    }

    if (showNestedImport) {
        ImportProviderJsonDialog(
            targetCategory = category,
            onDismiss = { showNestedImport = false },
            onImport = { imported ->
                showNestedImport = false
                onCreate(imported, true)
            }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(if (isLan) R.string.add_prov_lan_title else R.string.add_prov_custom_title),
                fontSize = ForgeType.Title,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ForgeActionPill(
                    text = stringResource(R.string.prov_btn_import_json),
                    icon = FmIcons.FileCode,
                    accentColor = ForgeColors.AccentCyan,
                    active = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { showNestedImport = true }
                )

                Text(
                    stringResource(R.string.add_prov_preset_label),
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilterChip(
                        selected = manualMode,
                        onClick = {
                            manualMode = true
                            name = ""
                            baseUrl = ""
                            modelId = ""
                            customHeadersJson = "{}"
                        },
                        label = { Text(stringResource(R.string.add_prov_manual), fontSize = ForgeType.Caption) }
                    )
                    presets.forEach { p ->
                        FilterChip(
                            selected = !manualMode && baseUrl == p.baseUrl && wireProto == p.wireProtocol,
                            onClick = {
                                manualMode = false
                                name = p.defaultName
                                baseUrl = p.baseUrl
                                modelId = p.modelId
                                wireProto = p.wireProtocol
                                authMode = p.authMode
                                rawEndpoint = p.rawEndpointUrl
                                customHeader = p.customAuthHeader
                                contextWindow = p.contextWindow.toString(); contextEdited = true
                                if (p.chipLabel == cfOllamaPresetLabel) {
                                    customHeadersJson = com.forgemind.app.llm.CustomHeadersParser.toPrettyJson(
                                        linkedMapOf(
                                            "CF-Access-Client-Id" to "",
                                            "CF-Access-Client-Secret" to ""
                                        )
                                    )
                                }
                            },
                            label = { Text(p.chipLabel, fontSize = ForgeType.Caption) }
                        )
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.prov_custom_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text(if (rawEndpoint) "Endpoint URL (Exact)" else "Base URL") },
                    placeholder = { Text(if (isLan) "http://192.168.1.50:1234/v1" else "https://api.example.com/v1") },
                    isError = baseUrl.isBlank(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = modelId,
                    onValueChange = { modelId = it },
                    label = { Text("Model ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = contextWindow,
                    onValueChange = { v -> contextWindow = v.filter { it.isDigit() }.take(8); contextEdited = true },
                    label = { Text(stringResource(R.string.ctx_window_custom_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    stringResource(R.string.prov_wire_protocol_label),
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    WireProtocol.entries.forEach { wp ->
                        FilterChip(
                            selected = wireProto == wp,
                            onClick = { wireProto = wp },
                            label = { Text(wp.localizedLabel(context), fontSize = ForgeType.Caption) }
                        )
                    }
                }

                Text(
                    stringResource(R.string.prov_auth_mode_label),
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ProviderAuthMode.entries.forEach { m ->
                        FilterChip(
                            selected = authMode == m,
                            onClick = { authMode = m },
                            label = { Text(m.localizedLabel(context), fontSize = ForgeType.Caption) }
                        )
                    }
                }

                if (authMode == ProviderAuthMode.CUSTOM_HEADER) {
                    OutlinedTextField(
                        value = customHeader,
                        onValueChange = { customHeader = it },
                        label = { Text(stringResource(R.string.prov_custom_header_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (authMode != ProviderAuthMode.NONE) {
                    com.forgemind.app.ui.components.SecretOutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text(stringResource(R.string.settings_api_keys_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                SwitchRow(
                    title = stringResource(R.string.prov_raw_url_toggle),
                    checked = rawEndpoint,
                    onCheckedChange = { rawEndpoint = it }
                )

                CustomHeadersEditorCard(
                    headersJson = customHeadersJson,
                    onHeadersJsonChange = { customHeadersJson = it },
                    keySeed = isLan,
                    compact = true
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(buildCreatedConfig(), true) },
                enabled = baseUrl.isNotBlank() && customHeadersValid
            ) {
                Text(stringResource(R.string.prov_save_and_activate))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoiceSettingsPane(vm: MainViewModel) {
    val context = LocalContext.current
    val saved by vm.voiceSettings.collectAsState()
    val voices by vm.xttsVoices.collectAsState()
    val defaultVoice by vm.xttsDefaultVoice.collectAsState()
    val edgeVoices by vm.edgeTtsVoices.collectAsState()

    var sttProvider by remember { mutableStateOf(saved.sttProvider) }
    var sttBaseUrl by remember { mutableStateOf(saved.sttBaseUrl) }
    var sttApiKey by remember { mutableStateOf(saved.sttApiKey) }
    var showSttKey by remember { mutableStateOf(false) }
    var sttModel by remember { mutableStateOf(saved.sttModel) }
    var sttLanguage by remember { mutableStateOf(saved.sttLanguage) }
    var autoSendVoice by remember { mutableStateOf(saved.autoSendAfterVoice) }
    var voiceInterruptMode by remember { mutableStateOf(saved.voiceInterruptMode) }
    var sttFallback by remember { mutableStateOf(saved.sttAutoFallback) }

    var ttsProvider by remember { mutableStateOf(saved.ttsProvider) }
    var edgeTtsVoice by remember { mutableStateOf(saved.edgeTtsVoice.ifBlank { "auto" }) }
    var edgeTtsPitchHz by remember { mutableFloatStateOf(saved.edgeTtsPitchHz.toFloat()) }
    var edgeVoicesStatus by remember { mutableStateOf<String?>(null) }
    var edgeVoicesOk by remember { mutableStateOf<Boolean?>(null) }
    var showEdgeVoicePicker by remember { mutableStateOf(false) }
    var edgeVoiceQuery by remember { mutableStateOf("") }

    var xttsBaseUrl by remember { mutableStateOf(saved.xttsBaseUrl) }
    var xttsVoice by remember {
        mutableStateOf(
            saved.xttsVoice.takeUnless { it.equals("__default__", ignoreCase = true) } ?: ""
        )
    }
    var xttsExternalUrl by remember { mutableStateOf(saved.xttsExternalUrl) }
    var xttsExternalVoice by remember {
        mutableStateOf(
            saved.xttsExternalVoice.takeUnless { it.equals("__default__", ignoreCase = true) } ?: ""
        )
    }
    var xttsPitch by remember { mutableFloatStateOf(saved.xttsPitch) }
    var xttsKeepTempo by remember { mutableStateOf(saved.xttsKeepTempo) }
    var ttsSpeed by remember { mutableFloatStateOf(saved.ttsSpeed) }
    var xttsCfId by remember { mutableStateOf(saved.xttsCfClientId) }
    var xttsCfSecret by remember { mutableStateOf(saved.xttsCfClientSecret) }
    var showXttsCfSecret by remember { mutableStateOf(false) }
    var xttsBearer by remember { mutableStateOf(saved.xttsBearerToken) }
    var xttsExternalBearer by remember { mutableStateOf(saved.xttsExternalBearerToken) }
    var showXttsBearer by remember { mutableStateOf(false) }
    var openAiTtsUrl by remember { mutableStateOf(saved.openAiTtsUrl) }
    var openAiTtsKey by remember { mutableStateOf(saved.openAiTtsKey) }
    var showOpenAiTtsKey by remember { mutableStateOf(false) }
    var openAiTtsModel by remember { mutableStateOf(saved.openAiTtsModel) }
    var openAiTtsVoice by remember { mutableStateOf(saved.openAiTtsVoice) }
    var xttsLanguage by remember { mutableStateOf(saved.xttsLanguage) }
    var autoSpeakMode by remember { mutableStateOf(saved.autoSpeakMode()) }
    var skipCode by remember { mutableStateOf(saved.skipCodeInTts) }
    var xttsTestStatus by remember { mutableStateOf<String?>(null) }
    var xttsTestOk by remember { mutableStateOf<Boolean?>(null) }
    var showVoicePicker by remember { mutableStateOf(false) }
    var voiceQuery by remember { mutableStateOf("") }

    // Keep externally changed controls (Edge overlay toggles, default voice auto-fill, live speed)
    // in sync without wiping unsaved text drafts the user is typing.
    LaunchedEffect(saved.autoSpeakReplies, saved.streamSpeakReplies, saved.ttsSpeed, saved.xttsVoice, saved.xttsExternalVoice) {
        autoSpeakMode = saved.autoSpeakMode()
        ttsSpeed = saved.ttsSpeed
        if (xttsVoice.isBlank() && saved.xttsVoice.isNotBlank() && !saved.xttsVoice.equals("__default__", ignoreCase = true)) {
            xttsVoice = saved.xttsVoice
        }
        if (xttsExternalVoice.isBlank() && saved.xttsExternalVoice.isNotBlank() && !saved.xttsExternalVoice.equals("__default__", ignoreCase = true)) {
            xttsExternalVoice = saved.xttsExternalVoice
        }
    }

    fun currentDraft() = saved.copy(
        sttProvider = sttProvider,
        sttBaseUrl = sttBaseUrl,
        sttApiKey = sttApiKey,
        sttModel = sttModel,
        sttLanguage = sttLanguage,
        autoSendAfterVoice = autoSendVoice,
        voiceInterruptMode = voiceInterruptMode,
        sttAutoFallback = sttFallback,
        ttsProvider = ttsProvider,
        edgeTtsVoice = edgeTtsVoice.ifBlank { "auto" },
        edgeTtsPitchHz = kotlin.math.round(edgeTtsPitchHz).toInt().coerceIn(-50, 50),
        xttsBaseUrl = xttsBaseUrl,
        xttsVoice = xttsVoice,
        xttsLanguage = xttsLanguage.ifBlank { "en" },
        xttsExternalUrl = xttsExternalUrl,
        xttsExternalVoice = xttsExternalVoice,
        xttsPitch = xttsPitch,
        xttsKeepTempo = xttsKeepTempo,
        ttsSpeed = ttsSpeed,
        xttsCfClientId = xttsCfId,
        xttsCfClientSecret = xttsCfSecret,
        xttsBearerToken = xttsBearer,
        xttsExternalBearerToken = xttsExternalBearer,
        openAiTtsUrl = openAiTtsUrl,
        openAiTtsKey = openAiTtsKey,
        openAiTtsModel = openAiTtsModel,
        openAiTtsVoice = openAiTtsVoice,
        skipCodeInTts = skipCode
    ).withAutoSpeakMode(autoSpeakMode)

    SectionQuickGuideCard(
        title = stringResource(R.string.guide_voice_title),
        subtitle = stringResource(R.string.guide_voice_subtitle),
        body = stringResource(R.string.guide_voice_body)
    )

    com.forgemind.app.ui.components.RealtimeVoiceSettingsCard(vm)

    Text(stringResource(R.string.settings_stt_title), fontSize = ForgeType.Body, fontWeight = FontWeight.Bold, color = ForgeColors.AccentBlue)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        SttProviderType.entries.forEach { s ->
            FilterChip(
                selected = sttProvider == s,
                onClick = {
                    sttProvider = s
                    vm.saveVoiceSettings(currentDraft().copy(sttProvider = s))
                },
                label = { Text(s.localizedLabel(context).substringBefore(" ("), fontSize = ForgeType.Caption) }
            )
        }
    }

    if (sttProvider != SttProviderType.ANDROID_SPEECH) {
        OutlinedTextField(
            value = sttApiKey,
            onValueChange = { sttApiKey = it },
            label = { Text(stringResource(R.string.settings_stt_api_key)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = if (showSttKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showSttKey = !showSttKey }) {
                    Icon(
                        imageVector = if (showSttKey) FmIcons.LockOpen else FmIcons.Lock,
                        contentDescription = stringResource(if (showSttKey) R.string.action_hide_secret else R.string.action_show_secret),
                        modifier = Modifier.size(18.dp)
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = sttBaseUrl,
            onValueChange = { sttBaseUrl = it },
            label = { Text(stringResource(R.string.settings_stt_base_url)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = sttModel,
                onValueChange = { sttModel = it },
                label = { Text(stringResource(R.string.settings_stt_model)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = sttLanguage,
                onValueChange = { sttLanguage = it },
                label = { Text(stringResource(R.string.settings_language_label)) },
                singleLine = true,
                modifier = Modifier.weight(0.55f)
            )
        }
    } else {
        OutlinedTextField(
            value = sttLanguage,
            onValueChange = { sttLanguage = it },
            label = { Text(stringResource(R.string.settings_language_label)) },
            placeholder = { Text("auto / en-US / ru-RU") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
    SwitchRow(stringResource(R.string.settings_auto_send_voice), autoSendVoice) {
        autoSendVoice = it
        vm.saveVoiceSettings(currentDraft().copy(autoSendAfterVoice = it))
    }
    Text(
        stringResource(R.string.settings_voice_interrupt_title),
        fontSize = ForgeType.Meta,
        fontWeight = FontWeight.SemiBold,
        color = ForgeColors.TextPrimary
    )
    Text(
        stringResource(R.string.settings_voice_interrupt_desc),
        fontSize = ForgeType.Caption,
        color = ForgeColors.TextSecondary
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        listOf(
            VoiceInterruptMode.OFF to R.string.settings_voice_interrupt_off,
            VoiceInterruptMode.CLASSIC_ONLY to R.string.settings_voice_interrupt_classic,
            VoiceInterruptMode.WINDOWED_ONLY to R.string.settings_voice_interrupt_windowed,
            VoiceInterruptMode.BOTH to R.string.settings_voice_interrupt_both
        ).forEach { (mode, labelRes) ->
            FilterChip(
                selected = voiceInterruptMode == mode,
                onClick = {
                    voiceInterruptMode = mode
                    vm.saveVoiceSettings(currentDraft().copy(voiceInterruptMode = mode))
                },
                label = { Text(stringResource(labelRes), fontSize = ForgeType.Caption) }
            )
        }
    }
    SwitchRow(
        stringResource(R.string.settings_stt_fallback),
        sttFallback
    ) {
        sttFallback = it
        vm.saveVoiceSettings(currentDraft().copy(sttAutoFallback = it))
    }

    HorizontalDivider(color = ForgeColors.BorderSubtle)

    Text(stringResource(R.string.settings_tts_title), fontSize = ForgeType.Body, fontWeight = FontWeight.Bold, color = ForgeColors.AccentEmerald)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        TtsProviderType.entries.forEach { t ->
            FilterChip(
                selected = ttsProvider == t,
                onClick = {
                    ttsProvider = t
                    xttsTestStatus = null
                    vm.saveVoiceSettings(currentDraft().copy(ttsProvider = t))
                },
                label = { Text(t.localizedLabel(context).substringBefore(" ("), fontSize = ForgeType.Caption) }
            )
        }
    }

    val ttsSamplePhrase = stringResource(R.string.settings_tts_sample_phrase)

    if (ttsProvider == TtsProviderType.MICROSOFT_EDGE) {
        Surface(
            color = ForgeColors.AccentEmerald.copy(alpha = 0.12f),
            shape = ForgeRadius.ShapeS,
            border = BorderStroke(1.dp, ForgeColors.AccentEmerald.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = stringResource(R.string.edge_tts_free_info),
                fontSize = ForgeType.Caption,
                color = ForgeColors.TextPrimary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
            )
        }

        val quickPresets = listOf(
            "auto" to stringResource(R.string.edge_tts_preset_auto),
            "ru-RU-SvetlanaNeural" to stringResource(R.string.edge_tts_preset_svetlana),
            "ru-RU-DmitryNeural" to stringResource(R.string.edge_tts_preset_dmitry),
            "en-US-AvaMultilingualNeural" to "🌐 Ava Multi",
            "en-US-AndrewMultilingualNeural" to "🌐 Andrew Multi",
            "uk-UA-PolinaNeural" to stringResource(R.string.edge_tts_preset_polina)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            quickPresets.forEach { (voiceId, chipLabel) ->
                FilterChip(
                    selected = edgeTtsVoice.equals(voiceId, ignoreCase = true),
                    onClick = {
                        edgeTtsVoice = voiceId
                        vm.saveVoiceSettings(currentDraft().copy(edgeTtsVoice = voiceId))
                    },
                    label = { Text(chipLabel, fontSize = ForgeType.Caption) }
                )
            }
        }

        OutlinedTextField(
            value = edgeTtsVoice,
            onValueChange = { edgeTtsVoice = it },
            label = { Text(stringResource(R.string.edge_tts_voice_label)) },
            placeholder = { Text("auto / ru-RU-SvetlanaNeural") },
            singleLine = true,
            trailingIcon = {
                IconButton(onClick = { showEdgeVoicePicker = true }) {
                    Icon(FmIcons.ChevronDown, contentDescription = stringResource(R.string.settings_pick_voice_desc))
                }
            },
            modifier = Modifier.fillMaxWidth()
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ForgeActionPill(
                text = stringResource(R.string.edge_tts_load_all_btn, edgeVoices.size),
                icon = FmIcons.Refresh,
                onClick = {
                    vm.loadEdgeTtsVoices(
                        forceRefresh = true,
                        onStatus = { msg, ok ->
                            edgeVoicesStatus = msg
                            edgeVoicesOk = ok
                            if (ok) showEdgeVoicePicker = true
                        }
                    )
                }
            )
            ForgeActionPill(
                text = stringResource(R.string.action_test),
                icon = FmIcons.Play,
                accentColor = ForgeColors.AccentEmerald,
                onClick = {
                    vm.testVoiceSettings("test_edge_tts", ttsSamplePhrase, currentDraft())
                }
            )
        }

        edgeVoicesStatus?.let { st ->
            Text(
                text = st,
                fontSize = ForgeType.Caption,
                color = if (edgeVoicesOk == false) ForgeColors.DangerRed else ForgeColors.AccentEmerald
            )
        }

        Text(
            stringResource(R.string.edge_tts_pitch_fmt, kotlin.math.round(edgeTtsPitchHz).toInt()),
            fontSize = ForgeType.Meta,
            color = ForgeColors.TextPrimary
        )
        Slider(
            value = edgeTtsPitchHz,
            onValueChange = { edgeTtsPitchHz = kotlin.math.round(it) },
            onValueChangeFinished = { vm.saveVoiceSettings(currentDraft()) },
            valueRange = -30f..30f
        )

        if (showEdgeVoicePicker) {
            val filteredEdgeVoices = remember(edgeVoices, edgeVoiceQuery) {
                val q = edgeVoiceQuery.trim()
                if (q.isBlank()) {
                    edgeVoices
                } else {
                    edgeVoices.filter { v ->
                        v.shortName.contains(q, ignoreCase = true) ||
                            v.friendlyName.contains(q, ignoreCase = true) ||
                            v.locale.contains(q, ignoreCase = true)
                    }
                }
            }
            AlertDialog(
                onDismissRequest = { showEdgeVoicePicker = false },
                title = { Text(stringResource(R.string.edge_tts_picker_title, filteredEdgeVoices.size)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = edgeVoiceQuery,
                            onValueChange = { edgeVoiceQuery = it },
                            placeholder = { Text(stringResource(R.string.settings_search_voice)) },
                            leadingIcon = { Icon(FmIcons.Search, null) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 340.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            itemsIndexed(filteredEdgeVoices, key = { idx, v -> "$idx:${v.shortName}" }) { _, v ->
                                val isSelected = v.shortName.equals(edgeTtsVoice, ignoreCase = true)
                                Surface(
                                    color = if (isSelected) ForgeColors.AccentEmerald.copy(alpha = 0.2f) else ForgeColors.SurfaceCard,
                                    shape = ForgeRadius.ShapeS,
                                    border = if (isSelected) BorderStroke(1.dp, ForgeColors.AccentEmerald) else null,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            edgeTtsVoice = v.shortName
                                            showEdgeVoicePicker = false
                                            vm.saveVoiceSettings(currentDraft().copy(edgeTtsVoice = v.shortName))
                                        }
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 9.dp)
                                    ) {
                                        Text(
                                            text = v.displayLabel(),
                                            color = ForgeColors.TextPrimary,
                                            fontSize = ForgeType.Meta,
                                            fontWeight = FontWeight.Medium
                                        )
                                        if (v.shortName != "auto") {
                                            Text(
                                                text = "${v.locale} • ${v.friendlyName}",
                                                color = ForgeColors.TextSecondary,
                                                fontSize = ForgeType.Caption
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = {
                                vm.loadEdgeTtsVoices(
                                    forceRefresh = true,
                                    onStatus = { msg, ok ->
                                        edgeVoicesStatus = msg
                                        edgeVoicesOk = ok
                                    }
                                )
                            }
                        ) {
                            Text(stringResource(R.string.edge_tts_refresh_short))
                        }
                        TextButton(onClick = { showEdgeVoicePicker = false }) {
                            Text(stringResource(R.string.action_close))
                        }
                    }
                }
            )
        }
    }

    if (ttsProvider == TtsProviderType.OPENAI_TTS) {
        OutlinedTextField(
            value = openAiTtsUrl,
            onValueChange = { openAiTtsUrl = it },
            label = { Text(stringResource(R.string.settings_openai_tts_url)) },
            placeholder = { Text("https://api.openai.com/v1/audio/speech") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = openAiTtsKey,
            onValueChange = { openAiTtsKey = it },
            label = { Text(stringResource(R.string.settings_openai_tts_key)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = if (showOpenAiTtsKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showOpenAiTtsKey = !showOpenAiTtsKey }) {
                    Icon(
                        imageVector = if (showOpenAiTtsKey) FmIcons.LockOpen else FmIcons.Lock,
                        contentDescription = stringResource(if (showOpenAiTtsKey) R.string.action_hide_secret else R.string.action_show_secret),
                        modifier = Modifier.size(18.dp)
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = openAiTtsModel,
                onValueChange = { openAiTtsModel = it },
                label = { Text(stringResource(R.string.settings_tts_model)) },
                placeholder = { Text("gpt-4o-mini-tts") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = openAiTtsVoice,
                onValueChange = { openAiTtsVoice = it },
                label = { Text(stringResource(R.string.settings_tts_voice)) },
                placeholder = { Text("nova") },
                singleLine = true,
                modifier = Modifier.width(120.dp)
            )
        }
        OutlinedButton(
            onClick = {
                vm.testVoiceSettings("test_openai_tts", ttsSamplePhrase, currentDraft())
            }
        ) {
            Icon(FmIcons.Play, null, modifier = Modifier.size(16.dp))
            Text(stringResource(R.string.action_test), fontSize = ForgeType.Caption)
        }
    }

    if (ttsProvider == TtsProviderType.ANDROID_TTS) {
        OutlinedButton(
            onClick = {
                vm.testVoiceSettings("test_android_tts", ttsSamplePhrase, currentDraft())
            }
        ) {
            Icon(FmIcons.Play, null, modifier = Modifier.size(16.dp))
            Text(stringResource(R.string.action_test), fontSize = ForgeType.Caption)
        }
    }

    if (ttsProvider == TtsProviderType.XTTS_V2 || ttsProvider == TtsProviderType.XTTS_EXTERNAL) {
        val isExternal = ttsProvider == TtsProviderType.XTTS_EXTERNAL
        val activeUrl = if (isExternal) xttsExternalUrl else xttsBaseUrl
        val activeVoice = if (isExternal) xttsExternalVoice else xttsVoice
        val activeBearer = if (isExternal) xttsExternalBearer else xttsBearer

        fun setActiveUrl(v: String) {
            if (isExternal) xttsExternalUrl = v else xttsBaseUrl = v
        }
        fun setActiveVoice(v: String) {
            if (isExternal) xttsExternalVoice = v else xttsVoice = v
        }
        fun setActiveBearer(v: String) {
            if (isExternal) xttsExternalBearer = v else xttsBearer = v
        }

        var lastLoadedXttsKey by remember { mutableStateOf<String?>(null) }
        val activeXttsKey = "$isExternal|${activeUrl.trim()}"
        val voicesMatchServer = lastLoadedXttsKey == activeXttsKey && voices.isNotEmpty()

        LaunchedEffect(ttsProvider, saved.xttsBaseUrl, saved.xttsExternalUrl) {
            val url = (if (isExternal) saved.xttsExternalUrl else saved.xttsBaseUrl).trim()
            if (url.startsWith("http") && !voicesMatchServer) {
                vm.testXttsAndLoadVoices(currentDraft()) { status ->
                    lastLoadedXttsKey = "$isExternal|$url"
                    xttsTestStatus = status.message
                    xttsTestOk = status.ok
                    val def = status.defaultVoice ?: status.voices.firstOrNull()
                    if (def != null && (activeVoice.isBlank() || activeVoice.equals("__default__", ignoreCase = true))) {
                        setActiveVoice(def)
                    }
                }
            }
        }

        OutlinedTextField(
            value = activeUrl,
            onValueChange = { setActiveUrl(it) },
            label = {
                Text(
                    if (isExternal) stringResource(R.string.settings_xtts_ext_url)
                    else stringResource(R.string.settings_xtts_loc_url)
                )
            },
            placeholder = {
                Text(if (isExternal) "https://....trycloudflare.com" else "http://192.168.1.100:8020")
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = activeVoice,
            onValueChange = { setActiveVoice(it) },
            label = {
                Text(
                    if (isExternal) stringResource(R.string.settings_xtts_voice_ext)
                    else stringResource(R.string.settings_xtts_voice_loc)
                )
            },
            placeholder = { Text(defaultVoice ?: stringResource(R.string.settings_voice_loading)) },
            singleLine = true,
            trailingIcon = {
                IconButton(
                    onClick = {
                        if (!voicesMatchServer) {
                            vm.testXttsAndLoadVoices(currentDraft()) { status ->
                                lastLoadedXttsKey = activeXttsKey
                                xttsTestStatus = status.message
                                xttsTestOk = status.ok
                                val def = status.defaultVoice ?: status.voices.firstOrNull()
                                if (def != null && (activeVoice.isBlank() || activeVoice.equals("__default__", ignoreCase = true))) {
                                    setActiveVoice(def)
                                }
                                if (status.voices.isNotEmpty()) showVoicePicker = true
                            }
                        } else {
                            showVoicePicker = true
                        }
                    }
                ) {
                    Icon(FmIcons.ChevronDown, contentDescription = stringResource(R.string.settings_pick_voice_desc))
                }
            },
            modifier = Modifier.fillMaxWidth()
        )

        val testPhrase = stringResource(R.string.settings_tts_sample_phrase)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ForgeActionPill(
                text = stringResource(R.string.settings_check_xtts_fmt, if (voicesMatchServer) voices.size else 0),
                icon = FmIcons.Refresh,
                onClick = {
                    val draft = currentDraft()
                    vm.testXttsAndLoadVoices(draft) { status ->
                        lastLoadedXttsKey = activeXttsKey
                        xttsTestStatus = status.message
                        xttsTestOk = status.ok
                        val def = status.defaultVoice ?: status.voices.firstOrNull()
                        if (def != null && (activeVoice.isBlank() || activeVoice.equals("__default__", ignoreCase = true))) {
                            setActiveVoice(def)
                        }
                    }
                }
            )
            ForgeActionPill(
                text = stringResource(R.string.settings_list_short),
                onClick = {
                    if (!voicesMatchServer) {
                        vm.testXttsAndLoadVoices(currentDraft()) { status ->
                            lastLoadedXttsKey = activeXttsKey
                            xttsTestStatus = status.message
                            xttsTestOk = status.ok
                            if (status.voices.isNotEmpty()) showVoicePicker = true
                        }
                    } else {
                        showVoicePicker = true
                    }
                }
            )
            ForgeActionPill(
                text = stringResource(R.string.action_test),
                icon = FmIcons.Play,
                accentColor = ForgeColors.AccentEmerald,
                onClick = {
                    vm.testVoiceSettings("test_xtts", testPhrase, currentDraft())
                }
            )
        }

        if (showVoicePicker) {
            val filteredVoices = remember(voices, voiceQuery) {
                val q = voiceQuery.trim()
                voices.filter { v ->
                    !v.equals("__default__", ignoreCase = true) &&
                        (q.isBlank() || v.contains(q, ignoreCase = true))
                }.distinct()
            }
            AlertDialog(
                onDismissRequest = { showVoicePicker = false },
                title = { Text(stringResource(R.string.settings_xtts_voices_title, filteredVoices.size)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = voiceQuery,
                            onValueChange = { voiceQuery = it },
                            placeholder = { Text(stringResource(R.string.settings_search_voice)) },
                            leadingIcon = { Icon(FmIcons.Search, null) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 320.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            itemsIndexed(filteredVoices, key = { idx, vName -> "$idx:$vName" }) { _, vName ->
                                val isSelected = vName.equals(activeVoice, ignoreCase = true)
                                val isDefault = vName.equals(defaultVoice, ignoreCase = true)
                                Surface(
                                    color = if (isSelected) ForgeColors.AccentBlue.copy(alpha = 0.2f) else ForgeColors.SurfaceCard,
                                    shape = ForgeRadius.ShapeS,
                                    border = if (isSelected) BorderStroke(1.dp, ForgeColors.AccentBlue) else null,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            setActiveVoice(vName)
                                            showVoicePicker = false
                                            val updated = if (isExternal) {
                                                currentDraft().copy(xttsExternalVoice = vName)
                                            } else {
                                                currentDraft().copy(xttsVoice = vName)
                                            }
                                            vm.saveVoiceSettings(updated)
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = vName,
                                            color = ForgeColors.TextPrimary,
                                            fontSize = ForgeType.Meta,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (isDefault) {
                                            Text(
                                                text = stringResource(R.string.label_default_tag),
                                                color = ForgeColors.AccentEmerald,
                                                fontSize = ForgeType.Caption,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showVoicePicker = false }) { Text(stringResource(R.string.action_close)) }
                }
            )
        }
        xttsTestStatus?.let { st ->
            Text(
                st,
                fontSize = ForgeType.Caption,
                color = if (xttsTestOk == false) ForgeColors.DangerRed else ForgeColors.AccentEmerald
            )
        }

        Text(stringResource(R.string.settings_pitch_fmt, xttsPitch.toInt()), fontSize = ForgeType.Meta, color = ForgeColors.TextPrimary)
        Slider(
            value = xttsPitch,
            onValueChange = { xttsPitch = it },
            onValueChangeFinished = { vm.saveVoiceSettings(currentDraft()) },
            valueRange = -6f..12f
        )
        SwitchRow(stringResource(R.string.settings_keep_tempo), xttsKeepTempo) {
            xttsKeepTempo = it
            vm.saveVoiceSettings(currentDraft().copy(xttsKeepTempo = it))
        }

        if (isExternal) {
            OutlinedTextField(
                value = xttsCfId,
                onValueChange = { xttsCfId = it },
                label = { Text(stringResource(R.string.settings_cf_id_tts)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = xttsCfSecret,
                onValueChange = { xttsCfSecret = it },
                label = { Text(stringResource(R.string.settings_cf_secret_tts)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = if (showXttsCfSecret) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showXttsCfSecret = !showXttsCfSecret }) {
                        Icon(
                            imageVector = if (showXttsCfSecret) FmIcons.LockOpen else FmIcons.Lock,
                            contentDescription = stringResource(if (showXttsCfSecret) R.string.action_hide_secret else R.string.action_show_secret),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
        OutlinedTextField(
            value = activeBearer,
            onValueChange = { setActiveBearer(it) },
            label = { Text(stringResource(R.string.settings_bearer_opt)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = if (showXttsBearer) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showXttsBearer = !showXttsBearer }) {
                    Icon(
                        imageVector = if (showXttsBearer) FmIcons.LockOpen else FmIcons.Lock,
                        contentDescription = stringResource(if (showXttsBearer) R.string.action_hide_secret else R.string.action_show_secret),
                        modifier = Modifier.size(18.dp)
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
    }

    Text(
        stringResource(R.string.settings_speech_rate_fmt, String.format(java.util.Locale.US, "%.2f", ttsSpeed)),
        fontSize = ForgeType.Meta,
        color = ForgeColors.TextPrimary
    )
    Slider(
        value = ttsSpeed,
        onValueChange = { raw ->
            val snapped = ((raw * 20f + 0.5f).toInt() / 20f).coerceIn(0.6f, 2.0f)
            ttsSpeed = snapped
            vm.updateLiveTtsSpeed(snapped)
        },
        onValueChangeFinished = { vm.saveVoiceSettings(currentDraft()) },
        valueRange = 0.6f..2.0f
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        listOf(0.85f, 1.0f, 1.2f, 1.4f, 1.6f, 2.0f).forEach { preset ->
            val selected = kotlin.math.abs(ttsSpeed - preset) < 0.03f
            val label = if ((preset * 100f + 0.5f).toInt() % 10 == 0) {
                String.format(java.util.Locale.US, "%.1fx", preset)
            } else {
                String.format(java.util.Locale.US, "%.2fx", preset)
            }
            FilterChip(
                selected = selected,
                onClick = {
                    ttsSpeed = preset
                    vm.updateLiveTtsSpeed(preset)
                    vm.saveVoiceSettings(currentDraft().copy(ttsSpeed = preset))
                },
                label = { Text(label, fontSize = ForgeType.Caption) }
            )
        }
    }

    if (ttsProvider == TtsProviderType.XTTS_V2 || ttsProvider == TtsProviderType.XTTS_EXTERNAL || ttsProvider == TtsProviderType.ANDROID_TTS) {
        OutlinedTextField(
            value = xttsLanguage,
            onValueChange = { xttsLanguage = it.trim().lowercase() },
            label = { Text(stringResource(R.string.tts_lang_label)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf("ru", "en", "uk", "de", "es", "fr").forEach { code ->
                FilterChip(
                    selected = xttsLanguage.equals(code, ignoreCase = true),
                    onClick = {
                        xttsLanguage = code
                        vm.saveVoiceSettings(currentDraft().copy(xttsLanguage = code))
                    },
                    label = { Text(code.uppercase(), fontSize = ForgeType.Caption) }
                )
            }
        }
    }

    HorizontalDivider(color = ForgeColors.BorderSubtle)
    Text(stringResource(R.string.tts_mode_title), fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        listOf(
            com.forgemind.app.data.model.AutoSpeakMode.OFF to R.string.tts_mode_off,
            com.forgemind.app.data.model.AutoSpeakMode.AFTER_REPLY to R.string.tts_mode_after,
            com.forgemind.app.data.model.AutoSpeakMode.STREAMING to R.string.tts_mode_streaming
        ).forEach { (mode, labelRes) ->
            FilterChip(
                selected = autoSpeakMode == mode,
                onClick = {
                    autoSpeakMode = mode
                    if (mode == com.forgemind.app.data.model.AutoSpeakMode.OFF) vm.stopSpeaking()
                    vm.saveVoiceSettings(currentDraft().withAutoSpeakMode(mode))
                },
                label = { Text(stringResource(labelRes), fontSize = ForgeType.Caption) }
            )
        }
    }
    Text(
        stringResource(R.string.tts_mode_hint),
        fontSize = ForgeType.Caption,
        color = ForgeColors.TextSecondary
    )
    SwitchRow(stringResource(R.string.settings_skip_code_tts), skipCode) {
        skipCode = it
        vm.saveVoiceSettings(currentDraft().copy(skipCodeInTts = it))
    }

    val isVoiceDirty = currentDraft() != saved
    com.forgemind.app.ui.components.UnsavedChangesBanner(visible = isVoiceDirty)
    Button(
        onClick = { vm.saveVoiceSettings(currentDraft()) },
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(stringResource(R.string.settings_save_voice))
    }
}

private enum class McpAuthMode(@StringRes val labelRes: Int) {
    NONE(R.string.auth_none),
    BEARER(R.string.mcp_auth_bearer),
    BASIC(R.string.auth_basic),
    API_KEY(R.string.mcp_auth_api_key)
}

@Composable
private fun McpAuthMode.localizedAuthLabel(): String = stringResource(labelRes)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BuiltInMcpHostCard(vm: MainViewModel) {
    val context = LocalContext.current
    val hostCfg by vm.mcpHostSettings.collectAsState()
    val runtime by vm.mcpHostRuntime.collectAsState()
    var portDraft by remember(hostCfg.port) { mutableStateOf(hostCfg.port.toString()) }

    val effectivePort = if (runtime.boundPort > 0) runtime.boundPort else hostCfg.port
    val isRunning = runtime.isRunning && hostCfg.enabled
    val hasError = hostCfg.enabled && !runtime.lastError.isNullOrBlank()
    val copiedToast = stringResource(R.string.toast_copied_clipboard)

    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(
            1.dp,
            when {
                hasError -> ForgeColors.DangerRed.copy(alpha = 0.65f)
                isRunning -> ForgeColors.AccentEmerald.copy(alpha = 0.6f)
                else -> ForgeColors.BorderSubtle
            }
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.mcp_host_title),
                    fontSize = ForgeType.Meta,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary,
                    modifier = Modifier.weight(1f).padding(end = 10.dp)
                )
                val pillColor = when {
                    hasError -> ForgeColors.DangerRed
                    isRunning -> ForgeColors.AccentEmerald
                    else -> ForgeColors.AccentAmber
                }
                Surface(
                    color = pillColor.copy(alpha = 0.14f),
                    shape = ForgeRadius.ShapeXS
                ) {
                    Text(
                        text = when {
                            hasError -> stringResource(R.string.label_error)
                            isRunning -> stringResource(R.string.mcp_host_status_active_fmt, effectivePort)
                            else -> stringResource(R.string.mcp_host_status_off)
                        },
                        fontSize = ForgeType.Caption,
                        fontWeight = FontWeight.Bold,
                        softWrap = false,
                        maxLines = 1,
                        color = pillColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Text(
                stringResource(R.string.mcp_host_desc),
                fontSize = ForgeType.Caption,
                lineHeight = 16.sp,
                color = ForgeColors.TextSecondary
            )

            SwitchRow(
                title = stringResource(R.string.mcp_host_enable_switch),
                checked = hostCfg.enabled,
                onCheckedChange = { enabled ->
                    val parsedPort = portDraft.trim().toIntOrNull()?.coerceIn(1024, 65535) ?: hostCfg.port
                    vm.updateMcpHostSettings(hostCfg.copy(enabled = enabled, port = parsedPort))
                }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = portDraft,
                    onValueChange = { next -> portDraft = next.filter { it.isDigit() }.take(5) },
                    label = { Text(stringResource(R.string.mcp_host_port_label)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = {
                        val defaultPort = com.forgemind.app.data.model.McpHostSettings().port
                        val parsed = portDraft.trim().toIntOrNull()?.coerceIn(1024, 65535) ?: defaultPort
                        portDraft = parsed.toString()
                        vm.updateMcpHostSettings(hostCfg.copy(port = parsed), showSavedToast = true)
                    }
                ) {
                    Text(stringResource(R.string.action_apply), fontSize = ForgeType.Caption)
                }
            }

            SwitchRow(
                title = stringResource(R.string.mcp_host_code_mode),
                checked = hostCfg.codeModeOnly,
                subtitle = stringResource(R.string.mcp_host_code_mode_sub),
                onCheckedChange = { vm.updateMcpHostSettings(hostCfg.copy(codeModeOnly = it)) }
            )

            SwitchRow(
                title = stringResource(R.string.mcp_host_expose_shell),
                checked = hostCfg.exposeShellAndWriteTools,
                subtitle = stringResource(R.string.mcp_host_expose_shell_sub),
                onCheckedChange = { vm.updateMcpHostSettings(hostCfg.copy(exposeShellAndWriteTools = it)) }
            )

            SwitchRow(
                title = stringResource(R.string.mcp_host_visual_touch),
                checked = hostCfg.visualTouchFeedback,
                subtitle = stringResource(R.string.mcp_host_visual_touch_sub),
                onCheckedChange = { vm.updateMcpHostSettings(hostCfg.copy(visualTouchFeedback = it)) }
            )

            SwitchRow(
                title = stringResource(R.string.mcp_host_require_auth),
                checked = hostCfg.requireAuth,
                subtitle = stringResource(R.string.mcp_host_require_auth_sub),
                onCheckedChange = { vm.updateMcpHostSettings(hostCfg.copy(requireAuth = it)) }
            )

            AnimatedVisibility(visible = hostCfg.requireAuth) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = hostCfg.authToken,
                        onValueChange = {},
                        readOnly = true,
                        singleLine = true,
                        label = { Text(stringResource(R.string.mcp_host_token_label)) },
                        modifier = Modifier.weight(1f)
                    )
                    ForgeIconButton(
                        icon = FmIcons.Copy,
                        contentDescription = stringResource(R.string.action_copy),
                        tint = ForgeColors.AccentBlue,
                        size = 40.dp,
                        onClick = {
                            copyToClipboard(context, "MCP Token", hostCfg.authToken, sensitive = true)
                            vm.showToast(copiedToast)
                        }
                    )
                    ForgeActionPill(
                        text = stringResource(R.string.mcp_host_regen_token),
                        icon = FmIcons.Refresh,
                        minHeight = 40.dp,
                        onClick = { vm.regenerateMcpHostToken() }
                    )
                }
            }

            if (!runtime.lastError.isNullOrBlank() && hostCfg.enabled) {
                Text(
                    stringResource(R.string.mcp_err_fmt, runtime.lastError.orEmpty()),
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.DangerRed
                )
            } else if (isRunning) {
                Text(
                    stringResource(R.string.mcp_host_stats_fmt, runtime.requestsHandled),
                    fontFamily = MonoFont,
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.AccentEmerald
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val mcpUrl = "http://127.0.0.1:$effectivePort/mcp"
                val jsonConfig = ForgeMcpHostServer.buildClientJsonConfig(
                    port = effectivePort,
                    requireAuth = hostCfg.requireAuth,
                    token = hostCfg.authToken
                )
                val adbCmd = "adb forward tcp:$effectivePort tcp:$effectivePort"
                val cliCmd = "fm-mcp dom"

                OutlinedButton(
                    onClick = {
                        copyToClipboard(context, "MCP URL", mcpUrl)
                        vm.showToast(copiedToast)
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Icon(FmIcons.Copy, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.mcp_host_copy_url), fontSize = ForgeType.Caption)
                }

                OutlinedButton(
                    onClick = {
                        copyToClipboard(context, "MCP JSON", jsonConfig, sensitive = hostCfg.requireAuth)
                        vm.showToast(copiedToast)
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Icon(FmIcons.Copy, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.mcp_host_copy_json), fontSize = ForgeType.Caption)
                }

                OutlinedButton(
                    onClick = {
                        copyToClipboard(context, "ADB Forward", adbCmd)
                        vm.showToast(copiedToast)
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Icon(FmIcons.Copy, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.mcp_host_copy_adb), fontSize = ForgeType.Caption)
                }

                OutlinedButton(
                    onClick = {
                        copyToClipboard(context, "fm-mcp", cliCmd)
                        vm.showToast(copiedToast)
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Icon(FmIcons.Copy, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.mcp_host_copy_cli), fontSize = ForgeType.Caption)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun McpSettingsPane(vm: MainViewModel) {
    val servers by vm.mcpServers.collectAsState()
    val sshProfiles by vm.sshProfiles.collectAsState()
    val testingIds by vm.testingMcpServerIds.collectAsState()
    val mcpDemoLimit = remember(vm.licenseState.collectAsState().value) {
        vm.editionAccess.limit(com.forgemind.app.license.WorkspaceCapacity.MCP_CONNECTIONS)
    }
    var showEditor by remember { mutableStateOf(false) }
    var editingServer by remember { mutableStateOf<McpServerEntity?>(null) }
    var deleteCandidate by remember { mutableStateOf<McpServerEntity?>(null) }
    var expandedToolsIds by remember { mutableStateOf(setOf<String>()) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            stringResource(R.string.settings_mcp_connected_title),
            fontSize = ForgeType.Title,
            fontWeight = FontWeight.SemiBold,
            color = ForgeColors.TextPrimary,
            modifier = Modifier.weight(1f).padding(end = ForgeSpace.XS)
        )
        Button(onClick = {
            editingServer = null
            showEditor = true
        }) {
            Icon(FmIcons.Add, null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(stringResource(R.string.action_add), maxLines = 1, softWrap = false)
        }
    }

    Text(
        stringResource(R.string.settings_mcp_transports_hint),
        fontSize = ForgeType.Caption,
        color = ForgeColors.TextSecondary
    )

    if (mcpDemoLimit != Int.MAX_VALUE) {
        Surface(
            color = ForgeColors.AccentAmber.copy(alpha = 0.12f),
            shape = ForgeRadius.ShapeS,
            border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = stringResource(R.string.mcp_demo_cap_hint_fmt, mcpDemoLimit),
                fontSize = ForgeType.Caption,
                color = ForgeColors.AccentAmber,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
    }

    SectionQuickGuideCard(
        title = stringResource(R.string.guide_mcp_title),
        subtitle = stringResource(R.string.guide_mcp_subtitle),
        body = stringResource(R.string.guide_mcp_body),
        defaultExpanded = servers.isEmpty()
    )

    Text(
        stringResource(R.string.guide_mcp_templates_label),
        fontSize = ForgeType.Caption,
        color = ForgeColors.TextSecondary
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        FilterChip(
            selected = false,
            onClick = {
                editingServer = McpServerEntity(
                    id = "",
                    name = "Termux Filesystem MCP",
                    transport = McpTransport.SSH_STDIO.name,
                    endpoint = "npx -y @modelcontextprotocol/server-filesystem ~"
                )
                showEditor = true
            },
            label = { Text(stringResource(R.string.guide_mcp_tpl_fs), fontSize = ForgeType.Caption) }
        )
        FilterChip(
            selected = false,
            onClick = {
                editingServer = McpServerEntity(
                    id = "",
                    name = "MCP Fetch (Python)",
                    transport = McpTransport.SSH_STDIO.name,
                    endpoint = "python3 -m mcp_server_fetch"
                )
                showEditor = true
            },
            label = { Text(stringResource(R.string.guide_mcp_tpl_fetch), fontSize = ForgeType.Caption) }
        )
        FilterChip(
            selected = false,
            onClick = {
                editingServer = McpServerEntity(
                    id = "",
                    name = "Remote MCP Gateway",
                    transport = McpTransport.STREAMABLE_HTTP.name,
                    endpoint = "https://mcp.example.com/mcp"
                )
                showEditor = true
            },
            label = { Text(stringResource(R.string.guide_mcp_tpl_http), fontSize = ForgeType.Caption) }
        )
    }

    servers.forEach { srv ->
        val decodedTools = remember(srv.cachedToolsJson) { vm.decodeMcpTools(srv.cachedToolsJson) }
        val toolsCount = decodedTools.size
        val isTesting = srv.id in testingIds
        val toolsExpanded = srv.id in expandedToolsIds
        Card(
            colors = CardDefaults.cardColors(containerColor = ForgeColors.SurfaceCard),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(srv.name, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${srv.transport} • ${srv.endpoint}",
                            fontFamily = MonoFont,
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val instrNote = if (srv.instructions.isNotBlank()) {
                            stringResource(R.string.mcp_instructions_fmt, srv.instructions.length)
                        } else ""
                        val statusText = when {
                            !srv.enabled -> stringResource(R.string.mcp_state_disabled_fmt, toolsCount, instrNote)
                            !srv.lastError.isNullOrBlank() -> stringResource(R.string.mcp_state_error_fmt, toolsCount, instrNote)
                            srv.lastConnectedAt != null -> stringResource(R.string.mcp_state_connected_fmt, toolsCount, instrNote)
                            else -> stringResource(R.string.mcp_state_pending_fmt, toolsCount, instrNote)
                        }
                        val statusColor = when {
                            !srv.enabled -> ForgeColors.TextSecondary
                            !srv.lastError.isNullOrBlank() -> ForgeColors.DangerRed
                            srv.lastConnectedAt != null -> ForgeColors.AccentEmerald
                            else -> ForgeColors.AccentAmber
                        }
                        Text(
                            statusText,
                            fontSize = ForgeType.Caption,
                            color = statusColor
                        )
                    }
                    com.forgemind.app.quickcontrols.QuickControlPinButton("mcp:${srv.id}", srv.name)
                    Switch(
                        checked = srv.enabled,
                        onCheckedChange = { vm.toggleMcpServer(srv, it) },
                        modifier = Modifier.semantics {
                            contentDescription = srv.name
                        }
                    )
                }
                if (srv.enabled && !srv.lastError.isNullOrBlank()) {
                    Text(stringResource(R.string.mcp_err_fmt, srv.lastError.orEmpty()), fontSize = ForgeType.Caption, color = ForgeColors.DangerRed)
                } else if (!srv.enabled && !srv.lastError.isNullOrBlank()) {
                    Text(stringResource(R.string.mcp_prev_err_fmt, srv.lastError.orEmpty()), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                }
                if (decodedTools.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = toolsExpanded,
                            onClick = {
                                expandedToolsIds = if (toolsExpanded) expandedToolsIds - srv.id else expandedToolsIds + srv.id
                            },
                            label = { Text(stringResource(R.string.mcp_tools_preview_toggle_fmt, toolsCount), fontSize = ForgeType.Caption) }
                        )
                    }
                    AnimatedVisibility(visible = toolsExpanded) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ForgeRadius.ShapeS)
                                .background(ForgeColors.BgDeep)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            decodedTools.take(25).forEach { tool ->
                                Text(
                                    text = if (tool.description.isNotBlank()) "${tool.name} — ${tool.description.take(90)}" else tool.name,
                                    fontFamily = MonoFont,
                                    fontSize = ForgeType.Caption,
                                    color = ForgeColors.TextSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (decodedTools.size > 25) {
                                Text(
                                    text = "+${decodedTools.size - 25} …",
                                    fontSize = ForgeType.Caption,
                                    color = ForgeColors.TextTertiary
                                )
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ForgeActionPill(
                        text = stringResource(if (isTesting) R.string.mcp_checking_label else R.string.action_check),
                        enabled = !isTesting,
                        onClick = { vm.testMcpServer(srv.id) }
                    )
                    ForgeActionPill(
                        text = stringResource(R.string.action_edit),
                        icon = FmIcons.Edit,
                        onClick = {
                            vm.loadMcpServerForEditing(srv.id) { fresh ->
                                if (fresh != null) { editingServer = fresh; showEditor = true }
                            }
                        }
                    )
                    ForgeIconButton(
                        icon = FmIcons.Delete,
                        contentDescription = stringResource(R.string.action_delete),
                        tint = ForgeColors.DangerRed,
                        borderColor = ForgeColors.DangerRed.copy(alpha = 0.55f),
                        size = 36.dp,
                        iconSize = 17.dp,
                        onClick = { deleteCandidate = srv }
                    )
                }
            }
        }
    }

    deleteCandidate?.let { victim ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text(stringResource(R.string.mcp_delete_confirm_title)) },
            text = { Text(stringResource(R.string.mcp_delete_confirm_body_fmt, victim.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteMcpServer(victim.id)
                        deleteCandidate = null
                    }
                ) {
                    Text(stringResource(R.string.action_delete), color = ForgeColors.DangerRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showEditor) {
        McpServerEditorDialog(
            initial = editingServer,
            sshProfiles = sshProfiles,
            onDismiss = { showEditor = false },
            onSave = { id, name, transport, endpoint, headersJson ->
                vm.upsertMcpServer(id, name, transport, endpoint, headersJson) { ok ->
                    if (ok) showEditor = false
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun McpServerEditorDialog(
    initial: McpServerEntity?,
    sshProfiles: List<SshProfileEntity>,
    onDismiss: () -> Unit,
    onSave: (id: String?, name: String, transport: McpTransport, endpoint: String, headersJson: String) -> Unit
) {
    val parsedHdrs = remember(initial?.headersJson) {
        runCatching {
            LlmHttpFactory.json.parseToJsonElement(initial?.headersJson?.ifBlank { "{}" } ?: "{}").jsonObject
        }.getOrElse { JsonObject(emptyMap()) }
    }

    val initAuthHeader = parsedHdrs.entries.firstOrNull { it.key.equals("Authorization", true) }?.value?.jsonPrimitive?.contentOrNull.orEmpty()
    val initCfId = parsedHdrs.entries.firstOrNull { it.key.equals("CF-Access-Client-Id", true) }?.value?.jsonPrimitive?.contentOrNull.orEmpty()
    val initCfSecret = parsedHdrs.entries.firstOrNull { it.key.equals("CF-Access-Client-Secret", true) }?.value?.jsonPrimitive?.contentOrNull.orEmpty()
    val initSshSrv = parsedHdrs["_ssh_server"]?.jsonPrimitive?.contentOrNull.orEmpty()

    val initAuthIsKnownScheme = initAuthHeader.startsWith("Bearer ", ignoreCase = true) ||
        initAuthHeader.startsWith("Basic ", ignoreCase = true)
    val knownKeysLower = buildSet {
        if (initAuthIsKnownScheme) add("authorization")
        add("cf-access-client-id")
        add("cf-access-client-secret")
        add("_ssh_server")
    }
    val initExtraEntries = parsedHdrs.entries.filter { it.key.lowercase() !in knownKeysLower }

    var initMode = McpAuthMode.NONE
    var initBearer = ""
    var initBasicUser = ""
    var initBasicPass = ""
    var initApiKeyHeader = "X-API-Key"
    var initApiKeyVal = ""

    when {
        initAuthHeader.startsWith("Bearer ", ignoreCase = true) -> {
            initMode = McpAuthMode.BEARER
            initBearer = initAuthHeader.substring(7).trim()
        }
        initAuthHeader.startsWith("Basic ", ignoreCase = true) -> {
            initMode = McpAuthMode.BASIC
            val decoded = runCatching {
                String(Base64.decode(initAuthHeader.substring(6).trim(), Base64.DEFAULT), Charsets.UTF_8)
            }.getOrDefault("")
            initBasicUser = decoded.substringBefore(':')
            initBasicPass = decoded.substringAfter(':', "")
        }
        initExtraEntries.size == 1 && (initExtraEntries.first().key.contains("key", true) || initExtraEntries.first().key.contains("token", true)) -> {
            initMode = McpAuthMode.API_KEY
            initApiKeyHeader = initExtraEntries.first().key
            initApiKeyVal = initExtraEntries.first().value.jsonPrimitive.contentOrNull.orEmpty()
        }
    }

    val remainingExtras = initExtraEntries
        .filterNot { initMode == McpAuthMode.API_KEY && it.key == initApiKeyHeader }
    val initExtraJson = if (remainingExtras.isEmpty()) "{}" else buildJsonObject {
        remainingExtras.forEach { (k, v) -> put(k, v) }
    }.toString()

    val isNewDraft = initial == null || initial.id.isBlank()
    var name by remember(initial) { mutableStateOf(initial?.name ?: "") }
    var endpoint by remember(initial) { mutableStateOf(initial?.endpoint ?: "") }
    var transport by remember(initial) {
        mutableStateOf(
            runCatching { McpTransport.valueOf(initial?.transport ?: "") }.getOrDefault(McpTransport.STREAMABLE_HTTP)
        )
    }
    var authMode by remember(initial) { mutableStateOf(initMode) }
    var bearerToken by remember(initial) { mutableStateOf(initBearer) }
    var basicUser by remember(initial) { mutableStateOf(initBasicUser) }
    var basicPass by remember(initial) { mutableStateOf(initBasicPass) }
    var apiKeyHeader by remember(initial) { mutableStateOf(initApiKeyHeader) }
    var apiKeyValue by remember(initial) { mutableStateOf(initApiKeyVal) }
    var useCfAccess by remember(initial) { mutableStateOf(initCfId.isNotBlank() || initCfSecret.isNotBlank()) }
    var cfId by remember(initial) { mutableStateOf(initCfId) }
    var cfSecret by remember(initial) { mutableStateOf(initCfSecret) }
    var sshServerId by remember(initial) { mutableStateOf(initSshSrv) }
    var extraHeadersJson by remember(initial) { mutableStateOf(initExtraJson) }
    var showBearer by remember(initial) { mutableStateOf(false) }
    var showBasicPass by remember(initial) { mutableStateOf(false) }
    var showApiKey by remember(initial) { mutableStateOf(false) }
    var showCfSecret by remember(initial) { mutableStateOf(false) }

    val trimmedEndpoint = endpoint.trim()
    val urlInvalid = transport != McpTransport.SSH_STDIO && trimmedEndpoint.isNotBlank() &&
        !trimmedEndpoint.startsWith("http://", ignoreCase = true) &&
        !trimmedEndpoint.startsWith("https://", ignoreCase = true)
    val extraHeadersInvalid = transport != McpTransport.SSH_STDIO && extraHeadersJson.isNotBlank() &&
        !com.forgemind.app.llm.CustomHeadersParser.parse(extraHeadersJson).isValid
    val canSave = name.isNotBlank() && trimmedEndpoint.isNotBlank() && !urlInvalid && !extraHeadersInvalid

    fun buildCombinedHeadersJson(): String = buildJsonObject {
        val extras = com.forgemind.app.llm.CustomHeadersParser.parse(extraHeadersJson).headers
        extras.forEach { (k, v) ->
            if (k.isNotBlank()) put(k.trim(), JsonPrimitive(v))
        }
        when (authMode) {
            McpAuthMode.NONE -> Unit
            McpAuthMode.BEARER -> if (bearerToken.isNotBlank()) {
                put("Authorization", JsonPrimitive("Bearer ${bearerToken.trim()}"))
            }
            McpAuthMode.BASIC -> if (basicUser.isNotBlank() || basicPass.isNotBlank()) {
                val rawCreds = "${basicUser.trim()}:$basicPass"
                val b64 = Base64.encodeToString(rawCreds.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                put("Authorization", JsonPrimitive("Basic $b64"))
            }
            McpAuthMode.API_KEY -> if (apiKeyHeader.isNotBlank() && apiKeyValue.isNotBlank()) {
                put(apiKeyHeader.trim(), JsonPrimitive(apiKeyValue.trim()))
            }
        }
        if (useCfAccess) {
            if (cfId.isNotBlank()) put("CF-Access-Client-Id", JsonPrimitive(cfId.trim()))
            if (cfSecret.isNotBlank()) put("CF-Access-Client-Secret", JsonPrimitive(cfSecret.trim()))
        }
        if (transport == McpTransport.SSH_STDIO && sshServerId.isNotBlank()) {
            put("_ssh_server", JsonPrimitive(sshServerId))
        }
    }.toString()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (isNewDraft) stringResource(R.string.mcp_add_title) else stringResource(R.string.mcp_edit_title, initial?.name.orEmpty()),
                fontSize = ForgeType.Title,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.mcp_server_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(stringResource(R.string.mcp_transport_label), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val trLabels = mapOf(
                        McpTransport.STREAMABLE_HTTP to "Streamable HTTP",
                        McpTransport.HTTP_SSE to "HTTP + SSE",
                        McpTransport.SSH_STDIO to "SSH Stdio"
                    )
                    McpTransport.entries.forEach { tr ->
                        FilterChip(
                            selected = transport == tr,
                            onClick = { transport = tr },
                            label = { Text(trLabels[tr] ?: tr.name, fontSize = ForgeType.Caption) }
                        )
                    }
                }

                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    label = {
                        Text(
                            when (transport) {
                                McpTransport.SSH_STDIO -> stringResource(R.string.mcp_cmd_stdio_hint)
                                McpTransport.HTTP_SSE -> stringResource(R.string.mcp_url_sse_hint)
                                McpTransport.STREAMABLE_HTTP -> stringResource(R.string.mcp_url_http_hint)
                            }
                        )
                    },
                    isError = urlInvalid,
                    supportingText = if (urlInvalid) {
                        { Text(stringResource(R.string.mcp_err_invalid_url), color = ForgeColors.DangerRed) }
                    } else null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (transport == McpTransport.SSH_STDIO) {
                    Text(stringResource(R.string.mcp_target_ssh), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FilterChip(
                            selected = sshServerId.isBlank(),
                            onClick = { sshServerId = "" },
                            label = { Text(stringResource(R.string.mcp_primary_ssh), fontSize = ForgeType.Caption) }
                        )
                        sshProfiles.forEach { p ->
                            FilterChip(
                                selected = sshServerId == p.id,
                                onClick = { sshServerId = p.id },
                                label = { Text(p.name, fontSize = ForgeType.Caption) }
                            )
                        }
                    }
                } else {
                    HorizontalDivider(color = ForgeColors.BorderSubtle)
                    Text(stringResource(R.string.mcp_auth_label), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        McpAuthMode.entries.forEach { m ->
                            FilterChip(
                                selected = authMode == m,
                                onClick = { authMode = m },
                                label = { Text(m.localizedAuthLabel(), fontSize = ForgeType.Caption) }
                            )
                        }
                    }

                    when (authMode) {
                        McpAuthMode.NONE -> Unit
                        McpAuthMode.BEARER -> {
                            OutlinedTextField(
                                value = bearerToken,
                                onValueChange = { bearerToken = it },
                                label = { Text(stringResource(R.string.mcp_host_token_label)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                visualTransformation = if (showBearer) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showBearer = !showBearer }) {
                                        Icon(
                                            imageVector = if (showBearer) FmIcons.LockOpen else FmIcons.Lock,
                                            contentDescription = stringResource(if (showBearer) R.string.action_hide_secret else R.string.action_show_secret),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        McpAuthMode.BASIC -> {
                            OutlinedTextField(
                                value = basicUser,
                                onValueChange = { basicUser = it },
                                label = { Text(stringResource(R.string.mcp_username_label)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = basicPass,
                                onValueChange = { basicPass = it },
                                label = { Text(stringResource(R.string.mcp_password_label)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                visualTransformation = if (showBasicPass) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showBasicPass = !showBasicPass }) {
                                        Icon(
                                            imageVector = if (showBasicPass) FmIcons.LockOpen else FmIcons.Lock,
                                            contentDescription = stringResource(if (showBasicPass) R.string.action_hide_secret else R.string.action_show_secret),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        McpAuthMode.API_KEY -> {
                            OutlinedTextField(
                                value = apiKeyHeader,
                                onValueChange = { apiKeyHeader = it },
                                label = { Text(stringResource(R.string.mcp_header_name_hint)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = apiKeyValue,
                                onValueChange = { apiKeyValue = it },
                                label = { Text(stringResource(R.string.mcp_token_value_label)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showApiKey = !showApiKey }) {
                                        Icon(
                                            imageVector = if (showApiKey) FmIcons.LockOpen else FmIcons.Lock,
                                            contentDescription = stringResource(if (showApiKey) R.string.action_hide_secret else R.string.action_show_secret),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    SwitchRow(stringResource(R.string.mcp_cf_access_service_token), useCfAccess) { useCfAccess = it }
                    if (useCfAccess) {
                        OutlinedTextField(
                            value = cfId,
                            onValueChange = { cfId = it },
                            label = { Text("CF-Access-Client-Id") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = cfSecret,
                            onValueChange = { cfSecret = it },
                            label = { Text("CF-Access-Client-Secret") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            visualTransformation = if (showCfSecret) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showCfSecret = !showCfSecret }) {
                                    Icon(
                                        imageVector = if (showCfSecret) FmIcons.LockOpen else FmIcons.Lock,
                                        contentDescription = stringResource(if (showCfSecret) R.string.action_hide_secret else R.string.action_show_secret),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    OutlinedTextField(
                        value = extraHeadersJson,
                        onValueChange = { extraHeadersJson = it },
                        label = { Text(stringResource(R.string.mcp_extra_headers)) },
                        isError = extraHeadersInvalid,
                        supportingText = if (extraHeadersInvalid) {
                            { Text(stringResource(R.string.mcp_err_invalid_headers_json), color = ForgeColors.DangerRed) }
                        } else null,
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = canSave,
                onClick = {
                    if (canSave) {
                        onSave(initial?.id?.takeIf { it.isNotBlank() }, name, transport, endpoint, buildCombinedHeadersJson())
                    }
                }
            ) {
                Text(if (isNewDraft) stringResource(R.string.action_connect) else stringResource(R.string.mcp_save_and_check))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EnvironmentsSettingsPane(
    vm: MainViewModel,
    onPickSafFolder: () -> Unit,
    showLegacyBridge: Boolean = true,
    onOpenTermuxSetup: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val safTreeUri by vm.safTreeUri.collectAsState()
    val profiles by vm.sshProfiles.collectAsState()
    val mcpServers by vm.mcpServers.collectAsState()

    val defaultProfile = profiles.firstOrNull { it.isDefault }
        ?: profiles.firstOrNull()
        ?: TermuxBridge.defaultTermuxProfile()

    var editingId by remember { mutableStateOf(defaultProfile.id) }
    var isCreatingNew by remember { mutableStateOf(false) }

    val selectedProfile = remember(profiles, editingId, isCreatingNew) {
        if (isCreatingNew) {
            SshProfileEntity(
                id = editingId,
                name = context.getString(R.string.ssh_default_port_name, 2222),
                host = "127.0.0.1",
                port = 2222,
                username = "",
                password = "",
                defaultWorkDir = ""
            )
        } else {
            profiles.firstOrNull { it.id == editingId } ?: defaultProfile
        }
    }

    var name by remember(selectedProfile) { mutableStateOf(selectedProfile.name) }
    var host by remember(selectedProfile) { mutableStateOf(selectedProfile.host) }
    var port by remember(selectedProfile) { mutableStateOf(selectedProfile.port.toString()) }
    var username by remember(selectedProfile) { mutableStateOf(selectedProfile.username) }
    var password by remember(selectedProfile) { mutableStateOf(selectedProfile.password) }
    var privateKeyPem by remember(selectedProfile) { mutableStateOf(selectedProfile.privateKeyPem) }
    var passphrase by remember(selectedProfile) { mutableStateOf(selectedProfile.keyPassphrase) }
    var workDir by remember(selectedProfile) { mutableStateOf(selectedProfile.defaultWorkDir) }
    var enabled by remember(selectedProfile) { mutableStateOf(selectedProfile.enabled) }
    var useCloudflareAccess by remember(selectedProfile) { mutableStateOf(selectedProfile.useCloudflareAccess) }
    var cfAccessClientId by remember(selectedProfile) { mutableStateOf(selectedProfile.cfAccessClientId) }
    var cfAccessClientSecret by remember(selectedProfile) { mutableStateOf(selectedProfile.cfAccessClientSecret) }
    var showSshPassword by remember(selectedProfile) { mutableStateOf(false) }
    var showSshPassphrase by remember(selectedProfile) { mutableStateOf(false) }
    var showCfSecret by remember(selectedProfile) { mutableStateOf(false) }
    var testResult by remember(selectedProfile.id, isCreatingNew) { mutableStateOf<String?>(null) }
    var testResultOk by remember(selectedProfile.id, isCreatingNew) { mutableStateOf<Boolean?>(null) }
    var testingProfileId by remember { mutableStateOf<String?>(null) }
    var deletingSshProfile by remember { mutableStateOf<SshProfileEntity?>(null) }
    val isSshDirty = if (isCreatingNew) {
        name.isNotBlank() || host != "127.0.0.1" || port != "2222" || username.isNotBlank() ||
            password.isNotBlank() || privateKeyPem.isNotBlank() || passphrase.isNotBlank() || workDir.isNotBlank()
    } else {
        name != selectedProfile.name ||
            host != selectedProfile.host ||
            port != selectedProfile.port.toString() ||
            username != selectedProfile.username ||
            password != selectedProfile.password ||
            privateKeyPem != selectedProfile.privateKeyPem ||
            passphrase != selectedProfile.keyPassphrase ||
            workDir != selectedProfile.defaultWorkDir ||
            enabled != selectedProfile.enabled ||
            useCloudflareAccess != selectedProfile.useCloudflareAccess ||
            cfAccessClientId != selectedProfile.cfAccessClientId ||
            cfAccessClientSecret != selectedProfile.cfAccessClientSecret
    }
    var pendingSshSwitch by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun guardSshSwitch(action: () -> Unit) {
        if (isSshDirty) pendingSshSwitch = action else action()
    }
    com.forgemind.app.ui.components.UnsavedChangesConfirmDialog(
        visible = pendingSshSwitch != null,
        onDiscard = {
            val next = pendingSshSwitch
            pendingSshSwitch = null
            next?.invoke()
        },
        onDismiss = { pendingSshSwitch = null }
    )
    val activeProfileKey = if (isCreatingNew) editingId else selectedProfile.id
    val sshTestBusy = testingProfileId == activeProfileKey

    deletingSshProfile?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingSshProfile = null },
            containerColor = ForgeColors.SurfaceCard,
            title = { Text(stringResource(R.string.action_delete)) },
            text = { Text("${target.name} (${target.host}:${target.port})") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteSshProfile(target.id)
                    deletingSshProfile = null
                }) { Text(stringResource(R.string.action_delete), color = ForgeColors.DangerRed) }
            },
            dismissButton = {
                TextButton(onClick = { deletingSshProfile = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    val mcpCfCreds = remember(mcpServers, host) {
        com.forgemind.app.bridge.CloudflareAccessSshSupport.extractFromMcpServers(mcpServers, host)
    }

    fun fillCfTokensFromMcp(overwrite: Boolean) {
        val creds = com.forgemind.app.bridge.CloudflareAccessSshSupport.extractFromMcpServers(mcpServers, host) ?: return
        if (overwrite || cfAccessClientId.isBlank()) cfAccessClientId = creds.clientId
        if (overwrite || cfAccessClientSecret.isBlank()) cfAccessClientSecret = creds.clientSecret
    }

    fun draft() = selectedProfile.copy(
        id = if (isCreatingNew) editingId else selectedProfile.id.ifBlank { UUID.randomUUID().toString() },
        name = name.trim().ifBlank { context.getString(R.string.ssh_default_port_name, port.toIntOrNull() ?: 2222) },
        host = host.trim(),
        port = port.toIntOrNull()?.coerceIn(1, 65535) ?: if (useCloudflareAccess) 443 else 2222,
        username = username.trim(),
        password = password,
        privateKeyPem = privateKeyPem,
        keyPassphrase = passphrase,
        defaultWorkDir = workDir.trim(),
        enabled = enabled,
        useCloudflareAccess = useCloudflareAccess,
        cfAccessClientId = cfAccessClientId.trim(),
        cfAccessClientSecret = cfAccessClientSecret.trim()
    )

    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            stringResource(R.string.env_all_active_note),
            fontSize = ForgeType.Caption,
            color = ForgeColors.TextSecondary,
            modifier = Modifier.padding(12.dp)
        )
    }

    if (showLegacyBridge) SectionQuickGuideCard(
        title = stringResource(R.string.guide_env_title),
        subtitle = stringResource(R.string.guide_env_subtitle),
        body = stringResource(R.string.guide_env_body),
        copyButtonLabel = stringResource(R.string.guide_copy_termux_cmd),
        copyValue = "pkg update -y && pkg install -y openssh && passwd && sshd -p 2222",
        onCopied = { vm.showToast(context.getString(R.string.copied_to_clipboard)) }
    )
    if (showLegacyBridge) com.forgemind.app.ui.components.TermuxBridgeCard(vm, onOpenTermuxSetup = onOpenTermuxSetup)

    // ---- Card 1: Android SAF Folder for AI ----
    Card(
        colors = CardDefaults.cardColors(containerColor = ForgeColors.SurfaceCard),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(FmIcons.FolderOpen, null, tint = ForgeColors.AccentAmber, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.saf_card_title), fontSize = ForgeType.Body, fontWeight = FontWeight.Bold, color = ForgeColors.TextPrimary)
            }
            Text(
                if (safTreeUri.isNullOrBlank()) {
                    stringResource(R.string.saf_current_none)
                } else {
                    stringResource(R.string.saf_current_fmt, formatSafTreeLabelLocalized(context, safTreeUri))
                },
                fontSize = ForgeType.Meta,
                color = if (safTreeUri.isNullOrBlank()) ForgeColors.TextSecondary else ForgeColors.AccentEmerald
            )
            if (!safTreeUri.isNullOrBlank()) {
                Text(
                    safTreeUri!!,
                    fontFamily = MonoFont,
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onPickSafFolder,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        if (safTreeUri.isNullOrBlank()) stringResource(R.string.saf_pick_cta) else stringResource(R.string.saf_change_cta),
                        fontSize = ForgeType.Caption
                    )
                }
                if (!safTreeUri.isNullOrBlank()) {
                    OutlinedButton(
                        onClick = { vm.clearSafFolderUri() },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(stringResource(R.string.action_reset), fontSize = ForgeType.Caption)
                    }
                }
            }
        }
    }

    HorizontalDivider(color = ForgeColors.BorderSubtle)

    // ---- Card 2: SSH Servers list + Add button ----
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(stringResource(R.string.ssh_section_title), fontSize = ForgeType.Body, fontWeight = FontWeight.Bold, color = ForgeColors.TextPrimary)
        Button(
            onClick = {
                guardSshSwitch {
                    editingId = UUID.randomUUID().toString()
                    isCreatingNew = true
                    testResult = null
                }
            },
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Icon(FmIcons.Add, null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(stringResource(R.string.ssh_add_server), fontSize = ForgeType.Caption)
        }
    }

    val hostUnset = stringResource(R.string.ssh_host_unset)
    profiles.forEach { p ->
        val isEditing = !isCreatingNew && p.id == selectedProfile.id
        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (isEditing) ForgeColors.SurfaceElevated else ForgeColors.SurfaceCard
            ),
            border = if (p.isDefault) BorderStroke(1.dp, ForgeColors.AccentEmerald.copy(alpha = 0.7f)) else null,
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    if (isCreatingNew || editingId != p.id) {
                        guardSshSwitch {
                            isCreatingNew = false
                            editingId = p.id
                            testResult = null
                        }
                    }
                }
        ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        if (p.isDefault) {
                            Icon(FmIcons.CheckCircle, null, tint = ForgeColors.AccentEmerald, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Column {
                            Text(p.name, fontWeight = FontWeight.SemiBold, fontSize = ForgeType.Meta, color = ForgeColors.TextPrimary)
                            if (p.isDefault) {
                                Text(stringResource(R.string.ssh_primary_default), fontSize = ForgeType.Caption, color = ForgeColors.AccentEmerald)
                            } else if (p.enabled) {
                                Text(stringResource(R.string.ssh_enabled_for_ai), fontSize = ForgeType.Caption, color = ForgeColors.AccentBlue)
                            }
                        }
                    }
                    Switch(checked = p.enabled, onCheckedChange = { vm.toggleSshProfileEnabled(p, it) })
                }
                val userLabel = p.username.ifBlank { stringResource(R.string.ssh_user_unset) }
                val wdLabel = if (p.defaultWorkDir.isNotBlank()) " • ${p.defaultWorkDir}" else ""
                Text(
                    "$userLabel@${p.host.ifBlank { hostUnset }}:${p.port}$wdLabel",
                    fontFamily = MonoFont,
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (!p.isDefault) {
                        ForgeActionPill(
                            text = stringResource(R.string.ssh_primary_btn),
                            accentColor = ForgeColors.AccentEmerald,
                            onClick = { vm.activateSshProfile(p.id) }
                        )
                    }
                    ForgeActionPill(
                        text = if (isEditing) stringResource(R.string.ssh_editing_btn) else stringResource(R.string.action_configure),
                        active = isEditing,
                        onClick = {
                            if (isCreatingNew || editingId != p.id) {
                                guardSshSwitch {
                                    isCreatingNew = false
                                    editingId = p.id
                                    testResult = null
                                }
                            }
                        }
                    )
                    if (profiles.size > 1) {
                        ForgeIconButton(
                            icon = FmIcons.Delete,
                            contentDescription = stringResource(R.string.action_delete),
                            tint = ForgeColors.DangerRed,
                            borderColor = ForgeColors.DangerRed.copy(alpha = 0.55f),
                            size = 32.dp,
                            iconSize = 16.dp,
                            onClick = { deletingSshProfile = p }
                        )
                    }
                }
            }
        }
    }

    // ---- Card 3: Manual SSH Server Editor ----
    Card(
        colors = CardDefaults.cardColors(containerColor = ForgeColors.SurfaceCard),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (isCreatingNew) stringResource(R.string.ssh_new_title) else stringResource(R.string.ssh_edit_title),
                fontSize = ForgeType.Body,
                fontWeight = FontWeight.Bold,
                color = ForgeColors.AccentBlue
            )

            SwitchRow(stringResource(R.string.ssh_use_in_chat), enabled) { enabled = it }

            val extCfName = stringResource(R.string.ssh_preset_ext_cf)
            val extPortName = stringResource(R.string.ssh_preset_ext_port)
            val localTermuxName = stringResource(R.string.ssh_preset_local_termux)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = useCloudflareAccess,
                    onClick = {
                        useCloudflareAccess = true
                        port = "443"
                        if (host.isBlank() || host == "127.0.0.1") {
                            host = ""
                        }
                        if (name.startsWith("Termux") || name.startsWith("SSH") || name.isBlank()) {
                            name = extCfName
                        }
                        if (workDir == "/data/data/com.termux/files/home") workDir = ""
                        fillCfTokensFromMcp(overwrite = false)
                    },
                    label = { Text("Cloudflare SSH (:443)", fontSize = ForgeType.Caption) }
                )
                FilterChip(
                    selected = !useCloudflareAccess && (
                        name.equals(extPortName, ignoreCase = true) ||
                            (host.isNotBlank() && host != "127.0.0.1" && !host.equals("localhost", ignoreCase = true) && port == "2222")
                        ),
                    onClick = {
                        useCloudflareAccess = false
                        port = "2222"
                        if (name.startsWith("Termux") || name.startsWith("SSH") || name.isBlank()) {
                            name = extPortName
                        }
                        if (workDir == "/data/data/com.termux/files/home") workDir = ""
                    },
                    label = { Text(extPortName, fontSize = ForgeType.Caption) }
                )
                FilterChip(
                    selected = !useCloudflareAccess && name.contains("termux", ignoreCase = true) && port == "2222",
                    onClick = {
                        useCloudflareAccess = false
                        host = host.ifBlank { "127.0.0.1" }
                        port = "2222"
                        if (name.startsWith("SSH") || name.isBlank()) name = localTermuxName
                        if (workDir.isBlank()) workDir = "/data/data/com.termux/files/home"
                    },
                    label = { Text("Termux :2222", fontSize = ForgeType.Caption) }
                )
                FilterChip(
                    selected = !useCloudflareAccess && port == "8022",
                    onClick = {
                        useCloudflareAccess = false
                        host = host.ifBlank { "127.0.0.1" }
                        port = "8022"
                        if (name.startsWith("SSH") || name.isBlank()) name = "Termux (:8022)"
                        if (workDir.isBlank()) workDir = "/data/data/com.termux/files/home"
                    },
                    label = { Text("Termux :8022", fontSize = ForgeType.Caption) }
                )
            }

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.mcp_server_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = {
                        Text(
                            if (useCloudflareAccess) stringResource(R.string.ssh_cf_host_hint)
                            else stringResource(R.string.ssh_host_hint)
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it.filter { c -> c.isDigit() }.take(5) },
                    label = { Text(stringResource(R.string.ssh_port_label)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.width(92.dp)
                )
            }
            SwitchRow(stringResource(R.string.ssh_cf_tunnel_toggle), useCloudflareAccess) { checked ->
                useCloudflareAccess = checked
                if (checked) {
                    if (port.isBlank() || port == "2222" || port == "8022") port = "443"
                    fillCfTokensFromMcp(overwrite = false)
                }
            }
            if (useCloudflareAccess) {
                OutlinedButton(
                    onClick = { fillCfTokensFromMcp(overwrite = true) },
                    enabled = mcpCfCreds != null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (mcpCfCreds != null) {
                            stringResource(R.string.ssh_fill_cf_from_mcp, mcpCfCreds.sourceServerName)
                        } else {
                            stringResource(R.string.ssh_no_cf_in_mcp)
                        },
                        fontSize = ForgeType.Caption
                    )
                }
                OutlinedTextField(
                    value = cfAccessClientId,
                    onValueChange = { cfAccessClientId = it },
                    label = {
                        Text(
                            if (mcpCfCreds != null) {
                                stringResource(R.string.ssh_cf_id_label)
                            } else {
                                "CF-Access-Client-Id"
                            }
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = cfAccessClientSecret,
                    onValueChange = { cfAccessClientSecret = it },
                    label = {
                        Text(
                            if (mcpCfCreds != null) {
                                stringResource(R.string.ssh_cf_secret_label)
                            } else {
                                "CF-Access-Client-Secret"
                            }
                        )
                    },
                    visualTransformation = if (showCfSecret) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showCfSecret = !showCfSecret }) {
                            Icon(
                                imageVector = if (showCfSecret) FmIcons.LockOpen else FmIcons.Lock,
                                contentDescription = stringResource(
                                    if (showCfSecret) R.string.action_hide_secret else R.string.action_show_secret
                                ),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    stringResource(R.string.ssh_cf_explain),
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary
                )
            }
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                label = { Text(stringResource(R.string.ssh_username_req)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text(stringResource(R.string.ssh_password_opt)) },
                visualTransformation = if (showSshPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showSshPassword = !showSshPassword }) {
                        Icon(
                            imageVector = if (showSshPassword) FmIcons.LockOpen else FmIcons.Lock,
                            contentDescription = stringResource(
                                if (showSshPassword) R.string.action_hide_secret else R.string.action_show_secret
                            ),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            com.forgemind.app.ui.components.UnsavedChangesBanner(visible = isSshDirty)
            com.forgemind.app.ui.components.SecretOutlinedTextField(
                value = privateKeyPem,
                onValueChange = { privateKeyPem = it },
                label = { Text(stringResource(R.string.ssh_pem_key_label)) },
                singleLine = false,
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = passphrase,
                onValueChange = { passphrase = it },
                label = { Text(stringResource(R.string.ssh_passphrase_label)) },
                visualTransformation = if (showSshPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showSshPassphrase = !showSshPassphrase }) {
                        Icon(
                            imageVector = if (showSshPassphrase) FmIcons.LockOpen else FmIcons.Lock,
                            contentDescription = stringResource(
                                if (showSshPassphrase) R.string.action_hide_secret else R.string.action_show_secret
                            ),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = workDir,
                onValueChange = { workDir = it },
                label = { Text(stringResource(R.string.ssh_workdir_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ForgeActionPill(
                    text = if (sshTestBusy) stringResource(R.string.ssh_connecting) else stringResource(R.string.action_test),
                    accentColor = ForgeColors.AccentCyan,
                    minHeight = 38.dp,
                    onClick = {
                        if (sshTestBusy) return@ForgeActionPill
                        val targetKey = activeProfileKey
                        testingProfileId = targetKey
                        testResultOk = null
                        testResult = context.getString(R.string.ssh_connecting)
                        vm.testSshConnection(
                            profile = draft(),
                            onStatus = { msg, ok ->
                                if (testingProfileId == targetKey) testingProfileId = null
                                if (activeProfileKey == targetKey) {
                                    testResultOk = ok
                                    testResult = msg
                                }
                            }
                        )
                    }
                )
                Button(
                    onClick = {
                        val saved = draft()
                        vm.saveSshProfile(saved, makeDefault = false)
                        isCreatingNew = false
                        editingId = saved.id
                    },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(stringResource(R.string.action_save), fontSize = ForgeType.Caption, maxLines = 1, softWrap = false)
                }
                ForgeActionPill(
                    text = stringResource(R.string.ssh_primary_btn),
                    accentColor = ForgeColors.AccentEmerald,
                    minHeight = 38.dp,
                    onClick = {
                        val saved = draft()
                        vm.saveAndActivateSshProfile(saved)
                        isCreatingNew = false
                        editingId = saved.id
                    }
                )
            }

            testResult?.let { res ->
                Text(
                    res,
                    fontFamily = MonoFont,
                    fontSize = ForgeType.Caption,
                    color = when (testResultOk) {
                        true -> ForgeColors.AccentEmerald
                        false -> ForgeColors.DangerRed
                        null -> ForgeColors.AccentAmber
                    }
                )
            }
        }
    }
}

@Composable
private fun BackupsAndTransferPane(
    vm: MainViewModel,
    onExportZip: () -> Unit,
    onImportZip: () -> Unit
) {
    LocalBackupControls(vm)
    RecoveryArtifactsControls(vm)
    WebDavBackupControls(vm)
    HistorySyncControls(vm)

    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.settings_zip_archive_title), fontSize = ForgeType.Body, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onExportZip,
                    border = BorderStroke(1.dp, ForgeColors.BorderHighlight),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.settings_export_zip), color = ForgeColors.TextPrimary, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = onImportZip,
                    border = BorderStroke(1.dp, ForgeColors.BorderHighlight),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.settings_import_zip), color = ForgeColors.TextPrimary, maxLines = 1, softWrap = false)
                }
            }
        }
    }

    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            SettingsTransferControls(vm)
            SecretRecoveryControls((androidx.compose.ui.platform.LocalContext.current.applicationContext as com.forgemind.app.ForgeMindApp).container.settingsRepo,
                running=vm.isAgentRunning.collectAsState().value)
        }
    }
}

@Composable
internal fun SwitchRow(
    title: String,
    checked: Boolean,
    subtitle: String? = null,
    onCheckedChange: (Boolean) -> Unit
) = ForgeSwitchRow(title, checked, subtitle, onCheckedChange = onCheckedChange)

@Composable
private fun SectionQuickGuideCard(
    title: String,
    subtitle: String,
    body: String,
    defaultExpanded: Boolean = false,
    copyButtonLabel: String? = null,
    copyValue: String? = null,
    onCopied: (() -> Unit)? = null
) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(defaultExpanded) }

    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(1.dp, ForgeColors.AccentBlue.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        FmIcons.Help,
                        contentDescription = null,
                        tint = ForgeColors.AccentBlue,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(title, fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                        Text(subtitle, fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                    }
                }
                Icon(
                    if (expanded) FmIcons.ChevronUp else FmIcons.ChevronDown,
                    contentDescription = stringResource(
                        if (expanded) R.string.guide_tap_hint_hide else R.string.guide_tap_hint_show
                    ),
                    tint = ForgeColors.TextSecondary
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider(color = ForgeColors.BorderSubtle)
                    Text(
                        text = body,
                        fontSize = ForgeType.Caption,
                        lineHeight = 16.5.sp,
                        color = ForgeColors.TextPrimary
                    )
                    if (!copyButtonLabel.isNullOrBlank() && !copyValue.isNullOrBlank()) {
                        OutlinedButton(
                            onClick = {
                                copyToClipboard(context, title, copyValue)
                                onCopied?.invoke()
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(FmIcons.Copy, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(copyButtonLabel, fontSize = ForgeType.Caption)
                        }
                    }
                }
            }
        }
    }
}

private data class ThemeSwatchSpec(
    val name: String,
    val hex: String
)

private val MAJOR_THEME_SWATCHES = listOf(
    ThemeSwatchSpec("Crimson", "#EF4444"),
    ThemeSwatchSpec("Rose", "#EC4899"),
    ThemeSwatchSpec("Orange", "#F97316"),
    ThemeSwatchSpec("Amber", "#F59E0B"),
    ThemeSwatchSpec("Gold", "#EAB308"),
    ThemeSwatchSpec("Emerald", "#10B981"),
    ThemeSwatchSpec("Mint", "#14B8A6"),
    ThemeSwatchSpec("Cyan", "#06B6D4"),
    ThemeSwatchSpec("Sky", "#38BDF8"),
    ThemeSwatchSpec("Royal Blue", "#4F8CFF"),
    ThemeSwatchSpec("Indigo", "#6366F1"),
    ThemeSwatchSpec("Violet", "#8B5CF6"),
    ThemeSwatchSpec("Purple", "#A855F7"),
    ThemeSwatchSpec("Pure Black", "#000000"),
    ThemeSwatchSpec("Deep Obsidian", "#0B0F17"),
    ThemeSwatchSpec("Midnight", "#121826"),
    ThemeSwatchSpec("Slate", "#1E273B"),
    ThemeSwatchSpec("Frost", "#E2E8F0")
)

internal data class UiThemePresetSpec(
    val id: String,
    val title: String,
    val bgDeepHex: String,
    val surfaceDarkHex: String,
    val surfaceCardHex: String,
    val userBubbleHex: String,
    val aiBubbleHex: String,
    val accentHex: String,
    val borderHex: String,
    /** Comfort presets bring a matching terminal; the older presets leave the terminal as it is. */
    val terminal: TerminalPresetSpec? = null
)

internal val LEGACY_UI_THEME_PRESETS = listOf(
    // Curated modern studio themes (2026-12 redesign): deep tonal layering, crisp readability, refined accents.
    UiThemePresetSpec(
        id = ThemePalettes.OBSIDIAN_INDIGO_ID,
        title = "Obsidian Indigo",
        bgDeepHex = "#0A0D14",
        surfaceDarkHex = "#111622",
        surfaceCardHex = "#171E2E",
        userBubbleHex = "#1E2E52",
        aiBubbleHex = "#151C2B",
        accentHex = "#5B8CFF",
        borderHex = "#27334B",
        terminal = TerminalPresetSpec("obsidian_indigo", "Obsidian Indigo", "#080B11", "#E6ECF7", "#60A5FA")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.MIDNIGHT_EMERALD_ID,
        title = "Midnight Emerald",
        bgDeepHex = "#08100E",
        surfaceDarkHex = "#0F1B18",
        surfaceCardHex = "#152521",
        userBubbleHex = "#143D32",
        aiBubbleHex = "#12211D",
        accentHex = "#10B981",
        borderHex = "#223C35",
        terminal = TerminalPresetSpec("midnight_emerald", "Midnight Emerald", "#060D0B", "#E2F7EE", "#2DD4BF")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.ROYAL_AMETHYST_ID,
        title = "Royal Amethyst",
        bgDeepHex = "#0D0A16",
        surfaceDarkHex = "#151024",
        surfaceCardHex = "#1E1733",
        userBubbleHex = "#34225E",
        aiBubbleHex = "#19132B",
        accentHex = "#8B5CF6",
        borderHex = "#342854",
        terminal = TerminalPresetSpec("royal_amethyst", "Royal Amethyst", "#0A0712", "#EFEAF9", "#C084FC")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.COPPER_ESPRESSO_ID,
        title = "Copper Espresso",
        bgDeepHex = "#110D0A",
        surfaceDarkHex = "#1A1410",
        surfaceCardHex = "#241C16",
        userBubbleHex = "#47301C",
        aiBubbleHex = "#1F1813",
        accentHex = "#E59A4B",
        borderHex = "#3D3026",
        terminal = TerminalPresetSpec("copper_espresso", "Copper Espresso", "#0D0A08", "#F2E9DE", "#F6C177")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.NORDIC_FROST_ID,
        title = "Nordic Frost",
        bgDeepHex = "#0F141C",
        surfaceDarkHex = "#161D28",
        surfaceCardHex = "#1E2736",
        userBubbleHex = "#223754",
        aiBubbleHex = "#1B2331",
        accentHex = "#60A5FA",
        borderHex = "#2E3C52",
        terminal = TerminalPresetSpec("nordic_frost", "Nordic Frost", "#0C1118", "#E5EDF7", "#7DD3FC")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.ROSE_QUARTZ_ID,
        title = "Rose Quartz",
        bgDeepHex = "#130D12",
        surfaceDarkHex = "#1C131A",
        surfaceCardHex = "#261A23",
        userBubbleHex = "#4B2240",
        aiBubbleHex = "#21161F",
        accentHex = "#EC4899",
        borderHex = "#422B3C",
        terminal = TerminalPresetSpec("rose_quartz", "Rose Quartz", "#0F0A0E", "#F7EAF2", "#F472B6")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.OLED_BLACK_ID,
        title = "AMOLED Pitch",
        bgDeepHex = "#000000",
        surfaceDarkHex = "#090B10",
        surfaceCardHex = "#11141C",
        userBubbleHex = "#18335E",
        aiBubbleHex = "#0E1118",
        accentHex = "#38BDF8",
        borderHex = "#232B3A",
        terminal = TerminalPresetSpec("oled_black", "OLED Black", "#000000", "#E8EFF7", "#38BDF8")
    ),
    // Comfort low-glare presets (preserved for backwards compatibility & low-eye-strain users).
    UiThemePresetSpec(
        id = ThemePalettes.SOFT_GRAPHITE_ID,
        title = "Soft Graphite",
        bgDeepHex = "#0E0F11",
        surfaceDarkHex = "#141518",
        surfaceCardHex = "#1A1C20",
        userBubbleHex = "#22262D",
        aiBubbleHex = "#1A1C20",
        accentHex = "#3E5A82",
        borderHex = "#2A2D33",
        terminal = TerminalPresetSpec("soft_graphite", "Soft Graphite", "#0B0C0E", "#C9CDD3", "#8F9FB6")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.SAGE_ID,
        title = "Sage",
        bgDeepHex = "#0E100F",
        surfaceDarkHex = "#141715",
        surfaceCardHex = "#1A1E1B",
        userBubbleHex = "#222A25",
        aiBubbleHex = "#1A1E1B",
        accentHex = "#4A6B55",
        borderHex = "#2A302C",
        terminal = TerminalPresetSpec("sage", "Sage", "#0B0D0C", "#C8CEC4", "#96A99C")
    ),
    UiThemePresetSpec(
        id = ThemePalettes.WARM_DUSK_ID,
        title = "Warm Dusk",
        bgDeepHex = "#100F0D",
        surfaceDarkHex = "#161411",
        surfaceCardHex = "#1D1A16",
        userBubbleHex = "#2A241C",
        aiBubbleHex = "#1D1A16",
        accentHex = "#7A5A30",
        borderHex = "#312C25",
        terminal = TerminalPresetSpec("warm_dusk", "Warm Dusk", "#0D0C0A", "#D2CABB", "#C4A97E")
    ),
    UiThemePresetSpec(
        id = UiThemeSettings.GRAPHITE_PRESET_ID,
        title = "Graphite",
        bgDeepHex = "#0D0F13",
        surfaceDarkHex = "#15181E",
        surfaceCardHex = "#1C2028",
        userBubbleHex = "#1E2A44",
        aiBubbleHex = "#1C2028",
        accentHex = "#2B66DE",
        borderHex = "#2A2F39"
    ),
    UiThemePresetSpec(
        id = "deep_ocean",
        title = "Deep Ocean",
        bgDeepHex = "#05101A",
        surfaceDarkHex = "#0A1B2B",
        surfaceCardHex = "#11283E",
        userBubbleHex = "#134B75",
        aiBubbleHex = "#0D2033",
        accentHex = "#06B6D4",
        borderHex = "#1F496B",
        terminal = TerminalPresetSpec("classic", "Classic Dark", "#07131F", "#DCE7F3", "#38BDF8")
    )
)

// Compatibility inventory is retained for saved themes and old exports; the gallery uses the curated set.
internal val UI_THEME_PRESETS = POPULAR_UI_THEME_PRESETS + LEGACY_UI_THEME_PRESETS.filter { legacy ->
    POPULAR_UI_THEME_PRESETS.none { it.id == legacy.id }
}

internal data class TerminalPresetSpec(
    val id: String,
    val title: String,
    val bgHex: String,
    val textHex: String,
    val promptHex: String
)

private val LEGACY_TERMINAL_THEME_PRESETS = listOf(
    TerminalPresetSpec("obsidian_indigo", "Obsidian Indigo", "#080B11", "#E6ECF7", "#60A5FA"),
    TerminalPresetSpec("midnight_emerald", "Midnight Emerald", "#060D0B", "#E2F7EE", "#2DD4BF"),
    TerminalPresetSpec("royal_amethyst", "Royal Amethyst", "#0A0712", "#EFEAF9", "#C084FC"),
    TerminalPresetSpec("copper_espresso", "Copper Espresso", "#0D0A08", "#F2E9DE", "#F6C177"),
    TerminalPresetSpec("nordic_frost", "Nordic Frost", "#0C1118", "#E5EDF7", "#7DD3FC"),
    TerminalPresetSpec("rose_quartz", "Rose Quartz", "#0F0A0E", "#F7EAF2", "#F472B6"),
    TerminalPresetSpec("soft_graphite", "Soft Graphite", "#0B0C0E", "#C9CDD3", "#8F9FB6"),
    TerminalPresetSpec("sage", "Sage", "#0B0D0C", "#C8CEC4", "#96A99C"),
    TerminalPresetSpec("warm_dusk", "Warm Dusk", "#0D0C0A", "#D2CABB", "#C4A97E"),
    TerminalPresetSpec("graphite", "Graphite", "#0B0D11", "#DCE2EA", "#7AA7FF"),
    TerminalPresetSpec("classic", "Classic Dark", "#0A0F18", "#DCE7F3", "#38BDF8"),
    TerminalPresetSpec("matrix", "Matrix Green", "#030A05", "#4ADE80", "#10B981"),
    TerminalPresetSpec("amber_crt", "Amber CRT", "#120C02", "#FBBF24", "#F59E0B"),
    TerminalPresetSpec("oled_black", "OLED Black", "#000000", "#E2E8F0", "#38BDF8"),
    TerminalPresetSpec("cyberpunk", "Cyberpunk", "#0D0618", "#F472B6", "#06B6D4"),
    TerminalPresetSpec("dracula", "Dracula", "#1E1F29", "#F8F8F2", "#A855F7")
)

private val TERMINAL_THEME_PRESETS = POPULAR_UI_THEME_PRESETS.mapNotNull { it.terminal }

private enum class UiColorComponent(@StringRes val labelRes: Int, val supportsAlpha: Boolean) {
    BG(R.string.theme_comp_bg, false),
    SURFACE(R.string.theme_comp_surface, true),
    CARDS(R.string.theme_comp_cards, true),
    USER_MSG(R.string.theme_comp_user_msg, true),
    AI_MSG(R.string.theme_comp_ai_msg, true),
    ACCENT(R.string.theme_comp_accent, true),
    BORDERS(R.string.theme_comp_borders, true)
}

private enum class TerminalColorComponent(@StringRes val labelRes: Int, val supportsAlpha: Boolean) {
    BG(R.string.theme_term_bg, true),
    TEXT(R.string.theme_term_text, false),
    PROMPT(R.string.theme_term_prompt, false)
}

private fun normalizeHexRgb(raw: String): String? {
    val cleaned = raw.trim().removePrefix("#").uppercase()
    val expanded = when (cleaned.length) {
        3 -> buildString { cleaned.forEach { append(it); append(it) } }
        6 -> cleaned
        8 -> cleaned.takeLast(6)
        else -> return null
    }
    return if (expanded.all { it in '0'..'9' || it in 'A'..'F' }) "#$expanded" else null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThemeSettingsPane(vm: MainViewModel) {
    val theme by vm.uiThemeSettings.collectAsState()
    var selectedUiComp by remember { mutableStateOf(UiColorComponent.ACCENT) }
    var selectedTermComp by remember { mutableStateOf(TerminalColorComponent.BG) }

    val currentUiHex = when (selectedUiComp) {
        UiColorComponent.BG -> theme.bgDeepHex
        UiColorComponent.SURFACE -> theme.surfaceDarkHex
        UiColorComponent.CARDS -> theme.surfaceCardHex
        UiColorComponent.USER_MSG -> theme.userBubbleHex
        UiColorComponent.AI_MSG -> theme.aiBubbleHex
        UiColorComponent.ACCENT -> theme.accentHex
        UiColorComponent.BORDERS -> theme.borderHex
    }
    val currentUiAlpha = when (selectedUiComp) {
        UiColorComponent.BG -> 1.0f
        UiColorComponent.SURFACE -> theme.surfaceAlpha
        UiColorComponent.CARDS -> theme.cardAlpha
        UiColorComponent.USER_MSG -> theme.userBubbleAlpha
        UiColorComponent.AI_MSG -> theme.aiBubbleAlpha
        UiColorComponent.ACCENT -> theme.accentAlpha
        UiColorComponent.BORDERS -> theme.borderAlpha
    }

    var uiHexInput by remember(selectedUiComp, currentUiHex) { mutableStateOf(currentUiHex.uppercase()) }

    fun applyUiColor(hex: String) {
        val updated = when (selectedUiComp) {
            UiColorComponent.BG -> theme.copy(presetId = "custom", bgDeepHex = hex)
            UiColorComponent.SURFACE -> theme.copy(presetId = "custom", surfaceDarkHex = hex)
            UiColorComponent.CARDS -> theme.copy(presetId = "custom", surfaceCardHex = hex)
            UiColorComponent.USER_MSG -> theme.copy(presetId = "custom", userBubbleHex = hex)
            UiColorComponent.AI_MSG -> theme.copy(presetId = "custom", aiBubbleHex = hex)
            UiColorComponent.ACCENT -> theme.copy(presetId = "custom", accentHex = hex)
            UiColorComponent.BORDERS -> theme.copy(presetId = "custom", borderHex = hex)
        }
        vm.saveUiThemeSettings(updated)
    }

    fun applyUiAlpha(alpha: Float) {
        val clamped = alpha.coerceIn(0.25f, 1.0f)
        val updated = when (selectedUiComp) {
            UiColorComponent.BG -> theme
            UiColorComponent.SURFACE -> theme.copy(presetId = "custom", surfaceAlpha = clamped)
            UiColorComponent.CARDS -> theme.copy(presetId = "custom", cardAlpha = clamped)
            UiColorComponent.USER_MSG -> theme.copy(presetId = "custom", userBubbleAlpha = clamped)
            UiColorComponent.AI_MSG -> theme.copy(presetId = "custom", aiBubbleAlpha = clamped)
            UiColorComponent.ACCENT -> theme.copy(presetId = "custom", accentAlpha = clamped)
            UiColorComponent.BORDERS -> theme.copy(presetId = "custom", borderAlpha = clamped)
        }
        vm.saveUiThemeSettings(updated)
    }

    val currentTermHex = when (selectedTermComp) {
        TerminalColorComponent.BG -> theme.terminalBgHex
        TerminalColorComponent.TEXT -> theme.terminalTextHex
        TerminalColorComponent.PROMPT -> theme.terminalPromptHex
    }
    var termHexInput by remember(selectedTermComp, currentTermHex) { mutableStateOf(currentTermHex.uppercase()) }

    fun applyTermColor(hex: String) {
        val updated = when (selectedTermComp) {
            TerminalColorComponent.BG -> theme.copy(terminalPreset = "custom", terminalBgHex = hex)
            TerminalColorComponent.TEXT -> theme.copy(terminalPreset = "custom", terminalTextHex = hex)
            TerminalColorComponent.PROMPT -> theme.copy(terminalPreset = "custom", terminalPromptHex = hex)
        }
        vm.saveUiThemeSettings(updated)
    }

    // 1. Visual Theme Gallery (2-column mini-UI cards)
    Text(
        text = stringResource(R.string.theme_section_presets),
        fontSize = ForgeType.Meta,
        fontWeight = FontWeight.Bold,
        color = ForgeColors.TextPrimary
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        POPULAR_UI_THEME_PRESETS.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                pair.forEach { preset ->
                    val isSelected = theme.presetId == preset.id
                    val pBg = ForgeColors.parseHexColor(preset.bgDeepHex, ForgeColors.BgDeep)
                    val pSurf = ForgeColors.parseHexColor(preset.surfaceDarkHex, ForgeColors.SurfaceDark)
                    val pCard = ForgeColors.parseHexColor(preset.surfaceCardHex, ForgeColors.SurfaceCard)
                    val pBubble = ForgeColors.parseHexColor(preset.userBubbleHex, ForgeColors.UserBubbleBg)
                    val pAccent = ForgeColors.parseHexColor(preset.accentHex, ForgeColors.AccentFill)
                    val pBorder = ForgeColors.parseHexColor(preset.borderHex, ForgeColors.BorderSubtle)
                    val pText = ForgeColors.parseHexColor(ThemePalettes.forPreset(preset.id).textPrimary, Color.White)
                    val pSecondary = ThemePalettes.forPreset(preset.id).secondaryAccent?.let {
                        ForgeColors.parseHexColor(it, pAccent)
                    } ?: pAccent

                    Surface(
                        color = pBg,
                        shape = ForgeRadius.ShapeM,
                        border = BorderStroke(
                            width = if (isSelected) 2.dp else 1.dp,
                            color = if (isSelected) pAccent else pBorder.copy(alpha = 0.85f)
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .clip(ForgeRadius.ShapeM)
                            .clickable {
                                vm.saveUiThemeSettings(
                                    theme.copy(
                                        presetId = preset.id,
                                        bgDeepHex = preset.bgDeepHex,
                                        surfaceDarkHex = preset.surfaceDarkHex,
                                        surfaceAlpha = 1.0f,
                                        surfaceCardHex = preset.surfaceCardHex,
                                        cardAlpha = 1.0f,
                                        userBubbleHex = preset.userBubbleHex,
                                        userBubbleAlpha = 0.96f,
                                        aiBubbleHex = preset.aiBubbleHex,
                                        aiBubbleAlpha = 1.0f,
                                        accentHex = preset.accentHex,
                                        accentAlpha = 1.0f,
                                        borderHex = preset.borderHex,
                                        borderAlpha = 1.0f,
                                        textPrimaryHex = null,
                                        textSecondaryHex = null,
                                        textTertiaryHex = null,
                                        successHex = null,
                                        warningHex = null,
                                        dangerHex = null
                                    ).let { next ->
                                        preset.terminal?.let { term ->
                                            next.copy(
                                                terminalPreset = term.id,
                                                terminalBgHex = term.bgHex,
                                                terminalBgAlpha = 1.0f,
                                                terminalTextHex = term.textHex,
                                                terminalPromptHex = term.promptHex
                                            )
                                        } ?: next
                                    }
                                )
                            }
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            // Mini app header
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(pSurf)
                                    .padding(horizontal = 9.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(7.dp).background(pAccent, CircleShape))
                                    Box(Modifier.size(7.dp).background(pSecondary, CircleShape))
                                    Box(Modifier.size(7.dp).background(pCard, CircleShape).border(0.8.dp, pBorder, CircleShape))
                                }
                                if (isSelected) {
                                    Icon(
                                        imageVector = FmIcons.CheckCircle,
                                        contentDescription = null,
                                        tint = pAccent,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                            // Mini chat preview
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 9.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(0.68f)
                                        .height(10.dp)
                                        .align(Alignment.End)
                                        .background(pBubble, ForgeRadius.ShapeXS)
                                        .border(0.75.dp, pAccent.copy(alpha = 0.45f), ForgeRadius.ShapeXS)
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(0.85f)
                                        .height(12.dp)
                                        .background(pCard, ForgeRadius.ShapeXS)
                                        .border(0.75.dp, pBorder.copy(alpha = 0.6f), ForgeRadius.ShapeXS)
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = preset.title,
                                        fontSize = ForgeType.Caption,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                        color = pText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(width = 18.dp, height = 8.dp)
                                            .background(pAccent, ForgeRadius.ShapeFull)
                                    )
                                }
                            }
                        }
                    }
                }
                if (pair.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }

    // 2. Live Preview Mini-Card (Real-time Background, Header Bar, Card, User Bubble, AI Bubble, Accent Button & Border)
    Surface(
        color = ForgeColors.BgDeep,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Header bar preview
            Surface(
                color = ForgeColors.SurfaceDark,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { selectedUiComp = UiColorComponent.SURFACE }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = FmIcons.Palette,
                            contentDescription = null,
                            tint = ForgeColors.AccentBlue,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "ForgeMind Live Preview",
                            fontSize = ForgeType.Caption,
                            fontWeight = FontWeight.SemiBold,
                            color = ForgeColors.TextPrimary
                        )
                    }
                    Surface(
                        color = ForgeColors.AccentBlue,
                        shape = ForgeRadius.ShapeXS,
                        modifier = Modifier
                            .clip(ForgeRadius.ShapeXS)
                            .clickable { selectedUiComp = UiColorComponent.ACCENT }
                    ) {
                        Text(
                            text = "Accent",
                            fontSize = ForgeType.Caption,
                            fontWeight = FontWeight.SemiBold,
                            color = if (ForgeColors.AccentBlue.luminance() > 0.55f) Color(0xFF0B0F17) else Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
            HorizontalDivider(color = ForgeColors.BorderSubtle)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { selectedUiComp = UiColorComponent.BG }
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Card preview
                Surface(
                    color = ForgeColors.SurfaceCard,
                    shape = ForgeRadius.ShapeS,
                    border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ForgeRadius.ShapeS)
                        .clickable { selectedUiComp = UiColorComponent.CARDS }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.theme_comp_cards),
                            fontSize = ForgeType.Caption,
                            fontWeight = FontWeight.Medium,
                            color = ForgeColors.TextPrimary
                        )
                        Text(
                            text = "${theme.surfaceCardHex.uppercase()} · ${(theme.cardAlpha * 100).roundToInt()}%",
                            fontFamily = MonoFont,
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextSecondary
                        )
                    }
                }

                // User message bubble preview
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Surface(
                        color = ForgeColors.UserBubbleBg,
                        shape = RoundedCornerShape(12.dp, 12.dp, 3.dp, 12.dp),
                        border = BorderStroke(1.dp, ForgeColors.AccentBlue.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp, 12.dp, 3.dp, 12.dp))
                            .clickable { selectedUiComp = UiColorComponent.USER_MSG }
                    ) {
                        Text(
                            text = "${stringResource(R.string.theme_comp_user_msg)} (${theme.userBubbleHex.uppercase()})",
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }

                // AI message bubble preview
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start
                ) {
                    Surface(
                        color = ForgeColors.AiBubbleBg,
                        shape = RoundedCornerShape(12.dp, 12.dp, 12.dp, 3.dp),
                        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp, 12.dp, 12.dp, 3.dp))
                            .clickable { selectedUiComp = UiColorComponent.AI_MSG }
                    ) {
                        Text(
                            text = "${stringResource(R.string.theme_comp_ai_msg)} (${theme.aiBubbleHex.uppercase()})",
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }
    }

    // 3. Component Color & Opacity Designer
    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.theme_section_components),
                fontSize = ForgeType.Meta,
                fontWeight = FontWeight.Bold,
                color = ForgeColors.TextPrimary
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                UiColorComponent.entries.forEach { comp ->
                    val isSelected = selectedUiComp == comp
                    val compHex = when (comp) {
                        UiColorComponent.BG -> theme.bgDeepHex
                        UiColorComponent.SURFACE -> theme.surfaceDarkHex
                        UiColorComponent.CARDS -> theme.surfaceCardHex
                        UiColorComponent.USER_MSG -> theme.userBubbleHex
                        UiColorComponent.AI_MSG -> theme.aiBubbleHex
                        UiColorComponent.ACCENT -> theme.accentHex
                        UiColorComponent.BORDERS -> theme.borderHex
                    }
                    val dotColor = ForgeColors.parseHexColor(compHex, ForgeColors.AccentBlue)
                    FilterChip(
                        selected = isSelected,
                        onClick = { selectedUiComp = comp },
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = isSelected,
                            borderColor = ForgeColors.BorderHighlight.copy(alpha = 0.65f),
                            selectedBorderColor = ForgeColors.AccentBlue
                        ),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = ForgeColors.SurfaceElevated,
                            labelColor = ForgeColors.TextPrimary,
                            selectedContainerColor = ForgeColors.AccentBlue.copy(alpha = 0.22f),
                            selectedLabelColor = ForgeColors.TextPrimary
                        ),
                        label = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .background(dotColor, CircleShape)
                                        .border(1.dp, Color.White.copy(alpha = 0.45f), CircleShape)
                                )
                                Text(
                                    text = stringResource(comp.labelRes),
                                    fontSize = ForgeType.Caption,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    )
                }
            }

            ColorSwatchPaletteGrid(
                selectedHex = currentUiHex,
                onSelectHex = { hex ->
                    uiHexInput = hex
                    applyUiColor(hex)
                }
            )

            if (selectedUiComp.supportsAlpha) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.theme_opacity_fmt, (currentUiAlpha * 100f).roundToInt()),
                        fontSize = ForgeType.Caption,
                        fontWeight = FontWeight.Medium,
                        color = ForgeColors.TextPrimary
                    )
                    Slider(
                        value = currentUiAlpha.coerceIn(0.25f, 1.0f),
                        onValueChange = { applyUiAlpha(it) },
                        valueRange = 0.25f..1.0f
                    )
                }
            }

            HexColorInputRow(
                hexText = uiHexInput,
                currentColor = ForgeColors.parseHexColor(currentUiHex, ForgeColors.AccentBlue),
                onHexTextChange = { uiHexInput = it },
                onApplyValidHex = { normalized ->
                    uiHexInput = normalized
                    applyUiColor(normalized)
                }
            )
        }
    }

    // 4. Terminal Colors Section
    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeS,
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.theme_section_terminal),
                fontSize = ForgeType.Meta,
                fontWeight = FontWeight.Bold,
                color = ForgeColors.TextPrimary
            )

            // 6 Terminal Presets
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TERMINAL_THEME_PRESETS.forEach { preset ->
                    val isSelected = theme.terminalPreset == preset.id
                    val pBg = ForgeColors.parseHexColor(preset.bgHex, ForgeColors.TerminalBg)
                    val pPrompt = ForgeColors.parseHexColor(preset.promptHex, ForgeColors.TerminalPrompt)
                    FilterChip(
                        selected = isSelected,
                        onClick = {
                            vm.saveUiThemeSettings(
                                theme.copy(
                                    terminalPreset = preset.id,
                                    terminalBgHex = preset.bgHex,
                                    terminalBgAlpha = 1.0f,
                                    terminalTextHex = preset.textHex,
                                    terminalPromptHex = preset.promptHex
                                )
                            )
                        },
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = isSelected,
                            borderColor = ForgeColors.BorderHighlight.copy(alpha = 0.65f),
                            selectedBorderColor = pPrompt
                        ),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = ForgeColors.SurfaceElevated,
                            labelColor = ForgeColors.TextPrimary,
                            selectedContainerColor = pPrompt.copy(alpha = 0.2f),
                            selectedLabelColor = ForgeColors.TextPrimary
                        ),
                        label = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(11.dp)
                                        .background(pBg, CircleShape)
                                        .border(1.5.dp, pPrompt, CircleShape)
                                )
                                Text(
                                    text = preset.title,
                                    fontSize = ForgeType.Caption,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    )
                }
            }

            // Live Mini Terminal Preview
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ForgeColors.TerminalOutputBoxBg, ForgeRadius.ShapeS)
                    .border(1.dp, ForgeColors.BorderSubtle, ForgeRadius.ShapeS)
                    .padding(10.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "$ forgemind --agent-status",
                        fontFamily = MonoFont,
                        fontSize = ForgeType.Caption,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TerminalPrompt
                    )
                    Text(
                        text = "AI shell ready · PID 4120 · exit=0",
                        fontFamily = MonoFont,
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TerminalText
                    )
                }
            }

            // Terminal Component Chips (Background, Text, Prompt $)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TerminalColorComponent.entries.forEach { comp ->
                    val isSelected = selectedTermComp == comp
                    val compHex = when (comp) {
                        TerminalColorComponent.BG -> theme.terminalBgHex
                        TerminalColorComponent.TEXT -> theme.terminalTextHex
                        TerminalColorComponent.PROMPT -> theme.terminalPromptHex
                    }
                    val dotColor = ForgeColors.parseHexColor(compHex, ForgeColors.TerminalPrompt)
                    FilterChip(
                        selected = isSelected,
                        onClick = { selectedTermComp = comp },
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = isSelected,
                            borderColor = ForgeColors.BorderHighlight.copy(alpha = 0.65f),
                            selectedBorderColor = ForgeColors.AccentBlue
                        ),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = ForgeColors.SurfaceElevated,
                            labelColor = ForgeColors.TextPrimary,
                            selectedContainerColor = ForgeColors.AccentBlue.copy(alpha = 0.22f),
                            selectedLabelColor = ForgeColors.TextPrimary
                        ),
                        label = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .background(dotColor, CircleShape)
                                        .border(1.dp, Color.White.copy(alpha = 0.45f), CircleShape)
                                )
                                Text(
                                    text = stringResource(comp.labelRes),
                                    fontSize = ForgeType.Caption,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    )
                }
            }

            ColorSwatchPaletteGrid(
                selectedHex = currentTermHex,
                onSelectHex = { hex ->
                    termHexInput = hex
                    applyTermColor(hex)
                }
            )

            if (selectedTermComp.supportsAlpha) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.theme_opacity_fmt, (theme.terminalBgAlpha * 100f).roundToInt()),
                        fontSize = ForgeType.Caption,
                        fontWeight = FontWeight.Medium,
                        color = ForgeColors.TextPrimary
                    )
                    Slider(
                        value = theme.terminalBgAlpha.coerceIn(0.25f, 1.0f),
                        onValueChange = { alpha ->
                            vm.saveUiThemeSettings(
                                theme.copy(
                                    terminalPreset = "custom",
                                    terminalBgAlpha = alpha.coerceIn(0.25f, 1.0f)
                                )
                            )
                        },
                        valueRange = 0.25f..1.0f
                    )
                }
            }

            HexColorInputRow(
                hexText = termHexInput,
                currentColor = ForgeColors.parseHexColor(currentTermHex, ForgeColors.TerminalPrompt),
                onHexTextChange = { termHexInput = it },
                onApplyValidHex = { normalized ->
                    termHexInput = normalized
                    applyTermColor(normalized)
                }
            )
        }
    }

    // 5. Reset All Colors to Default
    OutlinedButton(
        border = BorderStroke(1.dp, ForgeColors.BorderHighlight),
        onClick = { vm.resetUiThemeSettings() },
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = stringResource(R.string.theme_reset_all_btn),
            color = ForgeColors.TextPrimary,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorSwatchPaletteGrid(
    selectedHex: String,
    onSelectHex: (String) -> Unit
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        MAJOR_THEME_SWATCHES.forEach { swatch ->
            val swatchColor = ForgeColors.parseHexColor(swatch.hex, ForgeColors.AccentBlue)
            val isSelected = selectedHex.equals(swatch.hex, ignoreCase = true)
            val checkTint = if (swatchColor.luminance() > 0.55f) Color(0xFF0B0F17) else Color.White
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(swatchColor, CircleShape)
                    .border(
                        width = if (isSelected) 2.5.dp else 1.dp,
                        color = if (isSelected) ForgeColors.AccentBlue else Color.White.copy(alpha = 0.35f),
                        shape = CircleShape
                    )
                    .clickable { onSelectHex(swatch.hex) },
                contentAlignment = Alignment.Center
            ) {
                if (isSelected) {
                    Icon(
                        imageVector = FmIcons.Check,
                        contentDescription = swatch.name,
                        tint = checkTint,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun HexColorInputRow(
    hexText: String,
    currentColor: Color,
    onHexTextChange: (String) -> Unit,
    onApplyValidHex: (String) -> Unit
) {
    val normalizedCandidate = normalizeHexRgb(hexText)
    val previewColor = if (normalizedCandidate != null) {
        ForgeColors.parseHexColor(normalizedCandidate, currentColor)
    } else {
        currentColor
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(previewColor, ForgeRadius.ShapeS)
                .border(1.dp, ForgeColors.BorderHighlight, ForgeRadius.ShapeS)
        )
        OutlinedTextField(
            value = hexText,
            onValueChange = { raw ->
                val filtered = raw.filter { it == '#' || it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }.take(9)
                onHexTextChange(filtered)
            },
            label = { Text(stringResource(R.string.theme_hex_label)) },
            placeholder = { Text("#4F8CFF") },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
        ForgeActionPill(
            text = stringResource(R.string.theme_apply_hex),
            accentColor = ForgeColors.AccentBlue,
            enabled = normalizedCandidate != null,
            minHeight = 44.dp,
            onClick = {
                normalizedCandidate?.let(onApplyValidHex)
            }
        )
    }
}
