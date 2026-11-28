package com.forgemind.app.ui.screens.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import com.forgemind.app.R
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

    ForgeCard(title = stringResource(R.string.settings_tab_web_search)) {
        // Five engines: wrapping chips keep every name whole.
        ForgeChoiceChips(
            options = SearchEngineType.entries.map { it to it.localizedLabel(context) },
            selected = saved.primaryEngine,
            onSelect = { vm.saveSearchSettings(saved.copy(primaryEngine = it)) }
        )
        when (saved.primaryEngine) {
            SearchEngineType.TAVILY -> ForgeTextSetting("Tavily API Key", saved.tavilyApiKey, { vm.saveSearchSettings(saved.copy(tavilyApiKey = it)) }, save)
            SearchEngineType.BRAVE -> ForgeTextSetting("Brave Search API Key", saved.braveApiKey, { vm.saveSearchSettings(saved.copy(braveApiKey = it)) }, save)
            SearchEngineType.GOOGLE_CSE -> {
                ForgeTextSetting("Google CSE API Key", saved.googleCseKey, { vm.saveSearchSettings(saved.copy(googleCseKey = it)) }, save)
                ForgeTextSetting("Search Engine ID (cx)", saved.googleCseCx, { vm.saveSearchSettings(saved.copy(googleCseCx = it)) }, save)
            }
            SearchEngineType.SEARXNG -> ForgeTextSetting("SearXNG Base URL", saved.searxngUrl, { vm.saveSearchSettings(saved.copy(searxngUrl = it)) }, save)
            SearchEngineType.DUCKDUCKGO -> Text(stringResource(R.string.settings_ddg_note), fontSize = ForgeType.Meta, color = ForgeColors.TextSecondary)
        }
    }
    ForgeCard {
        ForgeSwitchRow(stringResource(R.string.settings_headless_js), saved.enableJsScrape) {
            vm.saveSearchSettings(saved.copy(enableJsScrape = it))
        }
    }
}

@Composable
internal fun ScreenControlSettingsPane(vm: MainViewModel) {
    val context = LocalContext.current
    val connected by com.forgemind.app.accessibility.ForgeAccessibilityService.isConnected.collectAsState()
    var showDisclosure by remember { mutableStateOf(false) }
    if (showDisclosure) {
        com.forgemind.app.ui.components.AccessibilityDisclosureDialog(
            onAccept = {
                showDisclosure = false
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
            ForgeBadge(
                text = if (connected) stringResource(R.string.a11y_status_active) else stringResource(R.string.a11y_status_off),
                color = if (connected) ForgeColors.AccentEmerald else ForgeColors.AccentAmber
            )
        }
        Text(stringResource(R.string.a11y_card_desc), fontSize = ForgeType.Meta, color = ForgeColors.TextSecondary)
        ForgeFilledButton(
            text = stringResource(R.string.a11y_open_settings_btn),
            onClick = {
                if (connected) com.forgemind.app.accessibility.ForgeAccessibilityService.openAccessibilitySettings(context)
                else showDisclosure = true
            },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

private enum class ApprovalMode { ASK, STANDARD, AUTOPILOT }

private fun AgentSettings.approvalMode(): ApprovalMode = when {
    autoApproveAll -> ApprovalMode.AUTOPILOT
    autoApproveSafe -> ApprovalMode.STANDARD
    else -> ApprovalMode.ASK
}

/** Same field sets as the former page, so the three modes keep their meaning. */
private fun AgentSettings.withApprovalMode(mode: ApprovalMode): AgentSettings = when (mode) {
    ApprovalMode.ASK -> copy(
        autoApproveAll = false, autoApproveSafe = false, autoApproveRead = false, autoApproveFileWrite = false,
        autoApproveFileDelete = false, autoApproveShell = false, autoApproveBrowser = false,
        autoApproveBrowserJs = false, autoApproveMcp = false, autoApproveChatManage = false
    )
    ApprovalMode.STANDARD -> copy(
        autoApproveAll = false, autoApproveSafe = true, autoApproveRead = true, autoApproveFileWrite = true,
        autoApproveFileDelete = false, autoApproveShell = false, autoApproveBrowser = true,
        autoApproveBrowserJs = false, autoApproveMcp = false, autoApproveChatManage = true
    )
    ApprovalMode.AUTOPILOT -> copy(autoApproveAll = true, autoApproveSafe = true)
}

private fun parseToolList(text: String): List<String> = text.split(",").map { it.trim() }.filter { it.isNotBlank() }

@Composable
internal fun AgentPermissionsSettingsPane(vm: MainViewModel) {
    val a by vm.agentSettings.collectAsState()
    val save = stringResource(R.string.action_save)
    fun put(next: AgentSettings) = vm.saveAgentSettings(next)

    ForgeCard(title = stringResource(R.string.settings_perm_preset_title)) {
        ForgeSegmented(
            options = listOf(
                ApprovalMode.ASK to stringResource(R.string.settings_perm_preset_ask),
                ApprovalMode.STANDARD to stringResource(R.string.settings_perm_preset_standard),
                ApprovalMode.AUTOPILOT to stringResource(R.string.settings_perm_preset_autopilot)
            ),
            selected = a.approvalMode(),
            onSelect = { put(a.withApprovalMode(it)) }
        )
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
                stringResource(R.string.settings_perm_more, 10),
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
                ForgeSwitchRow(stringResource(R.string.settings_auto_safe), a.autoApproveSafe, stringResource(R.string.settings_auto_safe_sub)) { put(a.copy(autoApproveSafe = it)) }
                ForgeSwitchRow(stringResource(R.string.settings_auto_all), a.autoApproveAll, stringResource(R.string.settings_auto_all_sub)) { put(a.copy(autoApproveAll = it)) }
                ForgeSwitchRow(stringResource(R.string.settings_perm_read), a.autoApproveRead, "file_read, search_files, web_search, git_status, env_info") { put(a.copy(autoApproveRead = it)) }
                ForgeSwitchRow(stringResource(R.string.settings_perm_write), a.autoApproveFileWrite, "file_write, file_edit, file_move, archive_*") { put(a.copy(autoApproveFileWrite = it)) }
                ForgeSwitchRow(stringResource(R.string.settings_perm_delete), a.autoApproveFileDelete, stringResource(R.string.settings_perm_delete_sub)) { put(a.copy(autoApproveFileDelete = it)) }
                ForgeSwitchRow(stringResource(R.string.settings_perm_shell), a.autoApproveShell, stringResource(R.string.settings_perm_shell_sub)) { put(a.copy(autoApproveShell = it)) }
                ForgeSwitchRow(stringResource(R.string.settings_perm_browser), a.autoApproveBrowser, "browser_agent_navigate, click, type, screenshot") { put(a.copy(autoApproveBrowser = it)) }
                ForgeSwitchRow(stringResource(R.string.settings_perm_browser_js), a.autoApproveBrowserJs, stringResource(R.string.settings_perm_browser_js_sub)) { put(a.copy(autoApproveBrowserJs = it)) }
                ForgeSwitchRow(stringResource(R.string.settings_perm_mcp), a.autoApproveMcp, stringResource(R.string.settings_perm_mcp_sub)) { put(a.copy(autoApproveMcp = it)) }
                ForgeSwitchRow(stringResource(R.string.settings_perm_chat), a.autoApproveChatManage, "chat_manage, export, voice_speak, preview_server") { put(a.copy(autoApproveChatManage = it)) }
            }
        }
    }

    ForgeCard {
        ForgeSwitchRow(stringResource(R.string.settings_enable_tools), a.enableTools) { put(a.copy(enableTools = it)) }
        HorizontalDivider(color = ForgeColors.Divider)
        ForgeSwitchRow(
            title = stringResource(R.string.settings_code_mode_tools),
            checked = a.codeModeTools,
            subtitle = stringResource(R.string.settings_code_mode_tools_sub)
        ) { put(a.copy(codeModeTools = it)) }
        HorizontalDivider(color = ForgeColors.Divider)
        ForgeSwitchRow(stringResource(R.string.settings_fallback_ask), a.askBeforeModelFallback, stringResource(R.string.settings_fallback_sub)) { put(a.copy(askBeforeModelFallback = it)) }
        HorizontalDivider(color = ForgeColors.Divider)
        ForgeSwitchRow(stringResource(R.string.settings_parallel_calls), a.parallelToolCalls) { put(a.copy(parallelToolCalls = it)) }
        HorizontalDivider(color = ForgeColors.Divider)
        ForgeSwitchRow(stringResource(R.string.settings_auto_snapshot), a.autoSnapshotBeforeEdit) { put(a.copy(autoSnapshotBeforeEdit = it)) }
    }

    ForgeCard(title = stringResource(R.string.settings_agent_lists_title)) {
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
            placeholder = "git_status, file_info, env_info"
        )
    }

    ForgeCard(title = stringResource(R.string.settings_agent_limits_title)) {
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
        ) { enabled ->
            vm.saveAgentSettings(
                a.copy(
                    preserveFullHistoryPrefix = enabled,
                    collapseOldToolResults = if (enabled) false else a.collapseOldToolResults
                )
            )
        }
        HorizontalDivider(color = ForgeColors.Divider)
        ForgeSwitchRow(stringResource(R.string.settings_auto_compact), a.autoCompactContext) {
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
}

@Composable
internal fun AgentPromptSettingsPane(vm: MainViewModel) {
    val a by vm.agentSettings.collectAsState()
    ForgeCard {
        Text(stringResource(R.string.settings_row_agent_prompt_sub), fontSize = ForgeType.Meta, color = ForgeColors.TextSecondary)
        ForgeTextSetting(
            label = stringResource(R.string.settings_global_sys_prompt),
            saved = a.globalSystemPrompt,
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
        ForgeSwitchRow(stringResource(R.string.settings_reading_autofollow), a.chatAutoFollow) {
            vm.saveAgentSettings(a.copy(chatAutoFollow = it))
        }
        HorizontalDivider(color = ForgeColors.Divider)
        ForgeSwitchRow(stringResource(R.string.settings_reading_pin_start), a.chatPinAnswerStart) {
            vm.saveAgentSettings(a.copy(chatPinAnswerStart = it))
        }
    }
}
