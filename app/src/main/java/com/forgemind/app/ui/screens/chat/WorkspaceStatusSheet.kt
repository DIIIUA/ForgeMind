package com.forgemind.app.ui.screens.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.forgemind.app.BuildConfig
import com.forgemind.app.R
import com.forgemind.app.accessibility.ForgeAccessibilityService
import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.data.history.ChatSessionLineage
import com.forgemind.app.data.model.DefaultChatTitles
import com.forgemind.app.ui.AppSection
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.ChatSlashCommand
import com.forgemind.app.ui.components.ChatWorkMode
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeType
import com.forgemind.app.ui.theme.MonoFont

/** Compact header strip showing branch origin, child branches, internal forks, or archive status. */
@Composable
fun ChatHeaderLineageStrip(
    session: ChatSessionEntity?,
    lineage: ChatSessionLineage?,
    allSessions: List<ChatSessionEntity>,
    onOpenSession: (String) -> Unit,
    onMergeBranch: (String) -> Unit,
    onUnarchive: (String) -> Unit
) {
    if (session == null) return
    val fallbackTitle = stringResource(R.string.floating_new_chat)
    fun titleOf(s: ChatSessionEntity): String =
        if (DefaultChatTitles.isDefault(s.title, fallbackTitle)) fallbackTitle else s.title

    val parentSession = remember(allSessions, lineage?.parentSessionId) {
        lineage?.parentSessionId?.let { pid -> allSessions.firstOrNull { it.id == pid } }
    }
    val childSessions = remember(allSessions, lineage?.childSessionIds) {
        val byId = allSessions.associateBy { it.id }
        lineage?.childSessionIds.orEmpty().mapNotNull { byId[it] }
    }
    val hasOrigin = parentSession != null || !lineage?.parentTitleFallback.isNullOrBlank()
    val hasChildren = childSessions.isNotEmpty()
    val hasForks = (lineage?.internalForkCount ?: 0) > 0
    val isArchived = session.isArchived

    if (!hasOrigin && !hasChildren && !hasForks && !isArchived) return

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(ForgeColors.SurfaceDark)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (isArchived) {
            LineageMiniPill(
                text = stringResource(R.string.chat_lineage_archived_banner),
                tint = ForgeColors.AccentAmber,
                icon = FmIcons.Archive
            )
            LineageMiniPill(
                text = stringResource(R.string.chat_lineage_restore_btn),
                tint = ForgeColors.AccentEmerald,
                icon = FmIcons.Unarchive,
                onClick = { onUnarchive(session.id) }
            )
        }
        if (hasOrigin) {
            val originTitle = parentSession?.let(::titleOf) ?: lineage?.parentTitleFallback.orEmpty()
            LineageMiniPill(
                text = stringResource(R.string.chat_lineage_from_fmt, originTitle.take(24)),
                tint = Color(0xFFA78BFA),
                icon = FmIcons.Back,
                onClick = parentSession?.let { p -> { onOpenSession(p.id) } }
            )
            if (lineage?.mergedIntoSessionId != null) {
                LineageMiniPill(
                    text = stringResource(R.string.chat_lineage_merged_badge),
                    tint = ForgeColors.AccentEmerald,
                    icon = FmIcons.CheckCircle,
                    onClick = { onOpenSession(lineage.mergedIntoSessionId) }
                )
            } else {
                LineageMiniPill(
                    text = stringResource(R.string.chat_lineage_merge_back),
                    tint = ForgeColors.AccentBlue,
                    icon = FmIcons.Layers,
                    onClick = { onMergeBranch(session.id) }
                )
            }
        }
        if (hasChildren) {
            LineageMiniPill(
                text = stringResource(R.string.chat_lineage_branches_fmt, childSessions.size),
                tint = ForgeColors.AccentBlue,
                icon = FmIcons.Layers
            )
            childSessions.take(3).forEach { child ->
                LineageMiniPill(
                    text = "↳ ${titleOf(child).take(18)}",
                    tint = ForgeColors.TextSecondary,
                    onClick = { onOpenSession(child.id) }
                )
            }
        }
        if (hasForks) {
            LineageMiniPill(
                text = stringResource(R.string.chat_lineage_internal_forks_fmt, lineage?.internalForkCount ?: 0),
                tint = ForgeColors.AccentAmber,
                onClick = { onMergeBranch(session.id) }
            )
        }
    }
}

@Composable
private fun LineageMiniPill(
    text: String,
    tint: Color,
    icon: ImageVector? = null,
    onClick: (() -> Unit)? = null
) {
    Surface(
        color = tint.copy(alpha = 0.14f),
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(1.dp, tint.copy(alpha = 0.35f)),
        modifier = if (onClick != null) Modifier.clip(ForgeRadius.ShapeM).clickable(onClick = onClick) else Modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(13.dp))
            }
            Text(
                text = text,
                fontSize = ForgeType.Caption,
                fontWeight = FontWeight.Medium,
                color = tint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Floating slash-command palette directly above the chat composer when typing `/`. */
@Composable
fun SlashCommandPaletteBar(
    commands: List<ChatSlashCommand>,
    onSelect: (ChatSlashCommand) -> Unit
) {
    if (commands.isEmpty()) return
    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(1.dp, ForgeColors.BorderHighlight),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Column(modifier = Modifier.padding(vertical = 4.dp)) {
            commands.take(6).forEachIndexed { idx, cmd ->
                if (idx > 0) HorizontalDivider(color = ForgeColors.Divider)
                val descRes = when (cmd.titleResKey) {
                    "status" -> R.string.slash_status_desc
                    "continue" -> R.string.slash_continue_desc
                    "capabilities" -> R.string.slash_capabilities_desc
                    "browser" -> R.string.slash_browser_desc
                    "files" -> R.string.slash_files_desc
                    "terminal" -> R.string.slash_terminal_desc
                    "term_direct" -> R.string.slash_term_direct_desc
                    "screen" -> R.string.slash_screen_desc
                    "memory" -> R.string.slash_memory_desc
                    "plan" -> R.string.slash_plan_desc
                    "export" -> R.string.slash_export_desc
                    else -> R.string.slash_capabilities_desc
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(cmd) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = cmd.command,
                        fontFamily = MonoFont,
                        fontSize = ForgeType.Meta,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.AccentBlue
                    )
                    Text(
                        text = stringResource(descRes),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

/** Play-safe prompt-lens Work Modes selector shown on empty chat welcome screen. */
@Composable
fun WorkModeSelectorRow(
    selected: ChatWorkMode,
    onSelect: (ChatWorkMode) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                ChatWorkMode.DEFAULT to R.string.work_mode_default,
                ChatWorkMode.RESEARCH to R.string.work_mode_research,
                ChatWorkMode.CODER to R.string.work_mode_coder,
                ChatWorkMode.AUTOMATION to R.string.work_mode_automation,
                ChatWorkMode.PURE_CHAT to R.string.work_mode_pure_chat
            ).forEach { (mode, labelRes) ->
                FilterChip(
                    selected = selected == mode,
                    onClick = { onSelect(mode) },
                    label = { Text(stringResource(labelRes), fontSize = ForgeType.Caption) }
                )
            }
        }
        Text(
            text = stringResource(R.string.work_mode_picker_hint),
            fontSize = ForgeType.Caption,
            color = ForgeColors.TextTertiary
        )
    }
}

/** Live Workspace Status Dashboard embedded inside the Connections sheet and opened via `/status`. */
@Composable
fun WorkspaceLiveStatusSection(
    vm: MainViewModel,
    onOpenSettingsTab: (String) -> Unit,
    onOpenSchedules: () -> Unit,
    onDismissSheet: () -> Unit
) {
    val activeSessions by vm.activeSessions.collectAsState()
    val archivedSessionsCount by vm.archivedSessionsCount.collectAsState()
    val folders by vm.folders.collectAsState()
    val agentBrowserTabs by vm.agentBrowserTabs.collectAsState()
    val agentBrowserTurbo by vm.agentBrowserTurbo.collectAsState()
    val terminalTabs by vm.terminalTabs.collectAsState()
    val editorTabs by vm.editorTabs.collectAsState()
    val mcpServers by vm.mcpServers.collectAsState()
    val localAiState by vm.localAiState.collectAsState()
    val schedules by vm.scheduledPrompts.collectAsState()
    val snapshots by vm.currentSnapshots.collectAsState()
    val a11yConnected by ForgeAccessibilityService.isConnected.collectAsState()

    val installedLocalModels = remember(localAiState.entries) { localAiState.entries.count { it.installed } }
    val enabledMcp = remember(mcpServers) { mcpServers.count { it.enabled } }
    val totalMcpTools = remember(mcpServers) {
        mcpServers.filter { it.enabled }.sumOf { vm.decodeMcpTools(it.cachedToolsJson).size }
    }
    val activeSchedules = remember(schedules) { schedules.count { it.enabled } }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = stringResource(R.string.workspace_dock_title),
            fontSize = ForgeType.Caption,
            fontWeight = FontWeight.SemiBold,
            color = ForgeColors.TextSecondary
        )
        WorkspaceMetricRow(
            icon = FmIcons.Chat,
            tint = ForgeColors.AccentBlue,
            label = stringResource(R.string.drawer_title),
            value = stringResource(R.string.workspace_dock_chats_fmt, activeSessions.size, folders.size, archivedSessionsCount),
            onClick = null
        )
        WorkspaceMetricRow(
            icon = FmIcons.Browser,
            tint = ForgeColors.AccentCyan,
            label = stringResource(R.string.nav_browser),
            value = stringResource(R.string.workspace_dock_browser_fmt, agentBrowserTabs.size, if (agentBrowserTurbo) "ON" else "OFF"),
            onClick = { onDismissSheet(); vm.selectSection(AppSection.PREVIEW) }
        )
        WorkspaceMetricRow(
            icon = FmIcons.Terminal,
            tint = ForgeColors.AccentAmber,
            label = stringResource(R.string.nav_terminal),
            value = stringResource(R.string.workspace_dock_terminal_fmt, terminalTabs.size),
            onClick = { onDismissSheet(); vm.selectSection(AppSection.TERMINAL) }
        )
        WorkspaceMetricRow(
            icon = FmIcons.Files,
            tint = ForgeColors.AccentBlue,
            label = stringResource(R.string.nav_files),
            value = stringResource(R.string.workspace_dock_editor_fmt, editorTabs.size),
            onClick = { onDismissSheet(); vm.selectSection(AppSection.FILES) }
        )
        WorkspaceMetricRow(
            icon = FmIcons.AiSpark,
            tint = if (installedLocalModels > 0) ForgeColors.AccentEmerald else ForgeColors.TextTertiary,
            label = stringResource(R.string.task_journal_cat_local_ai),
            value = if (installedLocalModels > 0) {
                stringResource(R.string.workspace_dock_local_ai_ready_fmt, installedLocalModels)
            } else {
                stringResource(R.string.workspace_dock_local_ai_empty)
            },
            onClick = { onDismissSheet(); onOpenSettingsTab("LOCAL_AI") }
        )
        WorkspaceMetricRow(
            icon = FmIcons.Mcp,
            tint = if (enabledMcp > 0) ForgeColors.AccentEmerald else ForgeColors.TextTertiary,
            label = "MCP",
            value = stringResource(R.string.workspace_dock_mcp_fmt, enabledMcp, mcpServers.size, totalMcpTools),
            onClick = { onDismissSheet(); onOpenSettingsTab("MCP") }
        )
        if (!BuildConfig.PLAY_STORE_BUILD || a11yConnected) {
            WorkspaceMetricRow(
                icon = FmIcons.ScreenControl,
                tint = if (a11yConnected) ForgeColors.AccentEmerald else ForgeColors.TextTertiary,
                label = "Accessibility",
                value = stringResource(if (a11yConnected) R.string.workspace_dock_a11y_on else R.string.workspace_dock_a11y_off),
                onClick = { onDismissSheet(); onOpenSettingsTab("AGENT") }
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                color = ForgeColors.SurfaceCard,
                shape = ForgeRadius.ShapeS,
                modifier = Modifier
                    .weight(1f)
                    .clip(ForgeRadius.ShapeS)
                    .clickable { onDismissSheet(); onOpenSchedules() }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(FmIcons.Clock, null, tint = ForgeColors.AccentAmber, modifier = Modifier.size(15.dp))
                    Text(
                        text = stringResource(R.string.workspace_dock_schedules_fmt, activeSchedules),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Surface(
                color = ForgeColors.SurfaceCard,
                shape = ForgeRadius.ShapeS,
                modifier = Modifier.weight(1f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(FmIcons.Restore, null, tint = ForgeColors.AccentBlue, modifier = Modifier.size(15.dp))
                    Text(
                        text = stringResource(R.string.workspace_dock_snapshots_fmt, snapshots.size),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkspaceMetricRow(
    icon: ImageVector,
    tint: Color,
    label: String,
    value: String,
    onClick: (() -> Unit)?
) {
    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeS,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clip(ForgeRadius.ShapeS).clickable(onClick = onClick) else Modifier)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
            Text(
                text = label,
                fontSize = ForgeType.Caption,
                fontWeight = FontWeight.Medium,
                color = ForgeColors.TextSecondary
            )
            Text(
                text = value,
                fontSize = ForgeType.Caption,
                color = ForgeColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (onClick != null) {
                Icon(FmIcons.ChevronRight, contentDescription = null, tint = ForgeColors.TextTertiary, modifier = Modifier.size(15.dp))
            }
        }
    }
}
