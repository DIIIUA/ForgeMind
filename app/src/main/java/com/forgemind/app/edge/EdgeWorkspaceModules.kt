package com.forgemind.app.edge

import android.view.MotionEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.forgemind.app.R
import com.forgemind.app.data.model.AttachmentPickSource
import com.forgemind.app.data.model.AutoSpeakMode
import com.forgemind.app.data.model.ChatAttachment
import com.forgemind.app.data.model.ContextWindowResolver
import com.forgemind.app.data.model.SparkChatConfig
import com.forgemind.app.data.model.effectiveRealtimeProfile
import com.forgemind.app.voice.realtime.VoiceContextPolicy
import com.forgemind.app.voice.realtime.SparkUsageSource
import com.forgemind.app.data.model.EdgeModuleType
import com.forgemind.app.data.model.EdgeQuickAction
import com.forgemind.app.data.model.EdgeTriggerConfig
import com.forgemind.app.data.model.ProviderCategory
import com.forgemind.app.data.model.ReasoningEffort
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.PendingApprovalBanner
import com.forgemind.app.ui.components.StatusDot
import com.forgemind.app.ui.resolvedDisplayName
import com.forgemind.app.ui.screens.chat.AssistantProfilesDialog
import com.forgemind.app.ui.screens.chat.ChatScreen
import com.forgemind.app.ui.screens.chat.MemoryManagerDialog
import com.forgemind.app.ui.screens.files.FilesScreen
import com.forgemind.app.ui.screens.preview.PreviewScreen
import com.forgemind.app.ui.screens.settings.SettingsScreen
import com.forgemind.app.ui.screens.terminal.TerminalScreen
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.MonoFont
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import com.forgemind.app.ui.theme.ForgeType
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.FmIcons
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.rememberUpdatedState

/**
 * Callbacks provided by [EdgeWorkspaceActivity] so every full screen (Chat, Files, Terminal,
 * Browser, Settings) runs with 100% of its native capabilities inside frameless split/floating windows.
 */
data class EdgeModuleCallbacks(
    val onPickChatAttachments: () -> Unit,
    val onPickChatSource: (AttachmentPickSource) -> Unit,
    val onRequestVoiceRecord: () -> Unit,
    val onSaveAttachment: (ChatAttachment) -> Unit,
    val onExportMarkdown: () -> Unit,
    val onExportZip: () -> Unit,
    val onExportSelectedZip: (Set<String>) -> Unit,
    val onExportSelectedToDeviceFolder: (Set<String>) -> Unit,
    val onImportZip: () -> Unit,
    val onPickSafFolder: () -> Unit,
    val onUploadFileClick: () -> Unit,
    val onPickUploadSource: (AttachmentPickSource) -> Unit,
    val onLanguageChanged: () -> Unit,
    val onExecuteQuickAction: (EdgeQuickAction) -> Unit,
    val onExecuteQuickControl: (com.forgemind.app.data.model.QuickControlBinding) -> Unit,
    val onOpenSettingsTabInline: (String) -> Unit,
    val onHideToDesktop: () -> Unit
)

/**
 * Proportionally scales [LocalDensity] when a full ForgeMind screen (Chat, Files, Settings, etc.)
 * is placed into a narrow split pane or compact floating window so 100% of controls remain visible
 * and never overflow outside the window bounds.
 */
@Composable
fun AdaptiveFitViewport(
    designMinWidthDp: Float = 360f,
    designMinHeightDp: Float = 320f,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val baseDensity = LocalDensity.current
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
    ) {
        val wDp = maxWidth.value.coerceAtLeast(1f)
        val hDp = maxHeight.value.coerceAtLeast(1f)
        val scaleW = (wDp / designMinWidthDp).coerceIn(0.44f, 1.0f)
        val scaleH = (hDp / designMinHeightDp).coerceIn(0.50f, 1.0f)
        val scale = minOf(scaleW, scaleH)

        if (scale < 0.99f) {
            CompositionLocalProvider(
                com.forgemind.app.ui.components.LocalDialogDensity provides
                    (com.forgemind.app.ui.components.LocalDialogDensity.current ?: baseDensity),
                LocalDensity provides Density(
                    density = baseDensity.density * scale,
                    fontScale = baseDensity.fontScale
                )
            ) {
                Box(modifier = Modifier.fillMaxSize().clipToBounds()) {
                    content()
                }
            }
        } else {
            Box(modifier = Modifier.fillMaxSize().clipToBounds()) {
                content()
            }
        }
    }
}

@Composable
fun EdgeModuleSurface(
    module: EdgeModuleType,
    trigger: EdgeTriggerConfig,
    vm: MainViewModel,
    callbacks: EdgeModuleCallbacks,
    modifier: Modifier = Modifier
) {
    if (module == EdgeModuleType.APP_SCREEN_PORTAL && trigger.quickControl != null) {
        com.forgemind.app.quickcontrols.QuickSettingPane(trigger.quickControl, vm, modifier)
        return
    }
    var inlineSettingsTab by remember(trigger.id, module) { mutableStateOf<String?>(null) }

    val isTopWindow = com.forgemind.app.ui.components.LocalEdgeWindowIsTop.current
    androidx.activity.compose.BackHandler(enabled = isTopWindow && inlineSettingsTab != null) {
        inlineSettingsTab = null
    }

    if (inlineSettingsTab != null) {
        AdaptiveFitViewport(designMinWidthDp = 335f, designMinHeightDp = 300f, modifier = modifier) {
            Column(modifier = Modifier.fillMaxSize().background(ForgeColors.BgDeep)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ForgeColors.SurfaceDark)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.nav_settings),
                        fontSize = ForgeType.Caption,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.AccentText
                    )
                    OutlinedButton(
                        onClick = { inlineSettingsTab = null },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Text(stringResource(R.string.action_back), fontSize = ForgeType.Caption)
                    }
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    SettingsScreen(
                        vm = vm,
                        onExportZip = callbacks.onExportZip,
                        onImportZip = callbacks.onImportZip,
                        onPickSafFolder = callbacks.onPickSafFolder,
                        onLanguageChanged = callbacks.onLanguageChanged,
                        onHideToDesktop = callbacks.onHideToDesktop,
                        initialTabName = inlineSettingsTab,
                        pinnedMode = true
                    )
                }
            }
        }
        return
    }

    when (module) {
        EdgeModuleType.CHAT -> {
            AdaptiveFitViewport(designMinWidthDp = 396f, designMinHeightDp = 350f, modifier = modifier) {
                ChatScreen(
                    vm = vm,
                    onPickAttachments = callbacks.onPickChatAttachments,
                    onPickAttachmentSource = callbacks.onPickChatSource,
                    onRequestVoiceRecord = callbacks.onRequestVoiceRecord,
                    onSaveAttachment = callbacks.onSaveAttachment,
                    onExportMarkdown = callbacks.onExportMarkdown,
                    onExportZip = callbacks.onExportZip,
                    onExportSelectedZip = callbacks.onExportSelectedZip,
                    onExportSelectedToDeviceFolder = callbacks.onExportSelectedToDeviceFolder,
                    onImportZip = callbacks.onImportZip,
                    onPickSafFolder = callbacks.onPickSafFolder,
                    onToggleFloatingChat = { callbacks.onHideToDesktop() },
                    isFloatingChatActive = false,
                    showFloatingChatButton = false,
                    quickActionsWindowed = true,
                    // Keep navigation in this window, without relying on a second window or
                    // changing the shared classic section. The existing Back action restores Chat.
                    onOpenSettingsTab = { inlineSettingsTab = it }
                )
            }
        }

        EdgeModuleType.FILES -> {
            AdaptiveFitViewport(designMinWidthDp = 380f, designMinHeightDp = 310f, modifier = modifier) {
                FilesScreen(
                    vm = vm,
                    onUploadFileClick = callbacks.onUploadFileClick,
                    onPickSafFolderClick = callbacks.onPickSafFolder,
                    onPickUploadSource = callbacks.onPickUploadSource
                )
            }
        }

        EdgeModuleType.TERMINAL -> {
            AdaptiveFitViewport(designMinWidthDp = 365f, designMinHeightDp = 280f, modifier = modifier) {
                TerminalScreen(vm)
            }
        }

        EdgeModuleType.BROWSER -> {
            AdaptiveFitViewport(designMinWidthDp = 380f, designMinHeightDp = 310f, modifier = modifier) {
                PreviewScreen(vm)
            }
        }

        EdgeModuleType.APP_SCREEN_PORTAL -> {
            val section = trigger.portalSection.trim()
            when {
                section.equals("ASSISTANTS", ignoreCase = true) -> {
                    AdaptiveFitViewport(designMinWidthDp = 250f, designMinHeightDp = 220f, modifier = modifier) {
                        EdgeAssistantsPane(vm = vm)
                    }
                }
                section.equals("MEMORY", ignoreCase = true) -> {
                    AdaptiveFitViewport(designMinWidthDp = 250f, designMinHeightDp = 220f, modifier = modifier) {
                        EdgeMemoryPane(vm = vm)
                    }
                }
                else -> {
                    val pinnedTab = section.takeIf { it.isNotBlank() && !it.equals("SETTINGS", ignoreCase = true) && !it.equals("CHAT", ignoreCase = true) }
                    AdaptiveFitViewport(designMinWidthDp = 380f, designMinHeightDp = 310f, modifier = modifier) {
                        SettingsScreen(
                            vm = vm,
                            onExportZip = callbacks.onExportZip,
                            onImportZip = callbacks.onImportZip,
                            onPickSafFolder = callbacks.onPickSafFolder,
                            onLanguageChanged = callbacks.onLanguageChanged,
                            onHideToDesktop = callbacks.onHideToDesktop,
                            initialTabName = pinnedTab,
                            pinnedMode = pinnedTab != null
                        )
                    }
                }
            }
        }

        EdgeModuleType.MODEL_SWITCHER -> {
            AdaptiveFitViewport(designMinWidthDp = 250f, designMinHeightDp = 220f, modifier = modifier) {
                EdgeModelsInfoPane(
                    vm = vm,
                    onOpenFullProviders = { callbacks.onOpenSettingsTabInline("PROVIDERS") }
                )
            }
        }

        EdgeModuleType.MCP_PLUGINS -> {
            AdaptiveFitViewport(designMinWidthDp = 250f, designMinHeightDp = 220f, modifier = modifier) {
                EdgeMcpPane(
                    vm = vm,
                    onOpenFullMcp = { callbacks.onOpenSettingsTabInline("MCP") }
                )
            }
        }

        EdgeModuleType.ASSISTANTS_SKILLS -> {
            AdaptiveFitViewport(designMinWidthDp = 250f, designMinHeightDp = 220f, modifier = modifier) {
                EdgeAssistantsPane(vm = vm)
            }
        }

        EdgeModuleType.SKILLS_PROMPTS -> {
            AdaptiveFitViewport(designMinWidthDp = 260f, designMinHeightDp = 230f, modifier = modifier) {
                EdgeSkillsPromptsPane(vm = vm)
            }
        }

        EdgeModuleType.MEMORY -> {
            AdaptiveFitViewport(designMinWidthDp = 250f, designMinHeightDp = 220f, modifier = modifier) {
                EdgeMemoryPane(vm = vm)
            }
        }

        EdgeModuleType.AGENT_CONTROL -> {
            AdaptiveFitViewport(designMinWidthDp = 260f, designMinHeightDp = 220f, modifier = modifier) {
                EdgeAgentControlPane(
                    vm = vm,
                    onExecuteQuickAction = callbacks.onExecuteQuickAction
                )
            }
        }

        EdgeModuleType.QUICK_SETTINGS -> {
            AdaptiveFitViewport(designMinWidthDp = 250f, designMinHeightDp = 220f, modifier = modifier) {
                EdgeQuickSettingsPane(
                    vm = vm,
                    onOpenSettingsTab = { callbacks.onOpenSettingsTabInline(it) }
                )
            }
        }

        EdgeModuleType.CONNECTION_CENTER -> {
            AdaptiveFitViewport(designMinWidthDp = 270f, designMinHeightDp = 230f, modifier = modifier) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ForgeColors.BgDeep)
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp)
                ) {
                    com.forgemind.app.ui.screens.settings.ConnectionCenterPane(
                        vm = vm,
                        onOpenTab = { inlineSettingsTab = it }
                    )
                }
            }
        }

        EdgeModuleType.CUSTOM_BUTTONS -> {
            AdaptiveFitViewport(designMinWidthDp = 220f, designMinHeightDp = 160f, modifier = modifier) {
                EdgeCustomButtonsPane(
                    trigger = trigger,
                    vm = vm,
                    onExecuteQuickAction = callbacks.onExecuteQuickAction,
                    onExecuteQuickControl = callbacks.onExecuteQuickControl
                )
            }
        }
    }
}

/**
 * Full-featured live Models & Provider Info panel — ideal both standalone and side-by-side next to Chat.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EdgeModelsInfoPane(
    vm: MainViewModel,
    onOpenFullProviders: () -> Unit
) {
    val context = LocalContext.current
    val session by vm.currentSession.collectAsState()
    val configs by vm.providerConfigs.collectAsState()
    val activeProvId by vm.activeProviderId.collectAsState()
    val hiddenBuiltIn by vm.hiddenBuiltInProviders.collectAsState()
    val providerHealth by vm.providerHealth.collectAsState()
    val scannedModels by vm.scannedModels.collectAsState()
    val favoriteModels by vm.favoriteModels.collectAsState()

    val historyPage by vm.historyPage.collectAsState()
    val currentProvId = session?.providerId?.takeIf { it.isNotBlank() } ?: activeProvId
    val visibleConfigs = remember(configs, hiddenBuiltIn) {
        configs.values.filter { it.providerId !in hiddenBuiltIn }.sortedBy { it.resolvedDisplayName(context) }
    }
    var selectedProvId by remember(currentProvId) { mutableStateOf(currentProvId) }
    val currentCfg = configs[currentProvId] ?: configs[activeProvId] ?: visibleConfigs.firstOrNull()
    val selectedCfg = configs[selectedProvId] ?: currentCfg
    var search by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }

    val activeModelId = session?.modelId?.takeIf { it.isNotBlank() } ?: currentCfg?.modelId.orEmpty()
    val scannedCtxForActive = scannedModels[currentProvId]
        ?.firstOrNull { it.id == activeModelId.trim() }
        ?.contextLength
    val spark = session?.takeIf { it.chatMode == "spark" }
    val sparkUsage = if (spark != null) {
        val states by vm.sparkStates.collectAsState()
        VoiceContextPolicy.sparkUsage(spark,states[spark.id])
    } else null
    val ctxWindow = if (spark != null) {
        val voice by vm.voiceSettings.collectAsState()
        val profile = remember(voice, spark.sparkConfigJson, spark.modelId) {
            SparkChatConfig.decode(spark.sparkConfigJson).resolve(voice,spark.modelId)?.effectiveRealtimeProfile()
        }
        VoiceContextPolicy.inputWindow(profile)
    } else currentCfg?.resolveContextWindowForModel(
        targetModelId = activeModelId,
        scannedContextLength = scannedCtxForActive,
        preferStoredCurrent = (currentCfg.effectiveCategory() == ProviderCategory.LOCAL_LAN ||
            currentCfg.effectiveCategory() == ProviderCategory.CUSTOM) && scannedCtxForActive == null
    ) ?: 128_000
    val activeSession = session
    val hasActiveHistory = activeSession != null && (
        historyPage.sessionId != activeSession.id ||
            historyPage.branch.activeMessages.isNotEmpty() ||
            activeSession.compactedSummary.isNotBlank()
        )
    val usedTokens = sparkUsage?.tokens ?: if (hasActiveHistory) (activeSession?.estimatedContextTokens ?: 0).coerceAtLeast(0) else 0
    val ctxRatio = if (ctxWindow > 0) (usedTokens.toFloat() / ctxWindow.toFloat()).coerceIn(0f, 1f) else 0f
    val ctxNearLimit = if (spark != null) ctxRatio >= .9f else ContextWindowResolver.isNearContextLimit(
        usedTokens = usedTokens,
        maxTokens = currentCfg?.maxTokens ?: 0,
        contextWindow = ctxWindow
    )
    LaunchedEffect(currentProvId, activeModelId, spark != null) {
        if (spark == null) vm.ensureModelContextResolved(currentProvId, activeModelId)
    }

    val modelsForProvider = remember(selectedProvId, selectedCfg, scannedModels, favoriteModels, search) {
        val scanned = scannedModels[selectedProvId].orEmpty().map { it.id }
        val favPrefix = "${selectedProvId.trim()}::"
        val favs = favoriteModels.filter { it.startsWith(favPrefix) }.map { it.removePrefix(favPrefix) }
        val combined = buildList {
            if (selectedCfg != null && selectedCfg.modelId.isNotBlank()) add(selectedCfg.modelId)
            addAll(favs)
            addAll(scanned)
        }.distinct()
        val q = search.trim()
        if (q.isEmpty()) combined else combined.filter { it.contains(q, ignoreCase = true) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ForgeColors.BgDeep)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Active model & context info card
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeS,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        val health = providerHealth[currentProvId]
                        StatusDot(
                            color = when (health) {
                                true -> ForgeColors.AccentEmerald
                                false -> ForgeColors.DangerRed
                                null -> ForgeColors.AccentAmber
                            }
                        )
                        Text(
                            text = activeModelId.substringAfterLast('/').ifBlank { "—" },
                            fontSize = ForgeType.Meta,
                            fontWeight = FontWeight.SemiBold,
                            color = ForgeColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = onOpenFullProviders,
                        modifier = Modifier.size(26.dp)
                    ) {
                        Icon(
                            FmIcons.Gear,
                            contentDescription = stringResource(R.string.nav_settings),
                            tint = ForgeColors.AccentText,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = currentCfg?.resolvedDisplayName(context) ?: currentProvId,
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.AccentText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val count = if (sparkUsage?.source == SparkUsageSource.WAITING) "…"
                        else ContextWindowResolver.formatTokensShort(usedTokens)
                    val limit = if (ctxWindow > 0) ContextWindowResolver.formatTokensShort(ctxWindow) else "—"
                    Text(
                        text = "$count / $limit",
                        fontFamily = MonoFont,
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary
                    )
                }
                LinearProgressIndicator(
                    progress = { ctxRatio },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape),
                    color = if (ctxNearLimit || ctxRatio > 0.85f) ForgeColors.DangerRed else ForgeColors.AccentBlue,
                    trackColor = ForgeColors.SurfaceElevated
                )

                // Reasoning effort quick selector
                if (selectedCfg != null) {
                    val curEffort = selectedCfg.reasoningEffort()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ReasoningEffort.entries.forEach { eff ->
                            val active = eff == curEffort
                            Surface(
                                color = if (active) ForgeColors.AccentBlue.copy(alpha = 0.22f) else ForgeColors.SurfaceElevated,
                                shape = ForgeRadius.ShapeS,
                                border = BorderStroke(1.dp, if (active) ForgeColors.AccentBlue else ForgeColors.BorderSubtle),
                                modifier = Modifier
                                    .clip(ForgeRadius.ShapeS)
                                    .clickable { vm.updateReasoningEffort(selectedCfg.providerId, eff) }
                            ) {
                                Text(
                                    text = eff.name,
                                    fontSize = ForgeType.Caption,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                    color = if (active) ForgeColors.AccentText else ForgeColors.TextSecondary,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Provider chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            visibleConfigs.forEach { cfg ->
                val isSel = cfg.providerId == selectedProvId
                FilterChip(
                    selected = isSel,
                    onClick = { selectedProvId = cfg.providerId },
                    label = {
                        Text(
                            text = cfg.resolvedDisplayName(context),
                            fontSize = ForgeType.Caption,
                            maxLines = 1
                        )
                    }
                )
            }
        }

        // Search + scan models button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text(stringResource(R.string.file_filter_search_hint), fontSize = ForgeType.Caption) },
                leadingIcon = { Icon(FmIcons.Search, null, modifier = Modifier.size(16.dp)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = {
                    val cfg = selectedCfg ?: return@IconButton
                    scanning = true
                    vm.scanModelsForProvider(cfg) { scanning = false }
                },
                modifier = Modifier.size(34.dp)
            ) {
                Icon(
                    FmIcons.Refresh,
                    contentDescription = stringResource(R.string.action_refresh),
                    tint = if (scanning) ForgeColors.AccentAmber else ForgeColors.AccentText,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // Model list
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(modelsForProvider, key = { "$selectedProvId:$it" }) { modelId ->
                val isCurrent = currentProvId == selectedProvId && activeModelId == modelId
                val isFav = "${selectedProvId.trim()}::$modelId" in favoriteModels
                Surface(
                    color = if (isCurrent) ForgeColors.AccentBlue.copy(alpha = 0.20f) else ForgeColors.SurfaceCard,
                    shape = ForgeRadius.ShapeS,
                    border = BorderStroke(
                        1.dp,
                        if (isCurrent) ForgeColors.AccentBlue else ForgeColors.BorderSubtle
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ForgeRadius.ShapeS)
                        .clickable { vm.updateSessionModel(selectedProvId, modelId) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = if (isCurrent) FmIcons.CheckCircle else FmIcons.AiSpark,
                            contentDescription = null,
                            tint = if (isCurrent) ForgeColors.AccentEmerald else ForgeColors.TextSecondary,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = modelId,
                            fontSize = ForgeType.Caption,
                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                            color = ForgeColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { vm.toggleFavoriteModel(selectedProvId, modelId) },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                imageVector = if (isFav) FmIcons.StarFilled else FmIcons.Star,
                                contentDescription = null,
                                tint = if (isFav) ForgeColors.AccentAmber else ForgeColors.TextTertiary,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EdgeMcpPane(
    vm: MainViewModel,
    onOpenFullMcp: () -> Unit
) {
    val servers by vm.mcpServers.collectAsState(initial = emptyList())
    val hostSettings by vm.mcpHostSettings.collectAsState()
    val hostRuntime by vm.mcpHostRuntime.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ForgeColors.BgDeep)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeS,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("MCP Host", fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                    Text(
                        text = if (hostRuntime.isRunning) "LIVE :${hostRuntime.boundPort}" else "OFF",
                        fontSize = ForgeType.Caption,
                        color = if (hostRuntime.isRunning) ForgeColors.AccentEmerald else ForgeColors.TextSecondary
                    )
                }
                Switch(
                    checked = hostSettings.enabled,
                    onCheckedChange = { vm.updateMcpHostSettings(hostSettings.copy(enabled = it)) }
                )
                IconButton(onClick = onOpenFullMcp, modifier = Modifier.size(28.dp)) {
                    Icon(FmIcons.Gear, null, tint = ForgeColors.AccentText, modifier = Modifier.size(16.dp))
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            items(servers, key = { it.id }) { srv ->
                val ok = srv.enabled && srv.lastError.isNullOrBlank() && srv.lastConnectedAt != null
                Surface(
                    color = ForgeColors.SurfaceCard,
                    shape = ForgeRadius.ShapeS,
                    border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatusDot(color = if (ok) ForgeColors.AccentEmerald else if (srv.enabled) ForgeColors.AccentAmber else ForgeColors.TextTertiary)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(srv.name, fontSize = ForgeType.Meta, fontWeight = FontWeight.Medium, color = ForgeColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(srv.transport, fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary, maxLines = 1)
                        }
                        IconButton(onClick = { vm.testMcpServer(srv.id) }, modifier = Modifier.size(26.dp)) {
                            Icon(FmIcons.Refresh, null, tint = ForgeColors.AccentText, modifier = Modifier.size(15.dp))
                        }
                        IconButton(onClick = { vm.pinQuickControl(com.forgemind.app.data.model.QuickControlBinding("mcp:${srv.id}"), srv.name) }, modifier = Modifier.size(30.dp)) {
                            Icon(FmIcons.Layers, "Добавить быструю кнопку", Modifier.size(16.dp), tint = ForgeColors.TextSecondary)
                        }
                        Switch(checked = srv.enabled, onCheckedChange = { vm.toggleMcpServer(srv, it) })
                    }
                }
            }
        }
    }
}

@Composable
private fun EdgeAssistantsPane(vm: MainViewModel) {
    val profiles by vm.assistantProfiles.collectAsState()
    val scope = rememberCoroutineScope()
    var showFullDialog by remember { mutableStateOf(false) }

    if (showFullDialog) {
        AssistantProfilesDialog(vm) { showFullDialog = false }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ForgeColors.BgDeep)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(stringResource(R.string.chat_menu_assistants), fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
            OutlinedButton(
                onClick = { showFullDialog = true },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                modifier = Modifier.height(28.dp)
            ) {
                Icon(FmIcons.Assistant, null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.action_edit), fontSize = ForgeType.Caption)
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            items(profiles, key = { it.id }) { prof ->
                Surface(
                    color = ForgeColors.SurfaceCard,
                    shape = ForgeRadius.ShapeS,
                    border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ForgeRadius.ShapeS)
                        .clickable {
                            scope.launch { vm.applyAssistant(prof.id, useModel = true, newChat = false) }
                        }
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(prof.name, fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (prof.defaultModelId.isNotBlank()) {
                            Text(
                                text = "${prof.defaultProviderId} · ${prof.defaultModelId}",
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.AccentText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (prof.instructions.isNotBlank()) {
                            Text(prof.instructions, fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Dedicated Skills & Instructions panel — strictly separate from Model/Assistant Profiles.
 * Manages chat-level skills/instructions, reusable skill snippets, and rule notes.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EdgeSkillsPromptsPane(vm: MainViewModel) {
    val session by vm.currentSession.collectAsState()
    val notes by vm.memoryNotes.collectAsState()
    var promptDraft by remember(session?.id, session?.customSystemPrompt) {
        mutableStateOf(session?.customSystemPrompt.orEmpty())
    }
    var showMemoryEditor by remember { mutableStateOf(false) }

    if (showMemoryEditor) {
        MemoryManagerDialog(vm) { showMemoryEditor = false }
    }

    val skillBlocks = listOf(
        stringResource(R.string.edge_skills_preset_engineer_label) to stringResource(R.string.edge_skills_preset_engineer_prompt),
        stringResource(R.string.edge_skills_preset_concise_label) to stringResource(R.string.edge_skills_preset_concise_prompt),
        stringResource(R.string.edge_skills_preset_analyst_label) to stringResource(R.string.edge_skills_preset_analyst_prompt),
        stringResource(R.string.edge_skills_preset_editor_label) to stringResource(R.string.edge_skills_preset_editor_prompt)
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ForgeColors.BgDeep)
            .verticalScroll(rememberScrollState())
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.AutoFixHigh, null, tint = ForgeColors.AccentCyan, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.edge_skills_title), fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
            }
            OutlinedButton(
                onClick = { showMemoryEditor = true },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.height(28.dp)
            ) {
                Text(stringResource(R.string.edge_skills_rules_btn_fmt, notes.count { it.enabled }), fontSize = ForgeType.Caption)
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            skillBlocks.forEach { (label, snippet) ->
                val active = promptDraft.contains(snippet, ignoreCase = true)
                FilterChip(
                    selected = active,
                    onClick = {
                        promptDraft = if (active) {
                            promptDraft.replace(snippet, "").trim()
                        } else {
                            listOf(promptDraft.trim(), snippet).filter { it.isNotEmpty() }.joinToString("\n\n")
                        }
                        vm.updateSessionCustomPrompt(promptDraft)
                    },
                    label = { Text(label, fontSize = ForgeType.Caption) }
                )
            }
        }

        OutlinedTextField(
            value = promptDraft,
            onValueChange = { promptDraft = it },
            label = { Text(stringResource(R.string.edge_skills_prompt_label), fontSize = ForgeType.Caption) },
            minLines = 3,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { vm.updateSessionCustomPrompt(promptDraft.trim()) },
                colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.AccentFill, contentColor = ForgeColors.contentOn(ForgeColors.AccentFill)),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.weight(1f).height(34.dp)
            ) {
                Text(stringResource(R.string.edge_skills_apply), fontSize = ForgeType.Caption, fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(
                onClick = {
                    promptDraft = ""
                    vm.updateSessionCustomPrompt("")
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.height(34.dp)
            ) {
                Text(stringResource(R.string.edge_skills_clear), fontSize = ForgeType.Caption)
            }
        }

        val activeRuleNotes = notes.filter { it.enabled }.take(8)
        if (activeRuleNotes.isNotEmpty()) {
            HorizontalDivider(color = ForgeColors.BorderSubtle)
            Text(stringResource(R.string.edge_skills_active_rules_header), fontSize = ForgeType.Caption, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextSecondary)
            activeRuleNotes.forEach { n ->
                Surface(
                    color = ForgeColors.SurfaceCard,
                    shape = ForgeRadius.ShapeS,
                    border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(n.title.ifBlank { n.scopeType }, fontSize = ForgeType.Caption, fontWeight = FontWeight.SemiBold, color = ForgeColors.AccentText, maxLines = 1)
                        Text(n.content, fontSize = ForgeType.Caption, color = ForgeColors.TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun EdgeMemoryPane(vm: MainViewModel) {
    val notes by vm.memoryNotes.collectAsState()
    val proposals by vm.memoryProposals.collectAsState()
    val currentSid by vm.currentSessionId.collectAsState()
    val busy by vm.memoryBusy.collectAsState()
    var showFullDialog by remember { mutableStateOf(false) }

    val activeProposals = remember(proposals, currentSid) {
        val sid = currentSid ?: return@remember emptyList()
        proposals.filter { it.sourceSessionId == sid }
    }

    if (showFullDialog) {
        MemoryManagerDialog(vm) { showFullDialog = false }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ForgeColors.BgDeep)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.chat_menu_memory), fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                if (activeProposals.isNotEmpty()) {
                    Surface(color = ForgeColors.AccentAmber.copy(alpha = 0.2f), shape = ForgeRadius.ShapeXS) {
                        Text(
                            text = stringResource(R.string.memory_pending_badge_fmt, activeProposals.size),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = ForgeColors.AccentAmber,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
            }
            OutlinedButton(
                onClick = {
                    vm.memoryInitialTab.value = if (activeProposals.isNotEmpty()) 1 else 0
                    showFullDialog = true
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                modifier = Modifier.height(28.dp)
            ) {
                Icon(FmIcons.Memory, null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.action_edit), fontSize = ForgeType.Caption)
            }
        }
        if (activeProposals.isNotEmpty() && currentSid != null) {
            com.forgemind.app.ui.screens.chat.MemoryProposalNotificationBanner(
                proposals = activeProposals,
                currentChatId = currentSid!!,
                busy = busy,
                onApprove = { vm.approveMemoryProposal(it) },
                onReject = { vm.rejectMemoryProposal(it) },
                onOpenProposals = {
                    vm.memoryInitialTab.value = 1
                    showFullDialog = true
                },
                modifier = Modifier.padding(0.dp)
            )
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            items(notes, key = { it.id }) { note ->
                Surface(
                    color = ForgeColors.SurfaceCard,
                    shape = ForgeRadius.ShapeS,
                    border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(note.title.ifBlank { note.scopeType }, fontSize = ForgeType.Caption, color = ForgeColors.AccentText, fontWeight = FontWeight.SemiBold)
                        Text(note.content, fontSize = ForgeType.Caption, color = ForgeColors.TextPrimary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun EdgeAgentControlPane(
    vm: MainViewModel,
    onExecuteQuickAction: (EdgeQuickAction) -> Unit
) {
    val runningIds by vm.runningAgentSessionIds.collectAsState()
    val runningSid by vm.runningAgentSessionId.collectAsState()
    val isRunning = runningIds.isNotEmpty()
    val banner by vm.agentStatusBanner.collectAsState()
    val approvals by vm.pendingApprovals.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ForgeColors.BgDeep)
            .verticalScroll(rememberScrollState())
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeM,
            border = BorderStroke(1.dp, if (isRunning) ForgeColors.AccentEmerald.copy(alpha = 0.55f) else ForgeColors.BorderHighlight.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    StatusDot(color = if (isRunning) ForgeColors.AccentEmerald else ForgeColors.TextTertiary, size = 8.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = if (isRunning) stringResource(R.string.edge_agent_working) else stringResource(R.string.edge_agent_idle),
                                fontSize = ForgeType.Meta,
                                fontWeight = FontWeight.SemiBold,
                                color = ForgeColors.TextPrimary
                            )
                            if (runningIds.size > 1) {
                                com.forgemind.app.ui.components.ForgeBadge(
                                    text = "${runningIds.size}",
                                    color = ForgeColors.AccentEmerald
                                )
                            }
                        }
                        if (!banner.isNullOrBlank()) {
                            Text(banner.orEmpty(), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (isRunning) {
                    com.forgemind.app.ui.components.ForgeActionPill(
                        text = if (runningIds.size > 1) stringResource(R.string.parallel_chats_stop_all) else stringResource(R.string.action_stop),
                        icon = FmIcons.Stop,
                        onClick = { if (runningIds.size > 1) vm.stopAllAgents() else vm.stopAgent(runningSid) },
                        accentColor = ForgeColors.DangerRed,
                        contentColor = ForgeColors.DangerRed,
                        containerColor = ForgeColors.DangerRed.copy(alpha = 0.14f),
                        borderColor = ForgeColors.DangerRed.copy(alpha = 0.38f),
                        fontSize = ForgeType.Caption,
                        minHeight = 32.dp,
                        horizontalPadding = 10.dp
                    )
                }
            }
        }

        com.forgemind.app.ui.components.TaskPlanStrip(vm, forRunningChat = true)

        approvals.forEach { approval ->
            PendingApprovalBanner(
                approval = approval,
                onAllow = { vm.resolveApproval(approval.id, true) },
                onDeny = { vm.resolveApproval(approval.id, false) },
                onEditArguments = { vm.updateApprovalArguments(approval.id, it) },
                onRemember = if (approval.canRemember) ({ vm.rememberApproval(approval.id) }) else null
            )
        }

        EdgeActionGrid(
            actions = listOf(EdgeQuickAction.TOGGLE_TURBO, EdgeQuickAction.TOGGLE_AUTO_SPEAK, EdgeQuickAction.TOGGLE_TICKER),
            columns = 3,
            vm = vm,
            onExecuteQuickAction = onExecuteQuickAction
        )
        EdgeActionGrid(
            actions = listOf(EdgeQuickAction.NEW_CHAT, EdgeQuickAction.COMPACT_CONTEXT),
            columns = 2,
            vm = vm,
            onExecuteQuickAction = onExecuteQuickAction
        )
    }
}

@Composable
private fun EdgeQuickSettingsPane(
    vm: MainViewModel,
    onOpenSettingsTab: (String) -> Unit
) {
    val edgeCfg by vm.edgeWorkspaceConfig.collectAsState()
    val turbo by vm.agentBrowserTurbo.collectAsState()
    val voice by vm.voiceSettings.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ForgeColors.BgDeep)
            .verticalScroll(rememberScrollState())
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeS,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.edge_ticker_title), fontSize = ForgeType.Meta, color = ForgeColors.TextPrimary, fontWeight = FontWeight.Medium)
                    Switch(checked = edgeCfg.tickerEnabled, onCheckedChange = { vm.toggleAiTicker() })
                }
                if (edgeCfg.tickerEnabled) {
                    var speedDraft by remember(edgeCfg.tickerSpeedDpPerSec) { mutableStateOf(edgeCfg.tickerSpeedDpPerSec) }
                    Text(
                        text = "${stringResource(R.string.edge_ticker_speed)}: ${speedDraft.roundToInt()} · ${edgeCfg.tickerFontSizeSp.roundToInt()}sp",
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary
                    )
                    Slider(
                        value = speedDraft,
                        onValueChange = { speedDraft = it },
                        onValueChangeFinished = {
                            vm.updateEdgeWorkspaceConfig { it.copy(tickerSpeedDpPerSec = speedDraft) }
                        },
                        valueRange = 20f..110f
                    )
                }
                HorizontalDivider(color = ForgeColors.Divider)
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.edge_layout_lock_label), fontSize = ForgeType.Meta, color = ForgeColors.TextPrimary, fontWeight = FontWeight.Medium)
                    Switch(checked = edgeCfg.layoutLocked, onCheckedChange = { vm.setEdgeLayoutLocked(it) })
                }
                HorizontalDivider(color = ForgeColors.Divider)
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Turbo", fontSize = ForgeType.Meta, color = ForgeColors.TextPrimary)
                    Switch(checked = turbo, onCheckedChange = { vm.toggleAgentBrowserTurbo() })
                }
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        "${stringResource(R.string.edge_action_tts)}: ${autoSpeakModeLabel(voice.autoSpeakMode())}",
                        fontSize = ForgeType.Meta,
                        color = ForgeColors.TextPrimary
                    )
                    OutlinedButton(onClick = { vm.cycleAutoSpeakMode() }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp), modifier = Modifier.height(28.dp)) {
                        Text(stringResource(R.string.action_next), fontSize = ForgeType.Caption)
                    }
                }
            }
        }

        // Direct buttons into full Settings tabs inside this very window
        val tabLinks = listOf(
            "RECONNECT_CENTER" to stringResource(R.string.settings_tab_reconnect_center),
            "PERMISSIONS_RECOVERY" to stringResource(R.string.settings_tab_permissions_recovery),
            "TERMUX_SETUP" to stringResource(R.string.settings_tab_termux_setup),
            "MCP_HOST" to stringResource(R.string.settings_tab_mcp_host),
            "PROVIDERS" to stringResource(R.string.settings_tab_providers),
            "MCP" to stringResource(R.string.settings_tab_mcp),
            "VOICE" to stringResource(R.string.settings_tab_voice),
            "ENVIRONMENTS" to stringResource(R.string.settings_tab_envs),
            "THEME" to stringResource(R.string.settings_tab_theme),
            "EDGE_WORKSPACE" to stringResource(R.string.settings_tab_edge_workspace)
        )
        tabLinks.chunked(2).forEach { pair ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                pair.forEach { (tabId, label) ->
                    OutlinedButton(
                        onClick = { onOpenSettingsTab(tabId) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(label, fontSize = ForgeType.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** What a quick-action button shows: lit while its function is on, dimmed when there is nothing to do. */
private data class EdgeActionState(
    val active: Boolean = false,
    val available: Boolean = true,
    val caption: String? = null
)

@Composable
fun autoSpeakModeLabel(mode: AutoSpeakMode): String = when (mode) {
    AutoSpeakMode.OFF -> stringResource(R.string.edge_tts_off)
    AutoSpeakMode.STREAMING -> stringResource(R.string.edge_tts_streaming)
    AutoSpeakMode.AFTER_REPLY -> stringResource(R.string.edge_tts_after_reply)
}

@Composable
private fun EdgeCustomButtonsPane(
    trigger: EdgeTriggerConfig,
    vm: MainViewModel,
    onExecuteQuickAction: (EdgeQuickAction) -> Unit,
    onExecuteQuickControl: (com.forgemind.app.data.model.QuickControlBinding) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ForgeColors.BgDeep)
            .verticalScroll(rememberScrollState())
            .padding(10.dp)
    ) {
        trigger.customControls.chunked(trigger.customButtonColumns.coerceIn(1, 4)).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { binding ->
                    com.forgemind.app.quickcontrols.QuickControlTile(binding, vm, { onExecuteQuickControl(binding) }, Modifier.weight(1f))
                }
            }
        }
        EdgeActionGrid(
            actions = trigger.customButtons,
            columns = trigger.customButtonColumns,
            vm = vm,
            onExecuteQuickAction = onExecuteQuickAction
        )
    }
}

/** Quick-action tiles that show their own state; the Actions tab and the Agent tab share them. */
@Composable
private fun EdgeActionGrid(
    actions: List<EdgeQuickAction>,
    columns: Int,
    vm: MainViewModel,
    onExecuteQuickAction: (EdgeQuickAction) -> Unit
) {
    val edgeCfg by vm.edgeWorkspaceConfig.collectAsState()
    val turbo by vm.agentBrowserTurbo.collectAsState()
    val voice by vm.voiceSettings.collectAsState()
    val recording by vm.isRecording.collectAsState()
    val speaking by vm.isSpeakingTts.collectAsState()
    val agentRunning by vm.isAgentRunning.collectAsState()
    val compacting by vm.compactionBusy.collectAsState()
    val cols = columns.coerceIn(1, 4)
    val rows = remember(actions, cols) { actions.chunked(cols) }
    val on = stringResource(R.string.edge_state_on)
    val off = stringResource(R.string.edge_state_off)
    val recordingLabel = stringResource(R.string.edge_state_recording)
    val noTask = stringResource(R.string.edge_state_nothing_running)
    val workingLabel = stringResource(R.string.edge_agent_working)
    val readingLabel = stringResource(R.string.edge_state_reading)
    val silentLabel = stringResource(R.string.edge_state_silent)
    val compactingLabel = stringResource(R.string.edge_state_compacting)
    val ttsLabel = autoSpeakModeLabel(voice.autoSpeakMode())

    fun stateOf(action: EdgeQuickAction): EdgeActionState = when (action) {
        EdgeQuickAction.TOGGLE_TURBO -> EdgeActionState(active = turbo, caption = if (turbo) on else off)
        EdgeQuickAction.TOGGLE_TICKER -> EdgeActionState(active = edgeCfg.tickerEnabled, caption = if (edgeCfg.tickerEnabled) on else off)
        EdgeQuickAction.TOGGLE_DOCK_BUTTONS -> EdgeActionState(active = !edgeCfg.buttonsCollapsed, caption = if (!edgeCfg.buttonsCollapsed) on else off)
        EdgeQuickAction.TOGGLE_LAYOUT_EDIT -> EdgeActionState(active = !edgeCfg.layoutLocked, caption = if (!edgeCfg.layoutLocked) on else off)
        EdgeQuickAction.TOGGLE_AUTO_SPEAK -> EdgeActionState(active = voice.autoSpeakMode() != AutoSpeakMode.OFF, caption = ttsLabel)
        EdgeQuickAction.VOICE_INPUT -> EdgeActionState(active = recording, caption = if (recording) recordingLabel else null)
        EdgeQuickAction.STOP_AGENT -> EdgeActionState(available = agentRunning, caption = if (agentRunning) workingLabel else noTask)
        EdgeQuickAction.STOP_TTS -> EdgeActionState(available = speaking, caption = if (speaking) readingLabel else silentLabel)
        EdgeQuickAction.COMPACT_CONTEXT -> EdgeActionState(
            active = compacting,
            available = compacting || !agentRunning,
            caption = if (compacting) compactingLabel else null
        )
        else -> EdgeActionState()
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        rows.forEach { rowActions ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowActions.forEach { action ->
                    val accent = runCatching { Color(android.graphics.Color.parseColor(EdgeIconCatalog.accentHexForAction(action))) }
                        .getOrDefault(ForgeColors.AccentText)
                    val state = stateOf(action)
                    Surface(
                        color = if (state.active) accent.copy(alpha = 0.24f) else ForgeColors.SurfaceCard,
                        shape = ForgeRadius.ShapeS,
                        border = BorderStroke(
                            if (state.active) 1.5.dp else 1.dp,
                            if (state.active) accent else ForgeColors.BorderSubtle
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .alpha(if (state.available) 1f else 0.45f)
                            .clip(ForgeRadius.ShapeS)
                            .clickable(enabled = state.available) { onExecuteQuickAction(action) }
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(ForgeRadius.ShapeS)
                                    .background(accent.copy(alpha = if (state.active) 0.34f else 0.12f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = EdgeIconCatalog.composeIconForAction(action),
                                    contentDescription = null,
                                    tint = if (state.active) accent else accent.copy(alpha = 0.75f),
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                            Text(
                                text = edgeQuickActionLabel(action),
                                fontSize = ForgeType.Caption,
                                fontWeight = FontWeight.Medium,
                                color = ForgeColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = state.caption ?: " ",
                                fontSize = 11.sp,
                                fontWeight = if (state.active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (state.active) accent else ForgeColors.TextTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
                repeat(cols - rowActions.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
fun edgeQuickActionLabel(action: EdgeQuickAction): String = when (action) {
    EdgeQuickAction.VOICE_INPUT -> stringResource(R.string.edge_action_voice)
    EdgeQuickAction.STOP_AGENT -> stringResource(R.string.edge_action_stop)
    EdgeQuickAction.NEW_CHAT -> stringResource(R.string.floating_new_chat)
    EdgeQuickAction.TOGGLE_TURBO -> "Turbo"
    EdgeQuickAction.TOGGLE_AUTO_SPEAK -> stringResource(R.string.edge_action_tts)
    EdgeQuickAction.STOP_TTS -> stringResource(R.string.edge_action_stop_tts)
    EdgeQuickAction.COMPACT_CONTEXT -> stringResource(R.string.chat_menu_context)
    EdgeQuickAction.TOGGLE_TICKER -> stringResource(R.string.edge_ticker_short)
    EdgeQuickAction.TOGGLE_LAYOUT_EDIT -> stringResource(R.string.edge_action_edit_mode)
    EdgeQuickAction.RECONNECT_ALL_STACK -> stringResource(R.string.conn_shortcut_all)
    EdgeQuickAction.RECONNECT_CODING_STACK -> stringResource(R.string.conn_shortcut_coding)
    EdgeQuickAction.RECONNECT_SERVER_STACK -> stringResource(R.string.conn_shortcut_server)
    EdgeQuickAction.OPEN_RECONNECT_CENTER -> stringResource(R.string.settings_tab_reconnect_center)
    EdgeQuickAction.OPEN_PERMISSIONS_RECOVERY -> stringResource(R.string.settings_tab_permissions_recovery)
    EdgeQuickAction.OPEN_TERMUX_SETUP -> stringResource(R.string.settings_tab_termux_setup)
    EdgeQuickAction.OPEN_CHAT -> stringResource(R.string.nav_chat)
    EdgeQuickAction.OPEN_FILES -> stringResource(R.string.nav_files)
    EdgeQuickAction.OPEN_TERMINAL -> stringResource(R.string.nav_terminal)
    EdgeQuickAction.OPEN_BROWSER -> stringResource(R.string.nav_browser)
    EdgeQuickAction.OPEN_SETTINGS -> stringResource(R.string.nav_settings)
    EdgeQuickAction.OPEN_SETTINGS_PROVIDERS -> stringResource(R.string.settings_tab_providers)
    EdgeQuickAction.OPEN_SETTINGS_MCP -> stringResource(R.string.settings_tab_mcp)
    EdgeQuickAction.OPEN_SETTINGS_VOICE -> stringResource(R.string.settings_tab_voice)
    EdgeQuickAction.OPEN_ASSISTANTS -> stringResource(R.string.chat_menu_assistants)
    EdgeQuickAction.OPEN_SKILLS -> stringResource(R.string.edge_act_open_skills)
    EdgeQuickAction.OPEN_MEMORY -> stringResource(R.string.chat_menu_memory)
    EdgeQuickAction.EXPORT_BACKUP -> stringResource(R.string.edge_act_export_backup)
    EdgeQuickAction.EXPORT_MARKDOWN -> stringResource(R.string.edge_act_export_markdown)
    EdgeQuickAction.OPEN_EDGE_DESIGNER -> stringResource(R.string.edge_action_customize_ui)
    EdgeQuickAction.SWITCH_TO_CLASSIC -> stringResource(R.string.edge_mode_classic_title)
    EdgeQuickAction.CLOSE_ALL_WINDOWS -> stringResource(R.string.edge_action_close_all)
    EdgeQuickAction.TOGGLE_DOCK_BUTTONS -> stringResource(R.string.edge_action_toggle_dock)
}

/**
 * In-app translucent AI marquee ticker overlay used inside Classic mode whenever the system-wide
 * [EdgeWorkspaceService] ticker window isn't already displayed on screen — guaranteeing identical
 * glitch-free streaming ticker behavior in both Classic and Edge modes!
 */
@Composable
fun InAppAiTickerOverlay(
    vm: MainViewModel,
    modifier: Modifier = Modifier
) {
    val edgeCfg by vm.edgeWorkspaceConfig.collectAsState()
    val globalOverlayVisible by EdgeWorkspaceService.isTickerOverlayVisible.collectAsState()
    if (!edgeCfg.tickerEnabled || globalOverlayVisible) return

    val feed by vm.liveTickerFeed.collectAsState()
    val surfaceColor = ForgeColors.SurfaceDark.toArgb()
    val textColor = ForgeColors.TextPrimary.toArgb()
    val accentColor = ForgeColors.AccentText.toArgb()
    val stripHeightDp = AiMarqueeTickerView.stripHeightDpForFont(edgeCfg.tickerFontSizeSp)

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val maxHpx = constraints.maxHeight.coerceAtLeast(1)
        val stripHpx = with(density) { stripHeightDp.dp.roundToPx() }
        // Inside the app in portrait the strip stays between the chat header and input field;
        // in landscape / compact viewports keep top safe padding minimal so the ticker can reach the top.
        val isCompactH = maxHeight < 520.dp
        val topSafePx = with(density) { (if (isCompactH) 4.dp else 64.dp).roundToPx() }
        val bottomSafePx = with(density) { (if (isCompactH) 72.dp else 180.dp).roundToPx() }
        val bandPx = (maxHpx - stripHpx - topSafePx - bottomSafePx).coerceAtLeast(1)
        var dragFraction by remember { mutableStateOf<Float?>(null) }
        var pendingFraction by remember { mutableStateOf<Float?>(null) }
        LaunchedEffect(edgeCfg.tickerYFraction) {
            val pending = pendingFraction
            if (pending != null && abs(edgeCfg.tickerYFraction - pending) < 0.002f) {
                pendingFraction = null
                dragFraction = null
            }
        }
        val activeFraction = dragFraction ?: pendingFraction ?: edgeCfg.tickerYFraction
        val yPx = topSafePx + (bandPx * activeFraction.coerceIn(0f, 1f)).roundToInt()
        val currentBandPx by rememberUpdatedState(bandPx)

        AndroidView(
            factory = { ctx ->
                AiMarqueeTickerView(ctx).apply {
                    var downY = 0f
                    var startFrac = edgeCfg.tickerYFraction
                    var latestFrac = startFrac
                    var dragging = false
                    setOnTouchListener { v, ev ->
                        when (ev.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                downY = ev.rawY
                                startFrac = pendingFraction ?: vm.edgeWorkspaceConfig.value.tickerYFraction
                                latestFrac = startFrac
                                dragging = false
                                true
                            }
                            MotionEvent.ACTION_MOVE -> {
                                val dy = ev.rawY - downY
                                if (!dragging && abs(dy) > 14f * resources.displayMetrics.density) {
                                    dragging = true
                                }
                                if (dragging) {
                                    val deltaFrac = dy / currentBandPx.toFloat().coerceAtLeast(1f)
                                    latestFrac = (startFrac + deltaFrac).coerceIn(0.0f, 1.0f)
                                    dragFraction = latestFrac
                                }
                                true
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                if (dragging) {
                                    pendingFraction = latestFrac
                                    dragFraction = null
                                    vm.updateTickerYFraction(latestFrac)
                                } else if (ev.actionMasked == MotionEvent.ACTION_UP) {
                                    val nextSp = AiMarqueeTickerView.nextSmallerFontSizeSp(currentFontSizeSp())
                                    animateFontSizeTo(nextSp)
                                    vm.updateTickerFontSize(nextSp)
                                }
                                v.performClick()
                                true
                            }
                            else -> false
                        }
                    }
                }
            },
            update = { view ->
                view.applyStyle(
                    backdropHexOrColor = surfaceColor,
                    textColor = textColor,
                    accentColor = accentColor,
                    backdropAlpha = edgeCfg.tickerAlpha,
                    speedDpPerSec = edgeCfg.tickerSpeedDpPerSec,
                    fontSizeSp = edgeCfg.tickerFontSizeSp
                )
                view.updateLiveText(feed.first, feed.second, feed.third)
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(stripHeightDp.dp)
                .offset { IntOffset(0, yPx) }
        )
    }
}
