package com.forgemind.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.forgemind.app.BuildConfig
import com.forgemind.app.R
import com.forgemind.app.bridge.SharedTermuxRuntime
import com.forgemind.app.data.db.McpServerEntity
import com.forgemind.app.data.db.SshProfileEntity
import com.forgemind.app.data.model.McpHostRuntimeState
import com.forgemind.app.data.model.McpHostSettings
import com.forgemind.app.data.model.McpToolInfo
import com.forgemind.app.mcp.McpClientManager
import com.forgemind.app.ui.formatSafTreeLabelLocalized
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.MonoFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import com.forgemind.app.ui.theme.ForgeType
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.FmIcons

internal fun buildConnectionStatusColors(
    mcpServers: List<McpServerEntity>,
    sshProfiles: List<SshProfileEntity>,
    connectedSshIds: Set<String>,
    sshReachability: Map<String, Boolean> = emptyMap(),
    safTreeUri: String? = null,
    mcpHostSettings: McpHostSettings = McpHostSettings(),
    mcpHostRuntime: McpHostRuntimeState = McpHostRuntimeState()
): List<Color> = buildList {
    mcpServers.filter { it.enabled }.forEach { srv ->
        val color = when {
            srv.lastError.isNullOrBlank() && srv.lastConnectedAt != null -> ForgeColors.AccentEmerald
            !srv.lastError.isNullOrBlank() -> ForgeColors.DangerRed
            else -> ForgeColors.AccentAmber
        }
        add(color)
    }
    sshProfiles.filter { it.enabled }.forEach { prof ->
        val color = when {
            prof.id in connectedSshIds || sshReachability[prof.id] == true -> ForgeColors.AccentEmerald
            sshReachability[prof.id] == false || prof.host.isBlank() -> ForgeColors.DangerRed
            else -> ForgeColors.AccentAmber
        }
        add(color)
    }
    if (!safTreeUri.isNullOrBlank()) {
        add(ForgeColors.AccentEmerald)
    }
    if (mcpHostSettings.enabled) {
        add(if (mcpHostRuntime.isRunning) ForgeColors.AccentEmerald else ForgeColors.DangerRed)
    }
}

// produceState owns and cancels the observer. The onResume entry in lint's call graph is
// Compose initialization, not repeat registration from an Activity lifecycle callback.
@android.annotation.SuppressLint("RepeatOnLifecycleWrongUsage")
@Composable
fun ConnectionStatusStrip(
    mcpServers: List<McpServerEntity>,
    sshProfiles: List<SshProfileEntity>,
    connectedSshIds: Set<String>,
    safTreeUri: String?,
    isTermuxIntentReady: Boolean,
    decodeTools: (String) -> List<McpToolInfo>,
    expanded: Boolean = false,
    onExpandedChange: (Boolean) -> Unit = {},
    sshReachability: Map<String, Boolean> = emptyMap(),
    mcpHostSettings: McpHostSettings = McpHostSettings(),
    mcpHostRuntime: McpHostRuntimeState = McpHostRuntimeState(),
    onToggleExpand: (() -> Unit)? = null,
    onRefreshAll: () -> Unit = {},
    onToggleMcp: (McpServerEntity, Boolean) -> Unit = { _, _ -> },
    onTestMcp: (String) -> Unit = {},
    onTestSsh: (SshProfileEntity) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onAccessibilityDisclosureAccepted: () -> Unit = {},
    modifier: Modifier = Modifier,
    onOpenSettingsTab: ((String) -> Unit)? = null
) {
    val openContourSettings: (String) -> Unit = { target ->
        if (onOpenSettingsTab != null) onOpenSettingsTab(target) else onOpenSettings()
    }
    val setExpanded: (Boolean) -> Unit = { target ->
        onExpandedChange(target)
        if (target != expanded) {
            onToggleExpand?.invoke()
        }
    }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val bridgeClient = remember { com.forgemind.app.bridge.RemoteTermuxClient.get(context) }
    val bridgeStatus by bridgeClient.status.collectAsState()
    val isSharedTermux = BuildConfig.TERMUX_PLUGIN || bridgeClient.installed()
    var refreshRequest by remember { mutableIntStateOf(0) }
    val sharedTermuxAvailable by produceState<Boolean?>(null, lifecycleOwner, expanded, refreshRequest, isSharedTermux) {
        if (isSharedTermux) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                // Shell access is readiness, not proof that a tmux session is running.
                // This check never starts a terminal or an SSH connection.
                value = withContext(Dispatchers.IO) {
                    if (BuildConfig.TERMUX_PLUGIN) runCatching { SharedTermuxRuntime.requireReady(context) }.isSuccess
                    else bridgeClient.available()
                }
                awaitCancellation()
            }
        }
    }
    val sharedTermuxColor = when (sharedTermuxAvailable) {
        true -> ForgeColors.AccentEmerald
        false -> ForgeColors.AccentAmber
        null -> ForgeColors.TextSecondary
    }
    val sharedTermuxLabel = if (!BuildConfig.TERMUX_PLUGIN) bridgeStatus else stringResource(when (sharedTermuxAvailable) {
        true -> R.string.conn_termux_shared_available
        false -> R.string.conn_termux_shared_setup
        null -> R.string.conn_termux_shared_checking
    })
    val visibleSshProfiles = remember(sshProfiles, isSharedTermux) {
        if (BuildConfig.TERMUX_PLUGIN) sshProfiles.filterNot { it.id == "default_termux" } else sshProfiles
    }
    val hasSaf = remember(safTreeUri, expanded, refreshRequest) {
        if (safTreeUri.isNullOrBlank()) {
            false
        } else {
            runCatching {
                val targetUri = android.net.Uri.parse(safTreeUri)
                context.contentResolver.persistedUriPermissions.any { it.uri == targetUri && it.isReadPermission }
            }.getOrDefault(false)
        }
    }
    val safExpired = !safTreeUri.isNullOrBlank() && !hasSaf
    val statusLineColors = buildConnectionStatusColors(
        mcpServers = mcpServers,
        sshProfiles = visibleSshProfiles,
        connectedSshIds = connectedSshIds,
        sshReachability = sshReachability,
        safTreeUri = if (hasSaf) safTreeUri else null,
        mcpHostSettings = mcpHostSettings,
        mcpHostRuntime = mcpHostRuntime
    ) +
        (if (safExpired) listOf(ForgeColors.AccentAmber) else emptyList()) +
        (if (isSharedTermux) listOf(sharedTermuxColor) else emptyList())

    val insightsById = remember(mcpServers) {
        mcpServers.associate { srv ->
            srv.id to McpClientManager.analyzeCatalog(decodeTools(srv.cachedToolsJson))
        }
    }
    val enabledMcp = remember(mcpServers) { mcpServers.filter { it.enabled } }
    val errorMcp = remember(enabledMcp) { enabledMcp.filter { !it.lastError.isNullOrBlank() } }
    val connectedMcp = remember(enabledMcp) {
        enabledMcp.filter { it.lastError.isNullOrBlank() && it.lastConnectedAt != null }
    }
    val totalDirectTools = remember(enabledMcp, insightsById) {
        enabledMcp.sumOf { srv -> insightsById[srv.id]?.directToolCount ?: 0 }
    }
    val hasGateway = remember(enabledMcp, insightsById) {
        enabledMcp.any { srv -> insightsById[srv.id]?.isGatewayOrCodeMode == true }
    }

    val mcpDotColor = when {
        mcpServers.isEmpty() -> ForgeColors.TextSecondary
        errorMcp.isNotEmpty() -> ForgeColors.DangerRed
        enabledMcp.isEmpty() -> ForgeColors.TextSecondary
        connectedMcp.size == enabledMcp.size -> ForgeColors.AccentEmerald
        else -> ForgeColors.AccentAmber
    }
    val mcpLabel = when {
        mcpServers.isEmpty() -> stringResource(R.string.conn_mcp_none)
        enabledMcp.isEmpty() -> stringResource(R.string.conn_mcp_off, mcpServers.size)
        errorMcp.isNotEmpty() -> stringResource(R.string.conn_mcp_err_fraction, connectedMcp.size, enabledMcp.size)
        hasGateway -> "MCP: ${connectedMcp.size}/${enabledMcp.size} ($totalDirectTools+ ${stringResource(R.string.mcp_gateway_tag)})"
        else -> "MCP: ${connectedMcp.size}/${enabledMcp.size} ($totalDirectTools)"
    }

    val activeSsh = visibleSshProfiles.firstOrNull { it.enabled && it.isDefault }
        ?: visibleSshProfiles.firstOrNull { it.enabled }
    val isSshConnected = activeSsh != null &&
        (connectedSshIds.contains(activeSsh.id) || sshReachability[activeSsh.id] == true)
    val isSshUnreachable = activeSsh != null &&
        (sshReachability[activeSsh.id] == false || activeSsh.host.isBlank())
    val isSshConfigured = activeSsh != null && activeSsh.host.isNotBlank() && activeSsh.username.isNotBlank()
    val sshDotColor = when {
        isSshConnected -> ForgeColors.AccentEmerald
        isSshUnreachable -> ForgeColors.DangerRed
        isSshConfigured -> ForgeColors.AccentAmber
        isTermuxIntentReady -> ForgeColors.AccentAmber
        else -> ForgeColors.TextSecondary
    }
    val sshLabel = when {
        isSshConnected && activeSsh != null -> "SSH: ${activeSsh.name}"
        isSshConfigured && activeSsh != null -> stringResource(R.string.conn_ssh_ready, activeSsh.name)
        isTermuxIntentReady -> "Termux API"
        activeSsh == null -> stringResource(R.string.conn_ssh_off)
        else -> stringResource(R.string.conn_ssh_not_configured)
    }

    val safDotColor = when {
        hasSaf -> ForgeColors.AccentEmerald
        safExpired -> ForgeColors.AccentAmber
        else -> ForgeColors.TextSecondary
    }
    val safLabel = when {
        hasSaf -> {
            val safShortFallback = stringResource(R.string.env_saf_short)
            val short = formatSafTreeLabelLocalized(context, safTreeUri).substringAfterLast(" / ").ifBlank { safShortFallback }
            "SAF: $short"
        }
        safExpired -> stringResource(R.string.conn_diag_saf_expired)
        else -> stringResource(R.string.conn_saf_none)
    }

    Surface(
        color = ForgeColors.SurfaceDark,
        modifier = modifier.fillMaxWidth()
    ) {
        AnimatedContent(
            targetState = expanded,
            transitionSpec = {
                (expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(160)))
                    .togetherWith(shrinkVertically(tween(170, easing = FastOutSlowInEasing)) + fadeOut(tween(120)))
            },
            label = "connectionStripMode"
        ) { isExpanded ->
            if (!isExpanded) {
                val expandDesc = stringResource(R.string.conn_strip_expand_desc)
                val emptyDesc = stringResource(R.string.conn_strip_no_active_lines)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(19.dp)
                        .clickable { setExpanded(true) }
                        .semantics {
                            role = Role.Button
                            contentDescription = if (statusLineColors.isEmpty()) {
                                "$expandDesc ($emptyDesc)"
                            } else {
                                expandDesc
                            }
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (statusLineColors.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(ForgeColors.BorderSubtle.copy(alpha = 0.7f))
                            )
                        } else {
                            statusLineColors.forEach { rawColor ->
                                val animatedLineColor by animateColorAsState(
                                    targetValue = rawColor,
                                    animationSpec = tween(240),
                                    label = "connStatusLineColor"
                                )
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(animatedLineColor)
                                )
                            }
                        }
                    }
                    Icon(
                        imageVector = FmIcons.ChevronDown,
                        contentDescription = null,
                        tint = ForgeColors.TextSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                }
            } else {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatusIndicatorPill(
                                label = mcpLabel,
                                dotColor = mcpDotColor,
                                icon = FmIcons.Mcp,
                                onClick = { openContourSettings("MCP") }
                            )
                            if (isSharedTermux) {
                                StatusIndicatorPill(
                                    label = sharedTermuxLabel,
                                    dotColor = sharedTermuxColor,
                                    icon = FmIcons.Terminal,
                                    onClick = { openContourSettings("TERMUX_SETUP") }
                                )
                            }
                            if (!isSharedTermux || activeSsh != null) {
                                StatusIndicatorPill(
                                    label = sshLabel,
                                    dotColor = sshDotColor,
                                    icon = FmIcons.Terminal,
                                    onClick = { openContourSettings(if (activeSsh == null && isTermuxIntentReady) "TERMUX_SETUP" else "ENVIRONMENTS") }
                                )
                            }
                            StatusIndicatorPill(
                                label = safLabel,
                                dotColor = safDotColor,
                                icon = FmIcons.FolderOpen,
                                onClick = { openContourSettings("ENVIRONMENTS") }
                            )
                        }

                        ForgeIconButton(
                            icon = FmIcons.Sync,
                            contentDescription = stringResource(R.string.conn_check_connections),
                            onClick = {
                                refreshRequest++
                                onRefreshAll()
                            },
                            tint = ForgeColors.AccentBlue,
                            size = 30.dp,
                            iconSize = 15.dp,
                            cornerRadius = 8.dp
                        )
                        Surface(
                            color = ForgeColors.AccentBlue.copy(alpha = 0.16f),
                            shape = ForgeRadius.ShapeS,
                            border = BorderStroke(1.dp, ForgeColors.BorderHighlight.copy(alpha = 0.75f)),
                            modifier = Modifier
                                .size(30.dp)
                                .clip(ForgeRadius.ShapeS)
                                .clickable { setExpanded(false) }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = FmIcons.ChevronUp,
                                    contentDescription = stringResource(R.string.conn_strip_collapse_desc),
                                    tint = ForgeColors.TextPrimary,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    }

                    Surface(
                        color = ForgeColors.SurfaceElevated,
                        shape = ForgeRadius.ShapeS,
                        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 10.dp, bottom = 8.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    stringResource(R.string.conn_status_title),
                                    fontSize = ForgeType.Caption,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ForgeColors.TextPrimary
                                )
                                ForgeActionPill(
                                    text = stringResource(R.string.nav_settings),
                                    icon = FmIcons.Gear,
                                    onClick = onOpenSettings,
                                    minHeight = 28.dp,
                                    horizontalPadding = 9.dp,
                                    verticalPadding = 4.dp
                                )
                            }

                            if (mcpServers.isEmpty()) {
                                Text(
                                    stringResource(R.string.conn_no_mcp),
                                    fontSize = ForgeType.Caption,
                                    color = ForgeColors.TextSecondary
                                )
                            } else {
                                mcpServers.forEach { srv ->
                                    val insight = insightsById[srv.id]
                                        ?: McpClientManager.analyzeCatalog(emptyList())
                                    val (badge, color) = when {
                                        !srv.enabled -> stringResource(R.string.conn_mcp_disabled) to ForgeColors.TextSecondary
                                        !srv.lastError.isNullOrBlank() -> stringResource(R.string.label_error) to ForgeColors.DangerRed
                                        srv.lastConnectedAt != null -> stringResource(R.string.conn_mcp_connected_count, insight.directToolCount) to ForgeColors.AccentEmerald
                                        else -> stringResource(R.string.conn_mcp_pending_count, insight.directToolCount) to ForgeColors.AccentAmber
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                srv.name,
                                                fontSize = ForgeType.Caption,
                                                fontWeight = FontWeight.Medium,
                                                color = ForgeColors.TextPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                "$badge • ${srv.transport}",
                                                fontSize = ForgeType.Caption,
                                                color = color,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (srv.enabled) {
                                                IconButton(
                                                    onClick = { onTestMcp(srv.id) },
                                                    modifier = Modifier.size(28.dp)
                                                ) {
                                                    Icon(
                                                        FmIcons.Refresh,
                                                        stringResource(R.string.conn_check_mcp),
                                                        tint = ForgeColors.AccentBlue,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                            Switch(
                                                checked = srv.enabled,
                                                onCheckedChange = { onToggleMcp(srv, it) }
                                            )
                                        }
                                    }
                                }
                            }

                            HorizontalDivider(color = ForgeColors.BorderSubtle.copy(alpha = 0.6f))

                            if (isSharedTermux) {
                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(sharedTermuxLabel, fontSize = ForgeType.Caption,
                                        fontWeight = FontWeight.Medium, color = sharedTermuxColor)
                                    Text(
                                        stringResource(if (sharedTermuxAvailable == true)
                                            R.string.conn_termux_shared_detail else R.string.conn_termux_shared_setup_detail),
                                        fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary
                                    )
                                }
                            }
                            if (!isSharedTermux || activeSsh != null) Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    val sshTitle = activeSsh?.name ?: stringResource(R.string.env_termux_ssh)
                                    val sshDetail = when {
                                        activeSsh == null -> stringResource(R.string.conn_no_active_ssh)
                                        isSshConnected -> stringResource(R.string.conn_ssh_active_session, activeSsh.host, activeSsh.port)
                                        isSshUnreachable && activeSsh.host.isNotBlank() ->
                                            "${activeSsh.host}:${activeSsh.port} • ${stringResource(R.string.prov_status_offline)}"
                                        isSshConfigured -> stringResource(R.string.conn_ssh_ready_host, activeSsh.host, activeSsh.port)
                                        else -> stringResource(R.string.conn_ssh_incomplete)
                                    }
                                    Text(sshTitle, fontSize = ForgeType.Caption, fontWeight = FontWeight.Medium, color = ForgeColors.TextPrimary)
                                    Text(sshDetail, fontSize = ForgeType.Caption, fontFamily = MonoFont, color = sshDotColor)
                                }
                                if (activeSsh != null && isSshConfigured) {
                                    OutlinedButton(
                                        onClick = { onTestSsh(activeSsh) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ForgeColors.AccentBlue)
                                    ) {
                                        Text(stringResource(R.string.conn_test_ssh), fontSize = ForgeType.Caption)
                                    }
                                }
                            }

                            Text(
                                stringResource(R.string.conn_saf_label, formatSafTreeLabelLocalized(context, safTreeUri)),
                                fontSize = ForgeType.Caption,
                                color = if (hasSaf) ForgeColors.AccentEmerald else ForgeColors.TextSecondary
                            )

                            // Every disabled layer gets a visible way to turn it on.
                            val screenControlOn by com.forgemind.app.accessibility.ForgeAccessibilityService.isConnected.collectAsState()
                            var showA11yDisclosure by remember { mutableStateOf(false) }
                            if (showA11yDisclosure) {
                                AccessibilityDisclosureDialog(
                                    onAccept = {
                                        showA11yDisclosure = false
                                        onAccessibilityDisclosureAccepted()
                                        runCatching {
                                            context.startActivity(
                                                android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        }
                                    },
                                    onDecline = { showA11yDisclosure = false }
                                )
                            }
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    stringResource(if (screenControlOn) R.string.conn_screen_control_on else R.string.conn_screen_control_off),
                                    fontSize = ForgeType.Caption,
                                    color = if (screenControlOn) ForgeColors.AccentEmerald else ForgeColors.TextSecondary,
                                    modifier = Modifier.weight(1f)
                                )
                                if (!screenControlOn) {
                                    ForgeActionPill(
                                        text = stringResource(R.string.conn_enable),
                                        onClick = { showA11yDisclosure = true }
                                    )
                                }
                            }
                            if (!mcpHostSettings.enabled) {
                                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        stringResource(R.string.conn_mcp_host_off),
                                        fontSize = ForgeType.Caption,
                                        color = ForgeColors.TextSecondary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    ForgeActionPill(text = stringResource(R.string.conn_open_settings), onClick = onOpenSettings)
                                }
                            }

                            if (mcpHostSettings.enabled) {
                                val hostPort = mcpHostRuntime.boundPort.takeIf { it > 0 } ?: mcpHostSettings.port
                                val hostRunning = mcpHostRuntime.isRunning
                                val hostErr = mcpHostRuntime.lastError?.takeIf { it.isNotBlank() }
                                val hostStatusText = when {
                                    hostRunning -> stringResource(R.string.mcp_host_status_active_fmt, hostPort)
                                    hostErr != null -> "${stringResource(R.string.label_error)}: ${hostErr.take(48)}"
                                    else -> stringResource(R.string.mcp_host_status_off)
                                }
                                Text(
                                    text = "${stringResource(R.string.mcp_host_title)} • $hostStatusText",
                                    fontSize = ForgeType.Caption,
                                    color = if (hostRunning) ForgeColors.AccentEmerald else ForgeColors.DangerRed,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusIndicatorPill(
    label: String,
    dotColor: Color,
    icon: ImageVector,
    onClick: () -> Unit
) {
    val animatedDotColor by animateColorAsState(
        targetValue = dotColor,
        animationSpec = tween(260),
        label = "statusDotColor"
    )
    Surface(
        color = ForgeColors.SurfaceElevated,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, animatedDotColor.copy(alpha = 0.45f)),
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(animatedDotColor, CircleShape)
            )
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = animatedDotColor.copy(alpha = 0.9f),
                modifier = Modifier.size(12.dp)
            )
            Text(
                text = label,
                fontSize = ForgeType.Caption,
                color = ForgeColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Compact status for the 56 dp chat header (redesign): MCP x/y, SSH and SAF dots. */
data class ConnectionHeaderSummary(
    val mcpText: String?,
    val mcpColor: Color,
    val sshText: String?,
    val sshColor: Color,
    val sshHollow: Boolean,
    val safOn: Boolean
)

@Composable
fun rememberConnectionHeaderSummary(
    mcpServers: List<McpServerEntity>,
    sshProfiles: List<SshProfileEntity>,
    connectedSshIds: Set<String>,
    sshReachability: Map<String, Boolean>,
    safTreeUri: String?
): ConnectionHeaderSummary {
    val enabledMcp = remember(mcpServers) { mcpServers.filter { it.enabled } }
    val errorMcp = enabledMcp.count { !it.lastError.isNullOrBlank() }
    val connectedMcp = enabledMcp.count { it.lastError.isNullOrBlank() && it.lastConnectedAt != null }
    val mcpColor = when {
        enabledMcp.isEmpty() -> ForgeColors.TextTertiary
        errorMcp > 0 -> ForgeColors.DangerRed
        connectedMcp == enabledMcp.size -> ForgeColors.AccentEmerald
        else -> ForgeColors.AccentAmber
    }
    val mcpText = if (enabledMcp.isEmpty()) null else "MCP $connectedMcp/${enabledMcp.size}"

    val activeSsh = sshProfiles.firstOrNull { it.enabled && it.isDefault } ?: sshProfiles.firstOrNull { it.enabled }
    val sshConnected = activeSsh != null &&
        (connectedSshIds.contains(activeSsh.id) || sshReachability[activeSsh.id] == true)
    val sshUnreachable = activeSsh != null &&
        (sshReachability[activeSsh.id] == false || activeSsh.host.isBlank())
    val sshColor = when {
        sshConnected -> ForgeColors.AccentEmerald
        sshUnreachable -> ForgeColors.DangerRed
        else -> ForgeColors.AccentAmber
    }
    return ConnectionHeaderSummary(
        mcpText = mcpText,
        mcpColor = mcpColor,
        sshText = if (activeSsh != null) "SSH" else null,
        sshColor = sshColor,
        sshHollow = activeSsh != null && !sshConnected && !sshUnreachable,
        safOn = !safTreeUri.isNullOrBlank()
    )
}
