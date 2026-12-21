package com.forgemind.app.ui.screens.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.ui.res.stringResource
import com.forgemind.app.R
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Splitscreen
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ViewColumn
import androidx.compose.material.icons.rounded.ViewSidebar
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.forgemind.app.data.model.AppInterfaceMode
import com.forgemind.app.data.model.EdgeAnchor
import com.forgemind.app.data.model.EdgeModuleType
import com.forgemind.app.data.model.EdgeQuickAction
import com.forgemind.app.data.model.EdgeTriggerConfig
import com.forgemind.app.data.model.EdgeWorkspaceConfig
import com.forgemind.app.data.model.TriggerCondition
import com.forgemind.app.data.model.TriggerShape
import com.forgemind.app.data.model.WindowPresentation
import com.forgemind.app.edge.EdgeIconCatalog
import com.forgemind.app.edge.EdgeWorkspaceBridge
import com.forgemind.app.edge.EdgeWorkspaceService
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeType
import java.util.UUID
import kotlin.math.roundToInt
import com.forgemind.app.ui.theme.ForgeRadius
import com.forgemind.app.ui.theme.FmIcons

private val EDGE_COLOR_SWATCHES = listOf(
    "#2B66DE",
    "#7AA7FF",
    "#43D18C",
    "#F2B33D",
    "#FF6B6B",
    "#A78BFA",
    "#38BDF8",
    "#E6ECF8"
)

private fun parseComposeColor(hex: String, fallback: Color = Color(0xFF7AA7FF)): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(fallback)

private fun iconTintFor(fill: Color): Color =
    ForgeColors.contentOn(fill)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EdgeWorkspaceSettingsPane(
    vm: MainViewModel,
    onHideToDesktop: () -> Unit = {}
) {
    val context = LocalContext.current
    val config by vm.edgeWorkspaceConfig.collectAsState()
    val serviceRunning by EdgeWorkspaceService.isRunning.collectAsState()
    val pendingEditId by vm.pendingEditEdgeTriggerId.collectAsState()

    var editingTrigger by remember { mutableStateOf<EdgeTriggerConfig?>(null) }
    var isCreatingNew by remember { mutableStateOf(false) }

    LaunchedEffect(pendingEditId, config.triggers) {
        val target = pendingEditId
        if (!target.isNullOrBlank()) {
            config.triggers.firstOrNull { it.id == target }?.let {
                editingTrigger = it
                isCreatingNew = false
            }
            vm.consumePendingEditEdgeTriggerId()
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    var canDrawOverlays by remember {
        mutableStateOf(Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canDrawOverlays = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    val livePulse = rememberInfiniteTransition(label = "edge_live_pulse")
    val pulseAlpha by livePulse.animateFloat(
        initialValue = 0.45f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_alpha"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.edge_ui_mode_title)) {
        // 1. Interface Mode Selector (Graphite Cards)
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeL,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(ForgeRadius.ShapeS)
                                .background(ForgeColors.AccentTint)
                                .border(1.dp, ForgeColors.AccentText.copy(alpha = 0.30f), ForgeRadius.ShapeS),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(FmIcons.Layers, contentDescription = null, tint = ForgeColors.AccentText, modifier = Modifier.size(19.dp))
                        }
                        Column {
                            Text(
                                text = stringResource(R.string.edge_ui_mode_title),
                                fontSize = ForgeType.Title,
                                fontWeight = FontWeight.SemiBold,
                                color = ForgeColors.TextPrimary
                            )
                            Text(
                                text = stringResource(if (serviceRunning) R.string.edge_ui_overlay_active else R.string.edge_ui_overlay_inactive),
                                fontSize = ForgeType.Caption,
                                color = if (serviceRunning) ForgeColors.AccentEmerald else ForgeColors.TextSecondary
                            )
                        }
                    }

                    if (serviceRunning) {
                        Row(
                            modifier = Modifier
                                .clip(ForgeRadius.ShapeS)
                                .background(ForgeColors.AccentEmerald.copy(alpha = 0.14f))
                                .border(1.dp, ForgeColors.AccentEmerald.copy(alpha = 0.35f), ForgeRadius.ShapeS)
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .alpha(pulseAlpha)
                                    .clip(CircleShape)
                                    .background(ForgeColors.AccentEmerald)
                            )
                            Text("LIVE", fontSize = ForgeType.Caption, fontWeight = FontWeight.Bold, color = ForgeColors.AccentEmerald)
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    InterfaceModeCard(
                        title = stringResource(R.string.edge_mode_classic_title),
                        subtitle = stringResource(R.string.edge_mode_classic_short),
                        icon = FmIcons.Smartphone,
                        selected = config.interfaceMode == AppInterfaceMode.CLASSIC,
                        onClick = {
                            vm.updateEdgeWorkspaceConfig { it.copy(interfaceMode = AppInterfaceMode.CLASSIC) }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    InterfaceModeCard(
                        title = stringResource(R.string.edge_mode_edge_title),
                        subtitle = stringResource(R.string.edge_mode_edge_short),
                        icon = FmIcons.Layers,
                        selected = config.interfaceMode == AppInterfaceMode.EDGE_WIDGETS,
                        onClick = {
                            vm.updateEdgeWorkspaceConfig { it.copy(interfaceMode = AppInterfaceMode.EDGE_WIDGETS, hideAppOnLaunch = true) }
                            if (!canDrawOverlays) {
                                requestOverlayPermission()
                            } else if (!serviceRunning) {
                                EdgeWorkspaceService.start(context, vm.currentSession.value?.id)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    InterfaceModeCard(
                        title = stringResource(R.string.edge_mode_both_title),
                        subtitle = stringResource(R.string.edge_mode_both_short),
                        icon = FmIcons.SplitH,
                        selected = config.interfaceMode == AppInterfaceMode.BOTH,
                        onClick = {
                            vm.updateEdgeWorkspaceConfig { it.copy(interfaceMode = AppInterfaceMode.BOTH) }
                            if (!canDrawOverlays) {
                                requestOverlayPermission()
                            } else if (!serviceRunning) {
                                EdgeWorkspaceService.start(context, vm.currentSession.value?.id)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                OutlinedButton(
                    onClick = {
                        if (!canDrawOverlays) {
                            requestOverlayPermission()
                        } else {
                            if (!serviceRunning) {
                                EdgeWorkspaceService.start(context, vm.currentSession.value?.id)
                            }
                            com.forgemind.app.edge.EdgeWorkspaceBridge.armButtonsTutorial()
                            com.forgemind.app.edge.EdgeWorkspaceBridge.closeAll()
                            com.forgemind.app.edge.EdgeWorkspaceBridge.openButtonsTutorial(context)
                        }
                    },
                    shape = ForgeRadius.ShapeM,
                    border = BorderStroke(1.dp, ForgeColors.AccentCyan.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(FmIcons.Help, contentDescription = null, tint = ForgeColors.AccentCyan, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.edge_tutorial_replay_btn),
                        fontSize = ForgeType.Caption,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.AccentCyan
                    )
                }

                HorizontalDivider(color = ForgeColors.Divider)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.edge_ui_hide_on_launch), fontSize = ForgeType.Meta, fontWeight = FontWeight.Medium, color = ForgeColors.TextPrimary)
                        Text(stringResource(R.string.edge_ui_hide_on_launch_desc), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                    }
                    Switch(
                        checked = config.hideAppOnLaunch,
                        onCheckedChange = { enabled -> vm.updateEdgeWorkspaceConfig { it.copy(hideAppOnLaunch = enabled) } }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.edge_ui_multiwindow), fontSize = ForgeType.Meta, fontWeight = FontWeight.Medium, color = ForgeColors.TextPrimary)
                        Text(stringResource(R.string.edge_ui_multiwindow_desc), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                    }
                    Switch(
                        checked = config.allowMultiWindow,
                        onCheckedChange = { enabled -> vm.updateEdgeWorkspaceConfig { it.copy(allowMultiWindow = enabled) } }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.edge_ui_layout_lock), fontSize = ForgeType.Meta, fontWeight = FontWeight.Medium, color = ForgeColors.TextPrimary)
                        Text(
                            stringResource(if (config.layoutLocked) R.string.edge_ui_layout_locked_desc else R.string.edge_ui_layout_unlocked_desc),
                            fontSize = ForgeType.Caption,
                            color = if (config.layoutLocked) ForgeColors.TextSecondary else ForgeColors.AccentEmerald
                        )
                    }
                    Switch(
                        checked = config.layoutLocked,
                        onCheckedChange = { vm.setEdgeLayoutLocked(it) }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.edge_ui_haptic), fontSize = ForgeType.Meta, fontWeight = FontWeight.Medium, color = ForgeColors.TextPrimary)
                        Text(stringResource(R.string.edge_ui_haptic_desc), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                    }
                    Switch(
                        checked = config.hapticFeedback,
                        onCheckedChange = { enabled -> vm.updateEdgeWorkspaceConfig { it.copy(hapticFeedback = enabled) } }
                    )
                }

                AnimatedVisibility(
                    visible = !canDrawOverlays,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Surface(
                        color = ForgeColors.AccentAmber.copy(alpha = 0.13f),
                        shape = ForgeRadius.ShapeM,
                        border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.48f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.edge_ui_overlay_perm_warn),
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.AccentAmber
                            )
                            OutlinedButton(
                                onClick = { requestOverlayPermission() },
                                shape = ForgeRadius.ShapeS,
                                border = BorderStroke(1.dp, ForgeColors.AccentAmber.copy(alpha = 0.6f))
                            ) {
                                Text(stringResource(R.string.edge_ui_grant_perm), color = ForgeColors.AccentAmber)
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            if (!canDrawOverlays) {
                                requestOverlayPermission()
                            } else if (serviceRunning) {
                                EdgeWorkspaceService.stop(context)
                            } else {
                                EdgeWorkspaceService.start(context, vm.currentSession.value?.id)
                            }
                        },
                        shape = ForgeRadius.ShapeM,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (serviceRunning) ForgeColors.DangerRed else ForgeColors.AccentFill,
                            contentColor = Color.White
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                    ) {
                        Icon(
                            if (serviceRunning) FmIcons.Stop else FmIcons.Play,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(if (serviceRunning) R.string.edge_ui_stop_overlay else R.string.edge_ui_start_overlay), fontWeight = FontWeight.SemiBold)
                    }
                    AnimatedVisibility(visible = serviceRunning) {
                        OutlinedButton(
                            onClick = { onHideToDesktop() },
                            shape = ForgeRadius.ShapeM,
                            border = BorderStroke(1.dp, ForgeColors.AccentText.copy(alpha = 0.5f)),
                            modifier = Modifier.height(44.dp)
                        ) {
                            Icon(FmIcons.OpenExternal, contentDescription = null, tint = ForgeColors.AccentText, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.edge_ui_to_desktop), color = ForgeColors.AccentText, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                // Live Edit & Lock button right on the transparent desktop
                OutlinedButton(
                    onClick = {
                        if (!canDrawOverlays) {
                            requestOverlayPermission()
                        } else {
                            vm.updateEdgeWorkspaceConfig { it.copy(layoutLocked = false, buttonsCollapsed = false) }
                            if (!serviceRunning) {
                                EdgeWorkspaceService.start(context, vm.currentSession.value?.id)
                            }
                            val windowIds = config.triggers
                                .filter { it.enabled && it.showEdgeButton && com.forgemind.app.quickcontrols.QuickControlActions.opensOwnWindow(it) }
                                .map { it.id }
                            EdgeWorkspaceBridge.openEditStage(context, windowIds)
                        }
                    },
                    shape = ForgeRadius.ShapeM,
                    border = BorderStroke(1.dp, ForgeColors.AccentEmerald.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth().height(42.dp)
                ) {
                    Icon(
                        if (config.layoutLocked) FmIcons.LockOpen else FmIcons.Check,
                        contentDescription = null,
                        tint = ForgeColors.AccentEmerald,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.edge_ui_live_edit_btn),
                        color = ForgeColors.AccentEmerald,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = ForgeType.Meta
                    )
                }
            }
        }

    }

    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.edge_ticker_title)) {
        // 1.5 AI Streaming Marquee Ticker Card (works in both Classic and Edge modes!)
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeL,
            border = BorderStroke(1.dp, if (config.tickerEnabled) ForgeColors.AccentCyan.copy(alpha = 0.55f) else ForgeColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(ForgeRadius.ShapeS)
                                .background(ForgeColors.AccentCyan.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(FmIcons.Ticker, null, tint = ForgeColors.AccentCyan, modifier = Modifier.size(18.dp))
                        }
                        Column {
                            Text(stringResource(R.string.edge_ticker_title), fontSize = ForgeType.Body, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                            Text(
                                stringResource(R.string.edge_ui_ticker_desc),
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextSecondary
                            )
                        }
                    }
                    Switch(
                        checked = config.tickerEnabled,
                        onCheckedChange = { vm.toggleAiTicker() }
                    )
                }

                var speedDraft by remember(config.tickerSpeedDpPerSec) { mutableStateOf(config.tickerSpeedDpPerSec) }
                var alphaDraft by remember(config.tickerAlpha) { mutableStateOf(config.tickerAlpha) }
                Text(
                    stringResource(
                        R.string.edge_ui_ticker_stats_fmt,
                        speedDraft.roundToInt(),
                        config.tickerFontSizeSp.roundToInt(),
                        (alphaDraft * 100).roundToInt()
                    ),
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary
                )
                Slider(
                    value = speedDraft,
                    onValueChange = { speedDraft = it },
                    onValueChangeFinished = { vm.updateEdgeWorkspaceConfig { it.copy(tickerSpeedDpPerSec = speedDraft) } },
                    valueRange = 20f..110f
                )
                Slider(
                    value = alphaDraft,
                    onValueChange = { alphaDraft = it },
                    onValueChangeFinished = { vm.updateEdgeWorkspaceConfig { it.copy(tickerAlpha = alphaDraft) } },
                    valueRange = 0.15f..0.88f
                )

                val hasTickerButton = config.triggers.any { it.quickAction == EdgeQuickAction.TOGGLE_TICKER }
                OutlinedButton(
                    onClick = {
                        val btn = EdgeTriggerConfig(
                            id = UUID.randomUUID().toString(),
                            title = context.getString(R.string.edge_ticker_title),
                            symbol = "→",
                            iconId = "ticker",
                            anchor = EdgeAnchor.FREE,
                            freeXFraction = 0.86f,
                            freeYFraction = 0.22f,
                            snapToEdge = false,
                            shape = TriggerShape.ROUNDED_SQUARE,
                            widthDp = 36,
                            heightDp = 36,
                            cornerRadiusDp = 12,
                            colorHex = "#38BDF8",
                            borderColorHex = "#BAE6FD",
                            alpha = 0.85f,
                            quickAction = EdgeQuickAction.TOGGLE_TICKER
                        )
                        vm.updateEdgeWorkspaceConfig { cur -> cur.copy(triggers = cur.triggers + btn, layoutLocked = false) }
                    },
                    shape = ForgeRadius.ShapeS,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(FmIcons.Add, null, tint = ForgeColors.AccentCyan, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(if (hasTickerButton) R.string.edge_ui_ticker_add_more else R.string.edge_ui_ticker_add_first),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.AccentCyan
                    )
                }
            }
        }

    }

        // 2. Interactive Phone Desktop Preview
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeL,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.edge_ui_desktop_preview),
                        fontSize = ForgeType.Meta,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TextPrimary
                    )
                    Text(
                        text = stringResource(R.string.edge_ui_tap_to_edit),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.AccentText
                    )
                }
                EdgeDesktopMiniPreview(
                    triggers = config.triggers.filter { it.enabled && it.showEdgeButton },
                    isLive = serviceRunning,
                    pulseAlpha = pulseAlpha,
                    onTapTrigger = { trig ->
                        editingTrigger = trig
                        isCreatingNew = false
                    }
                )
                Text(
                    text = stringResource(R.string.edge_ui_gestures_hint),
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary
                )
            }
        }

    com.forgemind.app.ui.components.SettingsDisclosure(title = stringResource(R.string.edge_ui_presets_title)) {
        // 3. One-Tap Presets (2x2 Icon Cards)
        Surface(
            color = ForgeColors.SurfaceCard,
            shape = ForgeRadius.ShapeL,
            border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                var pendingPresetApply by remember { mutableStateOf<Pair<String, (EdgeWorkspaceConfig) -> EdgeWorkspaceConfig>?>(null) }
                pendingPresetApply?.let { (presetTitle, applyFn) ->
                    AlertDialog(
                        onDismissRequest = { pendingPresetApply = null },
                        containerColor = ForgeColors.SurfaceCard,
                        title = { Text(presetTitle) },
                        text = { Text(stringResource(R.string.edge_ui_presets_title)) },
                        confirmButton = {
                            TextButton(onClick = {
                                vm.updateEdgeWorkspaceConfig(applyFn)
                                pendingPresetApply = null
                            }) { Text(stringResource(R.string.action_apply), color = ForgeColors.DangerRed) }
                        },
                        dismissButton = {
                            TextButton(onClick = { pendingPresetApply = null }) { Text(stringResource(R.string.action_cancel)) }
                        }
                    )
                }
                fun requestPreset(title: String, applyFn: (EdgeWorkspaceConfig) -> EdgeWorkspaceConfig) {
                    val hasCustomOrPinned = config.triggers.any { it.portalSection != null } ||
                        config.triggers.size != EdgeWorkspaceConfig.defaultTriggers().size
                    if (hasCustomOrPinned) {
                        pendingPresetApply = title to applyFn
                    } else {
                        vm.updateEdgeWorkspaceConfig(applyFn)
                    }
                }
                val pDefTitle = stringResource(R.string.edge_ui_preset_default_title)
                val pChatTitle = stringResource(R.string.edge_ui_preset_chat_models_title)
                val pMinTitle = stringResource(R.string.edge_ui_preset_minimal_title)
                val pCmdTitle = stringResource(R.string.edge_ui_preset_command_title)
                val pBlankTitle = stringResource(R.string.edge_ui_preset_blank_title)
                Text(stringResource(R.string.edge_ui_presets_title), fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    PresetTileButton(
                        icon = FmIcons.Layers,
                        title = pDefTitle,
                        subtitle = stringResource(R.string.edge_ui_preset_default_sub),
                        accent = ForgeColors.AccentText,
                        onClick = { requestPreset(pDefTitle) { cur -> cur.copy(triggers = EdgeWorkspaceConfig.defaultTriggers()) } },
                        modifier = Modifier.weight(1f)
                    )
                    PresetTileButton(
                        icon = FmIcons.Tabs,
                        title = pChatTitle,
                        subtitle = stringResource(R.string.edge_ui_preset_chat_models_sub),
                        accent = ForgeColors.AccentCyan,
                        onClick = { requestPreset(pChatTitle) { cur -> EdgeWorkspaceConfig.splitChatModelsPreset(cur.interfaceMode) } },
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    PresetTileButton(
                        icon = Icons.Rounded.RadioButtonChecked,
                        title = pMinTitle,
                        subtitle = stringResource(R.string.edge_ui_preset_minimal_sub),
                        accent = ForgeColors.AccentEmerald,
                        onClick = { requestPreset(pMinTitle) { cur -> EdgeWorkspaceConfig.minimalPreset(cur.interfaceMode) } },
                        modifier = Modifier.weight(1f)
                    )
                    PresetTileButton(
                        icon = FmIcons.Turbo,
                        title = pCmdTitle,
                        subtitle = stringResource(R.string.edge_ui_preset_command_sub),
                        accent = ForgeColors.AccentAmber,
                        onClick = { requestPreset(pCmdTitle) { cur -> EdgeWorkspaceConfig.commandCenterPreset(cur.interfaceMode) } },
                        modifier = Modifier.weight(1f)
                    )
                }
                PresetTileButton(
                    icon = FmIcons.AiSpark,
                    title = pBlankTitle,
                    subtitle = stringResource(R.string.edge_ui_preset_blank_sub),
                    accent = Color(0xFFA78BFA),
                    onClick = { requestPreset(pBlankTitle) { cur -> EdgeWorkspaceConfig.blankPreset(cur.interfaceMode) } },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

    }

        // 4. Trigger & Window List + Create Button
        val visibleEdgeTriggers = remember(config.triggers) {
            config.triggers.filter { it.showEdgeButton }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.edge_ui_triggers_count_fmt, visibleEdgeTriggers.size),
                fontSize = ForgeType.Title,
                fontWeight = FontWeight.SemiBold,
                color = ForgeColors.TextPrimary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = {
                        isCreatingNew = true
                        editingTrigger = EdgeTriggerConfig.functionButtonPanelTemplate(visibleEdgeTriggers.size)
                    },
                    shape = ForgeRadius.ShapeM,
                    border = BorderStroke(1.dp, ForgeColors.AccentCyan.copy(alpha = 0.6f)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(FmIcons.Grid, contentDescription = null, tint = ForgeColors.AccentCyan, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.edge_ui_buttons_btn), fontSize = ForgeType.Caption, color = ForgeColors.AccentCyan, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = {
                        isCreatingNew = true
                        editingTrigger = EdgeTriggerConfig(
                            id = UUID.randomUUID().toString(),
                            title = context.getString(R.string.edge_ui_new_window_fmt, visibleEdgeTriggers.size + 1),
                            symbol = "◆",
                            iconId = "geo_prism",
                            shape = TriggerShape.EDGE_TAB,
                            widthDp = 24,
                            heightDp = 64,
                            cornerRadiusDp = 12,
                            anchor = EdgeAnchor.RIGHT,
                            edgeOffsetFraction = (0.20f + (visibleEdgeTriggers.size % 6) * 0.12f).coerceAtMost(0.88f)
                        )
                    },
                    shape = ForgeRadius.ShapeM,
                    colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.AccentFill, contentColor = ForgeColors.contentOn(ForgeColors.AccentFill)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(FmIcons.Add, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.edge_ui_create_btn), fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (visibleEdgeTriggers.isEmpty()) {
            Surface(
                color = ForgeColors.SurfaceCard,
                shape = ForgeRadius.ShapeM,
                border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.edge_ui_empty_triggers),
                    fontSize = ForgeType.Meta,
                    color = ForgeColors.TextSecondary,
                    modifier = Modifier.padding(14.dp)
                )
            }
        } else {
            visibleEdgeTriggers.forEach { trig ->
                EdgeTriggerSummaryCard(
                    vm = vm,
                    trigger = trig,
                    onToggleEnabled = { enabled ->
                        if (trig.isMasterDock()) return@EdgeTriggerSummaryCard
                        vm.updateEdgeWorkspaceConfig { cur ->
                            cur.copy(triggers = cur.triggers.map { if (it.id == trig.id) it.copy(enabled = enabled) else it })
                        }
                    },
                    onEdit = {
                        isCreatingNew = false
                        editingTrigger = trig
                    },
                    onDuplicate = {
                        if (trig.isMasterDock()) return@EdgeTriggerSummaryCard
                        val copy = trig.copy(
                            id = UUID.randomUUID().toString(),
                            title = context.getString(R.string.edge_ui_copy_title_fmt, trig.title),
                            edgeOffsetFraction = (trig.edgeOffsetFraction + 0.1f).coerceAtMost(0.9f)
                        )
                        vm.updateEdgeWorkspaceConfig { cur -> cur.copy(triggers = cur.triggers + copy) }
                    },
                    onDelete = {
                        if (trig.isMasterDock()) return@EdgeTriggerSummaryCard
                        vm.removeEdgeTrigger(trig.id)
                        com.forgemind.app.edge.EdgeWorkspaceBridge.closeTrigger(trig.id)
                    }
                )
            }
        }

        Spacer(Modifier.height(24.dp))
    }

    editingTrigger?.let { target ->
        EdgeTriggerEditorDialog(
            initial = target,
            vm = vm,
            isNew = isCreatingNew,
            onDismiss = { editingTrigger = null },
            onDelete = if (!isCreatingNew && !target.isMasterDock()) ({
                vm.removeEdgeTrigger(target.id)
                com.forgemind.app.edge.EdgeWorkspaceBridge.closeTrigger(target.id)
                editingTrigger = null
            }) else null,
            onSave = { saved ->
                val clean = saved.normalized()
                vm.updateEdgeWorkspaceConfig { cur ->
                    val nextTriggers = if (cur.triggers.any { it.id == clean.id }) {
                        cur.triggers.map { if (it.id == clean.id) clean else it }
                    } else {
                        cur.triggers + clean
                    }
                    cur.copy(triggers = nextTriggers)
                }
                editingTrigger = null
            }
        )
    }
}

@Composable
private fun InterfaceModeCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val borderColor by animateColorAsState(
        targetValue = if (selected) ForgeColors.AccentText else ForgeColors.BorderSubtle,
        animationSpec = tween(220),
        label = "mode_border"
    )
    val bgColor by animateColorAsState(
        targetValue = if (selected) ForgeColors.AccentTint else ForgeColors.SurfaceDark,
        animationSpec = tween(220),
        label = "mode_bg"
    )

    Surface(
        color = bgColor,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor),
        modifier = modifier
            .clip(ForgeRadius.ShapeM)
            .clickable(onClick = onClick)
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
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(ForgeRadius.ShapeS)
                        .background(if (selected) ForgeColors.AccentFill else ForgeColors.SurfaceElevated),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = if (selected) ForgeColors.OnAccentFill else ForgeColors.TextSecondary,
                        modifier = Modifier.size(17.dp)
                    )
                }
                if (selected) {
                    Icon(
                        FmIcons.CheckCircle,
                        contentDescription = null,
                        tint = ForgeColors.AccentText,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    fontSize = ForgeType.Caption,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    color = ForgeColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun PresetTileButton(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = ForgeColors.SurfaceDark,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
        modifier = modifier
            .clip(ForgeRadius.ShapeM)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(ForgeRadius.ShapeS)
                    .background(accent.copy(alpha = 0.16f))
                    .border(1.dp, accent.copy(alpha = 0.30f), ForgeRadius.ShapeS),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(17.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary, maxLines = 1)
                Text(subtitle, fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary, maxLines = 1)
            }
        }
    }
}

@Composable
private fun TriggerBadgeGlyph(
    trigger: EdgeTriggerConfig,
    scaleFactor: Float = 1f,
    modifier: Modifier = Modifier
) {
    val fill = parseComposeColor(trigger.colorHex)
    val borderCol = parseComposeColor(trigger.borderColorHex, Color.White)
    val rDp = (trigger.cornerRadiusDp * scaleFactor).coerceAtLeast(4f).dp
    val shape = when (trigger.shape) {
        TriggerShape.DOT, TriggerShape.RING -> CircleShape
        TriggerShape.DIAMOND -> RoundedCornerShape((4f * scaleFactor).dp)
        TriggerShape.EDGE_SLIM_BAR, TriggerShape.EDGE_TAB, TriggerShape.EDGE_ARC -> when (trigger.anchor) {
            EdgeAnchor.LEFT -> RoundedCornerShape(topStart = 0.dp, bottomStart = 0.dp, topEnd = rDp, bottomEnd = rDp)
            EdgeAnchor.RIGHT -> RoundedCornerShape(topStart = rDp, bottomStart = rDp, topEnd = 0.dp, bottomEnd = 0.dp)
            EdgeAnchor.TOP -> RoundedCornerShape(topStart = 0.dp, topEnd = 0.dp, bottomStart = rDp, bottomEnd = rDp)
            EdgeAnchor.BOTTOM -> RoundedCornerShape(topStart = rDp, topEnd = rDp, bottomStart = 0.dp, bottomEnd = 0.dp)
            EdgeAnchor.FREE -> RoundedCornerShape(rDp)
        }
        else -> RoundedCornerShape(rDp)
    }
    val w = if (trigger.shape == TriggerShape.BADGE) (88f * scaleFactor).dp else (trigger.widthDp * scaleFactor).coerceIn(5f, 76f).dp
    val h = if (trigger.shape == TriggerShape.BADGE) (30f * scaleFactor).dp else (trigger.heightDp * scaleFactor).coerceIn(5f, 76f).dp
    val isCleanOnly = EdgeIconCatalog.isCleanShapeOnly(trigger)
    val resolvedDrawable = EdgeIconCatalog.resolveTriggerDrawable(trigger)
    val tint = when (trigger.shape) {
        TriggerShape.RING, TriggerShape.BADGE -> fill
        else -> iconTintFor(fill)
    }

    val bgBrush = Brush.verticalGradient(
        colors = when (trigger.shape) {
            TriggerShape.RING -> listOf(ForgeColors.SurfaceDark.copy(alpha = 0.78f), ForgeColors.SurfaceDark.copy(alpha = 0.78f))
            TriggerShape.BADGE -> listOf(ForgeColors.SurfaceElevated, ForgeColors.SurfaceDark)
            else -> listOf(fill.copy(alpha = 1f), fill.copy(alpha = 0.80f))
        }
    )

    Box(
        modifier = modifier
            .size(w, h)
            .rotate(if (trigger.shape == TriggerShape.DIAMOND) 45f else 0f)
            .alpha(trigger.alpha)
            .clip(shape)
            .background(bgBrush)
            .border(
                width = if (trigger.shape == TriggerShape.RING) (2.2f * scaleFactor).coerceAtLeast(1.5f).dp else 1.dp,
                color = if (trigger.shape == TriggerShape.RING || trigger.shape == TriggerShape.BADGE) fill else borderCol.copy(alpha = 0.72f),
                shape = shape
            ),
        contentAlignment = Alignment.Center
    ) {
        when {
            isCleanOnly -> {
                val isVert = trigger.heightDp >= trigger.widthDp
                Box(
                    modifier = Modifier
                        .size(
                            width = if (isVert) (2f * scaleFactor).coerceAtLeast(1.5f).dp else (w * 0.45f),
                            height = if (isVert) (h * 0.45f) else (2f * scaleFactor).coerceAtLeast(1.5f).dp
                        )
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.62f))
                )
            }
            trigger.shape == TriggerShape.BADGE -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier.padding(horizontal = 5.dp)
                ) {
                    if (resolvedDrawable != null) {
                        Icon(
                            painter = painterResource(resolvedDrawable),
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size((13f * scaleFactor).coerceAtLeast(9f).dp)
                        )
                    } else {
                        Text(trigger.symbol, fontSize = (9f * scaleFactor).sp, color = tint, maxLines = 1)
                    }
                    Text(
                        text = trigger.title,
                        fontSize = (9.5f * scaleFactor).coerceAtLeast(7.5f).sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ForgeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            resolvedDrawable != null -> {
                val iconDp = (minOf(trigger.widthDp, trigger.heightDp) * scaleFactor * 0.66f).coerceIn(10f, 26f).dp
                Icon(
                    painter = painterResource(resolvedDrawable),
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier
                        .size(iconDp)
                        .rotate(if (trigger.shape == TriggerShape.DIAMOND) -45f else 0f)
                )
            }
            else -> {
                Text(
                    text = trigger.symbol,
                    fontSize = (11f * scaleFactor).coerceIn(8f, 16f).sp,
                    color = tint,
                    maxLines = 1,
                    modifier = Modifier.rotate(if (trigger.shape == TriggerShape.DIAMOND) -45f else 0f)
                )
            }
        }
    }
}

@Composable
private fun EdgeDesktopMiniPreview(
    triggers: List<EdgeTriggerConfig>,
    isLive: Boolean,
    pulseAlpha: Float,
    onTapTrigger: (EdgeTriggerConfig) -> Unit
) {
    val wallpaperBrush = Brush.radialGradient(
        colors = listOf(
            ForgeColors.AccentFill.copy(alpha = 0.22f),
            ForgeColors.BgDeep
        )
    )

    BoxWithConstraints(
        modifier = Modifier
            .width(192.dp)
            .height(332.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(wallpaperBrush)
            .border(
                width = 2.dp,
                color = if (isLive) ForgeColors.AccentText.copy(alpha = 0.65f) else ForgeColors.BorderHighlight,
                shape = RoundedCornerShape(28.dp)
            )
    ) {
        val boxW = constraints.maxWidth
        val boxH = constraints.maxHeight

        // Subtle status bar + camera pill
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("12:00", fontSize = ForgeType.Caption, color = ForgeColors.TextTertiary)
            Box(
                modifier = Modifier
                    .width(26.dp)
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.7f))
            )
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .alpha(if (isLive) pulseAlpha else 0.35f)
                    .clip(CircleShape)
                    .background(if (isLive) ForgeColors.AccentEmerald else ForgeColors.TextTertiary)
            )
        }

        // Minimalist app dock silhouette at the bottom
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp)
                .clip(ForgeRadius.ShapeM)
                .background(Color.White.copy(alpha = 0.05f))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            repeat(4) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(ForgeRadius.ShapeXS)
                        .background(Color.White.copy(alpha = 0.10f))
                )
            }
        }

        // Center wallpaper label
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = stringResource(R.string.edge_ui_desktop_label),
                fontSize = ForgeType.Caption,
                fontWeight = FontWeight.Medium,
                color = ForgeColors.TextTertiary.copy(alpha = 0.65f)
            )
            Text(
                text = stringResource(if (isLive) R.string.edge_ui_widgets_active else R.string.edge_ui_transparent_mode),
                fontSize = ForgeType.Caption,
                color = ForgeColors.TextTertiary.copy(alpha = 0.45f)
            )
        }

        val density = androidx.compose.ui.platform.LocalDensity.current
        triggers.forEach { trig ->
            val scale = 0.62f
            val estPxW = with(density) {
                if (trig.shape == TriggerShape.BADGE) 72.dp.roundToPx()
                else (trig.widthDp * scale).dp.roundToPx().coerceIn(8.dp.roundToPx(), 72.dp.roundToPx())
            }
            val estPxH = with(density) {
                if (trig.shape == TriggerShape.BADGE) 28.dp.roundToPx()
                else (trig.heightDp * scale).dp.roundToPx().coerceIn(8.dp.roundToPx(), 72.dp.roundToPx())
            }
            val edgeMargin = if (trig.isFlushEdgeShape()) 0 else with(density) { 4.dp.roundToPx() }
            val topBottomGap = if (trig.isFlushEdgeShape()) with(density) { 2.dp.roundToPx() } else with(density) { 18.dp.roundToPx() }
            val (ox, oy) = when (trig.anchor) {
                EdgeAnchor.LEFT -> edgeMargin to ((boxH - estPxH) * trig.edgeOffsetFraction).roundToInt()
                EdgeAnchor.RIGHT -> (boxW - estPxW - edgeMargin).coerceAtLeast(0) to ((boxH - estPxH) * trig.edgeOffsetFraction).roundToInt()
                EdgeAnchor.TOP -> ((boxW - estPxW) * trig.edgeOffsetFraction).roundToInt() to topBottomGap
                EdgeAnchor.BOTTOM -> ((boxW - estPxW) * trig.edgeOffsetFraction).roundToInt() to (boxH - estPxH - topBottomGap).coerceAtLeast(0)
                EdgeAnchor.FREE -> ((boxW - estPxW) * trig.freeXFraction).roundToInt() to ((boxH - estPxH) * trig.freeYFraction).roundToInt()
            }

            TriggerBadgeGlyph(
                trigger = trig,
                scaleFactor = scale,
                modifier = Modifier
                    .offset { IntOffset(ox.coerceIn(0, (boxW - estPxW).coerceAtLeast(0)), oy.coerceIn(0, (boxH - estPxH).coerceAtLeast(0))) }
                    .clickable { onTapTrigger(trig) }
            )
        }
    }
}

@Composable
private fun EdgeTriggerSummaryCard(
    vm: MainViewModel,
    trigger: EdgeTriggerConfig,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit
) {
    val accent = parseComposeColor(trigger.colorHex)
    val contentSummary = if (trigger.quickControl != null) {
        com.forgemind.app.quickcontrols.QuickControlTitle(trigger.quickControl, vm)
    } else if (trigger.quickAction != null) {
        stringResource(R.string.edge_ui_action_summary_fmt, quickActionTitleRu(trigger.quickAction))
    } else {
        trigger.modules.map { moduleTitleRu(it) }.joinToString(" · ")
    }
    val placement = "${anchorTitleRu(trigger.anchor)} · ${shapeTitleRu(trigger.shape)} (${trigger.widthDp}×${trigger.heightDp}dp)"

    Surface(
        color = ForgeColors.SurfaceCard,
        shape = ForgeRadius.ShapeM,
        border = BorderStroke(1.dp, if (trigger.enabled) accent.copy(alpha = 0.42f) else ForgeColors.BorderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .clip(ForgeRadius.ShapeM)
            .clickable { onEdit() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(ForgeRadius.ShapeS)
                    .background(accent.copy(alpha = 0.16f))
                    .border(1.dp, accent.copy(alpha = 0.45f), ForgeRadius.ShapeS),
                contentAlignment = Alignment.Center
            ) {
                val resolvedDrawable = EdgeIconCatalog.resolveTriggerDrawable(trigger)
                if (resolvedDrawable != null) {
                    Icon(painter = painterResource(resolvedDrawable), contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                } else {
                    Text(trigger.symbol, fontSize = ForgeType.Body, color = accent, fontWeight = FontWeight.Bold)
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = trigger.title,
                    fontSize = ForgeType.Body,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = contentSummary,
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.AccentText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = placement,
                    fontSize = ForgeType.Caption,
                    color = ForgeColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (trigger.isMasterDock()) {
                Surface(
                    color = accent.copy(alpha = 0.16f),
                    shape = ForgeRadius.ShapeXS,
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = stringResource(R.string.edge_master_dock_required_badge),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                    Icon(FmIcons.Edit, contentDescription = "Edit", tint = ForgeColors.TextSecondary, modifier = Modifier.size(17.dp))
                }
            } else {
                Switch(
                    checked = trigger.enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.scale(0.84f)
                )
                IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                    Icon(FmIcons.Edit, contentDescription = "Edit", tint = ForgeColors.TextSecondary, modifier = Modifier.size(17.dp))
                }
                IconButton(onClick = onDuplicate, modifier = Modifier.size(32.dp)) {
                    Icon(FmIcons.Copy, contentDescription = "Duplicate", tint = ForgeColors.TextSecondary, modifier = Modifier.size(17.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(FmIcons.Delete, contentDescription = "Delete", tint = ForgeColors.DangerRed, modifier = Modifier.size(17.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EdgeTriggerEditorDialog(
    initial: EdgeTriggerConfig,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (EdgeTriggerConfig) -> Unit,
    vm: MainViewModel? = null,
    onDelete: (() -> Unit)? = null
) {
    var draft by remember(initial.id) { mutableStateOf(initial) }
    var isActionMode by remember(initial.id) { mutableStateOf(initial.quickAction != null || initial.quickControl != null) }
    var editorPage by remember(initial.id) { mutableStateOf(0) }
    var catalogForPanel by remember(initial.id) { mutableStateOf<Boolean?>(null) }
    val contentMaxHeight = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * .88f - 280.dp)
        .coerceIn(96.dp, 440.dp)
    LaunchedEffect(draft.quickAction, draft.quickControl) {
        if (editorPage == 2 && !com.forgemind.app.quickcontrols.QuickControlActions.opensOwnWindow(draft)) editorPage = 0
    }

    if (catalogForPanel != null) {
        com.forgemind.app.quickcontrols.QuickControlPicker(
            vm = vm, onDismiss = { catalogForPanel = null },
            initialBinding = if (catalogForPanel == false) draft.quickControl else null,
            initialSettings = draft.quickControl?.id?.let { it.startsWith("setting:") || it.startsWith("mcp:") } == true,
            onChoose = { binding, label ->
                draft = if (catalogForPanel == true) draft.copy(customControls = (draft.customControls + binding).distinct())
                    else draft.copy(title = label, quickAction = null, quickControl = binding,
                        modules = listOf(EdgeModuleType.APP_SCREEN_PORTAL), portalSection = "QUICK_CONTROL")
                catalogForPanel = null
            },
            onLegacyAction = { action, label ->
                draft = if (catalogForPanel == true) draft.copy(customButtons = (draft.customButtons + action).distinct())
                    else draft.copy(title = label, quickAction = action, quickControl = null)
                catalogForPanel = null
            }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(.94f),
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
        containerColor = ForgeColors.SurfaceCard,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = if (isNew) stringResource(R.string.edge_ui_editor_new_title) else stringResource(R.string.edge_button_editor_title),
                    fontSize = ForgeType.Title,
                    fontWeight = FontWeight.SemiBold,
                    color = ForgeColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss) {
                    Icon(FmIcons.Close, stringResource(R.string.action_close), tint = ForgeColors.TextSecondary)
                }
            }
        },
        text = {
          // The preview stays pinned above the list, so every change is visible at any scroll depth.
          Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    color = ForgeColors.BgDeep,
                    shape = ForgeRadius.ShapeM,
                    border = BorderStroke(1.dp, ForgeColors.BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(draft.title.ifBlank { stringResource(R.string.edge_ui_preview_title) }, fontSize = ForgeType.Meta,
                                fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                text = "${shapeTitleRu(draft.shape)} · ${draft.widthDp}×${draft.heightDp}dp · ${(draft.alpha * 100).roundToInt()}%",
                                fontSize = ForgeType.Caption,
                                color = ForgeColors.TextSecondary
                            )
                        }
                        Box(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .padding(start = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            TriggerBadgeGlyph(trigger = draft, scaleFactor = 1.0f)
                        }
                        if (com.forgemind.app.quickcontrols.QuickControlActions.opensOwnWindow(draft)) {
                            Spacer(Modifier.width(12.dp))
                            WindowMiniPreview(draft)
                        }
                    }
                }
            com.forgemind.app.ui.components.ForgeSegmented(
                options = listOf(0 to stringResource(R.string.edge_button_editor_action),
                    1 to stringResource(R.string.edge_button_editor_appearance),
                    3 to stringResource(R.string.edge_button_editor_position)) +
                    if (com.forgemind.app.quickcontrols.QuickControlActions.opensOwnWindow(draft))
                        listOf(2 to stringResource(R.string.edge_button_editor_window)) else emptyList(),
                selected = editorPage, onSelect = { editorPage = it }
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = contentMaxHeight)
                    .verticalScroll(androidx.compose.runtime.key(editorPage) { rememberScrollState() }),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {

                if (editorPage == 1) {
                OutlinedTextField(
                    value = draft.title,
                    onValueChange = { draft = draft.copy(title = it) },
                    label = { Text(stringResource(R.string.edge_ui_field_title)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                fun selectIconWithVisibleSize(newIconId: String) {
                    val isThinBar = draft.shape == TriggerShape.EDGE_SLIM_BAR && minOf(draft.widthDp, draft.heightDp) < 20
                    draft = if (isThinBar && newIconId != EdgeIconCatalog.ID_NONE) {
                        val isHoriz = draft.anchor == EdgeAnchor.TOP || draft.anchor == EdgeAnchor.BOTTOM
                        draft.copy(
                            iconId = newIconId,
                            shape = TriggerShape.EDGE_TAB,
                            widthDp = if (isHoriz) draft.widthDp.coerceAtLeast(56) else draft.widthDp.coerceAtLeast(24),
                            heightDp = if (isHoriz) draft.heightDp.coerceAtLeast(24) else draft.heightDp.coerceAtLeast(56)
                        )
                    } else {
                        draft.copy(iconId = newIconId)
                    }
                }

                // Vector Icon Picker: Clean Form + Phone-Native Minimal Glyphs + Semantic Icons + Custom Text
                com.forgemind.app.ui.components.SettingsDisclosure(stringResource(R.string.edge_ui_icon_section)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = draft.iconId == EdgeIconCatalog.ID_NONE,
                        onClick = { draft = draft.copy(iconId = EdgeIconCatalog.ID_NONE) },
                        label = { Text(stringResource(R.string.edge_ui_icon_clean_shape), fontSize = ForgeType.Caption) }
                    )
                    FilterChip(
                        selected = draft.iconId == EdgeIconCatalog.ID_AUTO,
                        onClick = { selectIconWithVisibleSize(EdgeIconCatalog.ID_AUTO) },
                        label = { Text(stringResource(R.string.edge_ui_icon_auto), fontSize = ForgeType.Caption) },
                        leadingIcon = {
                            Icon(FmIcons.AiSpark, contentDescription = null, modifier = Modifier.size(15.dp))
                        }
                    )
                    FilterChip(
                        selected = draft.iconId == EdgeIconCatalog.ID_TEXT,
                        onClick = { selectIconWithVisibleSize(EdgeIconCatalog.ID_TEXT) },
                        label = { Text(stringResource(R.string.edge_ui_icon_custom_symbol), fontSize = ForgeType.Caption) }
                    )
                }

                Text(stringResource(R.string.edge_ui_icon_minimal_group), fontSize = ForgeType.Caption, color = ForgeColors.AccentText, fontWeight = FontWeight.Medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    EdgeIconCatalog.minimalEntries.forEach { entry ->
                        val isSel = draft.iconId.equals(entry.id, ignoreCase = true)
                        val accent = parseComposeColor(draft.colorHex)
                        val entryDesc = if (entry.labelRes != 0) stringResource(entry.labelRes) else entry.label
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(ForgeRadius.ShapeS)
                                .background(if (isSel) accent.copy(alpha = 0.24f) else ForgeColors.SurfaceDark)
                                .border(
                                    width = if (isSel) 1.5.dp else 1.dp,
                                    color = if (isSel) accent else ForgeColors.BorderSubtle,
                                    shape = ForgeRadius.ShapeS
                                )
                                .clickable { selectIconWithVisibleSize(entry.id) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(entry.drawableRes),
                                contentDescription = entryDesc,
                                tint = if (isSel) accent else ForgeColors.TextSecondary,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }
                }

                Text(stringResource(R.string.edge_ui_icon_semantic_group), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary, fontWeight = FontWeight.Medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    EdgeIconCatalog.semanticEntries.forEach { entry ->
                        val isSel = draft.iconId.equals(entry.id, ignoreCase = true)
                        val accent = parseComposeColor(draft.colorHex)
                        val entryDesc = if (entry.labelRes != 0) stringResource(entry.labelRes) else entry.label
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(ForgeRadius.ShapeS)
                                .background(if (isSel) accent.copy(alpha = 0.24f) else ForgeColors.SurfaceDark)
                                .border(
                                    width = if (isSel) 1.5.dp else 1.dp,
                                    color = if (isSel) accent else ForgeColors.BorderSubtle,
                                    shape = ForgeRadius.ShapeS
                                )
                                .clickable { selectIconWithVisibleSize(entry.id) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(entry.drawableRes),
                                contentDescription = entryDesc,
                                tint = if (isSel) accent else ForgeColors.TextSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = draft.iconId == EdgeIconCatalog.ID_TEXT) {
                    OutlinedTextField(
                        value = draft.symbol,
                        onValueChange = { draft = draft.copy(symbol = it.take(4)) },
                        label = { Text(stringResource(R.string.edge_ui_icon_custom_field)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                }
                }
                if (editorPage == 0) {
                if (!draft.isMasterDock()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.edge_button_editor_enabled), Modifier.weight(1f), color = ForgeColors.TextPrimary)
                        Switch(draft.enabled, { draft = draft.copy(enabled = it) })
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.edge_button_editor_visible), Modifier.weight(1f), color = ForgeColors.TextPrimary)
                        Switch(draft.showEdgeButton, { draft = draft.copy(showEdgeButton = it) })
                    }
                }
                // Trigger Click Behavior: Open Window vs Instant Action (locked for mandatory master dock)
                if (draft.isMasterDock()) {
                    Surface(
                        color = ForgeColors.AccentTint,
                        shape = ForgeRadius.ShapeS,
                        border = BorderStroke(1.dp, ForgeColors.AccentText.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.edge_tut_btn_dock_desc),
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                } else {
                Text(stringResource(R.string.edge_ui_click_behavior), fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !isActionMode,
                        onClick = {
                            if (isActionMode) {
                                isActionMode = false
                                draft = draft.copy(quickAction = null, quickControl = null)
                            }
                        },
                        leadingIcon = { Icon(FmIcons.Sidebar, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text(stringResource(R.string.edge_ui_open_window)) }
                    )
                    FilterChip(
                        selected = isActionMode,
                        onClick = {
                            if (!isActionMode) {
                                isActionMode = true
                                draft = draft.copy(quickAction = EdgeQuickAction.VOICE_INPUT, quickControl = null)
                            }
                        },
                        leadingIcon = { Icon(FmIcons.Touch, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text(stringResource(R.string.edge_ui_quick_button)) }
                    )
                }

                if (isActionMode) {
                    Text(stringResource(R.string.edge_ui_instant_action), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                    val selectedLabel = draft.quickControl?.let { com.forgemind.app.quickcontrols.QuickControlTitle(it, vm) }
                        ?: draft.quickAction?.let { quickActionTitleRu(it) }.orEmpty()
                    OutlinedButton(onClick = { catalogForPanel = false }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text(selectedLabel, fontSize = ForgeType.Body)
                            Text(com.forgemind.app.quickcontrols.quickText("Кнопки · настройки · мои MCP", "Actions · settings · my MCP servers"), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                        }
                        Icon(FmIcons.ChevronDown, null, Modifier.size(16.dp))
                    }
                } else {
                    Text(stringResource(R.string.edge_ui_window_modules), fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        EdgeModuleType.entries.forEach { mod ->
                            val selected = mod in draft.modules
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    val next = if (selected) {
                                        (draft.modules - mod).ifEmpty { listOf(mod) }
                                    } else {
                                        draft.modules + mod
                                    }
                                    draft = draft.copy(modules = next)
                                },
                                leadingIcon = {
                                    Icon(
                                        EdgeIconCatalog.composeIconForModule(mod),
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                },
                                label = { Text(moduleTitleRu(mod), fontSize = ForgeType.Caption) }
                            )
                        }
                    }

                    if (EdgeModuleType.APP_SCREEN_PORTAL in draft.modules) {
                        Text(
                            stringResource(R.string.edge_portal_section_title),
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextSecondary
                        )
                        val portalTabs = buildList {
                            add("SETTINGS" to stringResource(R.string.nav_settings))
                            add("RECONNECT_CENTER" to stringResource(R.string.settings_tab_reconnect_center))
                            add("PERMISSIONS_RECOVERY" to stringResource(R.string.settings_tab_permissions_recovery))
                            add("TERMUX_SETUP" to stringResource(R.string.settings_tab_termux_setup))
                            add("ENVIRONMENTS" to stringResource(R.string.settings_tab_envs))
                            add("MCP" to stringResource(R.string.settings_tab_mcp))
                            add("MCP_HOST" to stringResource(R.string.settings_tab_mcp_host))
                            add("SCREEN_CONTROL" to stringResource(R.string.settings_tab_screen_control))
                            add("PROVIDERS" to stringResource(R.string.settings_tab_providers))
                            add("USAGE_BUDGET" to stringResource(R.string.settings_tab_usage_budget))
                            add("LOCAL_AI" to stringResource(R.string.settings_tab_local_ai))
                            add("MEDIA_GEN" to stringResource(R.string.settings_tab_media_gen))
                            add("ASSISTANTS" to stringResource(R.string.chat_menu_assistants))
                            add("AGENT_PERMISSIONS" to stringResource(R.string.settings_tab_agent_permissions))
                            add("AGENT_CONTEXT" to stringResource(R.string.settings_tab_agent_context))
                            add("AGENT_PROMPT" to stringResource(R.string.settings_tab_agent_prompt))
                            add("SKILLS" to stringResource(R.string.skills_title))
                            add("CREDENTIALS" to stringResource(R.string.credentials_title))
                            add("WEB_SEARCH" to stringResource(R.string.settings_tab_web_search))
                            add("MEMORY" to stringResource(R.string.chat_menu_memory))
                            add("SCHEDULES" to stringResource(R.string.chat_menu_schedules))
                            add("EDGE_WORKSPACE" to stringResource(R.string.settings_tab_edge_workspace))
                            add("VOICE" to stringResource(R.string.settings_tab_voice))
                            add("THEME" to stringResource(R.string.settings_tab_theme))
                            add("CHAT_READING" to stringResource(R.string.settings_tab_chat_reading))
                            add("LANGUAGE" to stringResource(R.string.settings_language))
                            add("API_JOURNAL" to stringResource(R.string.api_journal_title))
                            add("STORAGE" to stringResource(R.string.settings_tab_storage))
                            add("BACKUPS" to stringResource(R.string.settings_tab_backups))
                            if (!com.forgemind.app.BuildConfig.PLAY_STORE_BUILD) {
                                add("LICENSE" to stringResource(R.string.settings_tab_license))
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            portalTabs.forEach { (tabId, label) ->
                                val selected = draft.portalSection.equals(tabId, ignoreCase = true)
                                FilterChip(
                                    selected = selected,
                                    onClick = { draft = draft.copy(portalSection = tabId) },
                                    label = { Text(label, fontSize = ForgeType.Caption) }
                                )
                            }
                        }
                    }

                    if (EdgeModuleType.CUSTOM_BUTTONS in draft.modules) {
                        Text(stringResource(R.string.edge_ui_custom_tiles_fmt, draft.customButtons.size), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            draft.customButtons.forEach { act ->
                                FilterChip(selected = true, onClick = { draft = draft.copy(customButtons = draft.customButtons - act) },
                                    label = { Text(quickActionTitleRu(act), fontSize = ForgeType.Caption) })
                            }
                            draft.customControls.forEach { binding ->
                                FilterChip(selected = true, onClick = { draft = draft.copy(customControls = draft.customControls - binding) },
                                    label = { Text(com.forgemind.app.quickcontrols.QuickControlTitle(binding, vm), fontSize = ForgeType.Caption) })
                            }
                        }
                        OutlinedButton(onClick = { catalogForPanel = true }, modifier = Modifier.fillMaxWidth()) { Text(com.forgemind.app.quickcontrols.quickText("Добавить кнопку или настройку", "Add an action or setting")) }
                        Text(stringResource(R.string.edge_ui_grid_columns_fmt, draft.customButtonColumns), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                        Slider(
                            value = draft.customButtonColumns.toFloat(),
                            onValueChange = { draft = draft.copy(customButtonColumns = it.roundToInt()) },
                            valueRange = 1f..4f,
                            steps = 2
                        )
                    }
                }
                }

                HorizontalDivider(color = ForgeColors.Divider)

                }
                if (editorPage == 1) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TriggerShape.entries.forEach { sh ->
                        val horiz = draft.anchor == EdgeAnchor.TOP || draft.anchor == EdgeAnchor.BOTTOM
                        FilterChip(
                            selected = draft.shape == sh,
                            onClick = {
                                val hasIcon = !EdgeIconCatalog.isCleanShapeOnly(draft)
                                draft = draft.copy(
                                    shape = sh,
                                    widthDp = when (sh) {
                                        TriggerShape.EDGE_SLIM_BAR -> if (horiz) 72 else 8
                                        TriggerShape.EDGE_TAB -> if (horiz) 58 else if (hasIcon) 24 else 16
                                        TriggerShape.EDGE_ARC -> if (horiz) 68 else if (hasIcon) 24 else 16
                                        TriggerShape.PILL -> if (horiz) 64 else if (hasIcon) 24 else 18
                                        TriggerShape.DOT, TriggerShape.RING -> 34
                                        TriggerShape.ROUNDED_SQUARE, TriggerShape.DIAMOND -> 34
                                        TriggerShape.BADGE -> 92
                                    },
                                    heightDp = when (sh) {
                                        TriggerShape.EDGE_SLIM_BAR -> if (horiz) 8 else 72
                                        TriggerShape.EDGE_TAB -> if (horiz) (if (hasIcon) 24 else 16) else 60
                                        TriggerShape.EDGE_ARC -> if (horiz) (if (hasIcon) 24 else 16) else 68
                                        TriggerShape.PILL -> if (horiz) (if (hasIcon) 24 else 18) else 64
                                        TriggerShape.DOT, TriggerShape.RING -> 34
                                        TriggerShape.ROUNDED_SQUARE, TriggerShape.DIAMOND -> 34
                                        TriggerShape.BADGE -> 34
                                    }
                                )
                            },
                            label = { Text(shapeTitleRu(sh), fontSize = ForgeType.Caption) }
                        )
                    }
                }

                Text(stringResource(R.string.edge_ui_accent_color), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    EDGE_COLOR_SWATCHES.forEach { hex ->
                        val c = parseComposeColor(hex)
                        val active = draft.colorHex.equals(hex, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(c)
                                .border(if (active) 2.5.dp else 1.dp, if (active) Color.White else ForgeColors.BorderSubtle, CircleShape)
                                .clickable { draft = draft.copy(colorHex = hex) },
                            contentAlignment = Alignment.Center
                        ) {
                            if (active) {
                                Icon(FmIcons.Check, contentDescription = null, tint = iconTintFor(c), modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                }

                Text(stringResource(R.string.edge_ui_trigger_dims_fmt, draft.widthDp, draft.heightDp), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                Slider(
                    value = draft.widthDp.toFloat(),
                    onValueChange = { draft = draft.copy(widthDp = it.roundToInt()) },
                    valueRange = 5f..120f
                )
                Slider(
                    value = draft.heightDp.toFloat(),
                    onValueChange = { draft = draft.copy(heightDp = it.roundToInt()) },
                    valueRange = 5f..160f
                )
                Text("${stringResource(R.string.edge_button_editor_opacity)} · ${(draft.alpha * 100).roundToInt()}%", color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
                Slider(
                    value = draft.alpha,
                    onValueChange = { draft = draft.copy(alpha = it) },
                    valueRange = 0.15f..1.0f
                )
                }
                if (editorPage == 3) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EdgeAnchor.entries.forEach { anc ->
                        FilterChip(
                            selected = draft.anchor == anc,
                            onClick = { draft = draft.copy(anchor = anc, snapToEdge = anc != EdgeAnchor.FREE) },
                            label = { Text(anchorTitleRu(anc), fontSize = ForgeType.Caption) }
                        )
                    }
                }
                Text(stringResource(R.string.edge_button_editor_position_hint), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
                if (draft.anchor == EdgeAnchor.FREE) {
                    Text(stringResource(R.string.edge_button_editor_horizontal), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
                    Slider(
                        value = draft.freeXFraction,
                        onValueChange = { draft = draft.copy(freeXFraction = it, snapToEdge = false) },
                        valueRange = 0.0f..1.0f
                    )
                    Text(stringResource(R.string.edge_button_editor_vertical), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
                    Slider(
                        value = draft.freeYFraction,
                        onValueChange = { draft = draft.copy(freeYFraction = it, snapToEdge = false) },
                        valueRange = 0.04f..0.94f
                    )
                } else {
                    Text(stringResource(R.string.edge_button_editor_edge_offset), color = ForgeColors.TextSecondary, fontSize = ForgeType.Caption)
                    Slider(
                        value = draft.edgeOffsetFraction,
                        onValueChange = { draft = draft.copy(edgeOffsetFraction = it) },
                        valueRange = 0.05f..0.95f
                    )
                }

                }
                if (editorPage == 2) {
                if (com.forgemind.app.quickcontrols.QuickControlActions.opensOwnWindow(draft)) {
                    HorizontalDivider(color = ForgeColors.Divider)
                    Text(stringResource(R.string.edge_ui_window_style_section), fontSize = ForgeType.Meta, fontWeight = FontWeight.SemiBold, color = ForgeColors.TextPrimary)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(stringResource(R.string.edge_ui_frameless_locked), fontSize = ForgeType.Meta, color = ForgeColors.TextPrimary)
                        Switch(checked = draft.frameless, onCheckedChange = { draft = draft.copy(frameless = it) })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(stringResource(R.string.edge_ui_compact_header), fontSize = ForgeType.Meta, color = ForgeColors.TextPrimary)
                        Switch(checked = draft.showWindowHeader, onCheckedChange = { draft = draft.copy(showWindowHeader = it) })
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        WindowPresentation.entries.forEach { pres ->
                            val presIcon = when (pres) {
                                WindowPresentation.EDGE_DRAWER -> FmIcons.Sidebar
                                WindowPresentation.FLOATING_WINDOW -> FmIcons.Layers
                                WindowPresentation.FULLSCREEN_OVERLAY -> FmIcons.Expand
                            }
                            FilterChip(
                                selected = draft.presentation == pres,
                                onClick = { draft = draft.copy(presentation = pres) },
                                leadingIcon = { Icon(presIcon, contentDescription = null, modifier = Modifier.size(15.dp)) },
                                label = { Text(presentationTitleRu(pres), fontSize = ForgeType.Caption) }
                            )
                        }
                    }
                    Text(stringResource(R.string.edge_ui_auto_show), fontSize = ForgeType.Caption, color = ForgeColors.TextSecondary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TriggerCondition.entries.forEach { cond ->
                            FilterChip(
                                selected = draft.autoShowCondition == cond,
                                onClick = { draft = draft.copy(autoShowCondition = cond) },
                                label = { Text(conditionTitleRu(cond), fontSize = ForgeType.Caption) }
                            )
                        }
                    }
                    Text(
                        stringResource(
                            R.string.edge_ui_window_dims_fmt,
                            draft.windowWidthPercent,
                            draft.windowHeightPercent,
                            draft.windowCornerRadiusDp,
                            (draft.windowAlpha * 100).roundToInt()
                        ),
                        fontSize = ForgeType.Caption,
                        color = ForgeColors.TextSecondary
                    )
                    Slider(
                        value = draft.windowWidthPercent.toFloat(),
                        onValueChange = { draft = draft.copy(windowWidthPercent = it.roundToInt()) },
                        valueRange = 30f..100f
                    )
                    Slider(
                        value = draft.windowHeightPercent.toFloat(),
                        onValueChange = { draft = draft.copy(windowHeightPercent = it.roundToInt()) },
                        valueRange = 22f..98f
                    )
                    Slider(
                        value = draft.windowAlpha,
                        onValueChange = { draft = draft.copy(windowAlpha = it) },
                        valueRange = 0.25f..1.0f
                    )
                    Slider(
                        value = draft.windowCornerRadiusDp.toFloat(),
                        onValueChange = { draft = draft.copy(windowCornerRadiusDp = it.roundToInt()) },
                        valueRange = 0f..36f
                    )
                }
                }
            }
          }
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f), shape = ForgeRadius.ShapeS) {
                        Text(stringResource(R.string.action_cancel))
                    }
                    Button(onClick = { onSave(draft) }, modifier = Modifier.weight(1f), shape = ForgeRadius.ShapeS,
                        colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.AccentFill,
                            contentColor = ForgeColors.contentOn(ForgeColors.AccentFill))) {
                        Text(stringResource(R.string.action_save))
                    }
                }
                if (!isNew && !initial.isMasterDock() && onDelete != null) {
                    TextButton(onClick = onDelete, modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.textButtonColors(contentColor = ForgeColors.DangerRed)) {
                        Icon(FmIcons.Delete, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.edge_button_editor_delete))
                    }
                }
            }
        }
    )
}

@Composable
private fun anchorTitleRu(a: EdgeAnchor): String = when (a) {
    EdgeAnchor.LEFT -> stringResource(R.string.edge_anchor_left)
    EdgeAnchor.RIGHT -> stringResource(R.string.edge_anchor_right)
    EdgeAnchor.TOP -> stringResource(R.string.edge_anchor_top)
    EdgeAnchor.BOTTOM -> stringResource(R.string.edge_anchor_bottom)
    EdgeAnchor.FREE -> stringResource(R.string.edge_anchor_free)
}

@Composable
private fun shapeTitleRu(s: TriggerShape): String = when (s) {
    TriggerShape.EDGE_SLIM_BAR -> stringResource(R.string.edge_shape_slim_bar)
    TriggerShape.EDGE_TAB -> stringResource(R.string.edge_shape_tab)
    TriggerShape.EDGE_ARC -> stringResource(R.string.edge_shape_arc)
    TriggerShape.DOT -> stringResource(R.string.edge_shape_dot)
    TriggerShape.PILL -> stringResource(R.string.edge_shape_pill)
    TriggerShape.ROUNDED_SQUARE -> stringResource(R.string.edge_shape_square)
    TriggerShape.RING -> stringResource(R.string.edge_shape_ring)
    TriggerShape.DIAMOND -> stringResource(R.string.edge_shape_diamond)
    TriggerShape.BADGE -> stringResource(R.string.edge_shape_badge)
}

@Composable
private fun presentationTitleRu(p: WindowPresentation): String = when (p) {
    WindowPresentation.EDGE_DRAWER -> stringResource(R.string.edge_pres_drawer)
    WindowPresentation.FLOATING_WINDOW -> stringResource(R.string.edge_pres_floating)
    WindowPresentation.FULLSCREEN_OVERLAY -> stringResource(R.string.edge_pres_fullscreen)
}

@Composable
private fun conditionTitleRu(c: TriggerCondition): String = when (c) {
    TriggerCondition.MANUAL -> stringResource(R.string.edge_cond_manual)
    TriggerCondition.ON_AGENT_RUNNING -> stringResource(R.string.edge_cond_running)
    TriggerCondition.ON_APPROVAL -> stringResource(R.string.edge_cond_approval)
}

@Composable
private fun moduleTitleRu(m: EdgeModuleType): String = when (m) {
    EdgeModuleType.CHAT -> stringResource(R.string.edge_mod_full_chat)
    EdgeModuleType.MODEL_SWITCHER -> stringResource(R.string.edge_mod_model_switcher)
    EdgeModuleType.MCP_PLUGINS -> stringResource(R.string.edge_mod_mcp_plugins)
    EdgeModuleType.ASSISTANTS_SKILLS -> stringResource(R.string.edge_mod_assistants)
    EdgeModuleType.SKILLS_PROMPTS -> stringResource(R.string.edge_mod_skills_prompts)
    EdgeModuleType.MEMORY -> stringResource(R.string.edge_mod_memory)
    EdgeModuleType.AGENT_CONTROL -> stringResource(R.string.edge_mod_agent_control)
    EdgeModuleType.TERMINAL -> stringResource(R.string.edge_mod_full_terminal)
    EdgeModuleType.QUICK_SETTINGS -> stringResource(R.string.edge_mod_quick_settings)
    EdgeModuleType.CONNECTION_CENTER -> stringResource(R.string.edge_mod_connection_center)
    EdgeModuleType.FILES -> stringResource(R.string.edge_mod_full_files)
    EdgeModuleType.BROWSER -> stringResource(R.string.edge_mod_full_browser)
    EdgeModuleType.CUSTOM_BUTTONS -> stringResource(R.string.edge_mod_custom_buttons)
    EdgeModuleType.APP_SCREEN_PORTAL -> stringResource(R.string.edge_portal_section_title)
}

@Composable
private fun quickActionTitleRu(a: EdgeQuickAction): String =
    com.forgemind.app.edge.edgeQuickActionLabel(a)

/** Mini window in the editor preview: background, transparency, corner rounding and tabs. */
@Composable
private fun WindowMiniPreview(draft: EdgeTriggerConfig) {
    val shape = RoundedCornerShape((draft.windowCornerRadiusDp * 0.5f).dp)
    val accent = parseComposeColor(draft.colorHex)
    Box(
        modifier = Modifier
            .size(width = 86.dp, height = 60.dp)
            .clip(shape)
            .background(parseComposeColor(draft.windowBgHex).copy(alpha = draft.windowAlpha))
            .border(1.dp, ForgeColors.BorderSubtle, shape)
    ) {
        Column {
            if (draft.showWindowHeader || draft.modules.size > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(12.dp).background(ForgeColors.SurfaceDark.copy(alpha = 0.92f)).padding(horizontal = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Box(Modifier.size(4.dp).clip(CircleShape).background(accent))
                    draft.modules.take(4).forEachIndexed { i, _ ->
                        Box(
                            Modifier.width(12.dp).height(4.dp).clip(RoundedCornerShape(2.dp))
                                .background(if (i == 0) accent.copy(alpha = 0.8f) else ForgeColors.TextTertiary.copy(alpha = 0.5f))
                        )
                    }
                }
            }
            Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(0.9f, 0.9f, 0.55f).forEach { w ->
                    Box(Modifier.fillMaxWidth(w).height(3.dp).clip(RoundedCornerShape(2.dp)).background(ForgeColors.TextTertiary.copy(alpha = 0.35f)))
                }
            }
        }
    }
}

