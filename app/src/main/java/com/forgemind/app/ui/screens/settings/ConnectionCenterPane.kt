package com.forgemind.app.ui.screens.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.forgemind.app.R
import com.forgemind.app.setup.BuiltInConnectionShortcuts
import com.forgemind.app.setup.ConnectionNodeDiagnostic
import com.forgemind.app.setup.ConnectionNodeStatus
import com.forgemind.app.setup.ConnectionShortcut
import com.forgemind.app.setup.ConnectionTarget
import com.forgemind.app.setup.ShortcutRunState
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.ForgeBadge
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.ForgeSpace
import com.forgemind.app.ui.theme.ForgeMindTheme
import com.forgemind.app.ui.theme.ForgeType

@StringRes
internal fun ConnectionTarget.labelRes(): Int = when (this) {
    ConnectionTarget.PERMISSIONS_ADB_RECOVERY -> R.string.conn_target_adb_recovery
    ConnectionTarget.TERMUX_HELPER -> R.string.conn_target_termux
    ConnectionTarget.SSH_PROFILES -> R.string.conn_target_ssh
    ConnectionTarget.MCP_HOST -> R.string.conn_target_mcp_host
    ConnectionTarget.MCP_CLIENTS -> R.string.conn_target_mcp_clients
    ConnectionTarget.SAF_STORAGE -> R.string.conn_target_saf
    ConnectionTarget.OVERLAY_EDGE -> R.string.conn_target_overlay_edge
    ConnectionTarget.SCREEN_ACCESSIBILITY -> R.string.conn_target_a11y
}

@Composable
internal fun ConnectionShortcut.displayTitle(): String = when (id) {
    BuiltInConnectionShortcuts.ID_ALL_STACK -> stringResource(R.string.conn_shortcut_all)
    BuiltInConnectionShortcuts.ID_CODING_TERMUX -> stringResource(R.string.conn_shortcut_coding)
    BuiltInConnectionShortcuts.ID_REMOTE_SERVER -> stringResource(R.string.conn_shortcut_server)
    BuiltInConnectionShortcuts.ID_SCREEN_EDGE -> stringResource(R.string.conn_shortcut_screen)
    BuiltInConnectionShortcuts.ID_AFTER_REBOOT -> stringResource(R.string.conn_shortcut_reboot)
    else -> title
}

@Composable
internal fun QuickReconnectHeroCard(
    vm: MainViewModel,
    onOpenDetails: () -> Unit
) {
    val runState by vm.shortcutRunState.collectAsState()
    val customShortcuts by vm.customConnectionShortcuts.collectAsState()
    val resume = resumeRevision()

    LaunchedEffect(resume) {
        vm.inspectConnectionCenter()
    }

    val quickShortcuts = remember(customShortcuts) {
        BuiltInConnectionShortcuts.ALL.filter { it.id != BuiltInConnectionShortcuts.ID_ALL_STACK } +
            customShortcuts.filter { it.pinned }
    }

    QuickReconnectHeroCardContent(
        runState = runState,
        quickShortcuts = quickShortcuts,
        onRunAll = { vm.runConnectionShortcut(BuiltInConnectionShortcuts.ID_ALL_STACK) },
        onRunShortcut = { vm.runConnectionShortcut(it.id) },
        onOpenDetails = onOpenDetails
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuickReconnectHeroCardContent(
    runState: ShortcutRunState,
    quickShortcuts: List<ConnectionShortcut>,
    onRunAll: () -> Unit,
    onRunShortcut: (ConnectionShortcut) -> Unit,
    onOpenDetails: () -> Unit
) {
    val okCount = runState.okCount
    val configured = runState.configuredCount
    val problems = runState.problemCount
    val dotColor = when {
        runState.isRunning -> ForgeColors.AccentText
        problems > 0 -> ForgeColors.AccentAmber
        okCount > 0 -> ForgeColors.AccentEmerald
        else -> ForgeColors.TextTertiary
    }

    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(
            1.dp,
            if (problems > 0) ForgeColors.AccentAmber.copy(alpha = 0.42f) else ForgeColors.BorderSubtle
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Text(
                            text = stringResource(R.string.conn_center_hero_title),
                            fontSize = ForgeType.Body,
                            fontWeight = FontWeight.SemiBold,
                            color = ForgeColors.TextPrimary
                        )
                    }
                    Text(
                        text = when {
                            runState.isRunning -> runState.activeTarget?.let {
                                stringResource(R.string.conn_center_active_target_fmt, stringResource(it.labelRes()))
                            } ?: stringResource(R.string.conn_center_reconnecting)
                            problems > 0 -> stringResource(R.string.conn_center_summary_issues_fmt, okCount, configured.coerceAtLeast(okCount + problems), problems)
                            configured > 0 -> stringResource(R.string.conn_center_summary_ok_fmt, okCount)
                            else -> stringResource(R.string.conn_center_summary_idle)
                        },
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary
                    )
                }
                Surface(
                    color = ForgeColors.SurfaceElevated,
                    shape = ForgeRadius.ShapeS,
                    border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                    modifier = Modifier
                        .clip(ForgeRadius.ShapeS)
                        .clickable(onClick = onOpenDetails)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.conn_center_details),
                            fontSize = ForgeType.Caption,
                            fontWeight = FontWeight.Medium,
                            color = ForgeColors.TextSecondary
                        )
                        Icon(
                            FmIcons.ChevronRight,
                            contentDescription = null,
                            tint = ForgeColors.TextTertiary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            // Compact live pills for key subsystems (keep Edge & Screen Accessibility distinct)
            val pillSpecs = listOf(
                "Termux" to runState.diagnostics[ConnectionTarget.TERMUX_HELPER]?.status,
                "SSH" to runState.diagnostics[ConnectionTarget.SSH_PROFILES]?.status,
                "MCP" to combineMcpStatus(
                    runState.diagnostics[ConnectionTarget.MCP_HOST]?.status,
                    runState.diagnostics[ConnectionTarget.MCP_CLIENTS]?.status
                ),
                "Edge" to runState.diagnostics[ConnectionTarget.OVERLAY_EDGE]?.status,
                stringResource(R.string.conn_center_pill_a11y) to runState.diagnostics[ConnectionTarget.SCREEN_ACCESSIBILITY]?.status
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                pillSpecs.forEach { (label, st) ->
                    val tint = statusColor(st)
                    ForgeBadge(label, tint)
                }
            }

            if (runState.isRunning) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = ForgeColors.AccentText
                )
            }

            Button(
                onClick = onRunAll,
                enabled = !runState.isRunning,
                shape = ForgeRadius.ShapeS,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ForgeColors.AccentFill,
                    contentColor = ForgeColors.contentOn(ForgeColors.AccentFill)
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(FmIcons.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(
                        if (runState.isRunning) R.string.conn_center_reconnecting else R.string.conn_center_reconnect_all
                    ),
                    fontSize = ForgeType.Meta,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                quickShortcuts.forEach { shortcut ->
                    Surface(
                        color = ForgeColors.SurfaceElevated,
                        shape = ForgeRadius.ShapeXS,
                        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                        modifier = Modifier
                            .clip(ForgeRadius.ShapeXS)
                            .clickable(enabled = !runState.isRunning) { onRunShortcut(shortcut) }
                    ) {
                        Text(
                            text = shortcut.displayTitle(),
                            fontSize = ForgeType.Caption,
                            fontWeight = FontWeight.Medium,
                            color = ForgeColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ConnectionCenterPane(
    vm: MainViewModel,
    onOpenTab: (String) -> Unit
) {
    val runState by vm.shortcutRunState.collectAsState()
    val customShortcuts by vm.customConnectionShortcuts.collectAsState()
    val resume = resumeRevision()
    val allShortcuts = remember(customShortcuts) { BuiltInConnectionShortcuts.ALL + customShortcuts }
    var selectedShortcutId by rememberSaveable { mutableStateOf(BuiltInConnectionShortcuts.ID_ALL_STACK) }
    var showCreateDialog by remember { mutableStateOf(false) }

    LaunchedEffect(resume) {
        vm.inspectConnectionCenter()
    }

    val selectedShortcut = allShortcuts.firstOrNull { it.id == selectedShortcutId }
        ?: BuiltInConnectionShortcuts.ALL.first()

    if (showCreateDialog) {
        CreateCustomShortcutDialog(
            onDismiss = { showCreateDialog = false },
            onSave = { title, targets ->
                vm.saveCustomConnectionShortcut(title = title, targets = targets, pinned = true)
                showCreateDialog = false
            }
        )
    }

    ConnectionCenterPaneContent(
        runState = runState,
        allShortcuts = allShortcuts,
        selectedShortcut = selectedShortcut,
        onSelectShortcut = { selectedShortcutId = it.id },
        onRunSelected = { vm.runConnectionShortcut(selectedShortcut.id) },
        onReconnectNode = { vm.reconnectConnectionTarget(it) },
        onConfigureNode = { tab -> onOpenTab(tab) },
        onOpenCreateDialog = { showCreateDialog = true },
        onDeleteCustom = { id ->
            vm.deleteCustomConnectionShortcut(id)
            selectedShortcutId = BuiltInConnectionShortcuts.ID_ALL_STACK
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConnectionCenterPaneContent(
    runState: ShortcutRunState,
    allShortcuts: List<ConnectionShortcut>,
    selectedShortcut: ConnectionShortcut,
    onSelectShortcut: (ConnectionShortcut) -> Unit,
    onRunSelected: () -> Unit,
    onReconnectNode: (ConnectionTarget) -> Unit,
    onConfigureNode: (String) -> Unit,
    onOpenCreateDialog: () -> Unit,
    onDeleteCustom: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(ForgeSpace.S)) {
        // Horizontal selector of built-in + custom combo shortcuts
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            allShortcuts.forEach { sc ->
                FilterChip(
                    selected = sc.id == selectedShortcut.id,
                    onClick = { onSelectShortcut(sc) },
                    label = { Text(sc.displayTitle(), fontSize = ForgeType.Caption) }
                )
            }
            OutlinedButton(
                onClick = onOpenCreateDialog,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                shape = ForgeRadius.ShapeFull
            ) {
                Text(stringResource(R.string.conn_center_new_shortcut), fontSize = ForgeType.Caption)
            }
        }

        // Termux safety guarantee banner
        Surface(
            color = ForgeColors.AccentTint,
            shape = ForgeRadius.ShapeS,
            border = BorderStroke(1.dp, ForgeColors.AccentText.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = stringResource(R.string.conn_center_safety_note),
                fontSize = ForgeType.Caption,
                color = ForgeColors.AccentText,
                lineHeight = 16.sp,
                modifier = Modifier.padding(10.dp)
            )
        }

        if (runState.isRunning) {
            runState.activeTarget?.let { active ->
                Text(
                    text = stringResource(R.string.conn_center_active_target_fmt, stringResource(active.labelRes())),
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.AccentText
                )
            }
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = ForgeColors.AccentText
            )
        }

        // Diagnostic cards for every target inside selected shortcut
        selectedShortcut.targets.distinct().forEach { target ->
            val diag = runState.diagnostics[target]
            val st = diag?.status ?: ConnectionNodeStatus.UNCONFIGURED
            val badgeTint = statusColor(st)
            val badgeText = when (st) {
                ConnectionNodeStatus.OK -> stringResource(R.string.conn_center_status_ok)
                ConnectionNodeStatus.NEEDS_ATTENTION -> stringResource(R.string.conn_center_status_issue)
                ConnectionNodeStatus.UNCONFIGURED -> stringResource(R.string.conn_center_status_idle)
                ConnectionNodeStatus.RUNNING -> stringResource(R.string.conn_center_status_running)
                ConnectionNodeStatus.ERROR -> stringResource(R.string.conn_center_status_error)
            }
            val needsAction = st == ConnectionNodeStatus.NEEDS_ATTENTION || st == ConnectionNodeStatus.ERROR

            Surface(
                color = ForgeColors.SurfaceCard,
                shape = ForgeRadius.ShapeM,
                border = BorderStroke(
                    1.dp,
                    if (needsAction) badgeTint.copy(alpha = 0.45f) else ForgeColors.BorderSubtle
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(target.labelRes()),
                            fontSize = ForgeType.Meta,
                            fontWeight = FontWeight.SemiBold,
                            color = ForgeColors.TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        ForgeBadge(badgeText, badgeTint)
                    }
                    if (!diag?.detail.isNullOrBlank()) {
                        Text(
                            text = diag!!.detail,
                            fontSize = ForgeType.Caption,
                            color = if (needsAction) badgeTint else ForgeColors.TextSecondary,
                            lineHeight = 16.sp
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (diag?.canAutoFix == true) {
                            OutlinedButton(
                                onClick = { onReconnectNode(target) },
                                enabled = !runState.isRunning,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                shape = ForgeRadius.ShapeS
                            ) {
                                Text(stringResource(R.string.conn_center_action_reconnect), fontSize = ForgeType.Caption)
                            }
                        }
                        diag?.fixTab?.let { tabName ->
                            TextButton(
                                onClick = { onConfigureNode(tabName) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(stringResource(R.string.conn_center_action_configure), fontSize = ForgeType.Caption)
                            }
                        }
                    }
                }
            }
        }

        Button(
            onClick = onRunSelected,
            enabled = !runState.isRunning,
            shape = ForgeRadius.ShapeS,
            colors = ButtonDefaults.buttonColors(
                containerColor = ForgeColors.AccentFill,
                contentColor = ForgeColors.contentOn(ForgeColors.AccentFill)
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(FmIcons.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(
                    if (runState.isRunning) R.string.conn_center_reconnecting else R.string.conn_center_run_shortcut
                ),
                fontWeight = FontWeight.SemiBold
            )
        }

        if (!selectedShortcut.builtIn) {
            TextButton(
                onClick = { onDeleteCustom(selectedShortcut.id) },
                modifier = Modifier.align(Alignment.End)
            ) {
                Text(
                    stringResource(R.string.conn_center_delete_shortcut),
                    color = ForgeColors.DangerRed,
                    fontSize = ForgeType.Caption
                )
            }
        }
    }
}

@Composable
private fun CreateCustomShortcutDialog(
    onDismiss: () -> Unit,
    onSave: (String, List<ConnectionTarget>) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var selected by remember {
        mutableStateOf(
            setOf(
                ConnectionTarget.TERMUX_HELPER,
                ConnectionTarget.MCP_HOST,
                ConnectionTarget.MCP_CLIENTS
            )
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ForgeColors.SurfaceCard,
        title = {
            Text(
                stringResource(R.string.conn_center_create_title),
                fontSize = ForgeType.Title,
                fontWeight = FontWeight.SemiBold,
                color = ForgeColors.TextPrimary
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.conn_center_create_name_label)) },
                    placeholder = { Text(stringResource(R.string.conn_center_create_name_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    stringResource(R.string.conn_center_create_targets),
                    fontSize = ForgeType.Caption,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextSecondary
                )
                ConnectionTarget.entries.forEach { target ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ForgeRadius.ShapeXS)
                            .clickable {
                                selected = if (target in selected) selected - target else selected + target
                            }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = target in selected,
                            onCheckedChange = { checked ->
                                selected = if (checked) selected + target else selected - target
                            }
                        )
                        Text(
                            text = stringResource(target.labelRes()),
                            fontSize = ForgeType.Meta,
                            color = ForgeColors.TextPrimary
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = title.trim().isNotEmpty() && selected.isNotEmpty(),
                onClick = { onSave(title.trim(), ConnectionTarget.entries.filter { it in selected }) }
            ) {
                Text(stringResource(R.string.conn_center_create_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

private fun combineMcpStatus(a: ConnectionNodeStatus?, b: ConnectionNodeStatus?): ConnectionNodeStatus? = when {
    a == ConnectionNodeStatus.ERROR || b == ConnectionNodeStatus.ERROR -> ConnectionNodeStatus.ERROR
    a == ConnectionNodeStatus.NEEDS_ATTENTION || b == ConnectionNodeStatus.NEEDS_ATTENTION -> ConnectionNodeStatus.NEEDS_ATTENTION
    a == ConnectionNodeStatus.RUNNING || b == ConnectionNodeStatus.RUNNING -> ConnectionNodeStatus.RUNNING
    a == ConnectionNodeStatus.OK || b == ConnectionNodeStatus.OK -> ConnectionNodeStatus.OK
    else -> ConnectionNodeStatus.UNCONFIGURED
}

private fun statusColor(status: ConnectionNodeStatus?): Color = when (status) {
    ConnectionNodeStatus.OK -> ForgeColors.AccentEmerald
    ConnectionNodeStatus.NEEDS_ATTENTION -> ForgeColors.AccentAmber
    ConnectionNodeStatus.ERROR -> ForgeColors.DangerRed
    ConnectionNodeStatus.RUNNING -> ForgeColors.AccentText
    ConnectionNodeStatus.UNCONFIGURED, null -> ForgeColors.TextTertiary
}

@Preview(name = "Quick Reconnect Hero", locale = "ru", showBackground = true, backgroundColor = 0xFF0E0F11, widthDp = 390)
@Composable
private fun PreviewQuickReconnectHero() {
    ForgeMindTheme {
        Box(Modifier.background(ForgeColors.BgDeep).padding(16.dp)) {
            QuickReconnectHeroCardContent(
                runState = ShortcutRunState(
                    diagnostics = mapOf(
                        ConnectionTarget.TERMUX_HELPER to ConnectionNodeDiagnostic(ConnectionTarget.TERMUX_HELPER, ConnectionNodeStatus.NEEDS_ATTENTION, "Помощник остановлен"),
                        ConnectionTarget.SSH_PROFILES to ConnectionNodeDiagnostic(ConnectionTarget.SSH_PROFILES, ConnectionNodeStatus.OK, "Доступно 1/1"),
                        ConnectionTarget.MCP_HOST to ConnectionNodeDiagnostic(ConnectionTarget.MCP_HOST, ConnectionNodeStatus.OK, "127.0.0.1:8765 работает"),
                        ConnectionTarget.MCP_CLIENTS to ConnectionNodeDiagnostic(ConnectionTarget.MCP_CLIENTS, ConnectionNodeStatus.NEEDS_ATTENTION, "1/2 таймаут"),
                        ConnectionTarget.OVERLAY_EDGE to ConnectionNodeDiagnostic(ConnectionTarget.OVERLAY_EDGE, ConnectionNodeStatus.OK, "Edge работает · кнопок: 4"),
                        ConnectionTarget.SCREEN_ACCESSIBILITY to ConnectionNodeDiagnostic(ConnectionTarget.SCREEN_ACCESSIBILITY, ConnectionNodeStatus.NEEDS_ATTENTION, "Сброшено системой/OEM")
                    )
                ),
                quickShortcuts = BuiltInConnectionShortcuts.ALL.drop(1),
                onRunAll = {},
                onRunShortcut = {},
                onOpenDetails = {}
            )
        }
    }
}

@Preview(name = "Settings Hub Overview", locale = "ru", showBackground = true, backgroundColor = 0xFF0E0F11, widthDp = 390)
@Composable
private fun PreviewSettingsHubOverview() {
    ForgeMindTheme {
        Column(
            modifier = Modifier
                .background(ForgeColors.BgDeep)
                .padding(horizontal = ForgeSpace.Gutter, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(ForgeSpace.S)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                com.forgemind.app.ui.components.ForgeActionPill(
                    text = stringResource(R.string.setup_open_wizard_pill),
                    icon = FmIcons.AiSpark,
                    onClick = {}
                )
            }
            QuickReconnectHeroCardContent(
                runState = ShortcutRunState(
                    diagnostics = mapOf(
                        ConnectionTarget.TERMUX_HELPER to ConnectionNodeDiagnostic(ConnectionTarget.TERMUX_HELPER, ConnectionNodeStatus.NEEDS_ATTENTION, "Помощник остановлен"),
                        ConnectionTarget.MCP_HOST to ConnectionNodeDiagnostic(ConnectionTarget.MCP_HOST, ConnectionNodeStatus.OK, "127.0.0.1:8765 работает"),
                        ConnectionTarget.MCP_CLIENTS to ConnectionNodeDiagnostic(ConnectionTarget.MCP_CLIENTS, ConnectionNodeStatus.OK, "Готово 2/2"),
                        ConnectionTarget.OVERLAY_EDGE to ConnectionNodeDiagnostic(ConnectionTarget.OVERLAY_EDGE, ConnectionNodeStatus.OK, "Edge работает")
                    )
                ),
                quickShortcuts = BuiltInConnectionShortcuts.ALL.drop(1),
                onRunAll = {},
                onRunShortcut = {},
                onOpenDetails = {}
            )
            OemDroppedPermissionsBanner(droppedCount = 2, onClick = {})
            com.forgemind.app.ui.components.ForgeSearchField(
                query = "",
                onQueryChange = {},
                placeholder = stringResource(R.string.settings_search_deep_hint),
                clearDescription = stringResource(R.string.action_clear)
            )
            com.forgemind.app.ui.components.ForgeGroupTitle(stringResource(R.string.settings_group_connections_hub))
            com.forgemind.app.ui.components.ForgeGroup {
                com.forgemind.app.ui.components.ForgeNavRow(
                    icon = FmIcons.Refresh,
                    title = stringResource(R.string.settings_tab_reconnect_center),
                    subtitle = stringResource(R.string.settings_row_reconnect_center_sub),
                    trailing = { ForgeBadge("3/4", ForgeColors.AccentAmber) },
                    onClick = {}
                )
                com.forgemind.app.ui.components.ForgeRowDivider()
                com.forgemind.app.ui.components.ForgeNavRow(
                    icon = FmIcons.Shield,
                    title = stringResource(R.string.settings_tab_permissions_recovery),
                    subtitle = stringResource(R.string.settings_row_permissions_recovery_sub),
                    trailing = { ForgeBadge("-2", ForgeColors.AccentAmber) },
                    onClick = {}
                )
                com.forgemind.app.ui.components.ForgeRowDivider()
                com.forgemind.app.ui.components.ForgeNavRow(
                    icon = FmIcons.Turbo,
                    title = stringResource(R.string.settings_tab_termux_setup),
                    subtitle = stringResource(R.string.settings_row_termux_setup_sub),
                    trailing = { ForgeBadge("Termux · ADB", ForgeColors.AccentEmerald) },
                    onClick = {}
                )
            }
        }
    }
}

@Preview(name = "Connection Center Diagnostics", locale = "ru", showBackground = true, backgroundColor = 0xFF0E0F11, widthDp = 390)
@Composable
private fun PreviewConnectionCenterPane() {
    ForgeMindTheme {
        Box(Modifier.background(ForgeColors.BgDeep).padding(16.dp)) {
            ConnectionCenterPaneContent(
                runState = ShortcutRunState(
                    diagnostics = mapOf(
                        ConnectionTarget.TERMUX_HELPER to ConnectionNodeDiagnostic(ConnectionTarget.TERMUX_HELPER, ConnectionNodeStatus.NEEDS_ATTENTION, "Помощник остановлен (настройки сохранены)", "TERMUX_SETUP", canAutoFix = true),
                        ConnectionTarget.MCP_HOST to ConnectionNodeDiagnostic(ConnectionTarget.MCP_HOST, ConnectionNodeStatus.OK, "127.0.0.1:8765 работает", "MCP_HOST", canAutoFix = true),
                        ConnectionTarget.MCP_CLIENTS to ConnectionNodeDiagnostic(ConnectionTarget.MCP_CLIENTS, ConnectionNodeStatus.NEEDS_ATTENTION, "1/2 · local-fs: connection refused", "MCP", canAutoFix = true),
                        ConnectionTarget.SAF_STORAGE to ConnectionNodeDiagnostic(ConnectionTarget.SAF_STORAGE, ConnectionNodeStatus.OK, "Доступ к папке активен", "ENVIRONMENTS")
                    )
                ),
                allShortcuts = BuiltInConnectionShortcuts.ALL,
                selectedShortcut = BuiltInConnectionShortcuts.ALL[1],
                onSelectShortcut = {},
                onRunSelected = {},
                onReconnectNode = {},
                onConfigureNode = {},
                onOpenCreateDialog = {},
                onDeleteCustom = {}
            )
        }
    }
}
