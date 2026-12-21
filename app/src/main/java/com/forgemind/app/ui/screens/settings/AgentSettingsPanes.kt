package com.forgemind.app.ui.screens.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.forgemind.app.R
import com.forgemind.app.agent.ToolPermissionGroup
import com.forgemind.app.agent.ToolPermissionPolicy
import com.forgemind.app.data.model.AgentSettings
import com.forgemind.app.data.model.SearchEngineType
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.ForgeBadge
import com.forgemind.app.ui.components.ForgeCard
import com.forgemind.app.ui.components.ForgeChoiceChips
import com.forgemind.app.ui.components.ForgeFilledButton
import com.forgemind.app.ui.components.ForgeSegmented
import com.forgemind.app.ui.components.ForgeSwitchRow
import com.forgemind.app.ui.components.ForgeTextSetting
import com.forgemind.app.ui.localizedLabel
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeMotion
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeSpace
import com.forgemind.app.ui.theme.ForgeType
import kotlinx.coroutines.delay
import com.forgemind.app.ui.theme.FmIcons

/*
 * The former "Web & Agent" page split into focused pages (2026-11 redesign).
 * Every control applies on its own: switches and segments at once, text fields with their own check.
 */

@Composable
internal fun WebSearchSettingsPane(vm: MainViewModel) {
    val context = LocalContext.current
    val saved by vm.searchSettings.collectAsState()
    val save = stringResource(R.string.action_save)

    com.forgemind.app.ui.components.SettingsDisclosureCard(title = stringResource(R.string.settings_tab_web_search)) {
        // Five engines: wrapping chips keep every name whole.
        ForgeChoiceChips(
            options = SearchEngineType.entries.map { it to it.localizedLabel(context) },
            selected = saved.primaryEngine,
            onSelect = { vm.saveSearchSettings(saved.copy(primaryEngine = it)) }
        )
        when (saved.primaryEngine) {
            SearchEngineType.TAVILY -> ForgeTextSetting("Tavily API Key", saved.tavilyApiKey, { vm.saveSearchSettings(saved.copy(tavilyApiKey = it)) }, save, secret = true)
            SearchEngineType.BRAVE -> ForgeTextSetting("Brave Search API Key", saved.braveApiKey, { vm.saveSearchSettings(saved.copy(braveApiKey = it)) }, save, secret = true)
            SearchEngineType.GOOGLE_CSE -> {
                ForgeTextSetting("Google CSE API Key", saved.googleCseKey, { vm.saveSearchSettings(saved.copy(googleCseKey = it)) }, save, secret = true)
                ForgeTextSetting("Search Engine ID (cx)", saved.googleCseCx, { vm.saveSearchSettings(saved.copy(googleCseCx = it)) }, save)
            }
            SearchEngineType.SEARXNG -> ForgeTextSetting("SearXNG Base URL", saved.searxngUrl, { vm.saveSearchSettings(saved.copy(searxngUrl = it)) }, save)
            SearchEngineType.DUCKDUCKGO -> Text(stringResource(R.string.settings_ddg_note), fontSize = ForgeType.Meta, color = ForgeColors.TextSecondary)
        }
    }
    ForgeCard {
        ForgeSwitchRow(stringResource(R.string.settings_headless_js), saved.enableJsScrape, quickControlId = "setting:search:enableJsScrape") {
            vm.saveSearchSettings(saved.copy(enableJsScrape = it))
        }
    }
}

@Composable
internal fun ScreenControlSettingsPane(vm: MainViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val connected by com.forgemind.app.accessibility.ForgeAccessibilityService.isConnected.collectAsState()
    val hostCfg by vm.mcpHostSettings.collectAsState()
    var resumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val listedInSettings = remember(connected, resumeTick) {
        com.forgemind.app.accessibility.ForgeAccessibilityService.isListedInSecureSettings(context)
    }
    val runtimeState = com.forgemind.app.setup.PermissionAuthorizationStore.accessibilityRuntimeState(
        isServiceConnected = connected,
        isListedInSecureSettings = listedInSettings
    )
    var showDisclosure by remember { mutableStateOf(false) }
    if (showDisclosure) {
        com.forgemind.app.ui.components.AccessibilityDisclosureDialog(
            onAccept = {
                showDisclosure = false
                vm.recordAccessibilityDisclosureAccepted()
                com.forgemind.app.accessibility.ForgeAccessibilityService.openAccessibilitySettings(context)
            },
            onDecline = { showDisclosure = false }
        )
    }
    ForgeCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.a11y_card_title),
                fontSize = ForgeType.Body,
                fontWeight = FontWeight.SemiBold,
                color = ForgeColors.TextPrimary,
                modifier = Modifier.weight(1f).padding(end = ForgeSpace.S)
            )
            val (badgeText, badgeColor) = when (runtimeState) {
                com.forgemind.app.setup.PermissionAuthorizationStore.Companion.AccessibilityRuntimeState.CONNECTED ->
                    stringResource(R.string.a11y_status_active) to ForgeColors.AccentEmerald
                com.forgemind.app.setup.PermissionAuthorizationStore.Companion.AccessibilityRuntimeState.AUTHORIZED_DISCONNECTED ->
                    stringResource(R.string.a11y_status_needs_restart) to ForgeColors.AccentAmber
                com.forgemind.app.setup.PermissionAuthorizationStore.Companion.AccessibilityRuntimeState.DISABLED ->
                    stringResource(R.string.a11y_status_off) to ForgeColors.AccentAmber
            }
            ForgeBadge(text = badgeText, color = badgeColor)
        }
        Text(stringResource(R.string.a11y_card_desc), fontSize = ForgeType.Meta, color = ForgeColors.TextSecondary)
        if (runtimeState == com.forgemind.app.setup.PermissionAuthorizationStore.Companion.AccessibilityRuntimeState.AUTHORIZED_DISCONNECTED) {
            Text(
                stringResource(R.string.a11y_crashed_oem_hint),
                fontSize = ForgeType.Meta,
                color = ForgeColors.AccentAmber
            )
        }
        ForgeFilledButton(
            text = stringResource(R.string.a11y_open_settings_btn),
            onClick = {
                if (runtimeState != com.forgemind.app.setup.PermissionAuthorizationStore.Companion.AccessibilityRuntimeState.DISABLED) {
                    com.forgemind.app.accessibility.ForgeAccessibilityService.openAccessibilitySettings(context)
                } else {
                    showDisclosure = true
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
    }
    ForgeCard {
        ForgeSwitchRow(
            title = stringResource(R.string.a11y_visual_touch_title),
            checked = hostCfg.visualTouchFeedback,
            onCheckedChange = { vm.updateMcpHostSettings(hostCfg.copy(visualTouchFeedback = it)) },
            subtitle = stringResource(R.string.a11y_visual_touch_desc)
        , quickControlId = "setting:mcp_host:visualTouchFeedback")
    }
}

private enum class ApprovalMode { ASK, STANDARD, AUTOPILOT, CUSTOM }
private fun AgentSettings.approvalMode(): ApprovalMode = when {
    this == ToolPermissionPolicy.preset(this,"ALL") -> ApprovalMode.AUTOPILOT
    this == ToolPermissionPolicy.preset(this,"ASK") -> ApprovalMode.ASK
    this == ToolPermissionPolicy.preset(this,"STANDARD") -> ApprovalMode.STANDARD
    else -> ApprovalMode.CUSTOM
}

private fun parseToolList(text: String): List<String> = text.split(",").map { it.trim() }.filter { it.isNotBlank() }

@Composable
internal fun AgentPermissionsSettingsPane(vm: MainViewModel) {
    val a by vm.agentSettings.collectAsState()
    val save = stringResource(R.string.action_save)
    fun put(next: AgentSettings) = vm.saveAgentSettings(next)

    com.forgemind.app.ui.components.SettingsDisclosureCard(title = stringResource(R.string.settings_perm_preset_title)) {
        ForgeSegmented(
            options = listOf(
                ApprovalMode.ASK to stringResource(R.string.settings_perm_preset_ask),
                ApprovalMode.STANDARD to stringResource(R.string.settings_perm_preset_standard),
                ApprovalMode.AUTOPILOT to stringResource(R.string.settings_perm_preset_autopilot)
            ),
            selected = a.approvalMode(),
            onSelect = { vm.applyPermissionPreset(when(it) { ApprovalMode.ASK -> "ASK"; ApprovalMode.STANDARD -> "STANDARD"; else -> "ALL" }) }
        )
        ForgeFilledButton(text = stringResource(R.string.permissions_allow_all),
            onClick = { vm.applyPermissionPreset("ALL") }, modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.permissions_groups_explanation), fontSize = ForgeType.Meta, color = ForgeColors.TextSecondary)
        if (a.approvalMode() == ApprovalMode.CUSTOM) Text(stringResource(R.string.permissions_custom_rules),
            fontSize = ForgeType.Meta, color = ForgeColors.AccentAmber)
        var expanded by remember { mutableStateOf(false) }
        val arrow by androidx.compose.animation.core.animateFloatAsState(if (expanded) 180f else 0f, ForgeMotion.standard(), label = "arrow")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ForgeSpace.Touch)
                .clip(ForgeRadius.ShapeS)
                .clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.settings_perm_more, 8),
                fontSize = ForgeType.Body,
                color = ForgeColors.AccentText,
                modifier = Modifier.weight(1f)
            )
            Icon(FmIcons.ChevronDown, null, tint = ForgeColors.AccentText, modifier = Modifier.size(20.dp).rotate(arrow))
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(ForgeMotion.enter()) + fadeIn(ForgeMotion.enter()),
            exit = shrinkVertically(ForgeMotion.exit()) + fadeOut(ForgeMotion.exit())
        ) {
            Column {
                val browserJsAskNote = if (!a.autoApproveAll && a.autoApproveBrowser && !a.autoApproveBrowserJs) {
                    " · ${stringResource(R.string.settings_perm_browser_js_asks_note)}"
                } else ""
                ForgeSwitchRow(stringResource(R.string.settings_perm_read), (a.autoApproveAll || a.autoApproveRead) && !ToolPermissionPolicy.hasAskExceptions(a, ToolPermissionGroup.READ), "file_read, search_files, web_search, chat_read_session") { vm.applyPermissionGroup(ToolPermissionGroup.READ, it) }
                ForgeSwitchRow(stringResource(R.string.settings_perm_write), (a.autoApproveAll || a.autoApproveFileWrite) && !ToolPermissionPolicy.hasAskExceptions(a, ToolPermissionGroup.WRITE), "file_write, file_edit, file_move, archive_*") { vm.applyPermissionGroup(ToolPermissionGroup.WRITE, it) }
                ForgeSwitchRow(stringResource(R.string.settings_perm_delete), (a.autoApproveAll || a.autoApproveFileDelete) && !ToolPermissionPolicy.hasAskExceptions(a, ToolPermissionGroup.DELETE), stringResource(R.string.settings_perm_delete_sub)) { vm.applyPermissionGroup(ToolPermissionGroup.DELETE, it) }
                ForgeSwitchRow(stringResource(R.string.settings_perm_shell), (a.autoApproveAll || a.autoApproveShell) && !ToolPermissionPolicy.hasAskExceptions(a, ToolPermissionGroup.TERMINAL), stringResource(R.string.settings_perm_shell_sub)) { vm.applyPermissionGroup(ToolPermissionGroup.TERMINAL, it) }
                ForgeSwitchRow(stringResource(R.string.settings_perm_browser), (a.autoApproveAll || a.autoApproveBrowser) && !ToolPermissionPolicy.hasAskExceptions(a, ToolPermissionGroup.BROWSER), "browser_agent_*, web_*, screen_act_tag, screen_act_batch, screen_capture$browserJsAskNote") { vm.applyPermissionGroup(ToolPermissionGroup.BROWSER, it) }
                ForgeSwitchRow(stringResource(R.string.settings_perm_browser_js), (a.autoApproveAll || a.autoApproveBrowserJs) && !ToolPermissionPolicy.hasAskExceptions(a, ToolPermissionGroup.BROWSER_JS), stringResource(R.string.settings_perm_browser_js_sub)) { vm.applyPermissionGroup(ToolPermissionGroup.BROWSER_JS, it) }
                ForgeSwitchRow(stringResource(R.string.settings_perm_mcp), (a.autoApproveAll || a.autoApproveMcp) && !ToolPermissionPolicy.hasAskExceptions(a, ToolPermissionGroup.MCP), stringResource(R.string.settings_perm_mcp_sub)) { vm.applyPermissionGroup(ToolPermissionGroup.MCP, it) }
                ForgeSwitchRow(stringResource(R.string.settings_perm_chat), (a.autoApproveAll || a.autoApproveChatManage) && !ToolPermissionPolicy.hasAskExceptions(a, ToolPermissionGroup.CHAT), "chat_*, context_compact, voice_speak, preview_server, editor_*") { vm.applyPermissionGroup(ToolPermissionGroup.CHAT, it) }
            }
        }
    }

    ForgeCard {
        ForgeSwitchRow(stringResource(R.string.settings_enable_tools), a.enableTools, quickControlId = "setting:agent:enableTools") { put(a.copy(enableTools = it)) }
        HorizontalDivider(color = ForgeColors.Divider)
        ForgeSwitchRow(
            title = stringResource(R.string.settings_code_mode_tools),
            checked = a.codeModeTools,
            subtitle = stringResource(R.string.settings_code_mode_tools_sub)
        , quickControlId = "setting:agent:codeModeTools") { put(a.copy(codeModeTools = it)) }
        HorizontalDivider(color = ForgeColors.Divider)
        ForgeSwitchRow(stringResource(R.string.settings_fallback_ask), a.askBeforeModelFallback, stringResource(R.string.settings_fallback_sub), quickControlId = "setting:agent:askBeforeModelFallback") { put(a.copy(askBeforeModelFallback = it)) }
        HorizontalDivider(color = ForgeColors.Divider)
        ForgeSwitchRow(stringResource(R.string.settings_local_only_mode), a.localOnlyMode, stringResource(R.string.settings_local_only_mode_sub), quickControlId = "setting:agent:localOnlyMode") { put(a.copy(localOnlyMode = it)) }
        HorizontalDivider(color = ForgeColors.Divider)
        ForgeSwitchRow(stringResource(R.string.settings_parallel_calls), a.parallelToolCalls, quickControlId = "setting:agent:parallelToolCalls") { put(a.copy(parallelToolCalls = it)) }
        HorizontalDivider(color = ForgeColors.Divider)
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = stringResource(R.string.settings_parallel_chats_title),
                fontSize = ForgeType.Body,
                fontWeight = FontWeight.Medium,
                color = ForgeColors.TextPrimary
            )
            Text(
                text = stringResource(R.string.settings_parallel_chats_sub),
                fontSize = ForgeType.Caption,
                color = ForgeColors.TextSecondary
            )
            ForgeChoiceChips(
                options = listOf(1, 2, 3, 4, 6, 8).map { n ->
                    n to if (n == 1) stringResource(R.string.settings_parallel_chats_off) else n.toString()
                },
                selected = a.maxParallelChats.coerceIn(1, 8).let { cur ->
                    listOf(1, 2, 3, 4, 6, 8).minBy { kotlin.math.abs(it - cur) }
                },
                onSelect = { put(a.copy(maxParallelChats = it)) }
            )
        }
        HorizontalDivider(color = ForgeColors.Divider)
        ForgeSwitchRow(stringResource(R.string.settings_auto_snapshot), a.autoSnapshotBeforeEdit, quickControlId = "setting:agent:autoSnapshotBeforeEdit") { put(a.copy(autoSnapshotBeforeEdit = it)) }
    }

    com.forgemind.app.ui.components.SettingsDisclosureCard(title = stringResource(R.string.permissions_tools_title)) {
        Text(stringResource(R.string.permissions_tools_explanation), fontSize = ForgeType.Meta, color = ForgeColors.TextSecondary)
        var showTools by remember { mutableStateOf(false) }
        val tools = remember(vm) { vm.permissionTools() }
        TextButton(onClick = { showTools = !showTools }) {
            Text(stringResource(if (showTools) R.string.permissions_hide_tools else R.string.permissions_show_tools, tools.size))
        }
        if (showTools) {
            var query by remember { mutableStateOf("") }
            OutlinedTextField(query, { query = it }, label = { Text(stringResource(R.string.permissions_filter_tools)) },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            for (tool in tools.filter { query.isBlank() || it.name.contains(query, true) || it.description.contains(query, true) }) {
                HorizontalDivider(color = ForgeColors.Divider)
                Text(tool.name, fontSize = ForgeType.Body, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                Text(tool.description, fontSize = ForgeType.Meta, color = ForgeColors.TextSecondary)
                val selected = when {
                    a.blockedTools.any { it.equals(tool.name, true) } -> "ASK"
                    a.allowedTools.any { it.equals(tool.name, true) } -> "ALLOW"
                    else -> "DEFAULT"
                }
                ForgeChoiceChips(options = listOf(
                    "DEFAULT" to stringResource(R.string.permissions_choice_default),
                    "ALLOW" to stringResource(R.string.permissions_choice_allow),
                    "ASK" to stringResource(R.string.permissions_choice_ask)), selected = selected,
                    onSelect = { vm.setToolApproval(tool.name, it) })
            }
        }
    }

    com.forgemind.app.ui.components.SettingsDisclosureCard(title = stringResource(R.string.settings_agent_lists_title)) {
        ForgeTextSetting(
            label = stringResource(R.string.settings_blocklist_label),
            saved = a.blockedTools.joinToString(", "),
            onCommit = { put(a.copy(blockedTools = parseToolList(it))) },
            saveDescription = save,
            placeholder = "file_delete, run_command, browser_agent_eval_js"
        )
        ForgeTextSetting(
            label = stringResource(R.string.settings_allowlist_label),
            saved = a.allowedTools.joinToString(", "),
            onCommit = { put(a.copy(allowedTools = parseToolList(it))) },
            saveDescription = save,
            placeholder = "file_read, chat_read_session, codemode_execute"
        )
    }

    com.forgemind.app.ui.components.SettingsDisclosureCard(title = stringResource(R.string.agent_team_settings_title)) {
        Text(stringResource(R.string.agent_team_settings_description), fontSize = ForgeType.Meta, color = ForgeColors.TextSecondary)
        ForgeTextSetting(label = stringResource(R.string.agent_team_max_jobs), saved = a.teamMaxJobsPerRun.toString(),
            onCommit = { put(a.copy(teamMaxJobsPerRun = (it.toIntOrNull() ?: 8).coerceIn(1,16))) }, saveDescription = save, numeric = true)
        ForgeTextSetting(label = stringResource(R.string.agent_team_parallelism), saved = a.teamParallelism.toString(),
            onCommit = { put(a.copy(teamParallelism = (it.toIntOrNull() ?: 2).coerceIn(1,4))) }, saveDescription = save, numeric = true)
        ForgeTextSetting(label = stringResource(R.string.agent_team_timeout), saved = a.teamTimeoutSeconds.toString(),
            onCommit = { put(a.copy(teamTimeoutSeconds = (it.toIntOrNull() ?: 180).coerceIn(5,600))) }, saveDescription = save, numeric = true)
        ForgeTextSetting(label=stringResource(R.string.agent_team_model_budget),saved=a.teamMaxModelTurnsPerRun.toString(),
            onCommit={put(a.copy(teamMaxModelTurnsPerRun=(it.toIntOrNull() ?: 40).coerceIn(1,400)))},saveDescription=save,numeric=true)
        ForgeTextSetting(label=stringResource(R.string.agent_team_tool_budget),saved=a.teamMaxToolCallsPerRun.toString(),
            onCommit={put(a.copy(teamMaxToolCallsPerRun=(it.toIntOrNull() ?: 60).coerceIn(1,1000)))},saveDescription=save,numeric=true)
    }

    com.forgemind.app.ui.components.SettingsDisclosureCard(title = stringResource(R.string.settings_agent_limits_title)) {
        ForgeTextSetting(
            label = stringResource(R.string.settings_max_turns),
            saved = a.maxTurns.toString(),
            onCommit = { put(a.copy(maxTurns = (it.toIntOrNull() ?: 100).coerceIn(1, 500))) },
            saveDescription = save,
            numeric = true
        )
        ForgeTextSetting(
            label = stringResource(R.string.settings_reflection_interval),
            saved = a.thinkEveryToolCalls.toString(),
            onCommit = { put(a.copy(thinkEveryToolCalls = (it.toIntOrNull() ?: 25).coerceIn(0, 200))) },
            saveDescription = save,
            numeric = true
        )
    }
}

@Composable
internal fun AgentContextSettingsPane(vm: MainViewModel) {
    val a by vm.agentSettings.collectAsState()
    val providers by vm.providerConfigs.collectAsState()
    val save = stringResource(R.string.action_save)

    ForgeCard {
        ForgeSwitchRow(
            title = stringResource(R.string.settings_preserve_full_history),
            checked = a.preserveFullHistoryPrefix,
            subtitle = stringResource(R.string.settings_preserve_full_history_sub)
        , quickControlId = "setting:agent:preserveFullHistoryPrefix") { enabled ->
            vm.saveAgentSettings(
                a.copy(
                    preserveFullHistoryPrefix = enabled,
                    collapseOldToolResults = if (enabled) false else a.collapseOldToolResults
                )
            )
        }
        HorizontalDivider(color = ForgeColors.Divider)
        ForgeSwitchRow(stringResource(R.string.settings_auto_compact), a.autoCompactContext, quickControlId = "setting:agent:autoCompactContext") {
            vm.saveAgentSettings(a.copy(autoCompactContext = it))
        }
        if (a.autoCompactContext) {
            ForgeTextSetting(
                label = stringResource(R.string.settings_compact_threshold),
                saved = a.compactThresholdPercent.toString(),
                onCommit = { vm.saveAgentSettings(a.copy(compactThresholdPercent = (it.toIntOrNull() ?: 78).coerceIn(40, 95))) },
                saveDescription = save,
                numeric = true
            )
        }
    }
    // Sliders and fields of the policy change continuously; they are saved after a short pause.
    var policy by remember(a) { mutableStateOf(a) }
    LaunchedEffect(policy) {
        if (policy != a) {
            delay(450)
            vm.saveAgentSettings(policy)
        }
    }
    ForgeCard {
        ContextPolicySettings(policy, providers) { policy = it }
    }
    ChatArchiveAndFolderContextSection(vm)
}

@Composable
internal fun ChatArchiveAndFolderContextSection(vm: MainViewModel) {
    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.settings_section_chat_history), initiallyExpanded = false) {

    val cfg by vm.chatArchiveSettings.collectAsState()
    val save = stringResource(R.string.action_save)

    // Card 1: Strictly separate archiving policy for UNFILED chats (outside folders)
    ForgeCard {
        Text(
            text = stringResource(R.string.archive_settings_unfiled_title),
            fontSize = ForgeType.Title,
            fontWeight = FontWeight.SemiBold,
            color = ForgeColors.TextPrimary
        )
        Text(
            text = stringResource(R.string.archive_settings_unfiled_sub),
            fontSize = ForgeType.Caption,
            color = ForgeColors.TextSecondary
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (days in listOf(0, 14, 30, 60, 90)) {
                FilterChip(
                    selected = cfg.unfiledAutoArchiveDays == days,
                    onClick = { vm.saveChatArchiveSettings(cfg.copy(unfiledAutoArchiveDays = days)) },
                    label = {
                        Text(
                            if (days == 0) stringResource(R.string.archive_preset_off)
                            else stringResource(R.string.archive_preset_days_fmt, days),
                            fontSize = ForgeType.Caption
                        )
                    }
                )
            }
        }
        ForgeTextSetting(
            label = stringResource(R.string.folder_archive_days_label),
            saved = cfg.unfiledAutoArchiveDays.toString(),
            onCommit = { vm.saveChatArchiveSettings(cfg.copy(unfiledAutoArchiveDays = (it.toIntOrNull() ?: 0).coerceIn(0, 3650))) },
            saveDescription = save,
            numeric = true
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (keep in listOf(0, 15, 30, 50)) {
                FilterChip(
                    selected = cfg.unfiledKeepActiveCount == keep,
                    onClick = { vm.saveChatArchiveSettings(cfg.copy(unfiledKeepActiveCount = keep)) },
                    label = {
                        Text(
                            if (keep == 0) stringResource(R.string.archive_preset_unlimited) else keep.toString(),
                            fontSize = ForgeType.Caption
                        )
                    }
                )
            }
        }
        ForgeTextSetting(
            label = stringResource(R.string.folder_archive_keep_active_label),
            saved = cfg.unfiledKeepActiveCount.toString(),
            onCommit = { vm.saveChatArchiveSettings(cfg.copy(unfiledKeepActiveCount = (it.toIntOrNull() ?: 0).coerceIn(0, 500))) },
            saveDescription = save,
            numeric = true
        )
    }

    // Card 2: Strictly separate default archiving & shared-context policy for FOLDERS
    ForgeCard {
        Text(
            text = stringResource(R.string.archive_settings_folders_title),
            fontSize = ForgeType.Title,
            fontWeight = FontWeight.SemiBold,
            color = ForgeColors.TextPrimary
        )
        Text(
            text = stringResource(R.string.archive_settings_folders_sub),
            fontSize = ForgeType.Caption,
            color = ForgeColors.TextSecondary
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (days in listOf(0, 14, 30, 60, 90)) {
                FilterChip(
                    selected = cfg.folderDefaultAutoArchiveDays == days,
                    onClick = { vm.saveChatArchiveSettings(cfg.copy(folderDefaultAutoArchiveDays = days)) },
                    label = {
                        Text(
                            if (days == 0) stringResource(R.string.archive_preset_off)
                            else stringResource(R.string.archive_preset_days_fmt, days),
                            fontSize = ForgeType.Caption
                        )
                    }
                )
            }
        }
        ForgeTextSetting(
            label = stringResource(R.string.folder_archive_days_label),
            saved = cfg.folderDefaultAutoArchiveDays.toString(),
            onCommit = { vm.saveChatArchiveSettings(cfg.copy(folderDefaultAutoArchiveDays = (it.toIntOrNull() ?: 0).coerceIn(0, 3650))) },
            saveDescription = save,
            numeric = true
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (keep in listOf(0, 5, 10, 20)) {
                FilterChip(
                    selected = cfg.folderDefaultKeepActiveCount == keep,
                    onClick = { vm.saveChatArchiveSettings(cfg.copy(folderDefaultKeepActiveCount = keep)) },
                    label = {
                        Text(
                            if (keep == 0) stringResource(R.string.archive_preset_unlimited) else keep.toString(),
                            fontSize = ForgeType.Caption
                        )
                    }
                )
            }
        }
        ForgeTextSetting(
            label = stringResource(R.string.folder_archive_keep_active_label),
            saved = cfg.folderDefaultKeepActiveCount.toString(),
            onCommit = { vm.saveChatArchiveSettings(cfg.copy(folderDefaultKeepActiveCount = (it.toIntOrNull() ?: 0).coerceIn(0, 500))) },
            saveDescription = save,
            numeric = true
        )
        HorizontalDivider(color = ForgeColors.Divider)
        ForgeSwitchRow(
            title = stringResource(R.string.folder_shared_context_toggle),
            checked = cfg.folderSharedContextDefault,
            subtitle = stringResource(R.string.folder_shared_context_sub)
        ) { vm.saveChatArchiveSettings(cfg.copy(folderSharedContextDefault = it)) }
        HorizontalDivider(color = ForgeColors.Divider)
        ForgeSwitchRow(
            title = stringResource(R.string.folder_show_archive_inline_toggle),
            checked = cfg.folderShowArchiveInlineDefault
        ) { vm.saveChatArchiveSettings(cfg.copy(folderShowArchiveInlineDefault = it)) }
        HorizontalDivider(color = ForgeColors.Divider)
        ForgeSwitchRow(
            title = stringResource(R.string.folder_include_subfolders_toggle),
            checked = cfg.folderIncludeSubfoldersDefault
        ) { vm.saveChatArchiveSettings(cfg.copy(folderIncludeSubfoldersDefault = it)) }
        HorizontalDivider(color = ForgeColors.Divider)
        OutlinedButton(
            onClick = { vm.runAutoArchiveSweep(manual = true) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.archive_apply_now_btn))
        }
    }

    }
}

@Composable
internal fun AgentPromptSettingsPane(vm: MainViewModel) {
    val a by vm.agentSettings.collectAsState()
    ForgeCard {
        Text(stringResource(R.string.settings_row_agent_prompt_sub), fontSize = ForgeType.Meta, color = ForgeColors.TextSecondary)
        ForgeTextSetting(
            label = stringResource(R.string.settings_global_sys_prompt),
            saved = a.globalSystemPrompt,
            importInstructionFile = true,
            onCommit = { vm.saveAgentSettings(a.copy(globalSystemPrompt = it)) },
            saveDescription = stringResource(R.string.action_save),
            minLines = 6
        )
    }
}

@Composable
internal fun ChatReadingSettingsPane(vm: MainViewModel) {
    val a by vm.agentSettings.collectAsState()
    ForgeCard {
        ForgeSwitchRow(stringResource(R.string.settings_reading_autofollow), a.chatAutoFollow, quickControlId = "setting:agent:chatAutoFollow") {
            vm.saveAgentSettings(a.copy(chatAutoFollow = it))
        }
        HorizontalDivider(color = ForgeColors.Divider)
        ForgeSwitchRow(stringResource(R.string.settings_reading_pin_start), a.chatPinAnswerStart, quickControlId = "setting:agent:chatPinAnswerStart") {
            vm.saveAgentSettings(a.copy(chatPinAnswerStart = it))
        }
    }
}
